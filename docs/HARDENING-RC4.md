# RC4 — Targeted transaction and recovery hardening

Baseline RC3 e332f151d6d9473a5ff2c6bbf96e55096fd9759a (reported build PASS).
AruAPI stays at 1.0.0. Existing price, discount, governance, stock formats,
license and configuration resources remain unchanged except the plugin version.

- Thread check precedes any Bukkit player, inventory, pricing, journal or audit access.
- Main-thread single active transaction gate rejects nested calls across players and listings.
  Cooldown uses monotonic time; quit cannot release in-flight ownership.
  Reload and safety unlock reject while transactions are active. Closed old services deny new transactions.
- Provider identity is checked before mutation. Provider change enters safety stop on
  the next attempted trade and requires a restart and explicit reconciliation.
- Unexpected nonfatal runtime/linkage exception trips safety stop; no blind retry.
  Success audit exceptions are logged without reversing successful transaction.
- Journal scans no longer delete temporary evidence. Both .tmp and .yml files count;
  invalid UUID/stage, inaccessible directory and nonregular evidence fail closed.
  Explicit archive copies and verifies evidence before deleting originals.
- Receipt delivery stops initiating additional callbacks once a soft 1ms budget
  is exceeded (max 16 per tick). One slow callback cannot be preempted.
- RoyalPanel session generations use a sequence across logouts, preventing stale
  deferred actions from matching a new session generation.

## Intentional limitations
Busy/off-thread attempts return generic failure results instead of computing
a quote/audit, and invalid amounts may consume cooldown. Gate covers this
transaction service, not all possible side effects of arbitrary installed plugins.
Synchronous disk I/O and Vault calls remain; no TPS/latency claim or durability
guarantee for power loss. Journal archive copy verification is not fsync.
Existing crash consistency, inventory failure branches, governance authorization,
discount/dynamic pricing, and permission-manager behavior require runtime testing.
No automatic production deployment; no change to Merchant consumer yet.

## Qualification
gradle --no-daemon clean build verifyAruSdk verifyEconomyJar verifyMigration verifyTransactionApi verifyHardening
Pure self-test checks gate ownership, reentry, close, monotonic cooldown, quit
and journal filename classification. Not a Paper transaction/fault-injection test.
RC5 must exercise real transactions, callback reentry, provider switch,
pending .tmp/.yml recovery, failure injection, migration, pricing, RoyalPanel,
permissions and measured tick impact before production release.
