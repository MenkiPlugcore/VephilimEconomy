package id.vephilim.economy.transaction;

import java.util.UUID;

/** Preserve incomplete write evidence as well as published journals. */
final class JournalEvidence {
    private JournalEvidence() {}
    static boolean isEvidence(String name) { return name.endsWith(".yml") || name.endsWith(".tmp"); }
    static boolean matches(String name, UUID id) {
        return name.equals(id+".yml") || name.equals(id+".tmp");
    }
}
