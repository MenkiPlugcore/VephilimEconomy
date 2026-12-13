package id.vephilim.economy;

import id.vephilim.economy.admin.AdminAuditService;
import id.vephilim.economy.admin.AdminShopGuiEditor;
import id.vephilim.economy.admin.RoyalAdminPanel;
import id.vephilim.economy.admin.ShopAdminService;
import id.vephilim.economy.audit.AuditService;
import id.vephilim.economy.command.CveCommand;
import id.vephilim.economy.diagnostic.DoctorService;
import id.vephilim.economy.economy.EconomyBridge;
import id.vephilim.economy.economy.VaultEconomyBridge;
import id.vephilim.economy.gui.ShopGuiListener;
import id.vephilim.economy.gui.ShopGuiService;
import id.vephilim.economy.gui.ShopInventoryHolder;
import id.vephilim.economy.npc.CitizensNpcListener;
import id.vephilim.economy.pricing.DynamicPricingService;
import id.vephilim.economy.shop.Shop;
import id.vephilim.economy.shop.ShopListing;
import id.vephilim.economy.shop.ShopRegistry;
import id.vephilim.economy.storage.StockRepository;
import id.vephilim.economy.transaction.PendingTransactionJournal;
import id.vephilim.economy.transaction.PlayerTransactionStateListener;
import id.vephilim.economy.transaction.RuntimeSafetyState;
import id.vephilim.economy.transaction.TransactionService;
import id.vephilim.economy.transaction.TransactionType;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredServiceProvider;
import com.arunika.aruapi.paper.AruPlugin;

public final class VephilimEconomy extends AruPlugin {
   private RuntimeSafetyState safetyState;
   private PendingTransactionJournal pendingJournal;
   private EconomyBridge economy;
   private RegisteredServiceProvider<Economy> economyRegistration;
   private id.vephilim.economy.transaction.ReceiptFeed receipts;
   private org.bukkit.scheduler.BukkitTask receiptTask;
   private ShopRegistry shopRegistry;
   private StockRepository stockRepository;
   private DynamicPricingService dynamicPricingService;
   private AuditService auditService;
   private AdminAuditService adminAuditService;
   private ShopAdminService shopAdminService;
   private TransactionService transactionService;
   private ShopGuiService guiService;
   private CitizensNpcListener citizensNpcListener;
   private ShopGuiListener shopGuiListener;
   private PlayerTransactionStateListener transactionStateListener;

