# RC5.3B1 — Candidate durability preflight

RC5.3A reported two four-boot negative passes (280 check executions):
f9f54c9102f1838850718708bc4d4ab5fae7e227af3df5795766b430634ae91f
and 2f4797e4c54330581665b3693a061424f313e5582ead2cddb1f5a56da5eee837.
These are operator-reported hashes, not independently acquired evidence files.
Economy RC5 and Professions RC3.3.1 remain unchanged.

Gate B1 checks the exact relocated SDK TransactionLedger, HourlyBudget and
JournalAudit loaded from the hash-pinned Professions JAR without Bukkit.
Two independent JVM processes exercise directory fsync, intent/result creation,
single synthetic callback, duplicate and conflict denial, persisted cap,
reopen, unresolved intent and startup audit rejection. 25 check executions.
The APPLIED marker is for a synthetic callback only: no Vault, no Paper, no money.
Run on the actual intended filesystem, with the same Java 21 distribution and
service-account permissions as staging. Use an existing isolated staging
directory, not a real server data directory. No Gradle or PAT required.
Run:
python scripts/durability_preflight.py --target PATH --confirm-isolated
Override --professions PATH to the exact RC3.3.1 JAR if needed.
The test creates a unique directory and retains synthetic unresolved evidence;
never copy these records into production. No deletion or automatic retry.
Unsupported fsync must fail; do not remove force calls or bypass the ledger.
A PASS confirms API operations on that filesystem, not proof of power-loss
durability or correctness of a live Vault payment. Linux native filesystem
may be required; WSL /mnt/c is not equivalent to Linux native storage.
If the target differs from the actual server filesystem, repeat there.

## RC5.3B2 next gate (not implemented by this preflight)
Use a real online Java staging player and a fresh isolated Paper server with
the pinned artifacts, Vault, EssentialsX and Citizens. Before enablement record
actual Vault registration plugin/name from RC5.3A, filesystem preflight evidence,
isolated config, account UUID, world and shop. Enable payouts and native adapter
only in staging, allowlist the fixture world and shop, choose Merchant, configure
minimum purchase 100 / fixed reward 10, and control price/discount to obtain
a real effective total of 100. Start with synthetic balance 1000.
Observe actual committed BUY through the normal NPC GUI and verify balance 910,
inventory +1, stock -1, corresponding receipt and exactly one APPLIED ledger
record. SELL must produce no Merchant reward. Rejected purchase must have no
committed receipt. Duplicate event tests require same real transaction UUID,
not a fabricated committed producer receipt. Test cap, cooldown, provider drift,
restart persistence, error recovery, and actual client/GUI restrictions separately.
Retain log and snapshots; avoid repeating uncertain transactions or modifying
production accounts. No production approval.
