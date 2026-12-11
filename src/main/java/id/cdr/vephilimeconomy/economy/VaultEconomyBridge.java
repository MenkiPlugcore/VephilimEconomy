package id.cdr.vephilimeconomy.economy;

import java.util.Objects;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.OfflinePlayer;

public final class VaultEconomyBridge implements EconomyBridge {
   private final Economy economy;

   public VaultEconomyBridge(Economy economy) {
      this.economy = Objects.requireNonNull(economy, "economy");
   }

   @Override
   public double balance(OfflinePlayer player) {
      return this.economy.getBalance(player);
   }

   @Override
   public boolean has(OfflinePlayer player, double amount) {
      return this.economy.has(player, amount);
   }

   @Override
   public EconomyBridge.OperationResult withdraw(OfflinePlayer player, double amount) {
      EconomyResponse response = this.economy.withdrawPlayer(player, amount);
      return response.transactionSuccess() ? EconomyBridge.OperationResult.ok() : EconomyBridge.OperationResult.failed(response.errorMessage);
   }

   @Override
   public EconomyBridge.OperationResult deposit(OfflinePlayer player, double amount) {
      EconomyResponse response = this.economy.depositPlayer(player, amount);
      return response.transactionSuccess() ? EconomyBridge.OperationResult.ok() : EconomyBridge.OperationResult.failed(response.errorMessage);
   }

   @Override
   public String format(double amount) {
      return this.economy.format(amount);
   }
}
