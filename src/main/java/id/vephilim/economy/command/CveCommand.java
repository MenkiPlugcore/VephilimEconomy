package id.vephilim.economy.command;

import id.vephilim.economy.VephilimEconomy;
import id.vephilim.economy.admin.ShopAdminService;
import id.vephilim.economy.diagnostic.DoctorService;
import id.vephilim.economy.governance.GovernanceApprovalService;
import id.vephilim.economy.governance.GovernanceCapability;
import id.vephilim.economy.governance.GovernanceDualApprovalService;
import id.vephilim.economy.governance.GovernanceQuotaCommandListener;
import id.vephilim.economy.governance.GovernanceQuotaLedger;
import id.vephilim.economy.governance.GovernanceRole;
import id.vephilim.economy.governance.GovernanceService;
import id.vephilim.economy.shop.ListingMode;
import id.vephilim.economy.shop.Shop;
import id.vephilim.economy.shop.ShopListing;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

public final class CveCommand implements CommandExecutor, TabCompleter {
   private static final String ADMIN = "cdrvephilimeconomy.admin";
   private static final String VIEW = "cdrvephilimeconomy.shop.view";
   private static final String CREATE = "cdrvephilimeconomy.shop.create";
   private static final String DELETE = "cdrvephilimeconomy.shop.delete";
   private static final String BIND = "cdrvephilimeconomy.shop.bind";
   private static final String TOGGLE = "cdrvephilimeconomy.shop.toggle";
   private static final String EDIT = "cdrvephilimeconomy.shop.edit";
   private static final String ITEM = "cdrvephilimeconomy.shop.item";
   private static final String PRICE = "cdrvephilimeconomy.shop.price";
   private static final String STOCK = "cdrvephilimeconomy.shop.stock";
   private static final String MANAGER = "cdrvephilimeconomy.shop.manager";
   private final VephilimEconomy plugin;
   private final GovernanceService governance;
   private final GovernanceApprovalService approvals;
   private final GovernanceQuotaLedger quota;
   private final GovernanceDualApprovalService dualApprovals;

