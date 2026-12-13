package id.vephilim.economy.pricing;

import java.util.regex.Pattern;

/** Pure validation and sampling rules; YAML and filesystem IO stay in the repository. */
final class MarketStateRules {
   private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,48}");
   private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{64}");
   private MarketStateRules() {}

   static boolean recoveryRequired(boolean primary, boolean temporary, boolean backup) {
      return temporary || (!primary && backup);
   }
   static boolean validId(String id) {
      return id != null && ID.matcher(id).matches();
   }
   static boolean integral(Object value) {
      return value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long;
   }
   static boolean validSample(String shop, String listing, int stock, double multiplier, String fingerprint, long at, long count) {
      return validId(shop) && validId(listing) && stock >= 0 && Double.isFinite(multiplier)
         && multiplier > 0.0 && multiplier <= 10.0 && fingerprint != null && FINGERPRINT.matcher(fingerprint).matches()
         && at >= 0 && count >= 1;
   }
   static MarketStateRepository.Sample selectSample(MarketStateRepository.Sample existing, String shop, String listing,
      int stock, double multiplier, String fingerprint, long now, long cooldown, int delta) {
      if (existing != null && !shouldResample(!existing.fingerprint().equals(fingerprint), existing.sampledAtMillis(),
         now, existing.sampledStock(), stock, cooldown, delta)) return existing;
      return new MarketStateRepository.Sample(shop, listing, stock, multiplier, fingerprint, now,
         existing == null ? 1L : nextCount(existing.sampleCount()));
   }

   static long nextCount(long count) {
      return count == Long.MAX_VALUE ? count : Math.max(1L, count + 1L);
   }
   static boolean shouldResample(boolean policyChanged, long previous, long now, int previousStock,
                                 int stock, long cooldown, int delta) {
      if (policyChanged) return true;
      return now >= previous && now - previous >= Math.max(0L, cooldown)
         && Math.abs((long) stock - previousStock) >= Math.max(1, delta);
   }
}
