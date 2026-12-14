package id.vephilim.economy.admin;

import id.vephilim.economy.VephilimEconomy;
import id.vephilim.economy.shop.ListingMode;
import id.vephilim.economy.shop.Shop;
import id.vephilim.economy.shop.ShopListing;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class AdminShopGuiEditor implements Listener {
   private static final String ADMIN = "cdrvephilimeconomy.admin";
   private static final String VIEW_PERMISSION = "cdrvephilimeconomy.shop.view";
   private static final String CREATE_PERMISSION = "cdrvephilimeconomy.shop.create";
   private static final String BIND_PERMISSION = "cdrvephilimeconomy.shop.bind";
   private static final String ITEM_PERMISSION = "cdrvephilimeconomy.shop.item";
   private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_-]{1,48}");
   private static final int PAGE_SIZE = 45;
   private static final int[] MAX_STOCK_PRESETS = new int[]{64, 256, 512, 2048, 4096, 8192};
   private static final int[] INITIAL_STOCK_PRESETS = new int[]{0, 64, 128, 256, 512, 1024};
   private final VephilimEconomy plugin;
   private final Map<UUID, AdminShopGuiEditor.WizardState> wizardStates = new ConcurrentHashMap<>();
   private final Map<UUID, AdminShopGuiEditor.CategoryCreateState> categoryStates = new ConcurrentHashMap<>();
   private final Map<UUID, String> pendingNpcBind = new ConcurrentHashMap<>();

   public AdminShopGuiEditor(VephilimEconomy plugin) {
      this.plugin = plugin;
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void cancelPendingOnCommand(PlayerCommandPreprocessEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.categoryStates.remove(id);
      this.pendingNpcBind.remove(id);
      this.wizardStates.remove(id);
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void onCommand(PlayerCommandPreprocessEvent event) {
      String raw = event.getMessage();
      if (raw.startsWith("/")) {
         raw = raw.substring(1);
      }

      String[] args = raw.trim().split("\\s+");
      if (args.length >= 3) {
         String root = args[0].toLowerCase(Locale.ROOT);
         if (root.equals("cve") || root.equals("veconomy")) {
            if (args[1].equalsIgnoreCase("shop") && args[2].equalsIgnoreCase("editor")) {
               event.setCancelled(true);
               Player player = event.getPlayer();
               if (!this.canOpen(player)) {
                  player.sendMessage(Component.text("[CVE Shop] Kamu tidak memiliki permission untuk membuka Shop Editor.", NamedTextColor.RED));
               } else if (args.length < 4) {
                  this.openDashboard(player, 0);
               } else {
                  this.openEditor(player, args[3], 0);
               }
            }
         }
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void onClick(InventoryClickEvent event) {
      Inventory top = event.getView().getTopInventory();
      InventoryHolder holder = top.getHolder();
      if (!(holder instanceof DashboardHolder || holder instanceof EditorHolder || holder instanceof WizardHolder
         || holder instanceof CategorySizeHolder || holder instanceof BindingHolder)) return;
      event.setCancelled(true);
      if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != top) return;
      ClickType click = event.getClick();
      if (click != ClickType.LEFT && click != ClickType.RIGHT && click != ClickType.SHIFT_LEFT && click != ClickType.SHIFT_RIGHT) return;
      int slot = event.getRawSlot();
      if (slot < 0 || slot >= top.getSize()) return;
      // Inventory transitions are unsafe inside InventoryClickEvent; recheck the exact view next tick.
      Bukkit.getScheduler().runTask(this.plugin, () -> {
         if (!AdminInputRules.current(holder, player.getOpenInventory().getTopInventory().getHolder(), player.isOnline())) return;
         if (holder instanceof DashboardHolder dashboard && this.canOpen(player)) {
            this.handleDashboardClick(player, dashboard, slot);
         } else if (holder instanceof EditorHolder editor && this.canOpen(player)) {
            this.handleEditorClick(player, editor, slot);
         } else if (holder instanceof WizardHolder wizard && this.canManageItems(player)) {
            this.handleWizardClick(player, wizard, slot, click);
         } else if (holder instanceof CategorySizeHolder category && this.canCreate(player)) {
            this.handleCategorySizeClick(player, category, slot);
         } else if (holder instanceof BindingHolder binding && this.canBind(player)) {
            this.handleBindingClick(player, binding, slot);
         } else {
            player.closeInventory();
         }
      });
   }

   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void onDrag(InventoryDragEvent event) {
      Inventory top = event.getView().getTopInventory();
      if (top.getHolder() instanceof AdminShopGuiEditor.DashboardHolder
         || top.getHolder() instanceof AdminShopGuiEditor.EditorHolder
         || top.getHolder() instanceof AdminShopGuiEditor.WizardHolder
         || top.getHolder() instanceof AdminShopGuiEditor.CategorySizeHolder
         || top.getHolder() instanceof AdminShopGuiEditor.BindingHolder) {
         event.setCancelled(true);
      }
   }

   @EventHandler
   public void onClose(InventoryCloseEvent event) {
      if (event.getPlayer() instanceof Player player) {
         if (event.getInventory().getHolder() instanceof AdminShopGuiEditor.WizardHolder) {
            UUID playerId = player.getUniqueId();
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (!player.isOnline()) {
                  this.wizardStates.remove(playerId);
               } else {
                  Inventory current = player.getOpenInventory().getTopInventory();
                  if (!(current.getHolder() instanceof AdminShopGuiEditor.WizardHolder)) {
                     this.wizardStates.remove(playerId);
                  }
               }
            });
         }
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void onChat(AsyncPlayerChatEvent event) {
      UUID playerId = event.getPlayer().getUniqueId();
      CategoryCreateState expected = this.categoryStates.get(playerId);
      if (expected != null) {
         event.setCancelled(true);
         String message = event.getMessage();
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            Player player = event.getPlayer();
            if (!AdminInputRules.current(expected, this.categoryStates.get(playerId), player.isOnline())) return;
            if (!player.isOnline() || !this.canCreate(player)) {
               this.categoryStates.remove(playerId, expected);
               return;
            }
            if (AdminInputRules.expired(expected.started, System.nanoTime())) {
               this.categoryStates.remove(playerId, expected);
               player.sendMessage(Component.text("[CVE Shop] Input kedaluwarsa. Buka editor kembali.", NamedTextColor.YELLOW));
               return;
            }
            this.handleCategoryChat(player, message);
         });
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void onNpcInteract(PlayerInteractEntityEvent event) {
      Player player = event.getPlayer();
      String shopId = this.pendingNpcBind.get(player.getUniqueId());
      if (shopId != null) {
         if (!this.canBind(player)) {
            this.pendingNpcBind.remove(player.getUniqueId(), shopId);
            player.sendMessage(Component.text("[CVE Shop] Izin binding NPC tidak tersedia.", NamedTextColor.RED));
            return;
         }
         if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
         NPC npc = CitizensAPI.getNPCRegistry().getNPC(event.getRightClicked());
         if (npc == null) {
            player.sendMessage(
               Component.text(
                  "[CVE Shop] Itu bukan Citizens NPC. Klik kanan Citizens NPC yang ingin dibind, atau ketik /cve shop editor untuk batal.",
                  NamedTextColor.YELLOW
               )
            );
         } else {
            event.setCancelled(true);
            Shop shop = this.plugin.findRuntimeShop(shopId).orElse(null);
            if (shop == null) {
               this.pendingNpcBind.remove(player.getUniqueId());
               player.sendMessage(Component.text("[CVE Shop] Shop sudah tidak tersedia.", NamedTextColor.RED));
            } else {
               for (String otherId : this.plugin.runtimeShopIds()) {
                  if (!otherId.equalsIgnoreCase(shopId)) {
                     Shop other = this.plugin.findRuntimeShop(otherId).orElse(null);
                     if (other != null && other.npcId() == npc.getId()) {
                        player.sendMessage(
                           Component.text(
                              "[CVE Shop] NPC #" + npc.getId() + " sudah dibind ke shop '" + other.id() + "'. Unbind/rebind shop tersebut terlebih dahulu.",
                              NamedTextColor.RED
                           )
                        );
                        return;
                     }
                  }
               }

               ShopAdminService service = this.plugin.shopAdminService();
               if (service == null) {
                  this.pendingNpcBind.remove(player.getUniqueId());
                  player.sendMessage(Component.text("[CVE Shop] Shop admin runtime belum siap.", NamedTextColor.RED));
               } else {
                  ShopAdminService.Result result = service.bindNpc(player.getName(), shop.id(), npc.getId());
                  player.sendMessage(Component.text("[CVE Shop] " + result.message(), result.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
                  if (result.success()) {
                     this.pendingNpcBind.remove(player.getUniqueId());
                     Bukkit.getScheduler().runTask(this.plugin, () -> {
                        if (player.isOnline()) {
                           this.openEditor(player, shop.id(), 0);
                        }
                     });
                  }
               }
            }
         }
      }
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.wizardStates.remove(id);
      this.categoryStates.remove(id);
      this.pendingNpcBind.remove(id);
   }

   private void handleDashboardClick(Player player, AdminShopGuiEditor.DashboardHolder holder, int rawSlot) {
      if (rawSlot == 45 && holder.page > 0) {
         this.openDashboard(player, holder.page - 1);
      } else if (rawSlot == 46 && holder.page + 1 < this.dashboardPageCount()) {
         this.openDashboard(player, holder.page + 1);
      } else if (rawSlot == 47 && player.hasPermission(ADMIN)) {
         player.closeInventory();
         player.chat("/cve admin");
      } else if (rawSlot == 49) {
         this.openDashboard(player, holder.page);
      } else if (rawSlot == 53) {
         if (!this.canCreate(player)) {
            player.sendMessage(Component.text("[CVE Shop] Kamu tidak memiliki permission cdrvephilimeconomy.shop.create.", NamedTextColor.RED));
         } else {
            this.beginCategoryCreate(player);
         }
      } else {
         String shopId = holder.shopByGuiSlot.get(rawSlot);
         if (shopId != null) {
            this.openEditor(player, shopId, 0);
         }
      }
   }

   private void handleEditorClick(Player player, AdminShopGuiEditor.EditorHolder holder, int rawSlot) {
      Shop shop = this.plugin.findRuntimeShop(holder.shopId).orElse(null);
      if (shop == null) {
         player.closeInventory();
         player.sendMessage(Component.text("[CVE Shop] Shop sudah tidak tersedia di runtime.", NamedTextColor.RED));
      } else if (rawSlot == 45 && holder.page > 0) {
         this.openEditor(player, shop.id(), holder.page - 1);
      } else if (rawSlot == 46) {
         int pages = pageCount(shop);
         if (holder.page + 1 < pages) {
            this.openEditor(player, shop.id(), holder.page + 1);
         }
      } else if (rawSlot == 47) {
         this.openDashboard(player, 0);
      } else if (rawSlot == 48) {
         if (!this.canBind(player)) {
            player.sendMessage(Component.text("[CVE Shop] Kamu tidak memiliki permission cdrvephilimeconomy.shop.bind.", NamedTextColor.RED));
         } else {
            if (shop.npcId() < 0) {
               this.beginNpcBind(player, shop.id());
            } else {
               this.openBindingMenu(player, shop);
            }
         }
      } else if (rawSlot == 49) {
         this.openEditor(player, shop.id(), holder.page);
      } else if (rawSlot == 53) {
         if (!this.canManageItems(player)) {
            player.sendMessage(Component.text("[CVE Shop] Kamu tidak memiliki permission cdrvephilimeconomy.shop.item.", NamedTextColor.RED));
         } else {
            this.startAddWizard(player, shop);
         }
      } else {
         String listingId = holder.listingByGuiSlot.get(rawSlot);
         if (listingId != null) {
            ShopListing listing = shop.listings().get(listingId);
            if (listing != null) {
               player.sendMessage(
                  Component.text(
                     "[CVE Shop] "
                        + listing.id()
                        + " | "
                        + listing.material().name()
                        + " | slot="
                        + listing.slot()
                        + " | mode="
                        + listing.mode()
                        + " | buy="
                        + listing.buyPrice()
                        + " | sell="
                        + listing.sellPrice()
                        + " | maxStock="
                        + listing.maxStock(),
                     NamedTextColor.GOLD
                  )
               );
            }
         }
      }
   }

   private void beginCategoryCreate(Player player) {
      this.wizardStates.remove(player.getUniqueId());
      this.pendingNpcBind.remove(player.getUniqueId());
      this.categoryStates.put(player.getUniqueId(), new AdminShopGuiEditor.CategoryCreateState());
      player.closeInventory();
      player.sendMessage(Component.text("[CVE Shop] Ketik ID kategori/shop baru di chat. Contoh: alchemist", NamedTextColor.GOLD));
      player.sendMessage(Component.text("Ketik 'batal' untuk membatalkan. Waktu input: 2 menit.", NamedTextColor.GRAY));
   }

   private void handleCategoryChat(Player player, String rawMessage) {
      AdminShopGuiEditor.CategoryCreateState state = this.categoryStates.get(player.getUniqueId());
      if (state != null) {
         String message = rawMessage == null ? "" : rawMessage.trim();
         if (message.equalsIgnoreCase("batal") || message.equalsIgnoreCase("cancel")) {
            this.categoryStates.remove(player.getUniqueId());
            player.sendMessage(Component.text("[CVE Shop] Pembuatan kategori dibatalkan.", NamedTextColor.YELLOW));
            this.openDashboard(player, 0);
         } else if (state.stage == AdminShopGuiEditor.CategoryStage.ID) {
            String id = message.toLowerCase(Locale.ROOT);
            if (!SAFE_ID.matcher(id).matches()) {
               player.sendMessage(Component.text("[CVE Shop] ID harus [a-z0-9_-], maksimal 48 karakter. Coba lagi.", NamedTextColor.RED));
            } else if (this.plugin.findRuntimeShop(id).isPresent()) {
               player.sendMessage(Component.text("[CVE Shop] Shop '" + id + "' sudah ada. Gunakan ID lain.", NamedTextColor.RED));
            } else {
               CategoryCreateState next = new CategoryCreateState();
               next.shopId = id;
               next.stage = AdminShopGuiEditor.CategoryStage.DISPLAY_NAME;
               this.categoryStates.put(player.getUniqueId(), next);
               player.sendMessage(Component.text("[CVE Shop] ID: " + id, NamedTextColor.GREEN));
               player.sendMessage(Component.text("Sekarang ketik nama tampilan kategori. Contoh: Alchemist Kerajaan", NamedTextColor.GOLD));
            }
         } else {
            if (state.stage == AdminShopGuiEditor.CategoryStage.DISPLAY_NAME) {
               if (message.isBlank() || message.length() > 128) {
                  player.sendMessage(Component.text("[CVE Shop] Nama tampilan harus 1-128 karakter. Coba lagi.", NamedTextColor.RED));
                  return;
               }

               state.displayName = message;
               this.categoryStates.remove(player.getUniqueId());
               this.openCategorySize(player, state.shopId, state.displayName);
            }
         }
      }
   }

   private void openCategorySize(Player player, String shopId, String displayName) {
      AdminShopGuiEditor.CategorySizeHolder holder = new AdminShopGuiEditor.CategorySizeHolder(shopId, displayName);
      Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("Ukuran Shop: " + shopId, NamedTextColor.DARK_GREEN));
      holder.attach(inventory);
      inventory.setItem(4, button(Material.CHEST, "Kategori Baru: " + shopId, "Nama: " + displayName, "Pilih jumlah slot shop di bawah"));
      inventory.setItem(10, sizeButton(9));
      inventory.setItem(11, sizeButton(18));
      inventory.setItem(12, sizeButton(27));
      inventory.setItem(14, sizeButton(36));
      inventory.setItem(15, sizeButton(45));
      inventory.setItem(16, sizeButton(54));
      inventory.setItem(22, button(Material.BARRIER, "BATAL", "Kembali ke daftar kategori"));
      player.openInventory(inventory);
   }

   private void handleCategorySizeClick(Player player, AdminShopGuiEditor.CategorySizeHolder holder, int rawSlot) {
      if (rawSlot == 22) {
         this.openDashboard(player, 0);
      } else {
         int size = switch (rawSlot) {
            case 10 -> 9;
            case 11 -> 18;
            case 12 -> 27;
            default -> -1;
            case 14 -> 36;
            case 15 -> 45;
            case 16 -> 54;
         };
         if (size >= 0) {
            ShopAdminService service = this.plugin.shopAdminService();
            if (service == null) {
               player.sendMessage(Component.text("[CVE Shop] Shop admin runtime belum siap.", NamedTextColor.RED));
            } else {
               ShopAdminService.Result result = service.createShop(player.getName(), holder.shopId, holder.displayName, size);
               player.sendMessage(Component.text("[CVE Shop] " + result.message(), result.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
               if (result.success()) {
                  this.openEditor(player, holder.shopId, 0);
               }
            }
         }
      }
   }

   private static ItemStack sizeButton(int size) {
      return button(Material.CHEST, size + " Slot", size / 9 + " baris inventory");
   }

   private void openBindingMenu(Player player, Shop shop) {
      AdminShopGuiEditor.BindingHolder holder = new AdminShopGuiEditor.BindingHolder(shop.id());
      Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("NPC Binding: " + shop.id(), NamedTextColor.DARK_GREEN));
      holder.attach(inventory);
      inventory.setItem(
         4, button(Material.NAME_TAG, "NPC Binding", "Shop: " + shop.id(), shop.npcId() < 0 ? "Status: UNBOUND" : "Status: BOUND ke NPC #" + shop.npcId())
      );
      inventory.setItem(11, button(Material.LIME_DYE, shop.npcId() < 0 ? "Bind Citizens NPC" : "Rebind Citizens NPC", "Tutup GUI lalu klik kanan Citizens NPC"));
      if (shop.npcId() >= 0) {
         inventory.setItem(15, button(Material.RED_DYE, "Unbind NPC", "Lepaskan NPC #" + shop.npcId() + " dari shop ini"));
      }

      inventory.setItem(22, button(Material.BARRIER, "KEMBALI", "Kembali ke editor shop"));
      player.openInventory(inventory);
   }

   private void handleBindingClick(Player player, AdminShopGuiEditor.BindingHolder holder, int rawSlot) {
      Shop shop = this.plugin.findRuntimeShop(holder.shopId).orElse(null);
      if (shop == null) {
         player.closeInventory();
         player.sendMessage(Component.text("[CVE Shop] Shop sudah tidak tersedia.", NamedTextColor.RED));
      } else if (rawSlot == 11) {
         this.beginNpcBind(player, shop.id());
      } else if (rawSlot == 15 && shop.npcId() >= 0) {
         ShopAdminService service = this.plugin.shopAdminService();
         if (service == null) {
            player.sendMessage(Component.text("[CVE Shop] Shop admin runtime belum siap.", NamedTextColor.RED));
         } else {
            ShopAdminService.Result result = service.bindNpc(player.getName(), shop.id(), -1);
            player.sendMessage(Component.text("[CVE Shop] " + result.message(), result.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
            if (result.success()) {
               this.pendingNpcBind.remove(player.getUniqueId());
               this.openEditor(player, shop.id(), 0);
            }
         }
      } else {
         if (rawSlot == 22) {
            this.openEditor(player, shop.id(), 0);
         }
      }
   }

   private void beginNpcBind(Player player, String shopId) {
      this.categoryStates.remove(player.getUniqueId());
      this.wizardStates.remove(player.getUniqueId());
      this.pendingNpcBind.put(player.getUniqueId(), shopId);
      player.closeInventory();
      player.sendMessage(Component.text("[CVE Shop] Mode binding aktif untuk shop '" + shopId + "'.", NamedTextColor.GOLD));
      player.sendMessage(Component.text("Klik kanan Citizens NPC yang ingin dipakai. Ketik perintah apa saja untuk membatalkan.", NamedTextColor.YELLOW));
   }

   private void startAddWizard(Player player, Shop shop) {
      ItemStack hand = player.getInventory().getItemInMainHand();
      if (hand != null && !hand.getType().isAir()) {
         Material material = hand.getType();

         for (ShopListing listing : shop.listings().values()) {
            if (listing.material() == material) {
               player.sendMessage(
                  Component.text("[CVE Shop] Material " + material.name() + " sudah terdaftar sebagai listing '" + listing.id() + "'.", NamedTextColor.RED)
               );
               return;
            }
         }

         int actualSlot = firstFreeSlot(shop);
         if (actualSlot < 0) {
            player.sendMessage(Component.text("[CVE Shop] Tidak ada slot shop yang kosong.", NamedTextColor.RED));
         } else {
            String listingId = nextListingId(shop, material);
            ListingMode mode = defaultMode(shop.id());
            double buyPrice = mode.canBuy() ? 1.0 : 0.0;
            double sellPrice = mode.canSell() ? 1.0 : 0.0;
            int initialStock = mode.canBuy() ? 512 : 0;
            int maxStock = 4096;
            AdminShopGuiEditor.WizardState state = new AdminShopGuiEditor.WizardState(
               shop.id(), listingId, material, actualSlot, mode, buyPrice, sellPrice, initialStock, maxStock
            );
            this.wizardStates.put(player.getUniqueId(), state);
            this.openWizard(player, state);
         }
      } else {
         player.sendMessage(Component.text("[CVE Shop] Pegang item produk di main hand sebelum klik Tambah Produk.", NamedTextColor.YELLOW));
      }
   }

   private void handleWizardClick(Player player, AdminShopGuiEditor.WizardHolder holder, int rawSlot, ClickType click) {
      AdminShopGuiEditor.WizardState state = this.wizardStates.get(player.getUniqueId());
      if (state != null && state.shopId.equals(holder.shopId) && state.listingId.equals(holder.listingId)) {
         double step = AdminInputRules.priceStep(click.isRightClick(), click.isShiftClick());
         switch (rawSlot) {
            case 10:
               state.mode = nextMode(state.mode);
               if (!state.mode.canBuy()) {
                  state.initialStock = 0;
               } else if (state.initialStock == 0) {
                  state.initialStock = Math.min(512, state.maxStock);
               }

               this.openWizard(player, state);
               break;
            case 11:
               state.buyPrice = clampPrice(state.buyPrice - step);
               this.openWizard(player, state);
            case 12:
            case 15:
            case 17:
            case 20:
            case 21:
            case 23:
            case 24:
            case 25:
            default:
               break;
            case 13:
               state.buyPrice = clampPrice(state.buyPrice + step);
               this.openWizard(player, state);
               break;
            case 14:
               state.sellPrice = clampPrice(state.sellPrice - step);
               this.openWizard(player, state);
               break;
            case 16:
               state.sellPrice = clampPrice(state.sellPrice + step);
               this.openWizard(player, state);
               break;
            case 18:
               state.initialStock = nextPreset(INITIAL_STOCK_PRESETS, state.initialStock);
               state.initialStock = Math.min(state.initialStock, state.maxStock);
               if (!state.mode.canBuy()) {
                  state.initialStock = 0;
               }

               this.openWizard(player, state);
               break;
            case 19:
               state.maxStock = nextPreset(MAX_STOCK_PRESETS, state.maxStock);
               state.initialStock = Math.min(state.initialStock, state.maxStock);
               this.openWizard(player, state);
               break;
            case 22:
               this.confirmAdd(player, state);
               break;
            case 26:
               this.wizardStates.remove(player.getUniqueId());
               this.openEditor(player, state.shopId, 0);
         }
      } else {
         player.closeInventory();
      }
   }

   private void confirmAdd(Player player, AdminShopGuiEditor.WizardState state) {
      ShopAdminService service = this.plugin.shopAdminService();
      if (service == null) {
         player.sendMessage(Component.text("[CVE Shop] Shop admin runtime belum siap.", NamedTextColor.RED));
      } else {
         double buy = state.mode.canBuy() ? state.buyPrice : 0.0;
         double sell = state.mode.canSell() ? state.sellPrice : 0.0;
         int initial = state.mode.canBuy() ? Math.min(state.initialStock, state.maxStock) : 0;
         if (state.mode.canBuy() && buy <= 0.0) {
            player.sendMessage(Component.text("[CVE Shop] Harga BUY harus lebih dari 0 untuk mode " + state.mode + ".", NamedTextColor.RED));
         } else if (state.mode.canSell() && sell <= 0.0) {
            player.sendMessage(Component.text("[CVE Shop] Harga SELL harus lebih dari 0 untuk mode " + state.mode + ".", NamedTextColor.RED));
         } else {
            ShopAdminService.Result result = service.addItem(
               player.getName(), state.shopId, state.listingId, state.material, state.actualSlot, state.mode, buy, sell, initial, state.maxStock
            );
            player.sendMessage(Component.text("[CVE Shop] " + result.message(), result.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
            if (result.success()) {
               this.wizardStates.remove(player.getUniqueId());
               this.openEditor(player, state.shopId, 0);
            }
         }
      }
   }

   public void openDashboard(Player player, int requestedPage) {
      if (this.canOpen(player)) {
         this.pendingNpcBind.remove(player.getUniqueId());
         this.categoryStates.remove(player.getUniqueId());
         List<String> ids = this.sortedShopIds();
         int pages = Math.max(1, (int)Math.ceil(ids.size() / 45.0));
         int page = Math.max(0, Math.min(requestedPage, pages - 1));
         AdminShopGuiEditor.DashboardHolder holder = new AdminShopGuiEditor.DashboardHolder(page);
         Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("CVE Shop Categories", NamedTextColor.DARK_GREEN));
         holder.attach(inventory);
         int start = page * 45;
         int end = Math.min(ids.size(), start + 45);

         for (int i = start; i < end; i++) {
            String shopId = ids.get(i);
            Shop shop = this.plugin.findRuntimeShop(shopId).orElse(null);
            if (shop != null) {
               int guiSlot = i - start;
               inventory.setItem(guiSlot, categoryIcon(shop));
               holder.shopByGuiSlot.put(guiSlot, shop.id());
            }
         }

         if (page > 0) {
            inventory.setItem(45, button(Material.ARROW, "Halaman Sebelumnya", "Page " + page + " / " + pages));
         }

         if (page + 1 < pages) {
            inventory.setItem(46, button(Material.ARROW, "Halaman Berikutnya", "Page " + (page + 2) + " / " + pages));
         }

         if (player.hasPermission(ADMIN)) inventory.setItem(47, button(Material.ARROW, "Kembali ke Menu Ekonomi", "Buka panel utama"));
         inventory.setItem(49, button(Material.COMPASS, "Refresh", "Muat ulang kategori dari runtime"));
         inventory.setItem(
            51, button(Material.BOOK, "Shop Category Manager", "Klik kategori untuk membuka editor", "Kategori baru dibuat aman lewat ShopAdminService")
         );
         inventory.setItem(
            53,
            this.canCreate(player)
               ? button(Material.LIME_DYE, "Buat Kategori Shop Baru", "Wizard chat: ID -> nama -> ukuran GUI", "Default: disabled dan belum dibind NPC")
               : button(Material.GRAY_DYE, "Buat Kategori Shop Baru", "Butuh permission cdrvephilimeconomy.shop.create")
         );
         player.openInventory(inventory);
      }
   }

   public void openEditor(Player player, String rawShopId, int requestedPage) {
      if (this.canOpen(player)) {
         this.pendingNpcBind.remove(player.getUniqueId());
         this.categoryStates.remove(player.getUniqueId());
         String shopId = rawShopId == null ? "" : rawShopId.trim().toLowerCase(Locale.ROOT);
         Shop shop = this.plugin.findRuntimeShop(shopId).orElse(null);
         if (shop == null) {
            player.sendMessage(Component.text("[CVE Shop] Shop tidak ditemukan: " + shopId, NamedTextColor.RED));
         } else {
            int pages = pageCount(shop);
            int page = Math.max(0, Math.min(requestedPage, pages - 1));
            AdminShopGuiEditor.EditorHolder holder = new AdminShopGuiEditor.EditorHolder(shop.id(), page);
            Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("CVE Editor: " + shop.id(), NamedTextColor.DARK_GREEN));
            holder.attach(inventory);
            List<ShopListing> listings = sortedListings(shop);
            int start = page * 45;
            int end = Math.min(listings.size(), start + 45);

            for (int i = start; i < end; i++) {
               int guiSlot = i - start;
               ShopListing listing = listings.get(i);
               inventory.setItem(guiSlot, listingIcon(listing));
               holder.listingByGuiSlot.put(guiSlot, listing.id());
            }

            if (page > 0) {
               inventory.setItem(45, button(Material.ARROW, "Halaman Sebelumnya", "Page " + page + " / " + pages));
            }

            if (page + 1 < pages) {
               inventory.setItem(46, button(Material.ARROW, "Halaman Berikutnya", "Page " + (page + 2) + " / " + pages));
            }

            inventory.setItem(47, button(Material.CHEST, "Kategori Shop", "Kembali ke daftar kategori"));
            inventory.setItem(
               48,
               this.canBind(player)
                  ? button(
                     Material.NAME_TAG,
                     shop.npcId() < 0 ? "Bind Citizens NPC" : "NPC #" + shop.npcId() + " (Bound)",
                     shop.npcId() < 0 ? "Klik lalu pilih Citizens NPC di dunia" : "Klik untuk Rebind / Unbind"
                  )
                  : button(Material.GRAY_DYE, "NPC Binding", "Butuh permission cdrvephilimeconomy.shop.bind")
            );
            inventory.setItem(49, button(Material.COMPASS, "Refresh", "Muat ulang daftar listing runtime"));
            inventory.setItem(
               51,
               button(
                  Material.BOOK,
                  "Shop Info",
                  "ID: " + shop.id(),
                  "Size: " + shop.size(),
                  "Listings: " + shop.listings().size(),
                  "Enabled: " + shop.enabled(),
                  "NPC: " + (shop.npcId() < 0 ? "UNBOUND" : "#" + shop.npcId())
               )
            );
            inventory.setItem(
               53,
               this.canManageItems(player)
                  ? button(Material.LIME_DYE, "Tambah Produk", "Item di main hand akan dijadikan produk baru", "Semua perubahan lewat ShopAdminService + audit")
                  : button(Material.GRAY_DYE, "Tambah Produk", "Butuh permission cdrvephilimeconomy.shop.item")
            );
            player.openInventory(inventory);
         }
      }
   }

   private void openWizard(Player player, AdminShopGuiEditor.WizardState state) {
      AdminShopGuiEditor.WizardHolder holder = new AdminShopGuiEditor.WizardHolder(state.shopId, state.listingId);
      Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("Tambah: " + state.material.name(), NamedTextColor.DARK_GREEN));
      holder.attach(inventory);
      ItemStack preview = new ItemStack(state.material);
      ItemMeta previewMeta = preview.getItemMeta();
      previewMeta.displayName(Component.text(state.listingId, NamedTextColor.GOLD));
      previewMeta.lore(
         List.of(Component.text("Shop: " + state.shopId, NamedTextColor.GRAY), Component.text("Target slot: " + state.actualSlot, NamedTextColor.GRAY))
      );
      preview.setItemMeta(previewMeta);
      inventory.setItem(4, preview);
      inventory.setItem(10, button(Material.COMPARATOR, "Mode: " + state.mode, "Klik untuk cycle BUY -> SELL -> BUY_SELL"));
      inventory.setItem(11, button(Material.RED_DYE, "BUY -", "Kiri: -1 | Shift+kiri: -10", "Kanan: -100 | Shift+kanan: -1000"));
      inventory.setItem(12, button(Material.GOLD_INGOT, "BUY Price: " + format(state.buyPrice), state.mode.canBuy() ? "Aktif" : "Tidak dipakai pada mode ini"));
      inventory.setItem(13, button(Material.LIME_DYE, "BUY +", "Kiri: +1 | Shift+kiri: +10", "Kanan: +100 | Shift+kanan: +1000"));
      inventory.setItem(14, button(Material.RED_DYE, "SELL -", "Kiri: -1 | Shift+kiri: -10", "Kanan: -100 | Shift+kanan: -1000"));
      inventory.setItem(15, button(Material.EMERALD, "SELL Price: " + format(state.sellPrice), state.mode.canSell() ? "Aktif" : "Tidak dipakai pada mode ini"));
      inventory.setItem(16, button(Material.LIME_DYE, "SELL +", "Kiri: +1 | Shift+kiri: +10", "Kanan: +100 | Shift+kanan: +1000"));
      inventory.setItem(
         18, button(Material.CHEST, "Initial Stock: " + state.initialStock, state.mode.canBuy() ? "Klik untuk cycle preset" : "SELL-only selalu mulai dari 0")
      );
      inventory.setItem(19, button(Material.BARREL, "Max Stock: " + state.maxStock, "Klik untuk cycle preset"));
      inventory.setItem(
         22, button(Material.EMERALD_BLOCK, "KONFIRMASI", "Simpan listing ke shops.yml secara aman", "Admin audit + backup + runtime reload tetap berlaku")
      );
      inventory.setItem(26, button(Material.BARRIER, "BATAL", "Kembali ke editor shop"));
      player.openInventory(inventory);
   }

   private static ItemStack categoryIcon(Shop shop) {
      Material icon = shop.npcId() >= 0 ? Material.EMERALD : Material.CHEST;
      ItemStack stack = new ItemStack(icon);
      ItemMeta meta = stack.getItemMeta();
      meta.displayName(Component.text(shop.id(), NamedTextColor.GOLD));
      meta.lore(
         List.of(
            Component.text("Size: " + shop.size(), NamedTextColor.GRAY),
            Component.text("Produk: " + shop.listings().size(), NamedTextColor.GRAY),
            Component.text("Enabled: " + shop.enabled(), shop.enabled() ? NamedTextColor.GREEN : NamedTextColor.RED),
            Component.text("NPC: " + (shop.npcId() < 0 ? "UNBOUND" : "#" + shop.npcId()), NamedTextColor.YELLOW),
            Component.text("Klik untuk buka Shop Editor", NamedTextColor.DARK_GRAY)
         )
      );
      stack.setItemMeta(meta);
      return stack;
   }

   private static ItemStack listingIcon(ShopListing listing) {
      ItemStack stack = new ItemStack(listing.material());
      ItemMeta meta = stack.getItemMeta();
      meta.displayName(Component.text(listing.id(), NamedTextColor.GOLD));
      meta.lore(
         List.of(
            Component.text("Material: " + listing.material().name(), NamedTextColor.GRAY),
            Component.text("Shop slot: " + listing.slot(), NamedTextColor.GRAY),
            Component.text("Mode: " + listing.mode(), NamedTextColor.YELLOW),
            Component.text("BUY: " + format(listing.buyPrice()), NamedTextColor.GREEN),
            Component.text("SELL: " + format(listing.sellPrice()), NamedTextColor.AQUA),
            Component.text("Max stock: " + listing.maxStock(), NamedTextColor.GRAY),
            Component.text("Klik untuk melihat detail di chat", NamedTextColor.DARK_GRAY)
         )
      );
      stack.setItemMeta(meta);
      return stack;
   }

   private static ItemStack button(Material material, String name, String... loreLines) {
      ItemStack stack = new ItemStack(material);
      ItemMeta meta = stack.getItemMeta();
      meta.displayName(Component.text(name, NamedTextColor.YELLOW));
      List<Component> lore = new ArrayList<>();

      for (String line : loreLines) {
         lore.add(Component.text(line, NamedTextColor.GRAY));
      }

      meta.lore(lore);
      stack.setItemMeta(meta);
      return stack;
   }

   private boolean canOpen(CommandSender sender) {
      return !(
         sender instanceof Player player
            && !player.isOp()
            && !player.hasPermission("cdrvephilimeconomy.admin")
            && !player.hasPermission("cdrvephilimeconomy.shop.view")
            && !player.hasPermission("cdrvephilimeconomy.shop.item")
            && !player.hasPermission("cdrvephilimeconomy.shop.create")
            && !player.hasPermission("cdrvephilimeconomy.shop.bind")
      );
   }

   private boolean canManageItems(CommandSender sender) {
      return !(
         sender instanceof Player player
            && !player.isOp()
            && !player.hasPermission("cdrvephilimeconomy.admin")
            && !player.hasPermission("cdrvephilimeconomy.shop.item")
      );
   }

   private boolean canCreate(CommandSender sender) {
      return !(
         sender instanceof Player player
            && !player.isOp()
            && !player.hasPermission("cdrvephilimeconomy.admin")
            && !player.hasPermission("cdrvephilimeconomy.shop.create")
      );
   }

   private boolean canBind(CommandSender sender) {
      return !(
         sender instanceof Player player
            && !player.isOp()
            && !player.hasPermission("cdrvephilimeconomy.admin")
            && !player.hasPermission("cdrvephilimeconomy.shop.bind")
      );
   }

   private List<String> sortedShopIds() {
      List<String> ids = new ArrayList<>(this.plugin.runtimeShopIds());
      ids.sort(String::compareToIgnoreCase);
      return ids;
   }

   private int dashboardPageCount() {
      return Math.max(1, (int)Math.ceil(this.plugin.runtimeShopIds().size() / 45.0));
   }

   private static ListingMode defaultMode(String shopId) {
      if ("food".equalsIgnoreCase(shopId)) {
         return ListingMode.BUY;
      } else {
         return !"ore".equalsIgnoreCase(shopId) && !"farmer".equalsIgnoreCase(shopId) && !"fisherman".equalsIgnoreCase(shopId)
            ? ListingMode.BUY_SELL
            : ListingMode.SELL;
      }
   }

   private static ListingMode nextMode(ListingMode mode) {
      return switch (mode) {
         case BUY -> ListingMode.SELL;
         case SELL -> ListingMode.BUY_SELL;
         case BUY_SELL -> ListingMode.BUY;
      };
   }

   private static int firstFreeSlot(Shop shop) {
      for (int slot = 0; slot < shop.size(); slot++) {
         if (shop.listingBySlot(slot) == null) {
            return slot;
         }
      }

      return -1;
   }

   private static String nextListingId(Shop shop, Material material) {
      String base = material.name().toLowerCase(Locale.ROOT);
      if (!shop.listings().containsKey(base)) {
         return base;
      } else {
         for (int i = 2; i <= 999; i++) {
            String candidate = base + "_" + i;
            if (!shop.listings().containsKey(candidate)) {
               return candidate;
            }
         }

         return base + "_new";
      }
   }

   private static int pageCount(Shop shop) {
      return Math.max(1, (int)Math.ceil(shop.listings().size() / 45.0));
   }

   private static List<ShopListing> sortedListings(Shop shop) {
      List<ShopListing> result = new ArrayList<>(shop.listings().values());
      result.sort(Comparator.comparingInt(ShopListing::slot).thenComparing(ShopListing::id));
      return result;
   }

   private static int nextPreset(int[] values, int current) {
      for (int value : values) {
         if (value > current) {
            return value;
         }
      }

      return values[0];
   }

   private static double clampPrice(double value) {
      return !Double.isFinite(value) ? 0.0 : Math.max(0.0, Math.min(1.0E9, Math.round(value * 100.0) / 100.0));
   }

   private static String format(double value) {
      return Math.rint(value) == value ? Long.toString((long)value) : String.format(Locale.ROOT, "%.2f", value);
   }

   private static final class BindingHolder implements InventoryHolder {
      private final String shopId;
      private Inventory inventory;

      private BindingHolder(String shopId) {
         this.shopId = shopId;
      }

      private void attach(Inventory inventory) {
         this.inventory = inventory;
      }

      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class CategoryCreateState {
      private final long started = System.nanoTime();
      private AdminShopGuiEditor.CategoryStage stage = AdminShopGuiEditor.CategoryStage.ID;
      private String shopId;
      private String displayName;
   }

   private static final class CategorySizeHolder implements InventoryHolder {
      private final String shopId;
      private final String displayName;
      private Inventory inventory;

      private CategorySizeHolder(String shopId, String displayName) {
         this.shopId = shopId;
         this.displayName = displayName;
      }

      private void attach(Inventory inventory) {
         this.inventory = inventory;
      }

      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static enum CategoryStage {
      ID,
      DISPLAY_NAME;
   }

   private static final class DashboardHolder implements InventoryHolder {
      private final int page;
      private final Map<Integer, String> shopByGuiSlot = new ConcurrentHashMap<>();
      private Inventory inventory;

      private DashboardHolder(int page) {
         this.page = page;
      }

      private void attach(Inventory inventory) {
         this.inventory = inventory;
      }

      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class EditorHolder implements InventoryHolder {
      private final String shopId;
      private final int page;
      private final Map<Integer, String> listingByGuiSlot = new ConcurrentHashMap<>();
      private Inventory inventory;

      private EditorHolder(String shopId, int page) {
         this.shopId = shopId;
         this.page = page;
      }

      private void attach(Inventory inventory) {
         this.inventory = inventory;
      }

      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class WizardHolder implements InventoryHolder {
      private final String shopId;
      private final String listingId;
      private Inventory inventory;

      private WizardHolder(String shopId, String listingId) {
         this.shopId = shopId;
         this.listingId = listingId;
      }

      private void attach(Inventory inventory) {
         this.inventory = inventory;
      }

      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class WizardState {
      private final String shopId;
      private final String listingId;
      private final Material material;
      private final int actualSlot;
      private ListingMode mode;
      private double buyPrice;
      private double sellPrice;
      private int initialStock;
      private int maxStock;

      private WizardState(
         String shopId,
         String listingId,
         Material material,
         int actualSlot,
         ListingMode mode,
         double buyPrice,
         double sellPrice,
         int initialStock,
         int maxStock
      ) {
         this.shopId = shopId;
         this.listingId = listingId;
         this.material = material;
         this.actualSlot = actualSlot;
         this.mode = mode;
         this.buyPrice = buyPrice;
         this.sellPrice = sellPrice;
         this.initialStock = initialStock;
         this.maxStock = maxStock;
      }
   }
}
