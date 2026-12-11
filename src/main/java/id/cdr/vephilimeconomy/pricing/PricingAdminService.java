package id.cdr.vephilimeconomy.pricing;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.admin.AdminAuditService;
import id.cdr.vephilimeconomy.shop.Shop;
import id.cdr.vephilimeconomy.shop.ShopListing;
import id.cdr.vephilimeconomy.transaction.TransactionType;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class PricingAdminService {
   private static final int SCHEMA_VERSION = 1;
   private final CdrVephilimEconomy plugin;
   private final AdminAuditService audit;
   private final File file;
   private final File backup;
   private final File temp;

   public PricingAdminService(CdrVephilimEconomy plugin, AdminAuditService audit) {
      this.plugin = plugin;
      this.audit = audit;
      this.file = new File(plugin.getDataFolder(), "pricing.yml");
      this.backup = new File(plugin.getDataFolder(), "pricing.yml.admin.bak");
      this.temp = new File(plugin.getDataFolder(), "pricing.yml.admin.tmp");
   }

   public PricingAdminService.Result setGlobal(String actor, boolean enabled) {
      return this.mutate(actor, "PRICING_GLOBAL", "enabled=" + enabled, yaml -> yaml.set("enabled", enabled));
   }

   public PricingAdminService.Result setStability(String actor, String rawField, int value) {
      String field = normalizeStabilityField(rawField);
      if (field == null) {
         return PricingAdminService.Result.fail("Field stability harus quote-cooldown, min-stock-change, atau reversal-cooldown.");
      } else if (!field.equals("quote-cooldown-seconds") || value >= 1 && value <= 3600) {
         if (!field.equals("min-stock-change-to-resample") || value >= 1 && value <= 2304) {
            return !field.equals("reversal-cooldown-seconds") || value >= 0 && value <= 600
               ? this.mutate(actor, "PRICING_STABILITY", field + "=" + value, yaml -> yaml.set("stability." + field, value))
               : PricingAdminService.Result.fail("reversal-cooldown harus 0-600 detik.");
         } else {
            return PricingAdminService.Result.fail("min-stock-change harus 1-2304 item.");
         }
      } else {
         return PricingAdminService.Result.fail("quote-cooldown harus 1-3600 detik.");
      }
   }

   public PricingAdminService.Result setListing(String actor, String rawShopId, String rawListingId, String rawField, String rawValue) {
      String shopId = normalizeId(rawShopId);
      String listingId = normalizeId(rawListingId);
      if (!shopId.isBlank() && !listingId.isBlank()) {
         Shop shop = this.plugin.findRuntimeShop(shopId).orElse(null);
         ShopListing listing = shop == null ? null : shop.listings().get(listingId);
         if (listing == null) {
            return PricingAdminService.Result.fail("Runtime listing tidak ditemukan: " + shopId + "/" + listingId);
         } else {
            String field = normalizePolicyField(rawField);
            if (field == null) {
               return PricingAdminService.Result.fail("Field harus enabled, target, sensitivity, min, atau max.");
            } else {
               String path = "shops." + shopId + "." + listingId + "." + field;
               if (field.equals("enabled")) {
                  Boolean enabled = parseBoolean(rawValue);
                  return enabled == null
                     ? PricingAdminService.Result.fail("enabled harus true/false atau on/off.")
                     : this.mutate(actor, "PRICING_POLICY", shopId + "/" + listingId + " " + field + "=" + enabled, yaml -> yaml.set(path, enabled));
               } else {
                  Double value = parseFinite(rawValue);
                  if (value == null) {
                     return PricingAdminService.Result.fail("Nilai pricing harus angka finite.");
                  } else {
                     PricingAdminService.Result bound = validateSingleField(field, value);
                     return !bound.success()
                        ? bound
                        : this.mutate(actor, "PRICING_POLICY", shopId + "/" + listingId + " " + field + "=" + value, yaml -> yaml.set(path, value));
                  }
               }
            }
         }
      } else {
         return PricingAdminService.Result.fail("Shop/listing tidak valid.");
      }
   }

   public List<String> show(String rawShopId, String rawListingId) {
      String shopId = normalizeId(rawShopId);
      String listingId = normalizeId(rawListingId);
      List<String> lines = new ArrayList<>();

      try {
         YamlConfiguration yaml = loadStrict(this.file);
         String path = "shops." + shopId + "." + listingId;
         ConfigurationSection section = yaml.getConfigurationSection(path);
         if (section == null) {
            return List.of("§c[CVE Pricing] Policy tidak ditemukan: " + shopId + "/" + listingId);
         } else {
            lines.add("§6[CVE Pricing] §f" + shopId + "/" + listingId);
            lines.add("§7global=§f" + yaml.getBoolean("enabled", false) + " §7enabled=§f" + section.getBoolean("enabled", false));
            lines.add("§7target=§f" + section.getDouble("target-stock-ratio", 0.5) + " §7sensitivity=§f" + section.getDouble("sensitivity", 0.5));
            lines.add("§7min=§f" + section.getDouble("min-multiplier", 0.75) + " §7max=§f" + section.getDouble("max-multiplier", 1.5));
            DynamicPricingService pricing = this.plugin.dynamicPricingService();
            Shop shop = this.plugin.findRuntimeShop(shopId).orElse(null);
            ShopListing listing = shop == null ? null : shop.listings().get(listingId);
            if (pricing != null && listing != null) {
               int stock = this.readPersistedStock(shopId, listingId);
               DynamicPricingService.PriceQuote buy = pricing.quote(shop, listing, stock, TransactionType.BUY);
               DynamicPricingService.PriceQuote sell = pricing.quote(shop, listing, stock, TransactionType.SELL);
               lines.add("§7stock=§f" + stock + "/" + listing.maxStock() + " §7multiplier=§f" + buy.multiplier());
               lines.add(
                  "§7BUY base/effective=§f"
                     + listing.buyPrice()
                     + "/"
                     + buy.effectivePrice()
                     + " §7SELL base/effective=§f"
                     + listing.sellPrice()
                     + "/"
                     + sell.effectivePrice()
               );
            }

            return List.copyOf(lines);
         }
      } catch (IOException var15) {
         return List.of("§c[CVE Pricing] Gagal membaca pricing.yml: " + compact(var15.getMessage()));
      }
   }

   public String status() {
      try {
         YamlConfiguration yaml = loadStrict(this.file);
         validate(yaml);
         return "schema=v"
            + yaml.getInt("meta.schema", -1)
            + ", global="
            + yaml.getBoolean("enabled", false)
            + ", runtime="
            + this.plugin.pricingStatusSummary()
            + ", audit="
            + (this.audit != null && this.audit.isWritable() ? "OK" : "BLOCKED");
      } catch (IOException var2) {
         return "INVALID(" + compact(var2.getMessage()) + ")";
      }
   }

   private int readPersistedStock(String shopId, String listingId) throws IOException {
      File stockFile = new File(this.plugin.getDataFolder(), "stock.yml");
      YamlConfiguration stock = loadStrict(stockFile);
      return Math.max(0, stock.getInt("shops." + shopId + "." + listingId, 0));
   }

   private synchronized PricingAdminService.Result mutate(String actor, String action, String detail, PricingAdminService.Mutation mutation) {
      if (this.audit != null && this.audit.isWritable()) {
         try {
            this.audit.record(actor, action + "_REQUEST", detail);
         } catch (IOException var11) {
            return PricingAdminService.Result.fail("Gagal menulis admin audit request: " + var11.getMessage());
         }

         byte[] original;
         try {
            original = Files.readAllBytes(this.file.toPath());
            YamlConfiguration yaml = loadStrict(this.file);
            if (yaml.getInt("meta.schema", -1) != 1) {
               return this.reject(actor, action, detail, "schema pricing bukan v1");
            }

            mutation.apply(yaml);
            yaml.set("meta.updated-at", Instant.now().toString());
            validate(yaml);
            yaml.save(this.temp);
            validate(loadStrict(this.temp));
            Files.copy(this.file.toPath(), this.backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
            moveReplace(this.temp, this.file);
         } catch (Exception var12) {
            this.deleteTemp();
            return this.reject(actor, action, detail, "candidate rejected: " + compact(var12.getMessage()));
         }

         CdrVephilimEconomy.ReloadResult reload = this.plugin.reloadRuntime();
         if (!reload.success()) {
            String rollback;
            try {
               Files.write(this.file.toPath(), original);
               CdrVephilimEconomy.ReloadResult restored = this.plugin.reloadRuntime();
               rollback = restored.success() ? "runtime restored" : "RESTORE RELOAD FAILED: " + restored.message();
            } catch (Exception var9) {
               rollback = "RESTORE FILE FAILED: " + var9.getMessage();
            }

            this.deleteTemp();
            return this.reject(actor, action, detail, "runtime apply failed: " + reload.message() + "; " + rollback);
         } else {
            this.deleteTemp();

            try {
               this.audit.record(actor, action + "_SUCCESS", detail);
            } catch (IOException var10) {
               this.plugin.getLogger().warning("Pricing mutation berhasil tetapi SUCCESS audit gagal: " + var10.getMessage());
            }

            return PricingAdminService.Result.ok("Pricing mutation diterapkan: " + detail + ".");
         }
      } else {
         return PricingAdminService.Result.fail("Admin audit tidak writable; mutation pricing ditolak fail-closed.");
      }
   }

   private PricingAdminService.Result reject(String actor, String action, String detail, String reason) {
      try {
         this.audit.record(actor, action + "_REJECTED", detail + "; reason=" + reason);
      } catch (IOException var6) {
         this.plugin.getLogger().warning("Gagal menulis pricing rejection audit: " + var6.getMessage());
      }

      return PricingAdminService.Result.fail(reason);
   }

   private static void validate(YamlConfiguration yaml) throws IOException {
      if (yaml.getInt("meta.schema", -1) != 1) {
         throw new IOException("unsupported pricing schema");
      } else {
         int quoteCooldown = yaml.getInt("stability.quote-cooldown-seconds", 30);
         int stockDelta = yaml.getInt("stability.min-stock-change-to-resample", 8);
         int reversal = yaml.getInt("stability.reversal-cooldown-seconds", 15);
         if (quoteCooldown < 1 || quoteCooldown > 3600) {
            throw new IOException("quote-cooldown out of range");
         } else if (stockDelta >= 1 && stockDelta <= 2304) {
            if (reversal >= 0 && reversal <= 600) {
               ConfigurationSection shops = yaml.getConfigurationSection("shops");
               if (shops != null) {
                  for (String shopId : shops.getKeys(false)) {
                     ConfigurationSection listings = shops.getConfigurationSection(shopId);
                     if (listings != null) {
                        for (String listingId : listings.getKeys(false)) {
                           ConfigurationSection section = listings.getConfigurationSection(listingId);
                           if (section != null) {
                              double target = section.getDouble("target-stock-ratio", 0.5);
                              double sensitivity = section.getDouble("sensitivity", 0.5);
                              double min = section.getDouble("min-multiplier", 0.75);
                              double max = section.getDouble("max-multiplier", 1.5);
                              if (Double.isFinite(target) && !(target < 0.05) && !(target > 0.95)) {
                                 if (Double.isFinite(sensitivity) && !(sensitivity < 0.0) && !(sensitivity > 5.0)) {
                                    if (Double.isFinite(min) && !(min <= 0.0) && !(min > 10.0)) {
                                       if (Double.isFinite(max) && !(max <= 0.0) && !(max > 10.0) && !(max < min)) {
                                          continue;
                                       }

                                       throw new IOException("invalid max multiplier for " + shopId + "/" + listingId);
                                    }

                                    throw new IOException("invalid min multiplier for " + shopId + "/" + listingId);
                                 }

                                 throw new IOException("invalid sensitivity for " + shopId + "/" + listingId);
                              }

                              throw new IOException("invalid target for " + shopId + "/" + listingId);
                           }
                        }
                     }
                  }
               }
            } else {
               throw new IOException("reversal-cooldown out of range");
            }
         } else {
            throw new IOException("min-stock-change out of range");
         }
      }
   }

   private static PricingAdminService.Result validateSingleField(String field, double value) {
      if (!field.equals("target-stock-ratio") || !(value < 0.05) && !(value > 0.95)) {
         if (!field.equals("sensitivity") || !(value < 0.0) && !(value > 5.0)) {
            return !field.equals("min-multiplier") && !field.equals("max-multiplier") || !(value <= 0.0) && !(value > 10.0)
               ? PricingAdminService.Result.ok("OK")
               : PricingAdminService.Result.fail("multiplier harus >0 sampai 10.");
         } else {
            return PricingAdminService.Result.fail("sensitivity harus 0-5.");
         }
      } else {
         return PricingAdminService.Result.fail("target harus 0.05-0.95.");
      }
   }

   private static String normalizePolicyField(String field) {
      if (field == null) {
         return null;
      } else {
         String var1 = field.toLowerCase(Locale.ROOT);

         return switch (var1) {
            case "enabled", "enable" -> "enabled";
            case "target", "target-stock-ratio" -> "target-stock-ratio";
            case "sensitivity", "sens" -> "sensitivity";
            case "min", "min-multiplier" -> "min-multiplier";
            case "max", "max-multiplier" -> "max-multiplier";
            default -> null;
         };
      }
   }

   private static String normalizeStabilityField(String field) {
      if (field == null) {
         return null;
      } else {
         String var1 = field.toLowerCase(Locale.ROOT);

         return switch (var1) {
            case "quote-cooldown", "quote-cooldown-seconds" -> "quote-cooldown-seconds";
            case "min-stock-change", "min-stock-change-to-resample" -> "min-stock-change-to-resample";
            case "reversal-cooldown", "reversal-cooldown-seconds" -> "reversal-cooldown-seconds";
            default -> null;
         };
      }
   }

   public static String normalizeId(String value) {
      return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
   }

   public static Double parseFinite(String value) {
      try {
         double parsed = Double.parseDouble(value);
         return Double.isFinite(parsed) ? parsed : null;
      } catch (Exception var3) {
         return null;
      }
   }

   public static Boolean parseBoolean(String value) {
      if (value == null) {
         return null;
      } else {
         String var1 = value.toLowerCase(Locale.ROOT);

         return switch (var1) {
            case "true", "on", "enable", "enabled", "yes" -> true;
            case "false", "off", "disable", "disabled", "no" -> false;
            default -> null;
         };
      }
   }

   private static YamlConfiguration loadStrict(File source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(source);
         return yaml;
      } catch (InvalidConfigurationException var3) {
         throw new IOException("invalid YAML: " + var3.getMessage(), var3);
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private void deleteTemp() {
      try {
         Files.deleteIfExists(this.temp.toPath());
      } catch (IOException var2) {
         this.plugin.getLogger().warning("Gagal membersihkan pricing admin temp: " + var2.getMessage());
      }
   }

   private static String compact(String value) {
      if (value != null && !value.isBlank()) {
         String compact = value.replace('\n', ' ').replace('\r', ' ');
         return compact.length() <= 180 ? compact : compact.substring(0, 177) + "...";
      } else {
         return "unknown";
      }
   }

   @FunctionalInterface
   private interface Mutation {
      void apply(YamlConfiguration var1) throws Exception;
   }

   public record Result(boolean success, String message) {
      public static PricingAdminService.Result ok(String message) {
         return new PricingAdminService.Result(true, message);
      }

      public static PricingAdminService.Result fail(String message) {
         return new PricingAdminService.Result(false, message);
      }
   }
}
