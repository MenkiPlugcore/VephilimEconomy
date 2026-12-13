# 1.2.0-RC7 — Market & Pricing Finalization

Batch 1: safe adjusted-price rounding. Shared MarketPriceMath preserves existing Math.round cents semantics for ordinary nonnegative values and rejects negative, nonfinite or scaled-cent overflow values with NaN rather than silently saturating to Long.MAX_VALUE. Both dynamic/event pricing and player discounts use the shared rule. Existing GUI finite-quote and transaction finite-total checks remain authoritative; this does not impose a general maximum on static prices. No pricing policy or resource default changes. 21 new pure checks, expected aggregate 148 checks. Full Gradle build pending. No Paper/Vault runtime approval.

Remaining: market sample persistence and churn lifecycle, event multiplier stacking and expiry, governance and pricing configuration, diagnostics and integrated regression. Final runtime must pin the final JAR, verify actual trade, profession payout and recovery; do not use RC5 evidence as final approval.
