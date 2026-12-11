package id.vephilim.economy;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Standalone Java 21 fixture qualification; no Bukkit/server needed. */
public final class MigrationSelfTest {
    interface Checked { void run() throws IOException; }
    static void require(boolean ok) { if (!ok) throw new AssertionError(); }
    static void rejected(Checked fn) throws IOException {
        try { fn.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Expected fail-closed migration");
    }
    static Path legacy(Path parent) throws IOException {
        Path old=Files.createDirectory(parent.resolve("CdrVephilimEconomy"));
        for (String n:List.of("config.yml","shops.yml","stock.yml","discounts.yml","governance.yml","safety.lock","LICENSE.txt")) Files.writeString(old.resolve(n),n+" original");
        Files.createDirectories(old.resolve("logs")); Files.writeString(old.resolve("logs/audit.log"),"history");
        Files.createDirectories(old.resolve("pending")); Files.writeString(old.resolve("pending/tx.yml"),"pending evidence");
        return old;
    }
    public static void main(String[] args) throws IOException {
        Path root=Files.createTempDirectory("veph-migration-test-");
        try {
            Path p=Files.createDirectory(root.resolve("success")),old=legacy(p),dst=p.resolve("VephilimEconomy");
            require(LegacyDataMigration.prepare(dst).startsWith("MIGRATED_VERIFIED"));
            try(var paths=Files.walk(old)) { for(Path f:paths.filter(Files::isRegularFile).toList()) require(Files.mismatch(f,dst.resolve(old.relativize(f)))==-1); }
            Files.writeString(dst.resolve("stock.yml"),"new stock");
            require(LegacyDataMigration.prepare(dst).equals("ALREADY_MIGRATED"));
            require(Files.readString(dst.resolve("stock.yml")).equals("new stock"));
            require(Files.readString(old.resolve("stock.yml")).equals("stock.yml original"));
            Path q=Files.createDirectory(root.resolve("collision"));legacy(q);Path qdst=Files.createDirectory(q.resolve("VephilimEconomy")); Files.writeString(qdst.resolve("stock.yml"),"untouched");rejected(()->LegacyDataMigration.prepare(qdst));require(Files.readString(qdst.resolve("stock.yml")).equals("untouched"));
            Path r=Files.createDirectory(root.resolve("missing"));Path rold=legacy(r);Files.delete(rold.resolve("stock.yml"));rejected(()->LegacyDataMigration.prepare(r.resolve("VephilimEconomy")));require(Files.notExists(r.resolve("VephilimEconomy")));
            Path s=Files.createDirectory(root.resolve("stale"));legacy(s);Files.createDirectory(s.resolve(".vephilim-economy-rc2-stage"));rejected(()->LegacyDataMigration.prepare(s.resolve("VephilimEconomy")));
            Path t=Files.createDirectory(root.resolve("fresh"));require(LegacyDataMigration.prepare(t.resolve("VephilimEconomy")).equals("FRESH_INSTALL"));
            Path u=Files.createDirectory(root.resolve("orphan"));Files.writeString(u.resolve(".cdrvephilimeconomy-license-state.yml"),"legacy marker");rejected(()->LegacyDataMigration.prepare(u.resolve("VephilimEconomy")));
            Path v=Files.createDirectory(root.resolve("bad-marker"));legacy(v);Path vd=Files.createDirectory(v.resolve("VephilimEconomy"));Files.writeString(vd.resolve(LegacyDataMigration.MARKER),"invalid");rejected(()->LegacyDataMigration.prepare(vd));
            Path w=Files.createDirectory(root.resolve("native"));Path wd=Files.createDirectory(w.resolve("VephilimEconomy"));require(LegacyDataMigration.prepare(wd).equals("NATIVE_EXISTING"));
            System.out.println("MIGRATION_SELF_TEST_PASS (8 fixture scenarios; not runtime qualification)");
        } finally { try(var walk=Files.walk(root)) { for(Path f:walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(f); } }
    }
}
