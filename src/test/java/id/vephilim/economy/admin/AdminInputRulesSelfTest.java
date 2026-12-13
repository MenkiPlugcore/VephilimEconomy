package id.vephilim.economy.admin;

public final class AdminInputRulesSelfTest {
   private static int checks;
   private static void check(boolean v) {
      if (!v) throw new AssertionError("Admin input check " + checks);
      checks++;
   }
   public static void main(String[] args) {
      Object a = new String("same"), b = new String("same");
      check(AdminInputRules.current(a, a, true));
      check(!AdminInputRules.current(a, b, true));
      check(!AdminInputRules.current(a, a, false));
      check(!AdminInputRules.current(a, null, true));
      check(!AdminInputRules.current(null, null, true));
      check(!AdminInputRules.expired(0, 0));
      check(!AdminInputRules.expired(0, 119_999_999_999L));
      check(AdminInputRules.expired(0, 120_000_000_000L));
      check(AdminInputRules.expired(1, 0));
      check(AdminInputRules.priceStep(false, false) == 1);
      check(AdminInputRules.priceStep(false, true) == 10);
      check(AdminInputRules.priceStep(true, false) == 100);
      check(AdminInputRules.priceStep(true, true) == 1000);
      System.out.println("ADMIN_INPUT_RULES_SELF_TEST_PASS (" + checks + " checks)");
   }
}
