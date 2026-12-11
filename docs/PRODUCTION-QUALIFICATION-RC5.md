# RC5 — Staging qualification and release engineering

Source baseline: RC4 68afbfa900777a3ffd36984a8aec86b7c6d9c72a, user-reported build PASS
(8 migration, 29 receipt, 29 hardening checks). RC5 changes the version and
release tooling, not transaction semantics. AruAPI remains pinned at 1.0.0.

## Local staging package (Java 21, Gradle 8.12.1, Python 3.10+)

Use a clean checkout of release/1.2.0-rc5. Supply ARU_PACKAGES_USER and
ARU_PACKAGES_TOKEN through the environment (read:packages only).
Run python scripts/qualify_production.py. It runs the full clean Gradle build
with all existing verification tasks, validates explicit PASS markers, checks
the source checkout is unchanged, binds the JAR checksum to the build log,
runs package verifier negative tests, and exports under build/qualification.
The ZIP includes the exact candidate JAR, original license, runtime procedure,
build evidence, unfilled runtime matrix, and member SHA-256 manifest.
No secrets or live data are intentionally packaged. Build output remains local
(redacts the exact supplied token); inspect before sharing the log.
Verify ZIP separately with python scripts/qualify_production.py --verify-package PATH.
Provide --expected-sha256 with the trusted digest to verify transfer integrity.
The manifest alone is not proof of authenticity, provenance or runtime safety.

## Mandatory isolated runtime gates

Never perform fault injection or economy experiments against production.
Use Paper 1.21.11 / Java 21, the actual deployment Vault provider, Citizens,
permissions plugin, and representative plugin set. Record all versions and
SHA-256s, including the candidate JAR, server JAR, dependencies, and fixture
snapshot. Stop the isolated server before copying files. Use anonymized or
synthetic player data and a separate Vault/Citizens datastore, not production
credentials, endpoints, Discord webhooks or shared databases.

Fill the included runtime matrix with measured results and evidence paths/hashes
for each gate. No gate may be declared PASS from the build alone.

1. startup_shutdown: boot fresh and existing native data, plugin enabled, AruAPI
   READY, no unexpected errors; /veconomy doctor and /veconomy safety status;
   verify clean stop and stock persistence after restart.
2. migration: offline copy of legacy fixture with shops, stock, pricing, discounts,
   governance, pending journal, license and NPC bindings; compare original tree
   unchanged, new tree expected; restart without recopy. Conflicting target,
   missing stock, stale stage and both plugin JARs must refuse unsafe startup.
3. transaction: known balance/inventory/stock fixture; BUY/SELL and bulk,
   exact delta, actual effective price, successful receipt; reject insufficient
   funds/items/stock, full inventory, max stock and stale price, no receipt on
   failure. Check journal cleanup, audit, restart and no duplicate value.
4. anti_dupe: rapid clicks, shift/number/offhand/drag, close/reopen, two players,
   callback reentry across players/listings, quit/rejoin during deferred action.
   Check conserved money/item/stock, single commit and no stale service use.
5. fault_recovery: isolated fault harness or controlled test doubles at each
   journal/withdraw/deposit/inventory/stock/finalization stage; record exact
   deltas and safety stop. Crash/restart with .tmp/.yml and malformed journal,
   verify evidence retained and trading blocked. No unlock until explicit
   reconciliation and evidence archive. Test provider change and denied unlock.
   Do not intentionally corrupt production data; fault harness not shipped here.
6. pricing_discount: fixed and dynamic quotes, personal discount, stale GUI
   price, churn guard and reload; compare to expected business policy,
   actual Vault deltas and stock.
7. royalpanel_governance: shop CRUD, listing/category editor, NPC binding, market
   events, pricing, discount, quotas, approval, admin audit. Verify permission
   manager explicit deny and native/legacy nodes, nonadmin access, revoked
   permission during deferred action, quit/rejoin. Confirm original license
   fingerprint and behavior; never remove or bypass license safeguards.
8. receipt_api: valid BUY/SELL committed UUID and total, read-only lookup,
   forged/expired/replayed ID rejection at consumer, no receipt on rejected or
   rolled-back transaction. Verify provider identity, bounded queue and cache,
   slow/failing/missing consumer, no duplicate payouts. Merchant stays OFF until
   separate consumer qualification; use a controlled test consumer if available.
9. performance: capture matched baseline and candidate with representative
   shop/stock sizes, same hardware/plugins/load; idle 5 min and trading 15 min
   at declared player/concurrency target. Record median/p95/p99 MSPT, TPS,
   heap before/after, GC and disk latency, receipt drops. Suggested provisional
   target p95 MSPT <= 50 ms and <= baseline + 5 ms, zero unexplained receipt drops
   at supported load, no unbounded memory growth or unexpected exceptions.
   Operator must agree workload and thresholds before run; not a measured claim.
10. rollback: restore complete consistent stopped-server snapshot in isolation:
    data folders, external license marker, Vault balances/store, Citizens and
    permissions storage. Check fingerprints and business invariants. Never
    restart old JAR against stale legacy data after new trades.

Runtime test consumers, fault injection fixtures and load generators are not
provided by this package; those are outstanding environment-specific work.
A missing gate, unexpected exception, unverified backup or unexplained
inconsistency blocks stable release. A human reviewer must approve measured
results for the exact candidate hash. This script intentionally cannot mark a
candidate production-ready or publish/deploy to any server.

## Deployment decision

The STAGING ZIP is for an isolated server only. Do not install the legacy and
renamed JARs together. Take a verified coordinated backup before any real
upgrade. Do not simply restore an old JAR after live trades. Main remains
unchanged until independent runtime evidence and release approval.
