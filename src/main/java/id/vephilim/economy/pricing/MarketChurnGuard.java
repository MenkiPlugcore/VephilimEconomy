package id.vephilim.economy.pricing;

import id.vephilim.economy.transaction.TransactionType;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.Map;

/** Bounded, process-local monotonic trade direction history. Main-thread runtime, synchronized for safe inspection. */
final class MarketChurnGuard {
   private static final long RETENTION = 600_000_000_000L;
   private final int capacity;
   private final LinkedHashMap<String, Stamp> entries = new LinkedHashMap<>();
   private record Stamp(TransactionType type, long at) {}

   MarketChurnGuard(int capacity) {
      if (capacity < 1) throw new IllegalArgumentException("capacity");
      this.capacity = capacity;
   }

   synchronized long remainingMillis(String key, TransactionType type, long now, long cooldownMillis) {
      if (cooldownMillis <= 0) return 0L;
      purge(now);
      Stamp previous = entries.get(key);
      if (previous == null) {
         if (entries.size() < capacity) return 0L;
         return ceilMillis(RETENTION - elapsed(now, entries.values().iterator().next().at()));
      }
      if (previous.type() == type) return 0L;
      long cooldownNanos = Math.min(600_000L, cooldownMillis) * 1_000_000L;
      return ceilMillis(cooldownNanos - elapsed(now, previous.at()));
   }

   synchronized void record(String key, TransactionType type, long now) {
      purge(now);
      if (!entries.containsKey(key) && entries.size() >= capacity) return;
      entries.remove(key);
      entries.put(key, new Stamp(type, now));
   }

   synchronized void clear() { entries.clear(); }
   synchronized int size() { return entries.size(); }

   private void purge(long now) {
      Iterator<Map.Entry<String, Stamp>> it = entries.entrySet().iterator();
      while (it.hasNext()) {
         if (elapsed(now, it.next().getValue().at()) < RETENTION) break;
         it.remove();
      }
   }

   private static long elapsed(long now, long then) { return Math.max(0L, now - then); }
   private static long ceilMillis(long nanos) { return nanos <= 0 ? 0L : (nanos + 999_999L) / 1_000_000L; }
}
