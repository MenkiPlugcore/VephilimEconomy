package id.vephilim.economy.gui;

import java.util.UUID;

public final class ShopViewStateSelfTest {
   private static int checks;
   private static void check(boolean value) {
      if (!value) throw new AssertionError("Shop view check " + checks);
      checks++;
   }
   public static void main(String[] args) {
      UUID owner = UUID.randomUUID();
      String snapshot = new String("shop");
      var view = new ShopViewState<>(snapshot, owner);
      check(view.isViewer(owner));
      check(!view.isViewer(UUID.randomUUID()));
      check(!view.isViewer(null));
      check(view.matches(snapshot));
      check(!view.matches(new String("shop")));
      check(!view.matches(null));
      check(!view.refreshPending());
      check(view.beginRefresh());
      check(view.refreshPending());
      check(!view.beginRefresh());
      check(!new ShopViewState<>(snapshot, owner).refreshPending());
      var confirm = new ShopViewState<>(snapshot, owner);
      check(!confirm.confirm("BUY:1:10000", 0));
      check(!confirm.confirm("BUY:1:10000", 100_000_000L));
      check(confirm.confirm("BUY:1:10000", 600_000_000L));
      check(!confirm.confirm("BUY:1:10000", 700_000_000L));
      check(!confirm.confirm("SELL:1:10000", 1_400_000_000L));
      check(!confirm.confirm("SELL:2:10000", 2_100_000_000L));
      check(!confirm.confirm("SELL:2:10001", 2_800_000_000L));
      check(!confirm.confirm("SELL:2:10001", 7_800_000_000L));
      check(confirm.confirm("SELL:2:10001", 8_400_000_000L));
      check(!confirm.confirm("BUY:1:10000", 9_000_000_000L));
      confirm.cancelConfirmation();
      check(!confirm.confirm("BUY:1:10000", 9_800_000_000L));
      check(confirm.beginRefresh());
      check(!confirm.confirm("BUY:1:10000", 11_000_000_000L));
      System.out.println("SHOP_VIEW_STATE_SELF_TEST_PASS (" + checks + " checks)");
   }
}
