package net.ledok.economy_ld.api;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * A recorded payment id (1.0.16), as {@code EconomyManager.findPayment} returns it.
 *
 * @param amount    the amount asked for (a mail's coins)
 * @param applied   what actually moved: a give can be less when the wallet cap clips it
 * @param player    null for mail to all players; for mail to several players, the first
 * @param type      the transaction type of a give/take; the mail kind for a mail
 * @param mailId    the mail's id; -1 for a give or take
 * @param appliedAt epoch seconds
 */
public record PaymentRecord(String paymentId, PaymentKind kind, @Nullable UUID player, long amount, long applied,
                            String type, long mailId, long appliedAt) {
}
