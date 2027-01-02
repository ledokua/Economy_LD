package net.ledok.economy_ld.api;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A listener of another mod that fails neither stops the server nor the listeners after it. */
class EconomyEventsTest {
    private final UUID player = UUID.randomUUID();
    private final List<UUID> heard = new ArrayList<>();

    @AfterEach
    void clear() {
        EconomyEvents.MAIL_CHANGED.clear();
        EconomyEvents.COINS_MOVED.clear();
        EconomyEvents.PURCHASE.clear();
    }

    @Test
    void aFailingMailListenerIsSkipped() {
        EconomyEvents.MAIL_CHANGED.add(p -> { throw new IllegalStateException("other mod"); });
        EconomyEvents.MAIL_CHANGED.add(heard::add);
        EconomyEvents.fireMailChanged(player);
        assertEquals(List.of(player), heard);
    }

    @Test
    void aFailingCoinsListenerIsSkipped() {
        EconomyEvents.COINS_MOVED.add(p -> { throw new NoSuchMethodError("other mod, built for another version"); });
        EconomyEvents.COINS_MOVED.add(heard::add);
        EconomyEvents.fireCoinsMoved(player);
        assertEquals(List.of(player), heard);
    }

    @Test
    void aFailingPurchaseListenerIsSkipped() {
        EconomyEvents.PURCHASE.add((p, shop, admin, item, count, price) -> { throw new IllegalStateException("other mod"); });
        EconomyEvents.PURCHASE.add((p, shop, admin, item, count, price) -> heard.add(shop));
        EconomyEvents.firePurchase(null, player, false, null, 1, 1);
        assertEquals(List.of(player), heard);
    }
}