   public CveCommand(VephilimEconomy plugin) {
      this.plugin = plugin;
      this.governance = new GovernanceService(plugin, plugin.adminAuditService());
      GovernanceService.Result governanceLoaded = this.governance.load();
      if (!governanceLoaded.success()) {
         plugin.getLogger().severe("Beta.3 governance runtime tidak sehat: " + governanceLoaded.message());
      }

      this.approvals = new GovernanceApprovalService(plugin, this.governance);
      GovernanceApprovalService.Result approvalLoaded = this.approvals.load();
      if (!approvalLoaded.success()) {
         plugin.getLogger().severe("Beta.3 approval runtime tidak sehat: " + approvalLoaded.message());
      }

      this.quota = new GovernanceQuotaLedger(plugin, plugin.adminAuditService());
      GovernanceQuotaLedger.Result quotaLoaded = this.quota.load();
      if (!quotaLoaded.success()) {
         plugin.getLogger().severe("Beta.3 quota runtime tidak sehat: " + quotaLoaded.message());
      }

      plugin.getServer().getPluginManager().registerEvents(new GovernanceQuotaCommandListener(plugin, this.governance, this.quota), plugin);
      this.dualApprovals = new GovernanceDualApprovalService(plugin, this.governance);
      GovernanceDualApprovalService.Result dualLoaded = this.dualApprovals.load();
      if (!dualLoaded.success()) {
         plugin.getLogger().severe("Beta.3 dual approval runtime tidak sehat: " + dualLoaded.message());
      }
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (args.length == 0) {
         sender.sendMessage(
            "§6VephilimEconomy §7- §f/cve admin §7| §f/cve reload §7| §f/cve doctor §7| §f/cve status"
         );
         return true;
      } else {
         String sub = args[0].toLowerCase(Locale.ROOT);
         if (sub.equals("admin")) {
            sender.sendMessage(hasAdmin(sender) ? "§eBuka /cve admin langsung di dalam game." : "§cKamu tidak memiliki akses admin.");
            return true;
         }
         if (sub.equals("shop")) {
            return this.handleShop(sender, args);
         } else if (sub.equals("governance")) {
            return this.handleGovernance(sender, args);
         } else if (!hasAdmin(sender)) {
            sender.sendMessage("§cKamu tidak memiliki permission cdrvephilimeconomy.admin.");
            return true;
         } else {
            switch (sub) {
               case "reload":
                  VephilimEconomy.ReloadResult result = this.plugin.reloadRuntime();
                  sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE] " + result.message());
                  return true;
               case "status":
                  sender.sendMessage("§6[CVE] §f" + this.plugin.statusSummary());
                  this.sendGovernanceStatus(sender);
                  return true;
               case "doctor":
                  DoctorService.Report report = this.plugin.runDoctor();
                  sender.sendMessage("§6[CVE Doctor] §fHealth diagnostics " + this.plugin.getDescription().getVersion());

                  for (DoctorService.Check check : report.checks()) {
                     String prefix = switch (check.level()) {
                        case PASS -> "§a[PASS]";
                        case WARN -> "§e[WARN]";
                        case FAIL -> "§c[FAIL]";
                     };
                     sender.sendMessage(prefix + " §f" + check.name() + " §7- " + check.detail());
                  }

                  String summaryColor = report.failCount() > 0 ? "§c" : (report.warnCount() > 0 ? "§e" : "§a");
                  sender.sendMessage(
                     "§6[CVE Doctor] §fSummary: §a"
                        + report.passCount()
                        + " PASS §7| §e"
                        + report.warnCount()
                        + " WARN §7| §c"
                        + report.failCount()
                        + " FAIL §7| "
                        + summaryColor
                        + (report.healthy() ? "HEALTHY" : "ATTENTION REQUIRED")
                  );
                  this.sendGovernanceStatus(sender);
                  return true;
               case "safety":
                  return this.handleSafety(sender, args);
               default:
                  sender.sendMessage("§cSubcommand tidak dikenal. Gunakan /cve admin atau /cve doctor.");
                  return true;
            }
         }
      }
   }

   private void sendGovernanceStatus(CommandSender sender) {
      sender.sendMessage("§6[CVE Governance] §f" + this.governance.statusSummary());
      sender.sendMessage("§6[CVE Approval] §f" + this.approvals.statusSummary());
      sender.sendMessage("§6[CVE Quota] §f" + this.quota.statusSummary());
      sender.sendMessage("§6[CVE DualApproval] §f" + this.dualApprovals.statusSummary());
   }

   private boolean handleGovernance(CommandSender sender, String[] args) {
      if (args.length == 1) {
         this.sendGovernanceHelp(sender);
         return true;
      } else {
         String action = args[1].toLowerCase(Locale.ROOT);
         switch (action) {
            case "status":
               if (!this.governance.canViewGovernance(sender) && !this.approvals.canView(sender)) {
                  return governanceDenied(sender);
               }

               this.sendGovernanceStatus(sender);
               return true;
            case "list":
               if (!this.governance.canViewGovernance(sender)) {
                  return governanceDenied(sender);
               }

               sender.sendMessage("§6[CVE Governance] §fAssignments:");
               this.governance.listLines().forEach(sender::sendMessage);
               return true;
            case "who":
               if (!this.governance.canViewGovernance(sender)) {
                  return governanceDenied(sender);
               } else {
                  if (args.length < 3) {
                     return governanceUsage(sender, "/cve governance who <player>");
                  }

                  sender.sendMessage("§6[CVE Governance] §f" + this.governance.describe(args[2]));
                  this.governance
                     .assignmentFor(args[2])
                     .ifPresent(assignment -> sender.sendMessage("§6[CVE Quota] §f" + this.quota.describe(assignment.uuid(), assignment.role())));
                  return true;
               }
            case "grant":
               if (!this.governance.canAdminGovernance(sender)) {
                  return governanceDenied(sender);
               } else if (args.length < 5) {
                  return governanceUsage(sender, "/cve governance grant <player> <ECONOMY_STAFF|ECONOMY_MANAGER|ROYAL_TREASURER> <shop|*>");
               } else {
                  GovernanceRole role;
                  try {
                     role = GovernanceRole.valueOf(args[3].toUpperCase(Locale.ROOT));
                  } catch (IllegalArgumentException var8) {
                     return governanceUsage(sender, "Role harus ECONOMY_STAFF, ECONOMY_MANAGER, atau ROYAL_TREASURER.");
                  }

                  send(sender, this.governance.grant(sender.getName(), args[2], role, args[4]));
                  return true;
               }
            case "revoke":
               if (!this.governance.canAdminGovernance(sender)) {
                  return governanceDenied(sender);
               } else {
                  if (args.length < 4) {
                     return governanceUsage(sender, "/cve governance revoke <player> <shop|*|all>");
                  }

                  send(sender, this.governance.revoke(sender.getName(), args[2], args[3]));
                  return true;
               }
            case "reload":
               if (!this.governance.canAdminGovernance(sender)) {
                  return governanceDenied(sender);
               }

               send(sender, this.governance.reload());
               send(sender, this.quota.load());
               send(sender, this.dualApprovals.reload());
               return true;
            case "approval":
               return this.handleApproval(sender, args);
            default:
               this.sendGovernanceHelp(sender);
               return true;
         }
      }
   }

   private boolean handleApproval(CommandSender sender, String[] args) {
      if (args.length < 3) {
         this.sendApprovalHelp(sender);
         return true;
      } else {
         String action = args[2].toLowerCase(Locale.ROOT);
         switch (action) {
            case "status":
               if (!this.approvals.canView(sender)) {
                  return governanceDenied(sender);
               }

               sender.sendMessage("§6[CVE Approval] §f" + this.approvals.statusSummary());
               sender.sendMessage("§6[CVE DualApproval] §f" + this.dualApprovals.statusSummary());
               return true;
            case "list":
               if (!this.approvals.canView(sender)) {
                  return governanceDenied(sender);
               }

               sender.sendMessage("§6[CVE Approval] §fPending/executing:");
               this.approvals.listLines(sender).forEach(sender::sendMessage);
               return true;
            case "show":
               if (!this.approvals.canView(sender)) {
                  return governanceDenied(sender);
               } else {
                  if (args.length < 4) {
                     return governanceUsage(sender, "/cve governance approval show <id>");
                  }

                  sender.sendMessage("§6[CVE Approval] §f" + this.approvals.describe(sender, args[3]));
                  sender.sendMessage("§6[CVE DualApproval] §f" + this.dualApprovals.describe(args[3]));
                  return true;
               }
            case "approve":
               if (args.length < 4) {
                  return governanceUsage(sender, "/cve governance approval approve <id>");
               } else {
                  GovernanceDualApprovalService.Gate gate = this.dualApprovals.preApprove(sender, args[3]);
                  if (gate.decision() == GovernanceDualApprovalService.GateDecision.BLOCKED) {
                     sender.sendMessage("§c[CVE DualApproval] " + gate.message());
                     return true;
                  } else {
                     if (gate.decision() == GovernanceDualApprovalService.GateDecision.FIRST_REVIEW_RECORDED) {
                        sender.sendMessage("§e[CVE DualApproval] " + gate.message());
                        return true;
                     }

                     GovernanceApprovalService.Result result = this.approvals.approve(sender, args[3]);
                     send(sender, result);
                     this.dualApprovals.afterApprovalAttempt(args[3]);
                     return true;
                  }
               }
            case "reject":
               if (args.length < 4) {
                  return governanceUsage(sender, "/cve governance approval reject <id> [reason]");
               }

               GovernanceApprovalService.Result result = this.approvals.reject(sender, args[3], join(args, 4));
               send(sender, result);
               this.dualApprovals.afterTerminalAction(args[3]);
               return true;
            case "cancel":
               if (args.length < 4) {
                  return governanceUsage(sender, "/cve governance approval cancel <id>");
               }

               GovernanceApprovalService.Result cancelResult = this.approvals.cancel(sender, args[3]);
               send(sender, cancelResult);
               this.dualApprovals.afterTerminalAction(args[3]);
               return true;
            case "reload":
               if (!this.governance.canAdminGovernance(sender)) {
                  return governanceDenied(sender);
               }

               send(sender, this.approvals.reload());
               send(sender, this.dualApprovals.reload());
               return true;
            case "recover":
               if (!this.governance.canAdminGovernance(sender)) {
                  return governanceDenied(sender);
               } else {
                  if (args.length >= 6 && args[5].equalsIgnoreCase("CONFIRM")) {
                     boolean executed;
                     if (args[4].equalsIgnoreCase("executed")) {
                        executed = true;
                     } else {
                        if (!args[4].equalsIgnoreCase("not-executed")) {
                           return governanceUsage(sender, "Recovery state harus executed atau not-executed.");
                        }

                        executed = false;
                     }

                     GovernanceApprovalService.Result recoveryResult = this.approvals.recover(sender, args[3], executed);
                     send(sender, recoveryResult);
                     this.dualApprovals.afterTerminalAction(args[3]);
                     return true;
                  }

                  return governanceUsage(sender, "/cve governance approval recover <id> <executed|not-executed> CONFIRM");
               }
            default:
               this.sendApprovalHelp(sender);
               return true;
         }
      }
   }

   private boolean handleShop(CommandSender sender, String[] args) {
      ShopAdminService service = this.plugin.shopAdminService();
      if (service == null) {
         sender.sendMessage("§c[CVE Shop] Shop admin runtime belum siap.");
         return true;
      } else if (args.length == 1) {
         this.sendShopHelp(sender);
         return true;
      } else {
         String action = args[1].toLowerCase(Locale.ROOT);
         switch (action) {
            case "list":
               if (!this.requireShop(sender, "cdrvephilimeconomy.shop.view", GovernanceCapability.VIEW, null)) {
                  return true;
               }

               sender.sendMessage("§6[CVE Shop] §fShop runtime:");
               this.plugin.shopListLines().forEach(sender::sendMessage);
               return true;
            case "info":
               if (args.length < 3) {
                  return usage(sender, "/cve shop info <shop>");
               } else {
                  if (!this.requireShop(sender, "cdrvephilimeconomy.shop.view", GovernanceCapability.VIEW, args[2])) {
                     return true;
                  }

                  this.plugin.shopInfoLines(args[2]).forEach(sender::sendMessage);
                  return true;
               }
            case "schema":
               if (!this.requireShop(sender, "cdrvephilimeconomy.shop.view", GovernanceCapability.VIEW, null)) {
                  return true;
               }

               send(sender, service.schemaStatus());
               return true;
            case "validate":
               if (!this.requireShop(sender, "cdrvephilimeconomy.shop.view", GovernanceCapability.VIEW, null)) {
                  return true;
               }

               send(sender, service.validateConfig());
               return true;
            case "create":
               if (!this.requireShop(sender, "cdrvephilimeconomy.shop.create", GovernanceCapability.CREATE, "*")) {
                  return true;
               } else {
                  if (args.length < 3) {
                     return usage(sender, "/cve shop create <id> [size] [display name]");
                  }

                  int size = 27;
                  int displayStart = 3;
                  if (args.length >= 4) {
                     Integer parsed = parseInt(args[3]);
                     if (parsed != null) {
                        size = parsed;
                        displayStart = 4;
                     }
                  }

                  String display = join(args, displayStart);
                  if (display.isBlank()) {
                     display = args[2];
                  }

                  send(sender, service.createShop(sender.getName(), args[2], display, size));
                  return true;
               }
            case "delete":
               if (args.length < 3) {
                  return usage(sender, "/cve shop delete <shop> CONFIRM");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.delete", GovernanceCapability.DELETE, args[2])) {
                  return true;
               } else {
                  if (args.length >= 4 && args[3].equalsIgnoreCase("CONFIRM")) {
                     send(sender, service.deleteShop(sender.getName(), args[2]));
                     return true;
                  }

                  sender.sendMessage("§cDestructive command. Gunakan /cve shop delete <shop> CONFIRM");
                  return true;
               }
            case "name":
               if (args.length < 4) {
                  return usage(sender, "/cve shop name <shop> <display name>");
               } else {
                  if (!this.requireShop(sender, "cdrvephilimeconomy.shop.edit", GovernanceCapability.EDIT, args[2])) {
                     return true;
                  }

                  send(sender, service.setDisplayName(sender.getName(), args[2], join(args, 3)));
                  return true;
               }
            case "size":
               if (args.length < 4) {
                  return usage(sender, "/cve shop size <shop> <9|18|27|36|45|54>");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.edit", GovernanceCapability.EDIT, args[2])) {
                  return true;
               } else {
                  Integer size = parseInt(args[3]);
                  if (size == null) {
                     return invalidNumber(sender, args[3]);
                  }

                  send(sender, service.setSize(sender.getName(), args[2], size));
                  return true;
               }
            case "bind":
               if (args.length < 4) {
                  return usage(sender, "/cve shop bind <shop> <npc-id|-1>");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.bind", GovernanceCapability.BIND, args[2])) {
                  return true;
               } else {
                  Integer npcId = parseInt(args[3]);
                  if (npcId == null) {
                     return invalidNumber(sender, args[3]);
                  }

                  send(sender, service.bindNpc(sender.getName(), args[2], npcId));
                  return true;
               }
            case "enable":
            case "disable":
               if (args.length < 3) {
                  return usage(sender, "/cve shop " + action + " <shop>");
               } else {
                  if (!this.requireShop(sender, "cdrvephilimeconomy.shop.toggle", GovernanceCapability.TOGGLE, args[2])) {
                     return true;
                  }

                  send(sender, service.setEnabled(sender.getName(), args[2], action.equals("enable")));
                  return true;
               }
            case "manager":
               if (args.length < 4) {
                  return usage(sender, "/cve shop manager <shop> <name|none>");
               } else {
                  if (!this.requireShop(sender, "cdrvephilimeconomy.shop.manager", GovernanceCapability.MANAGER, args[2])) {
                     return true;
                  }

                  send(sender, service.setManager(sender.getName(), args[2], join(args, 3)));
                  return true;
               }
            case "additem":
               if (args.length < 11) {
                  return usage(sender, "/cve shop additem <shop> <listing> <material|hand> <slot> <mode> <buy> <sell> <initial> <max>");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.item", GovernanceCapability.ITEM, args[2])) {
                  return true;
               } else {
                  Material material = resolveMaterial(sender, args[4]);
                  if (material == null) {
                     sender.sendMessage("§cMaterial tidak valid atau item di tangan kosong.");
                     return true;
                  } else {
                     Integer slot = parseInt(args[5]);
                     ListingMode mode = parseMode(args[6]);
                     Double buy = parseDouble(args[7]);
                     Double sell = parseDouble(args[8]);
                     Integer initial = parseInt(args[9]);
                     Integer max = parseInt(args[10]);
                     if (slot != null && mode != null && buy != null && sell != null && initial != null && max != null) {
                        send(sender, service.addItem(sender.getName(), args[2], args[3], material, slot, mode, buy, sell, initial, max));
                        return true;
                     }

                     sender.sendMessage("§cParameter additem invalid. Mode: BUY/SELL/BUY_SELL; angka wajib valid.");
                     return true;
                  }
               }
            case "removeitem":
               if (args.length < 4) {
                  return usage(sender, "/cve shop removeitem <shop> <listing> CONFIRM");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.item", GovernanceCapability.ITEM, args[2])) {
                  return true;
               } else {
                  if (args.length >= 5 && args[4].equalsIgnoreCase("CONFIRM")) {
                     send(sender, service.removeItem(sender.getName(), args[2], args[3]));
                     return true;
                  }

                  sender.sendMessage("§cDestructive command. Gunakan /cve shop removeitem <shop> <listing> CONFIRM");
                  return true;
               }
            case "price":
               if (args.length < 6) {
                  return usage(sender, "/cve shop price <shop> <listing> <buy|sell> <value>");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.price", GovernanceCapability.PRICE, args[2])) {
                  return true;
               } else {
                  boolean buySide;
                  if (args[4].equalsIgnoreCase("buy")) {
                     buySide = true;
                  } else {
                     if (!args[4].equalsIgnoreCase("sell")) {
                        return usage(sender, "Side harus buy atau sell.");
                     }

                     buySide = false;
                  }

                  Double price = parseDouble(args[5]);
                  if (price == null) {
                     return invalidNumber(sender, args[5]);
                  } else {
                     Optional<Shop> shop = this.plugin.findRuntimeShop(args[2]);
                     ShopListing listing = shop.<ShopListing>map(valuex -> valuex.listings().get(args[3])).orElse(null);
                     if (listing == null) {
                        sender.sendMessage("§c[CVE Governance] Listing runtime tidak ditemukan untuk governance guardrail.");
                        return true;
                     } else {
                        double before = buySide ? listing.buyPrice() : listing.sellPrice();
                        GovernanceService.Result guard = this.governance.validatePriceChange(sender, args[2], before, price);
                        if (!guard.success()) {
                           if (this.isRoleOnly(sender, "cdrvephilimeconomy.shop.price")) {
                              send(sender, this.approvals.requestPrice(sender, args[2], args[3], buySide, before, price, guard.message()));
                           } else {
                              sender.sendMessage("§c[CVE Governance] " + guard.message());
                           }

                           return true;
                        }

                        send(sender, service.setPrice(sender.getName(), args[2], args[3], buySide, price));
                        return true;
                     }
                  }
               }
            case "mode":
               if (args.length < 5) {
                  return usage(sender, "/cve shop mode <shop> <listing> <BUY|SELL|BUY_SELL>");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.item", GovernanceCapability.ITEM, args[2])) {
                  return true;
               } else {
                  ListingMode mode = parseMode(args[4]);
                  if (mode == null) {
                     return usage(sender, "Mode harus BUY, SELL, atau BUY_SELL.");
                  }

                  send(sender, service.setMode(sender.getName(), args[2], args[3], mode));
                  return true;
               }
            case "slot":
               if (args.length < 5) {
                  return usage(sender, "/cve shop slot <shop> <listing> <slot>");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.item", GovernanceCapability.ITEM, args[2])) {
                  return true;
               } else {
                  Integer slot = parseInt(args[4]);
                  if (slot == null) {
                     return invalidNumber(sender, args[4]);
                  }

                  send(sender, service.setSlot(sender.getName(), args[2], args[3], slot));
                  return true;
               }
            case "initialstock":
            case "maxstock":
               if (args.length < 5) {
                  return usage(sender, "/cve shop " + action + " <shop> <listing> <value>");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.stock", GovernanceCapability.STOCK_CONFIG, args[2])) {
                  return true;
               } else {
                  Integer value = parseInt(args[4]);
                  if (value == null) {
                     return invalidNumber(sender, args[4]);
                  }

                  ShopAdminService.Result result = action.equals("initialstock")
                     ? service.setInitialStock(sender.getName(), args[2], args[3], value)
                     : service.setMaxStock(sender.getName(), args[2], args[3], value);
                  send(sender, result);
                  return true;
               }
            case "stock":
               if (args.length < 6) {
                  return usage(sender, "/cve shop stock <shop> <listing> <set|add|remove> <amount>");
               } else if (!this.requireShop(sender, "cdrvephilimeconomy.shop.stock", GovernanceCapability.STOCK_RUNTIME, args[2])) {
                  return true;
               } else {
                  ShopAdminService.StockOperation operation;
                  try {
                     operation = ShopAdminService.StockOperation.valueOf(args[4].toUpperCase(Locale.ROOT));
                  } catch (IllegalArgumentException var14) {
                     return usage(sender, "Operation harus set, add, atau remove.");
                  }

                  Integer value = parseInt(args[5]);
                  if (value == null) {
                     return invalidNumber(sender, args[5]);
                  } else {
                     if (this.isRoleOnly(sender, "cdrvephilimeconomy.shop.stock")) {
                        Optional<GovernanceService.Assignment> assignment = sender instanceof Player player
                           ? this.governance.assignmentFor(player.getUniqueId())
                           : Optional.empty();
                        if (assignment.isPresent() && assignment.get().role() != GovernanceRole.ROYAL_TREASURER) {
                           long limit = assignment.get().role() == GovernanceRole.ECONOMY_STAFF
                              ? this.plugin.getConfig().getLong("governance.limits.economy-staff.max-runtime-stock-delta", 128L)
                              : this.plugin.getConfig().getLong("governance.limits.economy-manager.max-runtime-stock-delta", 1024L);
                           limit = Math.max(0L, limit);
                           boolean sensitive = operation == ShopAdminService.StockOperation.SET || value.intValue() > limit;
                           if (sensitive) {
                              String reason = operation == ShopAdminService.StockOperation.SET
                                 ? "Runtime stock SET membutuhkan approval role lebih tinggi."
                                 : "Stock delta " + value + " melewati limit role " + assignment.get().role() + " sebesar " + limit + " per operasi.";
                              send(sender, this.approvals.requestStock(sender, args[2], args[3], operation, value, reason));
                              return true;
                           }
                        }
                     }

                     send(sender, service.changeRuntimeStock(sender.getName(), args[2], args[3], operation, value));
                     return true;
                  }
               }
            default:
               this.sendShopHelp(sender);
               return true;
         }
      }
   }

   private boolean handleSafety(CommandSender sender, String[] args) {
      if (args.length == 1 || args[1].equalsIgnoreCase("status")) {
         sender.sendMessage("§6[CVE Safety] §f" + this.plugin.safetyStatusSummary());
         return true;
      } else if (!args[1].equalsIgnoreCase("unlock")) {
         sender.sendMessage("§cGunakan /cve safety status atau /cve safety unlock CONFIRM.");
         return true;
      } else if (args.length >= 3 && args[2].equalsIgnoreCase("CONFIRM")) {
         VephilimEconomy.ReloadResult result = this.plugin.unlockSafety(sender.getName());
         sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Safety] " + result.message());
         return true;
      } else {
         sender.sendMessage("§c[CVE] Recovery tidak dijalankan. Setelah memeriksa saldo, item, stock, audit log, dan transaction ID, gunakan:");
         sender.sendMessage("§e/cve safety unlock CONFIRM");
         return true;
      }
   }

   private void sendGovernanceHelp(CommandSender sender) {
      sender.sendMessage("§6[CVE Governance] §fBeta.3 RC4 governance + approval security:");
      sender.sendMessage("§e/cve governance status §7| §e/cve governance list §7| §e/cve governance who <player>");
      sender.sendMessage("§e/cve governance approval <status|list|show|approve|reject|cancel>");
      if (this.governance.canAdminGovernance(sender)) {
         sender.sendMessage("§e/cve governance grant <player> <ECONOMY_STAFF|ECONOMY_MANAGER|ROYAL_TREASURER> <shop|*>");
         sender.sendMessage("§e/cve governance revoke <player> <shop|*|all> §7| §e/cve governance reload");
         sender.sendMessage("§e/cve governance approval reload §7| §e/cve governance approval recover <id> <executed|not-executed> CONFIRM");
      }
   }

   private void sendApprovalHelp(CommandSender sender) {
      sender.sendMessage("§6[CVE Approval] §fSensitive change approval + RC4 two-person guard:");
      sender.sendMessage("§e/cve governance approval status §7| §e/cve governance approval list");
      sender.sendMessage("§e/cve governance approval show <id> §7| §e/cve governance approval approve <id>");
      sender.sendMessage("§e/cve governance approval reject <id> [reason] §7| §e/cve governance approval cancel <id>");
      if (this.governance.canAdminGovernance(sender)) {
         sender.sendMessage("§e/cve governance approval reload");
         sender.sendMessage("§e/cve governance approval recover <id> <executed|not-executed> CONFIRM");
      }
   }

   private void sendShopHelp(CommandSender sender) {
      sender.sendMessage("§6[CVE Shop] §fBeta.3 RC4 management + governance guardrail:");
      sender.sendMessage("§e/cve shop list §7| §e/cve shop info <shop> §7| §e/cve shop schema §7| §e/cve shop validate");
      sender.sendMessage("§e/cve shop create <id> [size] [display name] §7| §e/cve shop delete <id> CONFIRM");
      sender.sendMessage("§e/cve shop name <shop> <display name> §7| §e/cve shop size <shop> <size>");
      sender.sendMessage("§e/cve shop bind <shop> <npc-id|-1> §7| §e/cve shop enable|disable <shop>");
      sender.sendMessage("§e/cve shop manager <shop> <name|none>");
      sender.sendMessage("§e/cve shop additem <shop> <listing> <material|hand> <slot> <mode> <buy> <sell> <initial> <max>");
      sender.sendMessage("§e/cve shop removeitem <shop> <listing> CONFIRM §7| §e/cve shop mode <shop> <listing> <mode>");
      sender.sendMessage("§e/cve shop slot <shop> <listing> <slot> §7| §e/cve shop price <shop> <listing> <buy|sell> <value>");
      sender.sendMessage("§e/cve shop initialstock|maxstock <shop> <listing> <value>");
      sender.sendMessage("§e/cve shop stock <shop> <listing> <set|add|remove> <amount>");
   }

   private boolean requireShop(CommandSender sender, String legacyPermission, GovernanceCapability capability, String shopId) {
      if (this.governance.authorize(sender, legacyPermission, capability, shopId)) {
         return true;
      } else {
         String scope = shopId == null ? "assigned shop" : shopId;
         sender.sendMessage(
            "§c[CVE Governance] Akses ditolak. Dibutuhkan permission "
               + legacyPermission
               + " atau role governance dengan capability "
               + capability
               + " pada scope "
               + scope
               + "."
         );
         return false;
      }
   }

   private boolean isRoleOnly(CommandSender sender, String legacyPermission) {
      return !sender.hasPermission("cdrvephilimeconomy.admin")
         && !sender.hasPermission(legacyPermission)
         && sender instanceof Player player
         && this.governance.assignmentFor(player.getUniqueId()).isPresent();
   }

   private static Material resolveMaterial(CommandSender sender, String raw) {
      if (raw.equalsIgnoreCase("hand")) {
         if (!(sender instanceof Player player)) {
            return null;
         } else {
            ItemStack stack = player.getInventory().getItemInMainHand();
            return stack != null && !stack.getType().isAir() ? stack.getType() : null;
         }
      } else {
         Material material = Material.matchMaterial(raw);
         return material != null && material.isItem() && !material.isAir() ? material : null;
      }
   }

   private static ListingMode parseMode(String raw) {
      try {
         return ListingMode.valueOf(raw.toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException var2) {
         return null;
      }
   }

   private static Integer parseInt(String raw) {
      try {
         return Integer.parseInt(raw);
      } catch (NumberFormatException var2) {
         return null;
      }
   }

   private static Double parseDouble(String raw) {
      try {
         double value = Double.parseDouble(raw);
         return Double.isFinite(value) ? value : null;
      } catch (NumberFormatException var3) {
         return null;
      }
   }

   private static String join(String[] args, int start) {
      if (start >= args.length) {
         return "";
      } else {
         StringBuilder builder = new StringBuilder();

         for (int i = start; i < args.length; i++) {
            if (!builder.isEmpty()) {
               builder.append(' ');
            }

            builder.append(args[i]);
         }

         return builder.toString();
      }
   }

   private static boolean hasAdmin(CommandSender sender) {
      return sender.hasPermission("cdrvephilimeconomy.admin");
   }

   private static void send(CommandSender sender, ShopAdminService.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Shop] " + result.message());
   }

   private static void send(CommandSender sender, GovernanceService.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Governance] " + result.message());
   }

   private static void send(CommandSender sender, GovernanceApprovalService.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Approval] " + result.message());
   }

   private static void send(CommandSender sender, GovernanceQuotaLedger.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Quota] " + result.message());
   }

   private static void send(CommandSender sender, GovernanceDualApprovalService.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE DualApproval] " + result.message());
   }

   private static boolean usage(CommandSender sender, String message) {
      sender.sendMessage("§e[CVE Shop] " + message);
      return true;
   }

   private static boolean governanceUsage(CommandSender sender, String message) {
      sender.sendMessage("§e[CVE Governance] " + message);
      return true;
   }

   private static boolean governanceDenied(CommandSender sender) {
      sender.sendMessage("§c[CVE Governance] Kamu tidak memiliki akses governance yang diperlukan.");
      return true;
   }

   private static boolean invalidNumber(CommandSender sender, String raw) {
      sender.sendMessage("§cAngka tidak valid: " + raw);
      return true;
   }

   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (args.length == 0) return Collections.emptyList();
      if (args.length == 1 && sender instanceof Player && hasAdmin(sender)) {
         return matches(args[0], List.of("admin", "reload", "status", "doctor"));
      }
      if (args.length != 1) {
         if (args[0].equalsIgnoreCase("shop")) {
            return this.completeShop(sender, args);
         } else if (args[0].equalsIgnoreCase("governance")) {
            return this.completeGovernance(sender, args);
         } else if (!hasAdmin(sender)) {
            return Collections.emptyList();
         } else if (args.length == 2 && args[0].equalsIgnoreCase("safety")) {
            return matches(args[1], List.of("status", "unlock"));
         } else {
            return args.length == 3 && args[0].equalsIgnoreCase("safety") && args[1].equalsIgnoreCase("unlock")
               ? matches(args[2], List.of("CONFIRM"))
               : Collections.emptyList();
         }
      } else {
         String input = args[0].toLowerCase(Locale.ROOT);
         List<String> result = new ArrayList<>();
         if (hasAdmin(sender)) {
            addIfStarts(result, "reload", input);
            addIfStarts(result, "status", input);
            addIfStarts(result, "doctor", input);
            addIfStarts(result, "safety", input);
         }

         if (this.hasAnyShopAccess(sender)) {
            addIfStarts(result, "shop", input);
         }

         if (this.governance.canViewGovernance(sender) || this.approvals.canView(sender)) {
            addIfStarts(result, "governance", input);
         }

         return result;
      }
   }

   private List<String> completeGovernance(CommandSender sender, String[] args) {
      if (!this.governance.canViewGovernance(sender) && !this.approvals.canView(sender)) {
         return Collections.emptyList();
      } else if (args.length == 2) {
         List<String> actions = new ArrayList<>(List.of("status", "list", "who", "approval"));
         if (this.governance.canAdminGovernance(sender)) {
            actions.add("grant");
            actions.add("revoke");
            actions.add("reload");
         }

         return matches(args[1], actions);
      } else if (args[1].equalsIgnoreCase("approval")) {
         if (args.length == 3) {
            List<String> actions = new ArrayList<>(List.of("status", "list", "show", "approve", "reject", "cancel"));
            if (this.governance.canAdminGovernance(sender)) {
               actions.add("reload");
               actions.add("recover");
            }

            return matches(args[2], actions);
         } else if (args.length == 4 && List.of("show", "approve", "reject", "cancel").contains(args[2].toLowerCase(Locale.ROOT))) {
            return matches(args[3], this.approvals.visibleIds(sender, false));
         } else if (args.length == 4 && args[2].equalsIgnoreCase("recover") && this.governance.canAdminGovernance(sender)) {
            return matches(args[3], this.approvals.visibleIds(sender, true));
         } else if (args.length == 5 && args[2].equalsIgnoreCase("recover")) {
            return matches(args[4], List.of("executed", "not-executed"));
         } else {
            return args.length == 6 && args[2].equalsIgnoreCase("recover") ? matches(args[5], List.of("CONFIRM")) : Collections.emptyList();
         }
      } else if (args.length == 4 && args[1].equalsIgnoreCase("grant") && this.governance.canAdminGovernance(sender)) {
         return matches(args[3], List.of("ECONOMY_STAFF", "ECONOMY_MANAGER", "ROYAL_TREASURER"));
      } else if (args.length == 5 && args[1].equalsIgnoreCase("grant") && this.governance.canAdminGovernance(sender)) {
         List<String> scopes = new ArrayList<>(this.plugin.runtimeShopIds());
         scopes.add("*");
         return matches(args[4], scopes);
      } else if (args.length == 4 && args[1].equalsIgnoreCase("revoke") && this.governance.canAdminGovernance(sender)) {
         List<String> scopes = new ArrayList<>(this.plugin.runtimeShopIds());
         scopes.add("*");
         scopes.add("all");
         return matches(args[3], scopes);
      } else {
         return Collections.emptyList();
      }
   }

   private List<String> completeShop(CommandSender sender, String[] args) {
      if (args.length == 2) {
         List<String> actions = new ArrayList<>();
         if (this.can(sender, "cdrvephilimeconomy.shop.view", GovernanceCapability.VIEW, null)) {
            actions.add("list");
            actions.add("info");
            actions.add("schema");
            actions.add("validate");
         }

         if (this.can(sender, "cdrvephilimeconomy.shop.create", GovernanceCapability.CREATE, "*")) {
            actions.add("create");
         }

         if (this.canAnyScoped(sender, "cdrvephilimeconomy.shop.delete", GovernanceCapability.DELETE)) {
            actions.add("delete");
         }

         if (this.canAnyScoped(sender, "cdrvephilimeconomy.shop.edit", GovernanceCapability.EDIT)) {
            actions.add("name");
            actions.add("size");
         }

         if (this.canAnyScoped(sender, "cdrvephilimeconomy.shop.bind", GovernanceCapability.BIND)) {
            actions.add("bind");
         }

         if (this.canAnyScoped(sender, "cdrvephilimeconomy.shop.toggle", GovernanceCapability.TOGGLE)) {
            actions.add("enable");
            actions.add("disable");
         }

         if (this.canAnyScoped(sender, "cdrvephilimeconomy.shop.manager", GovernanceCapability.MANAGER)) {
            actions.add("manager");
         }

         if (this.canAnyScoped(sender, "cdrvephilimeconomy.shop.item", GovernanceCapability.ITEM)) {
            actions.add("additem");
            actions.add("removeitem");
            actions.add("mode");
            actions.add("slot");
         }

         if (this.canAnyScoped(sender, "cdrvephilimeconomy.shop.price", GovernanceCapability.PRICE)) {
            actions.add("price");
         }

         if (this.canAnyScoped(sender, "cdrvephilimeconomy.shop.stock", GovernanceCapability.STOCK_RUNTIME)) {
            actions.add("initialstock");
            actions.add("maxstock");
            actions.add("stock");
         }

         return matches(args[1], actions);
      } else {
         if (args.length >= 3) {
            String action = args[1].toLowerCase(Locale.ROOT);
            if (args.length == 3 && !action.equals("create") && !action.equals("list") && !action.equals("schema") && !action.equals("validate")) {
               return matches(args[2], this.accessibleShopIds(sender, action));
            }

            if (args.length == 4 && List.of("removeitem", "price", "mode", "slot", "initialstock", "maxstock", "stock").contains(action)) {
               return matches(args[3], this.plugin.runtimeListingIds(args[2]));
            }

            if (args.length == 4 && action.equals("delete")) {
               return matches(args[3], List.of("CONFIRM"));
            }

            if (args.length == 4 && action.equals("size")) {
               return matches(args[3], List.of("9", "18", "27", "36", "45", "54"));
            }

            if (args.length == 5 && action.equals("removeitem")) {
               return matches(args[4], List.of("CONFIRM"));
            }

            if (args.length == 5 && action.equals("price")) {
               return matches(args[4], List.of("buy", "sell"));
            }

            if (args.length == 5 && action.equals("mode")) {
               return matches(args[4], List.of("BUY", "SELL", "BUY_SELL"));
            }

            if (args.length == 5 && action.equals("stock")) {
               return matches(args[4], List.of("set", "add", "remove"));
            }

            if (action.equals("additem")) {
               if (args.length == 5) {
                  return matches(args[4], List.of("hand", "COAL", "IRON_INGOT", "GOLD_INGOT", "DIAMOND"));
               }

               if (args.length == 7) {
                  return matches(args[6], List.of("BUY", "SELL", "BUY_SELL"));
               }
            }
         }

         return Collections.emptyList();
      }
   }

   private List<String> accessibleShopIds(CommandSender sender, String action) {
      GovernanceCapability capability = switch (action) {
         case "info" -> GovernanceCapability.VIEW;
         case "delete" -> GovernanceCapability.DELETE;
         case "name", "size" -> GovernanceCapability.EDIT;
         case "bind" -> GovernanceCapability.BIND;
         case "enable", "disable" -> GovernanceCapability.TOGGLE;
         case "manager" -> GovernanceCapability.MANAGER;
         case "additem", "removeitem", "mode", "slot" -> GovernanceCapability.ITEM;
         case "price" -> GovernanceCapability.PRICE;
         case "initialstock", "maxstock" -> GovernanceCapability.STOCK_CONFIG;
         case "stock" -> GovernanceCapability.STOCK_RUNTIME;
         default -> GovernanceCapability.VIEW;
      };

      String permission = switch (capability) {
         case VIEW -> "cdrvephilimeconomy.shop.view";
         case DELETE -> "cdrvephilimeconomy.shop.delete";
         case EDIT -> "cdrvephilimeconomy.shop.edit";
         case BIND -> "cdrvephilimeconomy.shop.bind";
         case TOGGLE -> "cdrvephilimeconomy.shop.toggle";
         case MANAGER -> "cdrvephilimeconomy.shop.manager";
         case ITEM -> "cdrvephilimeconomy.shop.item";
         case PRICE -> "cdrvephilimeconomy.shop.price";
         case STOCK_CONFIG, STOCK_RUNTIME -> "cdrvephilimeconomy.shop.stock";
         case CREATE -> "cdrvephilimeconomy.shop.create";
      };
      List<String> result = new ArrayList<>();

      for (String shopId : this.plugin.runtimeShopIds()) {
         if (this.can(sender, permission, capability, shopId)) {
            result.add(shopId);
         }
      }

      return result;
   }

   private boolean canAnyScoped(CommandSender sender, String permission, GovernanceCapability capability) {
      if (!sender.hasPermission("cdrvephilimeconomy.admin") && !sender.hasPermission(permission)) {
         for (String shopId : this.plugin.runtimeShopIds()) {
            if (this.governance.authorize(sender, permission, capability, shopId)) {
               return true;
            }
         }

         return false;
      } else {
         return true;
      }
   }

   private boolean can(CommandSender sender, String permission, GovernanceCapability capability, String shopId) {
      return this.governance.authorize(sender, permission, capability, shopId);
   }

   private boolean hasAnyShopAccess(CommandSender sender) {
      return sender.hasPermission("cdrvephilimeconomy.admin")
         || sender.hasPermission("cdrvephilimeconomy.shop.view")
         || sender.hasPermission("cdrvephilimeconomy.shop.create")
         || sender.hasPermission("cdrvephilimeconomy.shop.delete")
         || sender.hasPermission("cdrvephilimeconomy.shop.bind")
         || sender.hasPermission("cdrvephilimeconomy.shop.toggle")
         || sender.hasPermission("cdrvephilimeconomy.shop.edit")
         || sender.hasPermission("cdrvephilimeconomy.shop.item")
         || sender.hasPermission("cdrvephilimeconomy.shop.price")
         || sender.hasPermission("cdrvephilimeconomy.shop.stock")
         || sender.hasPermission("cdrvephilimeconomy.shop.manager")
         || this.governance.hasAnyShopAccess(sender);
   }

   private static List<String> matches(String inputRaw, List<String> values) {
      String input = inputRaw.toLowerCase(Locale.ROOT);
      List<String> result = new ArrayList<>();

      for (String value : values) {
         addIfStarts(result, value, input);
      }

      return result;
   }

   private static void addIfStarts(List<String> target, String value, String input) {
      if (value.toLowerCase(Locale.ROOT).startsWith(input)) {
         target.add(value);
      }
   }
}
