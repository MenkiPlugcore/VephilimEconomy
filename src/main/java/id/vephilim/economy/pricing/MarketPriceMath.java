package id.vephilim.economy.pricing;

/** Shared currency rounding for adjusted prices; preserve ordinary legacy rounding. */
public final class MarketPriceMath {
   private MarketPriceMath() {}

   public static double roundCurrency(double value) {
      if (!Double.isFinite(value) || value < 0.0) return Double.NaN;
      double cents = value * 100.0;
      // Math.round silently saturates at Long.MAX_VALUE. Do not turn a huge
      // adjusted price into an unrelated finite price that can be traded.
      if (!Double.isFinite(cents) || cents >= 0x1.0p63) return Double.NaN;
      return Math.round(cents) / 100.0;
   }
}
