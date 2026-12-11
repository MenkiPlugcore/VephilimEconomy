from pathlib import Path
import zipfile, hashlib, json, sys
root=Path(__file__).resolve().parent
m=json.loads((root/'recovery-manifest.json').read_text(encoding='utf-8'))
jar=root/'target'/'CdrVephilimEconomy-1.0.0-RC4.jar'
if not jar.is_file(): sys.exit('FAIL: expected Maven artifact not found')
with zipfile.ZipFile(jar) as z:
    if z.testzip() is not None: sys.exit('FAIL: invalid JAR CRC')
    actual={n for n in z.namelist() if n.endswith('.class')}
    expected=set(m['original_class_entries'])
    missing=sorted(expected-actual); extra=sorted(actual-expected)
    mismatch=[n for n,h in m['runtime_resource_sha256'].items() if n not in z.namelist() or hashlib.sha256(z.read(n)).hexdigest()!=h]
    report={'jar_sha256':hashlib.sha256(jar.read_bytes()).hexdigest(),'expected_classes':len(expected),'actual_classes':len(actual),'missing':missing,'extra':extra,'resource_mismatches':mismatch,'runtime':'NOT_RUN'}
    (root/'recovery-jar-report.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
    print(json.dumps(report,indent=2))
    if missing or extra or mismatch: sys.exit('REVIEW REQUIRED: class inventory or resource difference; do not deploy')
    print('RECOVERY PACKAGE INVENTORY PASS (not behavioral equivalence or runtime approval)')
