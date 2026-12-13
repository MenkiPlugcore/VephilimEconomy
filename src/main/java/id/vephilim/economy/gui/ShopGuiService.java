package id.vephilim.economy.gui;

import id.vephilim.economy.discount.PlayerDiscountService;
import id.vephilim.economy.economy.EconomyBridge;
import id.vephilim.economy.pricing.DynamicPricingService;
import id.vephilim.economy.shop.Shop;
import id.vephilim.economy.shop.ShopListing;
import id.vephilim.economy.storage.StockRepository;
import id.vephilim.economy.transaction.TransactionType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopGuiService {
   private final StockRepository stocks;
   private final EconomyBridge economy;
   private final DynamicPricingService pricing;
   private final MiniMessage miniMessage = MiniMessage.miniMessage();
   private final int bulkAmount;
   private final NamespacedKey buyQuoteKey;
   private final NamespacedKey sellQuoteKey;

   public ShopGuiService(JavaPlugin plugin, StockRepository stocks, EconomyBridge economy, DynamicPricingService pricing, int bulkAmount) {
      this.stocks = stocks;
      this.economy = economy;
      this.pricing = pricing;
      this.bulkAmount = Math.max(1, bulkAmount);
      this.buyQuoteKey = new NamespacedKey(plugin, "buy_quote");
      this.sellQuoteKey = new NamespacedKey(plugin, "sell_quote");
   }

   public void open(Player player, Shop shop) {
      ShopInventoryHolder holder = new ShopInventoryHolder(shop, player.getUniqueId());
      Component title = this.miniMessage.deserialize(shop.displayName());
      Inventory inventory = Bukkit.createInventory(holder, shop.size(), title);
      holder.attach(inventory);

      String balance = shop.listings().isEmpty() ? "" : escapeMini(this.economy.format(this.economy.balance(player)));
      for (ShopListing listing : shop.listings().values()) {
         inventory.setItem(listing.slot(), this.render(player, shop, listing, balance));
      }

      player.openInventory(inventory);
   }

   public double displayedPrice(ItemStack stack, TransactionType type) {
      if (stack != null && !stack.getType().isAir() && stack.hasItemMeta()) {
         NamespacedKey key = type == TransactionType.BUY ? this.buyQuoteKey : this.sellQuoteKey;
         Double value = (Double)stack.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.DOUBLE);
         return value == null ? Double.NaN : value;
      } else {
         return Double.NaN;
      }
   }

   public DynamicPricingService.ChurnDecision checkMarketChurn(Player player, Shop shop, ShopListing listing, TransactionType type) {
      return this.pricing == null
         ? new DynamicPricingService.ChurnDecision(true, 0L, "OK")
         : this.pricing.checkChurn(player.getUniqueId(), shop, listing, type);
   }

   public void recordSuccessfulMarketTransaction(Player player, Shop shop, ShopListing listing, TransactionType type) {
      if (this.pricing != null) {
         this.pricing.recordSuccessfulTransaction(player.getUniqueId(), shop, listing, type);
      }
   }

   private ItemStack render(Player player, Shop shop, ShopListing listing, String balance) {
      ItemStack stack = new ItemStack(listing.material());
      ItemMeta meta = stack.getItemMeta();
      meta.displayName(this.miniMessage.deserialize("<white><bold>" + escapeMini(prettyName(listing.material().name())) + "</bold></white>"));
      List<Component> lore = new ArrayList<>();
      int stock = this.stocks.getStock(shop.id(), listing.id());
      DynamicPricingService.PriceQuote buyQuote = this.pricing == null || !listing.mode().canBuy() ? null : this.pricing.quote(shop, listing, stock, TransactionType.BUY);
      DynamicPricingService.PriceQuote sellQuote = this.pricing == null || !listing.mode().canSell() ? null : this.pricing.quote(shop, listing, stock, TransactionType.SELL);
      double marketBuyPrice = buyQuote == null ? listing.buyPrice() : buyQuote.effectivePrice();
      double personalDiscount = PlayerDiscountService.currentPercent(player.getUniqueId(), shop.id());
      double buyPrice = PlayerDiscountService.applyCurrentBuyDiscount(player.getUniqueId(), shop.id(), marketBuyPrice);
      double sellPrice = sellQuote == null ? listing.sellPrice() : sellQuote.effectivePrice();
      meta.getPersistentDataContainer().set(this.buyQuoteKey, PersistentDataType.DOUBLE, buyPrice);
      meta.getPersistentDataContainer().set(this.sellQuoteKey, PersistentDataType.DOUBLE, sellPrice);
      lore.add(this.miniMessage.deserialize("<gray>Stok pedagang: <white>" + stock + "</white>/<white>" + listing.maxStock() + "</white></gray>"));
      lore.add(this.miniMessage.deserialize("<gray>Saldo kamu: <gold>"  + balance + "</gold></gray>"));
      DynamicPricingService.PriceQuote marketQuote = listing.mode().canBuy() ? buyQuote : sellQuote;
      if (marketQuote != null && marketQuote.dynamic()) {
         long percent = Math.round((marketQuote.multiplier() - 1.0) * 100.0);
         String sign = percent > 0L ? "+" : "";
         lore.add(
            this.miniMessage
               .deserialize(
                  "<gray>Pasar dinamis: <yellow>"
                     + sign
                     + percent
                     + "%</yellow> <dark_gray>(sampel stok "
                     + Math.round(marketQuote.stockRatio() * 100.0)
                     + "%)</dark_gray></gray>"
               )
         );
      }

      if (listing.mode().canBuy() && personalDiscount > 0.0) {
         lore.add(this.miniMessage.deserialize("<gray>Diskon pribadi: <green>-" + formatPercent(personalDiscount) + "%</green></gray>"));
         lore.add(this.miniMessage.deserialize("<gray>Harga sebelum diskon: <white>" + escapeMini(this.economy.format(marketBuyPrice)) + "</white></gray>"));
      }

      lore.add(Component.empty());
      if (listing.mode().canBuy()) {
         String label;
         if (personalDiscount > 0.0) {
            label = "Harga beli kamu";
         } else {
            label = buyQuote != null && buyQuote.dynamic() ? "Harga beli dinamis" : "Harga beli";
         }

         lore.add(this.miniMessage.deserialize("<green>" + label + ": <gold>" + escapeMini(this.economy.format(buyPrice)) + "</gold></green>"));
         if (stock <= 0) {
            lore.add(this.miniMessage.deserialize("<red><bold>STOK HABIS</bold></red>"));
         } else {
            lore.add(this.miniMessage.deserialize("<dark_gray>Kiri: beli 1 • Shift+kiri: beli " + this.bulkAmount + "</dark_gray>"));
            this.addBulkTotal(lore, "Total beli", buyPrice);
         }
      }

      if (listing.mode().canSell()) {
         if (listing.mode().canBuy()) {
            lore.add(Component.empty());
         }

         String labelx = sellQuote != null && sellQuote.dynamic() ? "Harga jual dinamis" : "Harga jual";
         lore.add(this.miniMessage.deserialize("<aqua>" + labelx + ": <gold>" + escapeMini(this.economy.format(sellPrice)) + "</gold></aqua>"));
         if (stock >= listing.maxStock()) {
            lore.add(this.miniMessage.deserialize("<yellow><bold>STOK PEDAGANG PENUH</bold></yellow>"));
         } else {
            lore.add(this.miniMessage.deserialize("<dark_gray>Kanan: jual 1 • Shift+kanan: jual " + this.bulkAmount + "</dark_gray>"));
            this.addBulkTotal(lore, "Total jual", sellPrice);
         }
      }

      meta.lore(lore);
      stack.setItemMeta(meta);
      return stack;
   }

   private void addBulkTotal(List<Component> lore, String label, double unitPrice) {
      double total = unitPrice * this.bulkAmount;
      if (this.bulkAmount > 1 && Double.isFinite(total) && total > 0.0) {
         lore.add(this.miniMessage.deserialize("<gray>" + label + " x" + this.bulkAmount + ": <gold>" + escapeMini(this.economy.format(total)) + "</gold></gray>"));
      }
   }

   private static String prettyName(String raw) {
      String[] words = raw.toLowerCase(Locale.ROOT).split("_");
      StringBuilder builder = new StringBuilder();

      for (String word : words) {
         if (!word.isBlank()) {
            if (!builder.isEmpty()) {
               builder.append(' ');
            }

            builder.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
         }
      }

      return builder.toString();
   }

   private static String formatPercent(double value) {
      return Math.rint(value) == value ? Long.toString(Math.round(value)) : Double.toString(value);
   }

   private static String escapeMini(String value) {
      return value.replace("<", "\\<").replace(">", "\\>");
   }
}
