# RoyalPanel recovery baseline

Recovered from the owner-supplied 1.1.0-RC1 artifact. Original Maven metadata remains 1.0.0-RC4. Decompilation plus five local variable collision fixes in three files; no intentional business-logic change.

- Original artifact SHA-256: `783ca57a1f507cc2cba787accdc8b52047f543805e653e071a92dc126c2d90b0`
- Qualified source ZIP SHA-256: `dcc6a5c0fd1fbd285b47cec584382857cd0b4e05d93c68e7941abbc37dcda1f0`
- User-reported rebuilt artifact SHA-256: `3f7246613aa14e54e0333e3f99f7b9753e2aec4a53171589dcded88739fa4539`
- User-reported Maven build: PASS, 49 Java sources; 129 expected and actual classes; no resource mismatches; no tests; runtime NOT_RUN.
- Independently checked qualified source against previous Build Kit and Fix01 fingerprints. Five runtime resources match original JAR byte-for-byte; Maven metadata separately verified by prior package verifier.

Rebuild with `mvn -B -ntp clean package` and `python verify-recovery.py`. Inventory equivalence is not behavioral equivalence. Do not deploy without staging qualification. This is the recovery branch, not production approval.
