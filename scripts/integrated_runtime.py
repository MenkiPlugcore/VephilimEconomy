#!/usr/bin/env python3
"""Four-boot integrated negative qualification. Payouts OFF; no production approval."""
import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import uuid
import zipfile

ROOT=Path(__file__).resolve().parents[1]
VERSION="1.2.0-RC5"
CANDIDATE="VephilimEconomy-"+VERSION+".jar"
EXPECTED="66c3c0a6f63216b12f63e4aa951312a9094fa77f4e07e4c73603a2a411f21989"
PROBE="VephilimIntegratedRuntimeProbe-1.jar"
PROFESSION="VephilimProfessions-0.1.0-RC3.3.1.jar"
PROFESSION_SHA="97e4fec4b8771dc6644facdd58fe06e7c264ebe78325e6cb91b73d63bd8dffd3"
BLOCKED={"cdrvephilimeconomy","vephilimeconomy","vephilimeconomyruntimeprobe","vephilimintegratedruntimeprobe","vephilimprofessions"}
CHECKS={"main_thread","java21","paper_api","candidate_enabled","candidate_version","legacy_absent",
        "professions_enabled","professions_version","no_players","Vault","Citizens","bridge_ready","no_trades","unknown_receipt",
        "mutation_rejected","doctor","safety","stock_schema","off_thread_rejected",
        "profile_readonly","profile_mutation_denied","vault_provider","provider_name","essentials_enabled","global_payouts_off",
        "merchant_initial_state","synthetic_absent_producer","event_subscription_gate","event_id_duplicate",
        "same_tx_new_event","wrong_publisher_event","malformed_receipt_event","all_events_denied",
        "no_pending_payouts","producer_unchanged"}

def need(ok,message):
    if not ok: raise ValueError(message)

def digest(path):
    with Path(path).open("rb") as stream:
        h=hashlib.sha256()
        for block in iter(lambda:stream.read(1024*1024),b""): h.update(block)
        return h.hexdigest()

def plain(path):
    need(path.is_file() and not path.is_symlink(),"Not a regular input file: "+str(path))
    return path

def plugin_name(path):
    with zipfile.ZipFile(path) as z:
        names=z.namelist()
        descriptor="paper-plugin.yml" if "paper-plugin.yml" in names else "plugin.yml"
        need(names.count(descriptor)==1,"Missing or duplicate descriptor: "+path.name)
        data=z.read(descriptor).decode("utf-8-sig")
        m=re.findall(r"(?m)^name:\s*['\"]?([A-Za-z0-9_.-]+)['\"]?\s*(?:#.*)?$",data)
        need(len(m)==1,"Unsupported plugin name: "+path.name)
        return m[0]

def inputs(folder):
    need(folder.is_dir() and not folder.is_symlink(),"Input directory missing")
    paper=plain(folder/"paper.jar")
    deps=folder/"plugins"
    need(deps.is_dir() and not deps.is_symlink(),"plugins directory missing")
    plugins={}
    for path in sorted(deps.iterdir()):
        need(path.suffix.lower()==".jar","Only fresh trusted dependency JARs are allowed: "+path.name)
        name=plugin_name(plain(path)).lower()
        need(name not in BLOCKED and name not in plugins,"Blocked/duplicate plugin: "+name)
        plugins[name]=path
    need({"vault","citizens"} <= set(plugins),"Vault and Citizens required")
    need(len(plugins)>=3,"Include the actual Vault economy provider plugin")
    return paper,plugins

