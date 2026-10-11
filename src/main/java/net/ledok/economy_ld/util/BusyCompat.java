package net.ledok.economy_ld.util;

import net.fabricmc.loader.api.FabricLoader;

import java.util.UUID;

/**
 * Optional BusyLib integration: it tells us whether a player is busy with a combat activity
 * (a duel, a dungeon, a raid, a mob arena) so the auction house can refuse to act mid-fight.
 *
 * <p>BusyLib is a soft dependency. Every BusyLib type lives inside {@link Bridge}, which is only
 * loaded the first time we actually call into it, so nothing here resolves a missing class when
 * the mod is absent.
 */
public final class BusyCompat {

    private static final boolean AVAILABLE = FabricLoader.getInstance().isModLoaded("busylib");

    private BusyCompat() {
    }

    /** True when BusyLib is installed. */
    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /**
     * Whether the player is currently busy with a combat activity. Always false without BusyLib,
     * so the guarded actions simply stay open.
     */
    public static boolean inCombatActivity(UUID playerUuid) {
        return AVAILABLE && Bridge.inCombatActivity(playerUuid);
    }

    private static final class Bridge {
        private Bridge() {
        }

        static boolean inCombatActivity(UUID playerUuid) {
            for (String reason : net.ledok.busylib.BusyState.getReasons(playerUuid)) {
                if (net.ledok.busylib.BusyReasons.isCombatReason(reason)) {
                    return true;
                }
            }
            return false;
        }
    }
}
