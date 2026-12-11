package id.cdr.vephilimeconomy.diagnostic;

import id.cdr.vephilimeconomy.audit.AuditService;
import id.cdr.vephilimeconomy.economy.EconomyBridge;
import id.cdr.vephilimeconomy.shop.Shop;
import id.cdr.vephilimeconomy.shop.ShopListing;
import id.cdr.vephilimeconomy.shop.ShopRegistry;
import id.cdr.vephilimeconomy.storage.StockRepository;
import id.cdr.vephilimeconomy.transaction.PendingTransactionJournal;
import id.cdr.vephilimeconomy.transaction.RuntimeSafetyState;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class DoctorService {
   private static final int STOCK_SCHEMA_VERSION = 1;
   private final JavaPlugin plugin;
   private final ShopRegistry runtimeRegistry;
   private final StockRepository stocks;
   private final AuditService audit;
   private final RuntimeSafetyState safety;
   private final PendingTransactionJournal pendingJournal;
   private final EconomyBridge economy;

   public DoctorService(
      JavaPlugin plugin,
      ShopRegistry runtimeRegistry,
      StockRepository stocks,
      AuditService audit,
      RuntimeSafetyState safety,
      PendingTransactionJournal pendingJournal,
      EconomyBridge economy
   ) {
      this.plugin = plugin;
      this.runtimeRegistry = runtimeRegistry;
      this.stocks = stocks;
      this.audit = audit;
      this.safety = safety;
      this.pendingJournal = pendingJournal;
      this.economy = economy;
   }

   public DoctorService.Report run() {
      List<DoctorService.Check> checks = new ArrayList<>();
      this.checkRuntime(checks);
      this.checkDependencies(checks);
      this.checkConfig(checks);
      this.checkShops(checks);
      this.checkNpcBindings(checks);
      this.checkStock(checks);
      this.checkPendingTransactions(checks);
      this.checkFilesystem(checks);
      this.checkAudit(checks);
      this.checkSafety(checks);
      return new DoctorService.Report(checks);
   }

   private void checkRuntime(List<DoctorService.Check> checks) {
      if (this.plugin.isEnabled()
         && this.runtimeRegistry != null
         && this.stocks != null
         && this.audit != null
         && this.safety != null
         && this.pendingJournal != null
         && this.economy != null) {
         checks.add(pass("runtime", "Plugin dan service utama aktif."));
      } else {
         checks.add(fail("runtime", "Ada runtime service yang belum siap."));
      }
   }

   private void checkDependencies(List<DoctorService.Check> checks) {
      Plugin citizens = this.plugin.getServer().getPluginManager().getPlugin("Citizens");
      if (citizens != null && citizens.isEnabled()) {
         checks.add(pass("Citizens", "enabled version=" + citizens.getPluginMeta().getVersion()));
      } else {
         checks.add(fail("Citizens", "dependency tidak ditemukan atau tidak enabled."));
      }

      Plugin vault = this.plugin.getServer().getPluginManager().getPlugin("Vault");
      if (vault != null && vault.isEnabled()) {
         checks.add(pass("Vault", "enabled version=" + vault.getPluginMeta().getVersion()));
      } else {
         checks.add(fail("Vault", "dependency tidak ditemukan atau tidak enabled."));
      }

      if (this.economy != null) {
         checks.add(pass("economy-provider", "Vault economy bridge tersedia."));
      } else {
         checks.add(fail("economy-provider", "Tidak ada economy provider aktif."));
      }
   }

   private void checkConfig(List<DoctorService.Check> checks) {
      File configFile = new File(this.plugin.getDataFolder(), "config.yml");

      try {
         this.loadStrict(configFile);
         checks.add(pass("config.yml", "YAML dapat dibaca secara strict."));
      } catch (IOException var4) {
         checks.add(fail("config.yml", compact(var4.getMessage())));
      }
   }

   private void checkShops(List<DoctorService.Check> checks) {
      File shopsFile = new File(this.plugin.getDataFolder(), "shops.yml");
      if (!shopsFile.isFile()) {
         checks.add(fail("shops.yml", "File tidak ditemukan."));
      } else {
         ShopRegistry diskRegistry = new ShopRegistry();

         try {
            diskRegistry.load(shopsFile, this.plugin.getLogger());
         } catch (IOException var5) {
            checks.add(fail("shops.yml", compact(var5.getMessage())));
            return;
         }

         if (diskRegistry.rejectedDefinitionCount() > 0) {
            checks.add(fail("shops.yml", "rejectedDefinitions=" + diskRegistry.rejectedDefinitionCount()));
         } else if (diskRegistry.configurationWarningCount() > 0) {
            checks.add(warn("shops.yml", "valid dengan configWarnings=" + diskRegistry.configurationWarningCount()));
         } else {
            checks.add(pass("shops.yml", "valid, shops=" + diskRegistry.shopCount() + ", listings=" + diskRegistry.listingCount()));
         }

         if (this.runtimeRegistry == null
            || this.runtimeRegistry.shopCount() == diskRegistry.shopCount()
               && this.runtimeRegistry.listingCount() == diskRegistry.listingCount()
               && this.runtimeRegistry.activeBindingCount() == diskRegistry.activeBindingCount()) {
            checks.add(pass("runtime-vs-disk", "Jumlah shop/listing/NPC binding runtime sesuai konfigurasi disk."));
         } else {
            checks.add(warn("runtime-vs-disk", "Konfigurasi disk berbeda dari runtime. Jalankan /cve reload bila perubahan memang ingin diterapkan."));
         }
      }
   }

   private void checkNpcBindings(List<DoctorService.Check> checks) {
      if (this.runtimeRegistry == null) {
         checks.add(fail("npc-bindings", "Shop registry runtime belum siap."));
      } else if (this.runtimeRegistry.activeBindingCount() == 0) {
         checks.add(warn("npc-bindings", "Tidak ada NPC shop aktif."));
      } else {
         int valid = 0;
         int missing = 0;
         int unspawned = 0;

         try {
            for (Shop shop : this.runtimeRegistry.all()) {
               if (shop.enabled() && shop.npcId() >= 0) {
                  NPC npc = CitizensAPI.getNPCRegistry().getById(shop.npcId());
                  if (npc == null) {
                     missing++;
                  } else if (npc.isSpawned() && npc.getEntity() != null) {
                     valid++;
                  } else {
                     unspawned++;
                  }
               }
            }
         } catch (RuntimeException var8) {
            checks.add(fail("npc-bindings", "Citizens API gagal diperiksa: " + compact(var8.getMessage())));
            return;
         }

         if (missing > 0) {
            checks.add(fail("npc-bindings", "valid=" + valid + ", missing=" + missing + ", unspawned=" + unspawned));
         } else if (unspawned > 0) {
            checks.add(warn("npc-bindings", "valid=" + valid + ", unspawned=" + unspawned + ". NPC mungkin berada di chunk/world yang belum aktif."));
         } else {
            checks.add(pass("npc-bindings", "Semua " + valid + " binding Citizens aktif dan spawned."));
         }
      }
   }

   private void checkStock(List<DoctorService.Check> checks) {
      if (this.runtimeRegistry != null && this.stocks != null) {
         File main = new File(this.plugin.getDataFolder(), "stock.yml");
         File backup = new File(this.plugin.getDataFolder(), "stock.yml.bak");
         File marker = new File(this.plugin.getDataFolder(), "stock.yml.initialized");
         File temp = new File(this.plugin.getDataFolder(), "stock.yml.tmp");
         DoctorService.SnapshotStatus mainStatus = this.inspectSnapshot(main, true);
         checks.add(new DoctorService.Check(mainStatus.level(), "stock.yml", mainStatus.detail()));
         DoctorService.SnapshotStatus backupStatus = this.inspectSnapshot(backup, false);
         checks.add(new DoctorService.Check(backupStatus.level(), "stock.yml.bak", backupStatus.detail()));
         if (marker.isFile()) {
            checks.add(pass("stock-marker", "stock.yml.initialized tersedia."));
         } else {
            checks.add(fail("stock-marker", "stock.yml.initialized hilang; perlindungan anti-reset storage melemah."));
         }

         if (temp.exists()) {
            checks.add(warn("stock-temp", "stock.yml.tmp masih ada; kemungkinan write sebelumnya terinterupsi."));
         } else {
            checks.add(pass("stock-temp", "Tidak ada stale temporary stock snapshot."));
         }
      } else {
         checks.add(fail("stock-runtime", "Stock service belum siap."));
      }
   }

   private DoctorService.SnapshotStatus inspectSnapshot(File file, boolean requireRuntimeMatch) {
      if (!file.isFile()) {
         return new DoctorService.SnapshotStatus(requireRuntimeMatch ? DoctorService.Level.FAIL : DoctorService.Level.WARN, "File tidak ditemukan.");
      } else {
         YamlConfiguration yaml;
         try {
            yaml = this.loadStrict(file);
         } catch (IOException var15) {
            return new DoctorService.SnapshotStatus(requireRuntimeMatch ? DoctorService.Level.FAIL : DoctorService.Level.WARN, compact(var15.getMessage()));
         }

         if (yaml.getInt("meta.schema", -1) != 1) {
            return new DoctorService.SnapshotStatus(
               requireRuntimeMatch ? DoctorService.Level.FAIL : DoctorService.Level.WARN, "schema tidak valid: " + yaml.getInt("meta.schema", -1)
            );
         } else {
            int expectedEntries = 0;
            int mismatch = 0;
            int invalid = 0;

            for (Shop shop : this.runtimeRegistry.all()) {
               for (ShopListing listing : shop.listings().values()) {
                  expectedEntries++;
                  if (yaml.get("shops." + shop.id() + "." + listing.id()) instanceof Number number && isWholeNumber(number)) {
                     long value = number.longValue();
                     if (value < 0L || value > listing.maxStock()) {
                        invalid++;
                     } else if (requireRuntimeMatch && value != this.stocks.getStock(shop.id(), listing.id())) {
                        mismatch++;
                     }
                  } else {
                     invalid++;
                  }
               }
            }

            if (invalid > 0) {
               return new DoctorService.SnapshotStatus(
                  requireRuntimeMatch ? DoctorService.Level.FAIL : DoctorService.Level.WARN, "invalidEntries=" + invalid + "/" + expectedEntries
               );
            } else {
               return mismatch > 0
                  ? new DoctorService.SnapshotStatus(DoctorService.Level.FAIL, "persisted/runtime mismatch=" + mismatch + "/" + expectedEntries)
                  : new DoctorService.SnapshotStatus(
                     DoctorService.Level.PASS, "schema OK, entries=" + expectedEntries + (requireRuntimeMatch ? ", runtime sinkron." : ", snapshot valid.")
                  );
            }
         }
      }
   }

   private void checkPendingTransactions(List<DoctorService.Check> checks) {
      if (this.pendingJournal == null) {
         checks.add(fail("pending-transactions", "Transaction journal service belum siap."));
      } else {
         PendingTransactionJournal.ScanResult scan = this.pendingJournal.scanPending();
         if (scan.total() == 0) {
            checks.add(pass("pending-transactions", "Tidak ada transaksi setengah jalan yang menunggu recovery."));
         } else {
            String detail = scan.summary();
            if (scan.corrupt() > 0) {
               detail = detail + "; ada evidence corrupt/invalid";
            }

            checks.add(fail("pending-transactions", detail));
            if (this.safety != null && !this.safety.isStopped()) {
               checks.add(fail("pending-safety-correlation", "Pending transaction ditemukan tetapi safety state tidak STOPPED. Restart/investigasi wajib."));
            }
         }
      }
   }

   private void checkFilesystem(List<DoctorService.Check> checks) {
      Path testFile = null;

      try {
         Files.createDirectories(this.plugin.getDataFolder().toPath());
         testFile = Files.createTempFile(this.plugin.getDataFolder().toPath(), ".cve-doctor-", ".tmp");
         Files.writeString(testFile, "doctor-write-test", StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
         Files.delete(testFile);
         testFile = null;
         checks.add(pass("filesystem", "Plugin data folder writable dan temporary file dapat dihapus."));
      } catch (IOException var12) {
         checks.add(fail("filesystem", compact(var12.getMessage())));
      } finally {
         if (testFile != null) {
            try {
               Files.deleteIfExists(testFile);
            } catch (IOException var11) {
            }
         }
      }
   }

   private void checkAudit(List<DoctorService.Check> checks) {
      if (this.audit == null) {
         checks.add(fail("audit", "Audit service belum siap."));
      } else {
         if (!this.audit.localEnabled()) {
            checks.add(warn("audit-local", "Local audit dinonaktifkan oleh config."));
         } else if (this.audit.localWriterReady()) {
            checks.add(pass("audit-local", "audit.log writer aktif."));
         } else {
            checks.add(fail("audit-local", "Local audit diaktifkan tetapi writer tidak tersedia."));
         }

         if (!this.audit.discordRequested()) {
            checks.add(pass("audit-discord", "Discord audit opsional sedang disabled."));
         } else if (!this.audit.discordConfigurationValid()) {
            checks.add(fail("audit-discord", "Discord audit enabled tetapi webhook URL kosong/tidak valid."));
         } else {
            checks.add(pass("audit-discord", "Webhook configuration valid secara lokal; network delivery tidak diping oleh doctor."));
         }
      }
   }

   private void checkSafety(List<DoctorService.Check> checks) {
      if (this.safety == null) {
         checks.add(fail("safety", "Safety service belum siap."));
      } else {
         File lock = new File(this.plugin.getDataFolder(), "safety.lock");
         File temp = new File(this.plugin.getDataFolder(), "safety.lock.tmp");
         if (this.safety.isStopped()) {
            String detail = this.safety.shortStatus()
               + ", persisted="
               + this.safety.persistenceHealthy()
               + ", tx="
               + (this.safety.transactionId() == null ? "unknown" : this.safety.transactionId())
               + ", reason="
               + compact(this.safety.reason());
            checks.add(fail("safety", detail));
            if (this.safety.persistenceHealthy() && !lock.isFile()) {
               checks.add(fail("safety-lock", "Safety state mengaku persisted tetapi safety.lock tidak ditemukan."));
            } else if (lock.isFile()) {
               checks.add(pass("safety-lock", "Persistent safety.lock tersedia."));
            }
         } else if (!lock.exists() && !temp.exists()) {
            checks.add(pass("safety", "Safety state OK dan tidak ada persistent lock aktif."));
         } else {
            checks.add(fail("safety", "Runtime safety=OK tetapi lock/temp file masih ada; restart/investigasi disarankan."));
         }
      }
   }

   private YamlConfiguration loadStrict(File source) throws IOException {
      if (!source.isFile()) {
         throw new IOException(source.getName() + " tidak ditemukan");
      } else {
         YamlConfiguration yaml = new YamlConfiguration();

         try {
            yaml.load(source);
            return yaml;
         } catch (InvalidConfigurationException var4) {
            throw new IOException("Invalid YAML in " + source.getName() + ": " + var4.getMessage(), var4);
         }
      }
   }

   private static boolean isWholeNumber(Number number) {
      double value = number.doubleValue();
      return Double.isFinite(value) && value == Math.rint(value);
   }

   private static String compact(String value) {
      if (value != null && !value.isBlank()) {
         String compact = value.replace('\n', ' ').replace('\r', ' ');
         return compact.length() <= 180 ? compact : compact.substring(0, 177) + "...";
      } else {
         return "unknown";
      }
   }

   private static DoctorService.Check pass(String name, String detail) {
      return new DoctorService.Check(DoctorService.Level.PASS, name, detail);
   }

   private static DoctorService.Check warn(String name, String detail) {
      return new DoctorService.Check(DoctorService.Level.WARN, name, detail);
   }

   private static DoctorService.Check fail(String name, String detail) {
      return new DoctorService.Check(DoctorService.Level.FAIL, name, detail);
   }

   public record Check(DoctorService.Level level, String name, String detail) {
   }

   public static enum Level {
      PASS,
      WARN,
      FAIL;
   }

   public record Report(List<DoctorService.Check> checks, int passCount, int warnCount, int failCount) {
      public Report(List<DoctorService.Check> checks) {
         this(
            Collections.unmodifiableList(new ArrayList<>(checks)),
            (int)checks.stream().filter(check -> check.level() == DoctorService.Level.PASS).count(),
            (int)checks.stream().filter(check -> check.level() == DoctorService.Level.WARN).count(),
            (int)checks.stream().filter(check -> check.level() == DoctorService.Level.FAIL).count()
         );
      }

      public boolean healthy() {
         return this.failCount == 0;
      }
   }

   private record SnapshotStatus(DoctorService.Level level, String detail) {
   }
}
