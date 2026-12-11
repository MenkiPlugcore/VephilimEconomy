package id.vephilim.economy.transaction;

import id.vephilim.economy.shop.Shop;
import id.vephilim.economy.shop.ShopListing;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

public final class PendingTransactionJournal {
   private static final int SCHEMA_VERSION = 1;
   private final File pendingDirectory;
   private final File recoveryDirectory;
   private final File recoveryLog;
   private final Logger logger;

   public PendingTransactionJournal(File dataFolder, Logger logger) {
      this.pendingDirectory = new File(dataFolder, "pending-transactions");
      this.recoveryDirectory = new File(dataFolder, "transaction-recovery");
      this.recoveryLog = new File(dataFolder, "transaction-recovery.log");
      this.logger = logger;
   }

   public synchronized PendingTransactionJournal.JournalEntry begin(
      UUID transactionId, Player player, Shop shop, ShopListing listing, TransactionType type, int amount, double unitPrice, double total, int stockBefore
   ) throws IOException {
      ensureDirectory(this.pendingDirectory);
      PendingTransactionJournal.JournalEntry entry = new PendingTransactionJournal.JournalEntry(
         transactionId,
         player.getUniqueId(),
         player.getName(),
         shop.id(),
         listing.id(),
         type,
         amount,
         unitPrice,
         total,
         stockBefore,
         Instant.now(),
         PendingTransactionJournal.Stage.PREPARED
      );
      this.persist(entry);
      return entry;
   }

   public synchronized PendingTransactionJournal.JournalEntry advance(PendingTransactionJournal.JournalEntry entry, PendingTransactionJournal.Stage stage) throws IOException {
      PendingTransactionJournal.JournalEntry updated = entry.withStage(stage);
      this.persist(updated);
      return updated;
   }

   public synchronized void complete(PendingTransactionJournal.JournalEntry entry) throws IOException {
      if (entry != null) {
         Files.deleteIfExists(this.fileFor(entry.transactionId()).toPath());
         Files.deleteIfExists(this.tempFor(entry.transactionId()).toPath());
      }
   }

