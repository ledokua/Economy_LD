package net.ledok.economy_ld.api;

/**
 * What a give or take with a payment id did (1.0.16). A failed future (database closed or failing, bad arguments) means
 * nothing was committed, or all of it was; a retry with the same id is safe either way.
 */
public enum PaymentResult {
    /** The balance changed and the id is now recorded. */
    APPLIED,
    /** The id was already applied earlier; nothing changed this time. */
    ALREADY_APPLIED,
    /** A take found too little money; nothing changed and the id was not recorded, so a retry is judged fresh. */
    INSUFFICIENT_FUNDS,
    /** The id is recorded for a different player, amount, kind or type; nothing changed. */
    CONFLICT
}
