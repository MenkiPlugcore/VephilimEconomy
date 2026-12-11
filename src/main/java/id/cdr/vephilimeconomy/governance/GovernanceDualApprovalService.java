package id.cdr.vephilimeconomy.governance;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.admin.AdminAuditService;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

public final class GovernanceDualApprovalService {
   private static final int SCHEMA = 1;
   private static final String ADMIN_PERMISSION = "cdrvephilimeconomy.admin";
   private static final String GOVERNANCE_ADMIN_PERMISSION = "cdrvephilimeconomy.governance.admin";
   private static final String APPROVE_PERMISSION = "cdrvephilimeconomy.governance.approve";
   private final CdrVephilimEconomy plugin;
   private final GovernanceService governance;
   private final AdminAuditService audit;
   private final File file;
   private final File backupFile;
   private final File tempFile;
   private final File historyFile;
   private final File approvalFile;
   private final Map<String, GovernanceDualApprovalService.FirstReview> firstReviews = new LinkedHashMap<>();
   private boolean healthy;
   private String healthDetail = "not loaded";

   public GovernanceDualApprovalService(CdrVephilimEconomy plugin, GovernanceService governance) {
      this.plugin = plugin;
      this.governance = governance;
      this.audit = plugin.adminAuditService();
      this.file = new File(plugin.getDataFolder(), "governance-dual-approval.yml");
      this.backupFile = new File(plugin.getDataFolder(), "governance-dual-approval.yml.bak");
      this.tempFile = new File(plugin.getDataFolder(), "governance-dual-approval.yml.tmp");
      this.historyFile = new File(plugin.getDataFolder(), "logs/governance-dual-approval-history.log");
      this.approvalFile = new File(plugin.getDataFolder(), "governance-approvals.yml");
   }

   public synchronized GovernanceDualApprovalService.Result load() {
      try {
         if (!this.file.isFile()) {
            this.persist(Map.of());
         }

         Map<String, GovernanceDualApprovalService.FirstReview> loaded = this.readStrict(this.file);
         this.firstReviews.clear();
         this.firstReviews.putAll(loaded);
         this.healthy = true;
         this.pruneTerminalEvidence();
         this.healthDetail = "schema=v1, firstReviews=" + this.firstReviews.size();
         return GovernanceDualApprovalService.Result.ok("Dual approval guard loaded: " + this.healthDetail + ".");
      } catch (IOException var2) {
         this.healthy = false;
         this.healthDetail = var2.getMessage();
         this.plugin.getLogger().severe("Dual approval guard fail-closed: " + this.healthDetail);
         return GovernanceDualApprovalService.Result.fail("Dual approval guard load gagal: " + this.healthDetail);
      }
   }

   public synchronized GovernanceDualApprovalService.Result reload() {
      return this.load();
   }

