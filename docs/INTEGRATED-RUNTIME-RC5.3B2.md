# RC5.3B2 — Actual staging NPC trade
B1 Linux native WSL reported 25/25 PASS, evidence SHA
44531216241b2adf2c58988bb9b97a8c31223208c33f34278a97ef655c569b8c.
Windows ledger constructor denied. No weakening of durability.
B2 uses exact RC5/RC3.3.1 artifacts and RC5.3A dependency hashes.
Separate test-only console observer, never install in production.
Build on Windows: gradle --no-daemon tradeProbeJar (no clean).
Run scripts/actual_trade_runtime.py on Linux with required inputs,
prior pinned evidence files, --player exact Java username, --confirm-isolated
--accept-eula. Same native filesystem as prior B1 evidence; no real server data.
Fresh offline-mode, whitelist one offline UUID, loopback-only, no RCON/query.
Offline mode is not identity authentication. Keep network isolated and only
allow trusted local client; do not tunnel, port-forward or expose server.
Paper may need trusted library downloads on first boot. No outbound isolation
guaranteed by loopback; do not reuse production credentials or configs.

## Operator procedure (one player, no other transactions)
1. Read printed port; join localhost from Java 1.21.11, exact chosen username.
   If WSL loopback is inaccessible, stop and investigate localhost forwarding;
   never change bind address to 0.0.0.0 or open firewall for this test.
2. Console: op USERNAME. In game: /npc create QualificationMerchant
   (Citizens prints ID; note it). Console: cve shop bind qual ID
   then cve shop enable qual. Check cve doctor and professionadmin status.
3. In game: /profession choose merchant. Console: gamemode survival USERNAME,
   clear USERNAME, eco set USERNAME 1000, deop USERNAME.
   Do not use admin commands to alter balance, inventory or stock after baseline.
   Verify payout READY, vault=true and trading=READY before starting.
4. Console: vqual baseline. Require TRADE_CHECKPOINT_PASS baseline.
5. Right-click NPC, left-click bread once (BUY), no shift-click. Wait ~2 seconds
   for payout completion, then immediately console vqual buy (within 30s of
   trade; real receipt cache TTL). Require PASS balance 910, bread 1, stock 19.
6. Right-click bread once in shop GUI (SELL; reopen NPC if needed). Wait ~2s
   then console vqual sell within 30s. Require PASS balance 950, bread 0, stock 20.
7. Right-click bread once again with zero bread, wait ~2s, console vqual reject.
   Require PASS unchanged balance/stock, no committed receipt or additional payout.
8. Console stop. Require ACTUAL_TRADE_PAYOUT_PASS and evidence hash.
   If any checkpoint fails, STOP, preserve evidence, do not repeat transaction.
   A checkpoint is terminal on failure; no rerun using the same data.

Observer verifies actual online non-op player, exact profession/world,
Vault provider object and name, actual balance and inventory, live stock,
producer audit and receipt IDs, consumer counters, actual ledger intent/result,
hourly budget, safety, doctor zero failures. The observer does not execute
trades, issue credits or create ledger records. Operator must do actual GUI.
No automatic replay or provider fault injection. The reject scenario expects
a real rejected SELL audit row; if GUI rejects before TransactionService,
investigate rather than claiming this checkpoint passed. A live receipt
expires after 30 seconds; checkpoint promptly and do not repeat uncertain trades.
Only first BUY/SELL/rejected SELL sequence; no anti-replay after real restart,
cap/cooldown, provider drift, load, full recovery, Bedrock or production approval.
