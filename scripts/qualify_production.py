#!/usr/bin/env python3
"""Build and export a STAGING candidate, never authorize production."""
import argparse
import datetime as dt
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import warnings
import zipfile

VERSION = "1.2.0-RC5"
BRANCH = "release/" + VERSION.lower()
JAR = "VephilimEconomy-" + VERSION + ".jar"
DOC = "docs/PRODUCTION-QUALIFICATION-RC5.md"
ROOT = Path(__file__).resolve().parents[1]
GATES = ("startup_shutdown", "migration", "transaction", "anti_dupe",
         "fault_recovery", "pricing_discount", "royalpanel_governance",
         "receipt_api", "performance", "rollback")
MEMBERS = {JAR, "LICENSE", "PRODUCTION-QUALIFICATION-RC5.md",
           "build-evidence.json", "runtime-evidence-template.json"}
MANIFEST = "manifest.json"
REQUIRED = ("ARUAPI_OFFICIAL_RESOLUTION_PASS", "VEPHILIM_ECONOMY_JAR_PASS",
            "MIGRATION_SELF_TEST_PASS (8 fixture scenarios;",
            "TRANSACTION_API_SELF_TEST_PASS (29 checks;",
            "HARDENING_SELF_TEST_PASS (29 checks;", "BUILD SUCCESSFUL")
LIMIT = 128 * 1024 * 1024

def require(condition, message):
    if not condition:
        raise ValueError(message)

def digest(data):
    return hashlib.sha256(data).hexdigest()

def json_bytes(data):
    return (json.dumps(data, indent=2, sort_keys=True) + "\n").encode("utf-8")

def read_json(data):
    def unique(pairs):
        out = {}
        for key, value in pairs:
            require(key not in out, "duplicate JSON key: " + key)
            out[key] = value
        return out
    return json.loads(data, object_pairs_hook=unique)

def template(jar_hash, commit):
    return {"version": VERSION, "commit": commit, "jar_sha256": jar_hash,
            "runtime": "NOT_RUN", "production_approved": False,
            "environment": {}, "reviewer": None,
            "gates": {key: {"status": "NOT_RUN", "evidence": [], "notes": ""}
                      for key in GATES}}

def make_package(path, payload):
    require(set(payload) == MEMBERS, "unexpected package members")
    manifest = {"schema": 1, "version": VERSION, "classification": "STAGING_ONLY",
                "files": {k: {"sha256": digest(v), "size": len(v)}
                          for k, v in payload.items()}}
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in sorted(payload.items()):
            archive.writestr(name, data)
        archive.writestr(MANIFEST, json_bytes(manifest))

def verify_package(path, expected_sha=None):
    path = Path(path)
    require(path.stat().st_size <= LIMIT, "package exceeds limit")
    package_hash = digest(path.read_bytes())
    if expected_sha is not None:
        require(re.fullmatch(r"[0-9a-fA-F]{64}", expected_sha) is not None
                and package_hash == expected_sha.lower(), "package checksum mismatch")
    with zipfile.ZipFile(path) as archive:
        infos = archive.infolist()
        require(len(infos) == len(MEMBERS) + 1
                and {i.filename for i in infos} == MEMBERS | {MANIFEST},
                "missing, duplicate or unexpected ZIP members")
        require(sum(i.file_size for i in infos) <= LIMIT, "uncompressed size limit")
        require(archive.testzip() is None, "ZIP CRC mismatch")
        m = read_json(archive.read(MANIFEST))
        require(m.get("schema") == 1 and m.get("version") == VERSION
                and m.get("classification") == "STAGING_ONLY", "manifest metadata mismatch")
        require(set(m["files"]) == MEMBERS, "manifest member mismatch")
        for name in MEMBERS:
            content = archive.read(name)
            require(m["files"][name] == {"sha256": digest(content), "size": len(content)},
                    "member integrity mismatch: " + name)
        evidence = read_json(archive.read("build-evidence.json"))
        runtime = read_json(archive.read("runtime-evidence-template.json"))
        jar_hash = digest(archive.read(JAR))
        commit = evidence.get("commit", "")
        require(isinstance(commit, str) and re.fullmatch(r"[0-9a-f]{40}", commit),
                "invalid commit")
        require(evidence.get("version") == VERSION and evidence.get("build") == "PASS"
                and evidence.get("jar_sha256") == jar_hash
                and evidence.get("runtime") == "NOT_RUN"
                and evidence.get("production_approved") is False,
                "build evidence mismatch")
        require(runtime == template(jar_hash, commit), "runtime template is not unqualified")
        return package_hash