   public synchronized GovernanceDualApprovalService.Gate preApprove(CommandSender reviewer, String rawId) {
      if (!this.plugin.getConfig().getBoolean("governance.approval.two-person.enabled", true)) {
         return GovernanceDualApprovalService.Gate.allow("two-person approval disabled");
      } else {
         String id = normalize(rawId);

         GovernanceDualApprovalService.ApprovalSnapshot request;
         try {
            request = this.readApproval(id);
         } catch (IOException var16) {
            return GovernanceDualApprovalService.Gate.block("Two-person guard tidak dapat membaca approval evidence: " + var16.getMessage());
         }

         if (request == null) {
            return GovernanceDualApprovalService.Gate.allow("approval tidak ditemukan; serahkan validasi ke approval executor");
         } else if (!request.status().equals("PENDING")) {
            this.cleanupIfPresent(id, "status=" + request.status());
            return GovernanceDualApprovalService.Gate.allow("approval bukan PENDING; serahkan validasi ke approval executor");
         } else if (!this.isExtreme(request)) {
            this.cleanupIfPresent(id, "request tidak lagi extreme");
            return GovernanceDualApprovalService.Gate.allow("single-review approval");
         } else if (!this.healthy) {
            return GovernanceDualApprovalService.Gate.block(
               "Two-person approval storage tidak sehat; extreme approval diblokir fail-closed: " + this.healthDetail
            );
         } else if (!request.expiresAt().isAfter(Instant.now())) {
            return GovernanceDualApprovalService.Gate.allow("request sudah expired; approval executor akan menutup request");
         } else {
            GovernanceDualApprovalService.Authorization authorization = this.authorizeReviewer(reviewer, request);
            if (!authorization.allowed()) {
               return GovernanceDualApprovalService.Gate.block(authorization.message());
            } else {
               String fingerprint = this.fingerprint(request);
               GovernanceDualApprovalService.FirstReview first = this.firstReviews.get(id);
               if (first != null && !first.fingerprint().equals(fingerprint)) {
                  GovernanceDualApprovalService.Result invalidated = this.removeFirstReview(id, "fingerprint changed before second review");
                  if (!invalidated.success()) {
                     return GovernanceDualApprovalService.Gate.block(invalidated.message());
                  }

                  first = null;
               }

               GovernanceDualApprovalService.ReviewerIdentity identity = this.reviewerIdentity(reviewer, request);
               if (first == null) {
                  String detail = auditDetail(request) + "; firstReviewer=" + reviewer.getName() + "; senior=" + authorization.senior();

                  try {
                     this.audit.record(reviewer.getName(), "GOV_DUAL_APPROVAL_FIRST_REVIEW_REQUEST", detail);
                  } catch (IOException var14) {
                     return GovernanceDualApprovalService.Gate.block("First review dibatalkan karena admin audit tidak dapat ditulis: " + var14.getMessage());
                  }

                  GovernanceDualApprovalService.FirstReview recorded = new GovernanceDualApprovalService.FirstReview(
                     id, fingerprint, identity.key(), reviewer.getName(), authorization.senior(), Instant.now()
                  );
                  Map<String, GovernanceDualApprovalService.FirstReview> candidate = new LinkedHashMap<>(this.firstReviews);
                  candidate.put(id, recorded);

                  try {
                     this.persist(candidate);
                     this.firstReviews.clear();
                     this.firstReviews.putAll(candidate);
                     this.healthDetail = "schema=v1, firstReviews=" + this.firstReviews.size();
                  } catch (IOException var13) {
                     this.healthy = false;
                     this.healthDetail = "first review persistence failed: " + var13.getMessage();
                     return GovernanceDualApprovalService.Gate.block("First review gagal dipersist; extreme approval diblokir fail-closed.");
                  }

                  this.tryRecord(reviewer.getName(), "GOV_DUAL_APPROVAL_FIRST_REVIEW_RECORDED", detail);
                  return GovernanceDualApprovalService.Gate.firstRecorded(
                     "Review pertama untuk approval #"
                        + id
                        + " tercatat oleh "
                        + reviewer.getName()
                        + ". Dibutuhkan reviewer kedua yang berbeda sebelum mutation dijalankan."
                  );
               } else if (first.reviewerKey().equals(identity.key())) {
                  return GovernanceDualApprovalService.Gate.block(
                     "Two-person approval membutuhkan reviewer kedua yang berbeda. Review pertama sudah oleh " + first.reviewerName() + "."
                  );
               } else {
                  boolean requireSenior = this.plugin.getConfig().getBoolean("governance.approval.two-person.require-at-least-one-senior-reviewer", true);
                  if (requireSenior && !first.senior() && !authorization.senior()) {
                     return GovernanceDualApprovalService.Gate.block(
                        "Extreme approval membutuhkan minimal satu senior reviewer (Royal Treasurer/governance admin/full admin). Review pertama oleh "
                           + first.reviewerName()
                           + " belum memenuhi syarat senior."
                     );
                  } else {
                     try {
                        this.audit
                           .record(
                              reviewer.getName(),
                              "GOV_DUAL_APPROVAL_SECOND_REVIEW_READY",
                              auditDetail(request) + "; firstReviewer=" + first.reviewerName() + "; secondReviewer=" + reviewer.getName()
                           );
                     } catch (IOException var15) {
                        return GovernanceDualApprovalService.Gate.block(
                           "Second review dibatalkan karena admin audit tidak dapat ditulis: " + var15.getMessage()
                        );
                     }

                     return GovernanceDualApprovalService.Gate.allow("review kedua valid; approval executor boleh melanjutkan");
                  }
               }
            }
         }
      }
   }

