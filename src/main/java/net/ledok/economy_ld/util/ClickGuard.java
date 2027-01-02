package net.ledok.economy_ld.util;

import java.util.HashSet;
import java.util.Set;

/**
 * Pairs mouse presses an overlay took with their releases. Vanilla's container screen drops the carried stack on a
 * release outside the inventory, so a press the overlay keeps from the screen must take its release along.
 */
public final class ClickGuard {
    private final Set<Integer> swallowed = new HashSet<>();

    /** @return whether the screen may have this press */
    public boolean press(int button, boolean taken) {
        if (taken) {
            swallowed.add(button);
        } else {
            swallowed.remove(button);
        }
        return !taken;
    }

    /** @return whether the screen may have this release */
    public boolean release(int button) {
        return !swallowed.remove(button);
    }
}
