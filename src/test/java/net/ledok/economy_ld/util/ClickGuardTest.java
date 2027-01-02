package net.ledok.economy_ld.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A mouse press the overlay took must not reach the screen as a lone release: vanilla drops the carried stack then. */
class ClickGuardTest {
    private final ClickGuard guard = new ClickGuard();

    @Test
    void theReleaseOfASwallowedPressIsSwallowedOnce() {
        assertFalse(guard.press(0, true));
        assertFalse(guard.release(0));
        assertTrue(guard.release(0));
    }

    @Test
    void anOrdinaryClickPasses() {
        assertTrue(guard.press(0, false));
        assertTrue(guard.release(0));
    }

    @Test
    void buttonsAreTrackedApart() {
        guard.press(0, true);
        assertTrue(guard.press(1, false));
        assertTrue(guard.release(1));
        assertFalse(guard.release(0));
    }

    @Test
    void aNewPressForgetsAReleaseThatNeverCame() {
        guard.press(0, true);
        guard.press(0, false);
        assertTrue(guard.release(0));
    }
}
