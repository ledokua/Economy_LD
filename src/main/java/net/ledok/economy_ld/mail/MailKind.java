package net.ledok.economy_ld.mail;

import java.util.Locale;

/** What a mail is, for its icon and filters. Stored by name. */
public enum MailKind {
    /** Dungeon, raid, duel and quest rewards. */
    REWARD,
    /** Website shop purchases. */
    SHOP,
    /** Written by staff. */
    ADMIN,
    /** Auction results, payments, returned coins. */
    SYSTEM;

    public static MailKind of(String name) {
        try {
            return valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            return SYSTEM;
        }
    }
}
