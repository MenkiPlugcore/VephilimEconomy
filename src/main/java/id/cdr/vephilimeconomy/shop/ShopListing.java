package id.cdr.vephilimeconomy.shop;

import org.bukkit.Material;

public record ShopListing(String id, Material material, int slot, ListingMode mode, double buyPrice, double sellPrice, int initialStock, int maxStock) {
   public ShopListing(String id, Material material, int slot, ListingMode mode, double buyPrice, double sellPrice, int initialStock, int maxStock) {
      if (id == null || id.isBlank()) {
         throw new IllegalArgumentException("Listing id cannot be blank");
      } else if (material == null || material.isAir()) {
         throw new IllegalArgumentException("Listing material must be a real item");
      } else if (slot < 0) {
         throw new IllegalArgumentException("Listing slot cannot be negative");
      } else if (mode == null) {
         throw new IllegalArgumentException("Listing mode cannot be null");
      } else if (buyPrice < 0.0 || sellPrice < 0.0) {
         throw new IllegalArgumentException("Prices cannot be negative");
      } else if (initialStock >= 0 && maxStock >= 0 && initialStock <= maxStock) {
         this.id = id;
         this.material = material;
         this.slot = slot;
         this.mode = mode;
         this.buyPrice = buyPrice;
         this.sellPrice = sellPrice;
         this.initialStock = initialStock;
         this.maxStock = maxStock;
      } else {
         throw new IllegalArgumentException("Invalid stock bounds");
      }
   }
}
