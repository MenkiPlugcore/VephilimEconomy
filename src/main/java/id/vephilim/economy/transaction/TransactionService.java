package id.vephilim.economy.transaction;

import id.vephilim.economy.audit.AuditEntry;
import id.vephilim.economy.audit.AuditService;
import id.vephilim.economy.discount.PlayerDiscountService;
import id.vephilim.economy.economy.EconomyBridge;
import id.vephilim.economy.pricing.DynamicPricingService;
import id.vephilim.economy.shop.Shop;
import id.vephilim.economy.shop.ShopListing;
import id.vephilim.economy.storage.StockRepository;
import id.vephilim.economy.util.InventoryUtil;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public final class TransactionService {
   private static final double PRICE_EPSILON = 1.0E-6;
   private final EconomyBridge economy;
   private final StockRepository stocks;
   private final AuditService audit;
   private final Logger logger;
   private final RuntimeSafetyState safetyState;
   private final PendingTransactionJournal journal;
   private final DynamicPricingService pricing;
   private final Runnable safetyStopCallback;
   private final long cooldownMillis;
   private final int maxAmount;
   private final boolean auditRejected;
   private final boolean auditBusyRejected;
   private final String providerPlugin, providerName;
   private final java.util.function.Consumer<CommittedReceipt> receiptSink;
   private final Map<String, ReentrantLock> listingLocks = new ConcurrentHashMap<>();
   private final Map<UUID, Long> lastTransaction = new ConcurrentHashMap<>();
   private final Set<UUID> inFlightPlayers = ConcurrentHashMap.newKeySet();

   public TransactionService(
      EconomyBridge economy,
      StockRepository stocks,
      AuditService audit,
      Logger logger,
      RuntimeSafetyState safetyState,
      PendingTransactionJournal journal,
      DynamicPricingService pricing,
      Runnable safetyStopCallback,
      long cooldownMillis,
      int maxAmount,
      boolean auditRejected,
      boolean auditBusyRejected,
      String providerPlugin,
      String providerName,
      java.util.function.Consumer<CommittedReceipt> receiptSink
   ) {
      this.economy = economy;
      this.stocks = stocks;
      this.audit = audit;
      this.logger = logger;
      this.safetyState = safetyState;
      this.journal = journal;
      this.pricing = pricing;
      this.safetyStopCallback = safetyStopCallback == null ? () -> {} : safetyStopCallback;
      this.cooldownMillis = Math.max(0L, cooldownMillis);
      this.maxAmount = Math.max(1, Math.min(2304, maxAmount));
      this.auditRejected = auditRejected;
      this.auditBusyRejected = auditBusyRejected;
      this.providerPlugin = providerPlugin;
      this.providerName = providerName;
      this.receiptSink = java.util.Objects.requireNonNull(receiptSink);
   }

   public TransactionResult execute(Player player, Shop shop, ShopListing listing, TransactionType type, int amount) {
      return this.execute(player, shop, listing, type, amount, Double.NaN);
   }

   public TransactionResult execute(Player player, Shop shop, ShopListing listing, TransactionType type, int amount, double expectedUnitPrice) {
      UUID transactionId = UUID.randomUUID();
      if (this.safetyState.isStopped()) {
         return this.safetyStopped(transactionId, player, shop, listing, type, amount);
      } else if (!Bukkit.isPrimaryThread()) {
         this.logger
            .severe(
               "Blocked asynchronous economy transaction attempt: tx="
                  + transactionId
                  + ", player="
                  + player.getUniqueId()
                  + ", shop="
                  + shop.id()
                  + ", listing="
                  + listing.id()
            );
         return this.reject(transactionId, player, shop, listing, type, amount, TransactionFailure.NOT_ALLOWED, "asynchronous transaction attempt blocked");
      } else if (amount > 0 && amount <= this.maxAmount) {
         if ((type != TransactionType.BUY || listing.mode().canBuy()) && (type != TransactionType.SELL || listing.mode().canSell())) {
            UUID playerId = player.getUniqueId();
            if (!this.inFlightPlayers.add(playerId)) {
               return this.reject(transactionId, player, shop, listing, type, amount, TransactionFailure.BUSY, "player already has an in-flight transaction");
            } else {
               TransactionResult lockKey;
               try {
                  long now = System.currentTimeMillis();
                  Long previous = this.lastTransaction.get(playerId);
                  if (previous == null || now - previous >= this.cooldownMillis) {
                     this.lastTransaction.put(playerId, now);
                     String lockKeyx = shop.id() + "|" + listing.id();
                     ReentrantLock lock = this.listingLocks.computeIfAbsent(lockKeyx, ignored -> new ReentrantLock());
                     if (!lock.tryLock()) {
                        return this.reject(transactionId, player, shop, listing, type, amount, TransactionFailure.BUSY, "listing transaction lock busy");
                     }

                     try {
                        if (!this.safetyState.isStopped()) {
                           return type == TransactionType.BUY
                              ? this.buy(transactionId, player, shop, listing, amount, expectedUnitPrice)
                              : this.sell(transactionId, player, shop, listing, amount, expectedUnitPrice);
                        }

                        return this.safetyStopped(transactionId, player, shop, listing, type, amount);
                     } finally {
                        lock.unlock();
                     }
                  }

                  lockKey = this.reject(transactionId, player, shop, listing, type, amount, TransactionFailure.BUSY, "player transaction cooldown");
               } finally {
                  this.inFlightPlayers.remove(playerId);
               }

               return lockKey;
            }
         } else {
            return this.reject(transactionId, player, shop, listing, type, amount, TransactionFailure.NOT_ALLOWED, "listing mode does not allow " + type);
         }
      } else {
         return this.reject(
            transactionId, player, shop, listing, type, amount, TransactionFailure.NOT_ALLOWED, "amount outside allowed range 1-" + this.maxAmount
         );
      }
   }

   public void forgetPlayer(UUID playerId) {
      if (playerId != null) {
         this.lastTransaction.remove(playerId);
         this.inFlightPlayers.remove(playerId);
      }
   }

   public void clearState() {
      this.lastTransaction.clear();
      this.inFlightPlayers.clear();
      this.listingLocks.clear();
   }

   public int trackedPlayerCount() {
      return this.lastTransaction.size();
   }

   public int inFlightCount() {
      return this.inFlightPlayers.size();
   }

   private TransactionResult buy(UUID tx, Player player, Shop shop, ShopListing listing, int amount, double expectedUnitPrice) {
      int stockBefore = this.stocks.getStock(shop.id(), listing.id());
      double unitPrice = this.quote(player, shop, listing, stockBefore, TransactionType.BUY);
      if (priceChanged(expectedUnitPrice, unitPrice)) {
         return this.rejectAtPrice(
            tx,
            player,
            shop,
            listing,
            TransactionType.BUY,
            amount,
            TransactionFailure.PRICE_CHANGED,
            "displayed=" + expectedUnitPrice + "; current=" + unitPrice,
            stockBefore,
            unitPrice
         );
      } else if (stockBefore < amount) {
         return this.rejectAtPrice(
            tx,
            player,
            shop,
            listing,
            TransactionType.BUY,
            amount,
            TransactionFailure.INSUFFICIENT_STOCK,
            "requested=" + amount + "; available=" + stockBefore,
            stockBefore,
            unitPrice
         );
      } else if (!InventoryUtil.canFit(player.getInventory(), listing.material(), amount)) {
         return this.rejectAtPrice(
            tx,
            player,
            shop,
            listing,
            TransactionType.BUY,
            amount,
            TransactionFailure.INVENTORY_FULL,
            "insufficient inventory capacity",
            stockBefore,
            unitPrice
         );
      } else {
         double total = safeTotal(unitPrice, amount);
         if (!Double.isFinite(total) || total <= 0.0) {
            return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, "invalid calculated total");
         } else if (!this.economy.has(player, total)) {
            return this.rejectAtPrice(
               tx,
               player,
               shop,
               listing,
               TransactionType.BUY,
               amount,
               TransactionFailure.INSUFFICIENT_MONEY,
               "insufficient player balance",
               stockBefore,
               unitPrice
            );
         } else {
            PendingTransactionJournal.JournalEntry pending;
            try {
               pending = this.journal.begin(tx, player, shop, listing, TransactionType.BUY, amount, unitPrice, total, stockBefore);
            } catch (IOException var23) {
               String detail = "transaction journal prepare failed before mutation: " + var23.getMessage();
               this.tripSafety(tx, detail);
               return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, detail);
            }

            EconomyBridge.OperationResult withdrawal = this.economy.withdraw(player, total);
            if (!withdrawal.success()) {
               String detail = "withdraw failed: " + withdrawal.errorMessage();
               if (!this.cleanupJournal(pending, tx, "withdraw failure cleanup")) {
                  detail = detail + "; journalCleanup=false";
               }

               return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, detail);
            } else {
               try {
                  pending = this.journal.advance(pending, PendingTransactionJournal.Stage.MONEY_WITHDRAWN);
               } catch (IOException var22) {
                  EconomyBridge.OperationResult refund = this.economy.deposit(player, total);
                  String detail = "journal stage MONEY_WITHDRAWN failed: " + var22.getMessage() + "; moneyRollback=" + refund.success();
                  this.tripSafety(tx, detail);
                  return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, detail);
               }

               if (!InventoryUtil.addPlain(player.getInventory(), listing.material(), amount)) {
                  EconomyBridge.OperationResult refund = this.economy.deposit(player, total);
                  if (!refund.success()) {
                     String detail = "CRITICAL: inventory mutation failed and money refund failed: " + refund.errorMessage();
                     this.tripSafety(tx, detail);
                     return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, detail);
                  } else {
                     String detail = "inventory mutation failed; money refunded";
                     if (!this.cleanupJournal(pending, tx, "inventory failure rollback cleanup")) {
                        detail = detail + "; journalCleanup=false";
                     }

                     return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, detail);
                  }
               } else {
                  try {
                     pending = this.journal.advance(pending, PendingTransactionJournal.Stage.ITEM_ADDED);
                  } catch (IOException var25) {
                     boolean itemRollback = InventoryUtil.removePlain(player.getInventory(), listing.material(), amount);
                     boolean moneyRollback = false;
                     String rollbackDetail;
                     if (itemRollback) {
                        EconomyBridge.OperationResult refund = this.economy.deposit(player, total);
                        moneyRollback = refund.success();
                        rollbackDetail = "itemRollback=true; moneyRollback=" + moneyRollback;
                     } else {
                        rollbackDetail = "itemRollback=false; moneyRollback=SKIPPED_TO_AVOID_FREE_ITEM";
                     }

                     String detail = "journal stage ITEM_ADDED failed: " + var25.getMessage() + "; " + rollbackDetail;
                     this.tripSafety(tx, detail);
                     return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, detail);
                  }

                  int stockAfter = stockBefore - amount;

                  try {
                     this.stocks.setStock(shop.id(), listing, stockAfter);
                  } catch (IOException var24) {
                     boolean itemRollback = InventoryUtil.removePlain(player.getInventory(), listing.material(), amount);
                     boolean moneyRollback = false;
                     String rollbackDetail;
                     if (itemRollback) {
                        EconomyBridge.OperationResult refund = this.economy.deposit(player, total);
                        moneyRollback = refund.success();
                        rollbackDetail = moneyRollback
                           ? "itemRollback=true; moneyRollback=true"
                           : "itemRollback=true; moneyRollback=false; refundError=" + refund.errorMessage();
                     } else {
                        rollbackDetail = "itemRollback=false; moneyRollback=SKIPPED_TO_AVOID_FREE_ITEM";
                     }

                     String detail = "stock persistence failed: " + var24.getMessage() + "; " + rollbackDetail;
                     this.tripSafety(tx, detail);
                     return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, detail);
                  }

                  try {
                     pending = this.journal.advance(pending, PendingTransactionJournal.Stage.STOCK_PERSISTED);
                     this.journal.complete(pending);
                  } catch (IOException var21) {
                     String detail = "transaction committed but journal finalization failed: " + var21.getMessage();
                     this.tripSafety(tx, detail);
                     return this.internalFailure(tx, player, shop, listing, TransactionType.BUY, amount, stockBefore, unitPrice, detail);
                  }

                  TransactionResult result = new TransactionResult(tx, true, TransactionFailure.NONE, amount, unitPrice, total, stockBefore, stockAfter);
                  String discountDetail = PlayerDiscountService.currentPercent(player.getUniqueId(), shop.id()) > 0.0
                     ? "personalDiscount=" + PlayerDiscountService.currentPercent(player.getUniqueId(), shop.id()) + "%"
                     : "";
                  String marketDetail = this.pricingDetail(shop, listing, unitPrice);
                  String auditDetail = marketDetail.isBlank()
                     ? discountDetail
                     : (discountDetail.isBlank() ? marketDetail : marketDetail + "; " + discountDetail);
                  this.record(player, shop, listing, TransactionType.BUY, result, "SUCCESS", auditDetail);
                  this.committed(player, shop, listing, TransactionType.BUY, result);
                  return result;
               }
            }
         }
      }
   }

   private TransactionResult sell(UUID tx, Player player, Shop shop, ShopListing listing, int amount, double expectedUnitPrice) {
      int stockBefore = this.stocks.getStock(shop.id(), listing.id());
      double unitPrice = this.quote(player, shop, listing, stockBefore, TransactionType.SELL);
      if (priceChanged(expectedUnitPrice, unitPrice)) {
         return this.rejectAtPrice(
            tx,
            player,
            shop,
            listing,
            TransactionType.SELL,
            amount,
            TransactionFailure.PRICE_CHANGED,
            "displayed=" + expectedUnitPrice + "; current=" + unitPrice,
            stockBefore,
            unitPrice
         );
      } else if ((long)stockBefore + amount > listing.maxStock()) {
         return this.rejectAtPrice(
            tx,
            player,
            shop,
            listing,
            TransactionType.SELL,
            amount,
            TransactionFailure.MAX_STOCK,
            "current=" + stockBefore + "; requested=" + amount + "; max=" + listing.maxStock(),
            stockBefore,
            unitPrice
         );
      } else {
         int owned = InventoryUtil.countPlain(player.getInventory(), listing.material());
         if (owned < amount) {
            return this.rejectAtPrice(
               tx,
               player,
               shop,
               listing,
               TransactionType.SELL,
               amount,
               TransactionFailure.INSUFFICIENT_ITEMS,
               "requested=" + amount + "; owned=" + owned,
               stockBefore,
               unitPrice
            );
         } else {
            double total = safeTotal(unitPrice, amount);
            if (Double.isFinite(total) && !(total <= 0.0)) {
               PendingTransactionJournal.JournalEntry pending;
               try {
                  pending = this.journal.begin(tx, player, shop, listing, TransactionType.SELL, amount, unitPrice, total, stockBefore);
               } catch (IOException var25) {
                  String detail = "transaction journal prepare failed before mutation: " + var25.getMessage();
                  this.tripSafety(tx, detail);
                  return this.internalFailure(tx, player, shop, listing, TransactionType.SELL, amount, stockBefore, unitPrice, detail);
               }

               if (!InventoryUtil.removePlain(player.getInventory(), listing.material(), amount)) {
                  String detail = "item removal failed after pre-validation";
                  if (!this.cleanupJournal(pending, tx, "item removal failure cleanup")) {
                     detail = detail + "; journalCleanup=false";
                  }

                  return this.internalFailure(tx, player, shop, listing, TransactionType.SELL, amount, stockBefore, unitPrice, detail);
               } else {
                  try {
                     pending = this.journal.advance(pending, PendingTransactionJournal.Stage.ITEM_REMOVED);
                  } catch (IOException var24) {
                     boolean restored = InventoryUtil.addPlain(player.getInventory(), listing.material(), amount);
                     String detail = "journal stage ITEM_REMOVED failed: " + var24.getMessage() + "; itemRollback=" + restored;
                     this.tripSafety(tx, detail);
                     return this.internalFailure(tx, player, shop, listing, TransactionType.SELL, amount, stockBefore, unitPrice, detail);
                  }

                  EconomyBridge.OperationResult deposit = this.economy.deposit(player, total);
                  if (!deposit.success()) {
                     boolean restored = InventoryUtil.addPlain(player.getInventory(), listing.material(), amount);
                     String detail = "deposit failed: " + deposit.errorMessage() + "; itemRollback=" + restored;
                     if (!restored) {
                        this.tripSafety(tx, detail);
                     } else if (!this.cleanupJournal(pending, tx, "deposit failure rollback cleanup")) {
                        detail = detail + "; journalCleanup=false";
                     }

                     return this.internalFailure(tx, player, shop, listing, TransactionType.SELL, amount, stockBefore, unitPrice, detail);
                  } else {
                     try {
                        pending = this.journal.advance(pending, PendingTransactionJournal.Stage.MONEY_DEPOSITED);
                     } catch (IOException var27) {
                        EconomyBridge.OperationResult moneyRollbackResult = this.economy.withdraw(player, total);
                        boolean moneyRollback = moneyRollbackResult.success();
                        boolean itemRollback = false;
                        if (moneyRollback) {
                           itemRollback = InventoryUtil.addPlain(player.getInventory(), listing.material(), amount);
                        }

                        String detail = "journal stage MONEY_DEPOSITED failed: "
                           + var27.getMessage()
                           + "; moneyRollback="
                           + moneyRollback
                           + "; itemRollback="
                           + (moneyRollback ? itemRollback : "SKIPPED_TO_AVOID_MONEY_AND_ITEM_DUPLICATION");
                        this.tripSafety(tx, detail);
                        return this.internalFailure(tx, player, shop, listing, TransactionType.SELL, amount, stockBefore, unitPrice, detail);
                     }

                     int stockAfter = stockBefore + amount;

                     try {
                        this.stocks.setStock(shop.id(), listing, stockAfter);
                     } catch (IOException var26) {
                        EconomyBridge.OperationResult moneyRollbackResult = this.economy.withdraw(player, total);
                        boolean moneyRollback = moneyRollbackResult.success();
                        boolean itemRollback = false;
                        String rollbackDetail;
                        if (moneyRollback) {
                           itemRollback = InventoryUtil.addPlain(player.getInventory(), listing.material(), amount);
                           rollbackDetail = "moneyRollback=true; itemRollback=" + itemRollback;
                        } else {
                           rollbackDetail = "moneyRollback=false; itemRollback=SKIPPED_TO_AVOID_MONEY_AND_ITEM_DUPLICATION; withdrawError="
                              + moneyRollbackResult.errorMessage();
                        }

                        String detail = "stock persistence failed: " + var26.getMessage() + "; " + rollbackDetail;
                        this.tripSafety(tx, detail);
                        return this.internalFailure(tx, player, shop, listing, TransactionType.SELL, amount, stockBefore, unitPrice, detail);
                     }

                     try {
                        pending = this.journal.advance(pending, PendingTransactionJournal.Stage.STOCK_PERSISTED);
                        this.journal.complete(pending);
                     } catch (IOException var23) {
                        String detail = "transaction committed but journal finalization failed: " + var23.getMessage();
                        this.tripSafety(tx, detail);
                        return this.internalFailure(tx, player, shop, listing, TransactionType.SELL, amount, stockBefore, unitPrice, detail);
                     }

                     TransactionResult result = new TransactionResult(tx, true, TransactionFailure.NONE, amount, unitPrice, total, stockBefore, stockAfter);
                     this.record(player, shop, listing, TransactionType.SELL, result, "SUCCESS", this.pricingDetail(shop, listing, unitPrice));
                     this.committed(player, shop, listing, TransactionType.SELL, result);
                     return result;
                  }
               }
            } else {
               return this.internalFailure(tx, player, shop, listing, TransactionType.SELL, amount, stockBefore, unitPrice, "invalid calculated total");
            }
         }
      }
   }

   private boolean cleanupJournal(PendingTransactionJournal.JournalEntry entry, UUID tx, String context) {
      try {
         this.journal.complete(entry);
         return true;
      } catch (IOException var5) {
         this.tripSafety(tx, context + " failed: " + var5.getMessage());
         return false;
      }
   }

   private TransactionResult safetyStopped(UUID tx, Player player, Shop shop, ShopListing listing, TransactionType type, int amount) {
      int stock = this.stocks.getStock(shop.id(), listing.id());
      double unitPrice = this.quote(player, shop, listing, stock, type);
      double total = safeTotal(unitPrice, amount);
      if (!Double.isFinite(total) || amount <= 0 || total < 0.0) {
         total = 0.0;
      }

      return new TransactionResult(tx, false, TransactionFailure.SAFETY_STOP, amount, unitPrice, total, stock, stock);
   }

   private TransactionResult reject(
      UUID tx, Player player, Shop shop, ShopListing listing, TransactionType type, int amount, TransactionFailure failure, String detail
   ) {
      int stock = this.stocks.getStock(shop.id(), listing.id());
      double unitPrice = this.quote(player, shop, listing, stock, type);
      return this.rejectAtPrice(tx, player, shop, listing, type, amount, failure, detail, stock, unitPrice);
   }

   private TransactionResult rejectAtPrice(
      UUID tx,
      Player player,
      Shop shop,
      ShopListing listing,
      TransactionType type,
      int amount,
      TransactionFailure failure,
      String detail,
      int stock,
      double unitPrice
   ) {
      double total = safeTotal(unitPrice, amount);
      if (!Double.isFinite(total) || amount <= 0 || total < 0.0) {
         total = 0.0;
      }

      TransactionResult result = new TransactionResult(tx, false, failure, amount, unitPrice, total, stock, stock);
      if (this.auditRejected && (failure != TransactionFailure.BUSY || this.auditBusyRejected)) {
         this.record(player, shop, listing, type, result, "REJECTED", detail);
      }

      return result;
   }

   private TransactionResult internalFailure(
      UUID tx, Player player, Shop shop, ShopListing listing, TransactionType type, int amount, int stockBefore, double unitPrice, String detail
   ) {
      this.logger.severe("Economy transaction " + tx + " failed: " + detail);
      double total = safeTotal(unitPrice, amount);
      if (!Double.isFinite(total) || total < 0.0) {
         total = 0.0;
      }

      TransactionResult result = new TransactionResult(tx, false, TransactionFailure.INTERNAL_ERROR, amount, unitPrice, total, stockBefore, stockBefore);
      this.record(player, shop, listing, type, result, "FAILED", detail);
      return result;
   }

   private double quote(Player player, Shop shop, ShopListing listing, int stock, TransactionType type) {
      double marketPrice;
      if (this.pricing == null) {
         marketPrice = type == TransactionType.BUY ? listing.buyPrice() : listing.sellPrice();
      } else {
         marketPrice = this.pricing.quote(shop, listing, stock, type).effectivePrice();
      }

      return type == TransactionType.BUY && player != null
         ? PlayerDiscountService.applyCurrentBuyDiscount(player.getUniqueId(), shop.id(), marketPrice)
         : marketPrice;
   }

   private String pricingDetail(Shop shop, ShopListing listing, double unitPrice) {
      return this.pricing != null && this.pricing.isDynamic(shop.id(), listing.id()) ? "dynamicPrice=true; unitPrice=" + unitPrice : "";
   }

   private static boolean priceChanged(double expected, double current) {
      return Double.isFinite(expected) && Math.abs(expected - current) > 1.0E-6;
   }

   private void tripSafety(UUID tx, String detail) {
      if (this.safetyState.trip(tx, detail)) {
         this.logger
            .severe(
               "ECONOMY SAFETY STOP ACTIVATED. Semua transaksi baru diblokir sampai admin melakukan recovery eksplisit. tx="
                  + tx
                  + "; persisted="
                  + this.safetyState.persistenceHealthy()
                  + "; "
                  + detail
            );

         try {
            this.safetyStopCallback.run();
         } catch (RuntimeException var4) {
            this.logger.severe("Safety-stop callback gagal: " + var4.getMessage());
         }
      }
   }

   private void record(Player player, Shop shop, ShopListing listing, TransactionType type, TransactionResult result, String status, String detail) {
      this.audit
         .record(
            new AuditEntry(
               Instant.now(),
               result.transactionId(),
               player.getUniqueId(),
               player.getName(),
               shop.id(),
               listing.id(),
               type,
               result.amount(),
               result.unitPrice(),
               result.total(),
               result.stockBefore(),
               result.stockAfter(),
               status,
               detail
            )
         );
   }

   private void committed(Player player, Shop shop, ShopListing listing, TransactionType type, TransactionResult result) {
      // Only reached after stock persistence and journal completion.
      try {
         if (!result.success() || result.failure() != TransactionFailure.NONE) return;
         this.receiptSink.accept(new CommittedReceipt(result.transactionId(), player.getUniqueId(),
             player.getWorld().getUID(), shop.id(), listing.id(), listing.material().name(), type.name(),
             result.amount(), result.unitPrice(), result.total(), result.stockBefore(), result.stockAfter(),
             Instant.now(), this.providerPlugin, this.providerName));
      } catch (RuntimeException | LinkageError failure) {
         this.logger.warning("Post-commit receipt unavailable for " + result.transactionId() + "; shop transaction remains committed");
      }
   }

   private static double safeTotal(double unitPrice, int amount) {
      return unitPrice * amount;
   }
}