   public synchronized void afterApprovalAttempt(String rawId) {
      String id = normalize(rawId);
      if (this.firstReviews.containsKey(id)) {
         try {
            GovernanceDualApprovalService.ApprovalSnapshot snapshot = this.readApproval(id);
            if (snapshot == null || !snapshot.status().equals("PENDING")) {
               this.removeFirstReview(id, snapshot == null ? "approval removed" : "terminal status=" + snapshot.status());
            }
         } catch (IOException var4) {
            this.plugin.getLogger().warning("Tidak dapat cleanup dual approval #" + id + ": " + var4.getMessage());
         }
      }
   }

   public synchronized void afterTerminalAction(String rawId) {
      this.afterApprovalAttempt(rawId);
   }

   public synchronized String describe(String rawId) {
      String id = normalize(rawId);
      GovernanceDualApprovalService.FirstReview first = this.firstReviews.get(id);
      return first == null
         ? "dualReview=none"
         : "dualReview=WAITING_SECOND, firstReviewer=" + first.reviewerName() + ", senior=" + first.senior() + ", at=" + first.at();
   }

   public synchronized String statusSummary() {
      return "healthy=" + this.healthy + ", firstReviews=" + this.firstReviews.size() + ", detail=" + this.healthDetail;
   }

   private boolean isExtreme(GovernanceDualApprovalService.ApprovalSnapshot request) {
      if (request.action().equals("PRICE")) {
         if (request.beforeValue() <= 0.0 && Double.compare(request.beforeValue(), request.targetValue()) != 0) {
            return this.plugin.getConfig().getBoolean("governance.approval.two-person.price-from-zero-requires-two", true);
         } else if (request.beforeValue() <= 0.0) {
            return false;
         } else {
            double percent = Math.abs(request.targetValue() - request.beforeValue()) / request.beforeValue() * 100.0;
            double threshold = sanitizeThreshold(this.plugin.getConfig().getDouble("governance.approval.two-person.price-change-percent-threshold", 100.0));
            return percent + 1.0E-7 >= threshold;
         }
      } else if (!request.action().equals("STOCK_RUNTIME")) {
         return false;
      } else if (request.parameter().equalsIgnoreCase("SET")) {
         return this.plugin.getConfig().getBoolean("governance.approval.two-person.stock-set-requires-two", true);
      } else {
         long threshold = Math.max(1L, this.plugin.getConfig().getLong("governance.approval.two-person.stock-delta-threshold", 4096L));
         return request.amount() >= threshold;
      }
   }

   private GovernanceDualApprovalService.Authorization authorizeReviewer(CommandSender reviewer, GovernanceDualApprovalService.ApprovalSnapshot request) {
      if (reviewer instanceof Player player && request.requesterUuid().equals(player.getUniqueId())) {
         return GovernanceDualApprovalService.Authorization.denied("Anti-self-approval: requester tidak boleh menjadi reviewer approval sendiri.");
      } else {
         boolean admin = reviewer.hasPermission("cdrvephilimeconomy.admin");
         boolean governanceAdmin = reviewer.hasPermission("cdrvephilimeconomy.governance.admin");
         if (admin || governanceAdmin) {
            return GovernanceDualApprovalService.Authorization.allowed(true, "admin reviewer");
         } else if (reviewer.hasPermission("cdrvephilimeconomy.governance.approve")) {
            return GovernanceDualApprovalService.Authorization.allowed(this.isTreasurerWithScope(reviewer, request.shopId()), "approval permission reviewer");
         } else if (reviewer instanceof Player player) {
            Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
            if (optional.isEmpty()) {
               return GovernanceDualApprovalService.Authorization.denied("Reviewer tidak memiliki governance assignment.");
            } else {
               GovernanceService.Assignment assignment = optional.get();
               if (!scopeMatches(assignment, request.shopId())) {
                  return GovernanceDualApprovalService.Authorization.denied("Reviewer tidak memiliki scope untuk shop " + request.shopId() + ".");
               } else {
                  return assignment.role().ordinal() <= request.requesterRole().ordinal()
                     ? GovernanceDualApprovalService.Authorization.denied(
                        "Reviewer harus memiliki role lebih tinggi dari requester " + request.requesterRole() + "."
                     )
                     : GovernanceDualApprovalService.Authorization.allowed(assignment.role() == GovernanceRole.ROYAL_TREASURER, "hierarchy reviewer");
               }
            }
         } else {
            return GovernanceDualApprovalService.Authorization.denied("Reviewer tidak memiliki permission approval.");
         }
      }
   }

