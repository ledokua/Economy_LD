package net.ledok.economy_ld.mail;

import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.util.InventoryOps;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Mail for other mods — the public API. Eden_LD's Mail tab and Moderation window are built on it;
 * reward mods can send with {@link #send} (or keep calling {@code EconomyManager.deliverItem} /
 * {@code deliverCurrency}, which become mail on their own).
 * <p>
 * Futures complete off the server thread unless a method says otherwise. A {@link Mail}'s
 * {@code senderName} starting with {@code economy_ld.} is a lang key (automatic mail); anything
 * else is shown as written.
 */
public final class EconomyMail {

    public enum ClaimStatus {
        /** Items given and coins paid. */
        CLAIMED,
        /** The items don't fit in the inventory; nothing changed. */
        NO_SPACE,
        /** Already claimed, expired or recalled. */
        GONE,
        /** Nothing left to claim. */
        NOTHING
    }

    /**
     * What a claim did: {@code mails} claimed, {@code items} given ({@code dropped} of them at the
     * player's feet because the inventory changed meanwhile), {@code coins} paid, and for Claim all
     * how many mails with items were left for lack of space ({@code leftOver}).
     */
    public record ClaimResult(ClaimStatus status, int mails, long items, long coins, long dropped, int leftOver) {
        static ClaimResult of(ClaimStatus status) {
            return new ClaimResult(status, 0, 0, 0, 0, 0);
        }
    }

    private EconomyMail() {
    }

    // ---------------------------------------------------------------- limits (config)

    public static int maxItems() {
        return EconomyManager.getInstance().getConfig().mail.maxItems;
    }

    public static int maxExpiryDays() {
        return EconomyManager.getInstance().getConfig().mail.maxExpiryDays;
    }

    public static int systemExpiryDays() {
        return EconomyManager.getInstance().getConfig().mail.systemExpiryDays;
    }

    // ---------------------------------------------------------------- sending and reading

    /** Sends a mail; the new id, or -1 when it reaches nobody. */
    public static CompletableFuture<Long> send(MailDraft draft) {
        return EconomyManager.getInstance().mailDatabase().sendMail(draft);
    }

    /** A player's mail, newest first. */
    public static CompletableFuture<List<Mail>> list(UUID player) {
        return EconomyManager.getInstance().mailDatabase().listMail(player);
    }

    public static CompletableFuture<Integer> unread(UUID player) {
        return EconomyManager.getInstance().mailDatabase().countUnreadMail(player);
    }

    public static CompletableFuture<Void> markRead(UUID player, long mailId) {
        return EconomyManager.getInstance().mailDatabase().markMailRead(player, mailId);
    }

    /** Hides a mail for the player; false while it still holds items or coins. */
    public static CompletableFuture<Boolean> delete(UUID player, long mailId) {
        return EconomyManager.getInstance().mailDatabase().deleteMail(player, mailId);
    }

    /** Hides every read mail that holds nothing any more; how many. */
    public static CompletableFuture<Integer> deleteRead(UUID player) {
        return EconomyManager.getInstance().mailDatabase().deleteReadMail(player);
    }

    /** Removes a mail from everyone (what was claimed stays claimed). */
    public static CompletableFuture<Boolean> recall(long mailId) {
        return EconomyManager.getInstance().mailDatabase().recallMail(mailId);
    }

    /** Staff mail for the log: one sender's, or everyone's. */
    public static CompletableFuture<List<SentMail>> sent(@Nullable UUID sender, int limit) {
        return EconomyManager.getInstance().mailDatabase().listSentMail(sender, limit);
    }

    // ---------------------------------------------------------------- claiming

    /**
     * Claims one mail: refused when its items don't fit the inventory, else marks it claimed and
     * pays its coins (one transaction), then gives the items. Completes on the server thread.
     */
    public static CompletableFuture<ClaimResult> claim(ServerPlayer player, long mailId) {
        CompletableFuture<ClaimResult> result = new CompletableFuture<>();
        list(player.getUUID()).whenComplete((mails, error) -> player.server.execute(() -> {
            if (error != null) {
                result.completeExceptionally(error);
                return;
            }
            Mail mail = mails.stream().filter(m -> m.id() == mailId).findFirst().orElse(null);
            if (mail == null || mail.claimed()) {
                result.complete(ClaimResult.of(ClaimStatus.GONE));
                return;
            }
            if (!mail.hasUnclaimed()) {
                result.complete(ClaimResult.of(ClaimStatus.NOTHING));
                return;
            }
            if (!fits(player, mail.items())) {
                result.complete(ClaimResult.of(ClaimStatus.NO_SPACE));
                return;
            }
            claimChecked(player, List.of(mail), 0, result);
        }));
        return result;
    }

