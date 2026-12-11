package id.vephilim.economy.transaction;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Main-thread single transaction gate; monotonic time avoids wall-clock jumps. */
final class TransactionGate {
    private final long cooldownNanos;
    private final Map<UUID,Long> last = new HashMap<>();
    private UUID active;
    private boolean closed;
    private boolean forgetActive;
    TransactionGate(long cooldownMillis) {
        cooldownNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(Math.max(0L,cooldownMillis));
    }
    boolean enter(UUID player,long now) {
        if (closed || active != null) return false;
        Long previous = last.get(player);
        if (previous != null && now-previous < cooldownNanos) return false;
        active=player; forgetActive=false; last.put(player,now); return true;
    }
    void leave(UUID player) {
        if (!player.equals(active)) throw new IllegalStateException("Transaction ownership mismatch");
        if (forgetActive || closed) last.remove(player);
        active=null; forgetActive=false;
    }
    void forget(UUID player) {
        if (player.equals(active)) forgetActive=true;
        else last.remove(player);
    }
    void close() { closed=true; last.clear(); }
    boolean closed() { return closed; }
    boolean active() { return active!=null; }
    int tracked() { return last.size(); }
}