   private boolean isTreasurerWithScope(CommandSender reviewer, String shopId) {
      if (reviewer instanceof Player player) {
         Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
         return optional.filter(value -> value.role() == GovernanceRole.ROYAL_TREASURER).filter(value -> scopeMatches(value, shopId)).isPresent();
      } else {
         return false;
      }
   }

   private GovernanceDualApprovalService.ReviewerIdentity reviewerIdentity(CommandSender reviewer, GovernanceDualApprovalService.ApprovalSnapshot request) {
      return reviewer instanceof Player player
         ? new GovernanceDualApprovalService.ReviewerIdentity("uuid:" + player.getUniqueId(), reviewer.getName())
         : new GovernanceDualApprovalService.ReviewerIdentity(
            "sender:" + reviewer.getClass().getName().toLowerCase(Locale.ROOT) + ":" + reviewer.getName().toLowerCase(Locale.ROOT), reviewer.getName()
         );
   }

   private void pruneTerminalEvidence() throws IOException {
      if (!this.firstReviews.isEmpty()) {
         Map<String, GovernanceDualApprovalService.FirstReview> candidate = new LinkedHashMap<>(this.firstReviews);
         boolean changed = false;

         for (String id : this.firstReviews.keySet()) {
            GovernanceDualApprovalService.ApprovalSnapshot snapshot = this.readApproval(id);
            if (snapshot == null || !snapshot.status().equals("PENDING")) {
               GovernanceDualApprovalService.FirstReview removed = candidate.remove(id);
               if (removed != null) {
                  this.appendHistory(removed, snapshot == null ? "approval missing" : "status=" + snapshot.status());
                  changed = true;
               }
            }
         }

         if (changed) {
            this.persist(candidate);
            this.firstReviews.clear();
            this.firstReviews.putAll(candidate);
         }
      }
   }

   private void cleanupIfPresent(String id, String reason) {
      if (this.firstReviews.containsKey(id)) {
         GovernanceDualApprovalService.Result result = this.removeFirstReview(id, reason);
         if (!result.success()) {
            this.plugin.getLogger().warning(result.message());
         }
      }
   }

   private GovernanceDualApprovalService.Result removeFirstReview(String id, String reason) {
      GovernanceDualApprovalService.FirstReview old = this.firstReviews.get(id);
      if (old == null) {
         return GovernanceDualApprovalService.Result.ok("no first review");
      } else {
         Map<String, GovernanceDualApprovalService.FirstReview> candidate = new LinkedHashMap<>(this.firstReviews);
         candidate.remove(id);

         try {
            this.persist(candidate);
            this.appendHistory(old, reason);
            this.firstReviews.clear();
            this.firstReviews.putAll(candidate);
            this.healthDetail = "schema=v1, firstReviews=" + this.firstReviews.size();
            this.tryRecord(
               "SYSTEM", "GOV_DUAL_APPROVAL_FIRST_REVIEW_CLEARED", "approval=" + id + "; reviewer=" + old.reviewerName() + "; reason=" + compact(reason)
            );
            return GovernanceDualApprovalService.Result.ok("first review cleared");
         } catch (IOException var6) {
            this.healthy = false;
            this.healthDetail = "cleanup failed: " + var6.getMessage();
            return GovernanceDualApprovalService.Result.fail("Dual approval cleanup gagal: " + var6.getMessage());
         }
      }
   }

