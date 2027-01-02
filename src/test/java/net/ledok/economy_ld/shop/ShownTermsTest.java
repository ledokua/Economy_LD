package net.ledok.economy_ld.shop;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A shop click only trades at the terms the player's screen shows. */
class ShownTermsTest {
    private static final UUID ID = UUID.randomUUID();
    private final ShownTerms terms = new ShownTerms();

    private static ShopListing listing(UUID id, Long buy, Long sell, int perOp, Long stock) {
        return new ShopListing(id, UUID.randomUUID(), null, buy, sell, perOp, null, stock, null);
    }

    @Test
    void theShownTermsTradeAtOnceWhateverTheStock() {
        terms.shown(List.of(listing(ID, 10L, 5L, 1, 64L)), 0);
        assertTrue(terms.current(listing(ID, 10L, 5L, 1, 3L), 0));
    }

    @Test
    void aPriceTheScreenDoesNotShowIsRefused() {
        terms.shown(List.of(listing(ID, 10L, 5L, 1, 64L)), 0);
        assertFalse(terms.current(listing(ID, 1_000L, 5L, 1, 64L), 60_000));
        assertFalse(terms.current(listing(ID, 10L, 1L, 1, 64L), 60_000));
        assertFalse(terms.current(listing(ID, 10L, null, 1, 64L), 60_000));
    }

    @Test
    void fewerItemsPerOperationIsRefused() {
        terms.shown(List.of(listing(ID, 10L, null, 64, 64L)), 0);
        assertFalse(terms.current(listing(ID, 10L, null, 1, 64L), 60_000));
    }

    @Test
    void aListingNeverShownIsRefused() {
        terms.shown(List.of(), 0);
        assertFalse(terms.current(listing(ID, 10L, null, 1, 64L), 60_000));
    }

    @Test
    void aClickRightAfterTheTermsChangedOnScreenIsRefusedThenAllowed() {
        terms.shown(List.of(listing(ID, 10L, null, 1, 64L)), 0);
        ShopListing raised = listing(ID, 1_000L, null, 1, 64L);
        terms.shown(List.of(raised), 5_000);
        assertFalse(terms.current(raised, 5_000 + ShownTerms.SETTLE_MILLIS - 1));
        assertTrue(terms.current(raised, 5_000 + ShownTerms.SETTLE_MILLIS));
    }

    @Test
    void anotherListingsChangeDoesNotHoldThisOneUp() {
        UUID other = UUID.randomUUID();
        ShopListing mine = listing(ID, 10L, null, 1, 64L);
        terms.shown(List.of(mine, listing(other, 5L, null, 1, 1L)), 0);
        terms.shown(List.of(mine, listing(other, 6L, null, 1, 1L)), 5_000);
        assertTrue(terms.current(mine, 5_000));
    }
}
