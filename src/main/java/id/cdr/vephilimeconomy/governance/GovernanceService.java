package id.cdr.vephilimeconomy.governance;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.admin.AdminAuditService;
import id.cdr.vephilimeconomy.market.MarketRuntimeBootstrap;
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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.regex.Pattern;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

public final class GovernanceService {
   private static final int SCHEMA = 1;
   private static final String ADMIN_PERMISSION = "cdrvephilimeconomy.admin";
   private static final String GOVERNANCE_ADMIN_PERMISSION = "cdrvephilimeconomy.governance.admin";
   private static final Pattern SAFE_SCOPE = Pattern.compile("[a-z0-9_-]{1,48}");
   private final CdrVephilimEconomy plugin;
   private final AdminAuditService audit;
   private final File file;
   private final File backupFile;
   private final File tempFile;
   private final File initializedMarker;
   private final Map<UUID, GovernanceService.Assignment> assignments = new LinkedHashMap<>();
   private final boolean marketRuntimeReady;
   private boolean healthy;
   private String healthDetail = "not loaded";

   public GovernanceService(CdrVephilimEconomy plugin, AdminAuditService audit) {
      this.plugin = plugin;
      this.audit = audit;
      this.file = new File(plugin.getDataFolder(), "governance.yml");
      this.backupFile = new File(plugin.getDataFolder(), "governance.yml.bak");
      this.tempFile = new File(plugin.getDataFolder(), "governance.yml.tmp");
      this.initializedMarker = new File(plugin.getDataFolder(), "governance.yml.initialized");
      this.marketRuntimeReady = MarketRuntimeBootstrap.start(plugin, audit);
      if (!this.marketRuntimeReady) {
         plugin.getLogger().severe("Market runtime bootstrap gagal; supply/expiry lifecycle mungkin tidak tersedia.");
      }
   }

   public synchronized GovernanceService.Result load() {
      try {
         boolean recovered = false;
         Map<UUID, GovernanceService.Assignment> loaded;
         if (!this.file.isFile()) {
            if (this.initializedMarker.isFile()) {
               if (!this.backupFile.isFile()) {
                  throw new IOException(
                     "governance.yml hilang setelah pernah diinisialisasi dan backup tidak tersedia. State governance ditahan fail-closed untuk mencegah reset assignment diam-diam."
                  );
               }

               loaded = this.readStrict(this.backupFile);
               this.restoreBackupToPrimary();
               recovered = true;
               this.plugin.getLogger().warning("governance.yml hilang; state berhasil direcover dari governance.yml.bak.");
            } else {
               this.persist(Collections.emptyMap());
               this.writeInitializedMarker();
               loaded = Collections.emptyMap();
            }
         } else {
            loaded = this.readStrict(this.file);
            if (!this.initializedMarker.isFile()) {
               this.writeInitializedMarker();
            }
         }

         this.assignments.clear();
         this.assignments.putAll(loaded);
         this.healthy = true;
         this.healthDetail = "schema=v1, members="
            + this.assignments.size()
            + ", marker="
            + this.initializedMarker.isFile()
            + ", marketRuntime="
            + (this.marketRuntimeReady ? "OK" : "FAIL");
         return GovernanceService.Result.ok("Governance loaded: " + this.healthDetail + (recovered ? ", recovered=backup" : "") + ".");
      } catch (IOException var3) {
         this.healthy = false;
         this.healthDetail = var3.getMessage();
         this.plugin.getLogger().severe("Governance fail-closed: " + this.healthDetail);
         return GovernanceService.Result.fail("Governance load gagal: " + this.healthDetail);
      }
   }

   public synchronized GovernanceService.Result reload() {
      return this.load();
   }

