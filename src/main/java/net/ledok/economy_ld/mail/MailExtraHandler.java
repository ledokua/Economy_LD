package net.ledok.economy_ld.mail;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

/**
 * Hands out one kind of {@link MailExtra}, registered by the mod that owns it with {@link EconomyMail#registerExtra}.
 * Claiming a mail asks every extra's handler first ({@link #canClaim}) and gives nothing unless all of them agree, so a
 * mail is never half-claimed; then the claim is recorded and {@link #claim} runs. Server thread, quick (no IO there).
 */
public interface MailExtraHandler {

    /** What {@link #claim} did. */
    enum Outcome {
        /** The player has it now. */
        GIVEN,
        /** They had it already: counts as claimed. */
        ALREADY_HAD,
        /** It couldn't be given after all: Economy_LD mails it back to them as an "Undelivered" mail. */
        FAILED
    }

    /**
     * Null when the player can take it right now — also when they own it already (that counts as claimed); otherwise
     * why not, shown to them, and the mail stays unclaimed.
     */
    @Nullable
    Component canClaim(ServerPlayer player, String data);

    /** Gives it; runs only after {@link #canClaim} said yes and the claim was recorded. */
    Outcome claim(ServerPlayer player, String data);

    /** What it is, in a few words, for screens and logs ("Theme «Dark»"). */
    Component describe(String data);

    /**
     * Whether this can never be claimed any more (it names something that no longer exists, its data is broken), as
     * opposed to "not right now". Such an extra no longer holds its mail: the player may delete the mail, and claiming
     * a mail that also carries other things hands those out and keeps this extra in a new mail instead of dropping
     * it. Any thread (the database thread asks while deleting), so only read thread-safe state; default false.
     */
    default boolean permanentlyRefused(String data) {
        return false;
    }
}