def properties(path,nonce,phase):
    # Only strict ASCII fields from the nonce-bound Java Properties report are consumed.
    data={}
    for line in path.read_text(encoding="iso-8859-1").splitlines():
        if not line or line.startswith(("#","!")): continue
        key,sep,value=line.partition("=")
        need(sep and key not in data,"Malformed/duplicate probe field")
        data[key]=value
    need(data.get("nonce")==nonce,"Probe nonce mismatch")
    need(data.get("phase")==phase,"Probe phase mismatch")
    if data.get("status")!="PASS":
        details={k:v for k,v in data.items() if k.startswith(("merchant.initial.","merchant.config.","merchant.consumer.bridge."))}
        if details: print("PROBE_DIAGNOSTICS: "+json.dumps(details,sort_keys=True),flush=True)
        raise ValueError("Probe failed: "+str(data.get("failure","inspect log")))
    need({k[6:] for k in data if k.startswith("check.")}==CHECKS,"Probe checks missing")
    need(all(data["check."+k]=="PASS" for k in CHECKS),"Probe check failed")
    need(data.get("doctor.fail")=="0","Doctor failed")
    need(re.fullmatch(r"[0-9a-f]{64}",data.get("stock.semantic.sha256","")),"Missing stock digest")
    need(re.fullmatch(r"\d+",data.get("stock.entries","")),"Missing stock count")
    return data

def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1",0))
        return sock.getsockname()[1]

def safe_env():
    allowed={"PATH","PATHEXT","SYSTEMROOT","WINDIR","COMSPEC","TEMP","TMP","TMPDIR",
             "HOME","USERPROFILE","APPDATA","LOCALAPPDATA","LANG","LC_ALL","JAVA_HOME",
             "SYSTEMDRIVE","HOMEDRIVE","HOMEPATH"}
    return {k:v for k,v in os.environ.items() if k.upper() in allowed}

def boot(java,work,phase,timeout,heap):
    nonce=uuid.uuid4().hex
    report=work/("vephilim-probe-"+nonce+".properties")
    log=work/(phase+".log")
    command=[java,"-Xms512M","-Xmx"+str(heap)+"M","-Dvephilim.probe.nonce="+nonce,"-Dvephilim.probe.phase="+phase,
             "-jar","paper.jar","nogui"]
    result=None
    stopped=False
    with log.open("wb") as output:
        proc=subprocess.Popen(command,cwd=work,env=safe_env(),stdin=subprocess.PIPE,
                              stdout=output,stderr=subprocess.STDOUT)
        try:
            deadline=time.monotonic()+timeout
            while time.monotonic()<deadline:
                if report.is_file():
                    result=properties(report,nonce,phase)
                    break
                need(proc.poll() is None,"Paper exited before probe: "+phase)
                time.sleep(0.5)
            need(result is not None,"Paper/probe timeout: "+phase)
        finally:
            if proc.poll() is None:
                try:
                    proc.stdin.write(b"stop\n"); proc.stdin.flush()
                    proc.wait(timeout=90)
                    stopped=proc.returncode==0
                except (OSError,subprocess.TimeoutExpired):
                    proc.kill(); proc.wait()
            if proc.stdin: proc.stdin.close()
    need(stopped,"Clean shutdown failed: "+phase)
    text=log.read_text(encoding="utf-8",errors="replace")
    for plugin in ("VephilimEconomy","VephilimProfessions"):
        need("["+plugin+"] AruAPI 1.0.0 READY" in text,"AruAPI READY missing: "+plugin+" "+phase)
    need("Profession payout " not in text,"Unexpected payout log: "+phase)
    startup_count=text.count("Merchant native subscription READY attempts=")
    need(startup_count==(1 if phase in ("native","restart") else 0),"Unexpected Merchant subscription count: "+phase)
    need("Stock snapshot berhasil di-flush saat shutdown." in text,"Stock flush missing: "+phase)
    need(not re.search(r"(?im)^.*(?:ERROR|SEVERE).*\[(?:VephilimEconomy|VephilimProfessions)\]",text),
         "Candidate error logged: "+phase)
    result["log_sha256"]=digest(log)
    result["probe_sha256"]=digest(report)
    print("INTEGRATED_BOOT_PASS "+phase+" doctor_warnings="+result.get("doctor.warn","?"))
    return result