   @Override
   protected void onAruEnable() throws IOException {
      for (org.bukkit.plugin.Plugin other : this.getServer().getPluginManager().getPlugins()) {
         if (other != this && other.getName().equalsIgnoreCase("CdrVephilimEconomy")) {
            throw new IOException("Remove legacy CdrVephilimEconomy JAR before enabling VephilimEconomy; do not run both.");
         }
      }
      String migration = LegacyDataMigration.prepare(this.getDataFolder().toPath());
      this.getLogger().info("Data migration: " + migration);
      this.saveDefaultConfig();
      this.ensureResource("shops.yml");
      this.ensureResource("pricing.yml");
      this.safetyState = new RuntimeSafetyState(this.getDataFolder(), this.getLogger());
      this.safetyState.load();
      this.pendingJournal = new PendingTransactionJournal(this.getDataFolder(), this.getLogger());
      PendingTransactionJournal.ScanResult startupPending = this.pendingJournal.scanPending();
      if (startupPending.total() > 0) {
         String reason = "PENDING_TRANSACTION_RECOVERY_REQUIRED: " + startupPending.summary();
         if (!this.safetyState.isStopped()) {
            this.safetyState.trip(startupPending.firstTransactionId(), reason);
         }

         this.getLogger()
            .severe(
               "Ditemukan pending transaction journal setelah startup/crash. Ekonomi dikunci sampai rekonsiliasi manual dan /cve safety unlock CONFIRM. "
                  + startupPending.summary()
            );
      }

      this.economy = this.setupEconomy();
      if (this.economy == null) {
         this.getLogger().severe("Vault ditemukan, tetapi tidak ada economy provider yang terdaftar. Plugin dinonaktifkan.");
         this.getServer().getPluginManager().disablePlugin(this);
      } else {
         this.receipts = new id.vephilim.economy.transaction.ReceiptFeed();
         this.bridge().register("vephilim.economy", 1, request -> {
            if (!this.receiptAuthorityReady()) return java.util.Map.of("state", "UNAVAILABLE");
            return this.receipts.query(request, java.time.Instant.now());
         });
         ShopRegistry initialRegistry = new ShopRegistry();

         try {
            initialRegistry.load(new File(this.getDataFolder(), "shops.yml"), this.getLogger());
         } catch (IOException var10) {
            this.getLogger().severe("Gagal memuat shops.yml secara aman: " + var10.getMessage());
            this.getServer().getPluginManager().disablePlugin(this);
            return;
         }

         StockRepository candidateStockRepository = new StockRepository(new File(this.getDataFolder(), "stock.yml"), this.getLogger());

         try {
            candidateStockRepository.load(initialRegistry);
         } catch (IOException var9) {
            this.getLogger().severe("Gagal memuat persistent stock secara aman: " + var9.getMessage());
            this.getLogger().severe("Plugin dinonaktifkan untuk mencegah reset/dupe stock yang tidak terdeteksi.");
            this.getServer().getPluginManager().disablePlugin(this);
            return;
         }

         this.stockRepository = candidateStockRepository;

         VephilimEconomy.RuntimeSettings initialSettings;
         try {
            initialSettings = this.readSettingsStrictFromDisk();
            this.reloadConfig();
         } catch (IOException var8) {
            this.getLogger().severe("Gagal memuat config.yml secara aman: " + var8.getMessage());
            this.getServer().getPluginManager().disablePlugin(this);
            return;
         }

         try {
            this.installRuntime(initialRegistry, initialSettings);
         } catch (IOException var7) {
            this.getLogger().severe("Gagal menyiapkan runtime economy: " + var7.getMessage());
            this.getServer().getPluginManager().disablePlugin(this);
            return;
         }

         this.adminAuditService = new AdminAuditService(this);
         this.shopAdminService = new ShopAdminService(this, this.stockRepository, this.adminAuditService);
         PluginCommand command = this.getCommand("veconomy");
         if (command == null) {
            this.getLogger().severe("Command /veconomy tidak terdaftar di plugin.yml. Plugin dinonaktifkan.");
            this.getServer().getPluginManager().disablePlugin(this);
         } else {
            CveCommand commandHandler = new CveCommand(this);
            command.setExecutor(commandHandler);
            command.setTabCompleter(commandHandler);
            this.logDiagnostics("Startup");
            // Install once per enable, outside the reloadable commerce listeners.
            this.getServer().getPluginManager().registerEvents(new AdminShopGuiEditor(this), this);
            this.getLogger().info("Shop Editor ready: /cve shop editor");
            RoyalAdminPanel.install(this);
            this.receiptTask = this.getServer().getScheduler().runTaskTimer(this, this::deliverReceipts, 1L, 1L);
         }
      }
   }

   @Override
   protected void onAruDisable() {
      if (this.receiptTask != null) { this.receiptTask.cancel(); this.receiptTask = null; }
      if (this.receipts != null) { this.receipts.close(); this.receipts = null; }
      this.economyRegistration = null;
      this.closeOpenShopInventories();
      this.unregisterRuntimeListeners();
      if (this.transactionService != null) {
         this.transactionService.clearState();
         this.transactionService = null;
      }

      if (this.stockRepository != null) {
         try {
            this.stockRepository.flush();
            this.getLogger().info("Stock snapshot berhasil di-flush saat shutdown.");
         } catch (IOException var5) {
            this.getLogger().severe("Gagal flush stock saat shutdown: " + var5.getMessage());
         } finally {
            this.stockRepository = null;
         }
      }

      if (this.auditService != null) {
         this.auditService.close();
         this.auditService = null;
      }

      this.shopAdminService = null;
      this.adminAuditService = null;
      this.dynamicPricingService = null;
      this.shopRegistry = null;
      this.guiService = null;
      this.economy = null;
   }

