package id.vephilim.economy.transaction;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ReceiptFeedSelfTest {
    private static final Instant NOW=Instant.parse("2026-12-12T00:00:00Z");
    private static int checks;
    private static void check(boolean condition) { if(!condition) throw new AssertionError("receipt test "+checks); checks++; }
    private static CommittedReceipt receipt(String type, Instant when) {
        return new CommittedReceipt(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"market","iron","IRON_INGOT",type,
            2,45,90,20,type.equals("BUY")?18:22,when,"Essentials","Essentials Economy");
    }
    private static Map<String,String> request(UUID id) { return Map.of("operation","receipt","transaction",id.toString()); }
    public static void main(String[] args) throws Exception {
        var feed=new ReceiptFeed(); var buy=receipt("BUY",NOW); var sell=receipt("SELL",NOW);
        check(feed.offer(buy,NOW)); check(feed.offer(sell,NOW)); check(!feed.offer(buy,NOW));
        check(feed.poll(NOW)==buy); check(feed.poll(NOW)==sell); check(feed.poll(NOW)==null);
        var data=feed.query(request(buy.transaction()),NOW);
        check("COMMITTED".equals(data.get("state"))); check("90.0".equals(data.get("total")));
        check(buy.payload().entrySet().stream().allMatch(e->e.getValue().equals(data.get(e.getKey()))));
        check("SELL".equals(feed.query(request(sell.transaction()),NOW).get("type")));
        check("NOT_FOUND".equals(feed.query(request(UUID.randomUUID()),NOW).get("state")));
        check("NOT_FOUND".equals(feed.query(request(buy.transaction()),NOW.plusSeconds(30)).get("state")));
        check("NOT_FOUND".equals(feed.query(request(buy.transaction()),NOW.minusSeconds(1)).get("state")));
        check("INVALID_REQUEST".equals(feed.query(Map.of("operation","withdraw"),NOW).get("state")));
        check("INVALID_REQUEST".equals(feed.query(Map.of("operation","receipt","transaction","1-1-1-1-1"),NOW).get("state")));
        check(!feed.offer(receipt("BUY",NOW.minusSeconds(31)),NOW));
        check(!feed.offer(receipt("BUY",NOW.plusSeconds(1)),NOW));
        try { new CommittedReceipt(buy.transaction(),buy.player(),buy.world(),"market","iron","IRON_INGOT","BUY",2,45,100,20,18,NOW,"Vault","provider"); throw new AssertionError(); } catch(IllegalArgumentException expected) { checks++; }
        try { new CommittedReceipt(buy.transaction(),buy.player(),buy.world(),"market","iron","IRON_INGOT","BUY",2,45,90,20,22,NOW,"Vault","provider"); throw new AssertionError(); } catch(IllegalArgumentException expected) { checks++; }
        try { data.put("total","0"); throw new AssertionError(); } catch(UnsupportedOperationException expected) { checks++; }
        var bounded=new ReceiptFeed();
        for(int i=0;i<ReceiptFeed.QUEUE_LIMIT;i++) if(!bounded.offer(receipt("BUY",NOW),NOW)) throw new AssertionError();
        check(!bounded.offer(receipt("BUY",NOW),NOW));
        check("256".equals(bounded.query(Map.of("operation","status"),NOW).get("queue")));
        check(bounded.poll(NOW.plusSeconds(30))==null);
        check("256".equals(bounded.query(Map.of("operation","status"),NOW).get("delivery-missed")));
        var cache=new ReceiptFeed(); var first=receipt("BUY",NOW); cache.offer(first,NOW); cache.poll(NOW);
        for(int i=1;i<ReceiptFeed.CACHE_LIMIT;i++) { if(!cache.offer(receipt("SELL",NOW),NOW)) throw new AssertionError(); cache.poll(NOW); }
        check(!cache.offer(receipt("SELL",NOW),NOW));
        check("COMMITTED".equals(cache.query(request(first.transaction()),NOW).get("state")));
        check(!cache.offer(first,NOW));
        var afterExpiry=receipt("SELL",NOW.plusSeconds(30));
        check(cache.offer(afterExpiry,NOW.plusSeconds(30)));
        check("NOT_FOUND".equals(cache.query(request(first.transaction()),NOW.plusSeconds(30)).get("state")));
        check(cache.poll(NOW.plusSeconds(30))==afterExpiry);
        var revoked=new ReceiptFeed(); var pending=receipt("BUY",NOW);
        check(revoked.offer(pending,NOW)); revoked.invalidate();
        check("NOT_FOUND".equals(revoked.query(request(pending.transaction()),NOW).get("state")));
        check(revoked.poll(NOW)==null);
        check("1".equals(revoked.query(Map.of("operation","status"),NOW).get("delivery-missed")));
        var next=receipt("BUY",NOW); check(revoked.offer(next,NOW)); check(revoked.poll(NOW)==next);
        var wrongThread=new AtomicBoolean(); Thread worker=new Thread(()->{try{feed.poll(NOW);}catch(IllegalStateException expected){wrongThread.set(true);}});
        worker.start(); worker.join(); check(wrongThread.get());
        feed.close(); check(!feed.offer(receipt("BUY",NOW),NOW)); check(feed.poll(NOW)==null);
        check("UNAVAILABLE".equals(feed.query(request(buy.transaction()),NOW).get("state")));
        System.out.println("TRANSACTION_API_SELF_TEST_PASS ("+checks+" checks; pure receipt contract, not Paper runtime)");
    }
}