   public synchronized PendingTransactionJournal.ScanResult scanPending() {
      if (Files.notExists(this.pendingDirectory.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
         return new PendingTransactionJournal.ScanResult(0, 0, List.of());
      } else {
         File[] files = Files.isSymbolicLink(this.pendingDirectory.toPath()) ? null : this.pendingDirectory.listFiles((dir, name) -> JournalEvidence.isEvidence(name));
         if (files == null) {
            return new PendingTransactionJournal.ScanResult(1, 1, List.of(new PendingTransactionJournal.PendingEvidence(
               "pending-transactions", null, "UNREADABLE", "unknown", "unknown", "unknown", true)));
         }
         if (files.length != 0) {
            List<PendingTransactionJournal.PendingEvidence> evidence = new ArrayList<>();
            int corrupt = 0;

            for (File file : files) {
               try {
                  if (!Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                     throw new IOException("Non-regular journal evidence");
                  YamlConfiguration yaml = loadStrict(file);
                  if (yaml.getInt("meta.schema", -1) != 1) {
                     throw new IOException("unsupported schema " + yaml.getInt("meta.schema", -1));
                  }

                  UUID tx = UUID.fromString(yaml.getString("transaction.id", ""));
                  String stage = yaml.getString("transaction.stage", "UNKNOWN");
                  if (!JournalEvidence.matches(file.getName(), tx)) throw new IOException("Journal filename/UUID mismatch");
                  PendingTransactionJournal.Stage.valueOf(stage);
                  if (file.getName().endsWith(".tmp")) stage = "TEMP_" + stage;
                  String player = yaml.getString("player.name", "unknown");
                  String shop = yaml.getString("shop.id", "unknown");
                  String listing = yaml.getString("shop.listing", "unknown");
                  evidence.add(new PendingTransactionJournal.PendingEvidence(file.getName(), tx, stage, player, shop, listing, false));
               } catch (Exception var14) {
                  corrupt++;
                  evidence.add(new PendingTransactionJournal.PendingEvidence(file.getName(), null, "CORRUPT", "unknown", "unknown", "unknown", true));
                  this.logger.severe("Pending transaction journal tidak valid: " + file.getName() + " - " + var14.getMessage());
               }
            }

            evidence.sort(Comparator.comparing(PendingTransactionJournal.PendingEvidence::fileName));
            return new PendingTransactionJournal.ScanResult(files.length, corrupt, List.copyOf(evidence));
         } else {
            return new PendingTransactionJournal.ScanResult(0, 0, List.of());
         }
      }
   }

   public synchronized PendingTransactionJournal.ArchiveResult archiveAll(String actor) {
      PendingTransactionJournal.ScanResult scan = this.scanPending();
      if (scan.total() == 0) {
         return new PendingTransactionJournal.ArchiveResult(true, 0, "Tidak ada pending transaction evidence.");
      } else {
         String normalizedActor = actor != null && !actor.isBlank() ? actor : "unknown";

         try {
            ensureDirectory(this.recoveryDirectory);
            String stamp = DateTimeFormatter.ISO_INSTANT.format(Instant.now()).replace(':', '-');
            File[] files = Files.isSymbolicLink(this.pendingDirectory.toPath()) ? null : this.pendingDirectory.listFiles((dir, name) -> JournalEvidence.isEvidence(name));
            if (files == null) {
               throw new IOException("Could not list pending transaction directory");
            } else {
               int archived = 0;

               if (files.length == 0) throw new IOException("Pending evidence disappeared; inspect manually");
               // Copy all evidence before removing any source, never replace an existing archive.
               for (File source : files) {
                  if (!Files.isRegularFile(source.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                     throw new IOException("Non-regular journal evidence: " + source.getName());
                  File target = new File(this.recoveryDirectory, stamp + "-" + source.getName());
                  Files.copy(source.toPath(), target.toPath());
                  if (Files.mismatch(source.toPath(), target.toPath()) != -1L)
                     throw new IOException("Journal archive verification failed: " + source.getName());
               }
               for (File source : files) { Files.delete(source.toPath()); archived++; }

               String line = Instant.now()
                  + "\taction=ARCHIVE_PENDING\tactor="
                  + escape(normalizedActor)
                  + "\tcount="
                  + archived
                  + "\tcorrupt="
                  + scan.corrupt()
                  + System.lineSeparator();
               Files.writeString(
                  this.recoveryLog.toPath(), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE
               );
               return new PendingTransactionJournal.ArchiveResult(true, archived, "Pending transaction evidence diarsipkan=" + archived + ".");
            }
         } catch (IOException var12) {
            return new PendingTransactionJournal.ArchiveResult(false, 0, "Gagal mengarsipkan pending transaction evidence: " + var12.getMessage());
         }
      }
   }

   public File pendingDirectory() {
      return this.pendingDirectory;
   }

   private void persist(PendingTransactionJournal.JournalEntry entry) throws IOException {
      ensureDirectory(this.pendingDirectory);
      File temp = this.tempFor(entry.transactionId());
      File target = this.fileFor(entry.transactionId());
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("meta.schema", 1);
      yaml.set("meta.updated-at", Instant.now().toString());
      yaml.set("transaction.id", entry.transactionId().toString());
      yaml.set("transaction.started-at", entry.startedAt().toString());
      yaml.set("transaction.stage", entry.stage().name());
      yaml.set("transaction.type", entry.type().name());
      yaml.set("transaction.amount", entry.amount());
      yaml.set("transaction.unit-price", entry.unitPrice());
      yaml.set("transaction.total", entry.total());
      yaml.set("transaction.stock-before", entry.stockBefore());
      yaml.set("player.uuid", entry.playerId().toString());
      yaml.set("player.name", entry.playerName());
      yaml.set("shop.id", entry.shopId());
      yaml.set("shop.listing", entry.listingId());
      yaml.save(temp);
      YamlConfiguration verified = loadStrict(temp);
      if (verified.getInt("meta.schema", -1) == 1
         && entry.transactionId().toString().equals(verified.getString("transaction.id", ""))
         && entry.stage().name().equals(verified.getString("transaction.stage", ""))) {
         moveReplace(temp, target);
      } else {
         throw new IOException("pending transaction journal verification failed for " + entry.transactionId());
      }
   }

   private File fileFor(UUID transactionId) {
      return new File(this.pendingDirectory, transactionId.toString().toLowerCase(Locale.ROOT) + ".yml");
   }

   private File tempFor(UUID transactionId) {
      return new File(this.pendingDirectory, transactionId.toString().toLowerCase(Locale.ROOT) + ".tmp");
   }

   private static void ensureDirectory(File directory) throws IOException {
      if (!directory.exists() && !directory.mkdirs()) {
         throw new IOException("Could not create directory: " + directory);
      } else if (!directory.isDirectory()) {
         throw new IOException("Path is not a directory: " + directory);
      }
   }

   private static YamlConfiguration loadStrict(File source) throws IOException {
      YamlConfiguration yaml = new YamlConfiguration();

      try {
         yaml.load(source);
         return yaml;
      } catch (InvalidConfigurationException var3) {
         throw new IOException("Invalid YAML in " + source.getName() + ": " + var3.getMessage(), var3);
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   private static String escape(String value) {
      return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "\\r").replace("\n", "\\n");
   }

   public record ArchiveResult(boolean success, int archived, String message) {
   }

   public record JournalEntry(
      UUID transactionId,
      UUID playerId,
      String playerName,
      String shopId,
      String listingId,
      TransactionType type,
      int amount,
      double unitPrice,
      double total,
      int stockBefore,
      Instant startedAt,
      PendingTransactionJournal.Stage stage
   ) {
      public PendingTransactionJournal.JournalEntry withStage(PendingTransactionJournal.Stage nextStage) {
         return new PendingTransactionJournal.JournalEntry(
            this.transactionId,
            this.playerId,
            this.playerName,
            this.shopId,
            this.listingId,
            this.type,
            this.amount,
            this.unitPrice,
            this.total,
            this.stockBefore,
            this.startedAt,
            nextStage
         );
      }
   }

   public record PendingEvidence(String fileName, UUID transactionId, String stage, String playerName, String shopId, String listingId, boolean corrupt) {
   }

   public record ScanResult(int total, int corrupt, List<PendingTransactionJournal.PendingEvidence> evidence) {
      public UUID firstTransactionId() {
         return this.evidence.stream().map(PendingTransactionJournal.PendingEvidence::transactionId).filter(id -> id != null).findFirst().orElse(null);
      }

      public String summary() {
         if (this.total == 0) {
            return "pending=0";
         } else {
            PendingTransactionJournal.PendingEvidence first = this.evidence.get(0);
            return "pending=" + this.total + ", corrupt=" + this.corrupt + ", first=" + first.fileName() + ", stage=" + first.stage();
         }
      }
   }

   public static enum Stage {
      PREPARED,
      MONEY_WITHDRAWN,
      ITEM_ADDED,
      ITEM_REMOVED,
      MONEY_DEPOSITED,
      STOCK_PERSISTED;
   }
}