def check_build_log(log, jar_hash):
    for marker in REQUIRED:
        require(any(line.strip().startswith(marker) for line in log.splitlines()),
                "missing build marker: " + marker)
    found = re.findall(r"(?m)^JAR SHA256=([0-9a-f]{64})\s*$", log)
    require(found and all(h == jar_hash for h in found), "JAR hash not bound to build log")

def self_test():
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        fake = b"fixture-not-a-real-plugin"
        h = digest(fake)
        commit = "a" * 40
        evidence = {"version": VERSION, "commit": commit, "jar_sha256": h,
                    "build": "PASS", "runtime": "NOT_RUN", "production_approved": False}
        payload = {JAR: fake, "LICENSE": b"test", "PRODUCTION-QUALIFICATION-RC5.md": b"test",
                   "build-evidence.json": json_bytes(evidence),
                   "runtime-evidence-template.json": json_bytes(template(h, commit))}
        good = root / "good.zip"
        make_package(good, payload)
        good_hash = verify_package(good)
        require(verify_package(good, good_hash) == good_hash, "valid transfer failed")

        def rejects(fn):
            try:
                fn()
            except (ValueError, KeyError, TypeError, zipfile.BadZipFile):
                return
            raise AssertionError("negative fixture unexpectedly accepted")

        rejects(lambda: verify_package(good, "0" * 64))
        tampered = root / "tampered.zip"
        with zipfile.ZipFile(good) as original, zipfile.ZipFile(tampered, "w") as out:
            for name in original.namelist():
                out.writestr(name, b"changed" if name == JAR else original.read(name))
        rejects(lambda: verify_package(tampered))
        duplicate = root / "duplicate.zip"
        shutil.copyfile(good, duplicate)
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(duplicate, "a") as out:
                out.writestr(JAR, fake)
        rejects(lambda: verify_package(duplicate))
        incomplete = root / "incomplete.zip"
        with zipfile.ZipFile(good) as original, zipfile.ZipFile(incomplete, "w") as out:
            for name in original.namelist():
                if name != "LICENSE":
                    out.writestr(name, original.read(name))
        rejects(lambda: verify_package(incomplete))
        false_approval = root / "false-approval.zip"
        altered = dict(payload)
        altered["runtime-evidence-template.json"] = json_bytes(
            dict(template(h, commit), production_approved=True))
        make_package(false_approval, altered)
        rejects(lambda: verify_package(false_approval))
        log = "\n".join(REQUIRED) + "\nJAR SHA256=" + h
        check_build_log(log, h)
        rejects(lambda: check_build_log(log, "0" * 64))
        rejects(lambda: check_build_log(log.replace("BUILD SUCCESSFUL", "BUILD FAILED"), h))
    print("QUALIFICATION_SCRIPT_SELF_TEST_PASS (package integrity and evidence guard fixtures)")

def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True).strip()

def run_gradle(gradle, args, token):
    command = [gradle, *args]
    # Windows Gradle distributions expose gradle.bat. Use fixed arguments only.
    if os.name == "nt" and Path(gradle).suffix.lower() in {".bat", ".cmd"}:
        require(not any(c in gradle for c in '%!&|<>^"'), "unsupported Gradle executable path")
        command = 'cmd.exe /d /s /c ""' + gradle + '" ' + " ".join(args) + '"'
    result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True, encoding="utf-8",
                            errors="replace")
    output = result.stdout.replace(token, "[REDACTED]")
    print(output, end="" if output.endswith("\n") else "\n")
    return result.returncode, output

