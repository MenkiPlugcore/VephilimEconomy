package id.cdr.vephilimeconomy.admin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class AdminMutationJournal {
   private static final int MARKER_SCHEMA = 1;
   private final File pendingFile;
   private final File pendingTempFile;
   private final File lastFile;
   private final File historyFile;
   private final Logger logger;
   private boolean blocked;
   private String blockedReason = "";

   public AdminMutationJournal(File dataFolder, Logger logger) {
      this.pendingFile = new File(dataFolder, "shops.yml.admin.pending");
      this.pendingTempFile = new File(dataFolder, "shops.yml.admin.pending.tmp");
      this.lastFile = new File(dataFolder, "shops.yml.admin.pending.last");
      this.historyFile = new File(dataFolder, "logs/admin-recovery.log");
      this.logger = logger;
   }

   public synchronized AdminMutationJournal.RecoveryStatus recover(File liveFile, File backupFile) {
      if (!this.pendingFile.isFile()) {
         this.cleanupTemp();
         this.blocked = false;
         this.blockedReason = "";
         return new AdminMutationJournal.RecoveryStatus(true, false, "no pending admin mutation");
      } else {
         try {
            YamlConfiguration marker = this.loadStrict(this.pendingFile);
            this.validateMarker(marker);
            if (!liveFile.isFile()) {
               return this.blockRecovery("Pending admin mutation ditemukan tetapi shops.yml tidak tersedia.");
            } else {
               String liveHash = sha256(Files.readAllBytes(liveFile.toPath()));
               String originalHash = marker.getString("original-sha256", "");
               String candidateHash = marker.getString("candidate-sha256", "");
               String action = marker.getString("action", "UNKNOWN");
               String actor = marker.getString("actor", "unknown");
               if (liveHash.equals(candidateHash)) {
                  this.archive("RECOVERED_COMMITTED", actor, action, "live hash matches candidate; interrupted mutation considered committed");
                  this.blocked = false;
                  this.blockedReason = "";
                  if (this.logger != null) {
                     this.logger.warning("Recovered interrupted admin mutation as COMMITTED: action=" + action + ", actor=" + actor + ".");
                  }

                  return new AdminMutationJournal.RecoveryStatus(true, true, "recovered committed admin mutation " + action);
               } else if (liveHash.equals(originalHash)) {
                  this.archive("RECOVERED_ABORTED", actor, action, "live hash matches original; interrupted mutation considered not committed");
                  this.blocked = false;
                  this.blockedReason = "";
                  if (this.logger != null) {
                     this.logger.warning("Recovered interrupted admin mutation as ABORTED: action=" + action + ", actor=" + actor + ".");
                  }

                  return new AdminMutationJournal.RecoveryStatus(true, true, "recovered aborted admin mutation " + action);
               } else {
                  String backupHash = backupFile.isFile() ? sha256(Files.readAllBytes(backupFile.toPath())) : "missing";
                  return this.blockRecovery(
                     "Pending admin mutation ambigu: hash shops.yml tidak cocok original/candidate. backupHash="
                        + backupHash
                        + ". Mutation admin dikunci sampai investigasi manual."
                  );
               }
            }
         } catch (IOException var10) {
            return this.blockRecovery("Pending admin mutation tidak dapat direkonsiliasi: " + var10.getMessage());
         }
      }
   }

   public synchronized void begin(String actor, String action, String detail, byte[] originalBytes, byte[] candidateBytes) throws IOException {
      if (this.blocked) {
         throw new IOException("Admin mutation journal blocked: " + this.blockedReason);
      } else if (this.pendingFile.exists()) {
         throw new IOException("Pending admin mutation sudah ada. Jalankan recovery/restart dan investigasi sebelum mutation baru.");
      } else {
         YamlConfiguration marker = new YamlConfiguration();
         marker.set("meta.schema", 1);
         marker.set("state", "PREPARED");
         marker.set("actor", actor == null ? "unknown" : actor);
         marker.set("action", action == null ? "UNKNOWN" : action);
         marker.set("detail", detail == null ? "" : detail);
         marker.set("started-at", Instant.now().toString());
         marker.set("updated-at", Instant.now().toString());
         marker.set("original-sha256", sha256(originalBytes));
         marker.set("candidate-sha256", sha256(candidateBytes));
         this.saveAtomic(marker, this.pendingFile);
         this.validateMarker(this.loadStrict(this.pendingFile));
      }
   }

   public synchronized void stage(String state) {
      if (this.pendingFile.isFile()) {
         try {
            YamlConfiguration marker = this.loadStrict(this.pendingFile);
            this.validateMarker(marker);
            marker.set("state", state);
            marker.set("updated-at", Instant.now().toString());
            this.saveAtomic(marker, this.pendingFile);
         } catch (IOException var3) {
            if (this.logger != null) {
               this.logger.severe("Gagal memperbarui stage admin mutation journal: " + var3.getMessage());
            }
         }
      }
   }

   public synchronized void complete(String outcome) {
      if (this.pendingFile.isFile()) {
         try {
            YamlConfiguration marker = this.loadStrict(this.pendingFile);
            this.validateMarker(marker);
            String actor = marker.getString("actor", "unknown");
            String action = marker.getString("action", "UNKNOWN");
            this.archive(outcome, actor, action, marker.getString("detail", ""));
            this.blocked = false;
            this.blockedReason = "";
         } catch (IOException var5) {
            this.blocked = true;
            this.blockedReason = "Gagal menyelesaikan admin mutation journal: " + var5.getMessage();
            if (this.logger != null) {
               this.logger.severe(this.blockedReason);
            }
         }
      }
   }

   public synchronized void block(String reason) {
      this.blocked = true;
      this.blockedReason = reason != null && !reason.isBlank() ? reason : "unknown admin mutation recovery failure";
      if (this.logger != null) {
         this.logger.severe("Admin shop mutation fail-closed: " + this.blockedReason);
      }
   }

   public synchronized boolean isBlocked() {
      return this.blocked || this.pendingFile.isFile();
   }

   public synchronized String statusSummary() {
      if (this.blocked) {
         return "BLOCKED reason=" + compact(this.blockedReason);
      } else {
         return this.pendingFile.isFile() ? "PENDING recovery required" : "OK";
      }
   }

   public File pendingFile() {
      return this.pendingFile;
   }

   private AdminMutationJournal.RecoveryStatus blockRecovery(String reason) {
      this.blocked = true;
      this.blockedReason = reason;
      if (this.logger != null) {
         this.logger.severe("Admin mutation recovery fail-closed: " + reason);
      }

      return new AdminMutationJournal.RecoveryStatus(false, true, reason);
   }

   private void archive(String outcome, String actor, String action, String detail) throws IOException {
      File parent = this.historyFile.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Tidak dapat membuat directory admin recovery log.");
      } else {
         String line = Instant.now()
            + " | outcome="
            + sanitize(outcome)
            + " | actor="
            + sanitize(actor)
            + " | action="
            + sanitize(action)
            + " | detail="
            + sanitize(detail)
            + System.lineSeparator();
         Files.writeString(
            this.historyFile.toPath(), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE
         );
         Files.copy(this.pendingFile.toPath(), this.lastFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
         Files.delete(this.pendingFile.toPath());
         this.cleanupTemp();
      }
   }

   private void validateMarker(YamlConfiguration marker) throws IOException {
      if (marker.getInt("meta.schema", -1) != 1) {
         throw new IOException("admin mutation marker schema tidak valid.");
      } else if (marker.getString("original-sha256", "").length() != 64 || marker.getString("candidate-sha256", "").length() != 64) {
         throw new IOException("admin mutation marker hash tidak valid.");
      }
   }

   private void saveAtomic(YamlConfiguration yaml, File target) throws IOException {
      yaml.save(this.pendingTempFile);
      this.loadStrict(this.pendingTempFile);

      try {
         Files.move(this.pendingTempFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var4) {
         Files.move(this.pendingTempFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private YamlConfiguration loadStrict(File file) throws IOException {
      if (!file.isFile()) {
         throw new IOException(file.getName() + " tidak ditemukan.");
      } else {
         YamlConfiguration yaml = new YamlConfiguration();

         try {
            yaml.load(file);
            return yaml;
         } catch (InvalidConfigurationException var4) {
            throw new IOException("Invalid YAML in " + file.getName() + ": " + var4.getMessage(), var4);
         }
      }
   }

   private void cleanupTemp() {
      try {
         Files.deleteIfExists(this.pendingTempFile.toPath());
      } catch (IOException var2) {
         if (this.logger != null) {
            this.logger.warning("Gagal membersihkan admin mutation temp marker: " + var2.getMessage());
         }
      }
   }

   private static String sha256(byte[] bytes) throws IOException {
      try {
         MessageDigest digest = MessageDigest.getInstance("SHA-256");
         return HexFormat.of().formatHex(digest.digest(bytes));
      } catch (NoSuchAlgorithmException var2) {
         throw new IOException("SHA-256 tidak tersedia di runtime Java.", var2);
      }
   }

   private static String sanitize(String input) {
      return input == null ? "" : input.replace('\n', ' ').replace('\r', ' ').replace('|', '/');
   }

   private static String compact(String input) {
      if (input != null && !input.isBlank()) {
         String value = sanitize(input);
         return value.length() <= 180 ? value : value.substring(0, 177) + "...";
      } else {
         return "unknown";
      }
   }

   public record RecoveryStatus(boolean healthy, boolean hadPending, String detail) {
   }
}
