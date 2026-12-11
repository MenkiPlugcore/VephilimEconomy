package id.cdr.vephilimeconomy.audit;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.bukkit.plugin.java.JavaPlugin;

public final class AuditService implements AutoCloseable {
   private final JavaPlugin plugin;
   private final boolean localEnabled;
   private final boolean discordRequested;
   private final boolean discordEnabled;
   private final boolean discordIncludeRejected;
   private final String webhookUrl;
   private final HttpClient httpClient;
   private BufferedWriter writer;

   public AuditService(JavaPlugin plugin, boolean localEnabled, boolean discordEnabled, boolean discordIncludeRejected, String webhookUrl) throws IOException {
      this.plugin = plugin;
      this.localEnabled = localEnabled;
      this.discordRequested = discordEnabled;
      this.discordEnabled = discordEnabled && webhookUrl != null && !webhookUrl.isBlank();
      this.discordIncludeRejected = discordIncludeRejected;
      this.webhookUrl = webhookUrl == null ? "" : webhookUrl;
      this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5L)).build();
      if (localEnabled) {
         File directory = new File(plugin.getDataFolder(), "logs");
         if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Could not create audit log directory");
         }

         this.writer = new BufferedWriter(new FileWriter(new File(directory, "audit.log"), StandardCharsets.UTF_8, true));
      }
   }

   public void record(AuditEntry entry) {
      String line = formatLine(entry);
      if (this.localEnabled) {
         synchronized (this) {
            try {
               if (this.writer != null) {
                  this.writer.write(line);
                  this.writer.newLine();
                  this.writer.flush();
               }
            } catch (IOException var6) {
               this.plugin.getLogger().severe("Failed to write economy audit log: " + var6.getMessage());
            }
         }
      }

      if (this.discordEnabled && (this.discordIncludeRejected || !"REJECTED".equalsIgnoreCase(entry.status()))) {
         this.sendDiscordAsync(line);
      }
   }

   public boolean localEnabled() {
      return this.localEnabled;
   }

   public synchronized boolean localWriterReady() {
      return !this.localEnabled || this.writer != null;
   }

   public boolean discordRequested() {
      return this.discordRequested;
   }

   public boolean discordEnabled() {
      return this.discordEnabled;
   }

   public boolean discordConfigurationValid() {
      if (!this.discordRequested) {
         return true;
      } else if (this.webhookUrl.isBlank()) {
         return false;
      } else {
         try {
            URI uri = URI.create(this.webhookUrl);
            String scheme = uri.getScheme();
            return ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme)) && uri.getHost() != null && !uri.getHost().isBlank();
         } catch (IllegalArgumentException var3) {
            return false;
         }
      }
   }

   private void sendDiscordAsync(String line) {
      String body = "{\"content\":\"" + escapeJson("`CdrVephilimEconomy` " + line) + "\"}";

      HttpRequest request;
      try {
         request = HttpRequest.newBuilder(URI.create(this.webhookUrl))
            .timeout(Duration.ofSeconds(8L))
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build();
      } catch (IllegalArgumentException var5) {
         this.plugin.getLogger().warning("Discord audit webhook URL is invalid. Discord logging skipped.");
         return;
      }

      this.httpClient.sendAsync(request, BodyHandlers.discarding()).whenComplete((response, throwable) -> {
         if (throwable != null) {
            this.plugin.getLogger().warning("Discord audit delivery failed: " + throwable.getMessage());
         } else {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
               this.plugin.getLogger().warning("Discord audit webhook returned HTTP " + response.statusCode());
            }
         }
      });
   }

   private static String formatLine(AuditEntry entry) {
      return String.join(
         " | ",
         entry.timestamp().toString(),
         "tx=" + entry.transactionId(),
         "player=" + sanitize(entry.playerName()) + "(" + entry.playerId() + ")",
         "shop=" + sanitize(entry.shopId()),
         "listing=" + sanitize(entry.listingId()),
         "type=" + entry.type(),
         "amount=" + entry.amount(),
         "unit=" + entry.unitPrice(),
         "total=" + entry.total(),
         "stock=" + entry.stockBefore() + "->" + entry.stockAfter(),
         "status=" + sanitize(entry.status()),
         "detail=" + sanitize(entry.detail())
      );
   }

   private static String sanitize(String input) {
      return input == null ? "" : input.replace('\n', ' ').replace('\r', ' ').replace('|', '/');
   }

   private static String escapeJson(String input) {
      return input.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
   }

   @Override
   public synchronized void close() {
      if (this.writer != null) {
         try {
            this.writer.flush();
            this.writer.close();
         } catch (IOException var2) {
            this.plugin.getLogger().warning("Failed to close economy audit log: " + var2.getMessage());
         }

         this.writer = null;
      }
   }
}
