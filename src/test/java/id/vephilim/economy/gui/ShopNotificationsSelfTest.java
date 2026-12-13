package id.vephilim.economy.gui;

import id.vephilim.economy.transaction.TransactionFailure;

public final class ShopNotificationsSelfTest {
   private static int checks;
   private static void check(boolean v) {
      if (!v) throw new AssertionError("Notification check " + checks);
      checks++;
   }
   public static void main(String[] args) {
      int[] calls = {0, 0};
      check(ShopNotifications.deliver(() -> calls[0]++, () -> calls[1]++));
      check(calls[0] == 1 && calls[1] == 0);
      check(!ShopNotifications.deliver(() -> { calls[0]++; throw new IllegalArgumentException(); }, () -> calls[1]++));
      check(calls[0] == 2 && calls[1] == 1);
      check(!ShopNotifications.deliver(() -> { throw new IllegalStateException(); }, () -> { calls[1]++; throw new IllegalStateException(); }));
      check(calls[1] == 2);
      check(ShopNotifications.successText(true, 2, "Bread", 100).equals("Membeli 2x Bread — total 100.0."));
      check(ShopNotifications.successText(false, 1, "Bread", 40).equals("Menjual 1x Bread — total 40.0."));
      for (TransactionFailure failure : TransactionFailure.values()) {
         check(!ShopNotifications.failureText(failure).isBlank());
      }
      String fallback = ShopNotifications.failureText(TransactionFailure.INTERNAL_ERROR);
      check(fallback.contains("Periksa saldo"));
      check(ShopNotifications.normalizeFailure(null, fallback).equals(fallback));
      check(ShopNotifications.normalizeFailure(" ", fallback).equals(fallback));
      check(ShopNotifications.normalizeFailure("<red>Transaksi gagal dan dibatalkan. Tidak ada item atau uang yang seharusnya hilang.</red>", fallback).equals(fallback));
      check(ShopNotifications.normalizeFailure("<red>Custom</red>", fallback).equals("<red>Custom</red>"));
      System.out.println("SHOP_NOTIFICATIONS_SELF_TEST_PASS (" + checks + " checks)");
   }
}
