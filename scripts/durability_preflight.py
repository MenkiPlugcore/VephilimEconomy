#!/usr/bin/env python3
"""Exact candidate ledger/budget preflight; synthetic callbacks only, no Paper/Vault."""
import argparse
import datetime as dt
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

from integrated_runtime import ROOT, PROFESSION, PROFESSION_SHA, digest, plain, need, safe_env

CHECKS={
    "write": {"java21","ledger_directory_force","budget_directory_force","new_intent","synthetic_effect",
              "same_ticket_no_replay","result_persisted","duplicate_no_ticket","duplicate_ticket_absent",
              "conflicting_amount_denied","budget_first","budget_second","budget_cap","journal_audit_clean"},
    "reopen": {"java21","ledger_directory_force","budget_directory_force","journal_reopen_clean",
               "restart_duplicate","restart_no_ticket","restart_budget_cap","unresolved_fixture_created",
               "unresolved_no_replay","unresolved_no_ticket","unresolved_audit_denied"}
}

def run(args):
    candidate=plain(args.professions.resolve())
    need(digest(candidate)==PROFESSION_SHA,"Professions SHA-256 mismatch")
    java=shutil.which("java")
    need(java is not None,"Java missing")
    ver=subprocess.run([java,"-version"],env=safe_env(),capture_output=True,text=True)
    need(ver.returncode==0 and re.search(r'version "21(?:[."]|$)',ver.stderr+ver.stdout),"Java 21 required")
    # Operator selects an existing staging filesystem directory, never a production plugin folder.
    parent=args.target.resolve()
    need(parent.is_dir() and not args.target.is_symlink(),"Target must be an existing staging directory")
    work=Path(tempfile.mkdtemp(prefix="durability-",dir=parent))
    print("ISOLATED_WORKDIR: "+str(work),flush=True)
    jar=work/PROFESSION
    shutil.copyfile(candidate,jar)
    need(digest(jar)==PROFESSION_SHA,"Copied JAR mismatch")
    evidence={"schema":1,"candidate_sha256":PROFESSION_SHA,"started_utc":dt.datetime.now(dt.timezone.utc).isoformat(),
              "target":str(parent),"java_version":(ver.stderr+ver.stdout).strip(),"phases":{},
              "status":"INCOMPLETE","production_approved":False,"actual_payout":"NOT_RUN"}
    out=work/"durability-evidence.json"
    def save():
        out.write_text(json.dumps(evidence,indent=2,sort_keys=True)+"\n",encoding="utf-8")
    save()
    try:
        for phase in ("write","reopen"):
            proc=subprocess.run([java,str(ROOT/"scripts"/"DurabilityProbe.java"),str(jar),str(work),phase],
                cwd=work,env=safe_env(),capture_output=True,text=True,encoding="utf-8",errors="replace",timeout=120)
            log=work/(phase+".log")
            output=proc.stdout+proc.stderr
            log.write_text(output,encoding="utf-8")
            print(output,end="",flush=True)
            observed=re.findall(r"(?m)^CHECK_PASS ([a-z0-9_]+)$",proc.stdout)
            evidence["phases"][phase]={"returncode":proc.returncode,"checks":observed,"log_sha256":digest(log)}
            save()
            need(proc.returncode==0,"Candidate durability probe failed: "+phase)
            need(len(observed)==len(CHECKS[phase]) and set(observed)==CHECKS[phase],"Missing or duplicate checks: "+phase)
            need(proc.stdout.splitlines().count("DURABILITY_PHASE_PASS "+phase)==1,"Missing phase marker")
            need(digest(jar)==PROFESSION_SHA,"Candidate changed")
        evidence["status"]="PASS"
        print("DURABILITY_PREFLIGHT_PASS (exact classes; synthetic effect; no Paper or actual payment)")
    except Exception as failure:
        evidence["status"]="FAIL"
        evidence["failure"]=str(failure)
        raise
    finally:
        save()
        print("EVIDENCE: "+str(out))
        print("EVIDENCE SHA256="+digest(out))
    return out

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--target",type=Path,required=True,help="Existing isolated staging directory on target filesystem")
    p.add_argument("--professions",type=Path,default=ROOT.parent/"VephilimProfessions"/"build"/"libs"/PROFESSION)
    p.add_argument("--confirm-isolated",action="store_true")
    args=p.parse_args()
    try:
        need(args.confirm_isolated,"Require --confirm-isolated")
        run(args)
        return 0
    except (ValueError,OSError,subprocess.SubprocessError) as failure:
        print("DURABILITY_PREFLIGHT_FAIL: "+str(failure),file=sys.stderr)
        return 1

if __name__=="__main__": sys.exit(main())
