package id.vephilim.economy.gui;

import java.util.Objects;
import java.util.UUID;

/** Main-thread state for a single rendered shop view, never shared between players. */
final class ShopViewState<T> {
   private final T snapshot;
   private final UUID viewer;
   private boolean refreshPending;
   private String confirmationKey;
   private long confirmationStarted;
   private static final long MIN_CONFIRM_NANOS = 600_000_000L;
   private static final long MAX_CONFIRM_NANOS = 5_000_000_000L;

   ShopViewState(T snapshot, UUID viewer) {
      this.snapshot = Objects.requireNonNull(snapshot);
      this.viewer = Objects.requireNonNull(viewer);
   }

   boolean isViewer(UUID candidate) { return viewer.equals(candidate); }
   boolean matches(T current) { return snapshot == current; }
   boolean refreshPending() { return refreshPending; }
   void cancelConfirmation() { confirmationKey = null; }

   /** Returns true once for a matching deliberate confirmation; fast duplicate clicks never commit. */
   boolean confirm(String key, long now) {
      Objects.requireNonNull(key);
      if (refreshPending) return false;
      long elapsed = now - confirmationStarted;
      if (!key.equals(confirmationKey) || elapsed < 0 || elapsed >= MAX_CONFIRM_NANOS) {
         confirmationKey = key;
         confirmationStarted = now;
         return false;
      }
      if (elapsed < MIN_CONFIRM_NANOS) return false;
      cancelConfirmation();
      return true;
   }

   boolean beginRefresh() {
      if (refreshPending) return false;
      refreshPending = true;
      cancelConfirmation();
      return true;
   }
}
