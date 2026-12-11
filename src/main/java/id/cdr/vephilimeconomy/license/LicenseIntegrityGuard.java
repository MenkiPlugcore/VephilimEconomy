package id.cdr.vephilimeconomy.license;

import id.cdr.vephilimeconomy.CdrVephilimEconomy;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

public final class LicenseIntegrityGuard {
   private static final String EMBEDDED_RESOURCE = "META-INF/MENKIESTES-LICENSE.txt";
   private static final String LICENSE_FILE_NAME = "LICENSE.txt";
   private static final String INSTALL_MARKER_NAME = ".cdrvephilimeconomy-license-state.yml";
   private static final String PRODUCT = "CdrVephilimEconomy";
   private static final String LICENSE_NAME = "MENKIESTES SOFTWARE LICENSE v1.0";
   private static final String EXPECTED_SHA256 = "404e9fde89c98ade3cbce360729500ee7801914fd18be47e28727bafad3989c3";
   private static final String SIGNATURE_SALT = "CADERA-MENKIESTES-CDRVEPHILIMECONOMY-LICENSE-GUARD-v1";
   private final CdrVephilimEconomy plugin;
   private File licenseFile;
   private File markerFile;
   private byte[] templateBytes;
   private String templateHash;
   private BukkitTask monitorTask;
   private boolean violationTriggered;

   public LicenseIntegrityGuard(CdrVephilimEconomy plugin) {
      this.plugin = plugin;
   }

   public static boolean verify(Logger logger) {
      try {
         boolean var3;
         try (InputStream input = LicenseIntegrityGuard.class.getClassLoader().getResourceAsStream("META-INF/MENKIESTES-LICENSE.txt")) {
            if (input == null) {
               logger.severe("MENKIESTES license integrity check FAILED: embedded license resource is missing.");
               return false;
            }

            String actual = sha256(input.readAllBytes());
            if (!"404e9fde89c98ade3cbce360729500ee7801914fd18be47e28727bafad3989c3".equalsIgnoreCase(actual)) {
               logger.severe("MENKIESTES license integrity check FAILED: embedded license fingerprint mismatch.");
               logger.severe("Expected=404e9fde89c98ade3cbce360729500ee7801914fd18be47e28727bafad3989c3, actual=" + actual + ".");
               return false;
            }

            var3 = true;
         }

         return var3;
      } catch (NoSuchAlgorithmException | IOException var6) {
         logger.severe("MENKIESTES license integrity check FAILED: " + var6.getMessage());
         return false;
      }
   }

   public void initializeOrThrow() {
      try {
         this.templateBytes = this.readEmbeddedLicense();
         this.templateHash = sha256(this.templateBytes);
         if (!"404e9fde89c98ade3cbce360729500ee7801914fd18be47e28727bafad3989c3".equalsIgnoreCase(this.templateHash)) {
            throw new LicenseIntegrityGuard.LicenseIntegrityException(
               "Embedded MENKIESTES license fingerprint mismatch. Expected 404e9fde89c98ade3cbce360729500ee7801914fd18be47e28727bafad3989c3 but found "
                  + this.templateHash
                  + "."
            );
         } else {
            File dataFolder = this.plugin.getDataFolder();
            File pluginsFolder = dataFolder.getParentFile();
            if (pluginsFolder == null) {
               throw new LicenseIntegrityGuard.LicenseIntegrityException("Unable to resolve the server plugins directory.");
            } else {
               this.licenseFile = new File(dataFolder, "LICENSE.txt");
               this.markerFile = new File(pluginsFolder, ".cdrvephilimeconomy-license-state.yml");
               boolean licenseExists = this.licenseFile.isFile();
               boolean markerExists = this.markerFile.isFile();
               if (!licenseExists && !markerExists) {
                  this.bootstrapNewInstallation();
               } else if (licenseExists && !markerExists) {
                  this.verifyLicenseFile();
                  this.writeInstallMarker(UUID.randomUUID().toString(), Instant.now().toString());
                  this.plugin.getLogger().info("License state marker created for existing valid LICENSE.txt.");
               }

               this.verifyExistingInstallation();
               this.plugin.getLogger().info("MENKIESTES SOFTWARE LICENSE v1.0 integrity: VALID.");
            }
         }
      } catch (NoSuchAlgorithmException | IOException var5) {
         throw new IllegalStateException("CdrVephilimEconomy license initialization failed: " + var5.getMessage(), var5);
      } catch (LicenseIntegrityGuard.LicenseIntegrityException var6) {
         throw new IllegalStateException(
            "CdrVephilimEconomy LICENSE INTEGRITY FAILURE: " + var6.getMessage() + " Restore the original LICENSE.txt before starting the plugin.", var6
         );
      }
   }

