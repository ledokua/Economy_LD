package net.ledok.economy_ld.mail;

import net.ledok.economy_ld.api.EconomyEvents;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Collects whose mail changed (new, read, claimed, deleted, recalled) from the database thread and
 * reports it once per server tick through {@link EconomyEvents#MAIL_CHANGED}, on the server thread
 * — Eden_LD updates the Mail tab and its badge from it.
 */
public final class MailNotifier {

    private static final Set<UUID> CHANGED = ConcurrentHashMap.newKeySet();
    private static volatile boolean everyone;

    private MailNotifier() {
    }

    public static void markChanged(UUID player) {
        CHANGED.add(player);
    }

    /** A mail to all players, or one recalled from them. */
    public static void markAll() {
        everyone = true;
    }

    /** Every server tick. */
    public static void drain(MinecraftServer server) {
        if (everyone) {
            everyone = false;
            CHANGED.clear();
            fire(null);
            return;
        }
        if (CHANGED.isEmpty()) {
            return;
        }
        for (UUID player : Set.copyOf(CHANGED)) {
            CHANGED.remove(player);
            if (server.getPlayerList().getPlayer(player) != null) {
                fire(player);
            }
        }
    }

    private static void fire(@Nullable UUID player) {
        EconomyEvents.fireMailChanged(player);
    }
}
