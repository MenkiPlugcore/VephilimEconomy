package id.vephilim.economy.pricing;

import id.vephilim.economy.transaction.TransactionType;
import static id.vephilim.economy.transaction.TransactionType.BUY;
import static id.vephilim.economy.transaction.TransactionType.SELL;

public final class MarketChurnGuardSelfTest {
   private static int checks;
   private static void check(boolean v) {
      if (!v) throw new AssertionError("Market churn check " + checks);
      checks++;
   }
   public static void main(String[] args) {
      var g = new MarketChurnGuard(2);
      long start = 1_000_000_000L;
      check(g.remainingMillis("a", BUY, start, 15000) == 0);
      g.record("a", BUY, start);
      check(g.size() == 1);
      check(g.remainingMillis("a", BUY, start, 15000) == 0);
      check(g.remainingMillis("a", SELL, start, 15000) == 15000);
      check(g.remainingMillis("a", SELL, start + 14_999_999_999L, 15000) == 1);
      check(g.remainingMillis("a", SELL, start + 15_000_000_000L, 15000) == 0);
      check(g.remainingMillis("a", SELL, start, 0) == 0);
      check(g.remainingMillis("a", SELL, start - 1, 15000) == 15000);
      check(g.remainingMillis("b", SELL, start, 15000) == 0);
      g.record("b", SELL, start);
      check(g.size() == 2);
      check(g.remainingMillis("c", BUY, start, 15000) == 600000);
      check(g.remainingMillis("a", BUY, start, 15000) == 0);
      g.record("c", BUY, start);
      check(g.size() == 2);
      check(g.remainingMillis("c", BUY, start + 599_999_999_999L, 15000) == 1);
      check(g.remainingMillis("c", BUY, start + 600_000_000_000L, 15000) == 0);
      check(g.size() == 0);
      g.record("a", SELL, start + 600_000_000_000L);
      check(g.remainingMillis("a", BUY, start + 600_000_000_000L, 15000) == 15000);
      g.record("a", SELL, start + 601_000_000_000L);
      check(g.remainingMillis("a", BUY, start + 602_000_000_000L, 15000) == 14000);
      var reloaded = g;
      check(reloaded.remainingMillis("a", BUY, start + 602_000_000_000L, 30000) == 29000);
      check(reloaded.remainingMillis("other-listing", BUY, start + 602_000_000_000L, 15000) == 0);
      g.clear();
      check(g.size() == 0);
      check(reloaded.remainingMillis("a", BUY, start + 602_000_000_000L, 15000) == 0);
      System.out.println("MARKET_CHURN_GUARD_SELF_TEST_PASS (" + checks + " checks)");
   }
}