   public synchronized VephilimEconomy.ReloadResult reloadRuntime() {
      if (!org.bukkit.Bukkit.isPrimaryThread() || (this.transactionService != null && this.transactionService.inFlightCount() != 0))
         return new VephilimEconomy.ReloadResult(false, "Operation unavailable during transaction or outside main thread.");
      if (this.isEnabled() && this.stockRepository != null && this.economy != null && this.safetyState != null && this.pendingJournal != null) {
         ShopRegistry candidate = new ShopRegistry();

         try {
            candidate.load(new File(this.getDataFolder(), "shops.yml"), this.getLogger());
         } catch (IOException var18) {
            return new VephilimEconomy.ReloadResult(false, "shops.yml tidak valid: " + var18.getMessage());
         }

         if (candidate.rejectedDefinitionCount() > 0) {
            return new VephilimEconomy.ReloadResult(
               false, "Reload dibatalkan karena ada " + candidate.rejectedDefinitionCount() + " definisi shop yang ditolak. Runtime lama tetap aktif."
            );
         } else {
            VephilimEconomy.RuntimeSettings candidateSettings;
            try {
               candidateSettings = this.readSettingsStrictFromDisk();
            } catch (IOException var17) {
               return new VephilimEconomy.ReloadResult(false, "config.yml tidak valid: " + var17.getMessage() + ". Runtime lama tetap aktif.");
            }

            DynamicPricingService newPricing;
            try {
               newPricing = this.loadPricing(candidate);
            } catch (IOException var16) {
               return new VephilimEconomy.ReloadResult(false, "pricing.yml tidak valid: " + var16.getMessage() + ". Runtime lama tetap aktif.");
            }

            AuditService newAudit;
            try {
               newAudit = this.createAuditService(candidateSettings);
            } catch (IOException var15) {
               return new VephilimEconomy.ReloadResult(false, "Audit service baru gagal dibuka: " + var15.getMessage());
            }

            TransactionService newTransactions = this.createTransactionService(newAudit, candidateSettings, newPricing);
            ShopGuiService newGui = new ShopGuiService(this, this.stockRepository, this.economy, newPricing, candidateSettings.bulkAmount());
            CitizensNpcListener newCitizensListener = new CitizensNpcListener(this, candidate, newGui, this.safetyState);
            ShopGuiListener newGuiListener = new ShopGuiListener(
               this, candidate, newGui, newTransactions, this.economy, candidateSettings.bulkAmount(), candidateSettings.maxNpcDistance()
            );
            PlayerTransactionStateListener newStateListener = new PlayerTransactionStateListener(newTransactions);

            try {
               this.getServer().getPluginManager().registerEvents(newCitizensListener, this);
               this.getServer().getPluginManager().registerEvents(newGuiListener, this);
               this.getServer().getPluginManager().registerEvents(newStateListener, this);
            } catch (RuntimeException var14) {
               unregisterListeners(newCitizensListener, newGuiListener, newStateListener);
               newAudit.close();
               return new VephilimEconomy.ReloadResult(false, "Listener runtime baru gagal diregistrasikan. Runtime lama tetap aktif: " + var14.getMessage());
            }

            try {
               this.stockRepository.reconcile(candidate);
            } catch (IOException var13) {
               unregisterListeners(newCitizensListener, newGuiListener, newStateListener);
               newAudit.close();
               return new VephilimEconomy.ReloadResult(false, "Stock reconcile gagal. Runtime lama tetap aktif: " + var13.getMessage());
            }

            this.closeOpenShopInventories();
            this.unregisterRuntimeListeners();
            if (this.transactionService != null) {
               this.transactionService.clearState();
            }

            if (this.auditService != null) {
               this.auditService.close();
            }

            this.shopRegistry = candidate;
            this.dynamicPricingService = newPricing;
            this.auditService = newAudit;
            this.transactionService = newTransactions;
            this.guiService = newGui;
            this.citizensNpcListener = newCitizensListener;
            this.shopGuiListener = newGuiListener;
            this.transactionStateListener = newStateListener;
            this.reloadConfig();
            this.logDiagnostics("Reload");
            int totalWarnings = candidate.configurationWarningCount() + newPricing.configurationWarningCount();
            String warningSuffix = totalWarnings > 0 ? " Ada " + totalWarnings + " warning konfigurasi; cek console." : "";
            String safetySuffix = this.safetyState.isStopped() ? " ECONOMY SAFETY STOP masih aktif; reload tidak mereset safety lock." : "";
            return new VephilimEconomy.ReloadResult(true, "Reload aman selesai. Restart server tidak diperlukan." + warningSuffix + safetySuffix);
         }
      } else {
         return new VephilimEconomy.ReloadResult(false, "Plugin belum berada pada runtime state yang dapat direload.");
      }
   }

