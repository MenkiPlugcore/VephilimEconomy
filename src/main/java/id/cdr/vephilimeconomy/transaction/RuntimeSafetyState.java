package id.cdr.vephilimeconomy.transaction;

import id.cdr.vephilimeconomy.license.LicenseIntegrityGuard;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class RuntimeSafetyState {
   private static final int SCHEMA_VERSION = 1;
   private final File lockFile;
   private final File tempFile;
   private final File lastEvidenceFile;
   private final File historyFile;
   private final Logger logger;
   private volatile boolean stopped;
   private volatile String reason = "";
   private volatile Instant stoppedAt;
   private volatile UUID transactionId;
   private volatile boolean persistenceHealthy = true;

   public RuntimeSafetyState(File dataFolder, Logger logger) {
      if (!LicenseIntegrityGuard.verify(logger)) {
         throw new IllegalStateException("MENKIESTES license integrity verification failed.");
      } else {
         this.lockFile = new File(dataFolder, "safety.lock");
         this.tempFile = new File(dataFolder, "safety.lock.tmp");
         this.lastEvidenceFile = new File(dataFolder, "safety.lock.last");
         this.historyFile = new File(dataFolder, "safety-history.log");
         this.logger = logger;
      }
   }

   public synchronized void load() {
      this.clearInternal();
      if (this.lockFile.exists()) {
         try {
            this.applySnapshot(this.readSnapshot(this.lockFile));
            this.cleanupTempBestEffort();
            this.logger.severe("Persistent economy safety stop ditemukan. Transaksi tetap dikunci sampai recovery eksplisit dilakukan.");
         } catch (IOException var5) {
            this.logger.severe("safety.lock tidak valid: " + var5.getMessage());
            if (this.tempFile.exists()) {
               try {
                  RuntimeSafetyState.SafetySnapshot recovered = this.readSnapshot(this.tempFile);
                  moveReplace(this.tempFile, this.lockFile);
                  this.applySnapshot(recovered);
                  this.logger.severe("safety.lock dipulihkan dari temporary safety snapshot. Economy tetap fail-closed.");
                  return;
               } catch (IOException var4) {
                  var5.addSuppressed(var4);
               }
            }

            this.activateCorruptLock("CORRUPT_OR_INVALID_SAFETY_LOCK: " + var5.getMessage());
         }
      } else {
         if (this.tempFile.exists()) {
            try {
               RuntimeSafetyState.SafetySnapshot recovered = this.readSnapshot(this.tempFile);
               moveReplace(this.tempFile, this.lockFile);
               this.applySnapshot(recovered);
               this.logger.severe("Interrupted safety-lock write dipulihkan dari safety.lock.tmp. Economy tetap fail-closed.");
            } catch (IOException var3) {
               this.activateCorruptLock("CORRUPT_OR_INCOMPLETE_SAFETY_TEMP: " + var3.getMessage());
            }
         }
      }
   }

   public synchronized boolean trip(UUID transactionId, String reason) {
      if (this.stopped) {
         return false;
      } else {
         this.stopped = true;
         this.reason = reason != null && !reason.isBlank() ? reason : "unspecified critical transaction inconsistency";
         this.stoppedAt = Instant.now();
         this.transactionId = transactionId;

         try {
            this.persistLock();
            this.persistenceHealthy = true;
         } catch (IOException var4) {
            this.persistenceHealthy = false;
            this.logger.severe("GAGAL MENYIMPAN safety.lock. Safety stop aktif di memory, tetapi persistence safety tidak sehat: " + var4.getMessage());
         }

         return true;
      }
   }

   public synchronized RuntimeSafetyState.UnlockResult unlock(String actor) {
      if (!this.stopped) {
         return new RuntimeSafetyState.UnlockResult(false, "Safety stop tidak sedang aktif.");
      } else {
         String normalizedActor = actor != null && !actor.isBlank() ? actor : "unknown";

         try {
            this.archiveEvidence(normalizedActor);
            Files.deleteIfExists(this.lockFile.toPath());
            Files.deleteIfExists(this.tempFile.toPath());
         } catch (IOException var4) {
            return new RuntimeSafetyState.UnlockResult(false, "Gagal menyimpan bukti recovery / menghapus safety lock: " + var4.getMessage());
         }

         this.clearInternal();
         this.logger
            .warning(
               "Economy safety stop dibuka secara eksplisit oleh " + normalizedActor + ". Pastikan saldo, item, dan stock transaksi kritis sudah diperiksa."
            );
         return new RuntimeSafetyState.UnlockResult(true, "Safety stop berhasil dibuka. Riwayat recovery disimpan di safety-history.log.");
      }
   }

   public boolean isStopped() {
      return this.stopped;
   }

   public String reason() {
      return this.reason;
   }

   public Instant stoppedAt() {
      return this.stoppedAt;
   }

   public UUID transactionId() {
      return this.transactionId;
   }

   public boolean persistenceHealthy() {
      return this.persistenceHealthy;
   }

   public String shortStatus() {
      if (!this.stopped) {
         return "OK";
      } else {
         String prefix = this.persistenceHealthy ? "STOPPED@" : "STOPPED_UNPERSISTED@";
         return prefix + this.stoppedAt;
      }
   }

   private void persistLock() throws IOException {
      File parent = this.lockFile.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Could not create plugin data folder: " + parent);
      } else {
         YamlConfiguration yaml = new YamlConfiguration();
         yaml.set("meta.schema", 1);
         yaml.set("active", true);
         yaml.set("stopped-at", this.stoppedAt.toString());
         yaml.set("transaction-id", this.transactionId == null ? "" : this.transactionId.toString());
         yaml.set("reason", this.reason);
         yaml.save(this.tempFile);
         this.readSnapshot(this.tempFile);
         moveReplace(this.tempFile, this.lockFile);
      }
   }

   private RuntimeSafetyState.SafetySnapshot readSnapshot(File source) throws IOException {
      YamlConfiguration yaml = this.loadStrict(source);
      int schema = yaml.getInt("meta.schema", -1);
      if (schema != 1) {
         throw new IOException("unsupported schema " + schema + " in " + source.getName());
      } else if (!yaml.getBoolean("active", false)) {
         throw new IOException(source.getName() + " exists but active=true is missing");
      } else {
         String rawStoppedAt = yaml.getString("stopped-at", "");
         String rawReason = yaml.getString("reason", "");
         String rawTransactionId = yaml.getString("transaction-id", "");
         if (rawStoppedAt.isBlank()) {
            throw new IOException("stopped-at is missing in " + source.getName());
         } else if (rawReason.isBlank()) {
            throw new IOException("reason is missing in " + source.getName());
         } else {
            Instant parsedStoppedAt;
            try {
               parsedStoppedAt = Instant.parse(rawStoppedAt);
            } catch (DateTimeParseException var11) {
               throw new IOException("invalid stopped-at timestamp in " + source.getName(), var11);
            }

            UUID parsedTransactionId = null;
            if (!rawTransactionId.isBlank()) {
               try {
                  parsedTransactionId = UUID.fromString(rawTransactionId);
               } catch (IllegalArgumentException var10) {
                  throw new IOException("invalid transaction-id in " + source.getName(), var10);
               }
            }

            return new RuntimeSafetyState.SafetySnapshot(parsedStoppedAt, parsedTransactionId, rawReason);
         }
      }
   }

   private void applySnapshot(RuntimeSafetyState.SafetySnapshot snapshot) {
      this.stopped = true;
      this.stoppedAt = snapshot.stoppedAt();
      this.transactionId = snapshot.transactionId();
      this.reason = snapshot.reason();
      this.persistenceHealthy = true;
   }

   private void activateCorruptLock(String detail) {
      this.stopped = true;
      this.reason = detail;
      this.stoppedAt = Instant.now();
      this.transactionId = null;
      this.persistenceHealthy = true;
      this.logger.severe("Safety persistence tidak dapat dipercaya. Fail-closed diaktifkan: " + detail);
   }

   private void archiveEvidence(String actor) throws IOException {
      File parent = this.historyFile.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Could not create safety history directory: " + parent);
      } else {
         File evidence = this.lockFile.exists() ? this.lockFile : (this.tempFile.exists() ? this.tempFile : null);
         if (evidence != null) {
            Files.copy(evidence.toPath(), this.lastEvidenceFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
         }

         String line = Instant.now()
            + "\taction=UNLOCK\tactor="
            + escape(actor)
            + "\tstoppedAt="
            + (this.stoppedAt == null ? "unknown" : this.stoppedAt)
            + "\ttx="
            + (this.transactionId == null ? "unknown" : this.transactionId)
            + "\tpersisted="
            + this.persistenceHealthy
            + "\treason="
            + escape(this.reason)
            + System.lineSeparator();
         Files.writeString(
            this.historyFile.toPath(), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE
         );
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

   private void cleanupTempBestEffort() {
      try {
         Files.deleteIfExists(this.tempFile.toPath());
      } catch (IOException var2) {
         this.logger.warning("Gagal membersihkan temporary safety lock: " + var2.getMessage());
      }
   }

   private void clearInternal() {
      this.stopped = false;
      this.reason = "";
      this.stoppedAt = null;
      this.transactionId = null;
      this.persistenceHealthy = true;
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private static String escape(String value) {
      return value == null ? "" : value.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "\\r").replace("\n", "\\n");
   }

   private record SafetySnapshot(Instant stoppedAt, UUID transactionId, String reason) {
   }

   public record UnlockResult(boolean success, String message) {
   }
}