   public void startMonitoring() {
      this.stopMonitoring();
      this.violationTriggered = false;
      long ticks = Math.max(20L, this.plugin.getConfig().getLong("production.license-integrity-check-ticks", 100L));
      this.monitorTask = this.plugin.getServer().getScheduler().runTaskTimer(this.plugin, () -> {
         if (!this.violationTriggered) {
            try {
               this.verifyExistingInstallation();
            } catch (Exception var2) {
               this.violationTriggered = true;
               this.plugin.getLogger().severe("============================================================");
               this.plugin.getLogger().severe("CDRVEPHILIMECONOMY LICENSE INTEGRITY FAILURE");
               this.plugin.getLogger().severe(var2.getMessage());
               this.plugin.getLogger().severe("The plugin will now be disabled.");
               this.plugin.getLogger().severe("============================================================");
               this.plugin.getServer().getPluginManager().disablePlugin(this.plugin);
            }
         }
      }, ticks, ticks);
   }

   public void stopMonitoring() {
      if (this.monitorTask != null) {
         this.monitorTask.cancel();
         this.monitorTask = null;
      }
   }

   public String statusName() {
      try {
         this.verifyExistingInstallation();
         return "VALID";
      } catch (Exception var2) {
         return "INVALID";
      }
   }

   public File licenseFile() {
      return this.licenseFile;
   }

   private void bootstrapNewInstallation() throws IOException, NoSuchAlgorithmException {
      File dataFolder = this.plugin.getDataFolder();
      if (!dataFolder.exists() && !dataFolder.mkdirs()) {
         throw new IOException("Unable to create plugin data directory: " + dataFolder.getAbsolutePath());
      } else {
         atomicWrite(this.licenseFile.toPath(), this.templateBytes);
         String installationId = UUID.randomUUID().toString();
         this.writeInstallMarker(installationId, Instant.now().toString());
         this.plugin.getLogger().info("Generated required runtime license file: " + this.licenseFile.getPath());
      }
   }

   private void verifyExistingInstallation() throws IOException, NoSuchAlgorithmException, LicenseIntegrityGuard.LicenseIntegrityException {
      if (this.licenseFile == null || this.markerFile == null || this.templateHash == null) {
         throw new LicenseIntegrityGuard.LicenseIntegrityException("License guard is not initialized.");
      } else if (!this.markerFile.isFile()) {
         throw new LicenseIntegrityGuard.LicenseIntegrityException("Installation license marker is missing: " + this.markerFile.getName());
      } else {
         this.verifyLicenseFile();
         this.verifyInstallMarker();
      }
   }

   private void verifyLicenseFile() throws IOException, NoSuchAlgorithmException, LicenseIntegrityGuard.LicenseIntegrityException {
      if (!this.licenseFile.isFile()) {
         throw new LicenseIntegrityGuard.LicenseIntegrityException("Required LICENSE.txt is missing from plugins/CdrVephilimEconomy/.");
      } else {
         String currentHash = sha256(Files.readAllBytes(this.licenseFile.toPath()));
         if (!this.templateHash.equalsIgnoreCase(currentHash)) {
            throw new LicenseIntegrityGuard.LicenseIntegrityException(
               "LICENSE.txt was modified. Expected SHA-256 " + this.templateHash + " but found " + currentHash + "."
            );
         }
      }
   }

