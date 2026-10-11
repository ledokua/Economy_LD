package net.ledok.economy_ld.mail;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * One mail as a player sees it: its content, items and coins, times (epoch seconds), and this
 * player's state — {@code read}, {@code claimed} (the items and coins were taken).
 */
public record Mail(long id, MailKind kind, String senderName, @Nullable UUID senderUuid, MailContent content,
                   List<MailAttachment> items, long coins, long createdAt, long expiresAt, boolean read,
                   boolean claimed) {

    /** Items or coins that haven't been taken yet. */
    public boolean hasUnclaimed() {
        return !claimed && (!items.isEmpty() || coins > 0L);
    }
}
