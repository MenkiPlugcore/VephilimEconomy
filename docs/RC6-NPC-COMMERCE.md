# 1.2.0-RC6 — NPC Commerce (batches 1–2)

Development candidate only; not production approved.

Batch 1 operator build: b34083c, reported 77 assertions/scenarios passed (29 hardening, 8 migration, 11 shop view, 29 receipt API). JAR SHA256 474277c0c00086899dc39286e183c65a8f79e6c59f99f01e5ffb0493fa75349a. No actual trade runtime approval.

Batch 2: large trade confirmation in existing NPC inventory. Small trades unchanged. Optional existing config.yml overrides (no bundled resource/schema change):

```yaml
shop-confirmation:
  minimum-total: 10000.0
```

0 disables confirmation; negative/nonfinite values fall back to 10000. Applies to BUY and SELL, including bulk, at or above the displayed total. First click arms confirmation only. Same listing/direction/quantity/quote must be clicked again between 600 ms and less than 5 seconds. Different intent replaces pending confirmation; other inventory clicks/drag, refresh or closing the view invalidate it. The original transaction service remains authoritative for live price, permissions, stock, inventory, provider and safety checks. This is accidental-click protection, not an anti-bot control.

Build with `gradle --no-daemon clean build` in the separate RC6 worktree. Expected shop view self-test now 24 checks. Preserve existing RC5 artifacts/evidence. The RC5 pinned actual trade harness is historical; new runtime qualification must explicitly pin the final candidate and rerun relevant regression scenarios. Test actual BUY/SELL, rejected trade, large-trade confirmation/expiry, reload, provider drift, restart and payout before production. No test-only probe in production.
