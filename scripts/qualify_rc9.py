#!/usr/bin/env python3
"""RC9 candidate pinning and isolated qualification orchestration; never production approval."""
import argparse
import json
from pathlib import Path
import re
import sys
from types import SimpleNamespace
import zipfile
import integrated_runtime as integrated
import durability_preflight as durability
import actual_trade_runtime as trade

ROOT = integrated.ROOT
ECO = "VephilimEconomy-1.2.0-RC9.jar"
PROF = "VephilimProfessions-0.1.0-RC3.5.jar"
NEG = "VephilimIntegratedRuntimeProbe-1.jar"
TRADE = "VephilimTradeRuntimeProbe-1.jar"
need, digest, plain = integrated.need, integrated.digest, integrated.plain

def descriptor(path, name, version):
    need(integrated.plugin_name(path) == name, "Plugin identity mismatch: " + str(path))
    with zipfile.ZipFile(path) as jar:
        text = jar.read("plugin.yml").decode("utf-8-sig")
    # JAR resources can contain LF or CRLF depending on checkout settings.
    lines = [line for line in text.splitlines() if line.startswith("version:")]
    expected = re.escape(version)
    pattern = r"version:[ \t]*(?:" + expected + r"|'"+expected+r"'|\""+expected+r"\")[ \t]*"
    need(len(lines) == 1 and re.fullmatch(pattern, lines[0]) is not None,
         "Plugin version mismatch: " + str(path) + "; expected=" + version
         + "; descriptor=" + repr(lines)[:240])

def inventory(a):
    paper, deps = integrated.inputs(a.inputs.resolve())
    need(set(deps) == {"vault", "citizens", "essentials"}, "Require isolated Vault/Citizens/Essentials inputs")
    files = {"economy": a.economy, "professions": a.professions,
             "integrated-probe": ROOT/"build/libs"/NEG, "trade-probe": ROOT/"build/libs"/TRADE,
             "paper": paper, **deps}
    files = {key: plain(path.resolve()) for key, path in files.items()}
    descriptor(files["economy"], "VephilimEconomy", "1.2.0-RC9")
    descriptor(files["professions"], "VephilimProfessions", "0.1.0-RC3.5")
    need(integrated.plugin_name(files["integrated-probe"]) == "VephilimIntegratedRuntimeProbe", "Negative probe identity")
    need(integrated.plugin_name(files["trade-probe"]) == "VephilimTradeRuntimeProbe", "Trade probe identity")
    result = {key: digest(path) for key,path in files.items()}
    need(result["economy"] == a.economy_sha256 and result["professions"] == a.professions_sha256,
         "Candidate hashes must match operator build evidence")
    return files, result

def save_new(path, data):
    with path.open("x", encoding="utf-8") as stream:
        json.dump(data, stream, indent=2, sort_keys=True)
        stream.write("\n")

def pin(a):
    _, hashes = inventory(a)
    data = {"schema": 1, "candidate": "RC9/RC3.5", "hashes": hashes,
            "production_approved": False}
    save_new(a.manifest, data)
    print(json.dumps(data, indent=2, sort_keys=True))
    print("MANIFEST SHA256=" + digest(a.manifest))
    print("PINNED_INPUTS_ONLY; no runtime or production approval")

