# RC3 — Transaction API V1

Baseline RC2: 1fef53b4813bccd1a986e448f8bb8df079dbb2af. AruAPI 1.0.0 remains pinned.

## Wire contract
Host VephilimEconomy, capability vephilim.economy, major 1, owner/main thread only.
Use PaperBridge.request("VephilimEconomy", "call", "vephilim.economy", 1, Map.of("operation","status")).
Use operation=receipt and transaction=<canonical original UUID> for authoritative recent receipt lookup.
Bridge envelope status=OK is not a business success: require data.state=COMMITTED.
Topic vephilim.economy.committed, major 1. EventBus publisher VephilimEconomy.
Event ID is NOT the transaction ID. Use payload.transaction for durable consumer deduplication.
Fields: transaction, player, world (UUIDs); shop, listing, material, type (BUY/SELL);
amount, unit-price, total, stock-before, stock-after; committed-at (UTC Instant);
provider-plugin and provider-name (actual startup Vault registration).
All wire values are strings. Compare the entire event payload to the receipt lookup
and require the same live Vault registration on the consumer side before reward.
Local plugins are trusted; the bridge is not a security boundary against malicious installed code.
No public operations for balance mutation, stock mutation, or receipt creation.

## Delivery
Receipt is enqueued on the two successful return paths after stock persistence,
journal completion and existing success audit. No consumer callback inside transaction locks.
Main-thread dispatch, max 16 receipts per tick, only VephilimProfessions receives notification in RC3.
Other trusted plugins can query known receipt UUIDs; additional push recipients require a later explicit configuration.
Queue 256, recent cache 1024, TTL 30 seconds; no disk persistence, no retry or historical replay.
Overload, missing consumer, restart, clock movement or provider change may drop receipts.
Provider change closes the feed until restart; original shop behavior is unchanged.
EventBus callbacks are synchronous and a slow consumer may still affect tick latency.
Notification failure does not reverse the already-committed transaction.
Consumer must independently enforce profession, world, currency, payout limits and transaction ledger.
No reward enabled by this producer. Existing RoyalPanel features and data resources unchanged.
Plugin descriptor version intentionally changed; remaining resource hashes stay pinned.

## Qualification
Run gradle --no-daemon clean build verifyAruSdk verifyEconomyJar verifyMigration verifyTransactionApi.
Pure self-test checks validation, BUY/SELL payloads, duplicate rejection, TTL, queue and cache bounds,
read-only behavior, invalid requests and thread confinement. It does not execute Paper transaction
rollback branches. Staging must prove successful and failed BUY/SELL, actual discounted total,
reload, provider replacement, restart, duplicate consumer delivery and callback failure isolation.
Runtime equivalence and performance remain unqualified.