   public synchronized GovernanceService.Result grant(String actor, String playerName, GovernanceRole role, String rawScope) {
      if (!this.healthy) {
         return GovernanceService.Result.fail("Governance storage tidak sehat: " + this.healthDetail);
      } else {
         OfflinePlayer target = this.resolveKnownPlayer(playerName);
         if (target != null && target.getName() != null) {
            String scope;
            try {
               scope = normalizeScope(rawScope);
            } catch (IllegalArgumentException var15) {
               return GovernanceService.Result.fail(var15.getMessage());
            }

            if (!scope.equals("*") && this.plugin.findRuntimeShop(scope).isEmpty()) {
               return GovernanceService.Result.fail("Shop scope tidak ditemukan: " + scope);
            } else {
               String detail = "target=" + target.getName() + "; uuid=" + target.getUniqueId() + "; role=" + role + "; scope=" + scope;

               try {
                  this.audit.record(actor, "GOVERNANCE_GRANT_REQUEST", detail);
               } catch (IOException var14) {
                  return GovernanceService.Result.fail("Grant dibatalkan karena admin audit tidak dapat ditulis: " + var14.getMessage());
               }

               Map<UUID, GovernanceService.Assignment> candidate = new LinkedHashMap<>(this.assignments);
               GovernanceService.Assignment previous = candidate.get(target.getUniqueId());
               Set<String> scopes = new LinkedHashSet<>();
               if (previous != null && previous.role() == role) {
                  scopes.addAll(previous.scopes());
               }

               scopes.add(scope);
               candidate.put(target.getUniqueId(), new GovernanceService.Assignment(target.getUniqueId(), target.getName(), role, Set.copyOf(scopes)));

               try {
                  this.persist(candidate);
               } catch (IOException var13) {
                  this.tryRecord(actor, "GOVERNANCE_GRANT_FAILED", detail + "; error=" + var13.getMessage());
                  return GovernanceService.Result.fail("Grant gagal dipersist: " + var13.getMessage());
               }

               this.assignments.clear();
               this.assignments.putAll(candidate);

               try {
                  this.audit.record(actor, "GOVERNANCE_GRANT_SUCCESS", detail);
                  return GovernanceService.Result.ok(target.getName() + " sekarang " + role + " scope=" + String.join(",", scopes) + ".");
               } catch (IOException var12) {
                  this.plugin.getLogger().severe("Grant governance sudah COMMITTED tetapi SUCCESS audit gagal: " + var12.getMessage());
                  return GovernanceService.Result.ok(
                     target.getName()
                        + " sekarang "
                        + role
                        + " scope="
                        + String.join(",", scopes)
                        + ". WARNING: mutation sudah committed, tetapi success audit gagal ditulis."
                  );
               }
            }
         } else {
            return GovernanceService.Result.fail("Player harus pernah join server sebelum diberi role governance.");
         }
      }
   }

   public synchronized GovernanceService.Result revoke(String actor, String playerName, String rawScope) {
      if (!this.healthy) {
         return GovernanceService.Result.fail("Governance storage tidak sehat: " + this.healthDetail);
      } else {
         Optional<Entry<UUID, GovernanceService.Assignment>> found = this.findByName(playerName);
         if (found.isEmpty()) {
            return GovernanceService.Result.fail("Assignment governance tidak ditemukan untuk " + playerName + ".");
         } else {
            String scope = rawScope == null ? "all" : rawScope.trim().toLowerCase(Locale.ROOT);
            if (!scope.equals("all")) {
               try {
                  scope = normalizeScope(scope);
               } catch (IllegalArgumentException var13) {
                  return GovernanceService.Result.fail(var13.getMessage());
               }
            }

            GovernanceService.Assignment old = found.get().getValue();
            String detail = "target=" + old.lastKnownName() + "; uuid=" + old.uuid() + "; scope=" + scope;

            try {
               this.audit.record(actor, "GOVERNANCE_REVOKE_REQUEST", detail);
            } catch (IOException var12) {
               return GovernanceService.Result.fail("Revoke dibatalkan karena admin audit tidak dapat ditulis: " + var12.getMessage());
            }

            Map<UUID, GovernanceService.Assignment> candidate = new LinkedHashMap<>(this.assignments);
            if (scope.equals("all")) {
               candidate.remove(old.uuid());
            } else {
               Set<String> remaining = new LinkedHashSet<>(old.scopes());
               if (!remaining.remove(scope)) {
                  return GovernanceService.Result.fail("Scope " + scope + " tidak dimiliki " + old.lastKnownName() + ".");
               }

               if (remaining.isEmpty()) {
                  candidate.remove(old.uuid());
               } else {
                  candidate.put(old.uuid(), new GovernanceService.Assignment(old.uuid(), old.lastKnownName(), old.role(), Set.copyOf(remaining)));
               }
            }

            try {
               this.persist(candidate);
            } catch (IOException var11) {
               this.tryRecord(actor, "GOVERNANCE_REVOKE_FAILED", detail + "; error=" + var11.getMessage());
               return GovernanceService.Result.fail("Revoke gagal dipersist: " + var11.getMessage());
            }

            this.assignments.clear();
            this.assignments.putAll(candidate);

            try {
               this.audit.record(actor, "GOVERNANCE_REVOKE_SUCCESS", detail);
               return GovernanceService.Result.ok("Governance " + old.lastKnownName() + " diperbarui. scope=" + scope + " dicabut.");
            } catch (IOException var10) {
               this.plugin.getLogger().severe("Revoke governance sudah COMMITTED tetapi SUCCESS audit gagal: " + var10.getMessage());
               return GovernanceService.Result.ok(
                  "Governance "
                     + old.lastKnownName()
                     + " diperbarui. scope="
                     + scope
                     + " dicabut. WARNING: mutation sudah committed, tetapi success audit gagal ditulis."
               );
            }
         }
      }
   }