    /**
     * Claims every mail with items or coins, oldest first, as long as the items fit; the rest stay
     * (counted in {@code leftOver}). Completes on the server thread.
     */
    public static CompletableFuture<ClaimResult> claimAll(ServerPlayer player) {
        CompletableFuture<ClaimResult> result = new CompletableFuture<>();
        list(player.getUUID()).whenComplete((mails, error) -> player.server.execute(() -> {
            if (error != null) {
                result.completeExceptionally(error);
                return;
            }
            List<Mail> claimable = new ArrayList<>(mails.stream().filter(Mail::hasUnclaimed).toList());
            java.util.Collections.reverse(claimable);
            if (claimable.isEmpty()) {
                result.complete(ClaimResult.of(ClaimStatus.NOTHING));
                return;
            }
            // Take mails while everything so far still fits.
            List<Mail> taken = new ArrayList<>();
            List<MailAttachment> planned = new ArrayList<>();
            int leftOver = 0;
            for (Mail mail : claimable) {
                List<MailAttachment> next = new ArrayList<>(planned);
                next.addAll(mail.items());
                if (fits(player, next)) {
                    taken.add(mail);
                    planned = next;
                } else {
                    leftOver++;
                }
            }
            if (taken.isEmpty()) {
                result.complete(new ClaimResult(ClaimStatus.NO_SPACE, 0, 0, 0, 0, leftOver));
                return;
            }
            claimChecked(player, taken, leftOver, result);
        }));
        return result;
    }

    /** Claims the mails in the database, then gives what each claim returned on the server thread. */
    private static void claimChecked(ServerPlayer player, List<Mail> mails, int leftOver,
                                     CompletableFuture<ClaimResult> result) {
        List<CompletableFuture<Optional<Mail>>> claims = new ArrayList<>();
        for (Mail mail : mails) {
            claims.add(EconomyManager.getInstance().mailDatabase().claimMail(player.getUUID(), mail.id()));
        }
        CompletableFuture.allOf(claims.toArray(CompletableFuture[]::new)).whenComplete((ignored, error) ->
                player.server.execute(() -> {
                    int claimed = 0;
                    long items = 0;
                    long coins = 0;
                    long dropped = 0;
                    for (CompletableFuture<Optional<Mail>> claim : claims) {
                        Optional<Mail> mail = claim.getNow(Optional.empty());
                        if (claim.isCompletedExceptionally() || mail.isEmpty()) {
                            continue;
                        }
                        claimed++;
                        coins += mail.get().coins();
                        // The claim is committed: hand the items to the player as they are now, or mail
                        // them back if they logged out or died during the database round trip.
                        for (MailAttachment item : mail.get().items()) {
                            items += item.count();
                            dropped += InventoryOps.giveOrMail(player.server, player.getUUID(), item.stack(), item.count());
                        }
                    }
                    if (error != null && claimed == 0) {
                        result.completeExceptionally(error);
                        return;
                    }
                    result.complete(new ClaimResult(claimed == 0 ? ClaimStatus.GONE : ClaimStatus.CLAIMED, claimed,
                            items, coins, dropped, leftOver));
                }));
    }

    /** Whether all these items would fit in the player's main inventory right now. */
    public static boolean fits(ServerPlayer player, List<MailAttachment> items) {
        Inventory inventory = player.getInventory();
        List<ItemStack> slots = new ArrayList<>();
        for (int i = 0; i < inventory.items.size(); i++) {
            slots.add(inventory.items.get(i).copy());
        }
        for (MailAttachment item : items) {
            long remaining = item.count();
            int max = Math.max(1, item.stack().getMaxStackSize());
            for (int i = 0; i < slots.size() && remaining > 0; i++) {
                ItemStack slot = slots.get(i);
                if (!slot.isEmpty() && ItemStack.isSameItemSameComponents(slot, item.stack()) && slot.getCount() < max) {
                    int add = (int) Math.min(remaining, max - slot.getCount());
                    slot.grow(add);
                    remaining -= add;
                }
            }
            for (int i = 0; i < slots.size() && remaining > 0; i++) {
                if (slots.get(i).isEmpty()) {
                    int add = (int) Math.min(remaining, max);
                    slots.set(i, item.stack().copyWithCount(add));
                    remaining -= add;
                }
            }
            if (remaining > 0) {
                return false;
            }
        }
        return true;
    }
}
