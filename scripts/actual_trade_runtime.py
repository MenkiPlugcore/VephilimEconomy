#!/usr/bin/env python3
"""Prepare and run a fresh Linux staging server; operator performs real GUI trades."""
import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import uuid
import zipfile
from integrated_runtime import ROOT, CANDIDATE, EXPECTED, PROFESSION, PROFESSION_SHA, digest, plain, need, inputs, port, safe_env, plugin_name

PREFLIGHT_SHA="44531216241b2adf2c58988bb9b97a8c31223208c33f34278a97ef655c569b8c"
INTEGRATED_SHA="2f4797e4c54330581665b3693a061424f313e5582ead2cddb1f5a56da5eee837"
PROBE="VephilimTradeRuntimeProbe-1.jar"
SHOP="""meta:
  schema: 2
shops:
  qual:
    display-name: 'Qualification Merchant'
    npc-id: -1
    size: 27
    enabled: false
    manager: ''
    listings:
      bread:
        material: BREAD
        slot: 9
        mode: BUY_SELL
        buy-price: 100.0
        sell-price: 40.0
        initial-stock: 20
        max-stock: 100
"""
def replace_once(text,a,b):
    need(text.count(a)==1,"Config anchor mismatch: "+a)
    return text.replace(a,b,1)

def run(a):
    need(sys.platform.startswith("linux"),"Linux native filesystem required")
    need(a.confirm_isolated and a.accept_eula,"Require isolated staging and EULA consent")
    need(re.fullmatch(r"[A-Za-z0-9_]{3,16}",a.player),"Exact Java username required")
    target=a.target.resolve()
    need(target.is_dir() and not str(target).startswith("/mnt/"),"Use existing native Linux staging directory, not /mnt")
    pre=plain(a.preflight.resolve())
    need(digest(pre)==PREFLIGHT_SHA,"Preflight evidence hash mismatch")
    pe=json.loads(pre.read_text())
    need(pe["status"]=="PASS" and pe["candidate_sha256"]==PROFESSION_SHA,"Preflight failed")
    need(target.stat().st_dev==pre.parent.stat().st_dev,"Staging filesystem differs from preflight")
    integration=plain(a.integrated_evidence.resolve())
    need(digest(integration)==INTEGRATED_SHA,"Integrated evidence hash mismatch")
    ie=json.loads(integration.read_text())
    need(ie["runtime"]=="INTEGRATED_NEGATIVE_PASS" and ie["professions_sha256"]==PROFESSION_SHA and ie["candidate_sha256"]==EXPECTED,"Integrated evidence mismatch")
    owner=ie["boots"]["native"]["provider.plugin"]
    need(re.fullmatch(r"[A-Za-z0-9_.-]+",owner),"Unexpected provider owner")
    paper,deps=inputs(a.inputs.resolve())
    need(set(deps)=={"vault","citizens","essentials"},"Only three known dependencies")
    eco=plain(a.candidate.resolve());prof=plain(a.professions.resolve());probe=plain(a.probe.resolve())
    need(digest(eco)==EXPECTED and digest(prof)==PROFESSION_SHA,"Candidate hash mismatch")
    need(plugin_name(probe)=="VephilimTradeRuntimeProbe","Probe identity mismatch")
    need(plugin_name(eco)=="VephilimEconomy" and plugin_name(prof)=="VephilimProfessions","Candidate identity")
    java=shutil.which("java");need(java is not None,"Java missing")
    ver=subprocess.run([java,"-version"],env=safe_env(),capture_output=True,text=True)
    need(ver.returncode==0 and re.search(r'version "21(?:[."]|$)',ver.stderr+ver.stdout),"Java 21 required")
    work=Path(tempfile.mkdtemp(prefix="trade-",dir=target)); print("ISOLATED_WORKDIR: "+str(work),flush=True)
    (work/"plugins").mkdir()
    sources={"paper.jar":paper,"plugins/"+CANDIDATE:eco,"plugins/"+PROFESSION:prof,"plugins/"+PROBE:probe}
    sources.update({"plugins/"+k+".jar":v for k,v in deps.items()})
    inventory={}
    for path,src in sources.items():
        h=digest(src);shutil.copyfile(src,work/path)
        need(digest(work/path)==h,"Copy mismatch: "+path);inventory[path]=h
    need(inventory["plugins/"+CANDIDATE]==EXPECTED and inventory["plugins/"+PROFESSION]==PROFESSION_SHA,"Copied candidate hash")
    for k,src in deps.items():
        need(inventory["plugins/"+k+".jar"]==ie["inputs"]["plugins/"+k+".jar"],"Dependency differs from RC5.3A: "+k)
    need(inventory["paper.jar"]==ie["inputs"]["paper.jar"],"Paper differs from RC5.3A")
    ec=work/"plugins/VephilimEconomy";pc=work/"plugins/VephilimProfessions"
    ec.mkdir();pc.mkdir()
    (ec/"shops.yml").write_text(SHOP)
    with zipfile.ZipFile(prof) as z: config=z.read("config.yml").decode("utf-8")
    for x,y in [("  enabled: false","  enabled: true"),("provider-plugin: Essentials","provider-plugin: "+owner),
                ("allowed-worlds: []","allowed-worlds: [fixture-world]"),("automatic-trading: false","automatic-trading: true"),
                ("merchant-adapter: 'off'","merchant-adapter: 'native-v1'"),("merchant-confirm-shared-vault: false","merchant-confirm-shared-vault: true"),
                ("merchant-shops: []","merchant-shops: [qual]")]:
        config=replace_once(config,x,y)
    (pc/"config.yml").write_text(config)
    account=str(uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:"+a.player).encode()).digest(),version=3))
    (work/"whitelist.json").write_text(json.dumps([{"uuid":account,"name":a.player}]))
    (work/"eula.txt").write_text("eula=true\n")
    bindport=port()
    (work/"server.properties").write_text("server-ip=127.0.0.1\nserver-port="+str(bindport)+"\nonline-mode=false\nwhite-list=true\n"
        "enforce-whitelist=true\nmax-players=1\nenable-rcon=false\nenable-query=false\nenable-status=false\n"
        "level-name=fixture-world\nlevel-type=minecraft:flat\nview-distance=3\nsimulation-distance=3\n"
        "spawn-protection=0\ndifficulty=peaceful\ngamemode=survival\nmotd=ISOLATED TRADE TEST ONLY\n")
    nonce=uuid.uuid4().hex
    evidence={"schema":1,"production_approved":False,"status":"INCOMPLETE","account":account,"player":a.player,
        "inputs":inventory,"preflight_sha256":PREFLIGHT_SHA,"integrated_sha256":INTEGRATED_SHA,
        "provider_owner":owner,"started_utc":dt.datetime.now(dt.timezone.utc).isoformat(),
        "initial_config_sha256":digest(pc/"config.yml"),"initial_shops_sha256":digest(ec/"shops.yml")}
    path=work/"trade-evidence.json"
    def save():path.write_text(json.dumps(evidence,indent=2,sort_keys=True)+"\n")
    save()
    print("CONNECT: 127.0.0.1:"+str(bindport)+" (local offline fixture only)",flush=True)
    guide=getattr(a,"guide","docs/INTEGRATED-RUNTIME-RC5.3B2.md")
    print("Follow "+guide+" exactly; do not trade before baseline. Use console stop at end.",flush=True)
    try:
        result=subprocess.run([java,"-Xms512M","-Xmx2048M","-Dvephilim.trade.nonce="+nonce,
            "-Dvephilim.trade.player="+a.player,"-Dvephilim.trade.provider="+owner,"-jar","paper.jar","nogui"],cwd=work,env=safe_env())
        need(result.returncode==0,"Paper shutdown not clean")
        report=plain(work/("trade-"+nonce+".properties"))
        data={}
        for line in report.read_text(encoding="iso-8859-1").splitlines():
            if not line or line.startswith(("#","!")):continue
            key,sep,value=line.partition("=")
            need(sep and key not in data,"Malformed/duplicate report")
            data[key]=value
        need(data.get("nonce")==nonce and data.get("account")==account and data.get("status")=="PASS","Trade checkpoint incomplete or failed")
        for label,bal,bread,stock,accepted in [("baseline","1000.0","0","20","0"),("buy","910.0","1","19","1"),("sell","950.0","0","20","2"),("reject","950.0","0","20","2")]:
            for k,v in [("status","PASS"),("balance",bal),("bread",bread),("stock",stock),("accepted",accepted)]:
                need(data.get(label+"."+k)==v,"Checkpoint mismatch "+label+"."+k)
        ids=[data[label+".tx"] for label in ("buy","sell","reject")]
        need(len(set(ids))==3 and all(str(uuid.UUID(x))==x for x in ids),"Transaction IDs invalid")
        for name,h in inventory.items(): need(digest(work/name)==h,"Runtime artifact changed: "+name)
        log=plain(work/"logs/latest.log")
        txt=log.read_text(errors="replace")
        need(txt.count("TRADE_CHECKPOINT_PASS ")==4 and "TRADE_CHECKPOINT_FAIL" not in txt,"Checkpoint log mismatch")
        need("Stock snapshot berhasil di-flush saat shutdown." in txt,"Stock shutdown flush missing")
        # Reject any extra producer transactions or reward log after final checkpoint.
        audit=plain(ec/"logs/audit.log")
        need(len(audit.read_text().splitlines())==3,"Extra transaction audit rows")
        payout=[l for l in txt.splitlines() if "Profession payout " in l]
        need(len(payout)==1 and ids[0] in payout[0] and "work=trade" in payout[0] and "amount=10 outcome=APPLIED" in payout[0],"Unexpected payout log")
        ledger=work/"plugins/AruAPI/data/transactions/vephilim-professions"
        need({x.name for x in ledger.iterdir()}=={ids[0]+".intent",ids[0]+".result"},"Final ledger mismatch")
        need((ledger/(ids[0]+".intent")).read_text()==account+"\nCREDIT\n10\n" and (ledger/(ids[0]+".result")).read_text()=="APPLIED\n","Final ledger values")
        evidence.update(status="PASS",checkpoints=data,report_sha256=digest(report),log_sha256=digest(log),audit_sha256=digest(audit),
            ledger_sha256={x.name:digest(x) for x in ledger.iterdir()})
        print("ACTUAL_TRADE_PAYOUT_PASS (one real BUY reward, SELL and rejected SELL no reward; not production approval)")
    except Exception as e:
        evidence.update(status="FAIL",failure=str(e));raise
    finally:
        save();print("EVIDENCE: "+str(path));print("EVIDENCE SHA256="+digest(path))
    return path
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--target",type=Path,required=True);p.add_argument("--inputs",type=Path,required=True)
    p.add_argument("--preflight",type=Path,required=True);p.add_argument("--integrated-evidence",type=Path,required=True)
    p.add_argument("--player",required=True);p.add_argument("--confirm-isolated",action="store_true");p.add_argument("--accept-eula",action="store_true")
    p.add_argument("--candidate",type=Path,default=ROOT/"build/libs"/CANDIDATE)
    p.add_argument("--professions",type=Path,default=ROOT.parent/"VephilimProfessions/build/libs"/PROFESSION)
    p.add_argument("--probe",type=Path,default=ROOT/"build/libs"/PROBE)
    try:run(p.parse_args());return 0
    except (ValueError,OSError,KeyError,subprocess.SubprocessError) as e:
        print("ACTUAL_TRADE_QUALIFICATION_FAIL: "+str(e),file=sys.stderr);return 1
if __name__=="__main__":sys.exit(main())
