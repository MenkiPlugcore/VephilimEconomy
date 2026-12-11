package id.cdr.vephilimeconomy.economy;

import org.bukkit.OfflinePlayer;

public interface EconomyBridge {
   double balance(OfflinePlayer var1);

   boolean has(OfflinePlayer var1, double var2);

   EconomyBridge.OperationResult withdraw(OfflinePlayer var1, double var2);

   EconomyBridge.OperationResult deposit(OfflinePlayer var1, double var2);

   String format(double var1);

   public record OperationResult(boolean success, String errorMessage) {
      public static EconomyBridge.OperationResult ok() {
         return new EconomyBridge.OperationResult(true, "");
      }

      public static EconomyBridge.OperationResult failed(String message) {
         return new EconomyBridge.OperationResult(false, message == null ? "unknown economy error" : message);
      }
   }
}
