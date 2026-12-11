package id.cdr.vephilimeconomy.pricing;

import id.cdr.vephilimeconomy.market.MarketEventService;
import id.cdr.vephilimeconomy.shop.Shop;
import id.cdr.vephilimeconomy.shop.ShopListing;
import id.cdr.vephilimeconomy.shop.ShopRegistry;
import id.cdr.vephilimeconomy.transaction.TransactionType;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class DynamicPricingService {
   public static final int SCHEMA_VERSION = 1;
   private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_-]{1,48}");
   private static final double EPSILON = 1.0E-6;
   private final File file;
   private final Logger logger;
   private final Map<String, DynamicPricingService.Policy> policies = new LinkedHashMap<>();
   private final Map<String, DynamicPricingService.DirectionStamp> recentDirections = new ConcurrentHashMap<>();
   private MarketStateRepository marketState;
   private MarketEventService marketEvents;
   private boolean globalEnabled;
   private int configurationWarnings;
   private long quoteCooldownMillis = 30000L;
   private int minStockChangeToResample = 8;
   private long reversalCooldownMillis = 15000L;

   public DynamicPricingService(File file, Logger logger) {
      this.file = file;
      this.logger = logger;
   }

   public void load(ShopRegistry registry) throws IOException {
      this.policies.clear();
      this.recentDirections.clear();
      this.configurationWarnings = 0;
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(this.file);
      } catch (InvalidConfigurationException var15) {
         throw new IOException("Invalid YAML in pricing.yml: " + var15.getMessage(), var15);
      }

      int schema = yaml.getInt("meta.schema", -1);
      if (schema != 1) {
         throw new IOException("pricing.yml schema tidak didukung: v" + schema + " (expected v1)");
      } else {
         this.readStabilitySettings(yaml);
         this.marketState = new MarketStateRepository(this.file.getParentFile(), this.logger);
         this.marketState.load();
         this.marketEvents = new MarketEventService(this.file.getParentFile(), this.logger);
         this.marketEvents.load();
         this.globalEnabled = yaml.getBoolean("enabled", false);
         ConfigurationSection shops = yaml.getConfigurationSection("shops");
         if (shops == null) {
            this.logger
               .info(
                  "pricing.yml tidak memiliki policy listing; dynamic pricing "
                     + (this.globalEnabled ? "ON tetapi tidak ada listing aktif." : "OFF.")
                     + " RP market events tetap dapat memodifikasi static base price."
               );
         } else {
            for (String rawShopId : shops.getKeys(false)) {
               String shopId = normalizeId(rawShopId, "shop");
               ConfigurationSection shopSection = shops.getConfigurationSection(rawShopId);
               if (shopSection != null) {
                  for (String rawListingId : shopSection.getKeys(false)) {
                     String listingId = normalizeId(rawListingId, "listing");
                     ConfigurationSection section = shopSection.getConfigurationSection(rawListingId);
                     if (section != null) {
                        DynamicPricingService.Policy policy = this.parsePolicy(shopId, listingId, section);
                        this.policies.put(key(shopId, listingId), policy);
                        if (registry != null) {
                           Shop shop = registry.findById(shopId).orElse(null);
                           if (shop == null) {
                              this.warn("Pricing policy mengacu ke shop yang tidak ada: " + shopId + "/" + listingId);
                           } else if (!shop.listings().containsKey(listingId)) {
                              this.warn("Pricing policy mengacu ke listing yang tidak ada: " + shopId + "/" + listingId);
                           }
                        }
                     }
                  }
               }
            }

            this.logger
               .info(
                  "Dynamic pricing loaded: enabled="
                     + this.globalEnabled
                     + ", policies="
                     + this.policies.size()
                     + ", warnings="
                     + this.configurationWarnings
                     + ", quoteCooldown="
                     + this.quoteCooldownMillis
                     + "ms, minStockDelta="
                     + this.minStockChangeToResample
                     + ", reversalCooldown="
                     + this.reversalCooldownMillis
                     + "ms, marketState="
                     + this.marketState.shortStatus()
                     + ", marketEvents="
                     + this.marketEvents.statusSummary()
                     + "."
               );
         }
      }
   }

   public DynamicPricingService.PriceQuote quote(Shop shop, ShopListing listing, int currentStock, TransactionType type) {
      double basePrice = type == TransactionType.BUY ? listing.buyPrice() : listing.sellPrice();
      DynamicPricingService.Policy policy = this.policies.get(key(shop.id(), listing.id()));
      double currentRatio = listing.maxStock() <= 0 ? 0.0 : clamp((double)currentStock / listing.maxStock(), 0.0, 1.0);
      DynamicPricingService.PriceQuote quote;
      if (this.globalEnabled
         && policy != null
         && policy.enabled()
         && listing.maxStock() > 0
         && !(basePrice <= 0.0)
         && this.marketState != null
         && this.marketState.healthy()) {
         double desiredPressure = pressureFor(currentRatio, policy);
         double desiredRawMultiplier = 1.0 + policy.sensitivity() * desiredPressure;
         double desiredMultiplier = clamp(desiredRawMultiplier, policy.minMultiplier(), policy.maxMultiplier());
         MarketStateRepository.Resolution resolution = this.marketState
            .resolve(
               shop.id(),
               listing.id(),
               currentStock,
               desiredMultiplier,
               policyFingerprint(policy, listing),
               System.currentTimeMillis(),
               this.quoteCooldownMillis,
               this.minStockChangeToResample
            );
         if (!resolution.healthy()) {
            quote = DynamicPricingService.PriceQuote.staticPrice(basePrice, currentRatio);
         } else {
            double multiplier = clamp(resolution.multiplier(), policy.minMultiplier(), policy.maxMultiplier());
            double sampledRatio = clamp((double)resolution.sampledStock() / listing.maxStock(), 0.0, 1.0);
            double sampledPressure = pressureFor(sampledRatio, policy);
            double effective = roundCurrency(basePrice * multiplier);
            if (basePrice > 0.0 && effective <= 0.0) {
               effective = 0.01;
            }

            quote = new DynamicPricingService.PriceQuote(basePrice, effective, multiplier, sampledRatio, sampledPressure, true);
         }
      } else {
         quote = DynamicPricingService.PriceQuote.staticPrice(basePrice, currentRatio);
      }

      if (this.marketEvents != null && !(basePrice <= 0.0)) {
         MarketEventService.Modifier eventModifier = this.marketEvents.modifierFor(shop.id(), listing.id(), type, Instant.now());
         if (eventModifier.activeEvents() > 0 && !(Math.abs(eventModifier.multiplier() - 1.0) <= 1.0E-6)) {
            double effective = roundCurrency(quote.effectivePrice() * eventModifier.multiplier());
            if (basePrice > 0.0 && effective <= 0.0) {
               effective = 0.01;
            }

            return new DynamicPricingService.PriceQuote(
               basePrice, effective, quote.multiplier() * eventModifier.multiplier(), quote.stockRatio(), quote.pressure(), true
            );
         } else {
            return quote;
         }
      } else {
         return quote;
      }
   }

   public DynamicPricingService.ChurnDecision checkChurn(UUID playerId, Shop shop, ShopListing listing, TransactionType requestedType) {
      if (playerId != null && this.isDynamic(shop.id(), listing.id()) && this.reversalCooldownMillis > 0L) {
         long now = System.currentTimeMillis();
         DynamicPricingService.DirectionStamp previous = this.recentDirections.get(directionKey(playerId, shop.id(), listing.id()));
         if (previous != null && previous.type() != requestedType) {
            long elapsed = Math.max(0L, now - previous.atMillis());
            if (elapsed >= this.reversalCooldownMillis) {
               return DynamicPricingService.ChurnDecision.allow();
            } else {
               long remaining = this.reversalCooldownMillis - elapsed;
               return DynamicPricingService.ChurnDecision.block(
                  remaining,
                  "rapid opposite-direction market churn: previous=" + previous.type() + "; requested=" + requestedType + "; remainingMs=" + remaining
               );
            }
         } else {
            return DynamicPricingService.ChurnDecision.allow();
         }
      } else {
         return DynamicPricingService.ChurnDecision.allow();
      }
   }

   public void recordSuccessfulTransaction(UUID playerId, Shop shop, ShopListing listing, TransactionType type) {
      if (playerId != null && this.isDynamic(shop.id(), listing.id()) && this.reversalCooldownMillis > 0L) {
         this.recentDirections.put(directionKey(playerId, shop.id(), listing.id()), new DynamicPricingService.DirectionStamp(type, System.currentTimeMillis()));
         if (this.recentDirections.size() > 10000) {
            this.purgeExpiredDirections(System.currentTimeMillis());
         }
      }
   }

   public void forgetPlayer(UUID playerId) {
      if (playerId != null && !this.recentDirections.isEmpty()) {
         String prefix = playerId.toString() + "|";
         this.recentDirections.keySet().removeIf(key -> key.startsWith(prefix));
      }
   }

   public void clearEphemeralState() {
      this.recentDirections.clear();
   }

   public boolean globalEnabled() {
      return this.globalEnabled;
   }

   public int policyCount() {
      return this.policies.size();
   }

   public int enabledPolicyCount() {
      return (int)this.policies.values().stream().filter(DynamicPricingService.Policy::enabled).count();
   }

   public int configurationWarningCount() {
      return this.configurationWarnings;
   }

   public boolean isDynamic(String shopId, String listingId) {
      DynamicPricingService.Policy policy = this.policies.get(key(shopId, listingId));
      return this.globalEnabled && policy != null && policy.enabled() && this.marketState != null && this.marketState.healthy();
   }

   public String shortStatus() {
      String mode;
      if (!this.globalEnabled) {
         mode = "OFF";
      } else if (this.marketState != null && this.marketState.healthy()) {
         mode = "ON";
      } else {
         mode = "BLOCKED";
      }

      return mode
         + "("
         + this.enabledPolicyCount()
         + "/"
         + this.policies.size()
         + " policies, state="
         + (this.marketState == null ? "UNAVAILABLE" : this.marketState.shortStatus())
         + ", sample="
         + this.quoteCooldownMillis / 1000L
         + "s, reverse="
         + this.reversalCooldownMillis / 1000L
         + "s, events="
         + (this.marketEvents == null ? "UNAVAILABLE" : this.marketEvents.statusSummary())
         + ")";
   }

   public boolean marketStateHealthy() {
      return this.marketState != null && this.marketState.healthy();
   }

   public int marketSampleCount() {
      return this.marketState == null ? 0 : this.marketState.sampleCount();
   }

   public String marketEventStatus() {
      return this.marketEvents == null ? "UNAVAILABLE" : this.marketEvents.statusSummary();
   }

   private void readStabilitySettings(ConfigurationSection yaml) {
      int quoteCooldownSeconds = yaml.getInt("stability.quote-cooldown-seconds", 30);
      int minStockDelta = yaml.getInt("stability.min-stock-change-to-resample", 8);
      int reversalCooldownSeconds = yaml.getInt("stability.reversal-cooldown-seconds", 15);
      if (quoteCooldownSeconds < 1 || quoteCooldownSeconds > 3600) {
         throw new IllegalArgumentException("stability.quote-cooldown-seconds harus 1-3600");
      } else if (minStockDelta < 1 || minStockDelta > 2304) {
         throw new IllegalArgumentException("stability.min-stock-change-to-resample harus 1-2304");
      } else if (reversalCooldownSeconds >= 0 && reversalCooldownSeconds <= 600) {
         this.quoteCooldownMillis = quoteCooldownSeconds * 1000L;
         this.minStockChangeToResample = minStockDelta;
         this.reversalCooldownMillis = reversalCooldownSeconds * 1000L;
      } else {
         throw new IllegalArgumentException("stability.reversal-cooldown-seconds harus 0-600");
      }
   }

   private DynamicPricingService.Policy parsePolicy(String shopId, String listingId, ConfigurationSection section) {
      boolean enabled = section.getBoolean("enabled", false);
      double target = this.finite(section.getDouble("target-stock-ratio", 0.5), "target-stock-ratio", shopId, listingId);
      double sensitivity = this.finite(section.getDouble("sensitivity", 0.5), "sensitivity", shopId, listingId);
      double minMultiplier = this.finite(section.getDouble("min-multiplier", 0.75), "min-multiplier", shopId, listingId);
      double maxMultiplier = this.finite(section.getDouble("max-multiplier", 1.5), "max-multiplier", shopId, listingId);
      if (target < 0.05 || target > 0.95) {
         throw new IllegalArgumentException("pricing target-stock-ratio harus 0.05-0.95 untuk " + shopId + "/" + listingId);
      } else if (sensitivity < 0.0 || sensitivity > 5.0) {
         throw new IllegalArgumentException("pricing sensitivity harus 0-5 untuk " + shopId + "/" + listingId);
      } else if (minMultiplier <= 0.0 || minMultiplier > 10.0) {
         throw new IllegalArgumentException("pricing min-multiplier harus >0 dan <=10 untuk " + shopId + "/" + listingId);
      } else if (!(maxMultiplier <= 0.0) && !(maxMultiplier > 10.0) && !(maxMultiplier < minMultiplier)) {
         if (minMultiplier > 1.0 || maxMultiplier < 1.0) {
            this.warn("Policy " + shopId + "/" + listingId + " tidak mengapit multiplier 1.0; harga target-stock tidak sama dengan base price.");
         }

         return new DynamicPricingService.Policy(enabled, target, sensitivity, minMultiplier, maxMultiplier);
      } else {
         throw new IllegalArgumentException("pricing max-multiplier tidak valid untuk " + shopId + "/" + listingId);
      }
   }

   private static double pressureFor(double stockRatio, DynamicPricingService.Policy policy) {
      double pressure;
      if (stockRatio <= policy.targetStockRatio()) {
         pressure = (policy.targetStockRatio() - stockRatio) / Math.max(policy.targetStockRatio(), 1.0E-6);
      } else {
         pressure = -((stockRatio - policy.targetStockRatio()) / Math.max(1.0 - policy.targetStockRatio(), 1.0E-6));
      }

      return clamp(pressure, -1.0, 1.0);
   }

   private double finite(double value, String field, String shopId, String listingId) {
      if (!Double.isFinite(value)) {
         throw new IllegalArgumentException("pricing " + field + " harus finite untuk " + shopId + "/" + listingId);
      } else {
         return value;
      }
   }

   private void warn(String message) {
      this.configurationWarnings++;
      this.logger.warning(message);
   }

   private void purgeExpiredDirections(long nowMillis) {
      long retention = Math.max(60000L, this.reversalCooldownMillis * 4L);
      this.recentDirections.entrySet().removeIf(entry -> nowMillis - entry.getValue().atMillis() > retention);
   }

   private static String policyFingerprint(DynamicPricingService.Policy policy, ShopListing listing) {
      String payload = policy.targetStockRatio()
         + "|"
         + policy.sensitivity()
         + "|"
         + policy.minMultiplier()
         + "|"
         + policy.maxMultiplier()
         + "|"
         + listing.maxStock();

      try {
         MessageDigest digest = MessageDigest.getInstance("SHA-256");
         byte[] bytes = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
         StringBuilder hex = new StringBuilder(bytes.length * 2);

         for (byte value : bytes) {
            hex.append(String.format(Locale.ROOT, "%02x", value & 255));
         }

         return hex.toString();
      } catch (NoSuchAlgorithmException var10) {
         throw new IllegalStateException("SHA-256 unavailable", var10);
      }
   }

   private static String normalizeId(String raw, String type) {
      String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
      if (!SAFE_ID.matcher(normalized).matches()) {
         throw new IllegalArgumentException("pricing " + type + " id harus cocok [a-z0-9_-], maksimal 48 karakter: " + raw);
      } else {
         return normalized;
      }
   }

   private static String key(String shopId, String listingId) {
      return (shopId == null ? "" : shopId.trim().toLowerCase(Locale.ROOT)) + "|" + (listingId == null ? "" : listingId.trim().toLowerCase(Locale.ROOT));
   }

   private static String directionKey(UUID playerId, String shopId, String listingId) {
      return playerId + "|" + key(shopId, listingId);
   }

   private static double roundCurrency(double value) {
      return !Double.isFinite(value) ? value : Math.round(value * 100.0) / 100.0;
   }

   private static double clamp(double value, double min, double max) {
      return Math.max(min, Math.min(max, value));
   }

   public record ChurnDecision(boolean allowed, long remainingMillis, String detail) {
      private static DynamicPricingService.ChurnDecision allow() {
         return new DynamicPricingService.ChurnDecision(true, 0L, "OK");
      }

      private static DynamicPricingService.ChurnDecision block(long remainingMillis, String detail) {
         return new DynamicPricingService.ChurnDecision(false, Math.max(0L, remainingMillis), detail);
      }
   }

   private record DirectionStamp(TransactionType type, long atMillis) {
   }

   public record Policy(boolean enabled, double targetStockRatio, double sensitivity, double minMultiplier, double maxMultiplier) {
   }

   public record PriceQuote(double basePrice, double effectivePrice, double multiplier, double stockRatio, double pressure, boolean dynamic) {
      private static DynamicPricingService.PriceQuote staticPrice(double price, double stockRatio) {
         return new DynamicPricingService.PriceQuote(price, price, 1.0, stockRatio, 0.0, false);
      }
   }
}
