package net.ledok.economy_ld.auction;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The market packet stays under the size that would disconnect everyone looking at it. */
class MarketSizeTest {
    @Test
    void everythingThatFitsIsSentInOrder() {
        assertEquals(List.of(3, 1, 2), MarketSize.fitting(List.of(3, 1, 2), i -> i, 6));
    }

    @Test
    void theBiggestAreLeftOutFirstAndTheOrderStays() {
        assertEquals(List.of(3, 1, 2), MarketSize.fitting(List.of(3, 90, 1, 80, 2), i -> i, 10));
    }

    @Test
    void noMoreIsLeftOutThanNeeded() {
        assertEquals(List.of(3, 80, 2), MarketSize.fitting(List.of(3, 90, 80, 2), i -> i, 100));
    }

    @Test
    void hugeSizesDoNotOverflow() {
        assertTrue(MarketSize.fitting(List.of(Integer.MAX_VALUE, Integer.MAX_VALUE), i -> i, 10).isEmpty());
    }
}
