package id.cdr.vephilimeconomy.governance;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.admin.ShopAdminService;
import id.cdr.vephilimeconomy.market.MarketEventService;
import id.cdr.vephilimeconomy.pricing.MarketStatisticsService;
import id.cdr.vephilimeconomy.pricing.PricingAdminService;
import id.cdr.vephilimeconomy.shop.Shop;
import id.cdr.vephilimeconomy.shop.ShopListing;
import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;

public final class GovernanceQuotaCommandListener implements Listener {
   private static final String ADMIN = "cdrvephilimeconomy.admin";
   private static final String PRICE = "cdrvephilimeconomy.shop.price";
   private static final String STOCK = "cdrvephilimeconomy.shop.stock";
   private static final String PRICING_VIEW = "cdrvephilimeconomy.pricing.view";
   private static final String PRICING_MANAGE = "cdrvephilimeconomy.pricing.manage";
   private static final String MARKET_VIEW = "cdrvephilimeconomy.market.view";
   private static final String MARKET_MANAGE = "cdrvephilimeconomy.market.manage";
   private final CdrVephilimEconomy plugin;
   private final GovernanceService governance;
   private final GovernanceQuotaLedger quota;
   private final PricingAdminService pricingAdmin;
   private final MarketStatisticsService marketStatistics;
   private final MarketEventService marketEvents;