   public synchronized boolean authorize(CommandSender sender, String legacyPermission, GovernanceCapability capability, String shopId) {
      if (sender.hasPermission("cdrvephilimeconomy.admin") || sender.hasPermission(legacyPermission)) {
         return true;
      } else if (this.healthy && sender instanceof Player player) {
         GovernanceService.Assignment assignment = this.assignments.get(player.getUniqueId());
         if (assignment == null || !assignment.role().allows(capability)) {
            return false;
         } else if (shopId != null && !shopId.isBlank()) {
            String normalized = shopId.trim().toLowerCase(Locale.ROOT);
            return assignment.scopes().contains("*") || assignment.scopes().contains(normalized);
         } else {
            return !assignment.scopes().isEmpty();
         }
      } else {
         return false;
      }
   }

   public synchronized boolean hasAnyShopAccess(CommandSender sender) {
      if (sender.hasPermission("cdrvephilimeconomy.admin")) {
         return true;
      } else {
         return sender instanceof Player player && this.healthy ? this.assignments.containsKey(player.getUniqueId()) : false;
      }
   }

   public boolean canAdminGovernance(CommandSender sender) {
      return sender.hasPermission("cdrvephilimeconomy.admin") || sender.hasPermission("cdrvephilimeconomy.governance.admin");
   }

   public boolean canViewGovernance(CommandSender sender) {
      return this.canAdminGovernance(sender) || sender.hasPermission("cdrvephilimeconomy.governance.view") || this.hasAnyShopAccess(sender);
   }

   public synchronized GovernanceService.Result validatePriceChange(CommandSender sender, String shopId, double before, double after) {
      if (!sender.hasPermission("cdrvephilimeconomy.admin") && !sender.hasPermission("cdrvephilimeconomy.shop.price")) {
         GovernanceService.Assignment assignment = this.assignment(sender);
         if (assignment == null) {
            return GovernanceService.Result.fail("Tidak ada governance assignment aktif.");
         } else if (assignment.role() == GovernanceRole.ROYAL_TREASURER) {
            return GovernanceService.Result.ok("treasurer bypass");
         } else if (before <= 0.0 && Double.compare(before, after) != 0) {
            return GovernanceService.Result.fail("Perubahan harga dari basis 0 membutuhkan Royal Treasurer/admin.");
         } else {
            double percent = before == 0.0 ? 0.0 : Math.abs(after - before) / before * 100.0;
            double limit = assignment.role() == GovernanceRole.ECONOMY_STAFF
               ? this.plugin.getConfig().getDouble("governance.limits.economy-staff.max-price-change-percent", 20.0)
               : this.plugin.getConfig().getDouble("governance.limits.economy-manager.max-price-change-percent", 50.0);
            return percent > Math.max(0.0, limit)
               ? GovernanceService.Result.fail(
                  "Perubahan harga " + format(percent) + "% melewati limit role " + assignment.role() + " sebesar " + format(limit) + "% per operasi."
               )
               : GovernanceService.Result.ok("price change within governance limit");
         }
      } else {
         return GovernanceService.Result.ok("permission bypass");
      }
   }

