package id.cdr.vephilimeconomy.market;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.admin.AdminAuditService;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;

public final class MarketSupplyCommandListener implements Listener {
   private static final String ADMIN = "cdrvephilimeconomy.admin";
   private static final String MARKET_VIEW = "cdrvephilimeconomy.market.view";
   private static final String MARKET_MANAGE = "cdrvephilimeconomy.market.manage";
   private final CdrVephilimEconomy plugin;
   private final MarketSupplyService supply;
   private final File governanceFile;

   public MarketSupplyCommandListener(CdrVephilimEconomy plugin, AdminAuditService audit) {
      this.plugin = plugin;
      this.supply = new MarketSupplyService(plugin, audit);
      this.governanceFile = new File(plugin.getDataFolder(), "governance.yml");

      try {
         this.supply.load();
      } catch (IOException var4) {
         plugin.getLogger().severe("Beta.5 RC2 supply runtime tidak sehat: " + var4.getMessage());
      }
   }

   @EventHandler(
      priority = EventPriority.LOWEST,
      ignoreCancelled = true
   )
   public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
      String[] tokens = event.getMessage().trim().split("\\s+");
      if (isSupplyCommand(tokens)) {
         event.setCancelled(true);
         this.handle(event.getPlayer(), tokens);
      }
   }

   @EventHandler(
      priority = EventPriority.LOWEST,
      ignoreCancelled = true
   )
   public void onServerCommand(ServerCommandEvent event) {
      String raw = event.getCommand() == null ? "" : event.getCommand().trim();
      String[] tokens = raw.split("\\s+");
      if (isSupplyCommand(tokens)) {
         event.setCancelled(true);
         this.handle(event.getSender(), tokens);
      }
   }

   private void handle(CommandSender sender, String[] tokens) {
      try {
         this.supply.load();
      } catch (IOException var9) {
         sender.sendMessage("§c[CVE Supply] market-supply.yml tidak sehat: " + var9.getMessage());
         return;
      }

      if (tokens.length < 4) {
         this.sendHelp(sender);
      } else {
         String action = tokens[3].toLowerCase(Locale.ROOT);
         switch (action) {
            case "status":
               if (!this.canViewAny(sender)) {
                  this.returnDenied(sender, "status");
               }

               sender.sendMessage("§6[CVE Supply] §f" + this.supply.statusSummary());
               break;
            case "list":
               if (!this.canViewAny(sender)) {
                  this.returnDenied(sender, "list");
                  return;
               }

               boolean any = false;
               sender.sendMessage("§6[CVE Supply] §fLedger:");

               for (MarketSupplyService.SupplyEntry entryx : this.supply.all()) {
                  if (this.canViewScope(sender, entryx.shopId())) {
                     any = true;
                     sender.sendMessage(
                        "§f- "
                           + entryx.id()
                           + " §7| "
                           + entryx.state()
                           + " §7| scope=§f"
                           + entryx.shopId()
                           + "/"
                           + entryx.listingId()
                           + " §7| +§f"
                           + entryx.amount()
                           + " §7| stock=§f"
                           + entryx.beforeStock()
                           + "->"
                           + entryx.afterStock()
                     );
                  }
               }

               if (!any) {
                  sender.sendMessage("§7Tidak ada supply event yang dapat kamu lihat.");
               }
               break;
            case "show":
               if (tokens.length < 5) {
                  sender.sendMessage("§eUsage: /cve market supply show <id>");
                  return;
               }

               MarketSupplyService.SupplyEntry entry = this.supply.find(tokens[4]).orElse(null);
               if (entry == null) {
                  sender.sendMessage("§c[CVE Supply] Supply event tidak ditemukan: " + tokens[4]);
                  return;
               }

               if (!this.canViewScope(sender, entry.shopId())) {
                  this.returnDenied(sender, "show " + entry.id());
                  return;
               }

               this.supply.showLines(tokens[4]).forEach(sender::sendMessage);
               break;
            case "create":
               this.handleCreate(sender, tokens);
               break;
            case "recover":
               this.handleRecover(sender, tokens);
               break;
            default:
               this.sendHelp(sender);
         }
      }
   }

   private void handleCreate(CommandSender sender, String[] tokens) {
      if (tokens.length < 8) {
         sender.sendMessage("§eUsage: /cve market supply create <id> <shop> <listing> <amount> [announcement]");
      } else {
         String shopId = normalize(tokens[5]);
         if (shopId.equals("*") || normalize(tokens[6]).equals("*")) {
            sender.sendMessage("§c[CVE Supply] Supply stock harus menargetkan satu shop dan satu listing konkret.");
         } else if (!this.canManageScope(sender, shopId)) {
            this.returnDenied(sender, "create " + shopId);
         } else {
            Integer amount = parseInt(tokens[7]);
            if (amount != null && amount > 0) {
               MarketSupplyService.Result result = this.supply.create(sender.getName(), tokens[4], tokens[5], tokens[6], amount, joinTail(tokens, 8));
               send(sender, result);
            } else {
               sender.sendMessage("§c[CVE Supply] amount harus integer > 0.");
            }
         }
      }
   }

   private void handleRecover(CommandSender sender, String[] tokens) {
      if (!this.canRecover(sender)) {
         this.returnDenied(sender, "recovery");
      } else if (tokens.length >= 7 && tokens[6].equalsIgnoreCase("CONFIRM")) {
         String raw = tokens[5].toLowerCase(Locale.ROOT);
         MarketSupplyService.RecoveryDecision decision;
         if (raw.equals("applied")) {
            decision = MarketSupplyService.RecoveryDecision.APPLIED;
         } else {
            if (!raw.equals("not-applied") && !raw.equals("not_applied") && !raw.equals("notapplied")) {
               sender.sendMessage("§c[CVE Supply] Recovery mode harus applied atau not-applied.");
               return;
            }

            decision = MarketSupplyService.RecoveryDecision.NOT_APPLIED;
         }

         send(sender, this.supply.recover(sender.getName(), tokens[4], decision));
      } else {
         sender.sendMessage("§eUsage: /cve market supply recover <id> <applied|not-applied> CONFIRM");
      }
   }

   private boolean canViewAny(CommandSender sender) {
      if (sender instanceof Player player) {
         return !player.hasPermission("cdrvephilimeconomy.admin")
               && !player.hasPermission("cdrvephilimeconomy.market.view")
               && !player.hasPermission("cdrvephilimeconomy.market.manage")
            ? this.governanceAssignment(player.getUniqueId()) != null
            : true;
      } else {
         return true;
      }
   }

   private boolean canViewScope(CommandSender sender, String shopId) {
      if (!(sender instanceof Player player)) {
         return true;
      } else if (!player.hasPermission("cdrvephilimeconomy.admin")
         && !player.hasPermission("cdrvephilimeconomy.market.view")
         && !player.hasPermission("cdrvephilimeconomy.market.manage")) {
         MarketSupplyCommandListener.GovernanceAssignment assignment = this.governanceAssignment(player.getUniqueId());
         return assignment != null && assignment.matches(shopId);
      } else {
         return true;
      }
   }

   private boolean canManageScope(CommandSender sender, String shopId) {
      if (!(sender instanceof Player player)) {
         return true;
      } else if (!player.hasPermission("cdrvephilimeconomy.admin") && !player.hasPermission("cdrvephilimeconomy.market.manage")) {
         MarketSupplyCommandListener.GovernanceAssignment assignment = this.governanceAssignment(player.getUniqueId());
         return assignment != null && assignment.role().equals("ROYAL_TREASURER") && assignment.matches(shopId);
      } else {
         return true;
      }
   }

   private boolean canRecover(CommandSender sender) {
      return !(sender instanceof Player player)
         ? true
         : player.hasPermission("cdrvephilimeconomy.admin") || player.hasPermission("cdrvephilimeconomy.market.manage");
   }

   private MarketSupplyCommandListener.GovernanceAssignment governanceAssignment(UUID uuid) {
      if (uuid != null && this.governanceFile.isFile()) {
         YamlConfiguration yaml = new YamlConfiguration();

         try {
            yaml.load(this.governanceFile);
         } catch (InvalidConfigurationException | IOException var6) {
            this.plugin.getLogger().warning("Supply governance read gagal: " + var6.getMessage());
            return null;
         }

         if (yaml.getInt("meta.schema", -1) != 1) {
            return null;
         } else {
            ConfigurationSection section = yaml.getConfigurationSection("members." + uuid);
            if (section == null) {
               return null;
            } else {
               String role = section.getString("role", "").trim().toUpperCase(Locale.ROOT);
               List<String> scopes = section.getStringList("scopes").stream().map(MarketSupplyCommandListener::normalize).toList();
               return !role.isBlank() && !scopes.isEmpty() ? new MarketSupplyCommandListener.GovernanceAssignment(role, scopes) : null;
            }
         }
      } else {
         return null;
      }
   }

   private void sendHelp(CommandSender sender) {
      sender.sendMessage("§6[CVE Supply beta.5-RC2] §fCommands:");
      sender.sendMessage("§f/cve market supply status");
      sender.sendMessage("§f/cve market supply list");
      sender.sendMessage("§f/cve market supply show <id>");
      sender.sendMessage("§f/cve market supply create <id> <shop> <listing> <amount> [announcement]");
      sender.sendMessage("§f/cve market supply recover <id> <applied|not-applied> CONFIRM");
   }

   private void returnDenied(CommandSender sender, String action) {
      sender.sendMessage("§c[CVE Supply] Akses ditolak untuk " + action + ".");
   }

   private static void send(CommandSender sender, MarketSupplyService.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Supply] " + result.message());
   }

   private static boolean isSupplyCommand(String[] tokens) {
      return tokens.length >= 3 && isCveRoot(tokens[0]) ? tokens[1].equalsIgnoreCase("market") && tokens[2].equalsIgnoreCase("supply") : false;
   }

   private static boolean isCveRoot(String raw) {
      String root = raw == null ? "" : raw.trim();
      if (root.startsWith("/")) {
         root = root.substring(1);
      }

      root = root.toLowerCase(Locale.ROOT);
      int namespace = root.indexOf(58);
      if (namespace >= 0 && namespace + 1 < root.length()) {
         root = root.substring(namespace + 1);
      }

      return root.equals("cve") || root.equals("veconomy");
   }

   private static String normalize(String value) {
      return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
   }

   private static Integer parseInt(String raw) {
      try {
         return Integer.parseInt(raw);
      } catch (NumberFormatException var2) {
         return null;
      }
   }

   private static String joinTail(String[] tokens, int start) {
      if (tokens != null && start < tokens.length) {
         StringBuilder builder = new StringBuilder();

         for (int i = start; i < tokens.length; i++) {
            if (!builder.isEmpty()) {
               builder.append(' ');
            }

            builder.append(tokens[i]);
         }

         return builder.toString();
      } else {
         return "";
      }
   }

   private record GovernanceAssignment(String role, List<String> scopes) {
      private boolean matches(String shopId) {
         String normalized = MarketSupplyCommandListener.normalize(shopId);
         return this.scopes.contains("*") || this.scopes.contains(normalized);
      }
   }
}
