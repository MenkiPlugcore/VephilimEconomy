package id.vephilim.economy.discount;

import id.vephilim.economy.VephilimEconomy;
import id.vephilim.economy.admin.AdminAuditService;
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
import java.util.UUID;
import java.util.Map.Entry;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class PlayerDiscountService {
   public static final double MAX_DISCOUNT_PERCENT = 90.0;
   private static final int SCHEMA = 1;
   private static final Pattern SAFE_SCOPE = Pattern.compile("[a-z0-9_-]{1,48}");
   private static volatile PlayerDiscountService INSTANCE;
   private final VephilimEconomy plugin;
   private final AdminAuditService audit;
   private final File file;
   private final File backupFile;
   private final File tempFile;
   private final File initializedMarker;
   private final Map<UUID, PlayerDiscountService.Profile> profiles = new LinkedHashMap<>();
   private boolean healthy;
   private String healthDetail = "not loaded";

   private PlayerDiscountService(VephilimEconomy plugin, AdminAuditService audit) {
      this.plugin = plugin;
      this.audit = audit;
      this.file = new File(plugin.getDataFolder(), "discounts.yml");
      this.backupFile = new File(plugin.getDataFolder(), "discounts.yml.bak");
      this.tempFile = new File(plugin.getDataFolder(), "discounts.yml.tmp");
      this.initializedMarker = new File(plugin.getDataFolder(), "discounts.yml.initialized");
   }

   public static synchronized PlayerDiscountService install(VephilimEconomy plugin, AdminAuditService audit) {
      if (INSTANCE != null && INSTANCE.plugin == plugin) {
         return INSTANCE;
      } else {
         PlayerDiscountService service = new PlayerDiscountService(plugin, audit);
         PlayerDiscountService.Result loaded = service.load();
         if (!loaded.success()) {
            plugin.getLogger().severe("Personal discount runtime tidak sehat: " + loaded.message());
            plugin.getLogger().severe("Personal discount dinonaktifkan sampai discounts.yml direcover dan /cve discount reload berhasil.");
         }

         INSTANCE = service;
         return service;
      }
   }

   public static PlayerDiscountService instance() {
      return INSTANCE;
   }

   public static double currentPercent(UUID playerId, String shopId) {
      PlayerDiscountService service = INSTANCE;
      return service == null ? 0.0 : service.percent(playerId, shopId);
   }

   public static double applyCurrentBuyDiscount(UUID playerId, String shopId, double marketPrice) {
      PlayerDiscountService service = INSTANCE;
      return service == null ? marketPrice : service.applyBuyDiscount(playerId, shopId, marketPrice);
   }

   public synchronized PlayerDiscountService.Result load() {
      this.profiles.clear();
      this.healthy = false;
      this.healthDetail = "loading";

      try {
         boolean recovered = false;
         Map<UUID, PlayerDiscountService.Profile> loaded;
         if (!this.file.isFile()) {
            if (this.initializedMarker.isFile()) {
               if (!this.backupFile.isFile()) {
                  throw new IOException("discounts.yml hilang setelah pernah diinisialisasi dan backup tidak tersedia");
               }

               loaded = this.readStrict(this.backupFile);
               this.restoreBackupToPrimary();
               recovered = true;
            } else {
               loaded = Collections.emptyMap();
               this.persist(loaded);
               this.writeInitializedMarker();
            }
         } else {
            try {
               loaded = this.readStrict(this.file);
            } catch (IOException var6) {
               if (!this.backupFile.isFile()) {
                  throw var6;
               }

               try {
                  loaded = this.readStrict(this.backupFile);
                  this.restoreBackupToPrimary();
                  recovered = true;
                  this.plugin.getLogger().warning("discounts.yml rusak; berhasil direcover dari discounts.yml.bak.");
               } catch (IOException var5) {
                  var6.addSuppressed(var5);
                  throw var6;
               }
            }

            if (!this.initializedMarker.isFile()) {
               this.writeInitializedMarker();
            }
         }

         this.profiles.putAll(deepCopy(loaded));
         this.healthy = true;
         this.healthDetail = recovered ? "OK_RECOVERED_FROM_BACKUP" : "OK";
         return new PlayerDiscountService.Result(
            true, "discounts=" + this.ruleCount() + ", profiles=" + this.profiles.size() + (recovered ? ", recovered=true" : "")
         );
      } catch (IOException var7) {
         this.profiles.clear();
         this.healthDetail = "ERROR: " + var7.getMessage();
         return new PlayerDiscountService.Result(false, this.healthDetail);
      }
   }

   public synchronized double percent(UUID playerId, String rawShopId) {
      if (this.healthy && playerId != null && rawShopId != null) {
         PlayerDiscountService.Profile profile = this.profiles.get(playerId);
         if (profile == null) {
            return 0.0;
         } else {
            String shopId = normalizeScope(rawShopId);
            Double exact = profile.discounts().get(shopId);
            return exact != null ? exact : profile.discounts().getOrDefault("*", 0.0);
         }
      } else {
         return 0.0;
      }
   }

   public synchronized double applyBuyDiscount(UUID playerId, String shopId, double marketPrice) {
      if (Double.isFinite(marketPrice) && !(marketPrice <= 0.0)) {
         double percent = this.percent(playerId, shopId);
         if (percent <= 0.0) {
            return marketPrice;
         } else {
            double discounted = marketPrice * (1.0 - percent / 100.0);
            return Math.max(0.01, round2(discounted));
         }
      } else {
         return marketPrice;
      }
   }

   public synchronized PlayerDiscountService.Result set(String actor, UUID playerId, String lastName, String rawScope, double percent) {
      if (!this.healthy) {
         return new PlayerDiscountService.Result(false, "discount runtime tidak sehat: " + this.healthDetail);
      } else if (this.audit == null || !this.audit.isWritable()) {
         return new PlayerDiscountService.Result(false, "admin audit tidak writable; mutation discount ditolak fail-closed");
      } else if (playerId == null) {
         return new PlayerDiscountService.Result(false, "player UUID tidak valid");
      } else {
         String scope = normalizeScope(rawScope);
         if (!validScope(scope)) {
            return new PlayerDiscountService.Result(false, "scope harus shop id valid atau *");
         } else if (Double.isFinite(percent) && !(percent <= 0.0) && !(percent > 90.0)) {
            percent = round2(percent);
            String detail = "player=" + playerId + "; name=" + safeName(lastName) + "; scope=" + scope + "; percent=" + percent;

            try {
               this.audit.record(actor, "PLAYER_DISCOUNT_SET_REQUEST", detail);
            } catch (IOException var15) {
               return new PlayerDiscountService.Result(false, "gagal menulis admin audit REQUEST: " + var15.getMessage());
            }

            Map<UUID, PlayerDiscountService.Profile> candidate = deepCopy(this.profiles);
            PlayerDiscountService.Profile old = candidate.get(playerId);
            Map<String, Double> discounts = old == null ? new LinkedHashMap<>() : new LinkedHashMap<>(old.discounts());
            discounts.put(scope, percent);
            candidate.put(playerId, new PlayerDiscountService.Profile(safeName(lastName), discounts));

            try {
               this.persist(candidate);
               this.profiles.clear();
               this.profiles.putAll(deepCopy(candidate));
            } catch (IOException var14) {
               this.recordFailure(actor, "PLAYER_DISCOUNT_SET_FAILED", detail + "; error=" + var14.getMessage());
               return new PlayerDiscountService.Result(false, "gagal menyimpan discount: " + var14.getMessage());
            }

            try {
               this.audit.record(actor, "PLAYER_DISCOUNT_SET_SUCCESS", detail);
               return new PlayerDiscountService.Result(true, "discount " + percent + "% untuk " + safeName(lastName) + " pada " + scope + " tersimpan");
            } catch (IOException var13) {
               return new PlayerDiscountService.Result(true, "discount sudah committed, tetapi SUCCESS audit gagal: " + var13.getMessage());
            }
         } else {
            return new PlayerDiscountService.Result(false, "discount harus > 0 dan <= 90.0%");
         }
      }
   }

   public synchronized PlayerDiscountService.Result remove(String actor, UUID playerId, String lastName, String rawScope) {
      if (!this.healthy) {
         return new PlayerDiscountService.Result(false, "discount runtime tidak sehat: " + this.healthDetail);
      } else if (this.audit != null && this.audit.isWritable()) {
         String scope = normalizeScope(rawScope);
         if (playerId != null && validScope(scope)) {
            PlayerDiscountService.Profile current = this.profiles.get(playerId);
            if (current != null && current.discounts().containsKey(scope)) {
               String detail = "player=" + playerId + "; name=" + safeName(lastName) + "; scope=" + scope;

               try {
                  this.audit.record(actor, "PLAYER_DISCOUNT_REMOVE_REQUEST", detail);
               } catch (IOException var14) {
                  return new PlayerDiscountService.Result(false, "gagal menulis admin audit REQUEST: " + var14.getMessage());
               }

               Map<UUID, PlayerDiscountService.Profile> candidate = deepCopy(this.profiles);
               PlayerDiscountService.Profile old = candidate.get(playerId);
               Map<String, Double> discounts = new LinkedHashMap<>(old.discounts());
               discounts.remove(scope);
               if (discounts.isEmpty()) {
                  candidate.remove(playerId);
               } else {
                  candidate.put(playerId, new PlayerDiscountService.Profile(old.lastName(), discounts));
               }

               try {
                  this.persist(candidate);
                  this.profiles.clear();
                  this.profiles.putAll(deepCopy(candidate));
               } catch (IOException var13) {
                  this.recordFailure(actor, "PLAYER_DISCOUNT_REMOVE_FAILED", detail + "; error=" + var13.getMessage());
                  return new PlayerDiscountService.Result(false, "gagal menyimpan removal discount: " + var13.getMessage());
               }

               try {
                  this.audit.record(actor, "PLAYER_DISCOUNT_REMOVE_SUCCESS", detail);
                  return new PlayerDiscountService.Result(true, "discount " + scope + " untuk " + safeName(lastName) + " dihapus");
               } catch (IOException var12) {
                  return new PlayerDiscountService.Result(true, "removal sudah committed, tetapi SUCCESS audit gagal: " + var12.getMessage());
               }
            } else {
               return new PlayerDiscountService.Result(false, "discount untuk scope tersebut tidak ditemukan");
            }
         } else {
            return new PlayerDiscountService.Result(false, "player/scope tidak valid");
         }
      } else {
         return new PlayerDiscountService.Result(false, "admin audit tidak writable; mutation discount ditolak fail-closed");
      }
   }

   public synchronized PlayerDiscountService.Result clear(String actor, UUID playerId, String lastName) {
      if (!this.healthy) {
         return new PlayerDiscountService.Result(false, "discount runtime tidak sehat: " + this.healthDetail);
      } else if (this.audit == null || !this.audit.isWritable()) {
         return new PlayerDiscountService.Result(false, "admin audit tidak writable; mutation discount ditolak fail-closed");
      } else if (playerId != null && this.profiles.containsKey(playerId)) {
         String detail = "player=" + playerId + "; name=" + safeName(lastName) + "; allScopes=true";

         try {
            this.audit.record(actor, "PLAYER_DISCOUNT_CLEAR_REQUEST", detail);
         } catch (IOException var9) {
            return new PlayerDiscountService.Result(false, "gagal menulis admin audit REQUEST: " + var9.getMessage());
         }

         Map<UUID, PlayerDiscountService.Profile> candidate = deepCopy(this.profiles);
         candidate.remove(playerId);

         try {
            this.persist(candidate);
            this.profiles.clear();
            this.profiles.putAll(deepCopy(candidate));
         } catch (IOException var8) {
            this.recordFailure(actor, "PLAYER_DISCOUNT_CLEAR_FAILED", detail + "; error=" + var8.getMessage());
            return new PlayerDiscountService.Result(false, "gagal clear discount: " + var8.getMessage());
         }

         try {
            this.audit.record(actor, "PLAYER_DISCOUNT_CLEAR_SUCCESS", detail);
            return new PlayerDiscountService.Result(true, "semua personal discount untuk " + safeName(lastName) + " dihapus");
         } catch (IOException var7) {
            return new PlayerDiscountService.Result(true, "clear sudah committed, tetapi SUCCESS audit gagal: " + var7.getMessage());
         }
      } else {
         return new PlayerDiscountService.Result(false, "player tidak memiliki personal discount");
      }
   }

   public synchronized String describe(UUID playerId, String fallbackName) {
      PlayerDiscountService.Profile profile = this.profiles.get(playerId);
      if (profile == null) {
         return safeName(fallbackName) + " tidak memiliki personal discount.";
      } else {
         List<String> entries = new ArrayList<>();
         profile.discounts().forEach((scope, percent) -> entries.add(scope + "=" + percent + "%"));
         return profile.lastName() + " (" + playerId + ") -> " + String.join(", ", entries);
      }
   }

   public synchronized List<String> listLines() {
      if (this.profiles.isEmpty()) {
         return List.of("§7Belum ada personal discount.");
      } else {
         List<String> lines = new ArrayList<>();
         this.profiles.forEach((uuid, profile) -> {
            List<String> values = new ArrayList<>();
            profile.discounts().forEach((scope, percent) -> values.add(scope + "=" + percent + "%"));
            lines.add("§e" + profile.lastName() + " §7(" + uuid + ") §f" + String.join(", ", values));
         });
         return Collections.unmodifiableList(lines);
      }
   }

   public synchronized String statusSummary() {
      return "health=" + this.healthDetail + ", profiles=" + this.profiles.size() + ", rules=" + this.ruleCount() + ", maxDiscount=90.0%";
   }

   public synchronized boolean healthy() {
      return this.healthy;
   }

   private int ruleCount() {
      int count = 0;

      for (PlayerDiscountService.Profile profile : this.profiles.values()) {
         count += profile.discounts().size();
      }

      return count;
   }

   private Map<UUID, PlayerDiscountService.Profile> readStrict(File source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(source);
      } catch (InvalidConfigurationException var20) {
         throw new IOException("Invalid YAML in " + source.getName() + ": " + var20.getMessage(), var20);
      }

      if (yaml.getInt("meta.schema", -1) != 1) {
         throw new IOException("unsupported discounts schema in " + source.getName());
      } else {
         Map<UUID, PlayerDiscountService.Profile> loaded = new LinkedHashMap<>();
         ConfigurationSection players = yaml.getConfigurationSection("players");
         if (players == null) {
            return loaded;
         } else {
            for (String rawUuid : players.getKeys(false)) {
               UUID uuid;
               try {
                  uuid = UUID.fromString(rawUuid);
               } catch (IllegalArgumentException var19) {
                  throw new IOException("invalid player UUID in discounts.yml: " + rawUuid);
               }

               String base = "players." + rawUuid;
               String name = safeName(yaml.getString(base + ".last-name", rawUuid));
               ConfigurationSection discounts = yaml.getConfigurationSection(base + ".discounts");
               if (discounts != null && !discounts.getKeys(false).isEmpty()) {
                  Map<String, Double> rules = new LinkedHashMap<>();

                  for (String rawScope : discounts.getKeys(false)) {
                     String scope = normalizeScope(rawScope);
                     if (!validScope(scope)) {
                        throw new IOException("invalid discount scope for " + rawUuid + ": " + rawScope);
                     }

                     if (!(discounts.get(rawScope) instanceof Number number)) {
                        throw new IOException("discount percent is not numeric for " + rawUuid + "/" + rawScope);
                     }

                     double value = number.doubleValue();
                     if (!Double.isFinite(value) || value <= 0.0 || value > 90.0) {
                        throw new IOException("discount out of range for " + rawUuid + "/" + rawScope);
                     }

                     rules.put(scope, round2(value));
                  }

                  loaded.put(uuid, new PlayerDiscountService.Profile(name, rules));
               }
            }

            return loaded;
         }
      }
   }

   private void persist(Map<UUID, PlayerDiscountService.Profile> candidate) throws IOException {
      File parent = this.file.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Could not create plugin data folder: " + parent);
      } else {
         YamlConfiguration yaml = new YamlConfiguration();
         yaml.set("meta.schema", 1);
         yaml.set("meta.updated-at", Instant.now().toString());

         for (Entry<UUID, PlayerDiscountService.Profile> entry : candidate.entrySet()) {
            String base = "players." + entry.getKey();
            yaml.set(base + ".last-name", entry.getValue().lastName());

            for (Entry<String, Double> discount : entry.getValue().discounts().entrySet()) {
               yaml.set(base + ".discounts." + discount.getKey(), discount.getValue());
            }
         }

         yaml.save(this.tempFile);
         this.readStrict(this.tempFile);
         if (this.file.isFile()) {
            Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
         }

         moveReplace(this.tempFile, this.file);
         if (!this.backupFile.isFile()) {
            Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
         }
      }
   }

   private void restoreBackupToPrimary() throws IOException {
      Files.copy(this.backupFile.toPath(), this.tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
      this.readStrict(this.tempFile);
      moveReplace(this.tempFile, this.file);
   }

   private void writeInitializedMarker() throws IOException {
      Files.writeString(
         this.initializedMarker.toPath(),
         "CdrVephilimEconomy discounts persistence initialized at " + Instant.now() + System.lineSeparator(),
         StandardCharsets.UTF_8,
         StandardOpenOption.CREATE,
         StandardOpenOption.TRUNCATE_EXISTING,
         StandardOpenOption.WRITE
      );
   }

   private void recordFailure(String actor, String action, String detail) {
      try {
         this.audit.record(actor, action, detail);
      } catch (IOException var5) {
         this.plugin.getLogger().severe("Gagal menulis " + action + " ke admin audit.");
      }
   }

   private static Map<UUID, PlayerDiscountService.Profile> deepCopy(Map<UUID, PlayerDiscountService.Profile> source) {
      Map<UUID, PlayerDiscountService.Profile> copy = new LinkedHashMap<>();
      source.forEach((uuid, profile) -> copy.put(uuid, new PlayerDiscountService.Profile(profile.lastName(), new LinkedHashMap<>(profile.discounts()))));
      return copy;
   }

   private static String normalizeScope(String raw) {
      return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
   }

   private static boolean validScope(String scope) {
      return "*".equals(scope) || SAFE_SCOPE.matcher(scope).matches();
   }

   private static String safeName(String value) {
      if (value != null && !value.isBlank()) {
         String cleaned = value.replace('\n', ' ').replace('\r', ' ').replace('|', '/').trim();
         return cleaned.length() <= 32 ? cleaned : cleaned.substring(0, 32);
      } else {
         return "unknown";
      }
   }

   private static double round2(double value) {
      return id.vephilim.economy.pricing.MarketPriceMath.roundCurrency(value);
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private record Profile(String lastName, Map<String, Double> discounts) {
   }

   public record Result(boolean success, String message) {
   }
}