   private GovernanceDualApprovalService.ApprovalSnapshot readApproval(String id) throws IOException {
      if (!this.approvalFile.isFile()) {
         return null;
      } else {
         YamlConfiguration yaml = this.loadStrict(this.approvalFile);
         ConfigurationSection item = yaml.getConfigurationSection("approvals." + id);
         if (item == null) {
            return null;
         } else {
            try {
               UUID requesterUuid = UUID.fromString(item.getString("requester-uuid", ""));
               GovernanceRole requesterRole = GovernanceRole.valueOf(item.getString("requester-role", "").toUpperCase(Locale.ROOT));
               String action = item.getString("action", "").trim().toUpperCase(Locale.ROOT);
               String shop = normalize(item.getString("shop", ""));
               String listing = normalize(item.getString("listing", ""));
               String parameter = item.getString("parameter", "").trim().toUpperCase(Locale.ROOT);
               double before = item.getDouble("before", Double.NaN);
               double target = item.getDouble("target", Double.NaN);
               int amount = item.getInt("amount", -1);
               String status = item.getString("status", "").trim().toUpperCase(Locale.ROOT);
               Instant createdAt = Instant.parse(item.getString("created-at", ""));
               Instant expiresAt = Instant.parse(item.getString("expires-at", ""));
               if (!action.isBlank()
                  && !shop.isBlank()
                  && !listing.isBlank()
                  && !parameter.isBlank()
                  && !status.isBlank()
                  && Double.isFinite(before)
                  && Double.isFinite(target)
                  && amount >= 0
                  && expiresAt.isAfter(createdAt)) {
                  return new GovernanceDualApprovalService.ApprovalSnapshot(
                     id, requesterUuid, requesterRole, action, shop, listing, parameter, before, target, amount, status, createdAt, expiresAt
                  );
               } else {
                  throw new IllegalArgumentException("invalid approval fields");
               }
            } catch (DateTimeParseException | IllegalArgumentException var18) {
               throw new IOException("Approval record invalid #" + id + ": " + var18.getMessage(), var18);
            }
         }
      }
   }

   private String fingerprint(GovernanceDualApprovalService.ApprovalSnapshot request) {
      String raw = request.requesterUuid()
         + "|"
         + request.requesterRole()
         + "|"
         + request.action()
         + "|"
         + request.shopId()
         + "|"
         + request.listingId()
         + "|"
         + request.parameter()
         + "|"
         + request.beforeValue()
         + "|"
         + request.targetValue()
         + "|"
         + request.amount()
         + "|"
         + request.createdAt()
         + "|"
         + request.expiresAt();

      try {
         MessageDigest digest = MessageDigest.getInstance("SHA-256");
         return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
      } catch (NoSuchAlgorithmException var4) {
         throw new IllegalStateException("SHA-256 unavailable", var4);
      }
   }

   private Map<String, GovernanceDualApprovalService.FirstReview> readStrict(File source) throws IOException {
      YamlConfiguration yaml = this.loadStrict(source);
      int schema = yaml.getInt("meta.schema", -1);
      if (schema != 1) {
         throw new IOException("governance-dual-approval.yml schema tidak didukung: " + schema);
      } else {
         Map<String, GovernanceDualApprovalService.FirstReview> loaded = new LinkedHashMap<>();
         ConfigurationSection section = yaml.getConfigurationSection("reviews");
         if (section == null) {
            return loaded;
         } else {
            for (String rawId : section.getKeys(false)) {
               String id = normalize(rawId);
               ConfigurationSection item = section.getConfigurationSection(rawId);
               if (item == null) {
                  throw new IOException("Dual approval section invalid: " + rawId);
               }

               try {
                  String fingerprint = item.getString("fingerprint", "").trim();
                  String reviewerKey = item.getString("reviewer-key", "").trim();
                  String reviewerName = item.getString("reviewer-name", "").trim();
                  boolean senior = item.getBoolean("senior", false);
                  Instant at = Instant.parse(item.getString("at", ""));
                  if (id.isBlank() || fingerprint.length() != 64 || reviewerKey.isBlank() || reviewerName.isBlank()) {
                     throw new IllegalArgumentException("invalid first review fields");
                  }

                  loaded.put(id, new GovernanceDualApprovalService.FirstReview(id, fingerprint, reviewerKey, reviewerName, senior, at));
               } catch (DateTimeParseException | IllegalArgumentException var15) {
                  throw new IOException("Dual approval record invalid #" + rawId + ": " + var15.getMessage(), var15);
               }
            }

            return loaded;
         }
      }
   }

