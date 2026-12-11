package id.cdr.vephilimeconomy.discount;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;

public final class PlayerDiscountCommandListener implements Listener {
   private static final String ADMIN = "cdrvephilimeconomy.admin";
   private static final String VIEW = "cdrvephilimeconomy.discount.view";
   private static final String MANAGE = "cdrvephilimeconomy.discount.manage";
   private final CdrVephilimEconomy plugin;
   private final PlayerDiscountService service;

   public PlayerDiscountCommandListener(CdrVephilimEconomy plugin, PlayerDiscountService service) {
      this.plugin = plugin;
      this.service = service;
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
      String raw = event.getMessage();
      if (raw.startsWith("/")) {
         raw = raw.substring(1);
      }

      String[] split = tokenize(raw);
      if (isDiscountCommand(split)) {
         event.setCancelled(true);
         this.handle(event.getPlayer(), Arrays.copyOfRange(split, 2, split.length));
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void onConsoleCommand(ServerCommandEvent event) {
      String[] split = tokenize(event.getCommand());
      if (isDiscountCommand(split)) {
         event.setCancelled(true);
         this.handle(event.getSender(), Arrays.copyOfRange(split, 2, split.length));
      }
   }

   private void handle(CommandSender sender, String[] args) {
      if (args.length == 0) {
         this.sendHelp(sender);
      } else {
         String action = args[0].toLowerCase(Locale.ROOT);
         switch (action) {
            case "status":
               if (!this.canView(sender)) {
                  return;
               }

               sender.sendMessage("§6[CVE Discount] §f" + this.service.statusSummary());
               break;
            case "list":
               if (!this.canView(sender)) {
                  return;
               }

               sender.sendMessage("§6[CVE Discount] §fPersonal discounts:");
               this.service.listLines().forEach(sender::sendMessage);
               break;
            case "show":
               if (!this.canView(sender)) {
                  return;
               }

               if (args.length < 2) {
                  usage(sender, "/cve discount show <player|uuid>");
                  return;
               }

               PlayerDiscountCommandListener.Target targetx = this.resolve(args[1]);
               if (targetx == null) {
                  sender.sendMessage("§c[CVE Discount] Player tidak ditemukan. Gunakan player yang pernah join atau UUID.");
                  return;
               }

               sender.sendMessage("§6[CVE Discount] §f" + this.service.describe(targetx.uuid(), targetx.name()));
               break;
            case "set":
               if (!this.canManage(sender)) {
                  return;
               }

               if (args.length < 4) {
                  usage(sender, "/cve discount set <player|uuid> <shop|*> <percent>");
                  return;
               }

               PlayerDiscountCommandListener.Target target = this.resolve(args[1]);
               if (target == null) {
                  sender.sendMessage("§c[CVE Discount] Player tidak ditemukan. Gunakan player yang pernah join atau UUID.");
                  return;
               }

               String scope = args[2].toLowerCase(Locale.ROOT);
               if (!scope.equals("*") && this.plugin.findRuntimeShop(scope).isEmpty()) {
                  sender.sendMessage("§c[CVE Discount] Shop tidak ditemukan: " + scope);
                  return;
               }

               Double percent = parseDouble(args[3]);
               if (percent == null) {
                  sender.sendMessage("§c[CVE Discount] Percent harus angka > 0 sampai 90.0.");
                  return;
               }

               send(sender, this.service.set(sender.getName(), target.uuid(), target.name(), scope, percent));
               break;
            case "remove":
               if (!this.canManage(sender)) {
                  return;
               }

               if (args.length < 3) {
                  usage(sender, "/cve discount remove <player|uuid> <shop|*>");
                  return;
               }

               PlayerDiscountCommandListener.Target removeTarget = this.resolve(args[1]);
               if (removeTarget == null) {
                  sender.sendMessage("§c[CVE Discount] Player tidak ditemukan. Gunakan player yang pernah join atau UUID.");
                  return;
               }

               send(sender, this.service.remove(sender.getName(), removeTarget.uuid(), removeTarget.name(), args[2]));
               break;
            case "clear":
               if (!this.canManage(sender)) {
                  return;
               }

               if (args.length < 3 || !args[2].equalsIgnoreCase("CONFIRM")) {
                  usage(sender, "/cve discount clear <player|uuid> CONFIRM");
                  return;
               }

               PlayerDiscountCommandListener.Target clearTarget = this.resolve(args[1]);
               if (clearTarget == null) {
                  sender.sendMessage("§c[CVE Discount] Player tidak ditemukan. Gunakan player yang pernah join atau UUID.");
                  return;
               }

               send(sender, this.service.clear(sender.getName(), clearTarget.uuid(), clearTarget.name()));
               break;
            case "reload":
               if (!this.canManage(sender)) {
                  return;
               }

               send(sender, this.service.load());
               break;
            default:
               this.sendHelp(sender);
         }
      }
   }

   private boolean canView(CommandSender sender) {
      if (!(sender instanceof Player)) {
         return true;
      } else if (!sender.hasPermission("cdrvephilimeconomy.admin")
         && !sender.hasPermission("cdrvephilimeconomy.discount.view")
         && !sender.hasPermission("cdrvephilimeconomy.discount.manage")) {
         sender.sendMessage("§c[CVE Discount] Kamu tidak memiliki permission untuk melihat personal discount.");
         return false;
      } else {
         return true;
      }
   }

   private boolean canManage(CommandSender sender) {
      if (!(sender instanceof Player)) {
         return true;
      } else if (!sender.hasPermission("cdrvephilimeconomy.admin") && !sender.hasPermission("cdrvephilimeconomy.discount.manage")) {
         sender.sendMessage("§c[CVE Discount] Kamu tidak memiliki permission cdrvephilimeconomy.discount.manage.");
         return false;
      } else {
         return true;
      }
   }

   private void sendHelp(CommandSender sender) {
      if (this.canView(sender)) {
         sender.sendMessage("§6[CVE Discount] §fPer-player BUY discount (admin/op)");
         sender.sendMessage("§f/cve discount status");
         sender.sendMessage("§f/cve discount list");
         sender.sendMessage("§f/cve discount show <player|uuid>");
         sender.sendMessage("§f/cve discount set <player|uuid> <shop|*> <percent>");
         sender.sendMessage("§f/cve discount remove <player|uuid> <shop|*>");
         sender.sendMessage("§f/cve discount clear <player|uuid> CONFIRM");
         sender.sendMessage("§f/cve discount reload");
         sender.sendMessage("§7Discount hanya mengurangi harga BUY. SELL tidak berubah. Maksimum 90.0%.");
      }
   }

   private PlayerDiscountCommandListener.Target resolve(String raw) {
      if (raw != null && !raw.isBlank()) {
         try {
            UUID uuid = UUID.fromString(raw);
            OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
            String name = offline.getName() == null ? uuid.toString() : offline.getName();
            return new PlayerDiscountCommandListener.Target(uuid, name);
         } catch (IllegalArgumentException var7) {
            Player online = Bukkit.getPlayerExact(raw);
            if (online != null) {
               return new PlayerDiscountCommandListener.Target(online.getUniqueId(), online.getName());
            } else {
               for (OfflinePlayer offlinex : Bukkit.getOfflinePlayers()) {
                  if (offlinex.getName() != null && offlinex.getName().equalsIgnoreCase(raw)) {
                     return new PlayerDiscountCommandListener.Target(offlinex.getUniqueId(), offlinex.getName());
                  }
               }

               return null;
            }
         }
      } else {
         return null;
      }
   }

   private static boolean isDiscountCommand(String[] split) {
      if (split.length < 2) {
         return false;
      } else {
         String root = split[0].toLowerCase(Locale.ROOT);
         return (root.equals("cve") || root.equals("veconomy")) && split[1].equalsIgnoreCase("discount");
      }
   }

   private static String[] tokenize(String raw) {
      return raw != null && !raw.isBlank() ? raw.trim().split("\\s+") : new String[0];
   }

   private static Double parseDouble(String raw) {
      try {
         double value = Double.parseDouble(raw);
         return Double.isFinite(value) ? value : null;
      } catch (NumberFormatException var3) {
         return null;
      }
   }

   private static void send(CommandSender sender, PlayerDiscountService.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Discount] " + result.message());
   }

   private static void usage(CommandSender sender, String usage) {
      sender.sendMessage("§e[CVE Discount] Usage: " + usage);
   }

   private record Target(UUID uuid, String name) {
   }
}
