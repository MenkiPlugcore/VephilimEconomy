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
      System.out.println("SHOP_VIEW_STATE_SELF_TEST_PASS (" + checks + " checks)");
   }
}
