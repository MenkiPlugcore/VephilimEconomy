package id.vephilim.economy.gui;

import java.util.Objects;
import java.util.UUID;

/** Main-thread state for a single rendered shop view, never shared between players. */
final class ShopViewState<T> {
   private final T snapshot;
   private final UUID viewer;
   private boolean refreshPending;

   ShopViewState(T snapshot, UUID viewer) {
      this.snapshot = Objects.requireNonNull(snapshot);
      this.viewer = Objects.requireNonNull(viewer);
   }

   boolean isViewer(UUID candidate) { return viewer.equals(candidate); }
   boolean matches(T current) { return snapshot == current; }
   boolean refreshPending() { return refreshPending; }
   boolean beginRefresh() {
      if (refreshPending) return false;
      refreshPending = true;
      return true;
   }
}
