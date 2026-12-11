package id.cdr.vephilimeconomy.pricing;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class MarketStateRepository {
   public static final int SCHEMA_VERSION = 1;
   private final File file;
   private final File tempFile;
   private final File backupFile;
   private final Logger logger;
   private final Map<String, MarketStateRepository.Sample> samples = new LinkedHashMap<>();
   private boolean healthy = true;
   private String healthDetail = "OK";

   public MarketStateRepository(File dataFolder, Logger logger) {
      this.file = new File(dataFolder, "market-state.yml");
      this.tempFile = new File(dataFolder, "market-state.yml.tmp");
      this.backupFile = new File(dataFolder, "market-state.yml.bak");
      this.logger = logger;
   }

   public synchronized void load() {
      this.samples.clear();
      this.healthy = true;
      this.healthDetail = "OK";
      if (!this.file.exists()) {
         try {
            this.persistSnapshot(Map.of(), false);
            this.logger.info("Initialized durable market-state.yml schema v1.");
         } catch (IOException var11) {
            this.block("initial market-state persistence failed: " + var11.getMessage());
         }
      } else {
         try {
            YamlConfiguration yaml = loadStrict(this.file);
            int schema = yaml.getInt("meta.schema", -1);
            if (schema != 1) {
               throw new IOException("unsupported market-state schema v" + schema + " (expected v1)");
            }

            ConfigurationSection shops = yaml.getConfigurationSection("states");
            if (shops != null) {
               for (String shopId : shops.getKeys(false)) {
                  ConfigurationSection listings = shops.getConfigurationSection(shopId);
                  if (listings != null) {
                     for (String listingId : listings.getKeys(false)) {
                        ConfigurationSection section = listings.getConfigurationSection(listingId);
                        if (section != null) {
                           MarketStateRepository.Sample sample = this.parseSample(shopId, listingId, section);
                           this.samples.put(key(shopId, listingId), sample);
                        }
                     }
                  }
               }
            }

            Files.deleteIfExists(this.tempFile.toPath());
            this.logger.info("Loaded durable market state: samples=" + this.samples.size() + ".");
         } catch (Exception var12) {
            this.block("market-state.yml invalid: " + var12.getMessage());
         }
      }
   }

   public synchronized MarketStateRepository.Resolution resolve(
      String shopId,
      String listingId,
      int currentStock,
      double desiredMultiplier,
      String fingerprint,
      long nowMillis,
      long cooldownMillis,
      int minStockChangeToResample
   ) {
      if (!this.healthy) {
         return MarketStateRepository.Resolution.blocked(this.healthDetail);
      } else if (Double.isFinite(desiredMultiplier) && !(desiredMultiplier <= 0.0)) {
         String key = key(shopId, listingId);
         MarketStateRepository.Sample existing = this.samples.get(key);
         boolean policyChanged = existing != null && !existing.fingerprint().equals(fingerprint);
         boolean cooldownElapsed = existing == null || nowMillis - existing.sampledAtMillis() >= Math.max(0L, cooldownMillis);
         boolean stockMoved = existing == null || Math.abs((long)currentStock - existing.sampledStock()) >= Math.max(1, minStockChangeToResample);
         if (existing == null || policyChanged || cooldownElapsed && stockMoved) {
            long nextCount = existing == null ? 1L : Math.max(1L, existing.sampleCount() + 1L);
            MarketStateRepository.Sample candidate = new MarketStateRepository.Sample(
               shopId, listingId, currentStock, desiredMultiplier, fingerprint, nowMillis, nextCount
            );
            Map<String, MarketStateRepository.Sample> candidateMap = new LinkedHashMap<>(this.samples);
            candidateMap.put(key, candidate);

            try {
               this.persistSnapshot(candidateMap, true);
               this.samples.clear();
               this.samples.putAll(candidateMap);
               return MarketStateRepository.Resolution.ok(
                  candidate.multiplier(), candidate.sampledStock(), candidate.sampledAtMillis(), true, candidate.sampleCount()
               );
            } catch (IOException var22) {
               this.block("market-state persistence failed: " + var22.getMessage());
               return MarketStateRepository.Resolution.blocked(this.healthDetail);
            }
         } else {
            return MarketStateRepository.Resolution.ok(
               existing.multiplier(), existing.sampledStock(), existing.sampledAtMillis(), false, existing.sampleCount()
            );
         }
      } else {
         return MarketStateRepository.Resolution.blocked("desired multiplier is invalid");
      }
   }

   public synchronized boolean healthy() {
      return this.healthy;
   }

   public synchronized int sampleCount() {
      return this.samples.size();
   }

   public synchronized String healthDetail() {
      return this.healthDetail;
   }

   public synchronized String shortStatus() {
      return this.healthy ? "OK(samples=" + this.samples.size() + ")" : "BLOCKED(" + this.healthDetail + ")";
   }

   public synchronized MarketStateRepository.Sample sample(String shopId, String listingId) {
      return this.samples.get(key(shopId, listingId));
   }

   private MarketStateRepository.Sample parseSample(String shopId, String listingId, ConfigurationSection section) throws IOException {
      int sampledStock = section.getInt("sampled-stock", -1);
      double multiplier = section.getDouble("multiplier", Double.NaN);
      String fingerprint = section.getString("fingerprint", "");
      long sampledAt = section.getLong("sampled-at-epoch-ms", -1L);
      long sampleCount = section.getLong("sample-count", 0L);
      if (sampledStock < 0) {
         throw new IOException("negative sampled stock for " + shopId + "/" + listingId);
      } else if (!Double.isFinite(multiplier) || multiplier <= 0.0 || multiplier > 10.0) {
         throw new IOException("invalid multiplier for " + shopId + "/" + listingId);
      } else if (fingerprint == null || fingerprint.isBlank()) {
         throw new IOException("missing policy fingerprint for " + shopId + "/" + listingId);
      } else if (sampledAt < 0L) {
         throw new IOException("invalid sampled-at timestamp for " + shopId + "/" + listingId);
      } else if (sampleCount < 1L) {
         throw new IOException("invalid sample-count for " + shopId + "/" + listingId);
      } else {
         return new MarketStateRepository.Sample(shopId, listingId, sampledStock, multiplier, fingerprint, sampledAt, sampleCount);
      }
   }

   private void persistSnapshot(Map<String, MarketStateRepository.Sample> snapshot, boolean createBackup) throws IOException {
      File parent = this.file.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
         throw new IOException("could not create plugin data directory");
      } else {
         YamlConfiguration yaml = new YamlConfiguration();
         yaml.set("meta.schema", 1);
         yaml.set("meta.updated-at", Instant.now().toString());

         for (MarketStateRepository.Sample sample : snapshot.values()) {
            String path = "states." + sample.shopId() + "." + sample.listingId();
            yaml.set(path + ".sampled-stock", sample.sampledStock());
            yaml.set(path + ".multiplier", sample.multiplier());
            yaml.set(path + ".fingerprint", sample.fingerprint());
            yaml.set(path + ".sampled-at-epoch-ms", sample.sampledAtMillis());
            yaml.set(path + ".sample-count", sample.sampleCount());
         }

         yaml.save(this.tempFile);
         YamlConfiguration verified = loadStrict(this.tempFile);
         if (verified.getInt("meta.schema", -1) != 1) {
            throw new IOException("temporary market-state verification failed");
         } else {
            if (createBackup && this.file.exists()) {
               Files.copy(this.file.toPath(), this.backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }

            moveReplace(this.tempFile, this.file);
         }
      }
   }

   private static YamlConfiguration loadStrict(File source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(source);
         return yaml;
      } catch (InvalidConfigurationException var3) {
         throw new IOException("invalid YAML: " + var3.getMessage(), var3);
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private void block(String detail) {
      this.healthy = false;
      this.healthDetail = compact(detail);
      this.logger
         .severe(
            "Dynamic market state BLOCKED: "
               + this.healthDetail
               + ". Dynamic listings fall back to static base price until state is repaired and runtime reloaded."
         );
   }

   private static String key(String shopId, String listingId) {
      return shopId + "|" + listingId;
   }

   private static String compact(String value) {
      if (value != null && !value.isBlank()) {
         String compact = value.replace('\n', ' ').replace('\r', ' ');
         return compact.length() <= 180 ? compact : compact.substring(0, 177) + "...";
      } else {
         return "unknown";
      }
   }

   public record Resolution(boolean healthy, double multiplier, int sampledStock, long sampledAtMillis, boolean resampled, long sampleCount, String detail) {
      private static MarketStateRepository.Resolution ok(double multiplier, int stock, long sampledAt, boolean resampled, long sampleCount) {
         return new MarketStateRepository.Resolution(true, multiplier, stock, sampledAt, resampled, sampleCount, "OK");
      }

      private static MarketStateRepository.Resolution blocked(String detail) {
         return new MarketStateRepository.Resolution(false, 1.0, 0, 0L, false, 0L, detail);
      }
   }

   public record Sample(String shopId, String listingId, int sampledStock, double multiplier, String fingerprint, long sampledAtMillis, long sampleCount) {
   }
}
