package net.ledok.economy_ld.shop;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The terms (prices and items per operation) of a shop's listings as one player's open shop screen shows them. Buy and
 * sell packets carry no price, so the server remembers what it last sent and trades only at that: a price the owner
 * changed while the shop was open is never charged unseen. Server thread only.
 */
public final class ShownTerms {
    /** A click this soon after changed terms arrived was most likely made on the old ones. */
    public static final long SETTLE_MILLIS = 1_000;

    private record Terms(Long priceBuy, Long priceSell, int perOp, long validFrom) {
        boolean sameAs(ShopListing listing) {
            return Objects.equals(priceBuy, listing.priceBuy()) && Objects.equals(priceSell, listing.priceSell())
                    && perOp == listing.perOp();
        }
    }

    private final Map<UUID, Terms> byListing = new HashMap<>();

    /** The player was just sent these listings. */
    public void shown(List<ShopListing> listings, long nowMillis) {
        Map<UUID, Terms> before = new HashMap<>(byListing);
        byListing.clear();
        for (ShopListing listing : listings) {
            Terms old = before.get(listing.id());
            byListing.put(listing.id(), old != null && old.sameAs(listing) ? old
                    : new Terms(listing.priceBuy(), listing.priceSell(), listing.perOp(),
                            old == null ? nowMillis : nowMillis + SETTLE_MILLIS));
        }
    }

    /** Whether the player sees these terms, and has for long enough to have clicked on them. */
    public boolean current(ShopListing fresh, long nowMillis) {
        Terms seen = byListing.get(fresh.id());
        return seen != null && seen.sameAs(fresh) && nowMillis >= seen.validFrom();
    }
}
