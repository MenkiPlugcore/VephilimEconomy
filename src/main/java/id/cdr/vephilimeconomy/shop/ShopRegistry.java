package id.cdr.vephilimeconomy.shop;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class ShopRegistry {
   private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_-]{1,48}");
   private final Map<String, Shop> shopsById = new LinkedHashMap<>();
   private final Map<Integer, Shop> shopsByNpcId = new LinkedHashMap<>();
   private int rejectedDefinitions;
   private int configurationWarnings;

   public void load(File file, Logger logger) throws IOException {
      this.shopsById.clear();
      this.shopsByNpcId.clear();
      this.rejectedDefinitions = 0;
      this.configurationWarnings = 0;
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(file);
      } catch (InvalidConfigurationException var12) {
         throw new IOException("Invalid YAML in shops.yml: " + var12.getMessage(), var12);
      }

      int schema = ShopsSchemaManager.detectSchema(yaml);
      ShopsSchemaManager.validateSupported(schema);
      if (schema < 2 && logger != null) {
         logger.warning(
            "shops.yml masih memakai legacy schema v"
               + schema
               + "; ShopAdminService akan memigrasikan file ke v2 dengan backup sebelum perubahan administratif berikutnya."
         );
      }

      ConfigurationSection root = yaml.getConfigurationSection("shops");
      if (root == null) {
         throw new IOException("shops.yml tidak memiliki section 'shops'.");
      } else {
         for (String rawShopId : root.getKeys(false)) {
            ConfigurationSection section = root.getConfigurationSection(rawShopId);
            if (section != null) {
               try {
                  String shopId = normalizeId(rawShopId, "shop");
                  Shop shop = this.parseShop(shopId, section);
                  if (this.shopsById.containsKey(shop.id())) {
                     throw new IllegalArgumentException("shop id duplikat: " + shop.id());
                  }

                  if (shop.enabled() && shop.npcId() >= 0) {
                     Shop duplicate = this.shopsByNpcId.get(shop.npcId());
                     if (duplicate != null) {
                        throw new IllegalArgumentException("NPC ID " + shop.npcId() + " sudah dipakai oleh shop '" + duplicate.id() + "'");
                     }
                  }

                  this.shopsById.put(shop.id(), shop);
                  if (shop.enabled() && shop.npcId() >= 0) {
                     this.shopsByNpcId.put(shop.npcId(), shop);
                  } else if (shop.enabled()) {
                     logger.warning("Shop '" + shop.id() + "' enabled tetapi npc-id belum valid. Shop tidak dibind ke NPC.");
                  }

                  this.emitModeWarnings(shop, logger);
               } catch (RuntimeException var13) {
                  this.rejectedDefinitions++;
                  logger.severe("Shop '" + rawShopId + "' ditolak: " + var13.getMessage());
               }
            }
         }

         logger.info(
            "Loaded "
               + this.shopCount()
               + " shop definition(s), "
               + this.activeBindingCount()
               + " active NPC binding(s), "
               + this.rejectedDefinitions
               + " rejected definition(s), "
               + this.configurationWarnings
               + " configuration warning(s), schema=v"
               + schema
               + "."
         );
      }
   }

   private Shop parseShop(String shopId, ConfigurationSection section) {
      String displayName = section.getString("display-name", shopId);
      int npcId = section.getInt("npc-id", -1);
      int size = section.getInt("size", 27);
      boolean enabled = section.getBoolean("enabled", true);
      String manager = section.getString("manager", "");
      if (displayName == null || displayName.isBlank()) {
         throw new IllegalArgumentException("display-name tidak boleh kosong");
      } else if (npcId < -1) {
         throw new IllegalArgumentException("npc-id harus -1 atau ID Citizens >= 0");
      } else if (size >= 9 && size <= 54 && size % 9 == 0) {
         if (manager != null && manager.length() > 64) {
            throw new IllegalArgumentException("manager maksimal 64 karakter");
         } else {
            Map<String, ShopListing> listings = new LinkedHashMap<>();
            Map<Integer, String> usedSlots = new HashMap<>();
            ConfigurationSection listingRoot = section.getConfigurationSection("listings");
            if (listingRoot != null) {
               for (String rawListingId : listingRoot.getKeys(false)) {
                  ConfigurationSection listingSection = listingRoot.getConfigurationSection(rawListingId);
                  if (listingSection != null) {
                     String listingId = normalizeId(rawListingId, "listing");
                     if (listings.containsKey(listingId)) {
                        throw new IllegalArgumentException("listing id duplikat: " + listingId);
                     }

                     ShopListing listing = this.parseListing(listingId, listingSection);
                     if (listing.slot() >= size) {
                        throw new IllegalArgumentException(
                           "slot "
                              + listing.slot()
                              + " untuk listing '"
                              + listingId
                              + "' berada di luar GUI size "
                              + size
                              + " (slot valid 0-"
                              + (size - 1)
                              + ")"
                        );
                     }

                     String existing = usedSlots.putIfAbsent(listing.slot(), listingId);
                     if (existing != null) {
                        throw new IllegalArgumentException("slot " + listing.slot() + " dipakai oleh listing '" + existing + "' dan '" + listingId + "'");
                     }

                     listings.put(listing.id(), listing);
                  }
               }
            }

            return new Shop(shopId, displayName, npcId, size, enabled, manager == null ? "" : manager.trim(), listings);
         }
      } else {
         throw new IllegalArgumentException("size harus kelipatan 9 antara 9-54");
      }
   }

   private ShopListing parseListing(String listingId, ConfigurationSection section) {
      String rawMaterial = section.getString("material", "AIR");
      Material material = Material.matchMaterial(rawMaterial == null ? "AIR" : rawMaterial);
      if (material != null && material.isItem() && !material.isAir()) {
         String rawMode = section.getString("mode", "BUY_SELL");

         ListingMode mode;
         try {
            mode = ListingMode.valueOf((rawMode == null ? "" : rawMode).toUpperCase(Locale.ROOT));
         } catch (IllegalArgumentException var14) {
            throw new IllegalArgumentException("mode tidak valid untuk listing '" + listingId + "': " + rawMode);
         }

         int slot = section.getInt("slot", 0);
         double buyPrice = section.getDouble("buy-price", 0.0);
         double sellPrice = section.getDouble("sell-price", 0.0);
         int initialStock = section.getInt("initial-stock", 0);
         int maxStock = section.getInt("max-stock", Math.max(initialStock, 0));
         if (slot < 0) {
            throw new IllegalArgumentException("slot tidak boleh negatif untuk listing '" + listingId + "'");
         } else if (!Double.isFinite(buyPrice) || !Double.isFinite(sellPrice)) {
            throw new IllegalArgumentException("harga harus angka finite untuk listing '" + listingId + "'");
         } else if (buyPrice < 0.0 || sellPrice < 0.0) {
            throw new IllegalArgumentException("harga tidak boleh negatif untuk listing '" + listingId + "'");
         } else if (mode.canBuy() && buyPrice <= 0.0) {
            throw new IllegalArgumentException("buy-price harus > 0 untuk listing BUY: " + listingId);
         } else if (mode.canSell() && sellPrice <= 0.0) {
            throw new IllegalArgumentException("sell-price harus > 0 untuk listing SELL: " + listingId);
         } else if (initialStock >= 0 && maxStock >= 0 && initialStock <= maxStock) {
            return new ShopListing(listingId, material, slot, mode, buyPrice, sellPrice, initialStock, maxStock);
         } else {
            throw new IllegalArgumentException("stock bounds tidak valid untuk listing '" + listingId + "'");
         }
      } else {
         throw new IllegalArgumentException("material tidak valid untuk listing '" + listingId + "': " + rawMaterial);
      }
   }

   private void emitModeWarnings(Shop shop, Logger logger) {
      for (ShopListing listing : shop.listings().values()) {
         if (!listing.mode().canBuy() && listing.buyPrice() > 0.0) {
            this.configurationWarnings++;
            logger.warning(
               "Listing '"
                  + shop.id()
                  + "/"
                  + listing.id()
                  + "' memiliki buy-price="
                  + listing.buyPrice()
                  + " tetapi mode="
                  + listing.mode()
                  + ". Harga beli diabaikan. Gunakan mode BUY_SELL atau BUY untuk mengaktifkan pembelian."
            );
         }

         if (!listing.mode().canSell() && listing.sellPrice() > 0.0) {
            this.configurationWarnings++;
            logger.warning(
               "Listing '"
                  + shop.id()
                  + "/"
                  + listing.id()
                  + "' memiliki sell-price="
                  + listing.sellPrice()
                  + " tetapi mode="
                  + listing.mode()
                  + ". Harga jual diabaikan. Gunakan mode BUY_SELL atau SELL untuk mengaktifkan penjualan."
            );
         }
      }
   }

   public Optional<Shop> findByNpcId(int npcId) {
      return Optional.ofNullable(this.shopsByNpcId.get(npcId));
   }

   public Optional<Shop> findById(String shopId) {
      return Optional.ofNullable(this.shopsById.get(shopId));
   }

   public Collection<Shop> all() {
      return Collections.unmodifiableCollection(this.shopsById.values());
   }

   public int shopCount() {
      return this.shopsById.size();
   }

   public int enabledShopCount() {
      return (int)this.shopsById.values().stream().filter(Shop::enabled).count();
   }

   public int activeBindingCount() {
      return this.shopsByNpcId.size();
   }

   public int listingCount() {
      return this.shopsById.values().stream().mapToInt(shop -> shop.listings().size()).sum();
   }

   public int rejectedDefinitionCount() {
      return this.rejectedDefinitions;
   }

   public int configurationWarningCount() {
      return this.configurationWarnings;
   }

   private static String normalizeId(String raw, String type) {
      String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
      if (!SAFE_ID.matcher(normalized).matches()) {
         throw new IllegalArgumentException(type + " id harus cocok [a-z0-9_-], maksimal 48 karakter: " + raw);
      } else {
         return normalized;
      }
   }
}
