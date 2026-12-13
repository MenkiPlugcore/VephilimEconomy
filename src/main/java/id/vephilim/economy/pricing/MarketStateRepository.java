package id.vephilim.economy.pricing;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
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
      boolean primary = Files.exists(this.file.toPath(), LinkOption.NOFOLLOW_LINKS);
      boolean temporary = Files.exists(this.tempFile.toPath(), LinkOption.NOFOLLOW_LINKS);
      boolean backup = Files.exists(this.backupFile.toPath(), LinkOption.NOFOLLOW_LINKS);
      if (MarketStateRules.recoveryRequired(primary, temporary, backup)) {
         this.block("interrupted or missing market-state snapshot; preserve primary/temp/backup and reconcile before reload");
         return;
      }
      if (!primary) {
         try {
            this.persistSnapshot(Map.of(), false);
            this.logger.info("Initialized durable market-state.yml schema v1.");
         } catch (IOException var11) {
            this.block("initial market-state persistence failed: " + var11.getMessage());
         }
      } else {
         try {
            this.samples.putAll(this.readSnapshot(this.file));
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
      return this.resolveInternal(shopId, listingId, currentStock, desiredMultiplier, fingerprint, nowMillis,
         cooldownMillis, minStockChangeToResample, true);
   }

   /** Read-only projection of the next quote, without publishing a sample or touching files. */
   public synchronized Resolution preview(String shopId, String listingId, int currentStock, double desiredMultiplier,
      String fingerprint, long nowMillis, long cooldownMillis, int minStockChangeToResample) {
      return this.resolveInternal(shopId, listingId, currentStock, desiredMultiplier, fingerprint, nowMillis,
         cooldownMillis, minStockChangeToResample, false);
   }

   private Resolution resolveInternal(String shopId, String listingId, int currentStock, double desiredMultiplier,
      String fingerprint, long nowMillis, long cooldownMillis, int minStockChangeToResample, boolean persist) {
      if (!this.healthy) return Resolution.blocked(this.healthDetail);
      if (!MarketStateRules.validSample(shopId, listingId, currentStock, desiredMultiplier, fingerprint, nowMillis, 1L))
         return Resolution.blocked("invalid market sample input");
      String key = key(shopId, listingId);
      Sample existing = this.samples.get(key);
      Sample candidate = MarketStateRules.selectSample(existing, shopId, listingId, currentStock, desiredMultiplier,
         fingerprint, nowMillis, cooldownMillis, minStockChangeToResample);
      if (!persist || candidate == existing) {
         return Resolution.ok(candidate.multiplier(), candidate.sampledStock(), candidate.sampledAtMillis(), false, candidate.sampleCount());
      }
      Map<String, Sample> candidateMap = new LinkedHashMap<>(this.samples);
      candidateMap.put(key, candidate);
      try {
         this.persistSnapshot(candidateMap, true);
         this.samples.clear();
         this.samples.putAll(candidateMap);
         return Resolution.ok(candidate.multiplier(), candidate.sampledStock(), candidate.sampledAtMillis(), true, candidate.sampleCount());
      } catch (IOException failure) {
         this.block("market-state persistence failed: " + failure.getMessage());
         return Resolution.blocked(this.healthDetail);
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

   private Map<String, Sample> readSnapshot(File source) throws IOException {
      if (!Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("not a regular market-state file");
      YamlConfiguration yaml = loadStrict(source);
      if (!MarketStateRules.integral(yaml.get("meta.schema")) || yaml.getLong("meta.schema") != SCHEMA_VERSION)
         throw new IOException("unsupported market-state schema");
      Map<String, Sample> parsed = new LinkedHashMap<>();
      ConfigurationSection shops = yaml.getConfigurationSection("states");
      if (shops == null && yaml.contains("states")) throw new IOException("invalid states section");
      if (shops == null) return parsed;
      for (String shopId : shops.getKeys(false)) {
         ConfigurationSection listings = shops.getConfigurationSection(shopId);
         if (listings == null || !MarketStateRules.validId(shopId)) throw new IOException("invalid market shop " + shopId);
         for (String listingId : listings.getKeys(false)) {
            ConfigurationSection section = listings.getConfigurationSection(listingId);
            if (section == null) throw new IOException("invalid market listing " + shopId + "/" + listingId);
            Sample sample = this.parseSample(shopId, listingId, section);
            parsed.put(key(shopId, listingId), sample);
         }
      }
      return parsed;
   }

   private Sample parseSample(String shopId, String listingId, ConfigurationSection section) throws IOException {
      Object stock = section.get("sampled-stock");
      Object multiplier = section.get("multiplier");
      Object fingerprint = section.get("fingerprint");
      Object at = section.get("sampled-at-epoch-ms");
      Object count = section.get("sample-count");
      if (!MarketStateRules.integral(stock) || !MarketStateRules.integral(at) || !MarketStateRules.integral(count)
         || !(multiplier instanceof Number m) || !(fingerprint instanceof String fp))
         throw new IOException("invalid sample field type for " + shopId + "/" + listingId);
      long stockValue = ((Number) stock).longValue();
      long timestamp = ((Number) at).longValue();
      long samples = ((Number) count).longValue();
      if (stockValue < 0 || stockValue > Integer.MAX_VALUE
         || !MarketStateRules.validSample(shopId, listingId, (int) stockValue, m.doubleValue(), fp, timestamp, samples))
         throw new IOException("invalid sample values for " + shopId + "/" + listingId);
      return new Sample(shopId, listingId, (int) stockValue, m.doubleValue(), fp, timestamp, samples);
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

         if (Files.exists(this.tempFile.toPath(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("existing market-state temp evidence; reconcile before writing");
         yaml.save(this.tempFile);
         Map<String, Sample> verified = this.readSnapshot(this.tempFile);
         if (!verified.equals(snapshot)) {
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
