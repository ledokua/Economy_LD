package net.ledok.economy_ld.mail;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The all-or-nothing decisions of claiming, kept free of game types so they are unit-tested: whether a mail may be
 * claimed now (its live extras all agree; dead ones don't hold up the rest), and which mails Claim all takes. {@link EconomyMail} plugs the player's handlers and
 * inventory in.
 */
final class MailClaimPlan {

    private MailClaimPlan() {
    }

    /**
     * Why a mail can't be claimed now, or null when it can. Extras that can never be claimed ({@code dead}) don't hold
     * up the rest — the claim hands out the items, coins and live extras and keeps the dead ones in a new mail — unless
     * there is nothing else: then the first dead one's reason ({@code reason}, else {@code fallback}) is the answer and
     * the mail waits to be deleted. Otherwise the first live extra's {@code reason}.
     */
    @Nullable
    static <R> R claimRefusal(List<MailExtra> extras, boolean itemsOrCoins, Predicate<MailExtra> dead,
                              Function<MailExtra, R> reason, R fallback) {
        List<MailExtra> live = extras.stream().filter(dead.negate()).toList();
        if (!itemsOrCoins && live.isEmpty() && !extras.isEmpty()) {
            R first = reason.apply(extras.get(0));
            return first != null ? first : fallback;
        }
        for (MailExtra extra : live) {
            R refusal = reason.apply(extra);
            if (refusal != null) {
                return refusal;
            }
        }
        return null;
    }

    /**
     * What Claim all takes: {@code taken} (oldest first) — every mail whose extras may be claimed ({@code refusal}
     * null) while everything taken so far still fits together ({@code fitTogether}); {@code noSpace} mails left for
     * lack of room, {@code blocked} for an extra that can't be claimed now, and the first such reason.
     */
    record All<M, R>(List<M> taken, int noSpace, int blocked, @Nullable R firstRefusal) {
    }

    static <M, R> All<M, R> all(List<M> oldestFirst, Function<M, R> refusal, Predicate<List<M>> fitTogether) {
        List<M> taken = new ArrayList<>();
        int noSpace = 0;
        int blocked = 0;
        R first = null;
        for (M mail : oldestFirst) {
            R reason = refusal.apply(mail);
            if (reason != null) {
                blocked++;
                if (first == null) {
                    first = reason;
                }
                continue;
            }
            List<M> next = new ArrayList<>(taken);
            next.add(mail);
            if (fitTogether.test(next)) {
                taken = next;
            } else {
                noSpace++;
            }
        }
        return new All<>(List.copyOf(taken), noSpace, blocked, first);
    }
}
