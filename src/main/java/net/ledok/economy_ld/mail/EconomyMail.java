package net.ledok.economy_ld.mail;

import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.util.InventoryOps;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mail for other mods — the public API. Eden_LD's Mail tab and Moderation window are built on it;
 * reward mods can send with {@link #send} (or keep calling {@code EconomyManager.deliverItem} /
 * {@code deliverCurrency}, which become mail on their own).
 * <p>
 * Futures complete off the server thread unless a method says otherwise. A {@link Mail}'s
 * {@code senderName} starting with {@code economy_ld.} is a lang key (automatic mail); anything
 * else is shown as written.
 * <p>
 * <b>Extras (1.0.8).</b> A mail can carry more than items and coins: other mods attach a {@link MailExtra}
 * ({@code MailDraft.Builder.extra}) and register a {@link MailExtraHandler} for its type ({@link #registerExtra}) that
 * says whether the player can take it now and gives it. Claiming is all or nothing: every extra is checked first, and
 * when one can't be claimed (no handler for its type — that mod is missing — or the handler refuses) nothing is given
 * and the mail stays, with the reason ({@link ClaimStatus#BLOCKED}). An extra the player already has counts as claimed.
 * An extra that can never be claimed ({@link #permanentlyRefused}: its mod is gone, or it names something that no
 * longer exists) doesn't hold up the rest: the other parts are handed out and it is kept in a new mail rather than
 * dropped; a mail holding only such extras can be deleted by the player.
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
        NOTHING,
        /**
         * An extra can't be claimed now (no handler for its type, or its handler refused): nothing changed;
         * {@code message} says why (1.0.8). Also when the server is stopping and takes no new claims (1.0.12).
         */
        BLOCKED
    }

    /**
     * What a claim did: {@code mails} claimed, {@code items} given ({@code dropped} of them at the
     * player's feet because the inventory changed meanwhile), {@code coins} paid, {@code extras} handed out (those
     * the player already had included), and for Claim all how many mails were left for lack of space
     * ({@code leftOver}) or because an extra can't be claimed now ({@code blocked}). {@code message}: why an extra
     * can't be claimed ({@link ClaimStatus#BLOCKED}, or the first such mail Claim all left), else null.
     */
    public record ClaimResult(ClaimStatus status, int mails, long items, long coins, long dropped, int leftOver,
                              int extras, int blocked, @Nullable Component message) {

        /** Without extras (the shape before 1.0.8, kept for callers built against it). */
        public ClaimResult(ClaimStatus status, int mails, long items, long coins, long dropped, int leftOver) {
            this(status, mails, items, coins, dropped, leftOver, 0, 0, null);
        }

        static ClaimResult of(ClaimStatus status) {
            return new ClaimResult(status, 0, 0, 0, 0, 0);
        }
    }

    /** The delivery reason of extras mailed back after a claim ({@link #mailBack}). */
    public static final String UNDELIVERED_EXTRAS = "UNDELIVERED_EXTRAS";

    /** Extra handlers by type; registered at startup; read on the server and database threads. */
    private static final Map<String, MailExtraHandler> EXTRA_HANDLERS = new ConcurrentHashMap<>();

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

    // ---------------------------------------------------------------- extras

    /**
     * Registers the handler for one {@link MailExtra} type (at mod init; a second registration replaces the first).
     * Mail with that type can be claimed only while it is registered.
     */
    public static void registerExtra(String type, MailExtraHandler handler) {
        EXTRA_HANDLERS.put(type, handler);
    }

    /** The handler for a type, or null when no mod registered one (that mod is missing). */
    @Nullable
    public static MailExtraHandler extraHandler(String type) {
        return EXTRA_HANDLERS.get(type);
    }

    /** What an extra is, for screens and logs: its handler's words, else its type and data as they are. */
    public static Component describe(MailExtra extra) {
        MailExtraHandler handler = EXTRA_HANDLERS.get(extra.type());
        if (handler != null) {
            try {
                return handler.describe(extra.data());
            } catch (RuntimeException | LinkageError e) {
                EconomyLdMod.LOGGER.warn("Mail extra handler {} can't describe '{}'", extra.type(), extra.data(), e);
            }
        }
        return Component.literal(extra.type() + " " + extra.data());
    }

    /**
     * Whether an extra can never be claimed any more: no handler for its type (the mod that gave it is gone) or its
     * handler says so ({@link MailExtraHandler#permanentlyRefused}). Such extras don't hold their mail: it can be
     * deleted, and claiming the rest keeps them in a new mail. Any thread.
     */
    public static boolean permanentlyRefused(MailExtra extra) {
        MailExtraHandler handler = EXTRA_HANDLERS.get(extra.type());
        if (handler == null) {
            return true;
        }
        try {
            return handler.permanentlyRefused(extra.data());
        } catch (RuntimeException | LinkageError e) {
            EconomyLdMod.LOGGER.error("Mail extra handler {} failed checking '{}'", extra.type(), extra.data(), e);
            return false;
        }
    }

    /**
     * Why this player can't claim this mail right now, or null when they can (server thread): the first of its live
     * extras that its handler refuses (a handler that throws refuses too, so the mail waits instead of being lost).
     * Extras that can never be claimed don't hold up the items, coins and other extras; a mail with nothing else
     * answers their reason, and the player can delete it.
     */
    @Nullable
    public static Component claimRefusal(ServerPlayer player, Mail mail) {
        return MailClaimPlan.claimRefusal(mail.extras(), !mail.items().isEmpty() || mail.coins() > 0L,
                EconomyMail::permanentlyRefused, extra -> refusal(player, extra),
                Component.translatable("economy_ld.mail.extra.unavailable"));
    }

    @Nullable
    private static Component refusal(ServerPlayer player, MailExtra extra) {
        MailExtraHandler handler = EXTRA_HANDLERS.get(extra.type());
        if (handler == null) {
            return Component.translatable("economy_ld.mail.extra.unknown");
        }
        try {
            return handler.canClaim(player, extra.data());
        } catch (RuntimeException | LinkageError e) {
            EconomyLdMod.LOGGER.error("Mail extra handler {} failed checking '{}'", extra.type(), extra.data(), e);
            return Component.translatable("economy_ld.mail.extra.unavailable");
        }
    }

    // ---------------------------------------------------------------- sending and reading

    /** Sends a mail; the new id, or -1 when it reaches nobody. */
    public static CompletableFuture<Long> send(MailDraft draft) {
        return EconomyManager.getInstance().mailDatabase().sendMail(draft);
    }

    /**
     * Sends a mail at most once per {@code paymentId} (1.0.16): the mail and the id are stored together; with an id
     * already recorded for a mail, nothing is sent and that mail's id comes back with {@code alreadySent} true. An id
     * recorded for a give or take fails the future. Same id rules as {@code EconomyManager.give(…, paymentId)}.
     */
    public static CompletableFuture<net.ledok.economy_ld.api.MailSendResult> send(MailDraft draft, String paymentId) {
        IllegalArgumentException bad = EconomyManager.checkPaymentId(paymentId);
        if (bad != null) {
            return CompletableFuture.failedFuture(bad);
        }
        return EconomyManager.getInstance().mailDatabase().sendMailOnce(draft, paymentId);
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

    /**
     * Hides a mail for the player; false while it still holds items, coins or extras that can be claimed (extras that
     * never can, {@link #permanentlyRefused}, don't keep it).
     */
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
     * Claims one mail: refused when its items don't fit the inventory or one of its extras can't be claimed now, else
     * marks it claimed and pays its coins (one transaction), then gives the items and extras. Completes on the server
     * thread.
     */
    public static CompletableFuture<ClaimResult> claim(ServerPlayer player, long mailId) {
        if (!EconomyManager.getInstance().isAcceptingActions()) {
            return CompletableFuture.completedFuture(stopping());
        }
        CompletableFuture<ClaimResult> result = new CompletableFuture<>();
        list(player.getUUID()).whenComplete((mails, error) -> EconomyManager.onServer(player.server, () -> {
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
            Component refusal = claimRefusal(player, mail);
            if (refusal != null) {
                result.complete(new ClaimResult(ClaimStatus.BLOCKED, 0, 0, 0, 0, 0, 0, 1, refusal));
                return;
            }
            claimChecked(player, List.of(mail), 0, 0, null, result);
        }));
        return result;
    }

    /**
     * Claims every mail with items, coins or extras, oldest first, as long as the items fit; the rest stay (counted
     * in {@code leftOver}), and so do mails with an extra that can't be claimed now ({@code blocked}, the first
     * reason in {@code message}). Completes on the server thread.
     */
    public static CompletableFuture<ClaimResult> claimAll(ServerPlayer player) {
        if (!EconomyManager.getInstance().isAcceptingActions()) {
            return CompletableFuture.completedFuture(stopping());
        }
        CompletableFuture<ClaimResult> result = new CompletableFuture<>();
        list(player.getUUID()).whenComplete((mails, error) -> EconomyManager.onServer(player.server, () -> {
            if (error != null) {
                result.completeExceptionally(error);
                return;
            }
            // Mails holding only extras that can never be claimed wait to be deleted, not to be refused each time.
            List<Mail> claimable = new ArrayList<>(mails.stream()
                    .filter(mail -> mail.hasClaimable(EconomyMail::permanentlyRefused)).toList());
            java.util.Collections.reverse(claimable);
            if (claimable.isEmpty()) {
                result.complete(ClaimResult.of(ClaimStatus.NOTHING));
                return;
            }
            // Take mails whose extras can be claimed while everything so far still fits.
            MailClaimPlan.All<Mail, Component> plan = MailClaimPlan.all(claimable,
                    mail -> claimRefusal(player, mail),
                    taken -> fits(player, taken.stream().flatMap(mail -> mail.items().stream()).toList()));
            if (plan.taken().isEmpty()) {
                result.complete(new ClaimResult(plan.noSpace() > 0 ? ClaimStatus.NO_SPACE : ClaimStatus.BLOCKED,
                        0, 0, 0, 0, plan.noSpace(), 0, plan.blocked(), plan.firstRefusal()));
                return;
            }
            claimChecked(player, plan.taken(), plan.noSpace(), plan.blocked(), plan.firstRefusal(), result);
        }));
        return result;
    }

    /** The server is stopping: nothing is claimed, and the message says why (the mail stays). */
    private static ClaimResult stopping() {
        return new ClaimResult(ClaimStatus.BLOCKED, 0, 0, 0, 0, 0, 0, 0,
                Component.translatable("economy_ld.toast.stopping.body"));
    }

    /** Claims the mails in the database, then gives what each claim returned on the server thread. */
    private static void claimChecked(ServerPlayer player, List<Mail> mails, int leftOver, int blocked,
                                     @Nullable Component blockedReason, CompletableFuture<ClaimResult> result) {
        List<CompletableFuture<Optional<Mail>>> claims = new ArrayList<>();
        for (Mail mail : mails) {
            claims.add(EconomyManager.getInstance().mailDatabase().claimMail(player.getUUID(), mail.id()));
        }
        CompletableFuture.allOf(claims.toArray(CompletableFuture[]::new)).whenComplete((ignored, error) ->
                EconomyManager.onServer(player.server, () -> {
                    int claimed = 0;
                    long items = 0;
                    long coins = 0;
                    long dropped = 0;
                    int extras = 0;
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
                            try {
                                dropped += InventoryOps.giveOrMail(player.server, player.getUUID(), item.stack(), item.count());
                            } catch (RuntimeException | LinkageError e) {
                                // One bad item must not take the claimed items after it along.
                                EconomyLdMod.LOGGER.error("Mail #{}: couldn't give {} x{} to {}", mail.get().id(),
                                        item.stack(), item.count(), player.getGameProfile().getName(), e);
                            }
                        }
                        extras += giveExtras(player, mail.get());
                    }
                    if (error != null && claimed == 0) {
                        result.completeExceptionally(error);
                        return;
                    }
                    result.complete(new ClaimResult(claimed == 0 ? ClaimStatus.GONE : ClaimStatus.CLAIMED, claimed,
                            items, coins, dropped, leftOver, extras, blocked, blockedReason));
                }));
    }

    /**
     * Hands out a claimed mail's extras to the player as they are now; returns how many they got or had. The claim is
     * committed, so nothing is dropped: extras that can never be claimed ({@link #permanentlyRefused}, held over from
     * a mail claimed for its other parts) and extras that can't be given any more (they logged out during the
     * database round trip, the handler failed or threw) go back to them in a new mail ({@link #mailBack}).
     */
    private static int giveExtras(ServerPlayer player, Mail mail) {
        if (mail.extras().isEmpty()) {
            return 0;
        }
        ServerPlayer live = player.server.getPlayerList().getPlayer(player.getUUID());
        List<MailExtra> kept = new ArrayList<>();
        int given = 0;
        for (MailExtra extra : mail.extras()) {
            MailExtraHandler handler = EXTRA_HANDLERS.get(extra.type());
            MailExtraHandler.Outcome outcome = MailExtraHandler.Outcome.FAILED;
            if (live != null && handler != null && !permanentlyRefused(extra)) {
                try {
                    outcome = handler.claim(live, extra.data());
                } catch (RuntimeException | LinkageError e) {
                    EconomyLdMod.LOGGER.error("Mail extra handler {} failed giving '{}' to {}", extra.type(),
                            extra.data(), player.getGameProfile().getName(), e);
                }
            }
            if (outcome == MailExtraHandler.Outcome.FAILED) {
                kept.add(extra);
            } else {
                given++;
            }
        }
        if (!kept.isEmpty()) {
            mailBack(player, mail, kept);
        }
        return given;
    }

    /**
     * Mails extras that weren't given back to the player ("Undelivered attachments"), lasting as long as the longest
     * staff mail may (or the original mail's time, when longer), so they aren't lost to the short system expiry. A mail
     * holding only extras that can never be claimed is deletable and never claimed again, so this can't loop.
     */
    private static void mailBack(ServerPlayer player, Mail mail, List<MailExtra> extras) {
        EconomyLdMod.LOGGER.warn("Mail #{}: {} extra(s) not given to {} ({}); mailing them back", mail.id(),
                extras.size(), player.getGameProfile().getName(), extras);
        String reason = UNDELIVERED_EXTRAS;
        long now = System.currentTimeMillis() / 1000L;
        send(MailDraft.builder(MailReasons.kind(reason), MailReasons.content(reason))
                .sender(MailReasons.sender(reason), null)
                .extras(extras)
                .expiresAt(Math.max(mail.expiresAt(), now + Math.max(1, maxExpiryDays()) * 86_400L))
                .to(player.getUUID())
                .build())
                .exceptionally(error -> {
                    EconomyLdMod.LOGGER.error("Couldn't mail extras {} back to {}", extras,
                            player.getGameProfile().getName(), error);
                    return -1L;
                });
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
