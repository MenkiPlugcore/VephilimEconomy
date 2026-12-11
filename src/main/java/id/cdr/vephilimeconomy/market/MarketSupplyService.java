package id.cdr.vephilimeconomy.market;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.admin.AdminAuditService;
import id.cdr.vephilimeconomy.admin.ShopAdminService;
import id.cdr.vephilimeconomy.shop.Shop;
import id.cdr.vephilimeconomy.shop.ShopListing;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Map.Entry;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class MarketSupplyService {
   public static final int SCHEMA_VERSION = 1;
   private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_-]{1,48}");
   private final CdrVephilimEconomy plugin;
   private final AdminAuditService adminAudit;
   private final Logger logger;
   private final File file;
   private final File backupFile;
   private final File tempFile;
   private final File historyFile;
   private final File stockFile;
   private final Map<String, MarketSupplyService.SupplyEntry> entries = new LinkedHashMap<>();
   private boolean healthy = true;
   private String healthDetail = "OK";

   public MarketSupplyService(CdrVephilimEconomy plugin, AdminAuditService adminAudit) {
      this.plugin = plugin;
      this.adminAudit = adminAudit;
      this.logger = plugin.getLogger();
      this.file = new File(plugin.getDataFolder(), "market-supply.yml");
      this.backupFile = new File(plugin.getDataFolder(), "market-supply.yml.bak");
      this.tempFile = new File(plugin.getDataFolder(), "market-supply.yml.tmp");
      this.historyFile = new File(new File(plugin.getDataFolder(), "logs"), "market-supply.log");
      this.stockFile = new File(plugin.getDataFolder(), "stock.yml");
   }

   public synchronized void load() throws IOException {
      this.ensureDefaultFile();
      Map<String, MarketSupplyService.SupplyEntry> loaded = this.readStrict(this.file);
      this.entries.clear();
      this.entries.putAll(loaded);
      this.healthy = true;
      this.healthDetail = "OK";
      this.recoverPendingAutomatically();
   }

   public synchronized String statusSummary() {
      long completed = this.entries.values().stream().filter(entry -> entry.state().terminal()).count();
      long unresolved = this.entries.values().stream().filter(entry -> !entry.state().terminal()).count();
      return (this.healthy ? "OK" : "BLOCKED")
         + "(schema=v1, entries="
         + this.entries.size()
         + ", terminal="
         + completed
         + ", unresolved="
         + unresolved
         + ", detail="
         + compact(this.healthDetail)
         + ")";
   }

   public synchronized Optional<MarketSupplyService.SupplyEntry> find(String rawId) {
      return rawId == null ? Optional.empty() : Optional.ofNullable(this.entries.get(rawId.trim().toLowerCase(Locale.ROOT)));
   }

   public synchronized List<MarketSupplyService.SupplyEntry> all() {
      return Collections.unmodifiableList(new ArrayList<>(this.entries.values()));
   }

   public synchronized List<String> showLines(String rawId) {
      MarketSupplyService.SupplyEntry entry = this.find(rawId).orElse(null);
      return entry == null
         ? List.of("§c[CVE Supply] Supply event tidak ditemukan: " + rawId)
         : List.of(
            "§6[CVE Supply] §f" + entry.id() + " §7- " + entry.state(),
            "§7scope=§f" + entry.shopId() + "/" + entry.listingId() + " §7amount=§f+" + entry.amount(),
            "§7stock=§f" + entry.beforeStock() + " -> " + entry.afterStock(),
            "§7createdBy=§f" + entry.actor() + " §7createdAt=§f" + entry.createdAt(),
            "§7updatedAt=§f" + entry.updatedAt() + " §7announcement=§f" + (entry.announcement().isBlank() ? "-" : entry.announcement())
         );
   }

   public synchronized MarketSupplyService.Result create(String actor, String rawId, String rawShopId, String rawListingId, int amount, String announcement) {
      if (!this.healthy) {
         return MarketSupplyService.Result.fail("Supply engine fail-closed: " + this.healthDetail);
      } else if (!this.auditReady()) {
         return MarketSupplyService.Result.fail("Admin audit tidak writable; supply mutation ditolak fail-closed.");
      } else {
         String id;
         String shopId;
         String listingId;
         try {
            id = normalizeId(rawId);
            shopId = normalizeId(rawShopId);
            listingId = normalizeId(rawListingId);
         } catch (IllegalArgumentException var32) {
            return MarketSupplyService.Result.fail(var32.getMessage());
         }

         if (this.entries.containsKey(id)) {
            return MarketSupplyService.Result.fail("Supply event ID sudah pernah dipakai: " + id);
         } else if (amount <= 0) {
            return MarketSupplyService.Result.fail("Supply amount harus > 0.");
         } else if (this.plugin.isEconomySafetyStopped()) {
            return MarketSupplyService.Result.fail("Supply ditolak saat economy safety stop aktif.");
         } else {
            Shop shop = this.plugin.findRuntimeShop(shopId).orElse(null);
            if (shop == null) {
               return MarketSupplyService.Result.fail("Shop runtime tidak ditemukan: " + shopId);
            } else {
               ShopListing listing = shop.listings().get(listingId);
               if (listing == null) {
                  return MarketSupplyService.Result.fail("Listing runtime tidak ditemukan: " + shopId + "/" + listingId);
               } else {
                  int before;
                  try {
                     before = this.readCurrentStock(shopId, listingId);
                  } catch (IOException var31) {
                     this.block("Stock snapshot tidak dapat dibaca sebelum supply: " + var31.getMessage());
                     return MarketSupplyService.Result.fail(this.healthDetail);
                  }

                  long candidate = (long)before + amount;
                  if (candidate > listing.maxStock()) {
                     return MarketSupplyService.Result.fail(
                        "Supply melebihi max-stock. Current=" + before + ", amount=" + amount + ", max=" + listing.maxStock() + "."
                     );
                  } else {
                     String cleanActor = sanitize(actor);
                     String cleanAnnouncement = sanitizeMessage(announcement);
                     Instant now = Instant.now();
                     MarketSupplyService.SupplyEntry prepared = new MarketSupplyService.SupplyEntry(
                        id,
                        MarketSupplyService.SupplyState.PREPARED,
                        cleanActor,
                        shopId,
                        listingId,
                        amount,
                        before,
                        (int)candidate,
                        now,
                        now,
                        cleanAnnouncement
                     );
                     String detail = summary(prepared);

                     try {
                        this.adminAudit.record(cleanActor, "MARKET_SUPPLY_REQUEST", detail);
                     } catch (IOException var30) {
                        return MarketSupplyService.Result.fail("Supply dibatalkan karena admin audit request gagal: " + compact(var30.getMessage()));
                     }

                     this.entries.put(id, prepared);

                     try {
                        this.persist();
                     } catch (IOException var29) {
                        this.entries.remove(id);
                        this.block("PREPARED supply journal gagal dipersist: " + var29.getMessage());
                        this.auditBestEffort(cleanActor, "MARKET_SUPPLY_FAILED", detail + "; stage=PREPARE; error=" + var29.getMessage());
                        return MarketSupplyService.Result.fail(this.healthDetail);
                     }

                     ShopAdminService.Result stockResult = this.plugin
                        .shopAdminService()
                        .changeRuntimeStock(cleanActor, shopId, listingId, ShopAdminService.StockOperation.ADD, amount);
                     if (!stockResult.success()) {
                        return this.finishFailedApply(prepared, stockResult.message());
                     } else {
                        int current;
                        try {
                           current = this.readCurrentStock(shopId, listingId);
                        } catch (IOException var28) {
                           this.block("Stock berubah tetapi verifikasi durable snapshot gagal: " + var28.getMessage());
                           return MarketSupplyService.Result.fail(
                              "Supply mungkin sudah diterapkan; engine dikunci untuk recovery: " + compact(var28.getMessage())
                           );
                        }

                        if (current != prepared.afterStock()) {
                           this.block("Supply ambiguous setelah apply: expected=" + prepared.afterStock() + ", current=" + current + ", id=" + id);
                           return MarketSupplyService.Result.fail(this.healthDetail);
                        } else {
                           MarketSupplyService.SupplyEntry applied = prepared.withState(MarketSupplyService.SupplyState.APPLIED, Instant.now());
                           this.entries.put(id, applied);

                           try {
                              this.persist();
                           } catch (IOException var27) {
                              this.block("Stock sudah berubah tetapi APPLIED evidence gagal dipersist untuk " + id + ": " + var27.getMessage());
                              return MarketSupplyService.Result.fail(
                                 "Stock sudah berubah, tetapi supply journal belum final. Jangan ulang event; lakukan recovery. " + compact(var27.getMessage())
                              );
                           }

                           try {
                              this.adminAudit.record(cleanActor, "MARKET_SUPPLY_SUCCESS", summary(applied));
                           } catch (IOException var26) {
                              this.block("Supply applied tetapi success admin audit gagal: " + var26.getMessage());
                              return MarketSupplyService.Result.fail("Stock sudah berubah; success audit gagal. Supply engine dikunci sampai recovery.");
                           }

                           MarketSupplyService.SupplyEntry completed = applied.withState(MarketSupplyService.SupplyState.COMPLETED, Instant.now());
                           this.entries.put(id, completed);

                           try {
                              this.persist();
                              this.appendHistory(cleanActor, "MARKET_SUPPLY_COMPLETED", summary(completed));
                           } catch (IOException var25) {
                              this.entries.put(id, applied);
                              this.block("Supply applied tetapi completion evidence gagal dipersist: " + var25.getMessage());
                              return MarketSupplyService.Result.fail("Stock sudah berubah; completion journal gagal. Recovery diperlukan.");
                           }

                           this.broadcast(
                              cleanAnnouncement.isBlank()
                                 ? "Kiriman kerajaan tiba: +" + amount + " stock " + shopId + "/" + listingId + "."
                                 : cleanAnnouncement
                           );
                           return MarketSupplyService.Result.ok("Supply " + id + " selesai: " + before + " -> " + candidate + ".");
                        }
                     }
                  }
               }
            }
         }
      }
   }

   public synchronized MarketSupplyService.Result recover(String actor, String rawId, MarketSupplyService.RecoveryDecision decision) {
      if (!this.auditReady()) {
         return MarketSupplyService.Result.fail("Admin audit tidak writable; recovery ditolak.");
      } else {
         String id;
         try {
            id = normalizeId(rawId);
         } catch (IllegalArgumentException var13) {
            return MarketSupplyService.Result.fail(var13.getMessage());
         }

         MarketSupplyService.SupplyEntry entry = this.entries.get(id);
         if (entry == null) {
            return MarketSupplyService.Result.fail("Supply event tidak ditemukan: " + id);
         } else if (entry.state().terminal()) {
            return MarketSupplyService.Result.fail("Supply event sudah terminal: " + entry.state());
         } else {
            int current;
            try {
               current = this.readCurrentStock(entry.shopId(), entry.listingId());
            } catch (IOException var12) {
               return MarketSupplyService.Result.fail("Recovery tidak dapat membaca stock snapshot: " + var12.getMessage());
            }

            int expected = decision == MarketSupplyService.RecoveryDecision.APPLIED ? entry.afterStock() : entry.beforeStock();
            if (current != expected) {
               return MarketSupplyService.Result.fail(
                  "Recovery assertion tidak cocok. mode="
                     + decision
                     + ", expectedStock="
                     + expected
                     + ", currentStock="
                     + current
                     + ". Rekonsiliasi stock dulu, lalu ulangi recovery."
               );
            } else {
               MarketSupplyService.SupplyState state = decision == MarketSupplyService.RecoveryDecision.APPLIED
                  ? MarketSupplyService.SupplyState.RECOVERED_APPLIED
                  : MarketSupplyService.SupplyState.RECOVERED_NOT_APPLIED;
               MarketSupplyService.SupplyEntry recovered = entry.withState(state, Instant.now());
               this.entries.put(id, recovered);

               try {
                  this.persist();
                  this.adminAudit.record(sanitize(actor), "MARKET_SUPPLY_RECOVERY", summary(recovered));
                  this.appendHistory(actor, "MARKET_SUPPLY_RECOVERY", summary(recovered));
                  this.healthy = true;
                  this.healthDetail = "OK";
                  this.verifyNoAmbiguousPending();
                  return MarketSupplyService.Result.ok("Supply recovery " + id + " ditandai " + state + ".");
               } catch (IOException var11) {
                  this.block("Supply recovery gagal dipersist: " + var11.getMessage());
                  return MarketSupplyService.Result.fail(this.healthDetail);
               }
            }
         }
      }
   }

   private MarketSupplyService.Result finishFailedApply(MarketSupplyService.SupplyEntry prepared, String reason) {
      int current;
      try {
         current = this.readCurrentStock(prepared.shopId(), prepared.listingId());
      } catch (IOException var7) {
         this.block("Stock apply gagal dan current snapshot tidak dapat diverifikasi: " + var7.getMessage());
         return MarketSupplyService.Result.fail(this.healthDetail);
      }

      if (current != prepared.beforeStock()) {
         this.block("Stock apply melaporkan gagal tetapi stock berubah: id=" + prepared.id() + ", before=" + prepared.beforeStock() + ", current=" + current);
         return MarketSupplyService.Result.fail(this.healthDetail);
      } else {
         MarketSupplyService.SupplyEntry failed = prepared.withState(MarketSupplyService.SupplyState.FAILED_NOT_APPLIED, Instant.now());
         this.entries.put(prepared.id(), failed);

         try {
            this.persist();
            this.auditBestEffort(prepared.actor(), "MARKET_SUPPLY_FAILED", summary(failed) + "; reason=" + compact(reason));
            this.appendHistory(prepared.actor(), "MARKET_SUPPLY_FAILED", summary(failed) + "; reason=" + compact(reason));
         } catch (IOException var6) {
            this.block("Failed-not-applied evidence gagal dipersist: " + var6.getMessage());
            return MarketSupplyService.Result.fail(this.healthDetail);
         }

         return MarketSupplyService.Result.fail("Supply tidak diterapkan: " + reason);
      }
   }

   private void recoverPendingAutomatically() throws IOException {
      boolean changed = false;

      for (Entry<String, MarketSupplyService.SupplyEntry> mapEntry : new ArrayList<>(this.entries.entrySet())) {
         MarketSupplyService.SupplyEntry entry = mapEntry.getValue();
         if (!entry.state().terminal()) {
            int current;
            try {
               current = this.readCurrentStock(entry.shopId(), entry.listingId());
            } catch (IOException var8) {
               this.block("Pending supply " + entry.id() + " tidak dapat diverifikasi: " + var8.getMessage());
               return;
            }

            MarketSupplyService.SupplyState recoveredState;
            if (current == entry.afterStock()) {
               recoveredState = MarketSupplyService.SupplyState.RECOVERED_APPLIED;
            } else {
               if (current != entry.beforeStock()) {
                  this.block(
                     "Pending supply ambiguous: id="
                        + entry.id()
                        + ", before="
                        + entry.beforeStock()
                        + ", after="
                        + entry.afterStock()
                        + ", current="
                        + current
                  );
                  return;
               }

               recoveredState = MarketSupplyService.SupplyState.RECOVERED_NOT_APPLIED;
            }

            MarketSupplyService.SupplyEntry recovered = entry.withState(recoveredState, Instant.now());
            this.entries.put(entry.id(), recovered);
            changed = true;
            this.appendHistory("SYSTEM", "MARKET_SUPPLY_AUTO_RECOVERY", summary(recovered));
            this.auditBestEffort("SYSTEM", "MARKET_SUPPLY_AUTO_RECOVERY", summary(recovered));
         }
      }

      if (changed) {
         this.persist();
      }

      this.verifyNoAmbiguousPending();
   }

   private void verifyNoAmbiguousPending() {
      boolean unresolved = this.entries.values().stream().anyMatch(entry -> !entry.state().terminal());
      if (!unresolved) {
         this.healthy = true;
         this.healthDetail = "OK";
      }
   }

   private int readCurrentStock(String shopId, String listingId) throws IOException {
      if (!this.stockFile.isFile()) {
         throw new IOException("stock.yml tidak ditemukan");
      } else {
         YamlConfiguration yaml = loadYamlStrict(this.stockFile);
         if (yaml.get("shops." + shopId + "." + listingId) instanceof Number number) {
            double value = number.doubleValue();
            if (Double.isFinite(value) && value == Math.rint(value) && !(value < -2.1474836E9F) && !(value > 2.147483647E9)) {
               return number.intValue();
            } else {
               throw new IOException("Stock snapshot bukan integer valid untuk " + shopId + "/" + listingId);
            }
         } else {
            throw new IOException("Stock snapshot missing/non-number untuk " + shopId + "/" + listingId);
         }
      }
   }

   private boolean auditReady() {
      return this.adminAudit != null && this.adminAudit.isWritable();
   }

   private void auditBestEffort(String actor, String action, String detail) {
      if (this.adminAudit != null) {
         try {
            this.adminAudit.record(sanitize(actor), action, detail);
         } catch (IOException var5) {
            this.logger.warning("Gagal menulis market supply admin audit: " + var5.getMessage());
         }
      }
   }

   private void broadcast(String message) {
      if (message != null && !message.isBlank()) {
         this.plugin.getServer().broadcastMessage("§6[Pasar Kerajaan] §f" + message);
      }
   }

   private void appendHistory(String actor, String action, String detail) throws IOException {
      File parent = this.historyFile.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Could not create market supply history directory");
      } else {
         String line = Instant.now()
            + " | actor="
            + sanitize(actor)
            + " | action="
            + sanitize(action)
            + " | detail="
            + sanitize(detail)
            + System.lineSeparator();
         Files.writeString(
            this.historyFile.toPath(), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE
         );
      }
   }

   private void ensureDefaultFile() throws IOException {
      if (!this.file.isFile()) {
         File parent = this.file.getParentFile();
         if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create plugin data folder");
         } else {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("meta.schema", 1);
            yaml.set("meta.created-at", Instant.now().toString());
            yaml.createSection("entries");
            yaml.save(this.file);
         }
      }
   }

   private Map<String, MarketSupplyService.SupplyEntry> readStrict(File source) throws IOException {
      YamlConfiguration yaml = loadYamlStrict(source);
      if (yaml.getInt("meta.schema", -1) != 1) {
         throw new IOException("market-supply.yml schema tidak didukung");
      } else {
         Map<String, MarketSupplyService.SupplyEntry> loaded = new LinkedHashMap<>();
         ConfigurationSection section = yaml.getConfigurationSection("entries");
         if (section == null) {
            return loaded;
         } else {
            for (String rawId : section.getKeys(false)) {
               String id;
               try {
                  id = normalizeId(rawId);
               } catch (IllegalArgumentException var9) {
                  throw new IOException(var9.getMessage(), var9);
               }

               ConfigurationSection entrySection = section.getConfigurationSection(rawId);
               if (entrySection == null) {
                  throw new IOException("Supply entry invalid: " + id);
               }

               loaded.put(id, this.parseEntry(id, entrySection));
            }

            return loaded;
         }
      }
   }

   private MarketSupplyService.SupplyEntry parseEntry(String id, ConfigurationSection section) throws IOException {
      MarketSupplyService.SupplyState state;
      try {
         state = MarketSupplyService.SupplyState.valueOf(section.getString("state", "").toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException var14) {
         throw new IOException("Supply state invalid: " + id, var14);
      }

      String actor = sanitize(section.getString("actor", "SYSTEM"));

      String shop;
      String listing;
      try {
         shop = normalizeId(section.getString("shop", ""));
         listing = normalizeId(section.getString("listing", ""));
      } catch (IllegalArgumentException var13) {
         throw new IOException("Supply scope invalid: " + id, var13);
      }

      int amount = strictNonNegativeInt(section.get("amount"), id, "amount");
      int before = strictNonNegativeInt(section.get("before-stock"), id, "before-stock");
      int after = strictNonNegativeInt(section.get("after-stock"), id, "after-stock");
      if (amount > 0 && (long)before + amount == after) {
         Instant created = parseInstant(section.getString("created-at"), id, "created-at");
         Instant updated = parseInstant(section.getString("updated-at"), id, "updated-at");
         String announcement = sanitizeMessage(section.getString("announcement", ""));
         return new MarketSupplyService.SupplyEntry(id, state, actor, shop, listing, amount, before, after, created, updated, announcement);
      } else {
         throw new IOException("Supply amount/before/after inconsistent: " + id);
      }
   }

   private void persist() throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("meta.schema", 1);
      yaml.set("meta.updated-at", Instant.now().toString());
      ConfigurationSection section = yaml.createSection("entries");

      for (MarketSupplyService.SupplyEntry entry : this.entries.values()) {
         String path = entry.id();
         ConfigurationSection value = section.createSection(path);
         value.set("state", entry.state().name());
         value.set("actor", entry.actor());
         value.set("shop", entry.shopId());
         value.set("listing", entry.listingId());
         value.set("amount", entry.amount());
         value.set("before-stock", entry.beforeStock());
         value.set("after-stock", entry.afterStock());
         value.set("created-at", entry.createdAt().toString());
         value.set("updated-at", entry.updatedAt().toString());
         value.set("announcement", entry.announcement());
      }

      if (this.file.isFile()) {
         Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }

      yaml.save(this.tempFile);
      this.readStrict(this.tempFile);
      moveReplace(this.tempFile, this.file);
      Files.deleteIfExists(this.tempFile.toPath());
   }

   private static YamlConfiguration loadYamlStrict(File source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(source);
         return yaml;
      } catch (InvalidConfigurationException var3) {
         throw new IOException("Invalid YAML in " + source.getName() + ": " + var3.getMessage(), var3);
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private void block(String detail) {
      this.healthy = false;
      this.healthDetail = compact(detail);
      this.logger.severe("Market supply fail-closed: " + this.healthDetail);
   }

   private static int strictNonNegativeInt(Object raw, String id, String field) throws IOException {
      if (raw instanceof Number number) {
         double value = number.doubleValue();
         if (Double.isFinite(value) && value == Math.rint(value) && !(value < 0.0) && !(value > 2.147483647E9)) {
            return number.intValue();
         } else {
            throw new IOException("Supply " + field + " invalid: " + id);
         }
      } else {
         throw new IOException("Supply " + field + " missing: " + id);
      }
   }

   private static Instant parseInstant(String raw, String id, String field) throws IOException {
      try {
         return Instant.parse(raw);
      } catch (Exception var4) {
         throw new IOException("Supply " + id + " memiliki " + field + " invalid", var4);
      }
   }

   private static String normalizeId(String raw) {
      String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
      if (!SAFE_ID.matcher(value).matches()) {
         throw new IllegalArgumentException("ID harus cocok [a-z0-9_-], maksimal 48 karakter: " + raw);
      } else {
         return value;
      }
   }

   private static String sanitize(String value) {
      return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ').replace('|', '/').trim();
   }

   private static String sanitizeMessage(String value) {
      String clean = sanitize(value);
      return clean.length() <= 180 ? clean : clean.substring(0, 180);
   }

   private static String compact(String value) {
      String clean = sanitize(value);
      return clean.length() <= 180 ? clean : clean.substring(0, 177) + "...";
   }

   private static String summary(MarketSupplyService.SupplyEntry entry) {
      return "id="
         + entry.id()
         + "; state="
         + entry.state()
         + "; scope="
         + entry.shopId()
         + "/"
         + entry.listingId()
         + "; amount="
         + entry.amount()
         + "; before="
         + entry.beforeStock()
         + "; after="
         + entry.afterStock();
   }

   public static enum RecoveryDecision {
      APPLIED,
      NOT_APPLIED;
   }

   public record Result(boolean success, String message) {
      public static MarketSupplyService.Result ok(String message) {
         return new MarketSupplyService.Result(true, message);
      }

      public static MarketSupplyService.Result fail(String message) {
         return new MarketSupplyService.Result(false, message != null && !message.isBlank() ? message : "unknown error");
      }
   }

   public record SupplyEntry(
      String id,
      MarketSupplyService.SupplyState state,
      String actor,
      String shopId,
      String listingId,
      int amount,
      int beforeStock,
      int afterStock,
      Instant createdAt,
      Instant updatedAt,
      String announcement
   ) {
      private MarketSupplyService.SupplyEntry withState(MarketSupplyService.SupplyState newState, Instant updated) {
         return new MarketSupplyService.SupplyEntry(
            this.id,
            newState,
            this.actor,
            this.shopId,
            this.listingId,
            this.amount,
            this.beforeStock,
            this.afterStock,
            this.createdAt,
            updated,
            this.announcement
         );
      }
   }

   public static enum SupplyState {
      PREPARED(false),
      APPLIED(false),
      COMPLETED(true),
      FAILED_NOT_APPLIED(true),
      RECOVERED_APPLIED(true),
      RECOVERED_NOT_APPLIED(true);

      private final boolean terminal;

      private SupplyState(boolean terminal) {
         this.terminal = terminal;
      }

      public boolean terminal() {
         return this.terminal;
      }
   }
}
