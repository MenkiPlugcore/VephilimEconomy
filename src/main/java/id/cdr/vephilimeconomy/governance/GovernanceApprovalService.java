package id.cdr.vephilimeconomy.governance;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.admin.AdminAuditService;
import id.cdr.vephilimeconomy.admin.ShopAdminService;
import id.cdr.vephilimeconomy.shop.Shop;
import id.cdr.vephilimeconomy.shop.ShopListing;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

public final class GovernanceApprovalService {
   private static final int SCHEMA = 1;
   private static final String ADMIN_PERMISSION = "cdrvephilimeconomy.admin";
   private static final String GOVERNANCE_ADMIN_PERMISSION = "cdrvephilimeconomy.governance.admin";
   private static final String APPROVE_PERMISSION = "cdrvephilimeconomy.governance.approve";
   private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_-]{6,32}");
   private final CdrVephilimEconomy plugin;
   private final GovernanceService governance;
   private final ShopAdminService shopAdmin;
   private final AdminAuditService audit;
   private final File file;
   private final File backupFile;
   private final File tempFile;
   private final Map<String, GovernanceApprovalService.ApprovalRequest> records = new LinkedHashMap<>();
   private boolean healthy;
   private boolean recoveryBlocked;
   private String healthDetail = "not loaded";

   public GovernanceApprovalService(CdrVephilimEconomy plugin, GovernanceService governance) {
      this.plugin = plugin;
      this.governance = governance;
      this.shopAdmin = plugin.shopAdminService();
      this.audit = plugin.adminAuditService();
      this.file = new File(plugin.getDataFolder(), "governance-approvals.yml");
      this.backupFile = new File(plugin.getDataFolder(), "governance-approvals.yml.bak");
      this.tempFile = new File(plugin.getDataFolder(), "governance-approvals.yml.tmp");
   }

   public synchronized GovernanceApprovalService.Result load() {
      try {
         if (!this.file.isFile()) {
            this.persist(Map.of());
         }

         Map<String, GovernanceApprovalService.ApprovalRequest> loaded = this.readStrict(this.file);
         this.records.clear();
         this.records.putAll(loaded);
         this.healthy = true;
         this.refreshRecoveryState();
         if (!this.recoveryBlocked) {
            this.expireStale();
         }

         this.healthDetail = this.buildHealthDetail();
         return GovernanceApprovalService.Result.ok("Approval storage loaded: " + this.healthDetail + ".");
      } catch (IOException var2) {
         this.healthy = false;
         this.recoveryBlocked = true;
         this.healthDetail = var2.getMessage();
         this.plugin.getLogger().severe("Governance approval fail-closed: " + this.healthDetail);
         return GovernanceApprovalService.Result.fail("Approval storage load gagal: " + this.healthDetail);
      }
   }

   public synchronized GovernanceApprovalService.Result reload() {
      return this.load();
   }

   public synchronized GovernanceApprovalService.Result requestPrice(
      CommandSender sender, String shopId, String listingId, boolean buySide, double before, double target, String reason
   ) {
      GovernanceApprovalService.Result gate = this.requestGate(sender, shopId, GovernanceCapability.PRICE);
      if (!gate.success()) {
         return gate;
      } else if (Double.isFinite(before) && Double.isFinite(target) && !(target < 0.0)) {
         GovernanceService.Assignment assignment = this.assignment(sender);
         if (assignment != null && assignment.role() != GovernanceRole.ROYAL_TREASURER) {
            GovernanceApprovalService.ApprovalRequest request = this.newRequest(
               sender,
               assignment,
               GovernanceApprovalService.ActionType.PRICE,
               normalize(shopId),
               normalize(listingId),
               buySide ? "buy" : "sell",
               before,
               target,
               0,
               reason
            );
            return this.enqueue(request);
         } else {
            return GovernanceApprovalService.Result.fail("Approval request hanya diperlukan untuk Economy Staff/Manager.");
         }
      } else {
         return GovernanceApprovalService.Result.fail("Harga approval tidak valid.");
      }
   }

   public synchronized GovernanceApprovalService.Result requestStock(
      CommandSender sender, String shopId, String listingId, ShopAdminService.StockOperation operation, int amount, String reason
   ) {
      GovernanceApprovalService.Result gate = this.requestGate(sender, shopId, GovernanceCapability.STOCK_RUNTIME);
      if (!gate.success()) {
         return gate;
      } else if (operation != null && amount >= 0) {
         GovernanceService.Assignment assignment = this.assignment(sender);
         if (assignment != null && assignment.role() != GovernanceRole.ROYAL_TREASURER) {
            GovernanceApprovalService.ApprovalRequest request = this.newRequest(
               sender,
               assignment,
               GovernanceApprovalService.ActionType.STOCK_RUNTIME,
               normalize(shopId),
               normalize(listingId),
               operation.name(),
               0.0,
               0.0,
               amount,
               reason
            );
            return this.enqueue(request);
         } else {
            return GovernanceApprovalService.Result.fail("Approval request hanya diperlukan untuk Economy Staff/Manager.");
         }
      } else {
         return GovernanceApprovalService.Result.fail("Runtime stock approval tidak valid.");
      }
   }

   private GovernanceApprovalService.Result requestGate(CommandSender sender, String shopId, GovernanceCapability capability) {
      if (!this.plugin.getConfig().getBoolean("governance.approval.enabled", true)) {
         return GovernanceApprovalService.Result.fail("Sensitive-change approval sedang dinonaktifkan di config.yml.");
      } else if (!this.healthy) {
         return GovernanceApprovalService.Result.fail("Approval storage tidak sehat: " + this.healthDetail);
      } else if (this.recoveryBlocked) {
         return GovernanceApprovalService.Result.fail("Approval execution diblokir karena ada EXECUTING evidence yang belum direkonsiliasi.");
      } else if (!(sender instanceof Player)) {
         return GovernanceApprovalService.Result.fail("Approval request role harus dibuat oleh player governance.");
      } else {
         GovernanceService.Assignment assignment = this.assignment(sender);
         if (assignment != null && assignment.role().allows(capability)) {
            String normalizedShop = normalize(shopId);
            if (!assignment.scopes().contains("*") && !assignment.scopes().contains(normalizedShop)) {
               return GovernanceApprovalService.Result.fail("Shop " + normalizedShop + " di luar governance scope requester.");
            } else {
               int maxPending = Math.max(1, this.plugin.getConfig().getInt("governance.approval.max-pending-per-requester", 5));
               long pending = this.records
                  .values()
                  .stream()
                  .filter(value -> value.requesterUuid().equals(assignment.uuid()))
                  .filter(value -> value.status() == GovernanceApprovalService.ApprovalStatus.PENDING)
                  .count();
               return pending >= maxPending
                  ? GovernanceApprovalService.Result.fail("Pending approval requester sudah mencapai limit " + maxPending + ".")
                  : GovernanceApprovalService.Result.ok("request allowed");
            }
         } else {
            return GovernanceApprovalService.Result.fail("Governance assignment/capability tidak valid untuk approval request.");
         }
      }
   }

   private GovernanceApprovalService.ApprovalRequest newRequest(
      CommandSender sender,
      GovernanceService.Assignment assignment,
      GovernanceApprovalService.ActionType action,
      String shopId,
      String listingId,
      String parameter,
      double before,
      double target,
      int amount,
      String reason
   ) {
      Instant now = Instant.now();
      long expiryMinutes = clamp(this.plugin.getConfig().getLong("governance.approval.expiry-minutes", 10L), 1L, 1440L);

      String id;
      do {
         id = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
      } while (this.records.containsKey(id));

      return new GovernanceApprovalService.ApprovalRequest(
         id,
         assignment.uuid(),
         sender.getName(),
         assignment.role(),
         action,
         shopId,
         listingId,
         parameter,
         before,
         target,
         amount,
         now,
         now.plusSeconds(expiryMinutes * 60L),
         GovernanceApprovalService.ApprovalStatus.PENDING,
         "",
         null,
         compact(reason)
      );
   }

   private GovernanceApprovalService.Result enqueue(GovernanceApprovalService.ApprovalRequest request) {
      for (GovernanceApprovalService.ApprovalRequest existing : this.records.values()) {
         if (existing.status() == GovernanceApprovalService.ApprovalStatus.PENDING
            && existing.requesterUuid().equals(request.requesterUuid())
            && existing.action() == request.action()
            && existing.shopId().equals(request.shopId())
            && existing.listingId().equals(request.listingId())
            && existing.parameter().equalsIgnoreCase(request.parameter())) {
            return GovernanceApprovalService.Result.fail("Sudah ada pending approval #" + existing.id() + " untuk target yang sama.");
         }
      }

      String detail = describeForAudit(request);

      try {
         this.audit.record(request.requesterName(), "GOV_APPROVAL_REQUEST", detail);
      } catch (IOException var6) {
         return GovernanceApprovalService.Result.fail("Approval request dibatalkan karena admin audit tidak dapat ditulis: " + var6.getMessage());
      }

      Map<String, GovernanceApprovalService.ApprovalRequest> candidate = new LinkedHashMap<>(this.records);
      candidate.put(request.id(), request);

      try {
         this.persist(candidate);
         this.records.clear();
         this.records.putAll(candidate);
         this.healthDetail = this.buildHealthDetail();
         return GovernanceApprovalService.Result.ok(
            "Approval #"
               + request.id()
               + " dibuat untuk "
               + request.action()
               + " shop="
               + request.shopId()
               + "/"
               + request.listingId()
               + ". Expires "
               + request.expiresAt()
               + "."
         );
      } catch (IOException var5) {
         this.failStorage("enqueue", var5);
         this.tryRecord(request.requesterName(), "GOV_APPROVAL_REQUEST_FAILED", detail + "; error=" + var5.getMessage());
         return GovernanceApprovalService.Result.fail("Approval request gagal dipersist: " + var5.getMessage());
      }
   }

   public synchronized GovernanceApprovalService.Result approve(CommandSender reviewer, String rawId) {
      this.expireStale();
      if (!this.healthy) {
         return GovernanceApprovalService.Result.fail("Approval storage tidak sehat: " + this.healthDetail);
      } else if (this.recoveryBlocked) {
         return GovernanceApprovalService.Result.fail("Approval execution diblokir sampai EXECUTING evidence direkonsiliasi.");
      } else {
         GovernanceApprovalService.ApprovalRequest request = this.pending(rawId);
         if (request == null) {
            return GovernanceApprovalService.Result.fail("Pending approval tidak ditemukan: " + rawId);
         } else {
            GovernanceApprovalService.Result authorization = this.reviewAuthorization(reviewer, request);
            if (!authorization.success()) {
               return authorization;
            } else if (!this.requesterStillAuthorized(request)) {
               return this.terminalWithoutExecution(
                  request, GovernanceApprovalService.ApprovalStatus.FAILED, reviewer.getName(), "Requester role/scope berubah sejak request dibuat."
               );
            } else {
               String auditDetail = describeForAudit(request) + "; reviewer=" + reviewer.getName();

               try {
                  this.audit.record(reviewer.getName(), "GOV_APPROVAL_APPROVE_REQUEST", auditDetail);
               } catch (IOException var15) {
                  return GovernanceApprovalService.Result.fail("Approval dibatalkan karena admin audit tidak dapat ditulis: " + var15.getMessage());
               }

               Instant now = Instant.now();
               GovernanceApprovalService.ApprovalRequest executing = request.withDecision(
                  GovernanceApprovalService.ApprovalStatus.EXECUTING, reviewer.getName(), now, "execution started"
               );
               Map<String, GovernanceApprovalService.ApprovalRequest> candidate = new LinkedHashMap<>(this.records);
               candidate.put(request.id(), executing);

               try {
                  this.persist(candidate);
                  this.records.clear();
                  this.records.putAll(candidate);
               } catch (IOException var14) {
                  this.failStorage("mark executing", var14);
                  return GovernanceApprovalService.Result.fail("Tidak dapat mempersist EXECUTING evidence; mutation tidak dijalankan: " + var14.getMessage());
               }

               ShopAdminService.Result mutation = this.execute(executing, reviewer.getName());
               GovernanceApprovalService.ApprovalStatus finalStatus = mutation.success()
                  ? GovernanceApprovalService.ApprovalStatus.APPROVED
                  : GovernanceApprovalService.ApprovalStatus.FAILED;
               GovernanceApprovalService.ApprovalRequest finished = executing.withDecision(finalStatus, reviewer.getName(), Instant.now(), mutation.message());
               candidate = new LinkedHashMap<>(this.records);
               candidate.put(request.id(), finished);

               try {
                  this.persist(candidate);
                  this.records.clear();
                  this.records.putAll(candidate);
                  this.refreshRecoveryState();
                  this.healthDetail = this.buildHealthDetail();
               } catch (IOException var13) {
                  this.recoveryBlocked = true;
                  this.healthy = false;
                  this.healthDetail = "Final approval state gagal dipersist setelah mutation: " + var13.getMessage();
                  this.plugin.getLogger().severe(this.healthDetail + ". Jangan replay approval #" + request.id() + " sebelum rekonsiliasi manual.");
                  return GovernanceApprovalService.Result.fail(
                     "Mutation result="
                        + mutation.success()
                        + " tetapi final approval evidence gagal ditulis. Approval subsystem dikunci; cek state shop/audit lalu recover #"
                        + request.id()
                        + "."
                  );
               }

               String event = mutation.success() ? "GOV_APPROVAL_EXECUTE_SUCCESS" : "GOV_APPROVAL_EXECUTE_FAILED";
               this.tryRecord(reviewer.getName(), event, auditDetail + "; result=" + compact(mutation.message()));
               return !mutation.success()
                  ? GovernanceApprovalService.Result.fail("Approval #" + request.id() + " gagal dieksekusi: " + mutation.message())
                  : GovernanceApprovalService.Result.ok("Approval #" + request.id() + " disetujui dan mutation berhasil: " + mutation.message());
            }
         }
      }
   }

   private ShopAdminService.Result execute(GovernanceApprovalService.ApprovalRequest request, String reviewer) {
      String actor = request.requesterName() + "[approval:" + request.id() + ",by:" + reviewer + "]";
      if (request.action() == GovernanceApprovalService.ActionType.PRICE) {
         Optional<Shop> shop = this.plugin.findRuntimeShop(request.shopId());
         ShopListing listing = shop.<ShopListing>map(value -> value.listings().get(request.listingId())).orElse(null);
         if (listing == null) {
            return ShopAdminService.Result.fail("Listing runtime tidak ditemukan.");
         } else {
            boolean buy = request.parameter().equalsIgnoreCase("buy");
            double current = buy ? listing.buyPrice() : listing.sellPrice();
            return Math.abs(current - request.beforeValue()) > 1.0E-7
               ? ShopAdminService.Result.fail("Approval stale: harga berubah sejak request. expected=" + request.beforeValue() + ", current=" + current + ".")
               : this.shopAdmin.setPrice(actor, request.shopId(), request.listingId(), buy, request.targetValue());
         }
      } else {
         ShopAdminService.StockOperation operation;
         try {
            operation = ShopAdminService.StockOperation.valueOf(request.parameter().toUpperCase(Locale.ROOT));
         } catch (IllegalArgumentException var9) {
            return ShopAdminService.Result.fail("Operation stock approval invalid: " + request.parameter());
         }

         return this.shopAdmin.changeRuntimeStock(actor, request.shopId(), request.listingId(), operation, request.amount());
      }
   }

   public synchronized GovernanceApprovalService.Result reject(CommandSender reviewer, String rawId, String reason) {
      this.expireStale();
      if (!this.healthy) {
         return GovernanceApprovalService.Result.fail("Approval storage tidak sehat: " + this.healthDetail);
      } else if (this.recoveryBlocked) {
         return GovernanceApprovalService.Result.fail("Approval review diblokir sampai EXECUTING evidence direkonsiliasi.");
      } else {
         GovernanceApprovalService.ApprovalRequest request = this.pending(rawId);
         if (request == null) {
            return GovernanceApprovalService.Result.fail("Pending approval tidak ditemukan: " + rawId);
         } else {
            GovernanceApprovalService.Result authorization = this.reviewAuthorization(reviewer, request);
            return !authorization.success()
               ? authorization
               : this.terminalWithoutExecution(
                  request, GovernanceApprovalService.ApprovalStatus.REJECTED, reviewer.getName(), reason != null && !reason.isBlank() ? reason : "rejected"
               );
         }
      }
   }

   public synchronized GovernanceApprovalService.Result cancel(CommandSender sender, String rawId) {
      this.expireStale();
      if (!this.healthy) {
         return GovernanceApprovalService.Result.fail("Approval storage tidak sehat: " + this.healthDetail);
      } else if (this.recoveryBlocked) {
         return GovernanceApprovalService.Result.fail("Approval cancel diblokir sampai EXECUTING evidence direkonsiliasi.");
      } else {
         GovernanceApprovalService.ApprovalRequest request = this.pending(rawId);
         if (request == null) {
            return GovernanceApprovalService.Result.fail("Pending approval tidak ditemukan: " + rawId);
         } else {
            boolean owner = sender instanceof Player player && request.requesterUuid().equals(player.getUniqueId());
            return !owner && !this.governance.canAdminGovernance(sender)
               ? GovernanceApprovalService.Result.fail("Hanya requester atau governance admin yang dapat membatalkan request.")
               : this.terminalWithoutExecution(request, GovernanceApprovalService.ApprovalStatus.CANCELLED, sender.getName(), "cancelled by requester/admin");
         }
      }
   }

   private GovernanceApprovalService.Result terminalWithoutExecution(
      GovernanceApprovalService.ApprovalRequest request, GovernanceApprovalService.ApprovalStatus status, String reviewer, String note
   ) {
      GovernanceApprovalService.ApprovalRequest finished = request.withDecision(status, reviewer, Instant.now(), compact(note));
      Map<String, GovernanceApprovalService.ApprovalRequest> candidate = new LinkedHashMap<>(this.records);
      candidate.put(request.id(), finished);

      try {
         this.persist(candidate);
         this.records.clear();
         this.records.putAll(candidate);
         this.healthDetail = this.buildHealthDetail();
      } catch (IOException var8) {
         this.failStorage("terminal decision", var8);
         return GovernanceApprovalService.Result.fail("Keputusan approval gagal dipersist: " + var8.getMessage());
      }

      this.tryRecord(reviewer, "GOV_APPROVAL_" + status.name(), describeForAudit(finished));
      return GovernanceApprovalService.Result.ok("Approval #" + request.id() + " -> " + status + ".");
   }

   public synchronized GovernanceApprovalService.Result recover(CommandSender sender, String rawId, boolean executed) {
      if (!this.governance.canAdminGovernance(sender)) {
         return GovernanceApprovalService.Result.fail("Recovery approval membutuhkan governance admin/full admin.");
      } else if (!this.healthy && !this.recoveryBlocked) {
         return GovernanceApprovalService.Result.fail("Approval storage tidak dapat dibaca; perbaiki file lalu reload terlebih dahulu.");
      } else {
         String id = normalize(rawId);
         GovernanceApprovalService.ApprovalRequest request = this.records.get(id);
         if (request != null && request.status() == GovernanceApprovalService.ApprovalStatus.EXECUTING) {
            GovernanceApprovalService.ApprovalStatus status = executed
               ? GovernanceApprovalService.ApprovalStatus.RECOVERED_EXECUTED
               : GovernanceApprovalService.ApprovalStatus.RECOVERED_NOT_EXECUTED;
            GovernanceApprovalService.ApprovalRequest resolved = request.withDecision(
               status, sender.getName(), Instant.now(), "manual recovery declaration=" + (executed ? "executed" : "not-executed")
            );
            Map<String, GovernanceApprovalService.ApprovalRequest> candidate = new LinkedHashMap<>(this.records);
            candidate.put(id, resolved);

            try {
               this.persist(candidate);
               this.records.clear();
               this.records.putAll(candidate);
               this.healthy = true;
               this.refreshRecoveryState();
               this.healthDetail = this.buildHealthDetail();
            } catch (IOException var10) {
               this.failStorage("recovery", var10);
               return GovernanceApprovalService.Result.fail("Recovery evidence gagal dipersist: " + var10.getMessage());
            }

            this.tryRecord(sender.getName(), "GOV_APPROVAL_RECOVERY_RESOLVED", describeForAudit(resolved));
            return GovernanceApprovalService.Result.ok(
               "Approval #" + id + " recovery ditandai " + status + ". Pastikan deklarasi sesuai hasil rekonsiliasi shop/audit."
            );
         } else {
            return GovernanceApprovalService.Result.fail("EXECUTING approval evidence tidak ditemukan: " + rawId);
         }
      }
   }

   private GovernanceApprovalService.Result reviewAuthorization(CommandSender reviewer, GovernanceApprovalService.ApprovalRequest request) {
      if (reviewer instanceof Player player && request.requesterUuid().equals(player.getUniqueId())) {
         return GovernanceApprovalService.Result.fail(
            "Anti-self-approval: requester tidak boleh approve/reject request sendiri. Gunakan cancel bila ingin membatalkan."
         );
      } else if (reviewer.hasPermission("cdrvephilimeconomy.admin")
         || reviewer.hasPermission("cdrvephilimeconomy.governance.admin")
         || reviewer.hasPermission("cdrvephilimeconomy.governance.approve")) {
         return GovernanceApprovalService.Result.ok("operator reviewer");
      } else if (reviewer instanceof Player player) {
         Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
         if (optional.isEmpty()) {
            return GovernanceApprovalService.Result.fail("Reviewer tidak memiliki governance assignment.");
         } else {
            GovernanceService.Assignment assignment = optional.get();
            if (!scopeMatches(assignment, request.shopId())) {
               return GovernanceApprovalService.Result.fail("Reviewer tidak memiliki scope untuk shop " + request.shopId() + ".");
            } else {
               return assignment.role().ordinal() <= request.requesterRole().ordinal()
                  ? GovernanceApprovalService.Result.fail("Reviewer harus memiliki role lebih tinggi dari requester " + request.requesterRole() + ".")
                  : GovernanceApprovalService.Result.ok("hierarchy reviewer");
            }
         }
      } else {
         return GovernanceApprovalService.Result.fail("Reviewer tidak memiliki permission approval.");
      }
   }

   private boolean requesterStillAuthorized(GovernanceApprovalService.ApprovalRequest request) {
      Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(request.requesterUuid());
      if (optional.isEmpty()) {
         return false;
      } else {
         GovernanceService.Assignment current = optional.get();
         if (current.role() != request.requesterRole()) {
            return false;
         } else if (!scopeMatches(current, request.shopId())) {
            return false;
         } else {
            GovernanceCapability needed = request.action() == GovernanceApprovalService.ActionType.PRICE
               ? GovernanceCapability.PRICE
               : GovernanceCapability.STOCK_RUNTIME;
            return current.role().allows(needed);
         }
      }
   }

   private static boolean scopeMatches(GovernanceService.Assignment assignment, String shopId) {
      return assignment.scopes().contains("*") || assignment.scopes().contains(normalize(shopId));
   }

   public synchronized boolean canView(CommandSender sender) {
      return this.governance.canViewGovernance(sender)
         || sender.hasPermission("cdrvephilimeconomy.governance.approve")
         || sender.hasPermission("cdrvephilimeconomy.admin");
   }

   public synchronized List<String> listLines(CommandSender viewer) {
      this.expireStale();
      List<GovernanceApprovalService.ApprovalRequest> visible = this.visible(viewer);
      visible.sort(Comparator.comparing(GovernanceApprovalService.ApprovalRequest::createdAt).reversed());
      if (visible.isEmpty()) {
         return List.of("§7Tidak ada approval yang dapat dilihat.");
      } else {
         List<String> lines = new ArrayList<>();

         for (GovernanceApprovalService.ApprovalRequest request : visible) {
            if (request.status() == GovernanceApprovalService.ApprovalStatus.PENDING || request.status() == GovernanceApprovalService.ApprovalStatus.EXECUTING) {
               lines.add(
                  "§e#"
                     + request.id()
                     + " §7| §f"
                     + request.status()
                     + " §7| "
                     + request.requesterName()
                     + "("
                     + request.requesterRole()
                     + ") §7| "
                     + request.action()
                     + " "
                     + request.shopId()
                     + "/"
                     + request.listingId()
                     + " §7| expires=§f"
                     + request.expiresAt()
               );
            }
         }

         return lines.isEmpty() ? List.of("§7Tidak ada pending/executing approval yang dapat dilihat.") : lines;
      }
   }

   public synchronized String describe(CommandSender viewer, String rawId) {
      this.expireStale();
      String id = normalize(rawId);
      GovernanceApprovalService.ApprovalRequest request = this.records.get(id);
      return request != null && this.visible(viewer).contains(request)
         ? "#"
            + request.id()
            + " status="
            + request.status()
            + ", requester="
            + request.requesterName()
            + "("
            + request.requesterRole()
            + "), action="
            + request.action()
            + ", shop="
            + request.shopId()
            + ", listing="
            + request.listingId()
            + ", parameter="
            + request.parameter()
            + ", before="
            + request.beforeValue()
            + ", target="
            + request.targetValue()
            + ", amount="
            + request.amount()
            + ", created="
            + request.createdAt()
            + ", expires="
            + request.expiresAt()
            + ", reviewer="
            + emptyDash(request.reviewer())
            + ", note="
            + emptyDash(request.note())
         : "Approval tidak ditemukan atau tidak dapat dilihat: " + rawId;
   }

   public synchronized List<String> visibleIds(CommandSender viewer, boolean executingOnly) {
      this.expireStale();
      List<String> ids = new ArrayList<>();

      for (GovernanceApprovalService.ApprovalRequest request : this.visible(viewer)) {
         if (executingOnly) {
            if (request.status() == GovernanceApprovalService.ApprovalStatus.EXECUTING) {
               ids.add(request.id());
            }
         } else if (request.status() == GovernanceApprovalService.ApprovalStatus.PENDING) {
            ids.add(request.id());
         }
      }

      return ids;
   }

   private List<GovernanceApprovalService.ApprovalRequest> visible(CommandSender viewer) {
      boolean all = viewer.hasPermission("cdrvephilimeconomy.admin")
         || viewer.hasPermission("cdrvephilimeconomy.governance.admin")
         || viewer.hasPermission("cdrvephilimeconomy.governance.approve");
      if (all) {
         return new ArrayList<>(this.records.values());
      } else if (viewer instanceof Player player) {
         Optional reviewer = this.governance.assignmentFor(player.getUniqueId());
         ArrayList visible = new ArrayList();

         for (GovernanceApprovalService.ApprovalRequest request : this.records.values()) {
            if (request.requesterUuid().equals(player.getUniqueId())) {
               visible.add(request);
            } else if (reviewer.isPresent()
               && scopeMatches((GovernanceService.Assignment)reviewer.get(), request.shopId())
               && ((GovernanceService.Assignment)reviewer.get()).role().ordinal() > request.requesterRole().ordinal()) {
               visible.add(request);
            }
         }

         return visible;
      } else {
         return List.of();
      }
   }

   public synchronized String statusSummary() {
      long pending = this.records.values().stream().filter(value -> value.status() == GovernanceApprovalService.ApprovalStatus.PENDING).count();
      long executing = this.records.values().stream().filter(value -> value.status() == GovernanceApprovalService.ApprovalStatus.EXECUTING).count();
      return "healthy="
         + this.healthy
         + ", recoveryBlocked="
         + this.recoveryBlocked
         + ", records="
         + this.records.size()
         + ", pending="
         + pending
         + ", executing="
         + executing
         + ", detail="
         + this.healthDetail;
   }

   private GovernanceApprovalService.ApprovalRequest pending(String rawId) {
      GovernanceApprovalService.ApprovalRequest request = this.records.get(normalize(rawId));
      return request != null && request.status() == GovernanceApprovalService.ApprovalStatus.PENDING ? request : null;
   }

   private GovernanceService.Assignment assignment(CommandSender sender) {
      return sender instanceof Player player ? this.governance.assignmentFor(player.getUniqueId()).orElse(null) : null;
   }

   private void expireStale() {
      if (this.healthy && !this.recoveryBlocked) {
         Instant now = Instant.now();
         Map<String, GovernanceApprovalService.ApprovalRequest> candidate = null;
         List<GovernanceApprovalService.ApprovalRequest> expired = new ArrayList<>();

         for (GovernanceApprovalService.ApprovalRequest request : this.records.values()) {
            if (request.status() == GovernanceApprovalService.ApprovalStatus.PENDING && !request.expiresAt().isAfter(now)) {
               if (candidate == null) {
                  candidate = new LinkedHashMap<>(this.records);
               }

               GovernanceApprovalService.ApprovalRequest replacement = request.withDecision(
                  GovernanceApprovalService.ApprovalStatus.EXPIRED, "SYSTEM", now, "expired"
               );
               candidate.put(request.id(), replacement);
               expired.add(replacement);
            }
         }

         if (candidate != null) {
            try {
               this.persist(candidate);
               this.records.clear();
               this.records.putAll(candidate);

               for (GovernanceApprovalService.ApprovalRequest requestx : expired) {
                  this.tryRecord("SYSTEM", "GOV_APPROVAL_EXPIRED", describeForAudit(requestx));
               }

               this.healthDetail = this.buildHealthDetail();
            } catch (IOException var7) {
               this.failStorage("expire stale", var7);
            }
         }
      }
   }

   private void refreshRecoveryState() {
      this.recoveryBlocked = this.records.values().stream().anyMatch(value -> value.status() == GovernanceApprovalService.ApprovalStatus.EXECUTING);
      if (this.recoveryBlocked) {
         this.plugin
            .getLogger()
            .severe(
               "Governance approval recovery required: ditemukan EXECUTING evidence. Jangan approve ulang sebelum /cve governance approval recover ... setelah rekonsiliasi manual."
            );
      }
   }

   private String buildHealthDetail() {
      long pending = this.records.values().stream().filter(value -> value.status() == GovernanceApprovalService.ApprovalStatus.PENDING).count();
      long executing = this.records.values().stream().filter(value -> value.status() == GovernanceApprovalService.ApprovalStatus.EXECUTING).count();
      return "schema=v1, records=" + this.records.size() + ", pending=" + pending + ", executing=" + executing;
   }

   private Map<String, GovernanceApprovalService.ApprovalRequest> readStrict(File source) throws IOException {
      YamlConfiguration yaml = this.loadStrict(source);
      int schema = yaml.getInt("meta.schema", -1);
      if (schema != 1) {
         throw new IOException("governance-approvals.yml schema unsupported: " + schema);
      } else {
         Map<String, GovernanceApprovalService.ApprovalRequest> loaded = new LinkedHashMap<>();
         ConfigurationSection section = yaml.getConfigurationSection("approvals");
         if (section == null) {
            return loaded;
         } else {
            for (String rawId : section.getKeys(false)) {
               String id = normalize(rawId);
               if (!SAFE_ID.matcher(id).matches()) {
                  throw new IOException("Approval id invalid: " + rawId);
               }

               ConfigurationSection item = section.getConfigurationSection(rawId);
               if (item == null) {
                  throw new IOException("Approval section invalid: " + rawId);
               }

               try {
                  UUID requesterUuid = UUID.fromString(item.getString("requester-uuid", ""));
                  String requesterName = item.getString("requester-name", "").trim();
                  GovernanceRole requesterRole = GovernanceRole.valueOf(item.getString("requester-role", "").toUpperCase(Locale.ROOT));
                  GovernanceApprovalService.ActionType action = GovernanceApprovalService.ActionType.valueOf(
                     item.getString("action", "").toUpperCase(Locale.ROOT)
                  );
                  String shopId = normalize(item.getString("shop", ""));
                  String listingId = normalize(item.getString("listing", ""));
                  String parameter = item.getString("parameter", "").trim();
                  double before = item.getDouble("before", 0.0);
                  double target = item.getDouble("target", 0.0);
                  int amount = item.getInt("amount", 0);
                  Instant created = Instant.parse(item.getString("created-at", ""));
                  Instant expires = Instant.parse(item.getString("expires-at", ""));
                  GovernanceApprovalService.ApprovalStatus status = GovernanceApprovalService.ApprovalStatus.valueOf(
                     item.getString("status", "").toUpperCase(Locale.ROOT)
                  );
                  String reviewer = item.getString("reviewer", "");
                  String decidedRaw = item.getString("decided-at", "");
                  Instant decided = decidedRaw != null && !decidedRaw.isBlank() ? Instant.parse(decidedRaw) : null;
                  String note = item.getString("note", "");
                  if (requesterName.isBlank()
                     || parameter.isBlank()
                     || amount < 0
                     || !Double.isFinite(before)
                     || !Double.isFinite(target)
                     || target < 0.0
                     || !expires.isAfter(created)) {
                     throw new IllegalArgumentException("invalid approval fields");
                  }

                  loaded.put(
                     id,
                     new GovernanceApprovalService.ApprovalRequest(
                        id,
                        requesterUuid,
                        requesterName,
                        requesterRole,
                        action,
                        shopId,
                        listingId,
                        parameter,
                        before,
                        target,
                        amount,
                        created,
                        expires,
                        status,
                        reviewer == null ? "" : reviewer,
                        decided,
                        note == null ? "" : note
                     )
                  );
               } catch (DateTimeParseException | IllegalArgumentException var29) {
                  throw new IOException("Approval record invalid #" + rawId + ": " + var29.getMessage(), var29);
               }
            }

            return loaded;
         }
      }
   }

   private void persist(Map<String, GovernanceApprovalService.ApprovalRequest> source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("meta.schema", 1);
      yaml.set("meta.updated-at", Instant.now().toString());
      ConfigurationSection approvals = yaml.createSection("approvals");

      for (GovernanceApprovalService.ApprovalRequest request : source.values()) {
         ConfigurationSection item = approvals.createSection(request.id());
         item.set("requester-uuid", request.requesterUuid().toString());
         item.set("requester-name", request.requesterName());
         item.set("requester-role", request.requesterRole().name());
         item.set("action", request.action().name());
         item.set("shop", request.shopId());
         item.set("listing", request.listingId());
         item.set("parameter", request.parameter());
         item.set("before", request.beforeValue());
         item.set("target", request.targetValue());
         item.set("amount", request.amount());
         item.set("created-at", request.createdAt().toString());
         item.set("expires-at", request.expiresAt().toString());
         item.set("status", request.status().name());
         item.set("reviewer", request.reviewer());
         item.set("decided-at", request.decidedAt() == null ? "" : request.decidedAt().toString());
         item.set("note", request.note());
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

   private void failStorage(String phase, IOException exception) {
      this.healthy = false;
      this.recoveryBlocked = true;
      this.healthDetail = phase + " failed: " + exception.getMessage();
      this.plugin.getLogger().severe("Governance approval storage fail-closed: " + this.healthDetail);
   }

   private void tryRecord(String actor, String action, String detail) {
      try {
         this.audit.record(actor, action, detail);
      } catch (IOException var5) {
         this.plugin.getLogger().severe("Gagal menulis approval admin audit: " + var5.getMessage());
      }
   }

   private static String describeForAudit(GovernanceApprovalService.ApprovalRequest request) {
      return "id="
         + request.id()
         + "; requester="
         + request.requesterName()
         + "; role="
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
         + request.amount()
         + "; status="
         + request.status()
         + "; expires="
         + request.expiresAt()
         + "; note="
         + compact(request.note());
   }

   private static String normalize(String raw) {
      return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
   }

   private static String compact(String raw) {
      if (raw == null) {
         return "";
      } else {
         String value = raw.replace('\n', ' ').replace('\r', ' ').trim();
         return value.length() <= 240 ? value : value.substring(0, 237) + "...";
      }
   }

   private static String emptyDash(String value) {
      return value != null && !value.isBlank() ? value : "-";
   }

   private static long clamp(long value, long min, long max) {
      return Math.max(min, Math.min(max, value));
   }

   public static enum ActionType {
      PRICE,
      STOCK_RUNTIME;
   }

   public record ApprovalRequest(
      String id,
      UUID requesterUuid,
      String requesterName,
      GovernanceRole requesterRole,
      GovernanceApprovalService.ActionType action,
      String shopId,
      String listingId,
      String parameter,
      double beforeValue,
      double targetValue,
      int amount,
      Instant createdAt,
      Instant expiresAt,
      GovernanceApprovalService.ApprovalStatus status,
      String reviewer,
      Instant decidedAt,
      String note
   ) {
      public GovernanceApprovalService.ApprovalRequest withDecision(
         GovernanceApprovalService.ApprovalStatus newStatus, String newReviewer, Instant when, String newNote
      ) {
         return new GovernanceApprovalService.ApprovalRequest(
            this.id,
            this.requesterUuid,
            this.requesterName,
            this.requesterRole,
            this.action,
            this.shopId,
            this.listingId,
            this.parameter,
            this.beforeValue,
            this.targetValue,
            this.amount,
            this.createdAt,
            this.expiresAt,
            newStatus,
            newReviewer == null ? "" : newReviewer,
            when,
            newNote == null ? "" : newNote
         );
      }
   }

   public static enum ApprovalStatus {
      PENDING,
      EXECUTING,
      APPROVED,
      REJECTED,
      CANCELLED,
      EXPIRED,
      FAILED,
      RECOVERED_EXECUTED,
      RECOVERED_NOT_EXECUTED;
   }

   public record Result(boolean success, String message) {
      public static GovernanceApprovalService.Result ok(String message) {
         return new GovernanceApprovalService.Result(true, message);
      }

      public static GovernanceApprovalService.Result fail(String message) {
         return new GovernanceApprovalService.Result(false, message != null && !message.isBlank() ? message : "unknown error");
      }
   }
}