   private void verifyInstallMarker() throws IOException, LicenseIntegrityGuard.LicenseIntegrityException, NoSuchAlgorithmException {
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.markerFile);
      String product = yaml.getString("product", "");
      String license = yaml.getString("license", "");
      String installationId = yaml.getString("installation-id", "");
      String storedHash = yaml.getString("template-sha256", "");
      String signature = yaml.getString("signature", "");
      if (!"CdrVephilimEconomy".equals(product)) {
         throw new LicenseIntegrityGuard.LicenseIntegrityException("Installation marker has an invalid product identifier.");
      } else if (!"MENKIESTES SOFTWARE LICENSE v1.0".equals(license)) {
         throw new LicenseIntegrityGuard.LicenseIntegrityException("Installation marker has an invalid license identifier.");
      } else if (installationId.isBlank()) {
         throw new LicenseIntegrityGuard.LicenseIntegrityException("Installation marker has no installation ID.");
      } else if (!this.templateHash.equalsIgnoreCase(storedHash)) {
         throw new LicenseIntegrityGuard.LicenseIntegrityException("Installation marker license hash does not match this build.");
      } else {
         String expectedSignature = this.stateSignature(installationId, storedHash);
         if (!expectedSignature.equalsIgnoreCase(signature)) {
            throw new LicenseIntegrityGuard.LicenseIntegrityException("Installation marker signature is invalid.");
         }
      }
   }

   private void writeInstallMarker(String installationId, String createdAt) throws IOException, NoSuchAlgorithmException {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("product", "CdrVephilimEconomy");
      yaml.set("license", "MENKIESTES SOFTWARE LICENSE v1.0");
      yaml.set("installation-id", installationId);
      yaml.set("created-at", createdAt);
      yaml.set("template-sha256", this.templateHash);
      yaml.set("signature", this.stateSignature(installationId, this.templateHash));
      yaml.set("notice", "Do not remove or alter plugins/CdrVephilimEconomy/LICENSE.txt.");
      atomicWrite(this.markerFile.toPath(), yaml.saveToString().getBytes(StandardCharsets.UTF_8));
   }

   private byte[] readEmbeddedLicense() throws IOException {
      byte[] var2;
      try (InputStream stream = LicenseIntegrityGuard.class.getClassLoader().getResourceAsStream("META-INF/MENKIESTES-LICENSE.txt")) {
         if (stream == null) {
            throw new IOException("Bundled MENKIESTES license is missing from the plugin JAR.");
         }

         var2 = stream.readAllBytes();
      }

      return var2;
   }

   private String stateSignature(String installationId, String hash) throws NoSuchAlgorithmException {
      return sha256(
         ("CdrVephilimEconomy|MENKIESTES SOFTWARE LICENSE v1.0|" + installationId + "|" + hash + "|CADERA-MENKIESTES-CDRVEPHILIMECONOMY-LICENSE-GUARD-v1")
            .getBytes(StandardCharsets.UTF_8)
      );
   }

   private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(bytes));
   }

   private static void atomicWrite(Path target, byte[] content) throws IOException {
      Path parent = target.getParent();
      if (parent != null) {
         Files.createDirectories(parent);
      }

      Path temp = Files.createTempFile(parent, target.getFileName().toString(), ".tmp");
      boolean moved = false;

      try {
         Files.write(temp, content);

         try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException var9) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
         }

         moved = true;
      } finally {
         if (!moved) {
            Files.deleteIfExists(temp);
         }
      }
   }

   private static final class LicenseIntegrityException extends Exception {
      private LicenseIntegrityException(String message) {
         super(message);
      }
   }
}
