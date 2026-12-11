package id.cdr.vephilimeconomy.admin;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import id.cdr.vephilimeconomy.market.MarketRuntimeBootstrap;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import org.bukkit.plugin.java.JavaPlugin;

public final class AdminAuditService {
   private final JavaPlugin plugin;
   private final File auditFile;
   private final HttpClient httpClient;

   public AdminAuditService(JavaPlugin plugin) {
      this.plugin = plugin;
      this.auditFile = new File(plugin.getDataFolder(), "logs/admin-audit.log");
      this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5L)).build();
      if (plugin instanceof CdrVephilimEconomy economyPlugin) {
         MarketRuntimeBootstrap.start(economyPlugin, this);
      }
   }

   public synchronized void record(String actor, String action, String detail) throws IOException {
      File parent = this.auditFile.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Could not create admin audit directory: " + parent);
      } else {
         String line = Instant.now() + " | actor=" + sanitize(actor) + " | action=" + sanitize(action) + " | detail=" + sanitize(detail);
         Files.writeString(
            this.auditFile.toPath(),
            line + System.lineSeparator(),
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
            StandardOpenOption.WRITE
         );
         if (this.discordEnabled() && (this.discordIncludeRequests() || !action.endsWith("_REQUEST"))) {
            this.sendDiscordAsync(line);
         }
      }
   }

   public boolean isWritable() {
      try {
         File parent = this.auditFile.getParentFile();
         if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return false;
         } else {
            return this.auditFile.exists() ? this.auditFile.isFile() && this.auditFile.canWrite() : parent == null || parent.canWrite();
         }
      } catch (SecurityException var2) {
         this.plugin.getLogger().warning("Admin audit writability check failed: " + var2.getMessage());
         return false;
      }
   }

   public boolean discordRequested() {
      return this.plugin.getConfig().getBoolean("admin-audit.discord.enabled", false);
   }

   public boolean discordEnabled() {
      return this.discordRequested() && this.discordConfigurationValid();
   }

   public boolean discordIncludeRequests() {
      return this.plugin.getConfig().getBoolean("admin-audit.discord.include-requests", false);
   }

   public boolean discordConfigurationValid() {
      if (!this.discordRequested()) {
         return true;
      } else {
         String webhookUrl = this.webhookUrl();
         if (webhookUrl.isBlank()) {
            return false;
         } else {
            try {
               URI uri = URI.create(webhookUrl);
               String scheme = uri.getScheme();
               return ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme)) && uri.getHost() != null && !uri.getHost().isBlank();
            } catch (IllegalArgumentException var4) {
               return false;
            }
         }
      }
   }

   public File file() {
      return this.auditFile;
   }

   private String webhookUrl() {
      String value = this.plugin.getConfig().getString("admin-audit.discord.webhook-url", "");
      return value == null ? "" : value.trim();
   }

   private void sendDiscordAsync(String line) {
      String url = this.webhookUrl();

      HttpRequest request;
      try {
         request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(8L))
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString("{\"content\":\"" + escapeJson("`CVE Admin` " + line) + "\"}", StandardCharsets.UTF_8))
            .build();
      } catch (IllegalArgumentException var5) {
         this.plugin.getLogger().warning("Admin Discord audit webhook URL invalid. Delivery skipped.");
         return;
      }

      this.httpClient.sendAsync(request, BodyHandlers.discarding()).whenComplete((response, throwable) -> {
         if (throwable != null) {
            this.plugin.getLogger().warning("Admin Discord audit delivery failed: " + throwable.getMessage());
         } else {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
               this.plugin.getLogger().warning("Admin Discord audit webhook returned HTTP " + response.statusCode());
            }
         }
      });
   }

   private static String sanitize(String input) {
      return input == null ? "" : input.replace('\n', ' ').replace('\r', ' ').replace('|', '/');
   }

   private static String escapeJson(String input) {
      return input.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
   }
}
