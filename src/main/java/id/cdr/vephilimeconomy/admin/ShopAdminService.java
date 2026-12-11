package id.cdr.vephilimeconomy.admin;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.shop.ListingMode;
import id.cdr.vephilimeconomy.shop.Shop;
import id.cdr.vephilimeconomy.shop.ShopListing;
import id.cdr.vephilimeconomy.shop.ShopRegistry;
import id.cdr.vephilimeconomy.shop.ShopsSchemaManager;
import id.cdr.vephilimeconomy.storage.StockRepository;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class ShopAdminService {
   private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_-]{1,48}");
   private final CdrVephilimEconomy plugin;
   private final StockRepository stocks;
   private final AdminAuditService audit;
   private final AdminMutationJournal mutationJournal;
   private final File shopsFile;
   private final File backupFile;
   private final File candidateFile;
   private final File writeTempFile;

   public ShopAdminService(CdrVephilimEconomy plugin, StockRepository stocks, AdminAuditService audit) {
      this.plugin = plugin;
      this.stocks = stocks;
      this.audit = audit;
      this.shopsFile = new File(plugin.getDataFolder(), "shops.yml");
      this.backupFile = new File(plugin.getDataFolder(), "shops.yml.admin.bak");
      this.candidateFile = new File(plugin.getDataFolder(), "shops.yml.admin.candidate");
      this.writeTempFile = new File(plugin.getDataFolder(), "shops.yml.admin.tmp");
      this.mutationJournal = new AdminMutationJournal(plugin.getDataFolder(), plugin.getLogger());
      AdminMutationJournal.RecoveryStatus recovery = this.mutationJournal.recover(this.shopsFile, this.backupFile);
      if (!recovery.healthy()) {
         plugin.getLogger().severe("Admin mutation recovery belum sehat: " + recovery.detail());
      } else if (recovery.hadPending()) {
         try {
            audit.record("SYSTEM", "ADMIN_MUTATION_RECOVERY", recovery.detail());
         } catch (IOException var9) {
            plugin.getLogger().warning("Admin mutation recovery selesai tetapi audit recovery gagal ditulis: " + var9.getMessage());
         }
      }

      try {
         ShopsSchemaManager.SchemaStatus status = ShopsSchemaManager.ensureCurrent(this.shopsFile, plugin.getLogger());
         if (status.migrated()) {
            try {
               audit.record("SYSTEM", "SHOPS_SCHEMA_MIGRATION_SUCCESS", status.detail());
            } catch (IOException var7) {
               plugin.getLogger().warning("Schema migration sukses tetapi admin audit migration gagal ditulis: " + var7.getMessage());
            }
         }
      } catch (IOException var8) {
         plugin.getLogger().severe("Shop management schema initialization gagal: " + var8.getMessage());
         plugin.getLogger().severe("Core transaction runtime tetap aktif, tetapi mutation beta.2 akan fail-closed sampai shops.yml diperbaiki.");
      }
   }

   public ShopAdminService.Result schemaStatus() {
      try {
         ShopsSchemaManager.SchemaStatus status = ShopsSchemaManager.inspect(this.shopsFile);
         return ShopAdminService.Result.ok(
            "shops.yml schema=v"
               + status.schema()
               + "/v2"
               + (status.current() ? " CURRENT" : " LEGACY; akan dimigrasikan sebelum mutation berikutnya")
               + "; schemaRecovery="
               + (ShopsSchemaManager.hasPendingRecovery(this.shopsFile) ? "PENDING" : "OK")
               + "; adminMutation="
               + this.mutationJournal.statusSummary()
               + "."
         );
      } catch (IOException var2) {
         return ShopAdminService.Result.fail("Schema check gagal: " + var2.getMessage() + "; adminMutation=" + this.mutationJournal.statusSummary() + ".");
      }
   }

   public ShopAdminService.Result validateConfig() {
      if (this.mutationJournal.isBlocked()) {
         return ShopAdminService.Result.fail("Admin mutation recovery belum sehat: " + this.mutationJournal.statusSummary());
      } else {
         try {
            ShopsSchemaManager.SchemaStatus schema = ShopsSchemaManager.inspect(this.shopsFile);
            ShopRegistry candidate = new ShopRegistry();
            candidate.load(this.shopsFile, this.plugin.getLogger());
            return candidate.rejectedDefinitionCount() > 0
               ? ShopAdminService.Result.fail("shops.yml ditolak: rejectedDefinitions=" + candidate.rejectedDefinitionCount() + ".")
               : ShopAdminService.Result.ok(
                  "Valid: schema=v"
                     + schema.schema()
                     + ", shops="
                     + candidate.shopCount()
                     + ", listings="
                     + candidate.listingCount()
                     + ", npcBindings="
                     + candidate.activeBindingCount()
                     + ", warnings="
                     + candidate.configurationWarningCount()
                     + ", schemaRecovery="
                     + (ShopsSchemaManager.hasPendingRecovery(this.shopsFile) ? "PENDING" : "OK")
                     + ", adminMutation="
                     + this.mutationJournal.statusSummary()
                     + "."
               );
         } catch (IOException var3) {
            return ShopAdminService.Result.fail("Validation gagal: " + var3.getMessage());
         }
      }
   }

   public ShopAdminService.Result createShop(String actor, String rawId, String displayName, int size) {
      String id;
      try {
         id = normalizeId(rawId, "shop");
      } catch (IllegalArgumentException var7) {
         return ShopAdminService.Result.fail(var7.getMessage());
      }

      if (displayName == null || displayName.isBlank()) {
         displayName = id;
      }

      if (size >= 9 && size <= 54 && size % 9 == 0) {
         String finalDisplayName = displayName;
         return this.mutate(actor, "SHOP_CREATE", "shop=" + id + "; size=" + size, yaml -> {
            String path = "shops." + id;
            if (yaml.isConfigurationSection(path)) {
               throw new IllegalArgumentException("Shop '" + id + "' sudah ada.");
            } else {
               ConfigurationSection section = yaml.createSection(path);
               section.set("display-name", finalDisplayName);
               section.set("npc-id", -1);
               section.set("size", size);
               section.set("enabled", false);
               section.set("manager", "");
               section.createSection("listings");
            }
         });
      } else {
         return ShopAdminService.Result.fail("Size harus kelipatan 9 antara 9-54.");
      }
   }

   public ShopAdminService.Result deleteShop(String actor, String rawId) {
      String id;
      try {
         id = normalizeId(rawId, "shop");
      } catch (IllegalArgumentException var5) {
         return ShopAdminService.Result.fail(var5.getMessage());
      }

      return this.mutate(actor, "SHOP_DELETE", "shop=" + id, yaml -> {
         String path = "shops." + id;
         if (!yaml.isConfigurationSection(path)) {
            throw new IllegalArgumentException("Shop '" + id + "' tidak ditemukan.");
         } else {
            yaml.set(path, null);
         }
      });
   }

   public ShopAdminService.Result setDisplayName(String actor, String rawId, String displayName) {
      String id = normalizeOrNull(rawId, "shop");
      if (id == null) {
         return ShopAdminService.Result.fail("Shop ID tidak valid.");
      } else {
         String value = displayName == null ? "" : displayName.trim();
         if (value.isBlank()) {
            return ShopAdminService.Result.fail("Display name tidak boleh kosong.");
         } else {
            return value.length() > 128
               ? ShopAdminService.Result.fail("Display name maksimal 128 karakter.")
               : this.mutate(actor, "SHOP_DISPLAY_NAME", "shop=" + id + "; display=" + value, yaml -> requireShop(yaml, id).set("display-name", value));
         }
      }
   }

   public ShopAdminService.Result setSize(String actor, String rawId, int size) {
      if (size >= 9 && size <= 54 && size % 9 == 0) {
         String id = normalizeOrNull(rawId, "shop");
         return id == null
            ? ShopAdminService.Result.fail("Shop ID tidak valid.")
            : this.mutate(actor, "SHOP_SIZE", "shop=" + id + "; size=" + size, yaml -> requireShop(yaml, id).set("size", size));
      } else {
         return ShopAdminService.Result.fail("Size harus kelipatan 9 antara 9-54.");
      }
   }

   public ShopAdminService.Result bindNpc(String actor, String rawId, int npcId) {
      if (npcId < -1) {
         return ShopAdminService.Result.fail("NPC ID harus -1 (unbind) atau >= 0.");
      } else {
         String id = normalizeOrNull(rawId, "shop");
         return id == null
            ? ShopAdminService.Result.fail("Shop ID tidak valid.")
            : this.mutate(actor, "SHOP_BIND", "shop=" + id + "; npcId=" + npcId, yaml -> requireShop(yaml, id).set("npc-id", npcId));
      }
   }

   public ShopAdminService.Result setEnabled(String actor, String rawId, boolean enabled) {
      String id = normalizeOrNull(rawId, "shop");
      return id == null
         ? ShopAdminService.Result.fail("Shop ID tidak valid.")
         : this.mutate(actor, enabled ? "SHOP_ENABLE" : "SHOP_DISABLE", "shop=" + id, yaml -> requireShop(yaml, id).set("enabled", enabled));
   }

   public ShopAdminService.Result setManager(String actor, String rawId, String manager) {
      String id = normalizeOrNull(rawId, "shop");
      if (id == null) {
         return ShopAdminService.Result.fail("Shop ID tidak valid.");
      } else {
         String value = manager != null && !manager.equalsIgnoreCase("none") && !manager.equals("-") ? manager.trim() : "";
         return value.length() > 64
            ? ShopAdminService.Result.fail("Manager maksimal 64 karakter.")
            : this.mutate(
               actor, "SHOP_MANAGER", "shop=" + id + "; manager=" + (value.isBlank() ? "none" : value), yaml -> requireShop(yaml, id).set("manager", value)
            );
      }
   }

   public ShopAdminService.Result addItem(
      String actor,
      String rawShopId,
      String rawListingId,
      Material material,
      int slot,
      ListingMode mode,
      double buyPrice,
      double sellPrice,
      int initialStock,
      int maxStock
   ) {
      String shopId = normalizeOrNull(rawShopId, "shop");
      String listingId = normalizeOrNull(rawListingId, "listing");
      if (shopId == null || listingId == null) {
         return ShopAdminService.Result.fail("Shop/listing ID tidak valid.");
      } else if (material == null || material.isAir() || !material.isItem()) {
         return ShopAdminService.Result.fail("Material item tidak valid.");
      } else if (slot < 0 || initialStock < 0 || maxStock < 0 || initialStock > maxStock) {
         return ShopAdminService.Result.fail("Slot/stock bounds tidak valid.");
      } else if (Double.isFinite(buyPrice) && Double.isFinite(sellPrice) && !(buyPrice < 0.0) && !(sellPrice < 0.0)) {
         String detail = "shop="
            + shopId
            + "; listing="
            + listingId
            + "; material="
            + material.name()
            + "; slot="
            + slot
            + "; mode="
            + mode
            + "; buy="
            + buyPrice
            + "; sell="
            + sellPrice
            + "; initial="
            + initialStock
            + "; max="
            + maxStock;
         return this.mutate(actor, "LISTING_ADD", detail, yaml -> {
            ConfigurationSection shop = requireShop(yaml, shopId);
            ConfigurationSection listings = shop.getConfigurationSection("listings");
            if (listings == null) {
               listings = shop.createSection("listings");
            }

            if (listings.isConfigurationSection(listingId)) {
               throw new IllegalArgumentException("Listing '" + listingId + "' sudah ada di shop '" + shopId + "'.");
            } else {
               ConfigurationSection listing = listings.createSection(listingId);
               listing.set("material", material.name());
               listing.set("slot", slot);
               listing.set("mode", mode.name());
               listing.set("buy-price", buyPrice);
               listing.set("sell-price", sellPrice);
               listing.set("initial-stock", initialStock);
               listing.set("max-stock", maxStock);
            }
         });
      } else {
         return ShopAdminService.Result.fail("Harga harus finite dan tidak negatif.");
      }
   }

   public ShopAdminService.Result removeItem(String actor, String rawShopId, String rawListingId) {
      String shopId = normalizeOrNull(rawShopId, "shop");
      String listingId = normalizeOrNull(rawListingId, "listing");
      return shopId != null && listingId != null ? this.mutate(actor, "LISTING_REMOVE", "shop=" + shopId + "; listing=" + listingId, yaml -> {
         ConfigurationSection shop = requireShop(yaml, shopId);
         String path = "listings." + listingId;
         if (!shop.isConfigurationSection(path)) {
            throw new IllegalArgumentException("Listing '" + listingId + "' tidak ditemukan.");
         } else {
            shop.set(path, null);
         }
      }) : ShopAdminService.Result.fail("Shop/listing ID tidak valid.");
   }

   public ShopAdminService.Result setPrice(String actor, String rawShopId, String rawListingId, boolean buy, double price) {
      if (Double.isFinite(price) && !(price < 0.0)) {
         String shopId = normalizeOrNull(rawShopId, "shop");
         String listingId = normalizeOrNull(rawListingId, "listing");
         if (shopId != null && listingId != null) {
            String side = buy ? "buy-price" : "sell-price";
            return this.mutate(
               actor,
               "LISTING_PRICE",
               "shop=" + shopId + "; listing=" + listingId + "; side=" + side + "; price=" + price,
               yaml -> requireListing(yaml, shopId, listingId).set(side, price)
            );
         } else {
            return ShopAdminService.Result.fail("Shop/listing ID tidak valid.");
         }
      } else {
         return ShopAdminService.Result.fail("Harga harus finite dan >= 0.");
      }
   }

   public ShopAdminService.Result setMode(String actor, String rawShopId, String rawListingId, ListingMode mode) {
      String shopId = normalizeOrNull(rawShopId, "shop");
      String listingId = normalizeOrNull(rawListingId, "listing");
      return shopId != null && listingId != null
         ? this.mutate(
            actor,
            "LISTING_MODE",
            "shop=" + shopId + "; listing=" + listingId + "; mode=" + mode,
            yaml -> requireListing(yaml, shopId, listingId).set("mode", mode.name())
         )
         : ShopAdminService.Result.fail("Shop/listing ID tidak valid.");
   }

   public ShopAdminService.Result setSlot(String actor, String rawShopId, String rawListingId, int slot) {
      if (slot < 0) {
         return ShopAdminService.Result.fail("Slot tidak boleh negatif.");
      } else {
         String shopId = normalizeOrNull(rawShopId, "shop");
         String listingId = normalizeOrNull(rawListingId, "listing");
         return shopId != null && listingId != null
            ? this.mutate(
               actor,
               "LISTING_SLOT",
               "shop=" + shopId + "; listing=" + listingId + "; slot=" + slot,
               yaml -> requireListing(yaml, shopId, listingId).set("slot", slot)
            )
            : ShopAdminService.Result.fail("Shop/listing ID tidak valid.");
      }
   }

   public ShopAdminService.Result setInitialStock(String actor, String rawShopId, String rawListingId, int value) {
      if (value < 0) {
         return ShopAdminService.Result.fail("initial-stock tidak boleh negatif.");
      } else {
         String shopId = normalizeOrNull(rawShopId, "shop");
         String listingId = normalizeOrNull(rawListingId, "listing");
         return shopId != null && listingId != null
            ? this.mutate(
               actor,
               "LISTING_INITIAL_STOCK",
               "shop=" + shopId + "; listing=" + listingId + "; value=" + value,
               yaml -> requireListing(yaml, shopId, listingId).set("initial-stock", value)
            )
            : ShopAdminService.Result.fail("Shop/listing ID tidak valid.");
      }
   }

   public ShopAdminService.Result setMaxStock(String actor, String rawShopId, String rawListingId, int value) {
      if (value < 0) {
         return ShopAdminService.Result.fail("max-stock tidak boleh negatif.");
      } else {
         String shopId = normalizeOrNull(rawShopId, "shop");
         String listingId = normalizeOrNull(rawListingId, "listing");
         return shopId != null && listingId != null
            ? this.mutate(
               actor,
               "LISTING_MAX_STOCK",
               "shop=" + shopId + "; listing=" + listingId + "; value=" + value,
               yaml -> requireListing(yaml, shopId, listingId).set("max-stock", value)
            )
            : ShopAdminService.Result.fail("Shop/listing ID tidak valid.");
      }
   }

   public synchronized ShopAdminService.Result changeRuntimeStock(
      String actor, String rawShopId, String rawListingId, ShopAdminService.StockOperation operation, int value
   ) {
      if (this.mutationJournal.isBlocked()) {
         return ShopAdminService.Result.fail("Stock admin diblokir karena admin mutation recovery belum sehat: " + this.mutationJournal.statusSummary());
      } else if (this.plugin.isEconomySafetyStopped()) {
         return ShopAdminService.Result.fail("Stock admin diblokir saat economy safety stop aktif. Selesaikan recovery terlebih dahulu.");
      } else if (value < 0) {
         return ShopAdminService.Result.fail("Jumlah stock tidak boleh negatif.");
      } else {
         String shopId = normalizeOrNull(rawShopId, "shop");
         String listingId = normalizeOrNull(rawListingId, "listing");
         if (shopId != null && listingId != null) {
            Optional<Shop> shopOptional = this.plugin.findRuntimeShop(shopId);
            if (shopOptional.isEmpty()) {
               return ShopAdminService.Result.fail("Shop runtime '" + shopId + "' tidak ditemukan.");
            } else {
               Shop shop = shopOptional.get();
               ShopListing listing = shop.listings().get(listingId);
               if (listing == null) {
                  return ShopAdminService.Result.fail("Listing runtime '" + listingId + "' tidak ditemukan.");
               } else {
                  int before = this.stocks.getStock(shopId, listingId);

                  long candidate = switch (operation) {
                     case SET -> value;
                     case ADD -> (long)before + value;
                     case REMOVE -> (long)before - value;
                  };
                  if (candidate >= 0L && candidate <= listing.maxStock()) {
                     String detail = "shop=" + shopId + "; listing=" + listingId + "; operation=" + operation + "; before=" + before + "; after=" + candidate;

                     try {
                        this.audit.record(actor, "STOCK_CHANGE_REQUEST", detail);
                     } catch (IOException var18) {
                        return ShopAdminService.Result.fail("Perubahan dibatalkan karena admin audit tidak dapat ditulis: " + var18.getMessage());
                     }

                     try {
                        this.stocks.setStock(shopId, listing, (int)candidate);
                     } catch (RuntimeException | IOException var17) {
                        this.tryRecordFailure(actor, "STOCK_CHANGE_FAILED", detail + "; error=" + var17.getMessage());
                        return ShopAdminService.Result.fail("Gagal menyimpan stock: " + var17.getMessage());
                     }

                     try {
                        this.audit.record(actor, "STOCK_CHANGE_SUCCESS", detail);
                     } catch (IOException var16) {
                        this.plugin.getLogger().severe("Stock berubah tetapi success admin audit gagal ditulis: " + var16.getMessage());
                        return ShopAdminService.Result.ok(
                           "Stock berhasil diubah " + before + " -> " + candidate + ", tetapi success-audit gagal ditulis; cek console."
                        );
                     }

                     return ShopAdminService.Result.ok("Stock berhasil diubah " + before + " -> " + candidate + ".");
                  } else {
                     return ShopAdminService.Result.fail("Stock hasil harus 0-" + listing.maxStock() + ". Current=" + before + ", requested=" + candidate + ".");
                  }
               }
            }
         } else {
            return ShopAdminService.Result.fail("Shop/listing ID tidak valid.");
         }
      }
   }

   private synchronized ShopAdminService.Result mutate(String actor, String action, String detail, ShopAdminService.YamlMutation mutation) {
      if (this.mutationJournal.isBlocked()) {
         return ShopAdminService.Result.fail("Mutation diblokir karena admin mutation recovery belum sehat: " + this.mutationJournal.statusSummary());
      } else {
         try {
            ShopsSchemaManager.ensureCurrent(this.shopsFile, this.plugin.getLogger());
         } catch (IOException var16) {
            return ShopAdminService.Result.fail("Mutation diblokir karena schema shops.yml tidak sehat: " + var16.getMessage());
         }

         try {
            this.audit.record(actor, action + "_REQUEST", detail);
         } catch (IOException var15) {
            return ShopAdminService.Result.fail("Perubahan dibatalkan karena admin audit tidak dapat ditulis: " + var15.getMessage());
         }

         byte[] original;
         YamlConfiguration yaml;
         try {
            original = Files.readAllBytes(this.shopsFile.toPath());
            yaml = this.loadStrict(this.shopsFile);
            mutation.apply(yaml);
            ShopsSchemaManager.stampMutation(yaml);
            this.validateCandidate(yaml);
         } catch (RuntimeException | IOException var14) {
            this.tryRecordFailure(actor, action + "_REJECTED", detail + "; error=" + var14.getMessage());
            this.cleanupTemps();
            return ShopAdminService.Result.fail(var14.getMessage());
         }

         try {
            Files.copy(this.shopsFile.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            yaml.save(this.writeTempFile);
            this.loadStrict(this.writeTempFile);
            byte[] candidateBytes = Files.readAllBytes(this.writeTempFile.toPath());
            this.mutationJournal.begin(actor, action, detail, original, candidateBytes);
            moveReplace(this.writeTempFile, this.shopsFile);
            this.mutationJournal.stage("LIVE_REPLACED");
         } catch (IOException var13) {
            this.mutationJournal.block("Gagal menulis shops.yml pada mutation " + action + ": " + var13.getMessage());
            this.cleanupTemps();
            this.tryRecordFailure(actor, action + "_FAILED", detail + "; writeError=" + var13.getMessage());
            return ShopAdminService.Result.fail("Gagal menulis shops.yml secara atomic. Mutation admin dikunci sampai recovery: " + var13.getMessage());
         }

         CdrVephilimEconomy.ReloadResult reload = this.plugin.reloadRuntime();
         if (!reload.success()) {
            boolean rollbackHealthy = false;

            String rollbackMessage;
            try {
               Files.write(this.shopsFile.toPath(), original);
               CdrVephilimEconomy.ReloadResult rollbackReload = this.plugin.reloadRuntime();
               rollbackHealthy = rollbackReload.success();
               rollbackMessage = rollbackHealthy
                  ? "runtime lama dipulihkan"
                  : "rollback file berhasil tetapi reload rollback gagal: " + rollbackReload.message();
            } catch (IOException var11) {
               rollbackMessage = "rollback file gagal: " + var11.getMessage();
            }

            if (rollbackHealthy) {
               this.mutationJournal.complete("ROLLED_BACK");
            } else {
               this.mutationJournal.block("Mutation " + action + " gagal dan rollback runtime tidak dapat dibuktikan sehat: " + rollbackMessage);
            }

            this.tryRecordFailure(actor, action + "_FAILED", detail + "; reloadError=" + reload.message() + "; " + rollbackMessage);
            this.cleanupTemps();
            return ShopAdminService.Result.fail("Perubahan gagal diterapkan: " + reload.message() + "; " + rollbackMessage + ".");
         } else {
            this.mutationJournal.stage("RUNTIME_RELOADED");

            try {
               this.audit.record(actor, action + "_SUCCESS", detail);
            } catch (IOException var12) {
               this.plugin.getLogger().severe("Admin change sukses tetapi success audit gagal ditulis: " + var12.getMessage());
               this.mutationJournal.complete("COMMITTED_AUDIT_WARNING");
               this.cleanupTemps();
               return ShopAdminService.Result.ok("Perubahan berhasil dan runtime direload, tetapi success-audit gagal ditulis; cek console.");
            }

            this.mutationJournal.complete("COMMITTED");
            this.cleanupTemps();
            return this.mutationJournal.isBlocked()
               ? ShopAdminService.Result.ok(
                  "Perubahan berhasil diterapkan, tetapi cleanup recovery journal gagal. Mutation admin berikutnya dikunci; cek console."
               )
               : ShopAdminService.Result.ok("Perubahan berhasil diterapkan dan runtime direload tanpa restart.");
         }
      }
   }

   private void validateCandidate(YamlConfiguration yaml) throws IOException {
      try {
         yaml.save(this.candidateFile);
         ShopsSchemaManager.SchemaStatus schema = ShopsSchemaManager.inspect(this.candidateFile);
         if (!schema.current()) {
            throw new IOException("Candidate masih memakai legacy schema v" + schema.schema() + ".");
         }

         ShopRegistry candidate = new ShopRegistry();
         candidate.load(this.candidateFile, this.plugin.getLogger());
         if (candidate.rejectedDefinitionCount() > 0) {
            throw new IOException("Candidate ditolak: ada " + candidate.rejectedDefinitionCount() + " definisi invalid.");
         }
      } finally {
         try {
            Files.deleteIfExists(this.candidateFile.toPath());
         } catch (IOException var9) {
         }
      }
   }

   private YamlConfiguration loadStrict(File source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(source);
         return yaml;
      } catch (InvalidConfigurationException var4) {
         throw new IOException("Invalid YAML in " + source.getName() + ": " + var4.getMessage(), var4);
      }
   }

   private static ConfigurationSection requireShop(YamlConfiguration yaml, String shopId) {
      ConfigurationSection section = yaml.getConfigurationSection("shops." + shopId);
      if (section == null) {
         throw new IllegalArgumentException("Shop '" + shopId + "' tidak ditemukan.");
      } else {
         return section;
      }
   }

   private static ConfigurationSection requireListing(YamlConfiguration yaml, String shopId, String listingId) {
      ConfigurationSection shop = requireShop(yaml, shopId);
      ConfigurationSection listing = shop.getConfigurationSection("listings." + listingId);
      if (listing == null) {
         throw new IllegalArgumentException("Listing '" + listingId + "' tidak ditemukan di shop '" + shopId + "'.");
      } else {
         return listing;
      }
   }

   private void tryRecordFailure(String actor, String action, String detail) {
      try {
         this.audit.record(actor, action, detail);
      } catch (IOException var5) {
         this.plugin.getLogger().severe("Gagal menulis admin audit failure: " + var5.getMessage());
      }
   }

   private void cleanupTemps() {
      try {
         Files.deleteIfExists(this.candidateFile.toPath());
         Files.deleteIfExists(this.writeTempFile.toPath());
      } catch (IOException var2) {
         this.plugin.getLogger().warning("Gagal membersihkan admin temp file: " + var2.getMessage());
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private static String normalizeOrNull(String raw, String type) {
      try {
         return normalizeId(raw, type);
      } catch (IllegalArgumentException var3) {
         return null;
      }
   }

   private static String normalizeId(String raw, String type) {
      String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
      if (!SAFE_ID.matcher(normalized).matches()) {
         throw new IllegalArgumentException(type + " id harus cocok [a-z0-9_-], maksimal 48 karakter: " + raw);
      } else {
         return normalized;
      }
   }

   public record Result(boolean success, String message) {
      public static ShopAdminService.Result ok(String message) {
         return new ShopAdminService.Result(true, message);
      }

      public static ShopAdminService.Result fail(String message) {
         return new ShopAdminService.Result(false, message != null && !message.isBlank() ? message : "unknown error");
      }
   }

   public static enum StockOperation {
      SET,
      ADD,
      REMOVE;
   }

   @FunctionalInterface
   private interface YamlMutation {
      void apply(YamlConfiguration var1);
   }
}
