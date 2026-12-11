package id.cdr.vephilimeconomy.storage;

import id.cdr.vephilimeconomy.shop.Shop;
import id.cdr.vephilimeconomy.shop.ShopListing;
import id.cdr.vephilimeconomy.shop.ShopRegistry;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class StockRepository {
   private static final int SCHEMA_VERSION = 1;
   private final File file;
   private final File backupFile;
   private final File tempFile;
   private final File initializedMarker;
   private final Logger logger;
   private final Map<String, Integer> stocks = new HashMap<>();

   public StockRepository(File file, Logger logger) {
      this.file = file;
      this.backupFile = new File(file.getParentFile(), file.getName() + ".bak");
      this.tempFile = new File(file.getParentFile(), file.getName() + ".tmp");
      this.initializedMarker = new File(file.getParentFile(), file.getName() + ".initialized");
      this.logger = logger;
   }

   public synchronized void load(ShopRegistry registry) throws IOException {
      this.stocks.clear();
      boolean snapshotExists = this.file.exists() || this.backupFile.exists() || this.tempFile.exists();
      if (!snapshotExists && this.initializedMarker.exists()) {
         throw new IOException("Semua snapshot stock hilang setelah storage pernah diinisialisasi. Refusing to reset stock to initial-stock.");
      } else {
         StockRepository.LoadResult loaded = this.loadBestSnapshot(registry);
         YamlConfiguration yaml = loaded.yaml();
         boolean changed = loaded.recovered() || yaml.getInt("meta.schema", -1) != 1;

         for (Shop shop : registry.all()) {
            for (ShopListing listing : shop.listings().values()) {
               String key = key(shop.id(), listing.id());
               String yamlPath = path(shop.id(), listing.id());
               Object raw = yaml.get(yamlPath);
               int value;
               if (raw == null) {
                  value = listing.initialStock();
                  changed = true;
               } else if (raw instanceof Number number && isWholeNumber(number)) {
                  long longValue = number.longValue();
                  if (longValue >= -2147483648L && longValue <= 2147483647L) {
                     int stored = (int)longValue;
                     int clamped = Math.max(0, Math.min(listing.maxStock(), stored));
                     if (clamped != stored) {
                        this.logger.warning("Stock " + shop.id() + "/" + listing.id() + " berada di luar bounds dan di-clamp: " + stored + " -> " + clamped);
                        changed = true;
                     }

                     value = clamped;
                  } else {
                     this.logger.warning("Stock " + shop.id() + "/" + listing.id() + " di luar range integer. Menggunakan initial-stock.");
                     value = listing.initialStock();
                     changed = true;
                  }
               } else {
                  this.logger.warning("Stock " + shop.id() + "/" + listing.id() + " bukan bilangan bulat valid. Menggunakan initial-stock.");
                  value = listing.initialStock();
                  changed = true;
               }

               this.stocks.put(key, value);
            }
         }

         if (changed || !this.file.exists()) {
            this.persist();
         } else if (!this.backupFile.exists()) {
            this.refreshBackupBestEffort();
         }

         this.ensureInitializedMarker();
         this.cleanupStaleTemp();
      }
   }

   public synchronized void reconcile(ShopRegistry registry) throws IOException {
      Map<String, Integer> previous = new HashMap<>(this.stocks);
      Map<String, Integer> next = new HashMap<>();
      int added = 0;
      int removed = 0;
      int clamped = 0;

      for (Shop shop : registry.all()) {
         for (ShopListing listing : shop.listings().values()) {
            String key = key(shop.id(), listing.id());
            Integer existing = previous.get(key);
            int value;
            if (existing == null) {
               value = listing.initialStock();
               added++;
            } else {
               value = Math.max(0, Math.min(listing.maxStock(), existing));
               if (value != existing) {
                  clamped++;
               }
            }

            next.put(key, value);
         }
      }

      for (String key : previous.keySet()) {
         if (!next.containsKey(key)) {
            removed++;
         }
      }

      this.stocks.clear();
      this.stocks.putAll(next);

      try {
         this.persist();
         this.ensureInitializedMarker();
         this.cleanupStaleTemp();
         this.logger
            .info("Runtime stock reconcile selesai: entries=" + this.stocks.size() + ", added=" + added + ", removed=" + removed + ", clamped=" + clamped + ".");
      } catch (IOException var14) {
         this.stocks.clear();
         this.stocks.putAll(previous);
         this.cleanupStaleTemp();
         throw var14;
      }
   }

   public synchronized int getStock(String shopId, String listingId) {
      return this.stocks.getOrDefault(key(shopId, listingId), 0);
   }

   public synchronized void setStock(String shopId, ShopListing listing, int newStock) throws IOException {
      if (newStock >= 0 && newStock <= listing.maxStock()) {
         String key = key(shopId, listing.id());
         Integer previous = this.stocks.put(key, newStock);

         try {
            this.persist();
            this.ensureInitializedMarker();
         } catch (IOException var7) {
            if (previous == null) {
               this.stocks.remove(key);
            } else {
               this.stocks.put(key, previous);
            }

            this.cleanupStaleTemp();
            throw var7;
         }
      } else {
         throw new IllegalArgumentException("Stock out of bounds for " + shopId + "/" + listing.id());
      }
   }

   public synchronized void flush() throws IOException {
      this.persist();
      this.ensureInitializedMarker();
   }

   public synchronized int entryCount() {
      return this.stocks.size();
   }

   private StockRepository.LoadResult loadBestSnapshot(ShopRegistry registry) throws IOException {
      if (this.file.exists()) {
         try {
            YamlConfiguration yaml = this.loadStrict(this.file);
            this.validateStructure(yaml, registry, this.file);
            return new StockRepository.LoadResult(yaml, false);
         } catch (IOException var5) {
            this.logger.severe("stock.yml tidak valid: " + var5.getMessage());
            if (this.backupFile.exists()) {
               try {
                  YamlConfiguration backup = this.loadStrict(this.backupFile);
                  this.validateStructure(backup, registry, this.backupFile);
                  this.restoreMainFrom(this.backupFile);
                  this.logger.warning("stock.yml dipulihkan otomatis dari stock.yml.bak.");
                  return new StockRepository.LoadResult(backup, true);
               } catch (IOException var4) {
                  var5.addSuppressed(var4);
               }
            }

            throw var5;
         }
      } else if (this.backupFile.exists()) {
         YamlConfiguration backup = this.loadStrict(this.backupFile);
         this.validateStructure(backup, registry, this.backupFile);
         this.restoreMainFrom(this.backupFile);
         this.logger.warning("stock.yml hilang dan dipulihkan dari stock.yml.bak.");
         return new StockRepository.LoadResult(backup, true);
      } else {
         if (this.tempFile.exists()) {
            try {
               YamlConfiguration temp = this.loadStrict(this.tempFile);
               this.validateStructure(temp, registry, this.tempFile);
               this.restoreMainFrom(this.tempFile);
               this.logger.warning("stock.yml dipulihkan dari temporary snapshot karena snapshot utama/backup tidak tersedia.");
               return new StockRepository.LoadResult(temp, true);
            } catch (IOException var6) {
               this.logger.warning("Temporary stock snapshot invalid dan diabaikan: " + var6.getMessage());
               this.cleanupStaleTemp();
            }
         }

         this.logger.info("Belum ada snapshot stock. Menginisialisasi storage baru dari initial-stock.");
         return new StockRepository.LoadResult(new YamlConfiguration(), false);
      }
   }

   private void persist() throws IOException {
      File parent = this.file.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Could not create plugin data folder: " + parent);
      } else {
         YamlConfiguration yaml = new YamlConfiguration();
         yaml.set("meta.schema", 1);
         yaml.set("meta.updated-at", Instant.now().toString());

         for (Entry<String, Integer> entry : this.stocks.entrySet()) {
            String[] parts = entry.getKey().split("\\|", 2);
            yaml.set(path(parts[0], parts[1]), entry.getValue());
         }

         try {
            yaml.save(this.tempFile);
            YamlConfiguration verified = this.loadStrict(this.tempFile);
            this.verifySnapshot(verified);
            moveReplace(this.tempFile, this.file);
            this.refreshBackupBestEffort();
         } catch (IOException var6) {
            this.cleanupStaleTemp();
            throw var6;
         }
      }
   }

   private void ensureInitializedMarker() throws IOException {
      File parent = this.initializedMarker.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Could not create stock marker directory: " + parent);
      } else {
         String marker = "schema=1" + System.lineSeparator() + "initialized-at=" + Instant.now() + System.lineSeparator();
         Files.writeString(
            this.initializedMarker.toPath(),
            marker,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE
         );
      }
   }

   private void verifySnapshot(YamlConfiguration yaml) throws IOException {
      if (yaml.getInt("meta.schema", -1) != 1) {
         throw new IOException("Temporary stock snapshot schema verification failed");
      } else {
         for (Entry<String, Integer> entry : this.stocks.entrySet()) {
            String[] parts = entry.getKey().split("\\|", 2);
            if (!(yaml.get(path(parts[0], parts[1])) instanceof Number number) || !isWholeNumber(number) || number.longValue() != entry.getValue().intValue()) {
               throw new IOException("Temporary stock snapshot verification failed for " + entry.getKey());
            }
         }
      }
   }

   private void validateStructure(YamlConfiguration yaml, ShopRegistry registry, File source) throws IOException {
      boolean hasConfiguredListings = registry.all().stream().anyMatch(shop -> !shop.listings().isEmpty());
      if (hasConfiguredListings) {
         if (yaml.getConfigurationSection("shops") == null) {
            throw new IOException(source.getName() + " tidak memiliki section shops");
         }
      }
   }

   private YamlConfiguration loadStrict(File source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(source);
         return yaml;
      } catch (InvalidConfigurationException var4) {
         throw new IOException("Invalid YAML in " + source.getName() + ": " + var4.getMessage(), var4);
      }
   }

   private void restoreMainFrom(File source) throws IOException {
      File recovery = new File(this.file.getParentFile(), this.file.getName() + ".recover");

      try {
         Files.copy(source.toPath(), recovery.toPath(), StandardCopyOption.REPLACE_EXISTING);
         moveReplace(recovery, this.file);
      } finally {
         try {
            Files.deleteIfExists(recovery.toPath());
         } catch (IOException var9) {
         }
      }
   }

   private void refreshBackupBestEffort() {
      if (this.file.exists()) {
         File backupTemp = new File(this.file.getParentFile(), this.backupFile.getName() + ".tmp");

         try {
            Files.copy(this.file.toPath(), backupTemp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            this.loadStrict(backupTemp);
            moveReplace(backupTemp, this.backupFile);
         } catch (IOException var5) {
            this.logger.warning("Gagal memperbarui stock backup: " + var5.getMessage());

            try {
               Files.deleteIfExists(backupTemp.toPath());
            } catch (IOException var4) {
            }
         }
      }
   }

   private void cleanupStaleTemp() {
      try {
         Files.deleteIfExists(this.tempFile.toPath());
      } catch (IOException var2) {
         this.logger.warning("Gagal membersihkan temporary stock file: " + var2.getMessage());
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private static boolean isWholeNumber(Number number) {
      double value = number.doubleValue();
      return Double.isFinite(value) && value == Math.rint(value);
   }

   private static String key(String shopId, String listingId) {
      return shopId + "|" + listingId;
   }

   private static String path(String shopId, String listingId) {
      return "shops." + shopId + "." + listingId;
   }

   private record LoadResult(YamlConfiguration yaml, boolean recovered) {
   }
}
