package id.cdr.vephilimeconomy.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

public final class ShopInventoryHolder implements InventoryHolder {
   private final String shopId;
   private Inventory inventory;

   public ShopInventoryHolder(String shopId) {
      this.shopId = shopId;
   }

   public String shopId() {
      return this.shopId;
   }

   public void attach(Inventory inventory) {
      this.inventory = inventory;
   }

   @NotNull
   public Inventory getInventory() {
      return this.inventory;
   }
}