def qualify():
    self_test()
    require(sys.version_info >= (3, 10), "Python 3.10+ required")
    require(git("rev-parse", "--abbrev-ref", "HEAD") == BRANCH, "wrong branch")
    require(not git("status", "--porcelain"), "working tree must be clean")
    commit = git("rev-parse", "HEAD")
    require(commit == git("rev-parse", "refs/remotes/origin/" + BRANCH),
            "local HEAD must match fetched origin branch")
    token = os.environ.get("ARU_PACKAGES_TOKEN", "")
    require(bool(token and os.environ.get("ARU_PACKAGES_USER")), "SDK credentials missing")
    gradle = shutil.which("gradle")
    require(gradle is not None, "Gradle not found")
    rc, version = run_gradle(gradle, ["--version"], token)
    require(rc == 0 and re.search(r"(?m)^Gradle 8\.12\.1\s*$", version),
            "Gradle 8.12.1 required")
    rc, log = run_gradle(gradle, ["--no-daemon", "--console=plain", "clean", "build",
            "verifyAruSdk", "verifyEconomyJar", "verifyMigration",
            "verifyTransactionApi", "verifyHardening"], token)
    out = ROOT / "build" / "qualification"
    out.mkdir(parents=True, exist_ok=True)
    (out / "build.log").write_text(log, encoding="utf-8")
    require(rc == 0, "Gradle failed; see build/qualification/build.log")
    jar_path = ROOT / "build" / "libs" / JAR
    jar = jar_path.read_bytes()
    h = digest(jar)
    check_build_log(log, h)
    require(git("rev-parse", "HEAD") == commit and not git("status", "--porcelain"),
            "source changed during build")
    with zipfile.ZipFile(io.BytesIO(jar)) as z:
        require(z.testzip() is None, "JAR CRC failure")
        descriptor = z.read("plugin.yml").decode("utf-8")
        require("name: VephilimEconomy" in descriptor.splitlines()
                and ("version: '" + VERSION + "'") in descriptor.splitlines(),
                "candidate descriptor mismatch")
        require(digest(z.read("META-INF/MENKIESTES-LICENSE.txt")) ==
                "404e9fde89c98ade3cbce360729500ee7801914fd18be47e28727bafad3989c3",
                "license fingerprint mismatch")
    sdk_report = ROOT / "build" / "aruapi-resolution.txt"
    require(sdk_report.is_file(), "SDK resolution report missing")
    evidence = {"schema": 1, "version": VERSION, "commit": commit,
                "built_at_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
                "gradle": "8.12.1", "build": "PASS", "jar_sha256": h,
                "sdk_resolution_sha256": digest(sdk_report.read_bytes()),
                "build_log_sha256": digest(log.encode("utf-8")),
                "checks": {"migration_scenarios": 8, "receipt_checks": 29, "hardening_checks": 29},
                "runtime": "NOT_RUN", "production_approved": False}
    runtime = template(h, commit)
    payload = {JAR: jar, "LICENSE": (ROOT / "LICENSE").read_bytes(),
               "PRODUCTION-QUALIFICATION-RC5.md": (ROOT / DOC).read_bytes(),
               "build-evidence.json": json_bytes(evidence),
               "runtime-evidence-template.json": json_bytes(runtime)}
    package = out / ("VephilimEconomy-" + VERSION + "-" + commit[:8] + "-STAGING.zip")
    temporary = package.with_suffix(".tmp")
    try:
        make_package(temporary, payload)
        package_hash = verify_package(temporary)
        temporary.replace(package)
    finally:
        temporary.unlink(missing_ok=True)
    (out / "build-evidence.json").write_bytes(json_bytes(evidence))
    (out / "runtime-evidence-template.json").write_bytes(json_bytes(runtime))
    (out / (package.name + ".sha256")).write_text(package_hash + "  " + package.name + "\n", encoding="ascii")
    print("STAGING_PACKAGE_VERIFICATION_PASS (integrity only; not authenticity or runtime approval)")
    print("JAR SHA256=" + h)
    print("PACKAGE SHA256=" + package_hash)
    print("EXPORTED: " + str(package))
    print("LOCAL BUILD & VERIFY PASS - runtime NOT_RUN; production_approved=false")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--self-test", action="store_true")
    mode.add_argument("--verify-package", type=Path)
    parser.add_argument("--expected-sha256")
    args = parser.parse_args()
    try:
        require(args.expected_sha256 is None or args.verify_package is not None,
                "--expected-sha256 requires --verify-package")
        if args.self_test:
            self_test()
        elif args.verify_package:
            h = verify_package(args.verify_package, args.expected_sha256)
            print("STAGING_PACKAGE_VERIFICATION_PASS (integrity only; not authenticity or runtime approval)")
            print("PACKAGE SHA256=" + h)
        else:
            qualify()
        return 0
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError,
            zipfile.BadZipFile, AssertionError) as error:
        print("QUALIFICATION_FAIL: " + str(error), file=sys.stderr)
        return 1

if __name__ == "__main__":
    sys.exit(main())