   private void persist(Map<String, GovernanceDualApprovalService.FirstReview> source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("meta.schema", 1);
      yaml.set("meta.updated-at", Instant.now().toString());
      ConfigurationSection section = yaml.createSection("reviews");

      for (GovernanceDualApprovalService.FirstReview review : source.values()) {
         ConfigurationSection item = section.createSection(review.approvalId());
         item.set("fingerprint", review.fingerprint());
         item.set("reviewer-key", review.reviewerKey());
         item.set("reviewer-name", review.reviewerName());
         item.set("senior", review.senior());
         item.set("at", review.at().toString());
      }

      if (this.file.isFile()) {
         Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }

      yaml.save(this.tempFile);
      this.readStrict(this.tempFile);

      try {
         Files.move(this.tempFile.toPath(), this.file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var10) {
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

   private void appendHistory(GovernanceDualApprovalService.FirstReview review, String reason) throws IOException {
      File parent = this.historyFile.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
         throw new IOException("Tidak dapat membuat folder logs untuk dual approval history.");
      } else {
         String line = Instant.now()
            + " approval="
            + review.approvalId()
            + " firstReviewer="
            + review.reviewerName()
            + " senior="
            + review.senior()
            + " reviewedAt="
            + review.at()
            + " reason="
            + compact(reason)
            + System.lineSeparator();
         Files.writeString(this.historyFile.toPath(), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      }
   }

   private void tryRecord(String actor, String action, String detail) {
      try {
         this.audit.record(actor, action, detail);
      } catch (IOException var5) {
         this.plugin.getLogger().warning("Gagal menulis dual approval admin audit: " + var5.getMessage());
      }
   }

   private static boolean scopeMatches(GovernanceService.Assignment assignment, String shopId) {
      return assignment.scopes().contains("*") || assignment.scopes().contains(normalize(shopId));
   }

   private static String auditDetail(GovernanceDualApprovalService.ApprovalSnapshot request) {
      return "approval="
         + request.id()
         + "; requester="
         + request.requesterUuid()
         + "; requesterRole="
         + request.requesterRole()
         + "; action="
         + request.action()
         + "; shop="
         + request.shopId()
         + "; listing="
         + request.listingId()
         + "; parameter="
         + request.parameter()
         + "; before="
         + request.beforeValue()
         + "; target="
         + request.targetValue()
         + "; amount="
         + request.amount();
   }

   private static double sanitizeThreshold(double value) {
      return !Double.isFinite(value) ? Double.MAX_VALUE : Math.max(0.0, value);
   }

   private static String normalize(String raw) {
      return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
   }

   private static String compact(String raw) {
      if (raw == null) {
         return "";
      } else {
         String value = raw.replace('\n', ' ').replace('\r', ' ').trim();
         return value.length() <= 220 ? value : value.substring(0, 217) + "...";
      }
   }

   private record ApprovalSnapshot(
      String id,
      UUID requesterUuid,
      GovernanceRole requesterRole,
      String action,
      String shopId,
      String listingId,
      String parameter,
      double beforeValue,
      double targetValue,
      int amount,
      String status,
      Instant createdAt,
      Instant expiresAt
   ) {
   }

   private record Authorization(boolean allowed, boolean senior, String message) {
      static GovernanceDualApprovalService.Authorization allowed(boolean senior, String message) {
         return new GovernanceDualApprovalService.Authorization(true, senior, message);
      }

      static GovernanceDualApprovalService.Authorization denied(String message) {
         return new GovernanceDualApprovalService.Authorization(false, false, message);
      }
   }

   private record FirstReview(String approvalId, String fingerprint, String reviewerKey, String reviewerName, boolean senior, Instant at) {
   }

   public record Gate(GovernanceDualApprovalService.GateDecision decision, String message) {
      public static GovernanceDualApprovalService.Gate allow(String message) {
         return new GovernanceDualApprovalService.Gate(GovernanceDualApprovalService.GateDecision.ALLOW_EXECUTION, message);
      }

      public static GovernanceDualApprovalService.Gate firstRecorded(String message) {
         return new GovernanceDualApprovalService.Gate(GovernanceDualApprovalService.GateDecision.FIRST_REVIEW_RECORDED, message);
      }

      public static GovernanceDualApprovalService.Gate block(String message) {
         return new GovernanceDualApprovalService.Gate(GovernanceDualApprovalService.GateDecision.BLOCKED, message);
      }
   }

   public static enum GateDecision {
      ALLOW_EXECUTION,
      FIRST_REVIEW_RECORDED,
      BLOCKED;
   }

   public record Result(boolean success, String message) {
      public static GovernanceDualApprovalService.Result ok(String message) {
         return new GovernanceDualApprovalService.Result(true, message);
      }

      public static GovernanceDualApprovalService.Result fail(String message) {
         return new GovernanceDualApprovalService.Result(false, message != null && !message.isBlank() ? message : "unknown error");
      }
   }

   private record ReviewerIdentity(String key, String name) {
   }
}
