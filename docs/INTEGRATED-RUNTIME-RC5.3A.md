# RC5.3A — Integrated runtime negative qualification
Harness-only branch based on RC5.1. Keep exact Economy RC5 and Professions
RC3.3.1 JARs; do NOT clean/rebuild either candidate. Both hashes pinned in
scripts/integrated_runtime.py. Separate probe only, never deploy it.
Use existing VephilimRuntimeInputs with Paper 1.21.11, Vault, EssentialsX,
Citizens; no production configs/data or extra economy/profession JARs.
Loopback is not outbound network isolation; use isolated VM and trusted
dependencies/caches. Read Minecraft EULA before confirming.
Run gradle --no-daemon integratedProbeJar, then
python scripts/integrated_runtime.py --self-test, then
python scripts/integrated_runtime.py --inputs PATH --confirm-isolated --accept-eula.
Default Professions path is sibling VephilimProfessions/build/libs; override
with --professions PATH if required. Four stopped-server phases: packaged
default OFF; legacy flags without merchant-adapter (INVALID_CONFIG); native-v1
subscription READY; restart native config. Global economy.enabled remains false.
No player connects; no balance mutation.
Probe verifies producer/consumer read-only APIs, actual Vault registration owner
and provider name, Essentials enabled, state/counters, synthetic nonexistent
transaction notifications (duplicate event UUID, same tx new event UUID,
wrong publisher, malformed total), zero queued payout, no ledger records,
unchanged idle stock. Private status inspection is test-only; public wire
ABI used for events. DELIVERED means callback invocation, not payment.
Same-tx-new-event negative with payouts OFF is not durable dedup proof.
Unknown receipt checked independently; no claim consumer authoritative lookup
or final payout guard ran. No real BUY/SELL, balance mutation, ledger fsync,
provider drift, rollback, GUI, fault or load test. Evidence and logs under
build/runtime-qualification/integrated-*. Any failure stops sequence.
Next gate: actual online staging player, authorized NPC GUI, exact Vault
balance/inventory/stock deltas, one BUY reward, SELL no reward, failure no
receipt, durable replay, restart, provider drift. Directory fsync used by
ledger and budget may fail on Windows; do not bypass. Qualify target OS and
filesystem. RC5.3A keeps global payouts OFF. No production approval.

## RC5.3A diagnostic follow-up
User-reported default and legacy boot PASS; native merchant_initial_state FAIL.
Probe now records actual/expected state, effective fixture config from disk,
and consumer-side bridge status after startup on mismatch. No gate relaxed.
Post-startup bridge status does not by itself prove startup readiness.

## RC3.3.1 requalification
Previous RC3.3 failed native startup with BRIDGE_UNAVAILABLE; post-startup bridge was READY. Consumer fix commit 7d5a9552722dbce7814c3efb6ca9b4286fb59030, user-reported build PASS, SHA-256 97e4fec4b8771dc6644facdd58fe06e7c264ebe78325e6cb91b73d63bd8dffd3. Harness pins this new digest and version; probe at tick 220 allows bounded startup to reach terminal state. Require exactly one native subscription readiness log in native/restart and zero in default/legacy. All original gates remain. All four phases must rerun; prior evidence is historical. Runtime not yet verified.
