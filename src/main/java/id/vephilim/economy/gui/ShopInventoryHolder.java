package id.vephilim.economy.gui;

import id.vephilim.economy.shop.Shop;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

public final class ShopInventoryHolder implements InventoryHolder {
   private final String shopId;
   private Inventory inventory;
   private final ShopViewState<Shop> state;

   public ShopInventoryHolder(Shop shop, UUID viewer) {
      this.shopId = shop.id();
      this.state = new ShopViewState<>(shop, viewer);
   }

   ShopViewState<Shop> state() { return this.state; }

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
