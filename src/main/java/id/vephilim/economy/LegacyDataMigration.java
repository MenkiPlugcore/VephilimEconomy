package id.vephilim.economy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Offline-startup copy migration. Never deletes or modifies the legacy data directory. */
final class LegacyDataMigration {
    static final String MARKER = ".vephilim-rc2-migrated";
    private static final String CONTENT = "CdrVephilimEconomy -> VephilimEconomy; schema=1\n";
    private LegacyDataMigration() {}

    static String prepare(Path target) throws IOException {
        target = target.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent == null || !target.getFileName().toString().equals("VephilimEconomy")) throw new IOException("Unexpected data directory");
        directory(parent);
        Path source = parent.resolve("CdrVephilimEconomy");
        Path stage = parent.resolve(".vephilim-economy-rc2-stage");
        boolean old = exists(source), current = exists(target);
        if (exists(stage)) throw new IOException("Incomplete migration staging directory; inspect it with server stopped: " + stage);
        if (old) directory(source);
        if (current) {
            directory(target);
            Path marker = target.resolve(MARKER);
            if (exists(marker)) {
                if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) != CONTENT.length() || !Files.readString(marker).equals(CONTENT)) throw new IOException("Invalid migration marker");
                return "ALREADY_MIGRATED";
            }
            if (old) throw new IOException("Both data directories exist without a migration marker; no automatic overwrite or merge");
            return "NATIVE_EXISTING";
        }
        if (!old) {
            if (exists(parent.resolve(".cdrvephilimeconomy-license-state.yml"))) throw new IOException("Legacy license marker exists but data is missing; restore backup first");
            return "FRESH_INSTALL";
        }
        if (exists(source.resolve(MARKER))) throw new IOException("Reserved migration marker in legacy directory");
        // Refuse incomplete legacy data rather than letting startup regenerate economy files.
        for (String name : List.of("config.yml", "shops.yml", "stock.yml")) {
            Path required = source.resolve(name);
            if (!Files.isRegularFile(required, LinkOption.NOFOLLOW_LINKS) || Files.size(required) == 0) throw new IOException("Missing or empty legacy file: " + name);
        }
        Map<String,String> before = snapshot(source);
        Files.createDirectory(stage);
        // A failed migration deliberately leaves staging for operator review. Source remains untouched.
        try (var walk = Files.walk(source)) {
            for (Path path : walk.sorted().toList()) {
                Path relative = source.relativize(path);
                if (path.equals(source)) continue;
                Path out = stage.resolve(relative);
                BasicFileAttributes attrs = attrs(path);
                if (attrs.isDirectory()) Files.createDirectory(out);
                else if (attrs.isRegularFile()) Files.copy(path, out, LinkOption.NOFOLLOW_LINKS);
                else throw new IOException("Unsupported legacy entry: " + relative);
            }
        }
        if (!before.equals(snapshot(source)) || !before.equals(snapshot(stage))) throw new IOException("Migration fingerprint mismatch; legacy data may have changed");
        Files.writeString(stage.resolve(MARKER), CONTENT, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        if (exists(target)) throw new IOException("Destination appeared during migration; no overwrite");
        // Same filesystem; fail if atomic publish unsupported. Requires exclusive stopped-server upgrade.
        Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE);
        return "MIGRATED_VERIFIED (legacy retained)";
    }

    private static boolean exists(Path p) throws IOException {
        try { attrs(p); return true; } catch (NoSuchFileException e) { return false; }
    }
    private static BasicFileAttributes attrs(Path p) throws IOException {
        return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }
    private static void directory(Path p) throws IOException {
        if (!attrs(p).isDirectory()) throw new IOException("Not a real directory: " + p);
    }
    private static Map<String,String> snapshot(Path root) throws IOException {
        Map<String,String> result = new TreeMap<>();
        try (var walk = Files.walk(root)) {
            for (Path p : walk.toList()) {
                if (p.equals(root)) continue;
                BasicFileAttributes a = attrs(p);
                String name = root.relativize(p).toString();
                if (a.isDirectory()) result.put(name, "D");
                else if (a.isRegularFile()) result.put(name, "F:" + a.size() + ":" + digest(p));
                else throw new IOException("Unsupported legacy entry: " + name);
            }
        }
        return result;
    }
    private static String digest(Path p) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) != -1) md.update(buf,0,n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
    }
}
