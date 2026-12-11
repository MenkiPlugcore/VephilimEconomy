package id.vephilim.economy.transaction;

import java.time.Instant;
import java.util.*;

/** Owner-thread-only bounded, ephemeral receipt cache and notification queue. */
public final class ReceiptFeed {
    static final int QUEUE_LIMIT=256, CACHE_LIMIT=1024;
    private final Thread owner=Thread.currentThread();
    private final ArrayDeque<CommittedReceipt> pending=new ArrayDeque<>();
    private final LinkedHashMap<UUID,CommittedReceipt> known=new LinkedHashMap<>();
    private boolean closed;
    private long accepted, dropped, missed;

    private void checkThread() {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("Receipt feed requires owner thread");
    }

    public boolean offer(CommittedReceipt receipt, Instant now) {
        checkThread();
        if (closed) return false;
        Objects.requireNonNull(receipt); Objects.requireNonNull(now);
        if (!receipt.fresh(now) || known.containsKey(receipt.transaction()) || pending.size()>=QUEUE_LIMIT) {
            dropped++; return false;
        }
        if (known.size()>=CACHE_LIMIT) known.remove(known.keySet().iterator().next());
        known.put(receipt.transaction(),receipt);
        pending.addLast(receipt); accepted++; return true;
    }

    public CommittedReceipt poll(Instant now) {
        checkThread();
        if (closed) return null;
        while (!pending.isEmpty()) {
            var next=pending.removeFirst();
            if (next.fresh(now) && known.get(next.transaction())==next) return next;
            missed++;
        }
        return null;
    }

    public void deliveryMiss() { checkThread(); missed++; }

    public Map<String,String> query(Map<String,String> request, Instant now) {
        checkThread();
        if (closed) return Map.of("state","UNAVAILABLE");
        if (request.equals(Map.of("operation","status"))) return Map.of(
            "state","READY","topic","vephilim.economy.committed","major","1",
            "queue",Integer.toString(pending.size()),"accepted",Long.toString(accepted),
            "dropped",Long.toString(dropped),"delivery-missed",Long.toString(missed),
            "ttl-seconds","30","delivery","BEST_EFFORT");
        if (!request.keySet().equals(Set.of("operation","transaction")) || !"receipt".equals(request.get("operation")))
            return Map.of("state","INVALID_REQUEST");
        try {
            UUID id=UUID.fromString(request.get("transaction"));
            if (!id.toString().equals(request.get("transaction"))) return Map.of("state","INVALID_REQUEST");
            var receipt=known.get(id);
            if (receipt==null || !receipt.fresh(now)) return Map.of("state","NOT_FOUND");
            var data=new HashMap<>(receipt.payload()); data.put("state","COMMITTED");
            return Map.copyOf(data);
        } catch (IllegalArgumentException | NullPointerException invalid) { return Map.of("state","INVALID_REQUEST"); }
    }

    public void close() {
        checkThread(); closed=true; pending.clear(); known.clear();
    }
}
