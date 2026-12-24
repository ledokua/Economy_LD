package net.ledok.economy_ld.api;

/**
 * What {@code EconomyMail.send(draft, paymentId)} did (1.0.16): the mail's id (-1 when it reached nobody, which records
 * nothing), and whether that id's mail had already been sent, in which case nothing new was sent.
 */
public record MailSendResult(long mailId, boolean alreadySent) {
}
