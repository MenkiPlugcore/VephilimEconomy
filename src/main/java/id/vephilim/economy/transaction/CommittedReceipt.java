package id.vephilim.economy.transaction;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Immutable receipt; no mutable platform objects cross the API. */
public record CommittedReceipt(UUID transaction, UUID player, UUID world, String shop, String listing,
        String material, String type, int amount, double unitPrice, double total, int stockBefore,
        int stockAfter, Instant committedAt, String providerPlugin, String providerName) {
    public CommittedReceipt {
        Objects.requireNonNull(transaction); Objects.requireNonNull(player); Objects.requireNonNull(world);
        Objects.requireNonNull(committedAt);
        for (String value : new String[]{shop, listing, material, providerPlugin, providerName})
            if (value == null || value.isBlank() || value.length() > 128 || value.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Invalid receipt text");
        if (!"BUY".equals(type) && !"SELL".equals(type)) throw new IllegalArgumentException("Invalid transaction type");
        if (amount < 1 || amount > 2304 || stockBefore < 0 || stockAfter < 0
            || ("BUY".equals(type) ? (long)stockBefore-stockAfter : (long)stockAfter-stockBefore) != amount)
            throw new IllegalArgumentException("Invalid stock movement");
        if (!Double.isFinite(unitPrice) || unitPrice <= 0 || !Double.isFinite(total) || total <= 0
            || !Double.isFinite(unitPrice*amount) || Double.compare(unitPrice*amount,total)!=0)
            throw new IllegalArgumentException("Invalid transaction amount");
    }

    public Map<String,String> payload() {
        return Map.ofEntries(
            Map.entry("transaction",transaction.toString()),Map.entry("player",player.toString()),
            Map.entry("world",world.toString()),Map.entry("shop",shop),Map.entry("listing",listing),
            Map.entry("material",material),Map.entry("type",type),Map.entry("amount",Integer.toString(amount)),
            Map.entry("unit-price",Double.toString(unitPrice)),Map.entry("total",Double.toString(total)),
            Map.entry("stock-before",Integer.toString(stockBefore)),Map.entry("stock-after",Integer.toString(stockAfter)),
            Map.entry("committed-at",committedAt.toString()),Map.entry("provider-plugin",providerPlugin),
            Map.entry("provider-name",providerName));
    }

    boolean fresh(Instant now) {
        return !committedAt.isAfter(now) && committedAt.isAfter(now.minusSeconds(30));
    }
}