   public DoctorService.Report runDoctor() {
      return new DoctorService(this, this.shopRegistry, this.stockRepository, this.auditService, this.safetyState, this.pendingJournal, this.economy).run();
   }

   public ShopAdminService shopAdminService() {
      return this.shopAdminService;
   }

   public AdminAuditService adminAuditService() {
      return this.adminAuditService;
   }

   public DynamicPricingService dynamicPricingService() {
      return this.dynamicPricingService;
   }

   public boolean isEconomySafetyStopped() {
      return this.safetyState != null && this.safetyState.isStopped();
   }

   public Optional<Shop> findRuntimeShop(String rawShopId) {
      return this.shopRegistry != null && rawShopId != null ? this.shopRegistry.findById(rawShopId.trim().toLowerCase(Locale.ROOT)) : Optional.empty();
   }

   public List<String> runtimeShopIds() {
      if (this.shopRegistry == null) {
         return Collections.emptyList();
      } else {
         List<String> ids = new ArrayList<>();

         for (Shop shop : this.shopRegistry.all()) {
            ids.add(shop.id());
         }

         return Collections.unmodifiableList(ids);
      }
   }

   public List<String> runtimeListingIds(String rawShopId) {
      Optional<Shop> shop = this.findRuntimeShop(rawShopId);
      return shop.isEmpty() ? Collections.emptyList() : List.copyOf(shop.get().listings().keySet());
   }

   public List<String> shopListLines() {
      if (this.shopRegistry != null && this.shopRegistry.shopCount() != 0) {
         List<String> lines = new ArrayList<>();

         for (Shop shop : this.shopRegistry.all()) {
            String manager = shop.manager().isBlank() ? "-" : shop.manager();
            lines.add(
               "§e"
                  + shop.id()
                  + " §7| "
                  + (shop.enabled() ? "§aENABLED" : "§cDISABLED")
                  + " §7| npc=§f"
                  + shop.npcId()
                  + " §7| listings=§f"
                  + shop.listings().size()
                  + " §7| manager=§f"
                  + manager
            );
         }

         return lines;
      } else {
         return List.of("§7Belum ada shop runtime.");
      }
   }

   public List<String> shopInfoLines(String rawShopId) {
      Optional<Shop> optional = this.findRuntimeShop(rawShopId);
      if (optional.isEmpty()) {
         return List.of("§cShop tidak ditemukan: " + rawShopId);
      } else {
         Shop shop = optional.get();
         String manager = shop.manager().isBlank() ? "-" : shop.manager();
         List<String> lines = new ArrayList<>();
         lines.add("§6[CVE Shop] §f" + shop.id() + " §7- " + shop.displayName());
         lines.add("§7enabled=§f" + shop.enabled() + " §7npc=§f" + shop.npcId() + " §7size=§f" + shop.size() + " §7manager=§f" + manager);
         if (shop.listings().isEmpty()) {
            lines.add("§7Listings: kosong");
            return lines;
         } else {
            lines.add("§7Listings:");

            for (ShopListing listing : shop.listings().values()) {
               int stock = this.stockRepository == null ? -1 : this.stockRepository.getStock(shop.id(), listing.id());
               String buyDisplay = Double.toString(listing.buyPrice());
               String sellDisplay = Double.toString(listing.sellPrice());
               String dynamic = "";
               if (this.dynamicPricingService != null && this.dynamicPricingService.isDynamic(shop.id(), listing.id())) {
                  DynamicPricingService.PriceQuote buy = this.dynamicPricingService.quote(shop, listing, stock, TransactionType.BUY);
                  DynamicPricingService.PriceQuote sell = this.dynamicPricingService.quote(shop, listing, stock, TransactionType.SELL);
                  buyDisplay = buyDisplay + "→" + buy.effectivePrice();
                  sellDisplay = sellDisplay + "→" + sell.effectivePrice();
                  dynamic = " dynamic=x" + buy.multiplier();
               }

               lines.add(
                  "§f- "
                     + listing.id()
                     + " §7"
                     + listing.material().name()
                     + " slot="
                     + listing.slot()
                     + " mode="
                     + listing.mode()
                     + " buy="
                     + buyDisplay
                     + " sell="
                     + sellDisplay
                     + " stock="
                     + stock
                     + "/"
                     + listing.maxStock()
                     + dynamic
               );
            }

            return lines;
         }
      }
   }

