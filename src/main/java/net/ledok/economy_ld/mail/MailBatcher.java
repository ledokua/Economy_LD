package net.ledok.economy_ld.mail;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Turns item-by-item deliveries ({@code EconomyManager.deliverItem} / {@code deliverCurrency},
 * which other mods call once per stack) into mail: everything a player gets in one server tick for
 * one topic ({@link MailReasons#topic}) — a dungeon run's loot and coins — becomes one mail, sent
 * at the end of the tick.
 */
public final class MailBatcher {

    private record Key(UUID player, String topic) {
    }

    private static final class Pending {
        final String reason;
        final List<MailAttachment> items = new ArrayList<>();
        long coins;

        Pending(String reason) {
            this.reason = reason;
        }
    }

    private static final Map<Key, Pending> PENDING = new LinkedHashMap<>();
    /** The main inventory: a mail never carries more stacks than this, so it can always be claimed. */
    private static final int CLAIMABLE_SLOTS = 36;

    private MailBatcher() {
    }

    public static synchronized void add(UUID player, String reason, @Nullable ItemStack stack, int quantity, long coins) {
        if (player == null) {
            return;
        }
        String safeReason = reason == null || reason.isBlank() ? "EXTERNAL_DELIVERY" : reason;
        Pending pending = PENDING.computeIfAbsent(new Key(player, MailReasons.topic(safeReason) + "|"
                + (safeReason.startsWith("PLAYER_PAYMENT") ? safeReason : "")), k -> new Pending(safeReason));
        if (stack != null && !stack.isEmpty() && quantity > 0) {
            pending.items.add(new MailAttachment(stack, quantity));
        }
        pending.coins = Math.min(net.ledok.economy_ld.db.EconomyDatabase.MAX_BALANCE,
                pending.coins + Math.max(0L, Math.min(coins, net.ledok.economy_ld.db.EconomyDatabase.MAX_BALANCE)));
    }

    /** End of every server tick (and when the server stops): sends what was collected. */
    public static void flush() {
        Map<Key, Pending> batch;
        synchronized (MailBatcher.class) {
            if (PENDING.isEmpty()) {
                return;
            }
            batch = new LinkedHashMap<>(PENDING);
            PENDING.clear();
        }
        batch.forEach((key, pending) -> {
            if (pending.items.isEmpty() && pending.coins <= 0L) {
                return;
            }
            // Claiming is all or nothing against the inventory, so one mail never needs more slots
            // than an empty inventory has; a big delivery becomes several mails.
            List<List<MailAttachment>> parts = splitForInventory(pending.items, CLAIMABLE_SLOTS);
            for (int i = 0; i < parts.size(); i++) {
                send(key.player(), pending.reason, parts.get(i), i == 0 ? pending.coins : 0L);
            }
        });
    }

    /** Sends one automatic mail right away, bypassing the batch; the future fails when it was not stored. */
    public static CompletableFuture<Long> send(UUID player, String reason, List<MailAttachment> items, long coins) {
        MailDraft draft = MailDraft.builder(MailReasons.kind(reason), MailReasons.content(reason))
                .sender(MailReasons.sender(reason), null)
                .items(items)
                .coins(coins)
                .to(player)
                .build();
        CompletableFuture<Long> sent = EconomyMail.send(draft);
        sent.exceptionally(error -> {
            EconomyLdMod.LOGGER.error("Lost a mail for {} ({}): {} items, {} coins", player, reason,
                    items.size(), coins, error);
            return -1L;
        });
        return sent;
    }

    /**
     * Splits attachments into groups that each fit in {@code slots} empty slots, cutting an attachment
     * larger than that across groups. Always returns at least one (possibly empty) group.
     */
    static List<List<MailAttachment>> splitForInventory(List<MailAttachment> items, int slots) {
        List<List<MailAttachment>> parts = new ArrayList<>();
        List<MailAttachment> current = new ArrayList<>();
        int used = 0;
        for (MailAttachment item : items) {
            int max = Math.max(1, item.stack().getMaxStackSize());
            long remaining = item.count();
            while (remaining > 0) {
                if (used == slots) {
                    parts.add(current);
                    current = new ArrayList<>();
                    used = 0;
                }
                long stacks = Math.min((remaining + max - 1) / max, slots - used);
                long count = Math.min(remaining, stacks * max);
                current.add(new MailAttachment(item.stack(), (int) count));
                used += (int) stacks;
                remaining -= count;
            }
        }
        parts.add(current);
        return parts;
    }
}
