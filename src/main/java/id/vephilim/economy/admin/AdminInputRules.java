package id.vephilim.economy.admin;

/** Pure rules shared by deferred GUI actions and input sessions. */
final class AdminInputRules {
   private AdminInputRules() {}
   static boolean current(Object expected, Object actual, boolean online) {
      return online && expected != null && expected == actual;
   }
   static boolean expired(long started, long now) {
      long elapsed = now - started;
      return elapsed < 0 || elapsed >= 120_000_000_000L;
   }
   static double priceStep(boolean right, boolean shift) {
      return right ? (shift ? 1000.0 : 100.0) : (shift ? 10.0 : 1.0);
   }
}
