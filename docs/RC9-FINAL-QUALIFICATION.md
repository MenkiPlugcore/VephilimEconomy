# RC9 — Optimization and final qualification candidate

Pair Economy 1.2.0-RC9 with Professions 0.1.0-RC3.5 (source 3e21ba5e7ed243d3031d3fa5e65b23484135c26e). RC8 and RC3.4 build evidence is recorded in RC8 documentation. No gameplay or production approval. Scope: optimize fingerprint hexadecimal rendering (same SHA256 text), avoid computing unavailable BUY/SELL quote in shop rendering, and fast path for one validated event factor. Existing price bounds, transaction, ledger and permission semantics retained; no performance measurement yet. Added 6 market event assertions, expected 290 Economy checks. Both Gradle builds and test-only probes required. Do not deploy the probes.

## Consolidated qualification
Build Economy with `gradle --no-daemon clean build integratedProbeJar tradeProbeJar`; build Professions with `gradle --no-daemon clean build`. Record both artifact SHA256 values. Run `python3 scripts/qualify_rc9.py --help` from the RC9 checkout. Historical standalone scripts retain RC5 pins and cannot qualify this version. New wrapper binds the explicitly approved RC9/RC3.5 hashes, both probe hashes, Paper, Vault, Citizens and Essentials in a new manifest. Use trusted isolated inputs (paper.jar and plugins containing only the three dependency JARs).

First run mode `pin` with --inputs, --professions, --economy-sha256, --professions-sha256, --manifest (new file). Optional --economy defaults to the RC9 build output. Review manifest hashes against trusted artifacts before proceeding. Mode `run` takes the same inputs, --manifest-sha256, --target (existing native Linux isolated directory, NOT /mnt), --player (exact Java username), --confirm-isolated and --accept-eula (read Minecraft EULA first). The orchestrator runs durability preflight, four isolated negative boots and then a fresh real GUI trade server; it stops on failed checks. It does not claim all release gates pass. No production credentials/configuration, no port forwarding/tunnel; local trusted offline client only, localhost bind. If local client cannot connect, stop; never expose the offline server.

## Actual GUI trade checkpoints
1. Read CONNECT line, join exact chosen username Java 1.21.11 using localhost. Console: op USERNAME. In-game: /npc create QualificationMerchant (note ID). Console: cve shop bind qual ID; cve shop enable qual. Check cve doctor and professionadmin status.
2. In game: /profession choose merchant. Console: gamemode survival USERNAME; clear USERNAME; eco set USERNAME 1000; deop USERNAME. Require payout READY, vault=true and trading=READY. No admin changes after baseline.
3. Console: vqual baseline. Require TRADE_CHECKPOINT_PASS baseline.
4. Right-click NPC, left-click bread once. Wait ~2s, console vqual buy within 30 seconds. Expected balance 910, bread 1, stock 19.
5. Right-click bread once (SELL), wait ~2s, console vqual sell within 30 seconds. Expected balance 950, bread 0, stock 20.
6. Right-click bread again with zero bread, wait ~2s, console vqual reject. Expect unchanged balance, stock and payout. Stop cleanly. Any failure: stop and preserve evidence; no trade retries.
7. Require ACTUAL_TRADE_PAYOUT_PASS and RC9_BASIC_QUALIFICATION_PASS, preserve manifest, evidence JSON and logs. Neither marker is production approval.

## Remaining final release gates
Actual provider drift, safety lock and recovery, payout cap/cooldown, full crash/restart reconciliation, multi-player load and observed performance, Java/Bedrock end-to-end and staff governance checks remain. The basic qualification runner is not yet executed against RC9 and does not implement these remaining scenarios. Never use RC5 evidence to approve RC9. No automatic replay of uncertain payments. Production release requires successful evidence on exact deployable artifacts; any version/code change requires re-pinning and requalification.

## Operator build evidence — RC9 / RC3.5

Economy tested source baseline 20eaa6569709511cf9c05a028d760ae96b4c1209 (branch head before documentation-only closure; operator excerpt does not print Economy HEAD). Build successful, 26 tasks (25 executed, 1 up-to-date); receipt self-test 40 checks visible. Operator Get-FileHash SHA256: `3a3e55611062f975dd2f03ed5d973d99c1905c54d96c81878d42520874ff6189`. Full 290-check log not supplied.

Professions source 3e21ba5e7ed243d3031d3fa5e65b23484135c26e; SDK/JAR PASS, build successful, 9 tasks (8 executed, 1 up-to-date). Build and Get-FileHash SHA256 agree: `f46e6b1112825e278c15c538429566cd57871986fefd66d4f0afdc8cddc3688d`.

Static build scope closed. Preserve exact JARs, do not rebuild for pinning. New manifest, reviewed dependency/probe hashes and RC9 runtime evidence required. No production approval.
