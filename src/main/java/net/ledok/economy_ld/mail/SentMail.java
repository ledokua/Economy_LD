package net.ledok.economy_ld.mail;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * A mail in the staff log: what was sent, by whom, to whom ({@code toAll} or {@code recipients}
 * players, described by {@code audienceNote}), and how many opened it ({@code read}) and took
 * its items ({@code claimed}).
 */
public record SentMail(long id, MailKind kind, String senderName, @Nullable UUID senderUuid, MailContent content,
                       List<MailAttachment> items, long coins, long createdAt, long expiresAt, boolean toAll,
                       String audienceNote, int recipients, int read, int claimed) {
}
