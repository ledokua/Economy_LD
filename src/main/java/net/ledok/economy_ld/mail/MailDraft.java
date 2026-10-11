package net.ledok.economy_ld.mail;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A mail to send: what it is, who it's from, its words, its items and coins, when it's deleted
 * ({@code expiresAt}, epoch seconds), and who gets it — {@code toAll} (everyone, players who
 * join later included) or {@code recipients}. {@code audienceNote} says who it went to in the
 * staff log ("all", "group:prime, group:media", player names…).
 */
public record MailDraft(MailKind kind, String senderName, @Nullable UUID senderUuid, MailContent content,
                        List<MailAttachment> items, long coins, long expiresAt, boolean toAll,
                        List<UUID> recipients, String audienceNote) {

    public MailDraft {
        items = List.copyOf(items);
        recipients = List.copyOf(recipients);
        coins = Math.max(0L, coins);
        senderName = senderName == null ? "" : senderName;
        audienceNote = audienceNote == null ? "" : audienceNote;
    }

    public static Builder builder(MailKind kind, MailContent content) {
        return new Builder(kind, content);
    }

    public static final class Builder {
        private final MailKind kind;
        private final MailContent content;
        private String senderName = "";
        private UUID senderUuid;
        private final List<MailAttachment> items = new ArrayList<>();
        private long coins;
        private long expiresAt;
        private boolean toAll;
        private final List<UUID> recipients = new ArrayList<>();
        private String audienceNote = "";

        private Builder(MailKind kind, MailContent content) {
            this.kind = kind;
            this.content = content;
        }

        public Builder sender(String name, @Nullable UUID uuid) {
            this.senderName = name;
            this.senderUuid = uuid;
            return this;
        }

        public Builder item(MailAttachment item) {
            items.add(item);
            return this;
        }

        public Builder items(List<MailAttachment> more) {
            items.addAll(more);
            return this;
        }

        public Builder coins(long amount) {
            this.coins += Math.max(0L, amount);
            return this;
        }

        /** Epoch seconds. */
        public Builder expiresAt(long epochSeconds) {
            this.expiresAt = epochSeconds;
            return this;
        }

        public Builder expiresInDays(int days) {
            this.expiresAt = System.currentTimeMillis() / 1000L + days * 86_400L;
            return this;
        }

        public Builder to(UUID player) {
            recipients.add(player);
            return this;
        }

        public Builder to(List<UUID> players) {
            recipients.addAll(players);
            return this;
        }

        public Builder toAll() {
            this.toAll = true;
            return this;
        }

        public Builder audienceNote(String note) {
            this.audienceNote = note;
            return this;
        }

        public MailDraft build() {
            return new MailDraft(kind, senderName, senderUuid, content, items, coins, expiresAt, toAll,
                    recipients, audienceNote);
        }
    }
}