   public GovernanceQuotaCommandListener(CdrVephilimEconomy plugin, GovernanceService governance, GovernanceQuotaLedger quota) {
      this.plugin = plugin;
      this.governance = governance;
      this.quota = quota;
      this.pricingAdmin = new PricingAdminService(plugin, plugin.adminAuditService());
      this.marketStatistics = new MarketStatisticsService(plugin.getDataFolder());
      this.marketEvents = new MarketEventService(plugin, plugin.adminAuditService());

      try {
         this.marketEvents.load();
      } catch (IOException var5) {
         plugin.getLogger().severe("Beta.5 market-event runtime tidak sehat: " + var5.getMessage());
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void onCommand(PlayerCommandPreprocessEvent event) {
      String[] tokens = event.getMessage().trim().split("\\s+");
      if (tokens.length >= 2 && isCveRoot(tokens[0])) {
         if (tokens[1].equalsIgnoreCase("pricing")) {
            event.setCancelled(true);
            this.handlePricing(event.getPlayer(), tokens);
         } else if (tokens[1].equalsIgnoreCase("market")) {
            event.setCancelled(true);
            this.handleMarket(event.getPlayer(), tokens);
         } else {
            Player player = event.getPlayer();
            if (!player.hasPermission("cdrvephilimeconomy.admin")) {
               if (tokens.length >= 3 && tokens[1].equalsIgnoreCase("shop")) {
                  String action = tokens[2].toLowerCase(Locale.ROOT);
                  if (action.equals("price")) {
                     this.guardPrice(event, tokens);
                  } else if (action.equals("stock")) {
                     this.guardStock(event, tokens);
                  }
               }
            }
         }
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void onServerCommand(ServerCommandEvent event) {
      String command = event.getCommand() == null ? "" : event.getCommand().trim();
      String[] tokens = command.split("\\s+");
      if (tokens.length >= 2 && isCveRoot(tokens[0])) {
         if (tokens[1].equalsIgnoreCase("pricing")) {
            event.setCancelled(true);
            this.handlePricing(event.getSender(), tokens);
         } else if (tokens[1].equalsIgnoreCase("market")) {
            event.setCancelled(true);
            this.handleMarket(event.getSender(), tokens);
         }
      }
   }

   private void handleMarket(CommandSender sender, String[] tokens) {
      try {
         this.marketEvents.load();
      } catch (IOException var10) {
         sender.sendMessage("§c[CVE Market] market-events.yml tidak valid: " + var10.getMessage());
         return;
      }

      if (tokens.length < 3) {
         this.sendMarketHelp(sender);
      } else {
         String action = tokens[2].toLowerCase(Locale.ROOT);
         switch (action) {
            case "status":
               if (!this.canViewMarketAny(sender)) {
                  this.returnMarketDenied(sender, "status");
                  return;
               }

               String runtime = this.plugin.dynamicPricingService() == null ? "UNAVAILABLE" : this.plugin.dynamicPricingService().marketEventStatus();
               sender.sendMessage("§6[CVE Market] §fruntime=" + runtime + " §7admin=" + this.marketEvents.statusSummary());
               break;
            case "list":
               if (!this.canViewMarketAny(sender)) {
                  this.returnMarketDenied(sender, "list");
                  return;
               }

               boolean any = false;
               sender.sendMessage("§6[CVE Market] §fEvents:");

               for (MarketEventService.MarketEvent marketEventxx : this.marketEvents.all()) {
                  if (this.canViewMarketScope(sender, marketEventxx.shopId())) {
                     any = true;
                     String state = marketEventxx.activeAt(Instant.now()) ? "§aACTIVE" : "§7INACTIVE";
                     sender.sendMessage(
                        "§f- "
                           + marketEventxx.id()
                           + " §7| "
                           + state
                           + " §7| "
                           + marketEventxx.type()
                           + " §7| scope=§f"
                           + marketEventxx.shopId()
                           + "/"
                           + marketEventxx.listingId()
                           + " §7| buy=x§f"
                           + marketEventxx.buyMultiplier()
                           + " §7sell=x§f"
                           + marketEventxx.sellMultiplier()
                           + " §7| until=§f"
                           + marketEventxx.endsAt()
                     );
                  }
               }

               if (!any) {
                  sender.sendMessage("§7Tidak ada event yang dapat kamu lihat pada scope governance saat ini.");
               }
               break;
            case "show":
               if (tokens.length < 4) {
                  sender.sendMessage("§eUsage: /cve market show <id>");
                  return;
               }

               MarketEventService.MarketEvent marketEventx = this.marketEvents.find(tokens[3]).orElse(null);
               if (marketEventx == null) {
                  sender.sendMessage("§c[CVE Market] Event tidak ditemukan: " + tokens[3]);
                  return;
               }

               if (!this.canViewMarketScope(sender, marketEventx.shopId())) {
                  this.returnMarketDenied(sender, "show " + marketEventx.id());
                  return;
               }

               this.marketEvents.showLines(tokens[3]).forEach(sender::sendMessage);
               break;
            case "scarcity":
               this.createMarketPreset(sender, tokens, MarketEventService.EventType.SCARCITY);
               break;
            case "buybonus":
            case "kingdombuy":
               this.createMarketPreset(sender, tokens, MarketEventService.EventType.KINGDOM_BUY_BONUS);
               break;
            case "discount":
               this.createMarketPreset(sender, tokens, MarketEventService.EventType.DISCOUNT);
               break;
            case "end":
               if (tokens.length < 4) {
                  sender.sendMessage("§eUsage: /cve market end <id> [reason]");
                  return;
               }

               MarketEventService.MarketEvent marketEvent = this.marketEvents.find(tokens[3]).orElse(null);
               if (marketEvent == null) {
                  sender.sendMessage("§c[CVE Market] Event tidak ditemukan: " + tokens[3]);
                  return;
               }

               if (!this.canManageMarketScope(sender, marketEvent.shopId())) {
                  this.returnMarketDenied(sender, "end " + marketEvent.id());
                  return;
               }

               sendMarket(sender, this.marketEvents.end(sender.getName(), tokens[3], joinTail(tokens, 4)));
               break;
            default:
               this.sendMarketHelp(sender);
         }
      }
   }

   private void createMarketPreset(CommandSender sender, String[] tokens, MarketEventService.EventType type) {
      if (tokens.length < 8) {
         sender.sendMessage("§eUsage: /cve market " + marketAction(type) + " <id> <shop|*> <listing|*> <multiplier> <minutes> [announcement]");
      } else {
         String shopId = normalize(tokens[4]);
         String listingId = normalize(tokens[5]);
         if (!this.canManageMarketScope(sender, shopId)) {
            this.returnMarketDenied(sender, "create " + shopId);
         } else {
            if (!shopId.equals("*")) {
               Shop shop = this.plugin.findRuntimeShop(shopId).orElse(null);
               if (shop == null) {
                  sender.sendMessage("§c[CVE Market] Shop runtime tidak ditemukan: " + shopId);
                  return;
               }

               if (!listingId.equals("*") && !shop.listings().containsKey(listingId)) {
                  sender.sendMessage("§c[CVE Market] Listing runtime tidak ditemukan: " + shopId + "/" + listingId);
                  return;
               }
            } else if (!listingId.equals("*")) {
               boolean listingExists = this.plugin.runtimeShopIds().stream().anyMatch(id -> this.plugin.runtimeListingIds(id).contains(listingId));
               if (!listingExists) {
                  sender.sendMessage("§c[CVE Market] Listing ID tidak ditemukan pada runtime shop mana pun: " + listingId);
                  return;
               }
            }

            Double multiplier = parseDouble(tokens[6]);
            Integer minutes = parseInt(tokens[7]);
            if (multiplier != null && minutes != null) {
               MarketEventService.Result result = this.marketEvents
                  .createPreset(sender.getName(), tokens[3], type, shopId, listingId, multiplier, minutes, joinTail(tokens, 8));
               sendMarket(sender, result);
            } else {
               sender.sendMessage("§c[CVE Market] multiplier harus angka dan minutes harus integer.");
            }
         }
      }
   }

   private static String marketAction(MarketEventService.EventType type) {
      return switch (type) {
         case SCARCITY -> "scarcity";
         case KINGDOM_BUY_BONUS -> "buybonus";
         case DISCOUNT -> "discount";
      };
   }

   private boolean canViewMarketAny(CommandSender sender) {
      if (sender instanceof Player player) {
         return !player.hasPermission("cdrvephilimeconomy.admin")
               && !player.hasPermission("cdrvephilimeconomy.market.view")
               && !player.hasPermission("cdrvephilimeconomy.market.manage")
            ? this.governance.assignmentFor(player.getUniqueId()).isPresent()
            : true;
      } else {
         return true;
      }
   }

   private boolean canViewMarketScope(CommandSender sender, String shopId) {
      if (sender instanceof Player player) {
         if (!player.hasPermission("cdrvephilimeconomy.admin")
            && !player.hasPermission("cdrvephilimeconomy.market.view")
            && !player.hasPermission("cdrvephilimeconomy.market.manage")) {
            Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
            if (optional.isEmpty()) {
               return false;
            } else {
               GovernanceService.Assignment assignment = optional.get();
               return shopId.equals("*") ? assignment.scopes().contains("*") : scopeMatches(assignment, shopId);
            }
         } else {
            return true;
         }
      } else {
         return true;
      }
   }

   private boolean canManageMarketScope(CommandSender sender, String shopId) {
      if (sender instanceof Player player) {
         if (!player.hasPermission("cdrvephilimeconomy.admin") && !player.hasPermission("cdrvephilimeconomy.market.manage")) {
            Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
            if (!optional.isEmpty() && optional.get().role() == GovernanceRole.ROYAL_TREASURER) {
               GovernanceService.Assignment assignment = optional.get();
               return shopId.equals("*") ? assignment.scopes().contains("*") : scopeMatches(assignment, shopId);
            } else {
               return false;
            }
         } else {
            return true;
         }
      } else {
         return true;
      }
   }

   private void sendMarketHelp(CommandSender sender) {
      sender.sendMessage("§6[CVE Market beta.5-RC1] §fCommands:");
      sender.sendMessage("§f/cve market status");
      sender.sendMessage("§f/cve market list");
      sender.sendMessage("§f/cve market show <id>");
      sender.sendMessage("§f/cve market scarcity <id> <shop|*> <listing|*> <1.0-3.0> <minutes> [announcement]");
      sender.sendMessage("§f/cve market buybonus <id> <shop|*> <listing|*> <1.0-3.0> <minutes> [announcement]");
      sender.sendMessage("§f/cve market discount <id> <shop|*> <listing|*> <0.25-1.0> <minutes> [announcement]");
      sender.sendMessage("§f/cve market end <id> [reason]");
   }

   private boolean returnMarketDenied(CommandSender sender, String action) {
      sender.sendMessage("§c[CVE Market] Akses ditolak untuk " + action + ".");
      return false;
   }

   private static void sendMarket(CommandSender sender, MarketEventService.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Market] " + result.message());
   }

   private static String joinTail(String[] tokens, int start) {
      if (tokens != null && start < tokens.length) {
         StringBuilder builder = new StringBuilder();

         for (int index = start; index < tokens.length; index++) {
            if (!builder.isEmpty()) {
               builder.append(' ');
            }

            builder.append(tokens[index]);
         }

         return builder.toString();
      } else {
         return "";
      }
   }

   private void handlePricing(CommandSender sender, String[] tokens) {
      if (tokens.length < 3) {
         this.sendPricingHelp(sender);
      } else {
         String action = tokens[2].toLowerCase(Locale.ROOT);
         switch (action) {
            case "status":
               if (!this.canViewAny(sender)) {
                  this.pricingDenied(sender, "view");
                  return;
               }

               sender.sendMessage("§6[CVE Pricing] §f" + this.pricingAdmin.status());
               break;
            case "show":
               if (tokens.length < 5) {
                  sender.sendMessage("§eUsage: /cve pricing show <shop> <listing>");
                  return;
               }

               String shopId = normalize(tokens[3]);
               if (!this.canViewShop(sender, shopId)) {
                  this.pricingDenied(sender, "view " + shopId);
                  return;
               }

               this.pricingAdmin.show(shopId, tokens[4]).forEach(sender::sendMessage);
               break;
            case "stats":
               this.handleStats(sender, tokens);
               break;
            case "set":
               this.handlePolicySet(sender, tokens);
               break;
            case "global":
               this.handleGlobal(sender, tokens);
               break;
            case "stability":
               this.handleStability(sender, tokens);
               break;
            default:
               this.sendPricingHelp(sender);
         }
      }
   }

   private void handleStats(CommandSender sender, String[] tokens) {
      String shopId = tokens.length >= 4 ? normalize(tokens[3]) : "";
      String listingId = tokens.length >= 5 ? normalize(tokens[4]) : "";
      int hours = 24;
      if (tokens.length >= 6) {
         Integer parsed = parseInt(tokens[5]);
         if (parsed == null || parsed < 1 || parsed > 720) {
            sender.sendMessage("§c[CVE Pricing] hours harus 1-720.");
            return;
         }

         hours = parsed;
      }

      if (shopId.isBlank()) {
         if (!this.canViewAny(sender)) {
            this.pricingDenied(sender, "stats global");
            return;
         }
      } else if (!this.canViewShop(sender, shopId)) {
         this.pricingDenied(sender, "stats " + shopId);
         return;
      }

      try {
         MarketStatisticsService.Report report = this.marketStatistics.report(shopId, listingId, hours);
         this.marketStatistics.render(report).forEach(sender::sendMessage);
      } catch (IOException var7) {
         sender.sendMessage("§c[CVE Market] Gagal membaca audit statistics: " + var7.getMessage());
      }
   }

   private void handlePolicySet(CommandSender sender, String[] tokens) {
      if (tokens.length < 7) {
         sender.sendMessage("§eUsage: /cve pricing set <shop> <listing> <enabled|target|sensitivity|min|max> <value>");
      } else {
         String shopId = normalize(tokens[3]);
         String listingId = normalize(tokens[4]);
         String field = tokens[5].toLowerCase(Locale.ROOT);
         String value = tokens[6];
         GovernanceQuotaCommandListener.MutationAccess access = this.mutationAccess(sender, shopId);
         if (!access.allowed()) {
            this.pricingDenied(sender, "mutate " + shopId);
         } else if (!access.unrestricted() && !this.managerPolicyGuard(shopId, listingId, field, value)) {
            sender.sendMessage(
               "§c[CVE Pricing] Perubahan melewati guardrail ECONOMY_MANAGER. Gunakan Royal Treasurer atau permission cdrvephilimeconomy.pricing.manage."
            );
         } else {
            PricingAdminService.Result result = this.pricingAdmin.setListing(sender.getName(), shopId, listingId, field, value);
            send(sender, result);
         }
      }
   }

   private void handleGlobal(CommandSender sender, String[] tokens) {
      if (tokens.length < 4) {
         sender.sendMessage("§eUsage: /cve pricing global <on|off>");
      } else if (!this.canManageGlobal(sender)) {
         this.pricingDenied(sender, "global mutation");
      } else {
         Boolean enabled = PricingAdminService.parseBoolean(tokens[3]);
         if (enabled == null) {
            sender.sendMessage("§c[CVE Pricing] Nilai harus on/off atau true/false.");
         } else {
            send(sender, this.pricingAdmin.setGlobal(sender.getName(), enabled));
         }
      }
   }

   private void handleStability(CommandSender sender, String[] tokens) {
      if (tokens.length < 5) {
         sender.sendMessage("§eUsage: /cve pricing stability <quote-cooldown|min-stock-change|reversal-cooldown> <value>");
      } else if (!this.canManageGlobal(sender)) {
         this.pricingDenied(sender, "stability mutation");
      } else {
         Integer value = parseInt(tokens[4]);
         if (value == null) {
            sender.sendMessage("§c[CVE Pricing] Nilai stability harus integer.");
         } else {
            send(sender, this.pricingAdmin.setStability(sender.getName(), tokens[3], value));
         }
      }
   }

   private boolean managerPolicyGuard(String shopId, String listingId, String rawField, String rawValue) {
      String normalizedField = rawField.toLowerCase(Locale.ROOT);

      String field = switch (normalizedField) {
         case "enabled", "enable" -> "enabled";
         case "target", "target-stock-ratio" -> "target-stock-ratio";
         case "sensitivity", "sens" -> "sensitivity";
         case "min", "min-multiplier" -> "min-multiplier";
         case "max", "max-multiplier" -> "max-multiplier";
         default -> null;
      };
      if (field == null) {
         return false;
      } else if (field.equals("enabled")) {
         return PricingAdminService.parseBoolean(rawValue) != null;
      } else {
         Double target = PricingAdminService.parseFinite(rawValue);
         if (target == null) {
            return false;
         } else {
            File file = new File(this.plugin.getDataFolder(), "pricing.yml");
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            String path = "shops." + shopId + "." + listingId + "." + field;

            double fallback = switch (field) {
               case "target-stock-ratio", "sensitivity" -> 0.5;
               case "min-multiplier" -> 0.75;
               case "max-multiplier" -> 1.5;
               default -> 0.0;
            };
            double before = yaml.getDouble(path, fallback);
            if (!Double.isFinite(before)) {
               return false;
            } else {
               return switch (field) {
                  case "target-stock-ratio" -> target >= 0.2 && target <= 0.8 && Math.abs(target - before) <= 0.10000010000000001;
                  case "sensitivity" -> target >= 0.0 && target <= 1.5 && Math.abs(target - before) <= 0.2500001;
                  case "min-multiplier" -> target >= 0.5 && target <= 1.0 && Math.abs(target - before) <= 0.2500001;
                  case "max-multiplier" -> target >= 1.0 && target <= 2.0 && Math.abs(target - before) <= 0.2500001;
                  default -> false;
               };
            }
         }
      }
   }

   private GovernanceQuotaCommandListener.MutationAccess mutationAccess(CommandSender sender, String shopId) {
      if (sender instanceof Player player) {
         if (!player.hasPermission("cdrvephilimeconomy.admin") && !player.hasPermission("cdrvephilimeconomy.pricing.manage")) {
            Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
            if (optional.isEmpty()) {
               return GovernanceQuotaCommandListener.MutationAccess.deny();
            } else {
               GovernanceService.Assignment assignment = optional.get();
               if (!scopeMatches(assignment, shopId)) {
                  return GovernanceQuotaCommandListener.MutationAccess.deny();
               } else if (assignment.role() == GovernanceRole.ROYAL_TREASURER) {
                  return GovernanceQuotaCommandListener.MutationAccess.full();
               } else {
                  return assignment.role() == GovernanceRole.ECONOMY_MANAGER
                     ? GovernanceQuotaCommandListener.MutationAccess.manager()
                     : GovernanceQuotaCommandListener.MutationAccess.deny();
               }
            }
         } else {
            return GovernanceQuotaCommandListener.MutationAccess.full();
         }
      } else {
         return GovernanceQuotaCommandListener.MutationAccess.full();
      }
   }

   private boolean canManageGlobal(CommandSender sender) {
      if (!(sender instanceof Player player)) {
         return true;
      } else if (!player.hasPermission("cdrvephilimeconomy.admin") && !player.hasPermission("cdrvephilimeconomy.pricing.manage")) {
         Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
         return optional.isPresent() && optional.get().role() == GovernanceRole.ROYAL_TREASURER && optional.get().scopes().contains("*");
      } else {
         return true;
      }
   }

   private boolean canViewAny(CommandSender sender) {
      if (!(sender instanceof Player player)) {
         return true;
      } else if (!player.hasPermission("cdrvephilimeconomy.admin")
         && !player.hasPermission("cdrvephilimeconomy.pricing.view")
         && !player.hasPermission("cdrvephilimeconomy.pricing.manage")) {
         Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
         return optional.isPresent() && optional.get().scopes().contains("*");
      } else {
         return true;
      }
   }

   private boolean canViewShop(CommandSender sender, String shopId) {
      if (!(sender instanceof Player player)) {
         return true;
      } else if (!player.hasPermission("cdrvephilimeconomy.admin")
         && !player.hasPermission("cdrvephilimeconomy.pricing.view")
         && !player.hasPermission("cdrvephilimeconomy.pricing.manage")) {
         Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
         return optional.isPresent() && scopeMatches(optional.get(), shopId);
      } else {
         return true;
      }
   }

   private void sendPricingHelp(CommandSender sender) {
      sender.sendMessage("§6[CVE Pricing RC3] §fCommands:");
      sender.sendMessage("§f/cve pricing status");
      sender.sendMessage("§f/cve pricing show <shop> <listing>");
      sender.sendMessage("§f/cve pricing stats [shop] [listing] [hours]");
      sender.sendMessage("§f/cve pricing set <shop> <listing> <enabled|target|sensitivity|min|max> <value>");
      sender.sendMessage("§f/cve pricing global <on|off>");
      sender.sendMessage("§f/cve pricing stability <quote-cooldown|min-stock-change|reversal-cooldown> <value>");
   }

   private void pricingDenied(CommandSender sender, String action) {
      sender.sendMessage("§c[CVE Pricing] Akses ditolak untuk " + action + ".");
   }

   private static void send(CommandSender sender, PricingAdminService.Result result) {
      sender.sendMessage((result.success() ? "§a" : "§c") + "[CVE Pricing] " + result.message());
   }

   private void guardPrice(PlayerCommandPreprocessEvent event, String[] tokens) {
      Player player = event.getPlayer();
      if (!player.hasPermission("cdrvephilimeconomy.shop.price") && tokens.length >= 7) {
         Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
         if (!optional.isEmpty()) {
            GovernanceService.Assignment assignment = optional.get();
            if (assignment.role() != GovernanceRole.ROYAL_TREASURER && assignment.role().allows(GovernanceCapability.PRICE)) {
               String shopId = normalize(tokens[3]);
               String listingId = normalize(tokens[4]);
               if (scopeMatches(assignment, shopId)) {
                  boolean buy;
                  if (tokens[5].equalsIgnoreCase("buy")) {
                     buy = true;
                  } else {
                     if (!tokens[5].equalsIgnoreCase("sell")) {
                        return;
                     }

                     buy = false;
                  }

                  Double target = parseDouble(tokens[6]);
                  if (target != null && !(target < 0.0)) {
                     Optional<Shop> shop = this.plugin.findRuntimeShop(shopId);
                     ShopListing listing = shop.<ShopListing>map(value -> value.listings().get(listingId)).orElse(null);
                     if (listing != null) {
                        double before = buy ? listing.buyPrice() : listing.sellPrice();
                        if (Double.compare(before, target) != 0) {
                           if (!(before <= 0.0)) {
                              double percent = Math.abs(target - before) / before * 100.0;
                              double directLimit = assignment.role() == GovernanceRole.ECONOMY_STAFF
                                 ? this.plugin.getConfig().getDouble("governance.limits.economy-staff.max-price-change-percent", 20.0)
                                 : this.plugin.getConfig().getDouble("governance.limits.economy-manager.max-price-change-percent", 50.0);
                              directLimit = Double.isFinite(directLimit) ? Math.max(0.0, directLimit) : 0.0;
                              if (!(percent > directLimit + 1.0E-7)) {
                                 GovernanceQuotaLedger.Decision decision = this.quota
                                    .reserve(
                                       assignment,
                                       GovernanceQuotaLedger.UsageKind.PRICE_PERCENT,
                                       percent,
                                       shopId,
                                       listingId,
                                       (buy ? "buy" : "sell") + ": " + before + " -> " + target
                                    );
                                 if (!decision.allowed()) {
                                    event.setCancelled(true);
                                    player.sendMessage("§c[CVE Governance] " + decision.message());
                                 }
                              }
                           }
                        }
                     }
                  }
               }
            }
         }
      }
   }

   private void guardStock(PlayerCommandPreprocessEvent event, String[] tokens) {
      Player player = event.getPlayer();
      if (!player.hasPermission("cdrvephilimeconomy.shop.stock") && tokens.length >= 7) {
         Optional<GovernanceService.Assignment> optional = this.governance.assignmentFor(player.getUniqueId());
         if (!optional.isEmpty()) {
            GovernanceService.Assignment assignment = optional.get();
            if (assignment.role() != GovernanceRole.ROYAL_TREASURER && assignment.role().allows(GovernanceCapability.STOCK_RUNTIME)) {
               String shopId = normalize(tokens[3]);
               String listingId = normalize(tokens[4]);
               if (scopeMatches(assignment, shopId)) {
                  ShopAdminService.StockOperation operation;
                  try {
                     operation = ShopAdminService.StockOperation.valueOf(tokens[5].toUpperCase(Locale.ROOT));
                  } catch (IllegalArgumentException var15) {
                     return;
                  }

                  Integer amount = parseInt(tokens[6]);
                  if (amount != null && amount > 0) {
                     if (operation != ShopAdminService.StockOperation.SET) {
                        long directLimit = assignment.role() == GovernanceRole.ECONOMY_STAFF
                           ? this.plugin.getConfig().getLong("governance.limits.economy-staff.max-runtime-stock-delta", 128L)
                           : this.plugin.getConfig().getLong("governance.limits.economy-manager.max-runtime-stock-delta", 1024L);
                        directLimit = Math.max(0L, directLimit);
                        if (amount.intValue() <= directLimit) {
                           Optional<Shop> shop = this.plugin.findRuntimeShop(shopId);
                           ShopListing listing = shop.<ShopListing>map(value -> value.listings().get(listingId)).orElse(null);
                           if (listing != null) {
                              GovernanceQuotaLedger.Decision decision = this.quota
                                 .reserve(
                                    assignment,
                                    GovernanceQuotaLedger.UsageKind.STOCK_DELTA,
                                    amount.doubleValue(),
                                    shopId,
                                    listingId,
                                    operation.name() + " " + amount
                                 );
                              if (!decision.allowed()) {
                                 event.setCancelled(true);
                                 player.sendMessage("§c[CVE Governance] " + decision.message());
                              }
                           }
                        }
                     }
                  }
               }
            }
         }
      }
   }

   private static boolean isCveRoot(String raw) {
      String root = raw.startsWith("/") ? raw.substring(1) : raw;
      root = root.toLowerCase(Locale.ROOT);
      int namespace = root.indexOf(58);
      if (namespace >= 0 && namespace + 1 < root.length()) {
         root = root.substring(namespace + 1);
      }

      return root.equals("cve") || root.equals("veconomy");
   }

   private static boolean scopeMatches(GovernanceService.Assignment assignment, String shopId) {
      return assignment.scopes().contains("*") || assignment.scopes().contains(shopId);
   }

   private static String normalize(String value) {
      return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
   }

   private static Integer parseInt(String value) {
      try {
         return Integer.parseInt(value);
      } catch (NumberFormatException var2) {
         return null;
      }
   }

   private static Double parseDouble(String value) {
      try {
         double parsed = Double.parseDouble(value);
         return Double.isFinite(parsed) ? parsed : null;
      } catch (NumberFormatException var3) {
         return null;
      }
   }

   private record MutationAccess(boolean allowed, boolean unrestricted) {
      private static GovernanceQuotaCommandListener.MutationAccess full() {
         return new GovernanceQuotaCommandListener.MutationAccess(true, true);
      }

      private static GovernanceQuotaCommandListener.MutationAccess manager() {
         return new GovernanceQuotaCommandListener.MutationAccess(true, false);
      }

      private static GovernanceQuotaCommandListener.MutationAccess deny() {
         return new GovernanceQuotaCommandListener.MutationAccess(false, false);
      }
   }
}
