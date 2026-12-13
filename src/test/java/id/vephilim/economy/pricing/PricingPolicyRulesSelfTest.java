package id.vephilim.economy.pricing;

public final class PricingPolicyRulesSelfTest {
   private static int checks;
   private static void check(boolean v) {
      if (!v) throw new AssertionError("Pricing policy check " + checks);
      checks++;
   }
   private static void rejects(Runnable r) {
      boolean rejected = false;
      try { r.run(); } catch (IllegalArgumentException expected) { rejected = true; }
      check(rejected);
   }
   public static void main(String[] args) {
      check(PricingPolicyRules.validId("blacksmith"));
      check(!PricingPolicyRules.validId("Blacksmith"));
      check(!PricingPolicyRules.validId("ore.iron"));
      check(!PricingPolicyRules.validId(""));
      check(PricingPolicyRules.bool(null, true, "x"));
      check(!PricingPolicyRules.bool(false, true, "x"));
      rejects(() -> PricingPolicyRules.bool("false", true, "x"));
      check(PricingPolicyRules.integer(null, 30, "x") == 30);
      check(PricingPolicyRules.integer(15L, 30, "x") == 15);
      rejects(() -> PricingPolicyRules.integer(1.5, 30, "x"));
      rejects(() -> PricingPolicyRules.integer("15", 30, "x"));
      rejects(() -> PricingPolicyRules.integer(Long.MAX_VALUE, 30, "x"));
      check(PricingPolicyRules.number(null, 0.5, "x") == 0.5);
      check(PricingPolicyRules.number(2, 0.5, "x") == 2);
      rejects(() -> PricingPolicyRules.number("0.5", 0.5, "x"));
      rejects(() -> PricingPolicyRules.number(Double.NaN, 0.5, "x"));
      rejects(() -> PricingPolicyRules.number(Double.POSITIVE_INFINITY, 0.5, "x"));
      check(PricingPolicyRules.validStability(1,1,0));
      check(PricingPolicyRules.validStability(3600,2304,600));
      check(!PricingPolicyRules.validStability(0,1,0));
      check(!PricingPolicyRules.validStability(30,2305,0));
      check(!PricingPolicyRules.validStability(30,8,601));
      check(PricingPolicyRules.validPolicy(0.5,0.5,0.75,1.5));
      check(PricingPolicyRules.validPolicy(0.05,5,0.01,10));
      check(!PricingPolicyRules.validPolicy(0.04,0.5,0.75,1.5));
      check(!PricingPolicyRules.validPolicy(0.5,5.01,0.75,1.5));
      check(!PricingPolicyRules.validPolicy(0.5,0.5,0,1.5));
      check(!PricingPolicyRules.validPolicy(0.5,0.5,2,1));
      check(!PricingPolicyRules.validPolicy(0.5,0.5,0.75,Double.NaN));
      check(PricingPolicyRules.managerAllowed("target-stock-ratio",0.5,0.6));
      check(!PricingPolicyRules.managerAllowed("target-stock-ratio",0.5,0.61));
      check(!PricingPolicyRules.managerAllowed("target-stock-ratio",0.8,0.9));
      check(PricingPolicyRules.managerAllowed("sensitivity",1,1.25));
      check(!PricingPolicyRules.managerAllowed("sensitivity",1,1.26));
      check(PricingPolicyRules.managerAllowed("min-multiplier",0.75,0.5));
      check(!PricingPolicyRules.managerAllowed("min-multiplier",0.5,0.4));
      check(PricingPolicyRules.managerAllowed("max-multiplier",1.5,1.75));
      check(!PricingPolicyRules.managerAllowed("max-multiplier",2,2.1));
      check(!PricingPolicyRules.managerAllowed("max-multiplier",Double.NaN,1.5));
      check(!PricingPolicyRules.managerAllowed("unknown",1,1));
      System.out.println("PRICING_POLICY_RULES_SELF_TEST_PASS (" + checks + " checks)");
   }
}
