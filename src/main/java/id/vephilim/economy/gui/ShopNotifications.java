package id.vephilim.economy.gui;

import id.vephilim.economy.transaction.TransactionFailure;

/** Presentation-only notification helpers; never perform or replay a transaction. */
final class ShopNotifications {
   private ShopNotifications() {}
   static boolean deliver(Runnable preferred, Runnable fallback) {
      try {
         preferred.run();
         return true;
      } catch (RuntimeException ignored) {
         try {
            fallback.run();
         } catch (RuntimeException alsoIgnored) {
            // A failed client notification cannot change the transaction outcome.
         }
         return false;
      }
   }

   static String successText(boolean buy, int amount, String item, double total) {
      return (buy ? "Membeli " : "Menjual ") + amount + "x " + item + " — total " + total + ".";
   }

   static String failureText(TransactionFailure failure) {
      return switch (failure) {
         case INSUFFICIENT_MONEY -> "Uangmu tidak cukup.";
         case INSUFFICIENT_STOCK -> "Stok pedagang tidak mencukupi.";
         case INSUFFICIENT_ITEMS -> "Item yang bisa dijual tidak mencukupi.";
         case INVENTORY_FULL -> "Inventory tidak memiliki ruang yang cukup.";
         case MAX_STOCK -> "Stok pedagang penuh atau tidak mencukupi untuk menerima jumlah ini.";
         case BUSY -> "Transaksi sedang diproses. Coba lagi sebentar.";
         case PRICE_CHANGED -> "Harga berubah. Periksa harga terbaru sebelum transaksi.";
         case NOT_ALLOWED -> "Transaksi tersebut tidak diizinkan.";
         case SAFETY_STOP -> "Ekonomi sedang dikunci. Hubungi staff sebelum mencoba lagi.";
         case INTERNAL_ERROR, NONE -> "Transaksi tidak dapat diselesaikan. Periksa saldo dan item; hubungi staff jika ada ketidaksesuaian.";
      };
   }

   // Old shipped template asserted compensation even when the outcome required reconciliation.
   static String normalizeFailure(String configured, String fallback) {
      if (configured == null || configured.isBlank()
         || configured.equals("<red>Transaksi gagal dan dibatalkan. Tidak ada item atau uang yang seharusnya hilang.</red>")) return fallback;
      return configured;
   }
}
