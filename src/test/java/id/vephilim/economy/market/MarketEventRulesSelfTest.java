package id.vephilim.economy.market;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class MarketEventRulesSelfTest {
   private static int checks;
   private static void check(boolean v) {
      if (!v) throw new AssertionError("Market event check " + checks);
      checks++;
   }
   public static void main(String[] args) {
      check(MarketEventRules.combinedMultiplier(List.of()) == 1);
      check(MarketEventRules.combinedMultiplier(List.of(1.5)) == 1.5);
      check(MarketEventRules.combinedMultiplier(List.of(2.0, 0.5)) == 1);
      check(MarketEventRules.combinedMultiplier(List.of(3.0, 3.0)) == 4);
      check(MarketEventRules.combinedMultiplier(List.of(0.25, 0.25)) == 0.25);
      check(MarketEventRules.combinedMultiplier(List.of(3.0,3.0,0.25)) == 2.25);
      check(MarketEventRules.combinedMultiplier(List.of(0.25,3.0,3.0)) == 2.25);
      List<Double> extreme = new ArrayList<>();
      for (int i=0;i<1100;i++) extreme.add(2.0);
      for (int i=0;i<1100;i++) extreme.add(0.5);
      check(MarketEventRules.combinedMultiplier(extreme) == 1.0);
      Collections.reverse(extreme);
      check(MarketEventRules.combinedMultiplier(extreme) == 1.0);
      for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, 0, 0.24, 3.01}) {
         boolean rejected = false;
         try { MarketEventRules.combinedMultiplier(List.of(invalid)); }
         catch (IllegalArgumentException expected) { rejected = true; }
         check(rejected);
      }
      Instant start = Instant.EPOCH, end = start.plusSeconds(60), recorded = end.plusSeconds(1);
      check(!MarketEventRules.active(true,start,end,null,start.minusNanos(1)));
      check(MarketEventRules.active(true,start,end,null,start));
      check(MarketEventRules.active(true,start,end,null,end.minusNanos(1)));
      check(!MarketEventRules.active(true,start,end,null,end));
      check(!MarketEventRules.active(false,start,end,null,start));
      check(!MarketEventRules.active(true,start,end,recorded,start));
      check(!MarketEventRules.expired(true,end,null,end.minusNanos(1)));
      check(MarketEventRules.expired(true,end,null,end));
      check(MarketEventRules.expired(true,end,recorded,start));
      check(!MarketEventRules.expired(false,end,recorded,end));
      for (double factor : new double[]{0.25, 0.3, 1.0, 1.23456789, 3.0}) {
         check(Double.compare(MarketEventRules.combinedMultiplier(List.of(factor)), factor) == 0);
      }
      boolean nullRejected = false;
      try { MarketEventRules.combinedMultiplier(java.util.Arrays.asList((Double)null)); }
      catch (IllegalArgumentException expected) { nullRejected = true; }
      check(nullRejected);
      System.out.println("MARKET_EVENT_RULES_SELF_TEST_PASS (" + checks + " checks)");
   }
}