def self_test():
    with tempfile.TemporaryDirectory() as temp:
        root=Path(temp); p=root/"probe.properties"; nonce="a"*32
        good={"nonce":nonce,"phase":"native","status":"PASS","doctor.fail":"0","stock.entries":"2",
              "stock.semantic.sha256":"b"*64,**{"check."+k:"PASS" for k in CHECKS}}
        def write(values): p.write_text("\n".join(k+"="+v for k,v in values.items()),encoding="ascii")
        def reject(fn):
            try: fn()
            except ValueError: return
            raise AssertionError("invalid fixture accepted")
        write(good); need(properties(p,nonce,"native")["status"]=="PASS","good fixture")
        reject(lambda:properties(p,"c"*32,"native"))
        reject(lambda:properties(p,nonce,"legacy"))
        write(dict(good,status="FAIL")); reject(lambda:properties(p,nonce,"native"))
        missing=dict(good); missing.pop("check.doctor"); write(missing); reject(lambda:properties(p,nonce,"native"))
        write(dict(good,**{"check.doctor":"FAIL"})); reject(lambda:properties(p,nonce,"native"))
        write(good); p.write_text(p.read_text()+"\nstatus=PASS\n"); reject(lambda:properties(p,nonce,"native"))
        for name in ("Vault","Citizens","FixtureEconomy"):
            f=root/(name+".jar")
            with zipfile.ZipFile(f,"w") as z:z.writestr("plugin.yml","name: "+name+"\nversion: '1'\n")
            need(plugin_name(f)==name,"descriptor fixture")
    print("INTEGRATED_HARNESS_SELF_TEST_PASS (parser and evidence fixtures; no Paper)")

