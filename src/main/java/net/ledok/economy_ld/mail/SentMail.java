package net.ledok.economy_ld.mail;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * A mail in the staff log: what was sent (items, coins, {@code extras}), by whom, to whom ({@code toAll} or
 * {@code recipients} players, described by {@code audienceNote}), and how many opened it ({@code read}) and took
 * what it carried ({@code claimed}).
 */
public record SentMail(long id, MailKind kind, String senderName, @Nullable UUID senderUuid, MailContent content,
                       List<MailAttachment> items, long coins, long createdAt, long expiresAt, boolean toAll,
                       String audienceNote, int recipients, int read, int claimed, List<MailExtra> extras) {

    public SentMail {
        extras = extras == null ? List.of() : List.copyOf(extras);
    }

    /** Without extras (the shape before 1.0.8, kept for callers built against it). */
    public SentMail(long id, MailKind kind, String senderName, @Nullable UUID senderUuid, MailContent content,
                    List<MailAttachment> items, long coins, long createdAt, long expiresAt, boolean toAll,
                    String audienceNote, int recipients, int read, int claimed) {
        this(id, kind, senderName, senderUuid, content, items, coins, createdAt, expiresAt, toAll, audienceNote,
                recipients, read, claimed, List.of());
    }
}
