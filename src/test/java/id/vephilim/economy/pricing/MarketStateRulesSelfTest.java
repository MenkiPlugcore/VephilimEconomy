package id.vephilim.economy.pricing;

public final class MarketStateRulesSelfTest {
   private static int checks;
   private static void check(boolean value) {
      if (!value) throw new AssertionError("Market state check " + checks);
      checks++;
   }
   public static void main(String[] args) {
      String fp = "a".repeat(64);
      check(!MarketStateRules.recoveryRequired(false,false,false));
      check(MarketStateRules.recoveryRequired(false,false,true));
      check(MarketStateRules.recoveryRequired(false,true,false));
      check(MarketStateRules.recoveryRequired(true,true,true));
      check(!MarketStateRules.recoveryRequired(true,false,true));
      check(MarketStateRules.validSample("ore","iron_ingot",0,1.0,fp,0,1));
      check(!MarketStateRules.validSample("bad.id","iron",0,1,fp,0,1));
      check(!MarketStateRules.validSample("ore","IRON",0,1,fp,0,1));
      check(!MarketStateRules.validSample("ore","iron",-1,1,fp,0,1));
      check(!MarketStateRules.validSample("ore","iron",0,Double.NaN,fp,0,1));
      check(!MarketStateRules.validSample("ore","iron",0,0,fp,0,1));
      check(!MarketStateRules.validSample("ore","iron",0,10.1,fp,0,1));
      check(!MarketStateRules.validSample("ore","iron",0,1,"bad",0,1));
      check(!MarketStateRules.validSample("ore","iron",0,1,fp,-1,1));
      check(!MarketStateRules.validSample("ore","iron",0,1,fp,0,0));
      check(MarketStateRules.integral(1));
      check(MarketStateRules.integral(1L));
      check(!MarketStateRules.integral(1.5));
      check(!MarketStateRules.integral("1"));
      check(MarketStateRules.nextCount(Long.MAX_VALUE) == Long.MAX_VALUE);
      check(MarketStateRules.nextCount(1) == 2);
      check(!MarketStateRules.shouldResample(false,100,129,10,18,30,8));
      check(!MarketStateRules.shouldResample(false,100,130,10,17,30,8));
      check(MarketStateRules.shouldResample(false,100,130,10,18,30,8));
      check(MarketStateRules.shouldResample(false,100,130,10,2,30,8));
      check(!MarketStateRules.shouldResample(false,100,99,10,30,30,8));
      check(MarketStateRules.shouldResample(true,100,99,10,10,30,8));
      var first = MarketStateRules.selectSample(null,"ore","iron",10,1.0,fp,100,30,8);
      check(first.sampleCount() == 1);
      check(first.sampledStock() == 10);
      check(first.multiplier() == 1.0);
      check(MarketStateRules.selectSample(first,"ore","iron",18,1.5,fp,129,30,8) == first);
      check(MarketStateRules.selectSample(first,"ore","iron",17,1.5,fp,130,30,8) == first);
      var projected = MarketStateRules.selectSample(first,"ore","iron",18,1.5,fp,130,30,8);
      check(projected != first);
      check(projected.sampleCount() == 2);
      check(projected.multiplier() == 1.5);
      check(projected.sampledStock() == 18);
      check(first.sampleCount() == 1 && first.sampledStock() == 10 && first.multiplier() == 1.0);
      check(projected.equals(MarketStateRules.selectSample(first,"ore","iron",18,1.5,fp,130,30,8)));
      check(MarketStateRules.selectSample(first,"ore","iron",10,2.0,"b".repeat(64),101,30,8).multiplier() == 2.0);
      System.out.println("MARKET_STATE_RULES_SELF_TEST_PASS (" + checks + " checks)");
   }
}