def run(args):
    need(args.confirm_isolated and args.accept_eula,
         "Require --confirm-isolated and --accept-eula (read Minecraft EULA first)")
    need(120<=args.timeout<=1800 and 1024<=args.heap_mb<=16384,"Invalid timeout or heap")
    need(args.inputs is not None,"--inputs required")
    paper,plugins=inputs(args.inputs.resolve())
    candidate=plain(args.candidate.resolve())
    probe=plain(Path(getattr(args,"probe",None) or ROOT/"build"/"libs"/PROBE).resolve())
    profession=plain(args.professions.resolve())
    need(digest(profession)==PROFESSION_SHA and plugin_name(profession)=="VephilimProfessions","Professions candidate mismatch")
    expected=args.expected_sha256.lower()
    need(expected==EXPECTED,"RC5.1 is pinned to the reported qualified RC5 artifact")
    need(digest(candidate)==expected,"Candidate SHA-256 mismatch")
    need(plugin_name(candidate)=="VephilimEconomy" and plugin_name(probe)=="VephilimIntegratedRuntimeProbe","Plugin identity mismatch")
    java=shutil.which("java")
    need(java is not None,"Java not found")
    ver=subprocess.run([java,"-version"],env=safe_env(),capture_output=True,text=True)
    need(ver.returncode==0 and re.search(r'version "21(?:[."]|$)',ver.stderr+ver.stdout),"Java 21 required")
    out=getattr(args,"target",None) or ROOT/"build"/"runtime-qualification"
    out.mkdir(parents=True,exist_ok=True)
    work=Path(tempfile.mkdtemp(prefix="integrated-",dir=out))
    print("ISOLATED_WORKDIR: "+str(work),flush=True)
    (work/"plugins").mkdir()
    inventory={}
    source_files={"paper.jar":paper,"plugins/"+CANDIDATE:candidate,"plugins/"+PROBE:probe,"plugins/"+PROFESSION:profession}
    for name,path in plugins.items(): source_files["plugins/"+name+".jar"]=path
    for name,source in source_files.items():
        target=work/name
        h=digest(source); shutil.copyfile(source,target)
        need(digest(target)==h,"Input changed during copy")
        inventory[name]=h
    need(inventory["plugins/"+CANDIDATE]==expected,"Copied candidate mismatch")
    need(inventory["plugins/"+PROFESSION]==PROFESSION_SHA,"Copied professions mismatch")
    (work/"eula.txt").write_text("eula=true\n",encoding="ascii")
    (work/"server.properties").write_text(
        "server-ip=127.0.0.1\nserver-port="+str(port())+"\nonline-mode=false\nwhite-list=true\n"
        "enforce-whitelist=true\nmax-players=1\nenable-rcon=false\nenable-query=false\n"
        "enable-status=false\nlevel-name=fixture-world\nlevel-type=minecraft:flat\n"
        "view-distance=3\nsimulation-distance=3\nspawn-protection=0\n"
        "motd=Vephilim isolated smoke only\n",encoding="ascii")
    evidence={"schema":1,"candidate_sha256":expected,"professions_sha256":PROFESSION_SHA,"inputs":inventory,"runtime":"INTEGRATED_INCOMPLETE",
              "global_payouts_enabled":False,"actual_trades":"NOT_RUN","ledger_durability":"NOT_RUN",
              "production_approved":False,"started_utc":dt.datetime.now(dt.timezone.utc).isoformat(),"boots":{}}
    path=work/"integrated-evidence.json"
    def save(): path.write_text(json.dumps(evidence,indent=2,sort_keys=True)+"\n",encoding="utf-8")
    save()
    try:
        cfg=work/"plugins"/"VephilimProfessions"/"config.yml"
        for phase in ("default","legacy","native","restart"):
            if phase=="default":
                need(not cfg.exists(),"Fresh config unexpectedly exists")
            elif phase in ("legacy","native"):
                with zipfile.ZipFile(profession) as jar: original=jar.read("config.yml").decode("utf-8")
                text=original.replace("automatic-trading: false","automatic-trading: true").replace(
                    "merchant-confirm-shared-vault: false","merchant-confirm-shared-vault: true").replace(
                    "merchant-shops: []","merchant-shops: [food]")
                need(text!=original and "enabled: false" in text,"Fixture configuration anchors changed")
                if phase=="legacy":
                    text=re.sub(r"(?m)^  merchant-adapter:.*\n","",text)
                else:
                    text=text.replace("merchant-adapter: 'off'","merchant-adapter: 'native-v1'")
                cfg.write_text(text,encoding="utf-8")
            evidence["boots"][phase]=boot(java,work,phase,args.timeout,args.heap_mb)
            evidence["boots"][phase]["config_sha256"]=digest(cfg)
            save()
            need(not list(work.rglob("*.intent")) and not list(work.rglob("*.result")),"Unexpected ledger record")
            need(not (cfg.parent/"PAYOUT-HALT").exists(),"Unexpected payout halt marker")
            for name,h in inventory.items(): need(digest(work/name)==h,"Runtime input changed: "+name)
        fingerprints={(v["stock.semantic.sha256"],v["stock.entries"]) for v in evidence["boots"].values()}
        need(len(fingerprints)==1,"Stock changed across idle integration phases")
        evidence["runtime"]="INTEGRATED_NEGATIVE_PASS"
        print("INTEGRATED_NEGATIVE_PASS (four boots; no actual trades or payouts; not production approval)")
    except Exception as error:
        evidence["runtime"]="INTEGRATED_FAIL"; evidence["failure"]=str(error); raise
    finally:
        save()
        print("EVIDENCE: "+str(path))
        print("EVIDENCE SHA256="+digest(path))
    return path

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--self-test",action="store_true")
    p.add_argument("--inputs",type=Path)
    p.add_argument("--candidate",type=Path,default=ROOT/"build"/"libs"/CANDIDATE)
    p.add_argument("--professions",type=Path,default=ROOT.parent/"VephilimProfessions"/"build"/"libs"/PROFESSION)
    p.add_argument("--expected-sha256",default=EXPECTED)
    p.add_argument("--confirm-isolated",action="store_true")
    p.add_argument("--accept-eula",action="store_true")
    p.add_argument("--timeout",type=int,default=480)
    p.add_argument("--heap-mb",type=int,default=2048)
    args=p.parse_args()
    try:
        self_test()
        if not args.self_test: run(args)
        return 0
    except (ValueError,OSError,AssertionError,zipfile.BadZipFile,subprocess.SubprocessError) as error:
        print("RUNTIME_QUALIFICATION_FAIL: "+str(error),file=sys.stderr)
        return 1
if __name__=="__main__":sys.exit(main())
