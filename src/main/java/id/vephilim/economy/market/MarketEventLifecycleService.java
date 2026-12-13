package id.vephilim.economy.market;

import id.vephilim.economy.VephilimEconomy;
import id.vephilim.economy.admin.AdminAuditService;
import java.io.IOException;
import org.bukkit.scheduler.BukkitTask;

public final class MarketEventLifecycleService {
   private static final long INITIAL_DELAY_TICKS = 40L;
   private static final long PERIOD_TICKS = 1200L;
   private final VephilimEconomy plugin;
   private final MarketEventService events;
   private BukkitTask task;
   private String lastError = "";

   public MarketEventLifecycleService(VephilimEconomy plugin, AdminAuditService audit) {
      this.plugin = plugin;
      this.events = new MarketEventService(plugin, audit);
   }

   public void start() {
      if (this.task == null) {
         this.tick();
         this.task = this.plugin.getServer().getScheduler().runTaskTimer(this.plugin, this::tick, 40L, 1200L);
      }
   }

   private void tick() {
      try {
         this.events.load();
         MarketEventService.LifecycleResult result = this.events.processExpiredLifecycle();
         var pricing = this.plugin.dynamicPricingService();
         if (pricing != null) pricing.applyRecordedMarketExpiry(this.events.all());
         if (result.recorded() > 0) {
            this.plugin.getLogger().info("Market expiry lifecycle recorded=" + result.recorded() + ", broadcasts=" + result.broadcasts() + ".");
         }

         this.lastError = "";
      } catch (IOException var3) {
         String message = var3.getMessage() == null ? var3.getClass().getSimpleName() : var3.getMessage();
         if (!message.equals(this.lastError)) {
            this.plugin.getLogger().severe("Market expiry lifecycle gagal: " + message);
            this.lastError = message;
         }
      } catch (RuntimeException var4) {
         String messagex = var4.getMessage() == null ? var4.getClass().getSimpleName() : var4.getMessage();
         if (!messagex.equals(this.lastError)) {
            this.plugin.getLogger().severe("Market expiry lifecycle runtime failure: " + messagex);
            this.lastError = messagex;
         }
      }
   }
}
