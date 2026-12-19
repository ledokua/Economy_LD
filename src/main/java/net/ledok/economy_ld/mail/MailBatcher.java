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
        /** One per entry of {@link #items}: completes when the mail(s) holding that item are stored. */
        final List<CompletableFuture<Void>> itemWaiters = new ArrayList<>();
        /** The coin deliveries; the coins ride in the first mail. */
        final List<CompletableFuture<Void>> coinWaiters = new ArrayList<>();
        long coins;

        Pending(String reason) {
            this.reason = reason;
        }

        void failAll(Throwable error) {
            itemWaiters.forEach(waiter -> waiter.completeExceptionally(error));
            coinWaiters.forEach(waiter -> waiter.completeExceptionally(error));
        }
    }

    private static final Map<Key, Pending> PENDING = new LinkedHashMap<>();
    /** The main inventory: a mail never carries more stacks than this, so it can always be claimed. */
    private static final int CLAIMABLE_SLOTS = 36;

    private MailBatcher() {
    }

    /**
     * Queues a delivery for this tick's mail. The future completes once the mail holding it is stored, and
     * fails when that insert fails (or the server stops before it is sent), so callers can fall back.
     * Completes at once when there is nothing to deliver.
     */
    public static synchronized CompletableFuture<Void> add(UUID player, String reason, @Nullable ItemStack stack,
                                                           int quantity, long coins) {
        boolean hasItem = stack != null && !stack.isEmpty() && quantity > 0;
        boolean hasCoins = coins > 0L;
        if (!hasItem && !hasCoins) {
            return CompletableFuture.completedFuture(null);
        }
        if (player == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("A delivery needs a player"));
        }
        String safeReason = reason == null || reason.isBlank() ? "EXTERNAL_DELIVERY" : reason;
        Pending pending = PENDING.computeIfAbsent(new Key(player, MailReasons.topic(safeReason) + "|"
                + (safeReason.startsWith("PLAYER_PAYMENT") ? safeReason : "")), k -> new Pending(safeReason));
        CompletableFuture<Void> waiter = new CompletableFuture<>();
        if (hasItem) {
            pending.items.add(new MailAttachment(stack, quantity));
            pending.itemWaiters.add(waiter);
        } else {
            pending.coinWaiters.add(waiter);
        }
        if (hasCoins) {
            pending.coins = Math.min(net.ledok.economy_ld.db.EconomyDatabase.MAX_BALANCE,
                    pending.coins + Math.min(coins, net.ledok.economy_ld.db.EconomyDatabase.MAX_BALANCE));
            if (hasItem) {
                // Coins and an item in one call: the waiter (already tracking the item) also needs the first mail.
                pending.coinWaiters.add(waiter);
            }
        }
        return waiter;
    }

    /** Whether deliveries are waiting for the next {@link #flush}. */
    public static synchronized boolean hasPending() {
        return !PENDING.isEmpty();
    }

    /**
     * Fails every delivery still waiting (the database is closing and they can't be sent any more), logging
     * each, so their callers' fallbacks run.
     */
    public static void failPending(String why) {
        Map<Key, Pending> batch;
        synchronized (MailBatcher.class) {
            if (PENDING.isEmpty()) {
                return;
            }
            batch = new LinkedHashMap<>(PENDING);
            PENDING.clear();
        }
        IllegalStateException error = new IllegalStateException(why);
        batch.forEach((key, pending) -> {
            EconomyLdMod.LOGGER.error("Lost a mail for {} ({}): {} items, {} coins: {}", key.player(), pending.reason,
                    pending.items.size(), pending.coins, why);
            pending.failAll(error);
        });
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
                pending.coinWaiters.forEach(waiter -> waiter.complete(null));
                return;
            }
            // Claiming is all or nothing against the inventory, so one mail never needs more slots
            // than an empty inventory has; a big delivery becomes several mails.
            int[] firstPart = new int[pending.items.size()];
            int[] lastPart = new int[pending.items.size()];
            List<List<MailAttachment>> parts = splitForInventory(pending.items, CLAIMABLE_SLOTS, firstPart, lastPart);
            List<CompletableFuture<Long>> sent = new ArrayList<>(parts.size());
            for (int i = 0; i < parts.size(); i++) {
                CompletableFuture<Long> part;
                try {
                    part = send(key.player(), pending.reason, parts.get(i), i == 0 ? pending.coins : 0L);
                } catch (RuntimeException e) {
                    // The database closed under us: nothing was stored.
                    EconomyLdMod.LOGGER.error("Lost a mail for {} ({}): {} items", key.player(), pending.reason,
                            parts.get(i).size(), e);
                    part = CompletableFuture.failedFuture(e);
                }
                sent.add(part.thenApply(id -> {
                    if (id == null || id < 0L) {
                        throw new IllegalStateException("The mail reached nobody");
                    }
                    return id;
                }));
            }
            // Each delivery waits for the mails its items landed in, and coins for the first mail.
            Map<CompletableFuture<Void>, java.util.Set<Integer>> needs = new java.util.IdentityHashMap<>();
            for (int i = 0; i < pending.itemWaiters.size(); i++) {
                java.util.Set<Integer> set = needs.computeIfAbsent(pending.itemWaiters.get(i), w -> new java.util.HashSet<>());
                for (int p = firstPart[i]; p <= lastPart[i]; p++) {
                    set.add(p);
                }
            }
            for (CompletableFuture<Void> waiter : pending.coinWaiters) {
                needs.computeIfAbsent(waiter, w -> new java.util.HashSet<>()).add(0);
            }
            needs.forEach((waiter, partIndexes) -> CompletableFuture
                    .allOf(partIndexes.stream().map(sent::get).toArray(CompletableFuture[]::new))
                    .whenComplete((ignored, error) -> {
                        if (error != null) {
                            waiter.completeExceptionally(error);
                        } else {
                            waiter.complete(null);
                        }
                    }));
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
        return splitForInventory(items, slots, null, null);
    }

    /**
     * {@link #splitForInventory(List, int)}, also recording for item {@code i} the first and last group it
     * landed in ({@code firstPart[i]..lastPart[i]}) when the arrays are given.
     */
    static List<List<MailAttachment>> splitForInventory(List<MailAttachment> items, int slots,
                                                        @Nullable int[] firstPart, @Nullable int[] lastPart) {
        List<List<MailAttachment>> parts = new ArrayList<>();
        List<MailAttachment> current = new ArrayList<>();
        int used = 0;
        for (int index = 0; index < items.size(); index++) {
            MailAttachment item = items.get(index);
            int max = Math.max(1, item.stack().getMaxStackSize());
            long remaining = item.count();
            if (firstPart != null) {
                // An item that starts exactly at a full group goes to the next one (see the loop below).
                firstPart[index] = used == slots && remaining > 0 ? parts.size() + 1 : parts.size();
                lastPart[index] = firstPart[index];
            }
            while (remaining > 0) {
                if (used == slots) {
                    parts.add(current);
                    current = new ArrayList<>();
                    used = 0;
                }
                if (lastPart != null) {
                    lastPart[index] = parts.size();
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
