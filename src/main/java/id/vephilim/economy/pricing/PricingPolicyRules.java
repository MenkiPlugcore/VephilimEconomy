package id.vephilim.economy.pricing;

import java.util.regex.Pattern;

/** Shared strict pricing configuration and existing manager policy bounds. */
final class PricingPolicyRules {
   private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,48}");
   private PricingPolicyRules() {}

   static boolean validId(String value) { return value != null && ID.matcher(value).matches(); }
   static boolean bool(Object value, boolean fallback, String field) {
      if (value == null) return fallback;
      if (value instanceof Boolean b) return b;
      throw new IllegalArgumentException(field + " must be a boolean");
   }
   static int integer(Object value, int fallback, String field) {
      if (value == null) return fallback;
      if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
         long n = ((Number) value).longValue();
         if (n >= Integer.MIN_VALUE && n <= Integer.MAX_VALUE) return (int) n;
      }
      throw new IllegalArgumentException(field + " must be an integer");
   }
   static double number(Object value, double fallback, String field) {
      if (value == null) return fallback;
      if (value instanceof Number n && Double.isFinite(n.doubleValue())) return n.doubleValue();
      throw new IllegalArgumentException(field + " must be a finite number");
   }
   static boolean validStability(int quote, int delta, int reversal) {
      return quote >= 1 && quote <= 3600 && delta >= 1 && delta <= 2304 && reversal >= 0 && reversal <= 600;
   }
   static boolean validPolicy(double target, double sensitivity, double min, double max) {
      return Double.isFinite(target) && Double.isFinite(sensitivity) && Double.isFinite(min) && Double.isFinite(max)
         && target >= 0.05 && target <= 0.95 && sensitivity >= 0 && sensitivity <= 5
         && min > 0 && min <= 10 && max >= min && max <= 10;
   }
   static boolean managerAllowed(String field, double before, double target) {
      if (!Double.isFinite(before) || !Double.isFinite(target)) return false;
      return switch (field) {
         case "target-stock-ratio" -> target >= 0.2 && target <= 0.8 && Math.abs(target - before) <= 0.10000010000000001;
         case "sensitivity" -> target >= 0 && target <= 1.5 && Math.abs(target - before) <= 0.2500001;
         case "min-multiplier" -> target >= 0.5 && target <= 1 && Math.abs(target - before) <= 0.2500001;
         case "max-multiplier" -> target >= 1 && target <= 2 && Math.abs(target - before) <= 0.2500001;
         default -> false;
      };
   }
}