   public synchronized GovernanceService.Result validateRuntimeStockChange(CommandSender sender, String shopId, int before, int after) {
      if (!sender.hasPermission("cdrvephilimeconomy.admin") && !sender.hasPermission("cdrvephilimeconomy.shop.stock")) {
         GovernanceService.Assignment assignment = this.assignment(sender);
         if (assignment == null) {
            return GovernanceService.Result.fail("Tidak ada governance assignment aktif.");
         } else if (assignment.role() == GovernanceRole.ROYAL_TREASURER) {
            return GovernanceService.Result.ok("treasurer bypass");
         } else {
            long delta = Math.abs((long)after - before);
            long limit = assignment.role() == GovernanceRole.ECONOMY_STAFF
               ? this.plugin.getConfig().getLong("governance.limits.economy-staff.max-runtime-stock-delta", 128L)
               : this.plugin.getConfig().getLong("governance.limits.economy-manager.max-runtime-stock-delta", 1024L);
            limit = Math.max(0L, limit);
            return delta > limit
               ? GovernanceService.Result.fail(
                  "Perubahan stock delta=" + delta + " melewati limit role " + assignment.role() + " sebesar " + limit + " per operasi."
               )
               : GovernanceService.Result.ok("stock change within governance limit");
         }
      } else {
         return GovernanceService.Result.ok("permission bypass");
      }
   }

   public synchronized Optional<GovernanceService.Assignment> assignmentFor(String playerName) {
      return this.findByName(playerName).map(Entry::getValue);
   }

   public synchronized Optional<GovernanceService.Assignment> assignmentFor(UUID uuid) {
      return Optional.ofNullable(this.assignments.get(uuid));
   }

   public synchronized List<String> listLines() {
      if (this.assignments.isEmpty()) {
         return List.of("§7Belum ada economy staff governance.");
      } else {
         List<GovernanceService.Assignment> sorted = new ArrayList<>(this.assignments.values());
         sorted.sort(Comparator.comparing(GovernanceService.Assignment::lastKnownName, String.CASE_INSENSITIVE_ORDER));
         List<String> lines = new ArrayList<>();

         for (GovernanceService.Assignment assignment : sorted) {
            lines.add("§e" + assignment.lastKnownName() + " §7| role=§f" + assignment.role() + " §7| scope=§f" + String.join(",", assignment.scopes()));
         }

         return lines;
      }
   }

   public synchronized String statusSummary() {
      return "healthy=" + this.healthy + ", " + this.healthDetail + ", members=" + this.assignments.size();
   }

   public synchronized String describe(String playerName) {
      Optional<GovernanceService.Assignment> optional = this.assignmentFor(playerName);
      if (optional.isEmpty()) {
         return playerName + " tidak memiliki governance assignment.";
      } else {
         GovernanceService.Assignment assignment = optional.get();
         return assignment.lastKnownName()
            + " role="
            + assignment.role()
            + ", scopes="
            + String.join(",", assignment.scopes())
            + ", capabilities="
            + assignment.role().capabilities();
      }
   }

   private GovernanceService.Assignment assignment(CommandSender sender) {
      return sender instanceof Player player ? this.assignments.get(player.getUniqueId()) : null;
   }

   private OfflinePlayer resolveKnownPlayer(String rawName) {
      if (rawName != null && !rawName.isBlank()) {
         Player online = this.plugin.getServer().getPlayerExact(rawName);
         if (online != null) {
            return online;
         } else {
            OfflinePlayer offline = this.plugin.getServer().getOfflinePlayer(rawName);
            return offline.hasPlayedBefore() ? offline : null;
         }
      } else {
         return null;
      }
   }

   private Optional<Entry<UUID, GovernanceService.Assignment>> findByName(String rawName) {
      return rawName == null
         ? Optional.empty()
         : this.assignments.entrySet().stream().filter(entry -> entry.getValue().lastKnownName().equalsIgnoreCase(rawName.trim())).findFirst();
   }