def run(a):
    need(sys.platform.startswith("linux"), "Native Linux required")
    target = a.target.resolve()
    need(target.is_dir() and not str(target).startswith("/mnt/") and not a.target.is_symlink(),
         "Existing isolated native Linux target required")
    need(a.confirm_isolated and a.accept_eula, "Require isolated runtime and EULA consent")
    need(re.fullmatch(r"[A-Za-z0-9_]{3,16}", a.player), "Exact local Java username required")
    need(digest(plain(a.manifest.resolve())) == a.manifest_sha256, "Manifest digest mismatch")
    pinned = json.loads(a.manifest.read_text(encoding="utf-8"))
    need(pinned.get("schema") == 1 and pinned.get("candidate") == "RC9/RC3.5"
         and pinned.get("production_approved") is False, "Wrong manifest")
    files, hashes = inventory(a)
    need(hashes == pinned["hashes"], "Pinned inputs changed")
    def recheck():
        need(inventory(a)[1] == hashes, "Pinned inputs changed between phases")
    # Scope all old harness constants to this explicit, verified candidate.
    integrated.CANDIDATE, integrated.EXPECTED = ECO, hashes["economy"]
    integrated.PROFESSION, integrated.PROFESSION_SHA = PROF, hashes["professions"]
    durability.PROFESSION, durability.PROFESSION_SHA = PROF, hashes["professions"]
    trade.CANDIDATE, trade.EXPECTED = ECO, hashes["economy"]
    trade.PROFESSION, trade.PROFESSION_SHA = PROF, hashes["professions"]
    integrated.self_test()
    pre = durability.run(SimpleNamespace(target=target, professions=files["professions"]))
    recheck()
    neg = integrated.run(SimpleNamespace(inputs=a.inputs, candidate=files["economy"], professions=files["professions"],
        expected_sha256=hashes["economy"], confirm_isolated=True, accept_eula=True,
        target=target, probe=files["integrated-probe"], timeout=480, heap_mb=2048))
    recheck()
    neg_data = json.loads(neg.read_text(encoding="utf-8"))
    expected_inputs = {"paper.jar": hashes["paper"], "plugins/"+ECO: hashes["economy"],
        "plugins/"+PROF: hashes["professions"], "plugins/"+NEG: hashes["integrated-probe"],
        **{"plugins/"+name+".jar": hashes[name] for name in ("vault","citizens","essentials")}}
    need(neg_data["inputs"] == expected_inputs, "Negative run inputs differ from manifest")
    trade.PREFLIGHT_SHA, trade.INTEGRATED_SHA = digest(pre), digest(neg)
    actual = trade.run(SimpleNamespace(target=target, inputs=a.inputs, preflight=pre, integrated_evidence=neg,
        player=a.player, confirm_isolated=True, accept_eula=True, candidate=files["economy"],
        professions=files["professions"], probe=files["trade-probe"], guide="docs/RC9-FINAL-QUALIFICATION.md"))
    recheck()
    actual_data = json.loads(actual.read_text(encoding="utf-8"))
    expected_trade = dict(expected_inputs)
    del expected_trade["plugins/"+NEG]
    expected_trade["plugins/"+TRADE] = hashes["trade-probe"]
    need(actual_data["inputs"] == expected_trade and actual_data["status"] == "PASS", "Trade input/evidence mismatch")
    summary = {"schema":1, "candidate":"RC9/RC3.5", "manifest_sha256":a.manifest_sha256,
        "durability_sha256":digest(pre), "negative_sha256":digest(neg), "trade_sha256":digest(actual),
        "scope":"DURABILITY_NEGATIVE_BASIC_TRADE_PASS", "production_approved":False,
        "remaining":["payout cap/cooldown and provider drift", "full crash recovery", "Bedrock gameplay", "load/performance"]}
    out = actual.parent/"rc9-qualification-summary.json"
    save_new(out,summary)
    print("RC9_BASIC_QUALIFICATION_PASS; NOT PRODUCTION APPROVAL")
    print("EVIDENCE: "+str(out)+" SHA256="+digest(out))

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("mode", choices=("pin","run"))
    p.add_argument("--inputs",type=Path,required=True)
    p.add_argument("--economy",type=Path,default=ROOT/"build/libs"/ECO)
    p.add_argument("--professions",type=Path,required=True)
    p.add_argument("--economy-sha256",required=True)
    p.add_argument("--professions-sha256",required=True)
    p.add_argument("--manifest",type=Path,required=True)
    p.add_argument("--manifest-sha256")
    p.add_argument("--target",type=Path)
    p.add_argument("--player")
    p.add_argument("--confirm-isolated",action="store_true")
    p.add_argument("--accept-eula",action="store_true")
    a=p.parse_args()
    try:
        for h in (a.economy_sha256,a.professions_sha256):
            need(re.fullmatch(r"[0-9a-f]{64}",h), "Expected lowercase SHA256")
        if a.mode=="pin": pin(a)
        else:
            need(a.target is not None and a.player is not None and
                 re.fullmatch(r"[0-9a-f]{64}",a.manifest_sha256 or ""), "Run requires target, player and reviewed manifest hash")
            run(a)
        return 0
    except Exception as e:
        print("RC9_QUALIFICATION_FAIL: "+str(e),file=sys.stderr)
        return 1
if __name__ == "__main__":
    sys.exit(main())
