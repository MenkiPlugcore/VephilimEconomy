package id.vephilim.economy.pricing;

public final class MarketPriceMathSelfTest {
   private static int checks;
   private static void check(boolean valid) {
      if (!valid) throw new AssertionError("Market price math check " + checks);
      checks++;
   }
   public static void main(String[] args) {
      check(MarketPriceMath.roundCurrency(0) == 0);
      check(MarketPriceMath.roundCurrency(1.234) == 1.23);
      check(MarketPriceMath.roundCurrency(1.236) == 1.24);
      check(MarketPriceMath.roundCurrency(100 * 0.9) == 90);
      check(MarketPriceMath.roundCurrency(40 * 1.25) == 50);
      check(MarketPriceMath.roundCurrency(0.004) == 0);
      check(MarketPriceMath.roundCurrency(0.006) == 0.01);
      check(Double.isNaN(MarketPriceMath.roundCurrency(-1)));
      check(Double.isNaN(MarketPriceMath.roundCurrency(Double.NaN)));
      check(Double.isNaN(MarketPriceMath.roundCurrency(Double.POSITIVE_INFINITY)));
      check(Double.isNaN(MarketPriceMath.roundCurrency(Double.NEGATIVE_INFINITY)));
      check(Double.isNaN(MarketPriceMath.roundCurrency(Double.MAX_VALUE)));
      check(Double.isNaN(MarketPriceMath.roundCurrency(1e17)));
      check(Double.isNaN(MarketPriceMath.roundCurrency(0x1.0p63 / 100)));
      check(Double.isFinite(MarketPriceMath.roundCurrency(1e15)));
      check(Double.isNaN(Math.max(0.01, MarketPriceMath.roundCurrency(1e17))));
      check(Double.isNaN(MarketPriceMath.roundCurrency(MarketPriceMath.roundCurrency(1e17) * 0.25)));
      for (double value : new double[]{1.005, 19.99, 99.995, 10000.125}) {
         check(MarketPriceMath.roundCurrency(value) == Math.round(value * 100.0) / 100.0);
      }
      System.out.println("MARKET_PRICE_MATH_SELF_TEST_PASS (" + checks + " checks)");
   }
}
