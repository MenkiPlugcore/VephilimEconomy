package id.vephilim.economy.admin;

import id.vephilim.economy.VephilimEconomy;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class RoyalAdminPanel implements Listener {
   private static final String ADMIN = "cdrvephilimeconomy.admin";
   private final VephilimEconomy plugin;
   private final Map<UUID, RoyalAdminPanel.Pending> pending = new ConcurrentHashMap<>();
   private final Map<UUID, Long> generations = new HashMap<>();
   private long generationSequence;

   private RoyalAdminPanel(VephilimEconomy var1) {
      this.plugin = var1;
   }

   public static void install(VephilimEconomy var0) {
      Bukkit.getPluginManager().registerEvents(new RoyalAdminPanel(var0), var0);
      var0.getLogger().info("Royal Economy Control Panel ready: /cve admin");
   }

   private boolean allowed(Player var1) {
      return var1.isOnline() && var1.hasPermission("cdrvephilimeconomy.admin");
   }

   private long bump(Player var1) {
      long next = ++this.generationSequence;
      this.generations.put(var1.getUniqueId(), next);
      return next;
   }

   @EventHandler(
      priority = EventPriority.LOWEST
   )
   public void cancelInputOnCommand(PlayerCommandPreprocessEvent var1) {
      if (this.pending.remove(var1.getPlayer().getUniqueId()) != null || this.generations.containsKey(var1.getPlayer().getUniqueId())) {
         this.bump(var1.getPlayer());
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void command(PlayerCommandPreprocessEvent var1) {
      String var2 = var1.getMessage().trim().toLowerCase(Locale.ROOT);
      if (Set.of("/cve", "/cve admin", "/veconomy", "/veconomy admin", "/cdrvephilimeconomy:cve", "/cdrvephilimeconomy:cve admin", "/vephilimeconomy:veconomy", "/vephilimeconomy:veconomy admin", "/vephilimeconomy:cve", "/vephilimeconomy:cve admin").contains(var2)) {
         if (this.allowed(var1.getPlayer())) {
            var1.setCancelled(true);
            this.pending.remove(var1.getPlayer().getUniqueId());
            this.bump(var1.getPlayer());
            this.show(var1.getPlayer(), "home");
         }
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void click(InventoryClickEvent var1) {
      if (var1.getView().getTopInventory().getHolder() instanceof RoyalAdminPanel.Menu var2) {
         var1.setCancelled(true);
         if (var1.getWhoClicked() instanceof Player var7 && var2.owner.equals(var7.getUniqueId()) && this.allowed(var7)) {
            if (var1.getRawSlot() >= 0 && var1.getRawSlot() < 54 && (var1.isLeftClick() || var1.isRightClick())) {
               Consumer<Player> var8 = var2.actions.get(var1.getRawSlot());
               if (var8 != null) {
                  long var5 = this.bump(var7);
                  Bukkit.getScheduler()
                     .runTask(
                        this.plugin,
                        () -> {
                           if (this.allowed(var7)
                              && this.generations.getOrDefault(var7.getUniqueId(), 0L) == var5
                              && var7.getOpenInventory().getTopInventory().getHolder() == var2) {
                              var8.accept(var7);
                           }
                        }
                     );
               }
            }
         }
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void drag(InventoryDragEvent var1) {
      if (var1.getView().getTopInventory().getHolder() instanceof RoyalAdminPanel.Menu) {
         var1.setCancelled(true);
      }
   }

   @EventHandler
   public void quit(PlayerQuitEvent var1) {
      this.pending.remove(var1.getPlayer().getUniqueId());
      this.generations.remove(var1.getPlayer().getUniqueId());
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void chat(AsyncPlayerChatEvent var1) {
      Player var2 = var1.getPlayer();
      RoyalAdminPanel.Pending var3 = this.pending.remove(var2.getUniqueId());
      if (var3 != null) {
         var1.setCancelled(true);
         String var4 = var1.getMessage().trim();
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            if (this.allowed(var2) && this.generations.getOrDefault(var2.getUniqueId(), 0L) == var3.generation()) {
               if (System.nanoTime() <= var3.expires() && !var4.equalsIgnoreCase("batal")) {
                  this.accept(var2, var3.form(), var4);
               } else {
                  var2.sendMessage("§eInput dibatalkan atau kedaluwarsa.");
                  this.show(var2, var3.form().back());
               }
            }
         });
      }
   }

   private RoyalAdminPanel.Menu menu(Player var1, String var2) {
      RoyalAdminPanel.Menu var3 = new RoyalAdminPanel.Menu(var1);
      var3.inventory = Bukkit.createInventory(var3, 54, net.kyori.adventure.text.Component.text("Vephilim | " + var2, net.kyori.adventure.text.format.NamedTextColor.DARK_PURPLE));
      return var3;
   }

   private ItemStack item(String var1, String var2, String... var3) {
      Material var4 = Material.matchMaterial(var1);
      if (var4 == null || !var4.isItem() || var4.isAir()) {
         var4 = Material.PAPER;
      }

      ItemStack var5 = new ItemStack(var4);
      ItemMeta var6 = var5.getItemMeta();
      if (var6 != null) {
         var6.setDisplayName("§6" + var2);
         var6.setLore(Arrays.stream(var3).map(var0 -> "§7" + var0).toList());
         var5.setItemMeta(var6);
      }

      return var5;
   }

   private void button(RoyalAdminPanel.Menu var1, int var2, String var3, String var4, Consumer<Player> var5, String... var6) {
      var1.inventory.setItem(var2, this.item(var3, var4, var6));
      var1.actions.put(var2, var5);
   }

   private void open(Player var1, RoyalAdminPanel.Menu var2) {
      if (this.allowed(var1)) {
         var1.openInventory(var2.inventory);
      }
   }

   private void footer(RoyalAdminPanel.Menu var1, String var2) {
      this.button(var1, 45, "ARROW", "Kembali", var2x -> this.show(var2x, var2));
      this.button(var1, 53, "BARRIER", "Tutup", HumanEntity::closeInventory);
   }

   private void nav(RoyalAdminPanel.Menu var1, int var2, String var3, String var4, String var5) {
      this.button(var1, var2, var3, var4, var2x -> this.show(var2x, var5), "Klik untuk membuka menu");
   }

   private void run(Player var1, String var2, String back) {
      if (this.allowed(var1)) {
         this.pending.remove(var1.getUniqueId());
         var1.closeInventory();
         PlayerCommandPreprocessEvent var3 = new PlayerCommandPreprocessEvent(var1, "/" + var2);
         Bukkit.getPluginManager().callEvent(var3);
         if (!var3.isCancelled() && var3.getMessage().startsWith("/")) {
            Bukkit.dispatchCommand(var1, var3.getMessage().substring(1));
         }

         // The editor or another command may open its own inventory; never replace it.
         if (this.allowed(var1) && var1.getOpenInventory().getTopInventory().getType() == org.bukkit.event.inventory.InventoryType.CRAFTING) {
            this.show(var1, back);
         }
      }
   }

   private void cmd(RoyalAdminPanel.Menu var1, int var2, String var3, String var4, String var5) {
      this.button(var1, var2, var3, var4, var2x -> this.run(var2x, var5, var1.section), "Hasil ditampilkan di chat");
   }

   private RoyalAdminPanel.Field f(String var1, String var2) {
      return new RoyalAdminPanel.Field(var1, var2);
   }

   private void form(RoyalAdminPanel.Menu var1, int var2, String var3, String var4, String var5, String var6, boolean var7, RoyalAdminPanel.Field... var8) {
      this.button(
         var1, var2, var3, var4, var6x -> this.step(var6x, new RoyalAdminPanel.Form(var4, var5, List.of(var8), List.of(), var6, var7)), "Klik untuk mengatur"
      );
   }

   private void show(Player var1, String var2) {
      if (this.allowed(var1)) {
         this.pending.remove(var1.getUniqueId());

         RoyalAdminPanel.Menu var3 = this.menu(var1, switch (var2) {
            case "home" -> "Ekonomi";
            case "trade" -> "Perdagangan";
            case "staff" -> "Staff";
            case "system" -> "Sistem";
            case "shop" -> "Shop Management";
            case "price" -> "Price & Stock";
            case "discount" -> "Player Discounts";
            case "pricing" -> "Dynamic Pricing";
            case "market" -> "Market Events";
            case "gov" -> "Governance";
            case "approval" -> "Approvals";
            case "audit" -> "Audit";
            default -> "Security";
         });
         var3.section = var2;
         RoyalAdminPanel.Field var4 = this.f("Pilih toko", "shop");
         RoyalAdminPanel.Field var16 = this.f("Pilih produk", "listing");
         RoyalAdminPanel.Field var6 = this.f("Pilih toko atau semua", "scope");
         RoyalAdminPanel.Field var7 = this.f("Pilih produk atau semua", "wildlisting");
         RoyalAdminPanel.Field var8 = this.f("Pilih pemain", "player");
         RoyalAdminPanel.Field var9 = this.f("ID", "id");
         RoyalAdminPanel.Field var10 = this.f("Jumlah", "int");
         RoyalAdminPanel.Field var11 = this.f("Nominal", "decimal");
         switch (var2) {
            case "home":
               this.cmd(var3, 11, "CHEST", "Kelola Toko", "cve shop editor");
               this.nav(var3, 13, "GOLD_INGOT", "Harga & Stok", "price");
               this.nav(var3, 15, "COMPARATOR", "Pasar", "trade");
               this.nav(var3, 29, "PLAYER_HEAD", "Staff", "staff");
               this.nav(var3, 33, "SHIELD", "Sistem", "system");
               this.nav(var3, 31, "HOPPER", "Pengaturan Toko", "shop");
               this.button(var3, 53, "BARRIER", "Tutup", HumanEntity::closeInventory);
               break;
            case "trade":
               this.nav(var3, 11, "COMPARATOR", "Harga Dinamis", "pricing");
               this.nav(var3, 13, "CLOCK", "Event Pasar", "market");
               this.nav(var3, 15, "NAME_TAG", "Diskon Pemain", "discount");
               this.footer(var3, "home");
               break;
            case "staff":
               this.nav(var3, 11, "GOLDEN_HELMET", "Jabatan Staff", "gov");
               this.nav(var3, 15, "WRITABLE_BOOK", "Persetujuan", "approval");
               this.footer(var3, "home");
               break;
            case "system":
               this.nav(var3, 11, "BOOK", "Riwayat & Audit", "audit");
               this.nav(var3, 15, "SHIELD", "Keamanan & Diagnostik", "security");
               this.footer(var3, "home");
               break;
            case "shop":
               this.cmd(var3, 10, "CHEST", "Kelola Produk & NPC", "cve shop editor");
               this.cmd(var3, 12, "BOOK", "Daftar toko", "cve shop list");
               this.form(var3, 14, "PAPER", "Info toko", "cve shop info {0}", var2, false, var4);
               this.cmd(var3, 16, "COMPASS", "Validasi toko", "cve shop validate");
               this.form(var3, 19, "LIME_DYE", "Aktifkan toko", "cve shop enable {0}", var2, true, var4);
               this.form(var3, 21, "GRAY_DYE", "Nonaktifkan toko", "cve shop disable {0}", var2, true, var4);
               this.form(var3, 23, "NAME_TAG", "Ubah nama", "cve shop name {0} {1}", var2, true, var4, this.f("Nama toko", "text"));
               this.form(var3, 25, "PLAYER_HEAD", "Penanggung jawab", "cve shop manager {0} {1}", var2, true, var4, this.f("Nama / none", "id"));
               this.form(var3, 28, "REDSTONE", "Hapus toko", "cve shop delete {0} CONFIRM", var2, true, var4);
               this.form(var3, 30, "HOPPER", "Ukuran toko", "cve shop size {0} {1}", var2, true, var4, this.f("Ukuran", "enum:9,18,27,36,45,54"));
               this.form(var3, 32, "LEAD", "Bind NPC", "cve shop bind {0} {1}", var2, true, var4, this.f("ID NPC atau -1 untuk unbind", "signed"));
               this.footer(var3, "home");
               break;
            case "price":
               this.form(var3, 10, "GOLD_INGOT", "Harga beli", "cve shop price {0} {1} buy {2}", var2, true, var4, var16, var11);
               this.form(var3, 12, "EMERALD", "Harga jual", "cve shop price {0} {1} sell {2}", var2, true, var4, var16, var11);
               this.form(var3, 14, "CHEST", "Set stok", "cve shop stock {0} {1} set {2}", var2, true, var4, var16, var10);
               this.form(var3, 16, "LIME_DYE", "Tambah stok", "cve shop stock {0} {1} add {2}", var2, true, var4, var16, var10);
               this.form(var3, 19, "RED_DYE", "Kurangi stok", "cve shop stock {0} {1} remove {2}", var2, true, var4, var16, var10);
               this.form(var3, 21, "BARREL", "Kapasitas stok", "cve shop maxstock {0} {1} {2}", var2, true, var4, var16, var10);
               this.form(var3, 23, "HOPPER", "Stok awal", "cve shop initialstock {0} {1} {2}", var2, true, var4, var16, var10);
               this.form(var3, 25, "COMPARATOR", "Mode produk", "cve shop mode {0} {1} {2}", var2, true, var4, var16, this.f("Mode", "enum:BUY,SELL,BUY_SELL"));
               this.form(var3, 28, "PAPER", "Slot produk", "cve shop slot {0} {1} {2}", var2, true, var4, var16, var10);
               this.form(var3, 30, "BARRIER", "Hapus produk", "cve shop removeitem {0} {1} CONFIRM", var2, true, var4, var16);
               this.cmd(var3, 32, "CHEST", "Tambah produk via editor", "cve shop editor");
               this.footer(var3, "home");
               break;
            case "discount":
               this.cmd(var3, 10, "BOOK", "Status", "cve discount status");
               this.cmd(var3, 12, "PAPER", "Daftar diskon", "cve discount list");
               this.form(var3, 14, "PLAYER_HEAD", "Lihat diskon", "cve discount show {0}", var2, false, var8);
               this.form(var3, 16, "NAME_TAG", "Set diskon (%)", "cve discount set {0} {1} {2}", var2, true, var8, var6, this.f("Persen diskon", "decimal"));
               this.form(var3, 28, "RED_DYE", "Hapus diskon", "cve discount remove {0} {1}", var2, true, var8, var6);
               this.form(var3, 30, "BARRIER", "Hapus semua diskon", "cve discount clear {0} CONFIRM", var2, true, var8);
               this.form(var3, 32, "CLOCK", "Reload diskon", "cve discount reload", var2, true);
               this.footer(var3, "trade");
               break;
            case "pricing":
               this.cmd(var3, 10, "BOOK", "Status", "cve pricing status");
               this.form(var3, 12, "LEVER", "Global on/off", "cve pricing global {0}", var2, true, this.f("Status", "enum:on,off"));
               this.form(var3, 14, "PAPER", "Detail produk", "cve pricing show {0} {1}", var2, false, var4, var16);
               this.cmd(var3, 16, "COMPASS", "Statistik global", "cve pricing stats");
               this.form(
                  var3,
                  28,
                  "COMPARATOR",
                  "Ubah kebijakan",
                  "cve pricing set {0} {1} {2} {3}",
                  var2,
                  true,
                  var4,
                  var16,
                  this.f("Kebijakan", "enum:enabled,target,sensitivity,min,max"),
                  this.f("Nilai (true/false atau angka)", "policy")
               );
               this.form(
                  var3,
                  30,
                  "CLOCK",
                  "Stabilitas harga",
                  "cve pricing stability {0} {1}",
                  var2,
                  true,
                  this.f("Pengaturan", "enum:quote-cooldown,min-stock-change,reversal-cooldown"),
                  var10
               );
               this.footer(var3, "trade");
               break;
            case "market":
               this.cmd(var3, 10, "BOOK", "Status", "cve market status");
               this.cmd(var3, 12, "PAPER", "Daftar event", "cve market list");
               this.form(var3, 14, "MAP", "Detail event", "cve market show {0}", var2, false, var9);

               for (int var14 = 0; var14 < 3; var14++) {
                  String var15 = List.of("scarcity", "buybonus", "discount").get(var14);
                  this.form(
                     var3,
                     19 + var14 * 2,
                     "CLOCK",
                     List.of("Kelangkaan", "Bonus jual", "Diskon pasar").get(var14),
                     "cve market " + var15 + " {0} {1} {2} {3} {4}",
                     var2,
                     true,
                     var9,
                     var6,
                     var7,
                     this.f("Multiplier", "decimal"),
                     this.f("Durasi menit", "int")
                  );
               }

               this.form(var3, 25, "REDSTONE", "Akhiri event", "cve market end {0}", var2, true, var9);
               this.cmd(var3, 28, "BARREL", "Daftar supply", "cve market supply list");
               this.form(var3, 30, "CHEST", "Tambah pasokan", "cve market supply create {0} {1} {2} {3}", var2, true, var9, var4, var16, var10);
               this.form(var3, 32, "PAPER", "Detail supply", "cve market supply show {0}", var2, false, var9);
               this.footer(var3, "trade");
               break;
            case "gov":
               this.cmd(var3, 10, "BOOK", "Status", "cve governance status");
               this.cmd(var3, 12, "PAPER", "Daftar pejabat", "cve governance list");
               this.form(var3, 14, "PLAYER_HEAD", "Lihat jabatan", "cve governance who {0}", var2, false, var8);
               this.form(
                  var3,
                  16,
                  "GOLDEN_HELMET",
                  "Berikan jabatan",
                  "cve governance grant {0} {1} {2}",
                  var2,
                  true,
                  var8,
                  this.f("Jabatan", "enum:ECONOMY_STAFF,ECONOMY_MANAGER,ROYAL_TREASURER"),
                  var6
               );
               this.form(var3, 28, "RED_DYE", "Cabut jabatan", "cve governance revoke {0} {1}", var2, true, var8, this.f("Cakupan", "revoke"));
               this.nav(var3, 30, "WRITABLE_BOOK", "Approval Center", "approval");
               this.form(var3, 32, "CLOCK", "Reload governance", "cve governance reload", var2, true);
               this.footer(var3, "staff");
               break;
            case "approval":
               this.cmd(var3, 10, "BOOK", "Status approval", "cve governance approval status");
               this.cmd(var3, 12, "PAPER", "Daftar permintaan", "cve governance approval list");
               this.form(var3, 14, "MAP", "Detail permintaan", "cve governance approval show {0}", var2, false, var9);
               this.form(var3, 19, "LIME_DYE", "Setujui", "cve governance approval approve {0}", var2, true, var9);
               this.form(var3, 21, "RED_DYE", "Tolak", "cve governance approval reject {0}", var2, true, var9);
               this.form(var3, 23, "BARRIER", "Batalkan", "cve governance approval cancel {0}", var2, true, var9);
               this.footer(var3, "staff");
               break;
            case "audit":
               this.button(var3, 13, "BOOK", "10 audit admin terbaru", this::audit, "Riwayat dari logs/admin-audit.log");
               this.cmd(var3, 15, "COMPASS", "Statistik transaksi", "cve pricing stats");
               this.footer(var3, "system");
               break;
            default:
               this.cmd(var3, 10, "COMPASS", "Doctor", "cve doctor");
               this.cmd(var3, 12, "BOOK", "Status plugin", "cve status");
               this.cmd(var3, 14, "SHIELD", "Status safety", "cve safety status");
               this.form(var3, 16, "TRIPWIRE_HOOK", "Unlock safety (setelah rekonsiliasi)", "cve safety unlock CONFIRM", var2, true);
               this.form(var3, 30, "CLOCK", "Reload konfigurasi", "cve reload", var2, true);
               this.footer(var3, "system");
         }

         this.open(var1, var3);
      }
   }

   private void audit(Player var1) {
      var1.closeInventory();

      try (RandomAccessFile var2 = new RandomAccessFile(this.plugin.adminAuditService().file(), "r")) {
         long var3 = Math.max(0L, var2.length() - 16384L);
         var2.seek(var3);
         byte[] var5 = new byte[(int)(var2.length() - var3)];
         var2.readFully(var5);
         List var6 = new String(var5, StandardCharsets.UTF_8).lines().toList();
         var1.sendMessage("§6Royal Audit (10 terbaru):");

         for (int var7 = Math.max(var3 > 0L ? 1 : 0, var6.size() - 10); var7 < var6.size(); var7++) {
            String var8 = (String)var6.get(var7);
            var1.sendMessage("§7" + var8.substring(0, Math.min(400, var8.length())));
         }
      } catch (Exception var11) {
         var1.sendMessage("§eLog belum ada atau tidak dapat dibaca.");
      }

      if (this.allowed(var1)) this.show(var1, "audit");
   }

   private void step(Player var1, RoyalAdminPanel.Form var2) {
      if (this.allowed(var1)) {
         if (var2.values().size() == var2.fields().size()) {
            if (!var2.confirm()) {
               this.run(var1, var2.command(), var2.back());
            } else {
               RoyalAdminPanel.Menu var5 = this.menu(var1, "Konfirmasi");
               this.button(var5, 13, "PAPER", var2.title(), var0 -> {}, "/" + var2.command());
               this.button(var5, 21, "LIME_WOOL", "Konfirmasi", var2x -> this.run(var2x, var2.command(), var2.back()), "Simpan perubahan");
               this.button(var5, 23, "RED_WOOL", "Batal", var2x -> this.show(var2x, var2.back()));
               this.open(var1, var5);
            }
         } else {
            RoyalAdminPanel.Field var3 = var2.fields().get(var2.values().size());
            List var4 = this.options(var2, var3);
            if (var4 == null) {
               this.ask(var1, var2);
            } else {
               this.select(var1, var2, var4, 0);
            }
         }
      }
   }

   private List<String> options(RoyalAdminPanel.Form var1, RoyalAdminPanel.Field var2) {
      String var3 = var2.kind();
      ArrayList var4 = new ArrayList();
      if (var3.startsWith("enum:")) {
         return List.of(var3.substring(5).split(","));
      } else {
         switch (var3) {
            case "shop":
            case "scope":
            case "revoke":
               if (!var3.equals("shop")) {
                  var4.add("*");
               }

               if (var3.equals("revoke")) {
                  var4.add("all");
               }

               var4.addAll(this.plugin.runtimeShopIds());
               break;
            case "listing":
            case "wildlisting":
               String var7 = var1.values().get(var1.values().size() - 1);
               if (var3.equals("wildlisting")) {
                  var4.add("*");
               }

               if (!var7.equals("*")) {
                  var4.addAll(this.plugin.runtimeListingIds(var7));
               }
               break;
            case "player":
               Bukkit.getOnlinePlayers().forEach(var1x -> var4.add(var1x.getName()));
               var4.sort(String.CASE_INSENSITIVE_ORDER);
               break;
            default:
               return null;
         }

         return var4;
      }
   }

   private void select(Player var1, RoyalAdminPanel.Form var2, List<String> var3, int var4) {
      RoyalAdminPanel.Field var5 = var2.fields().get(var2.values().size());
      RoyalAdminPanel.Menu var6 = this.menu(var1, var5.name());
      int var7 = var4 * 45;

      for (int var8 = var7; var8 < Math.min(var7 + 45, var3.size()); var8++) {
         String var9 = (String)var3.get(var8);
         this.button(var6, var8 - var7, var5.kind().equals("player") ? "PLAYER_HEAD" : "PAPER", var9, var3x -> this.accept(var3x, var2, var9));
      }

      this.button(var6, 45, "ARROW", "Batal", var2x -> this.show(var2x, var2.back()));
      if (var4 > 0) {
         this.button(var6, 48, "ARROW", "Sebelumnya", var4x -> this.select(var4x, var2, var3, var4 - 1));
      }

      if (var7 + 45 < var3.size()) {
         this.button(var6, 50, "ARROW", "Berikutnya", var4x -> this.select(var4x, var2, var3, var4 + 1));
      }

      if (var5.kind().equals("player")) {
         this.button(var6, 49, "NAME_TAG", "Pemain offline / UUID", var2x -> this.ask(var2x, var2));
      }

      this.open(var1, var6);
   }

   private void ask(Player var1, RoyalAdminPanel.Form var2) {
      var1.closeInventory();
      long var3 = this.bump(var1);
      RoyalAdminPanel.Pending var5 = new RoyalAdminPanel.Pending(var2, var3, System.nanoTime() + 120000000000L);
      this.pending.put(var1.getUniqueId(), var5);
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (this.pending.remove(var1.getUniqueId(), var5) && this.allowed(var1)) {
            var1.sendMessage("§eInput panel kedaluwarsa.");
            if (this.generations.getOrDefault(var1.getUniqueId(), 0L) == var5.generation() && var1.getOpenInventory().getTopInventory().getType() == org.bukkit.event.inventory.InventoryType.CRAFTING) this.show(var1, var2.back());
         }
      }, 2400L);
      var1.sendMessage("§6[Royal] §f" + var2.fields().get(var2.values().size()).name() + " §7— ketik nilai di chat (batal untuk membatalkan, 120 detik).");
   }

   private void accept(Player var1, RoyalAdminPanel.Form var2, String var3) {
      RoyalAdminPanel.Field var4 = var2.fields().get(var2.values().size());
      String var5 = var4.kind();

      boolean var6 = switch (var5) {
         case "int" -> var3.matches("[0-9]{1,9}");
         case "signed" -> var3.matches("-1|[0-9]{1,9}");
         case "decimal" -> var3.matches("[0-9]{1,12}(\\.[0-9]{1,6})?");
         case "policy" -> var3.matches("true|false|[0-9]{1,12}(\\.[0-9]{1,6})?");
         case "text" -> var3.matches("[\\p{L}\\p{N} _.'-]{1,64}");
         case "id", "player" -> var3.matches("[A-Za-z0-9_.:-]{1,64}");
         default -> {
            List var9 = this.options(var2, var4);
            yield var9 != null && var9.contains(var3);
         }
      };
      if (!var6) {
         var1.sendMessage("§cInput tidak valid; coba lagi.");
         this.step(var1, var2);
      } else {
         this.step(var1, var2.add(var3));
      }
   }

   private record Field(String name, String kind) {
   }

   private record Form(String title, String template, List<RoyalAdminPanel.Field> fields, List<String> values, String back, boolean confirm) {
      RoyalAdminPanel.Form add(String var1) {
         ArrayList var2 = new ArrayList<>(this.values);
         var2.add(var1);
         return new RoyalAdminPanel.Form(this.title, this.template, this.fields, List.copyOf(var2), this.back, this.confirm);
      }

      String command() {
         String var1 = this.template;

         for (int var2 = 0; var2 < this.values.size(); var2++) {
            var1 = var1.replace("{" + var2 + "}", this.values.get(var2));
         }

         return var1;
      }
   }

   private static final class Menu implements InventoryHolder {
      final UUID owner;
      final Map<Integer, Consumer<Player>> actions = new HashMap<>();
      Inventory inventory;
      String section = "home";

      Menu(Player var1) {
         this.owner = var1.getUniqueId();
      }

      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private record Pending(RoyalAdminPanel.Form form, long generation, long expires) {
   }
}