   public String statusSummary() {
      if (this.shopRegistry != null && this.stockRepository != null && this.safetyState != null && this.pendingJournal != null) {
         PendingTransactionJournal.ScanResult pending = this.pendingJournal.scanPending();
         String pricingStatus = this.dynamicPricingService == null ? "UNAVAILABLE" : this.dynamicPricingService.shortStatus();
         String summary = "version="
            + this.getDescription().getVersion()
            + ", shops="
            + this.shopRegistry.shopCount()
            + ", enabled="
            + this.shopRegistry.enabledShopCount()
            + ", npcBindings="
            + this.shopRegistry.activeBindingCount()
            + ", listings="
            + this.shopRegistry.listingCount()
            + ", stockEntries="
            + this.stockRepository.entryCount()
            + ", pricing="
            + pricingStatus
            + ", pendingTx="
            + pending.total()
            + ", configWarnings="
            + this.shopRegistry.configurationWarningCount()
            + ", safety="
            + this.safetyState.shortStatus();
         if (this.safetyState.isStopped()) {
            summary = summary
               + ", tx="
               + (this.safetyState.transactionId() == null ? "unknown" : this.safetyState.transactionId())
               + ", persisted="
               + this.safetyState.persistenceHealthy()
               + ", reason="
               + compactReason(this.safetyState.reason());
         }

         return summary;
      } else {
         return "runtime belum siap";
      }
   }

   /** Main-thread diagnostics read; never reconcile or write stock. */
   public int runtimeStock(String shopId, String listingId) {
      if (!org.bukkit.Bukkit.isPrimaryThread() || this.stockRepository == null || this.shopRegistry == null) return -1;
      Shop shop = this.shopRegistry.findById(shopId).orElse(null);
      if (shop == null || !shop.listings().containsKey(listingId)) return -1;
      return this.stockRepository.getStock(shopId, listingId);
   }

   public String pricingStatusSummary() {
      return this.dynamicPricingService == null
         ? "pricing runtime belum siap"
         : "pricing=" + this.dynamicPricingService.shortStatus() + ", warnings=" + this.dynamicPricingService.configurationWarningCount();
   }

   public String safetyStatusSummary() {
      if (this.safetyState != null && this.pendingJournal != null) {
         PendingTransactionJournal.ScanResult pending = this.pendingJournal.scanPending();
         return !this.safetyState.isStopped()
            ? "safety=OK, persistentLock=false, pendingTx=" + pending.total()
            : "safety="
               + this.safetyState.shortStatus()
               + ", persisted="
               + this.safetyState.persistenceHealthy()
               + ", pendingTx="
               + pending.total()
               + ", tx="
               + (this.safetyState.transactionId() == null ? "unknown" : this.safetyState.transactionId())
               + ", stoppedAt="
               + this.safetyState.stoppedAt()
               + ", reason="
               + compactReason(this.safetyState.reason());
      } else {
         return "safety runtime belum siap";
      }
   }

   public synchronized VephilimEconomy.ReloadResult unlockSafety(String actor) {
      if (!org.bukkit.Bukkit.isPrimaryThread() || (this.transactionService != null && this.transactionService.inFlightCount() != 0))
         return new VephilimEconomy.ReloadResult(false, "Operation unavailable during transaction or outside main thread.");
      if (!this.receiptProviderCurrent())
         return new VephilimEconomy.ReloadResult(false, "Vault provider unavailable or changed; restart required before recovery.");
      if (this.safetyState == null || this.stockRepository == null || this.pendingJournal == null) {
         return new VephilimEconomy.ReloadResult(false, "Safety/storage runtime belum siap.");
      } else if (!this.safetyState.isStopped()) {
         return new VephilimEconomy.ReloadResult(false, "Safety stop tidak sedang aktif.");
      } else {
         try {
            this.stockRepository.flush();
         } catch (IOException var4) {
            return new VephilimEconomy.ReloadResult(false, "Recovery ditolak karena stock snapshot tidak dapat di-flush: " + var4.getMessage());
         }

         PendingTransactionJournal.ArchiveResult archive = this.pendingJournal.archiveAll(actor);
         if (!archive.success()) {
            return new VephilimEconomy.ReloadResult(false, archive.message());
         } else {
            if (this.receipts != null) this.receipts.invalidate();
            RuntimeSafetyState.UnlockResult unlock = this.safetyState.unlock(actor);
            if (!unlock.success()) {
               return new VephilimEconomy.ReloadResult(false, unlock.message());
            } else {
               this.getLogger()
                  .warning(
                     "Safety recovery selesai oleh "
                        + actor
                        + ". Pending evidence archived="
                        + archive.archived()
                        + "; runtime transaksi dibuka kembali tanpa menghapus recovery history."
                  );
               return new VephilimEconomy.ReloadResult(true, unlock.message() + " " + archive.message());
            }
         }
      }
   }

