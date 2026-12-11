package id.cdr.vephilimeconomy.shop;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class ShopsSchemaManager {
   public static final int LEGACY_SCHEMA = 1;
   public static final int CURRENT_SCHEMA = 2;
   private static final int MIGRATION_MARKER_SCHEMA = 1;

   private ShopsSchemaManager() {
   }

   public static ShopsSchemaManager.SchemaStatus inspect(File file) throws IOException {
      YamlConfiguration yaml = loadStrict(file);
      int schema = detectSchema(yaml);
      validateSupported(schema);
      return new ShopsSchemaManager.SchemaStatus(schema, schema == 2, false, schema == 2 ? "schema current" : "legacy schema requires migration");
   }

   public static boolean hasPendingRecovery(File file) {
      File parent = file.getParentFile();
      return new File(parent, file.getName() + ".schema.pending").isFile();
   }

   public static ShopsSchemaManager.SchemaStatus ensureCurrent(File file, Logger logger) throws IOException {
      File parent = file.getParentFile();
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
         throw new IOException("Tidak dapat membuat data directory untuk schema migration.");
      } else {
         File backup = new File(parent, file.getName() + ".schema-v1.bak");
         File temp = new File(parent, file.getName() + ".schema.tmp");
         File pending = new File(parent, file.getName() + ".schema.pending");
         File last = new File(parent, file.getName() + ".schema.last");
         if (pending.isFile()) {
            recoverInterruptedMigration(file, backup, temp, pending, last, logger);
         }

         YamlConfiguration yaml = loadStrict(file);
         int schema = detectSchema(yaml);
         validateSupported(schema);
         if (schema == 2) {
            Files.deleteIfExists(temp.toPath());
            return new ShopsSchemaManager.SchemaStatus(schema, true, false, "schema current");
         } else if (schema != 1) {
            throw new IOException("shops.yml schema " + schema + " tidak memiliki migration path ke 2.");
         } else {
            ConfigurationSection shops = yaml.getConfigurationSection("shops");
            if (shops == null) {
               throw new IOException("shops.yml legacy tidak memiliki section 'shops'.");
            } else {
               byte[] original = Files.readAllBytes(file.toPath());
               String sourceHash = sha256(original);
               Files.copy(file.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
               byte[] backupBytes = Files.readAllBytes(backup.toPath());
               if (!MessageDigest.isEqual(original, backupBytes)) {
                  throw new IOException("Backup schema migration tidak identik dengan shops.yml sumber. Migration dibatalkan.");
               } else {
                  for (String shopId : shops.getKeys(false)) {
                     ConfigurationSection shop = shops.getConfigurationSection(shopId);
                     if (shop != null) {
                        if (!shop.contains("manager")) {
                           shop.set("manager", "");
                        }

                        if (shop.getConfigurationSection("listings") == null) {
                           shop.createSection("listings");
                        }
                     }
                  }

                  Instant now = Instant.now();
                  yaml.set("meta.schema", 2);
                  yaml.set("meta.migrated-from", 1);
                  yaml.set("meta.migrated-at", now.toString());
                  yaml.set("meta.updated-at", now.toString());

                  try {
                     yaml.save(temp);
                     YamlConfiguration verified = loadStrict(temp);
                     if (detectSchema(verified) != 2 || verified.getConfigurationSection("shops") == null) {
                        throw new IOException("Hasil migration shops.yml gagal verifikasi.");
                     }

                     String candidateHash = sha256(Files.readAllBytes(temp.toPath()));
                     writePendingMarker(pending, sourceHash, candidateHash, now);
                     moveReplace(temp, file);
                     YamlConfiguration finalYaml = loadStrict(file);
                     if (detectSchema(finalYaml) != 2 || finalYaml.getConfigurationSection("shops") == null) {
                        throw new IOException("shops.yml hasil migration gagal verifikasi setelah replace.");
                     }

                     String liveHash = sha256(Files.readAllBytes(file.toPath()));
                     if (!liveHash.equals(candidateHash)) {
                        throw new IOException("Hash shops.yml hasil migration berbeda dari candidate yang sudah diverifikasi.");
                     }
                  } catch (IOException var18) {
                     Files.deleteIfExists(temp.toPath());
                     throw var18;
                  }

                  archivePendingMarker(pending, last, logger);
                  if (logger != null) {
                     logger.warning("shops.yml schema migrated v1 -> v2. Backup verified: " + backup.getName());
                  }

                  return new ShopsSchemaManager.SchemaStatus(2, true, true, "migrated v1 -> v2 with verified backup");
               }
            }
         }
      }
   }

   public static void stampMutation(YamlConfiguration yaml) {
      yaml.set("meta.schema", 2);
      yaml.set("meta.updated-at", Instant.now().toString());
   }

   public static int detectSchema(YamlConfiguration yaml) throws IOException {
      if (!yaml.contains("meta.schema")) {
         return 1;
      } else if (yaml.get("meta.schema") instanceof Number number) {
         double asDouble = number.doubleValue();
         if (Double.isFinite(asDouble) && asDouble == Math.rint(asDouble)) {
            return number.intValue();
         } else {
            throw new IOException("meta.schema harus berupa integer.");
         }
      } else {
         throw new IOException("meta.schema harus berupa integer.");
      }
   }

   public static void validateSupported(int schema) throws IOException {
      if (schema < 1) {
         throw new IOException("shops.yml schema tidak valid: " + schema);
      } else if (schema > 2) {
         throw new IOException("shops.yml schema " + schema + " lebih baru dari yang didukung plugin (2). Upgrade plugin sebelum memuat file ini.");
      }
   }

   private static void recoverInterruptedMigration(File file, File backup, File temp, File pending, File last, Logger logger) throws IOException {
      try {
         YamlConfiguration live = loadStrict(file);
         int liveSchema = detectSchema(live);
         validateSupported(liveSchema);
         if (live.getConfigurationSection("shops") == null) {
            throw new IOException("shops.yml tidak memiliki section 'shops'.");
         } else {
            Files.deleteIfExists(temp.toPath());
            if (liveSchema == 2) {
               if (logger != null) {
                  logger.warning("Recovery schema migration: shops.yml sudah v2; pending marker lama diarsipkan sebagai committed recovery.");
               }

               archivePendingMarker(pending, last, logger);
            } else {
               if (logger != null) {
                  logger.warning("Recovery schema migration: shops.yml masih legacy v" + liveSchema + "; migration akan diulang dari file live yang valid.");
               }

               archivePendingMarker(pending, last, logger);
            }
         }
      } catch (IOException var14) {
         if (!backup.isFile()) {
            throw new IOException(
               "Interrupted schema migration terdeteksi, shops.yml tidak sehat, dan backup migration tidak tersedia: " + var14.getMessage(), var14
            );
         } else {
            YamlConfiguration backupYaml = loadStrict(backup);
            int backupSchema = detectSchema(backupYaml);
            validateSupported(backupSchema);
            if (backupYaml.getConfigurationSection("shops") == null) {
               throw new IOException("Backup migration tidak memiliki section 'shops'.");
            } else {
               File recoveryTemp = new File(file.getParentFile(), file.getName() + ".schema.recover.tmp");

               try {
                  Files.copy(backup.toPath(), recoveryTemp.toPath(), StandardCopyOption.REPLACE_EXISTING);
                  loadStrict(recoveryTemp);
                  moveReplace(recoveryTemp, file);
               } finally {
                  Files.deleteIfExists(recoveryTemp.toPath());
                  Files.deleteIfExists(temp.toPath());
               }

               if (logger != null) {
                  logger.severe(
                     "Interrupted schema migration dipulihkan dari backup "
                        + backup.getName()
                        + ". Migration akan diverifikasi dan dijalankan ulang sebelum shop management aktif."
                  );
               }

               archivePendingMarker(pending, last, logger);
            }
         }
      }
   }

   private static void writePendingMarker(File pending, String sourceHash, String candidateHash, Instant startedAt) throws IOException {
      YamlConfiguration marker = new YamlConfiguration();
      marker.set("meta.schema", 1);
      marker.set("state", "PREPARED");
      marker.set("from-schema", 1);
      marker.set("to-schema", 2);
      marker.set("started-at", startedAt.toString());
      marker.set("source-sha256", sourceHash);
      marker.set("candidate-sha256", candidateHash);
      marker.save(pending);
      loadStrict(pending);
   }

   private static void archivePendingMarker(File pending, File last, Logger logger) {
      if (pending.isFile()) {
         try {
            Files.move(pending.toPath(), last.toPath(), StandardCopyOption.REPLACE_EXISTING);
         } catch (IOException var4) {
            if (logger != null) {
               logger.warning("Gagal mengarsipkan schema pending marker; marker dipertahankan untuk recovery berikutnya: " + var4.getMessage());
            }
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

   private static YamlConfiguration loadStrict(File file) throws IOException {
      if (!file.isFile()) {
         throw new IOException(file.getName() + " tidak ditemukan.");
      } else {
         YamlConfiguration yaml = new YamlConfiguration();

         try {
            yaml.load(file);
            return yaml;
         } catch (InvalidConfigurationException var3) {
            throw new IOException("Invalid YAML in " + file.getName() + ": " + var3.getMessage(), var3);
         }
      }
   }

   private static void moveReplace(File source, File target) throws IOException {
      try {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException var3) {
         Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
   }

   public record SchemaStatus(int schema, boolean current, boolean migrated, String detail) {
   }
}