   private Map<UUID, GovernanceService.Assignment> readStrict(File source) throws IOException {
      YamlConfiguration yaml = this.loadStrict(source);
      int schema = yaml.getInt("meta.schema", -1);
      if (schema != 1) {
         throw new IOException("governance.yml schema tidak didukung: " + schema + " (expected 1)");
      } else {
         Map<UUID, GovernanceService.Assignment> loaded = new LinkedHashMap<>();
         ConfigurationSection members = yaml.getConfigurationSection("members");
         if (members == null) {
            return loaded;
         } else {
            for (String rawUuid : members.getKeys(false)) {
               UUID uuid;
               try {
                  uuid = UUID.fromString(rawUuid);
               } catch (IllegalArgumentException var16) {
                  throw new IOException("UUID governance invalid: " + rawUuid);
               }

               ConfigurationSection section = members.getConfigurationSection(rawUuid);
               if (section == null) {
                  throw new IOException("Member governance invalid: " + rawUuid);
               }

               String name = section.getString("name", "").trim();
               if (name.isBlank() || name.length() > 64) {
                  throw new IOException("Nama governance invalid untuk " + rawUuid);
               }

               GovernanceRole role;
               try {
                  role = GovernanceRole.valueOf(section.getString("role", "").toUpperCase(Locale.ROOT));
               } catch (IllegalArgumentException var15) {
                  throw new IOException("Role governance invalid untuk " + name);
               }

               Set<String> scopes = new LinkedHashSet<>();

               for (String rawScope : section.getStringList("scopes")) {
                  scopes.add(normalizeScope(rawScope));
               }

               if (scopes.isEmpty()) {
                  throw new IOException("Governance member " + name + " tidak memiliki scope.");
               }

               loaded.put(uuid, new GovernanceService.Assignment(uuid, name, role, Set.copyOf(scopes)));
            }

            return loaded;
         }
      }
   }

   private void persist(Map<UUID, GovernanceService.Assignment> source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("meta.schema", 1);
      yaml.set("meta.updated-at", Instant.now().toString());
      ConfigurationSection members = yaml.createSection("members");

      for (GovernanceService.Assignment assignment : source.values()) {
         ConfigurationSection section = members.createSection(assignment.uuid().toString());
         section.set("name", assignment.lastKnownName());
         section.set("role", assignment.role().name());
         List<String> scopes = new ArrayList<>(assignment.scopes());
         scopes.sort(String::compareTo);
         section.set("scopes", scopes);
      }

      if (this.file.isFile()) {
         Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }

      yaml.save(this.tempFile);
      this.readStrict(this.tempFile);
      moveReplace(this.tempFile, this.file);
   }

   private void restoreBackupToPrimary() throws IOException {
      Files.copy(this.backupFile.toPath(), this.tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
      this.readStrict(this.tempFile);
      moveReplace(this.tempFile, this.file);
   }

   private void writeInitializedMarker() throws IOException {
      File parent = this.initializedMarker.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Tidak dapat membuat folder marker governance.");
      } else {
         String content = "schema=1" + System.lineSeparator() + "initialized-at=" + Instant.now() + System.lineSeparator();
         Files.writeString(
            this.initializedMarker.toPath(),
            content,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE
         );
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var6) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      } finally {
         Files.deleteIfExists(source.toPath());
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

   private static String normalizeScope(String raw) {
      String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
      if (value.equals("*")) {
         return value;
      } else if (!SAFE_SCOPE.matcher(value).matches()) {
         throw new IllegalArgumentException("Scope harus '*' atau shop id [a-z0-9_-] maksimal 48 karakter.");
      } else {
         return value;
      }
   }

   private void tryRecord(String actor, String action, String detail) {
      try {
         this.audit.record(actor, action, detail);
      } catch (IOException var5) {
         this.plugin.getLogger().severe("Gagal menulis governance audit failure: " + var5.getMessage());
      }
   }

   private static String format(double value) {
      return String.format(Locale.US, "%.2f", value);
   }

   public record Assignment(UUID uuid, String lastKnownName, GovernanceRole role, Set<String> scopes) {
   }

   public record Result(boolean success, String message) {
      public static GovernanceService.Result ok(String message) {
         return new GovernanceService.Result(true, message);
      }

      public static GovernanceService.Result fail(String message) {
         return new GovernanceService.Result(false, message != null && !message.isBlank() ? message : "unknown error");
      }
   }
}
