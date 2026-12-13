package id.vephilim.economy.market;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Event-only modifier; preserve final 0.25–4 bounds without intermediate saturation. */
final class MarketEventRules {
   private static final BigDecimal MIN = BigDecimal.valueOf(0.25);
   private static final BigDecimal MAX = BigDecimal.valueOf(4.0);
   private MarketEventRules() {}
   static double combinedMultiplier(List<Double> factors) {
      if (factors.isEmpty()) return 1.0;
      if (factors.size() == 1) {
         Double factor = factors.getFirst();
         validateFactor(factor);
         return factor;
      }
      List<Double> ordered = new ArrayList<>(factors);
      for (Double factor : ordered) {
         validateFactor(factor);
      }
      ordered.sort(Double::compare);
      BigDecimal product = BigDecimal.ONE;
      for (double factor : ordered) product = product.multiply(BigDecimal.valueOf(factor), MathContext.DECIMAL128);
      return product.max(MIN).min(MAX).doubleValue();
   }
   private static void validateFactor(Double factor) {
      if (factor == null || !Double.isFinite(factor) || factor < 0.25 || factor > 3.0)
         throw new IllegalArgumentException("invalid event multiplier");
   }
   static boolean active(boolean enabled, Instant start, Instant end, Instant recorded, Instant now) {
      return enabled && recorded == null && !now.isBefore(start) && now.isBefore(end);
   }
   static boolean expired(boolean enabled, Instant end, Instant recorded, Instant now) {
      return enabled && (recorded != null || !now.isBefore(end));
   }
}