   private void installRuntime(ShopRegistry registry, VephilimEconomy.RuntimeSettings settings) throws IOException {
      DynamicPricingService newPricing = this.loadPricing(registry);
      AuditService newAudit = this.createAuditService(settings);
      TransactionService newTransactions = this.createTransactionService(newAudit, settings, newPricing);
      ShopGuiService newGui = new ShopGuiService(this, this.stockRepository, this.economy, newPricing, settings.bulkAmount());
      CitizensNpcListener newCitizensListener = new CitizensNpcListener(this, registry, newGui, this.safetyState);
      ShopGuiListener newGuiListener = new ShopGuiListener(
         this, registry, newGui, newTransactions, this.economy, settings.bulkAmount(), settings.maxNpcDistance()
      );
      PlayerTransactionStateListener newStateListener = new PlayerTransactionStateListener(newTransactions);
      this.getServer().getPluginManager().registerEvents(newCitizensListener, this);
      this.getServer().getPluginManager().registerEvents(newGuiListener, this);
      this.getServer().getPluginManager().registerEvents(newStateListener, this);
      this.shopRegistry = registry;
      this.dynamicPricingService = newPricing;
      this.auditService = newAudit;
      this.transactionService = newTransactions;
      this.guiService = newGui;
      this.citizensNpcListener = newCitizensListener;
      this.shopGuiListener = newGuiListener;
      this.transactionStateListener = newStateListener;
   }

   private DynamicPricingService loadPricing(ShopRegistry registry) throws IOException {
      DynamicPricingService service = new DynamicPricingService(new File(this.getDataFolder(), "pricing.yml"), this.getLogger());

      try {
         service.load(registry);
         service.inheritChurnFrom(this.dynamicPricingService);
         return service;
      } catch (IllegalArgumentException var4) {
         throw new IOException("pricing policy validation failed: " + var4.getMessage(), var4);
      }
   }

   private AuditService createAuditService(VephilimEconomy.RuntimeSettings settings) throws IOException {
      return new AuditService(this, settings.localAuditEnabled(), settings.discordAuditEnabled(), settings.discordIncludeRejected(), settings.webhookUrl());
   }

   private TransactionService createTransactionService(AuditService audit, VephilimEconomy.RuntimeSettings settings, DynamicPricingService pricing) {
      return new TransactionService(
         this.economy,
         this.stockRepository,
         audit,
         this.getLogger(),
         this.safetyState,
         this.pendingJournal,
         pricing,
         this::closeOpenShopInventories,
         settings.cooldownMillis(),
         settings.maxAmount(),
         settings.auditRejected(),
         settings.auditBusyRejected(),
         this.economyRegistration.getPlugin().getName(),
         this.economyRegistration.getProvider().getName(),
         receipt -> {
            if (this.receiptAuthorityReady()) this.receipts.offer(receipt, java.time.Instant.now());
         },
         this::receiptProviderCurrent
      );
   }

   private VephilimEconomy.RuntimeSettings readSettingsStrictFromDisk() throws IOException {
      File configFile = new File(this.getDataFolder(), "config.yml");
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(configFile);
      } catch (InvalidConfigurationException var4) {
         throw new IOException("Invalid YAML in config.yml: " + var4.getMessage(), var4);
      }

