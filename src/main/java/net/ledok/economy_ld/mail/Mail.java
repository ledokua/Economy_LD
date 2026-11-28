package net.ledok.economy_ld.mail;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * One mail as a player sees it: its content, items, coins and {@code extras} (other mods' attachments, 1.0.8), times
 * (epoch seconds), and this player's state — {@code read}, {@code claimed} (the items, coins and extras were taken).
 */
public record Mail(long id, MailKind kind, String senderName, @Nullable UUID senderUuid, MailContent content,
                   List<MailAttachment> items, long coins, long createdAt, long expiresAt, boolean read,
                   boolean claimed, List<MailExtra> extras) {

    public Mail {
        items = List.copyOf(items);
        extras = extras == null ? List.of() : List.copyOf(extras);
    }

    /** A mail without extras (the shape before 1.0.8, kept for callers built against it). */
    public Mail(long id, MailKind kind, String senderName, @Nullable UUID senderUuid, MailContent content,
                List<MailAttachment> items, long coins, long createdAt, long expiresAt, boolean read, boolean claimed) {
        this(id, kind, senderName, senderUuid, content, items, coins, createdAt, expiresAt, read, claimed, List.of());
    }

    /** Items, coins or extras that haven't been taken yet. */
    public boolean hasUnclaimed() {
        return !claimed && (!items.isEmpty() || coins > 0L || !extras.isEmpty());
    }

    /**
     * Whether anything here can still be taken: as {@link #hasUnclaimed}, but extras that can never be claimed
     * ({@code dead}, {@link EconomyMail#permanentlyRefused}) don't count — a mail holding only those may be deleted.
     */
    public boolean hasClaimable(Predicate<MailExtra> dead) {
        return !claimed && (!items.isEmpty() || coins > 0L || extras.stream().anyMatch(dead.negate()));
    }
}
