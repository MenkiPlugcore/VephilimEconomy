package id.vephilim.economy.gui;

import id.vephilim.economy.economy.EconomyBridge;
import id.vephilim.economy.pricing.DynamicPricingService;
import id.vephilim.economy.shop.Shop;
import id.vephilim.economy.shop.ShopListing;
import id.vephilim.economy.shop.ShopRegistry;
import id.vephilim.economy.transaction.TransactionFailure;
import id.vephilim.economy.transaction.TransactionResult;
import id.vephilim.economy.transaction.TransactionService;
import id.vephilim.economy.transaction.TransactionType;
import java.util.Locale;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopGuiListener implements Listener {
   private final JavaPlugin plugin;
   private final ShopRegistry registry;
   private final ShopGuiService gui;
   private final TransactionService transactions;
   private final EconomyBridge economy;
   private final MiniMessage miniMessage = MiniMessage.miniMessage();
   private final int bulkAmount;
   private final double maxNpcDistanceSquared;

   public ShopGuiListener(
      JavaPlugin plugin,
      ShopRegistry registry,
      ShopGuiService gui,
      TransactionService transactions,
      EconomyBridge economy,
      int bulkAmount,
      double maxNpcDistance
   ) {
      this.plugin = plugin;
      this.registry = registry;
      this.gui = gui;
      this.transactions = transactions;
      this.economy = economy;
      this.bulkAmount = Math.max(1, bulkAmount);
      double normalizedDistance = Math.max(1.0, Math.min(32.0, maxNpcDistance));
      this.maxNpcDistanceSquared = normalizedDistance * normalizedDistance;
   }

   @EventHandler
   public void onClick(InventoryClickEvent event) {
      Inventory top = event.getView().getTopInventory();
      if (top.getHolder() instanceof ShopInventoryHolder holder) {
         event.setCancelled(true);
         if (event.getWhoClicked() instanceof Player player) {
            if (event.getClickedInventory() != top) {
               holder.state().cancelConfirmation();
               return;
            }
            if (event.getClickedInventory() != null && event.getClickedInventory() == top) {
               Shop shop = this.registry.findById(holder.shopId()).orElse(null);
               if (!holder.state().isViewer(player.getUniqueId()) || holder.state().refreshPending()) return;
               if (shop == null || !shop.enabled()) {
                  this.closeIfCurrent(player, holder);
               } else if (!holder.state().matches(shop)) {
                  this.sendConfigured(player, "messages.price-changed", "<yellow>Toko telah diperbarui. Buka kembali menu pedagang.</yellow>");
                  this.closeIfCurrent(player, holder);
               } else if (!this.isNearBoundNpc(player, shop)) {
                  this.closeIfCurrent(player, holder);
                  this.sendConfigured(player, "messages.too-far", "<red>Kamu terlalu jauh dari pedagang.</red>");
               } else {
                  ShopListing listing = shop.listingBySlot(event.getRawSlot());
                  if (listing == null) holder.state().cancelConfirmation();
                  if (listing != null) {
                     ClickType click = event.getClick();
                     TransactionType type;
                     int amount;
                     if (click == ClickType.LEFT) {
                        type = TransactionType.BUY;
                        amount = 1;
                     } else if (click == ClickType.SHIFT_LEFT) {
                        type = TransactionType.BUY;
                        amount = this.bulkAmount;
                     } else if (click == ClickType.RIGHT) {
                        type = TransactionType.SELL;
                        amount = 1;
                     } else {
                        if (click != ClickType.SHIFT_RIGHT) {
                           holder.state().cancelConfirmation();
                           return;
                        }

                        type = TransactionType.SELL;
                        amount = this.bulkAmount;
                     }

                     ItemStack clicked = event.getCurrentItem();
                     double displayedPrice = this.gui.displayedPrice(clicked, type);
                     if (!Double.isFinite(displayedPrice)) {
                        this.sendConfigured(player, "messages.price-changed", "<yellow>Harga pasar perlu diperbarui. Silakan klik lagi.</yellow>");
                        this.refreshOrClose(player, holder);
                     } else {
                        DynamicPricingService.ChurnDecision churn = this.gui.checkMarketChurn(player, shop, listing, type);
                        if (!churn.allowed()) {
                           holder.state().cancelConfirmation();
                           long seconds = Math.max(1L, (churn.remainingMillis() + 999L) / 1000L);
                           String message = this.plugin
                              .getConfig()
                              .getString("messages.market-churn", "<yellow>Tunggu {seconds} detik sebelum membalik arah transaksi pada komoditas ini.</yellow>")
                              .replace("{seconds}", Long.toString(seconds));
                           this.sendRaw(player, message);
                        } else {
                           if (!this.confirmTrade(player, holder, listing, type, amount, displayedPrice)) return;
                           TransactionResult result = this.transactions.execute(player, shop, listing, type, amount, displayedPrice);
                           this.sendResult(player, listing, type, result);
                           if (result.failure() == TransactionFailure.SAFETY_STOP) {
                              this.closeIfCurrent(player, holder);
                           } else {
                              if (result.success()) {
                                 this.gui.recordSuccessfulMarketTransaction(player, shop, listing, type);
                              }

                              if (result.success() || result.failure() == TransactionFailure.PRICE_CHANGED) {
                                 this.refreshOrClose(player, holder);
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

   @EventHandler
   public void onDrag(InventoryDragEvent event) {
      Inventory top = event.getView().getTopInventory();
      if (top.getHolder() instanceof ShopInventoryHolder holder) {
         event.setCancelled(true);
         holder.state().cancelConfirmation();
      }
   }

   private boolean confirmTrade(Player player, ShopInventoryHolder holder, ShopListing listing, TransactionType type, int amount, double displayedPrice) {
      double threshold = this.plugin.getConfig().getDouble("shop-confirmation.minimum-total", 10000.0);
      if (!Double.isFinite(threshold) || threshold < 0.0) threshold = 10000.0;
      double total = displayedPrice * amount;
      boolean allowedMode = type == TransactionType.BUY ? listing.mode().canBuy() : listing.mode().canSell();
      if (!allowedMode || !Double.isFinite(total) || total <= 0.0 || threshold == 0.0 || total < threshold) {
         holder.state().cancelConfirmation();
         return true; // Existing transaction service remains authoritative for all validation.
      }
      String key = listing.id() + ":" + type.name() + ":" + amount + ":" + Double.toHexString(displayedPrice);
      if (holder.state().confirm(key, System.nanoTime())) return true;
      String message = this.plugin.getConfig().getString("messages.confirm-large-trade",
         "<yellow>Konfirmasi {action} {amount}x {item} — total <gold>{total}</gold>. Tunggu sebentar, lalu ulangi klik yang sama dalam 5 detik.</yellow>")
         .replace("{action}", type == TransactionType.BUY ? "beli" : "jual")
         .replace("{amount}", Integer.toString(amount))
         .replace("{item}", prettyName(listing.material()))
         .replace("{total}", escapeMini(this.economy.format(total)));
      this.sendRaw(player, message);
      return false;
   }

   private void closeIfCurrent(Player player, ShopInventoryHolder holder) {
      if (!holder.state().beginRefresh()) return;
      this.plugin.getServer().getScheduler().runTask(this.plugin, () -> {
         if (this.isCurrentView(player, holder)) player.closeInventory();
      });
   }

   private boolean isCurrentView(Player player, ShopInventoryHolder holder) {
      return player.isOnline() && holder.state().isViewer(player.getUniqueId())
         && player.getOpenInventory().getTopInventory().getHolder() == holder;
   }

   private void refreshOrClose(Player player, ShopInventoryHolder holder) {
      if (!holder.state().beginRefresh()) return;
      this.plugin.getServer().getScheduler().runTask(this.plugin, () -> {
         if (!this.isCurrentView(player, holder)) return;
         Shop current = this.registry.findById(holder.shopId()).orElse(null);
         if (current != null && current.enabled() && holder.state().matches(current) && this.isNearBoundNpc(player, current)) {
            this.gui.open(player, current);
         } else {
            player.closeInventory();
         }
      });
   }

   private boolean isNearBoundNpc(Player player, Shop shop) {
      if (shop.npcId() < 0) {
         return false;
      } else {
         NPC npc = CitizensAPI.getNPCRegistry().getById(shop.npcId());
         if (npc != null && npc.isSpawned() && npc.getEntity() != null) {
            Location npcLocation = npc.getEntity().getLocation();
            Location playerLocation = player.getLocation();
            return npcLocation.getWorld() != null && playerLocation.getWorld() != null && npcLocation.getWorld().equals(playerLocation.getWorld())
               ? npcLocation.distanceSquared(playerLocation) <= this.maxNpcDistanceSquared
               : false;
         } else {
            return false;
         }
      }
   }

   private void sendResult(Player player, ShopListing listing, TransactionType type, TransactionResult result) {
      String message;
      if (result.success()) {
         String key = type == TransactionType.BUY ? "messages.buy-success" : "messages.sell-success";
         message = this.plugin
            .getConfig()
            .getString(key, "<green>Transaksi berhasil.</green>")
            .replace("{amount}", Integer.toString(result.amount()))
            .replace("{item}", prettyName(listing.material()))
            .replace("{total}", escapeMini(this.economy.format(result.total())));
      } else {
         message = this.plugin.getConfig().getString(messagePath(result.failure()), "<red>Transaksi tidak dapat dilakukan.</red>");
      }

      this.sendRaw(player, message);
   }

   private void sendConfigured(Player player, String path, String fallback) {
      this.sendRaw(player, this.plugin.getConfig().getString(path, fallback));
   }

   private void sendRaw(Player player, String message) {
      String prefix = this.plugin.getConfig().getString("messages.prefix", "");
      player.sendMessage(this.miniMessage.deserialize(prefix + message));
   }

   private static String messagePath(TransactionFailure failure) {
      return switch (failure) {
         case INSUFFICIENT_MONEY -> "messages.insufficient-money";
         case INSUFFICIENT_STOCK -> "messages.insufficient-stock";
         case INSUFFICIENT_ITEMS -> "messages.insufficient-items";
         case INVENTORY_FULL -> "messages.inventory-full";
         case MAX_STOCK -> "messages.max-stock";
         case BUSY -> "messages.busy";
         case PRICE_CHANGED -> "messages.price-changed";
         case NOT_ALLOWED -> "messages.not-allowed";
         case SAFETY_STOP -> "messages.safety-stop";
         case INTERNAL_ERROR, NONE -> "messages.internal-error";
      };
   }

   private static String prettyName(Material material) {
      String[] words = material.name().toLowerCase(Locale.ROOT).split("_");
      StringBuilder builder = new StringBuilder();

      for (String word : words) {
         if (!builder.isEmpty()) {
            builder.append(' ');
         }

         builder.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
      }

      return builder.toString();
   }

   private static String escapeMini(String value) {
      return value.replace("<", "\\<").replace(">", "\\>");
   }
}
