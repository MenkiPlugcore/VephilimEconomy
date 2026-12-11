package id.cdr.vephilimeconomy.governance;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.admin.AdminAuditService;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.Map.Entry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class GovernanceQuotaLedger {
   private static final int SCHEMA = 1;
   private final CdrVephilimEconomy plugin;
   private final AdminAuditService audit;
   private final File file;
   private final File backupFile;
   private final File tempFile;
   private final Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> events = new LinkedHashMap<>();
   private boolean healthy;
   private String healthDetail = "not loaded";

   public GovernanceQuotaLedger(CdrVephilimEconomy plugin, AdminAuditService audit) {
      this.plugin = plugin;
      this.audit = audit;
      this.file = new File(plugin.getDataFolder(), "governance-usage.yml");
      this.backupFile = new File(plugin.getDataFolder(), "governance-usage.yml.bak");
      this.tempFile = new File(plugin.getDataFolder(), "governance-usage.yml.tmp");
   }

   public synchronized GovernanceQuotaLedger.Result load() {
      try {
         if (!this.file.isFile()) {
            this.persist(Map.of());
         }

         Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> loaded = this.readStrict(this.file);
         this.events.clear();
         this.events.putAll(loaded);
         this.healthy = true;
         this.pruneInMemory(Instant.now());
         this.healthDetail = "schema=v1, events=" + this.eventCount();
         return GovernanceQuotaLedger.Result.ok("Quota ledger loaded: " + this.healthDetail + ".");
      } catch (IOException var2) {
         this.healthy = false;
         this.healthDetail = var2.getMessage();
         this.plugin.getLogger().severe("Governance quota fail-closed: " + this.healthDetail);
         return GovernanceQuotaLedger.Result.fail("Quota ledger load gagal: " + this.healthDetail);
      }
   }

   public synchronized GovernanceQuotaLedger.Decision reserve(
      GovernanceService.Assignment assignment, GovernanceQuotaLedger.UsageKind kind, double weight, String shopId, String listingId, String detail
   ) {
      if (!this.plugin.getConfig().getBoolean("governance.quota.enabled", true)) {
         return GovernanceQuotaLedger.Decision.allowed("quota disabled");
      } else if (assignment == null || assignment.role() == GovernanceRole.ROYAL_TREASURER) {
         return GovernanceQuotaLedger.Decision.allowed("quota bypass");
      } else if (!this.healthy) {
         return GovernanceQuotaLedger.Decision.blocked("Quota ledger tidak sehat; direct mutation role diblokir fail-closed: " + this.healthDetail);
      } else if (!Double.isFinite(weight) || weight < 0.0) {
         return GovernanceQuotaLedger.Decision.blocked("Quota weight invalid.");
      } else if (weight == 0.0) {
         return GovernanceQuotaLedger.Decision.allowed("zero-impact mutation");
      } else {
         Instant now = Instant.now();
         this.pruneInMemory(now);
         GovernanceQuotaLedger.RolePolicy policy = this.policy(assignment.role());
         List<GovernanceQuotaLedger.UsageEvent> userEvents = this.events.getOrDefault(assignment.uuid(), List.of());
         GovernanceQuotaLedger.UsageEvent newest = userEvents.stream().max(Comparator.comparing(GovernanceQuotaLedger.UsageEvent::at)).orElse(null);
         if (newest != null && policy.cooldownSeconds() > 0L) {
            long elapsedMillis = Math.max(0L, Duration.between(newest.at(), now).toMillis());
            long cooldownMillis = policy.cooldownSeconds() * 1000L;
            if (elapsedMillis < cooldownMillis) {
               long remainingMillis = cooldownMillis - elapsedMillis;
               long remainingSeconds = Math.max(1L, (remainingMillis + 999L) / 1000L);
               return GovernanceQuotaLedger.Decision.blocked(
                  "Governance cooldown aktif. Tunggu " + remainingSeconds + " detik sebelum direct mutation berikutnya."
               );
            }
         }

         Instant cutoff = now.minusSeconds(policy.windowMinutes() * 60L);
         double used = userEvents.stream()
            .filter(value -> value.kind() == kind)
            .filter(value -> !value.at().isBefore(cutoff))
            .mapToDouble(GovernanceQuotaLedger.UsageEvent::weight)
            .sum();
         double limit = kind == GovernanceQuotaLedger.UsageKind.PRICE_PERCENT ? policy.maxPricePercent() : policy.maxStockDelta();
         if (used + weight > limit + 1.0E-7) {
            return GovernanceQuotaLedger.Decision.blocked(
               "Rolling quota "
                  + kind.displayName()
                  + " tercapai: used="
                  + format(used)
                  + ", requested="
                  + format(weight)
                  + ", limit="
                  + format(limit)
                  + " dalam "
                  + policy.windowMinutes()
                  + " menit. Tunggu window berkurang atau minta operator melakukan perubahan."
            );
         } else {
            GovernanceQuotaLedger.UsageEvent event = new GovernanceQuotaLedger.UsageEvent(
               UUID.randomUUID().toString().replace("-", "").substring(0, 10),
               now,
               assignment.lastKnownName(),
               assignment.role(),
               kind,
               weight,
               normalize(shopId),
               normalize(listingId),
               compact(detail)
            );
            Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> candidate = deepCopy(this.events);
            List<GovernanceQuotaLedger.UsageEvent> candidateEvents = new ArrayList<>(candidate.getOrDefault(assignment.uuid(), List.of()));
            candidateEvents.add(event);
            candidate.put(assignment.uuid(), candidateEvents);

            try {
               this.persist(candidate);
               this.events.clear();
               this.events.putAll(candidate);
               this.healthDetail = "schema=v1, events=" + this.eventCount();
            } catch (IOException var22) {
               this.healthy = false;
               this.healthDetail = "quota reservation persistence failed: " + var22.getMessage();
               this.plugin.getLogger().severe("Governance quota fail-closed: " + this.healthDetail);
               return GovernanceQuotaLedger.Decision.blocked("Quota reservation gagal dipersist; direct role mutation diblokir fail-closed.");
            }

            try {
               this.audit
                  .record(
                     assignment.lastKnownName(),
                     "GOVERNANCE_QUOTA_RESERVED",
                     "role="
                        + assignment.role()
                        + "; kind="
                        + kind
                        + "; weight="
                        + format(weight)
                        + "; shop="
                        + event.shopId()
                        + "; listing="
                        + event.listingId()
                        + "; event="
                        + event.id()
                  );
            } catch (IOException var21) {
               this.plugin.getLogger().warning("Quota reservation tersimpan tetapi admin audit gagal: " + var21.getMessage());
            }

            return GovernanceQuotaLedger.Decision.allowed("quota reserved: used=" + format(used + weight) + "/" + format(limit));
         }
      }
   }

   public synchronized String statusSummary() {
      return "healthy=" + this.healthy + ", " + this.healthDetail;
   }

   public synchronized String describe(UUID uuid, GovernanceRole role) {
      if (!this.healthy) {
         return "quota=UNHEALTHY(" + this.healthDetail + ")";
      } else if (role == GovernanceRole.ROYAL_TREASURER) {
         return "quota=bypass(ROYAL_TREASURER)";
      } else {
         Instant now = Instant.now();
         this.pruneInMemory(now);
         GovernanceQuotaLedger.RolePolicy policy = this.policy(role);
         Instant cutoff = now.minusSeconds(policy.windowMinutes() * 60L);
         List<GovernanceQuotaLedger.UsageEvent> userEvents = this.events.getOrDefault(uuid, List.of());
         double price = userEvents.stream()
            .filter(value -> value.kind() == GovernanceQuotaLedger.UsageKind.PRICE_PERCENT && !value.at().isBefore(cutoff))
            .mapToDouble(GovernanceQuotaLedger.UsageEvent::weight)
            .sum();
         double stock = userEvents.stream()
            .filter(value -> value.kind() == GovernanceQuotaLedger.UsageKind.STOCK_DELTA && !value.at().isBefore(cutoff))
            .mapToDouble(GovernanceQuotaLedger.UsageEvent::weight)
            .sum();
         GovernanceQuotaLedger.UsageEvent newest = userEvents.stream().max(Comparator.comparing(GovernanceQuotaLedger.UsageEvent::at)).orElse(null);
         String last = newest == null ? "none" : newest.at().toString();
         return "quotaWindow="
            + policy.windowMinutes()
            + "m, price="
            + format(price)
            + "/"
            + format(policy.maxPricePercent())
            + ", stock="
            + format(stock)
            + "/"
            + format(policy.maxStockDelta())
            + ", cooldown="
            + policy.cooldownSeconds()
            + "s, last="
            + last;
      }
   }

   private GovernanceQuotaLedger.RolePolicy policy(GovernanceRole role) {
      String node = role == GovernanceRole.ECONOMY_STAFF ? "governance.quota.economy-staff" : "governance.quota.economy-manager";
      long window = clamp(this.plugin.getConfig().getLong(node + ".window-minutes", 60L), 1L, 10080L);
      long cooldown = clamp(this.plugin.getConfig().getLong(node + ".cooldown-seconds", role == GovernanceRole.ECONOMY_STAFF ? 15L : 5L), 0L, 3600L);
      double maxPrice = sanitizeLimit(this.plugin.getConfig().getDouble(node + ".max-price-percent-sum", role == GovernanceRole.ECONOMY_STAFF ? 40.0 : 100.0));
      double maxStock = sanitizeLimit(this.plugin.getConfig().getDouble(node + ".max-stock-delta-sum", role == GovernanceRole.ECONOMY_STAFF ? 256.0 : 4096.0));
      return new GovernanceQuotaLedger.RolePolicy(window, cooldown, maxPrice, maxStock);
   }

   private void pruneInMemory(Instant now) {
      long retentionHours = clamp(this.plugin.getConfig().getLong("governance.quota.retention-hours", 48L), 1L, 720L);
      Instant cutoff = now.minusSeconds(retentionHours * 3600L);
      List<UUID> empty = new ArrayList<>();

      for (Entry<UUID, List<GovernanceQuotaLedger.UsageEvent>> entry : this.events.entrySet()) {
         List<GovernanceQuotaLedger.UsageEvent> kept = entry.getValue()
            .stream()
            .filter(value -> !value.at().isBefore(cutoff))
            .sorted(Comparator.comparing(GovernanceQuotaLedger.UsageEvent::at))
            .toList();
         if (kept.isEmpty()) {
            empty.add(entry.getKey());
         } else {
            entry.setValue(new ArrayList<>(kept));
         }
      }

      empty.forEach(this.events::remove);
   }

   private int eventCount() {
      return this.events.values().stream().mapToInt(List::size).sum();
   }

   private Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> readStrict(File source) throws IOException {
      YamlConfiguration yaml = this.loadStrict(source);
      int schema = yaml.getInt("meta.schema", -1);
      if (schema != 1) {
         throw new IOException("governance-usage.yml schema tidak didukung: " + schema + " (expected 1)");
      } else {
         Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> loaded = new LinkedHashMap<>();
         ConfigurationSection users = yaml.getConfigurationSection("users");
         if (users == null) {
            return loaded;
         } else {
            for (String rawUuid : users.getKeys(false)) {
               UUID uuid;
               try {
                  uuid = UUID.fromString(rawUuid);
               } catch (IllegalArgumentException var26) {
                  throw new IOException("UUID quota invalid: " + rawUuid);
               }

               ConfigurationSection user = users.getConfigurationSection(rawUuid);
               if (user == null) {
                  throw new IOException("Quota user section invalid: " + rawUuid);
               }

               ConfigurationSection eventSection = user.getConfigurationSection("events");
               if (eventSection != null) {
                  List<GovernanceQuotaLedger.UsageEvent> list = new ArrayList<>();

                  for (String id : eventSection.getKeys(false)) {
                     ConfigurationSection section = eventSection.getConfigurationSection(id);
                     if (section == null) {
                        throw new IOException("Quota event invalid: " + id);
                     }

                     Instant at;
                     try {
                        at = Instant.parse(section.getString("at", ""));
                     } catch (DateTimeParseException var25) {
                        throw new IOException("Quota event timestamp invalid: " + id);
                     }

                     GovernanceRole role;
                     GovernanceQuotaLedger.UsageKind kind;
                     try {
                        role = GovernanceRole.valueOf(section.getString("role", "").toUpperCase(Locale.ROOT));
                        kind = GovernanceQuotaLedger.UsageKind.valueOf(section.getString("kind", "").toUpperCase(Locale.ROOT));
                     } catch (IllegalArgumentException var24) {
                        throw new IOException("Quota event role/kind invalid: " + id);
                     }

                     double weight = section.getDouble("weight", Double.NaN);
                     if (!Double.isFinite(weight) || weight < 0.0) {
                        throw new IOException("Quota event weight invalid: " + id);
                     }

                     String name = section.getString("name", "").trim();
                     String shop = normalize(section.getString("shop", ""));
                     String listing = normalize(section.getString("listing", ""));
                     String detail = compact(section.getString("detail", ""));
                     list.add(new GovernanceQuotaLedger.UsageEvent(id, at, name, role, kind, weight, shop, listing, detail));
                  }

                  list.sort(Comparator.comparing(GovernanceQuotaLedger.UsageEvent::at));
                  loaded.put(uuid, list);
               }
            }

            return loaded;
         }
      }
   }

   private void persist(Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("meta.schema", 1);
      yaml.set("meta.updated-at", Instant.now().toString());
      ConfigurationSection users = yaml.createSection("users");

      for (Entry<UUID, List<GovernanceQuotaLedger.UsageEvent>> entry : source.entrySet()) {
         ConfigurationSection user = users.createSection(entry.getKey().toString());
         ConfigurationSection eventSection = user.createSection("events");

         for (GovernanceQuotaLedger.UsageEvent event : entry.getValue()) {
            ConfigurationSection section = eventSection.createSection(event.id());
            section.set("at", event.at().toString());
            section.set("name", event.playerName());
            section.set("role", event.role().name());
            section.set("kind", event.kind().name());
            section.set("weight", event.weight());
            section.set("shop", event.shopId());
            section.set("listing", event.listingId());
            section.set("detail", event.detail());
         }
      }

      if (this.file.isFile()) {
         Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }

      yaml.save(this.tempFile);
      this.readStrict(this.tempFile);

      try {
         Files.move(this.tempFile.toPath(), this.file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var14) {
         Files.move(this.tempFile.toPath(), this.file.toPath(), StandardCopyOption.REPLACE_EXISTING);
      } finally {
         Files.deleteIfExists(this.tempFile.toPath());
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

   private static Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> deepCopy(Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> source) {
      Map<UUID, List<GovernanceQuotaLedger.UsageEvent>> copy = new LinkedHashMap<>();
      source.forEach((uuid, list) -> copy.put(uuid, new ArrayList<>(list)));
      return copy;
   }

   private static String normalize(String value) {
      return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
   }

   private static String compact(String value) {
      String compact = value == null ? "" : value.replace('\n', ' ').replace('\r', ' ').trim();
      return compact.length() <= 180 ? compact : compact.substring(0, 177) + "...";
   }

   private static double sanitizeLimit(double value) {
      return !Double.isFinite(value) ? 0.0 : Math.max(0.0, value);
   }

   private static long clamp(long value, long min, long max) {
      return Math.max(min, Math.min(max, value));
   }

   private static String format(double value) {
      return String.format(Locale.US, "%.2f", value);
   }

   public record Decision(boolean allowed, String message) {
      public static GovernanceQuotaLedger.Decision allowed(String message) {
         return new GovernanceQuotaLedger.Decision(true, message);
      }

      public static GovernanceQuotaLedger.Decision blocked(String message) {
         return new GovernanceQuotaLedger.Decision(false, message != null && !message.isBlank() ? message : "quota blocked");
      }
   }

   public record Result(boolean success, String message) {
      public static GovernanceQuotaLedger.Result ok(String message) {
         return new GovernanceQuotaLedger.Result(true, message);
      }

      public static GovernanceQuotaLedger.Result fail(String message) {
         return new GovernanceQuotaLedger.Result(false, message != null && !message.isBlank() ? message : "unknown error");
      }
   }

   private record RolePolicy(long windowMinutes, long cooldownSeconds, double maxPricePercent, double maxStockDelta) {
   }

   private record UsageEvent(
      String id,
      Instant at,
      String playerName,
      GovernanceRole role,
      GovernanceQuotaLedger.UsageKind kind,
      double weight,
      String shopId,
      String listingId,
      String detail
   ) {
   }

   public static enum UsageKind {
      PRICE_PERCENT("price-percent"),
      STOCK_DELTA("stock-delta");

      private final String displayName;

      private UsageKind(String displayName) {
         this.displayName = displayName;
      }

      public String displayName() {
         return this.displayName;
      }
   }
}
