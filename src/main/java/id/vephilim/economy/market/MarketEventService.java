package id.vephilim.economy.market;

import id.vephilim.economy.VephilimEconomy;
import id.vephilim.economy.admin.AdminAuditService;
import id.vephilim.economy.transaction.TransactionType;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class MarketEventService {
   public static final int SCHEMA_VERSION = 1;
   private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_-]{1,48}");
   private static final double MIN_COMBINED_MULTIPLIER = 0.25;
   private static final double MAX_COMBINED_MULTIPLIER = 4.0;
   private final File file;
   private final File backupFile;
   private final File tempFile;
   private final File historyFile;
   private final Logger logger;
   private final VephilimEconomy plugin;
   private final AdminAuditService adminAudit;
   private final Map<String, MarketEventService.MarketEvent> events = new LinkedHashMap<>();
   private boolean healthy = true;
   private String healthDetail = "OK";

   public MarketEventService(File dataFolder, Logger logger) {
      this.file = new File(dataFolder, "market-events.yml");
      this.backupFile = new File(dataFolder, "market-events.yml.bak");
      this.tempFile = new File(dataFolder, "market-events.yml.tmp");
      this.historyFile = new File(new File(dataFolder, "logs"), "market-events.log");
      this.logger = logger;
      this.plugin = null;
      this.adminAudit = null;
   }

   public MarketEventService(VephilimEconomy plugin, AdminAuditService adminAudit) {
      this(plugin.getDataFolder(), plugin.getLogger(), plugin, adminAudit);
   }

   private MarketEventService(File dataFolder, Logger logger, VephilimEconomy plugin, AdminAuditService adminAudit) {
      this.file = new File(dataFolder, "market-events.yml");
      this.backupFile = new File(dataFolder, "market-events.yml.bak");
      this.tempFile = new File(dataFolder, "market-events.yml.tmp");
      this.historyFile = new File(new File(dataFolder, "logs"), "market-events.log");
      this.logger = logger;
      this.plugin = plugin;
      this.adminAudit = adminAudit;
   }

   public synchronized void load() throws IOException {
      this.ensureDefaultFile();
      Map<String, MarketEventService.MarketEvent> loaded = new LinkedHashMap<>();
      YamlConfiguration yaml = loadStrict(this.file);
      validateYaml(yaml);
      ConfigurationSection section = yaml.getConfigurationSection("events");
      if (section != null) {
         for (String rawId : section.getKeys(false)) {
            String id = normalizeId(rawId, false);
            ConfigurationSection eventSection = section.getConfigurationSection(rawId);
            if (eventSection != null) {
               loaded.put(id, parseEvent(id, eventSection));
            }
         }
      }

      this.events.clear();
      this.events.putAll(loaded);
      this.healthy = true;
      this.healthDetail = "OK";
   }

   public synchronized MarketEventService.Modifier modifierFor(String rawShopId, String rawListingId, TransactionType type, Instant now) {
      if (this.healthy && !this.events.isEmpty()) {
         String shopId = normalizeScope(rawShopId);
         String listingId = normalizeScope(rawListingId);
         Instant instant = now == null ? Instant.now() : now;
         List<Double> factors = new ArrayList<>();
         int active = 0;
         List<String> ids = new ArrayList<>();

         for (MarketEventService.MarketEvent event : this.events.values()) {
            if (event.activeAt(instant) && event.matches(shopId, listingId)) {
               double factor = type == TransactionType.BUY ? event.buyMultiplier() : event.sellMultiplier();
               factors.add(factor);
               active++;
               ids.add(event.id());
            }
         }

         if (active == 0) {
            return MarketEventService.Modifier.identity();
         } else {
            double multiplier = MarketEventRules.combinedMultiplier(factors);
            return new MarketEventService.Modifier(multiplier, active, List.copyOf(ids));
         }
      } else {
         return MarketEventService.Modifier.identity();
      }
   }

   /** Apply only durable expiry evidence for identical runtime events; never import external edits. */
   public synchronized void applyRecordedExpiry(List<MarketEvent> evidence) {
      for (MarketEvent recorded : evidence) {
         MarketEvent current = this.events.get(recorded.id());
         if (current == null || current.expiryRecordedAt() != null || recorded.expiryRecordedAt() == null) continue;
         MarketEvent marked = new MarketEvent(current.id(), current.type(), current.enabled(), current.shopId(),
            current.listingId(), current.buyMultiplier(), current.sellMultiplier(), current.startsAt(), current.endsAt(),
            current.createdBy(), current.announcement(), recorded.expiryRecordedAt());
         if (marked.equals(recorded)) this.events.put(current.id(), marked);
      }
   }

   public synchronized Optional<MarketEventService.MarketEvent> find(String rawId) {
      return rawId == null ? Optional.empty() : Optional.ofNullable(this.events.get(rawId.trim().toLowerCase(Locale.ROOT)));
   }

   public synchronized List<MarketEventService.MarketEvent> all() {
      return Collections.unmodifiableList(new ArrayList<>(this.events.values()));
   }

   public synchronized String statusSummary() {
      Instant now = Instant.now();
      long active = this.events.values().stream().filter(event -> event.activeAt(now)).count();
      long expired = this.events.values().stream().filter(event -> event.naturallyExpiredAt(now)).count();
      long pendingLifecycle = this.events.values().stream().filter(event -> event.naturallyExpiredAt(now) && event.expiryRecordedAt() == null).count();
      return (this.healthy ? "OK" : "BLOCKED")
         + "(schema=v1, events="
         + this.events.size()
         + ", active="
         + active
         + ", expired="
         + expired
         + ", expiryPending="
         + pendingLifecycle
         + ", detail="
         + compact(this.healthDetail)
         + ")";
   }

   public synchronized List<String> listLines() {
      if (this.events.isEmpty()) {
         return List.of("§7Belum ada market event.");
      } else {
         Instant now = Instant.now();
         List<String> lines = new ArrayList<>();

         for (MarketEventService.MarketEvent event : this.events.values()) {
            String state;
            if (event.activeAt(now)) {
               state = "§aACTIVE";
            } else if (event.naturallyExpiredAt(now)) {
               state = event.expiryRecordedAt() == null ? "§eEXPIRED-PENDING" : "§7EXPIRED";
            } else {
               state = "§7INACTIVE";
            }

            lines.add(
               "§f"
                  + event.id()
                  + " §7| "
                  + state
                  + " §7| "
                  + event.type()
                  + " §7| scope=§f"
                  + event.shopId()
                  + "/"
                  + event.listingId()
                  + " §7| buy=x§f"
                  + event.buyMultiplier()
                  + " §7sell=x§f"
                  + event.sellMultiplier()
                  + " §7| until=§f"
                  + event.endsAt()
            );
         }

         return List.copyOf(lines);
      }
   }

   public synchronized List<String> showLines(String rawId) {
      MarketEventService.MarketEvent event = this.find(rawId).orElse(null);
      if (event == null) {
         return List.of("§c[CVE Market] Event tidak ditemukan: " + rawId);
      } else {
         Instant now = Instant.now();
         String state = event.activeAt(now) ? "ACTIVE" : (event.naturallyExpiredAt(now) ? "EXPIRED" : "INACTIVE");
         return List.of(
            "§6[CVE Market] §f" + event.id() + " §7- " + event.type(),
            "§7state=§f" + state + " §7enabled=§f" + event.enabled() + " §7scope=§f" + event.shopId() + "/" + event.listingId(),
            "§7buyMultiplier=§f" + event.buyMultiplier() + " §7sellMultiplier=§f" + event.sellMultiplier(),
            "§7startsAt=§f" + event.startsAt() + " §7endsAt=§f" + event.endsAt(),
            "§7expiryRecordedAt=§f" + (event.expiryRecordedAt() == null ? "-" : event.expiryRecordedAt()),
            "§7createdBy=§f" + event.createdBy() + " §7announcement=§f" + (event.announcement().isBlank() ? "-" : event.announcement())
         );
      }
   }

   public synchronized MarketEventService.Result createPreset(
      String actor,
      String rawId,
      MarketEventService.EventType type,
      String rawShopId,
      String rawListingId,
      double multiplier,
      int durationMinutes,
      String announcement
   ) {
      if (this.plugin == null) {
         return MarketEventService.Result.fail("Administrative market service tidak tersedia.");
      } else if (!this.mutationAuditReady()) {
         return MarketEventService.Result.fail("Admin audit tidak writable; market mutation ditolak fail-closed.");
      } else {
         String id;
         String shopId;
         String listingId;
         try {
            id = normalizeId(rawId, false);
            shopId = normalizeId(rawShopId, true);
            listingId = normalizeId(rawListingId, true);
         } catch (IllegalArgumentException var21) {
            return MarketEventService.Result.fail(var21.getMessage());
         }

         if (this.events.containsKey(id)) {
            return MarketEventService.Result.fail("Event ID sudah ada: " + id);
         } else if (durationMinutes < 1 || durationMinutes > 10080) {
            return MarketEventService.Result.fail("Durasi harus 1-10080 menit (maks 7 hari).");
         } else if (!Double.isFinite(multiplier)) {
            return MarketEventService.Result.fail("Multiplier harus finite.");
         } else {
            double buy;
            double sell;
            switch (type) {
               case SCARCITY:
                  if (multiplier < 1.0 || multiplier > 3.0) {
                     return MarketEventService.Result.fail("SCARCITY multiplier harus 1.0-3.0.");
                  }

                  buy = multiplier;
                  sell = multiplier;
                  break;
               case KINGDOM_BUY_BONUS:
                  if (multiplier < 1.0 || multiplier > 3.0) {
                     return MarketEventService.Result.fail("KINGDOM_BUY_BONUS multiplier harus 1.0-3.0.");
                  }

                  buy = 1.0;
                  sell = multiplier;
                  break;
               case DISCOUNT:
                  if (multiplier < 0.25 || multiplier > 1.0) {
                     return MarketEventService.Result.fail("DISCOUNT multiplier harus 0.25-1.0.");
                  }

                  buy = multiplier;
                  sell = 1.0;
                  break;
               default:
                  throw new IllegalStateException("Unhandled event type " + type);
            }

            Instant start = Instant.now();
            Instant end = start.plus(Duration.ofMinutes(durationMinutes));
            String cleanAnnouncement = sanitizeMessage(announcement);
            MarketEventService.MarketEvent event = new MarketEventService.MarketEvent(
               id, type, true, shopId, listingId, buy, sell, start, end, sanitize(actor), cleanAnnouncement, null
            );
            return this.persistMutation(
               actor,
               "MARKET_EVENT_CREATE",
               eventSummary(event),
               yaml -> writeEvent(yaml, event),
               cleanAnnouncement.isBlank() ? "Event pasar " + id + " dimulai." : cleanAnnouncement
            );
         }
      }
   }

   public synchronized MarketEventService.Result end(String actor, String rawId, String reason) {
      if (this.plugin == null) {
         return MarketEventService.Result.fail("Administrative market service tidak tersedia.");
      } else if (!this.mutationAuditReady()) {
         return MarketEventService.Result.fail("Admin audit tidak writable; market mutation ditolak fail-closed.");
      } else {
         String id;
         try {
            id = normalizeId(rawId, false);
         } catch (IllegalArgumentException var8) {
            return MarketEventService.Result.fail(var8.getMessage());
         }

         MarketEventService.MarketEvent current = this.events.get(id);
         if (current == null) {
            return MarketEventService.Result.fail("Event tidak ditemukan: " + id);
         } else if (!current.enabled()) {
            return MarketEventService.Result.fail("Event sudah dinonaktifkan: " + id);
         } else {
            String cleanReason = sanitizeMessage(reason);
            String detail = "id=" + id + (cleanReason.isBlank() ? "" : "; reason=" + cleanReason);
            return this.persistMutation(actor, "MARKET_EVENT_END", detail, yaml -> {
               String path = "events." + id;
               yaml.set(path + ".enabled", false);
               yaml.set(path + ".ended-at", Instant.now().toString());
               yaml.set(path + ".ended-by", sanitize(actor));
               yaml.set(path + ".end-reason", cleanReason);
            }, "Event pasar " + id + " telah berakhir" + (cleanReason.isBlank() ? "." : ": " + cleanReason));
         }
      }
   }

   public synchronized MarketEventService.LifecycleResult processExpiredLifecycle() throws IOException {
      if (this.plugin == null) {
         return new MarketEventService.LifecycleResult(0, 0);
      } else {
         Instant now = Instant.now();
         List<MarketEventService.MarketEvent> due = this.events
            .values()
            .stream()
            .filter(eventx -> eventx.naturallyExpiredAt(now) && eventx.expiryRecordedAt() == null)
            .toList();
         if (due.isEmpty()) {
            return new MarketEventService.LifecycleResult(0, 0);
         } else {
            YamlConfiguration yaml = loadStrict(this.file);
            validateYaml(yaml);

            for (MarketEventService.MarketEvent event : due) {
               String path = "events." + event.id();
               yaml.set(path + ".expiry-recorded-at", now.toString());
               yaml.set(path + ".expiry-recorded-by", "SYSTEM");
            }

            yaml.set("meta.schema", 1);
            yaml.set("meta.updated-at", now.toString());
            validateYaml(yaml);

            try {
               yaml.save(this.tempFile);
               validateYaml(loadStrict(this.tempFile));
               Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
               moveReplace(this.tempFile, this.file);
            } catch (IOException var11) {
               this.cleanupTemp();
               throw var11;
            }

            this.load();
            int broadcasts = 0;

            for (MarketEventService.MarketEvent event : due) {
               String detail = "id="
                  + event.id()
                  + "; type="
                  + event.type()
                  + "; scope="
                  + event.shopId()
                  + "/"
                  + event.listingId()
                  + "; ended-at="
                  + event.endsAt()
                  + "; lifecycle-recorded-at="
                  + now;
               if (this.adminAudit != null) {
                  try {
                     this.adminAudit.record("SYSTEM", "MARKET_EVENT_EXPIRED", detail);
                  } catch (IOException var9) {
                     this.logger.warning("Expiry evidence sudah durable tetapi admin audit gagal untuk " + event.id() + ": " + var9.getMessage());
                  }
               }

               try {
                  this.appendHistory("SYSTEM", "MARKET_EVENT_EXPIRED", detail);
               } catch (IOException var10) {
                  this.logger.warning("Expiry evidence sudah durable tetapi market history gagal untuk " + event.id() + ": " + var10.getMessage());
               }

               this.broadcast("Event pasar " + event.id() + " telah berakhir secara otomatis.");
               broadcasts++;
            }

            return new MarketEventService.LifecycleResult(due.size(), broadcasts);
         }
      }
   }

   private MarketEventService.Result persistMutation(String actor, String action, String detail, MarketEventService.Mutation mutation, String broadcastMessage) {
      try {
         this.adminAudit.record(actor, action + "_REQUEST", detail);
      } catch (IOException var13) {
         return MarketEventService.Result.fail("Gagal menulis admin audit request: " + compact(var13.getMessage()));
      }

      byte[] original;
      try {
         this.ensureDefaultFile();
         original = Files.readAllBytes(this.file.toPath());
         YamlConfiguration yaml = loadStrict(this.file);
         validateYaml(yaml);
         mutation.apply(yaml);
         yaml.set("meta.schema", 1);
         yaml.set("meta.updated-at", Instant.now().toString());
         validateYaml(yaml);
         yaml.save(this.tempFile);
         validateYaml(loadStrict(this.tempFile));
         Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
         moveReplace(this.tempFile, this.file);
      } catch (Exception var12) {
         this.cleanupTemp();
         this.auditRejected(actor, action, detail, var12.getMessage());
         return MarketEventService.Result.fail("Market event candidate ditolak: " + compact(var12.getMessage()));
      }

      VephilimEconomy.ReloadResult reload = this.plugin.reloadRuntime();
      if (!reload.success()) {
         String rollback;
         try {
            Files.write(this.file.toPath(), original);
            VephilimEconomy.ReloadResult restored = this.plugin.reloadRuntime();
            rollback = restored.success() ? "runtime restored" : "RESTORE RELOAD FAILED: " + restored.message();
         } catch (Exception var10) {
            rollback = "RESTORE FILE FAILED: " + compact(var10.getMessage());
         }

         this.cleanupTemp();
         this.auditRejected(actor, action, detail, "runtime apply failed; " + rollback);
         return MarketEventService.Result.fail("Runtime apply gagal; " + rollback);
      } else {
         try {
            this.load();
            this.adminAudit.record(actor, action + "_SUCCESS", detail);
            this.appendHistory(actor, action, detail);
         } catch (IOException var11) {
            this.logger.warning("Market mutation berhasil tetapi audit/history refresh gagal: " + var11.getMessage());
         }

         this.cleanupTemp();
         this.broadcast(broadcastMessage);
         return MarketEventService.Result.ok(detail);
      }
   }

   private boolean mutationAuditReady() {
      return this.adminAudit != null && this.adminAudit.isWritable();
   }

   private void auditRejected(String actor, String action, String detail, String reason) {
      if (this.adminAudit != null) {
         try {
            this.adminAudit.record(actor, action + "_REJECTED", detail + "; reason=" + compact(reason));
         } catch (IOException var6) {
            this.logger.warning("Gagal menulis market rejection audit.");
         }
      }
   }

   private void appendHistory(String actor, String action, String detail) throws IOException {
      File parent = this.historyFile.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Could not create market history directory");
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

   private void broadcast(String message) {
      if (this.plugin != null && message != null && !message.isBlank()) {
         this.plugin.getServer().broadcastMessage("§6[Pasar Kerajaan] §f" + message);
      }
   }

   private void ensureDefaultFile() throws IOException {
      if (!this.file.exists()) {
         File parent = this.file.getParentFile();
         if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create plugin data folder");
         } else {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("meta.schema", 1);
            yaml.set("meta.created-at", Instant.now().toString());
            yaml.createSection("events");
            yaml.save(this.file);
         }
      }
   }

   private static void writeEvent(YamlConfiguration yaml, MarketEventService.MarketEvent event) {
      String path = "events." + event.id();
      yaml.set(path + ".type", event.type().name());
      yaml.set(path + ".enabled", event.enabled());
      yaml.set(path + ".shop", event.shopId());
      yaml.set(path + ".listing", event.listingId());
      yaml.set(path + ".buy-multiplier", event.buyMultiplier());
      yaml.set(path + ".sell-multiplier", event.sellMultiplier());
      yaml.set(path + ".starts-at", event.startsAt().toString());
      yaml.set(path + ".ends-at", event.endsAt().toString());
      yaml.set(path + ".created-by", event.createdBy());
      yaml.set(path + ".announcement", event.announcement());
      if (event.expiryRecordedAt() != null) {
         yaml.set(path + ".expiry-recorded-at", event.expiryRecordedAt().toString());
         yaml.set(path + ".expiry-recorded-by", "SYSTEM");
      }
   }

   private static void validateYaml(YamlConfiguration yaml) throws IOException {
      if (yaml.getInt("meta.schema", -1) != 1) {
         throw new IOException("market-events.yml schema tidak didukung");
      } else {
         ConfigurationSection events = yaml.getConfigurationSection("events");
         if (events == null && yaml.contains("events")) throw new IOException("Invalid events section");
         if (events != null) {
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (String rawId : events.getKeys(false)) {
               String id;
               try {
                  id = normalizeId(rawId, false);
               } catch (IllegalArgumentException var6) {
                  throw new IOException(var6.getMessage(), var6);
               }

               if (!ids.add(id)) throw new IOException("Duplicate normalized market event ID: " + id);
               ConfigurationSection section = events.getConfigurationSection(rawId);
               if (section == null) {
                  throw new IOException("Event section invalid: " + id);
               }

               parseEvent(id, section);
            }
         }
      }
   }

   private static MarketEventService.MarketEvent parseEvent(String id, ConfigurationSection section) throws IOException {
      MarketEventService.EventType type;
      try {
         type = MarketEventService.EventType.valueOf(section.getString("type", "").toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException var17) {
         throw new IOException("Event type invalid: " + id, var17);
      }

      boolean enabled = section.getBoolean("enabled", true);

      String shop;
      String listing;
      try {
         shop = normalizeId(section.getString("shop", "*"), true);
         listing = normalizeId(section.getString("listing", "*"), true);
      } catch (IllegalArgumentException var16) {
         throw new IOException("Event scope invalid: " + id + "; " + var16.getMessage(), var16);
      }

      double buy = section.getDouble("buy-multiplier", 1.0);
      double sell = section.getDouble("sell-multiplier", 1.0);
      if (Double.isFinite(buy) && Double.isFinite(sell) && !(buy < 0.25) && !(buy > 3.0) && !(sell < 0.25) && !(sell > 3.0)) {
         Instant start = parseInstant(section.getString("starts-at"), id, "starts-at");
         Instant end = parseInstant(section.getString("ends-at"), id, "ends-at");
         if (!end.isAfter(start)) {
            throw new IOException("Event ends-at harus setelah starts-at: " + id);
         } else {
            String createdBy = sanitize(section.getString("created-by", "SYSTEM"));
            String announcement = sanitizeMessage(section.getString("announcement", ""));
            String rawExpiry = section.getString("expiry-recorded-at", "");
            Instant expiryRecordedAt = rawExpiry != null && !rawExpiry.isBlank() ? parseInstant(rawExpiry, id, "expiry-recorded-at") : null;
            if (expiryRecordedAt != null && expiryRecordedAt.isBefore(end)) {
               throw new IOException("Event " + id + " memiliki expiry-recorded-at sebelum ends-at");
            } else {
               return new MarketEventService.MarketEvent(id, type, enabled, shop, listing, buy, sell, start, end, createdBy, announcement, expiryRecordedAt);
            }
         }
      } else {
         throw new IOException("Event multiplier invalid: " + id);
      }
   }

   private static Instant parseInstant(String raw, String id, String field) throws IOException {
      try {
         return Instant.parse(raw);
      } catch (Exception var4) {
         throw new IOException("Event " + id + " memiliki " + field + " invalid", var4);
      }
   }

   private static YamlConfiguration loadStrict(File source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(source);
         return yaml;
      } catch (InvalidConfigurationException var3) {
         throw new IOException("Invalid YAML in " + source.getName() + ": " + var3.getMessage(), var3);
      }
   }

   private void cleanupTemp() {
      try {
         Files.deleteIfExists(this.tempFile.toPath());
      } catch (IOException var2) {
         this.logger.warning("Gagal membersihkan market-events.yml.tmp: " + var2.getMessage());
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private static String normalizeId(String value, boolean allowWildcard) {
      String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
      if (allowWildcard && normalized.equals("*")) {
         return "*";
      } else if (!SAFE_ID.matcher(normalized).matches()) {
         throw new IllegalArgumentException("ID harus cocok [a-z0-9_-], maksimal 48 karakter" + (allowWildcard ? " atau *" : "") + ": " + value);
      } else {
         return normalized;
      }
   }

   private static String normalizeScope(String value) {
      return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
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

   private static double clamp(double value, double min, double max) {
      return Math.max(min, Math.min(max, value));
   }

   private static String eventSummary(MarketEventService.MarketEvent event) {
      return "id="
         + event.id()
         + "; type="
         + event.type()
         + "; scope="
         + event.shopId()
         + "/"
         + event.listingId()
         + "; buy=x"
         + event.buyMultiplier()
         + "; sell=x"
         + event.sellMultiplier()
         + "; starts="
         + event.startsAt()
         + "; ends="
         + event.endsAt();
   }

   public static enum EventType {
      SCARCITY,
      KINGDOM_BUY_BONUS,
      DISCOUNT;
   }

   public record LifecycleResult(int recorded, int broadcasts) {
   }

   public record MarketEvent(
      String id,
      MarketEventService.EventType type,
      boolean enabled,
      String shopId,
      String listingId,
      double buyMultiplier,
      double sellMultiplier,
      Instant startsAt,
      Instant endsAt,
      String createdBy,
      String announcement,
      Instant expiryRecordedAt
   ) {
      public boolean activeAt(Instant now) {
         return MarketEventRules.active(this.enabled, this.startsAt, this.endsAt, this.expiryRecordedAt, now);
      }

      public boolean naturallyExpiredAt(Instant now) {
         return MarketEventRules.expired(this.enabled, this.endsAt, this.expiryRecordedAt, now);
      }

      public boolean matches(String shop, String listing) {
         return (this.shopId.equals("*") || this.shopId.equals(shop)) && (this.listingId.equals("*") || this.listingId.equals(listing));
      }
   }

   public record Modifier(double multiplier, int activeEvents, List<String> eventIds) {
      private static MarketEventService.Modifier identity() {
         return new MarketEventService.Modifier(1.0, 0, List.of());
      }
   }

   @FunctionalInterface
   private interface Mutation {
      void apply(YamlConfiguration var1) throws Exception;
   }

   public record Result(boolean success, String message) {
      public static MarketEventService.Result ok(String message) {
         return new MarketEventService.Result(true, message);
      }

      public static MarketEventService.Result fail(String message) {
         return new MarketEventService.Result(false, message);
      }
   }
}
