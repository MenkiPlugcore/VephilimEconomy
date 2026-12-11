# RC5.1 — Isolated Paper runtime smoke harness

This is a harness-only branch based on RC5 feae2907d197b688303776c5f8ef53380e5a65b2.
Do not rebuild the qualified candidate: use exact RC5 JAR SHA-256
66c3c0a6f63216b12f63e4aa951312a9094fa77f4e07e4c73603a2a411f21989.
The test-only probe is built separately with Gradle runtimeProbeJar (no clean).
It is not in the candidate JAR, and must never be installed in production.

## Input setup
Use an isolated local VM or equivalent test environment; verify no access to
production databases, files, webhooks, networks or credentials. Paper may need
to download libraries on first boot. Use trusted prewarmed caches or controlled
network access; loopback binding is NOT outbound network isolation.
Read Minecraft EULA before accepting: https://www.minecraft.net/eula .
Create a new input folder with paper.jar (Paper 1.21.11), plugins/Vault.jar,
plugins/Citizens.jar, the real deployment economy provider JAR and any required
trusted dependencies. No configuration directories, production data, old/new
economy JARs, or VephilimProfessions in this folder.
Use freshly generated local storage or a controlled test provider; if the real
provider requires a database, configure an isolated test setup separately.
The harness does not provision external services or download plugin binaries.

## Commands
- gradle --no-daemon runtimeProbeJar
- python scripts/runtime_smoke.py --self-test
- python scripts/runtime_smoke.py --inputs PATH --confirm-isolated --accept-eula

The harness verifies the exact candidate digest, copies only JARs into a new
directory under build/runtime-qualification, binds Paper to loopback with
whitelist and no RCON, query or online auth, and starts Java 21 twice.
It uses a nonce-bound report, rejects unexpected probe states, verifies actual
candidate enabled, doctor has no FAIL, receipt capability READY, unknown UUID
and mutation operations rejected, off-thread bridge rejection, safety state OK,
clean stop and idle stock semantic fingerprint unchanged on restart.
Each run retains logs and evidence. No player is joined and no trade is made.
If default data contains active NPC bindings or required provider is unavailable,
doctor/boot may fail; investigate rather than overriding the gate.
Stop is sent through stdin even after probe failure; timeout may require kill
of the isolated JVM. No production server is stopped.
Results are partial smoke evidence, not complete startup_shutdown or receipt_api
gate approval. Doctor warnings are reported, not automatically resolved.
No actual BUY/SELL, NPC gameplay, fault injection, legacy migration, permission
checks, load/latency tests, reward payouts or rollback are exercised. These
remain required under PRODUCTION-QUALIFICATION-RC5.md.