      return this.readSettings(yaml);
   }

   private VephilimEconomy.RuntimeSettings readSettings() {
      return this.readSettings(this.getConfig());
   }

   private VephilimEconomy.RuntimeSettings readSettings(ConfigurationSection config) {
      int maxAmount = clamp(config.getInt("transaction.max-amount", 64), 1, 2304);
      int bulkAmount = clamp(config.getInt("transaction.bulk-amount", 16), 1, maxAmount);
      long cooldownMillis = Math.max(0L, config.getLong("transaction.cooldown-ms", 250L));
      double maxNpcDistance = clamp(config.getDouble("npc.max-transaction-distance", 6.0), 1.0, 32.0);
      return new VephilimEconomy.RuntimeSettings(
         maxAmount,
         bulkAmount,
         cooldownMillis,
         maxNpcDistance,
         config.getBoolean("audit.log-rejected-transactions", true),
         config.getBoolean("audit.log-busy-rejections", false),
         config.getBoolean("audit.local-enabled", true),
         config.getBoolean("audit.discord.enabled", false),
         config.getBoolean("audit.discord.include-rejected", false),
         config.getString("audit.discord.webhook-url", "")
      );
   }

   private void logDiagnostics(String phase) {
      if (this.shopRegistry != null && this.stockRepository != null && this.safetyState != null && this.pendingJournal != null) {
         VephilimEconomy.RuntimeSettings settings = this.readSettings();
         PendingTransactionJournal.ScanResult pending = this.pendingJournal.scanPending();
         this.getLogger()
            .info(
               "VephilimEconomy "
                  + this.getDescription().getVersion()
                  + " "
                  + phase.toLowerCase()
                  + ": NPC-only shop, controlled pricing, persistent stock, guarded transactions, audit."
            );
         this.getLogger()
            .info(
               phase
                  + " diagnostics: shops="
                  + this.shopRegistry.shopCount()
                  + ", enabled="
                  + this.shopRegistry.enabledShopCount()
                  + ", npcBindings="
                  + this.shopRegistry.activeBindingCount()
                  + ", listings="
                  + this.shopRegistry.listingCount()
                  + ", stockEntries="
                  + this.stockRepository.entryCount()
                  + ", pricing="
                  + (this.dynamicPricingService == null ? "UNAVAILABLE" : this.dynamicPricingService.shortStatus())
                  + ", pendingTx="
                  + pending.total()
                  + ", rejectedDefinitions="
                  + this.shopRegistry.rejectedDefinitionCount()
                  + ", configWarnings="
                  + this.shopRegistry.configurationWarningCount()
                  + ", safety="
                  + this.safetyState.shortStatus()
                  + "."
            );
         this.getLogger()
            .info(
               "Transaction guard: cooldown="
                  + settings.cooldownMillis()
                  + "ms, bulk="
                  + settings.bulkAmount()
                  + ", max="
                  + settings.maxAmount()
                  + ", npcDistance="
                  + settings.maxNpcDistance()
                  + "."
            );
         this.getLogger()
            .info(
               "Audit policy: rejected="
                  + settings.auditRejected()
                  + ", busyRejected="
                  + settings.auditBusyRejected()
                  + ", discordIncludeRejected="
                  + settings.discordIncludeRejected()
                  + "."
            );
         if (this.adminAuditService != null && !this.adminAuditService.isWritable()) {
            this.getLogger().warning("Admin audit file tidak writable; perubahan shop beta.2 akan ditolak fail-closed.");
         }

         if (pending.total() > 0) {
            this.getLogger().severe("Pending transaction recovery required: " + pending.summary());
         }

         if (this.safetyState.isStopped()) {
            this.getLogger()
               .severe(
                  "Economy safety stop aktif dan persisten: tx="
                     + (this.safetyState.transactionId() == null ? "unknown" : this.safetyState.transactionId())
                     + ", persisted="
                     + this.safetyState.persistenceHealthy()
                     + ", reason="
                     + this.safetyState.reason()
               );
         }

         if (this.shopRegistry.activeBindingCount() == 0) {
            this.getLogger().warning("Tidak ada active NPC binding. Gunakan /cve shop bind dan /cve shop enable, atau edit shops.yml lalu /cve reload.");
         }
      }
   }

   private void unregisterRuntimeListeners() {
      if (this.citizensNpcListener != null) {
         HandlerList.unregisterAll(this.citizensNpcListener);
         this.citizensNpcListener = null;
      }

      if (this.shopGuiListener != null) {
         HandlerList.unregisterAll(this.shopGuiListener);
         this.shopGuiListener = null;
      }

      if (this.transactionStateListener != null) {
         HandlerList.unregisterAll(this.transactionStateListener);
         this.transactionStateListener = null;
      }
   }

   private static void unregisterListeners(CitizensNpcListener citizens, ShopGuiListener gui, PlayerTransactionStateListener state) {
      HandlerList.unregisterAll(citizens);
      HandlerList.unregisterAll(gui);
      HandlerList.unregisterAll(state);
   }

   private void closeOpenShopInventories() {
      for (Player player : this.getServer().getOnlinePlayers()) {
         if (player.getOpenInventory().getTopInventory().getHolder() instanceof ShopInventoryHolder) {
            player.closeInventory();
         }
      }
   }

   private EconomyBridge setupEconomy() {
      RegisteredServiceProvider<Economy> provider = this.getServer().getServicesManager().getRegistration(Economy.class);
      if (provider != null && provider.getProvider() != null) {
         this.getLogger().info("Vault economy provider: " + ((Economy)provider.getProvider()).getName());
         this.economyRegistration = provider;
         return new VaultEconomyBridge((Economy)provider.getProvider());
      } else {
         return null;
      }
   }

   private boolean receiptProviderCurrent() {
      var original = this.economyRegistration;
      var live = this.getServer().getServicesManager().getRegistration(Economy.class);
      return original != null && live != null && original.getPlugin().isEnabled()
         && live.getPlugin() == original.getPlugin() && live.getProvider() == original.getProvider();
   }

   private boolean receiptAuthorityReady() {
      return org.bukkit.Bukkit.isPrimaryThread() && this.isEnabled() && this.receipts != null
         && this.transactionService != null && this.safetyState != null && !this.safetyState.isStopped()
         && this.receiptProviderCurrent();
   }

   // Outside transaction locks; never roll back shop mutations for a notification failure.
   private void deliverReceipts() {
      var feed = this.receipts;
      if (feed == null || !this.isEnabled()) return;
      if (!this.receiptProviderCurrent()) { feed.close(); this.receiptTask.cancel(); return; }
      if (!this.receiptAuthorityReady()) { feed.invalidate(); return; }
      long started = System.nanoTime();
      for (int i = 0; i < 16; i++) {
         if (i > 0 && System.nanoTime() - started >= 1_000_000L) return;
         if (!this.isEnabled() || this.receipts != feed) return;
         if (!this.receiptProviderCurrent()) { feed.close(); this.receiptTask.cancel(); return; }
         if (!this.receiptAuthorityReady()) { feed.invalidate(); return; }
         var receipt = feed.poll(java.time.Instant.now());
         if (receipt == null) return;
         var target = this.getServer().getPluginManager().getPlugin("VephilimProfessions");
         if (target == null || !target.isEnabled()) { feed.deliveryMiss(); continue; }
         try {
            var report = this.events().publish("vephilim.economy.committed", 1, receipt.payload(),
                java.util.List.of(new com.arunika.aruapi.events.EventBus.Target(target.getName(), target)));
            if (report.deliveries().isEmpty() || report.deliveries().stream().anyMatch(d -> !d.status().equals("DELIVERED"))) feed.deliveryMiss();
         } catch (RuntimeException | LinkageError failure) { feed.deliveryMiss(); }
      }
   }

   private void ensureResource(String name) {
      File file = new File(this.getDataFolder(), name);
      if (!file.exists()) {
         this.saveResource(name, false);
      }
   }

   private static String compactReason(String reason) {
      if (reason == null) {
         return "unknown";
      } else {
         String compact = reason.replace('\n', ' ').replace('\r', ' ');
         return compact.length() <= 160 ? compact : compact.substring(0, 157) + "...";
      }
   }

   private static int clamp(int value, int min, int max) {
      return Math.max(min, Math.min(max, value));
   }

   private static double clamp(double value, double min, double max) {
      return !Double.isFinite(value) ? min : Math.max(min, Math.min(max, value));
   }

   public record ReloadResult(boolean success, String message) {
   }

   private record RuntimeSettings(
      int maxAmount,
      int bulkAmount,
      long cooldownMillis,
      double maxNpcDistance,
      boolean auditRejected,
      boolean auditBusyRejected,
      boolean localAuditEnabled,
      boolean discordAuditEnabled,
      boolean discordIncludeRejected,
      String webhookUrl
   ) {
   }
}
