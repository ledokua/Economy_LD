package net.ledok.economy_ld.mail;

import java.util.List;
import java.util.Locale;

/**
 * Automatic mail from the delivery reasons Economy_LD and other mods pass
 * ({@code AUCTION_SOLD_PAYOUT}, {@code DUNGEON_LOOT}, {@code PLAYER_PAYMENT:<name>}…): which kind
 * it is, which title and text it shows (lang keys {@code economy_ld.mail.title.<topic>} and
 * {@code economy_ld.mail.body.<topic>}), and which deliveries of one moment belong in one mail —
 * a dungeon's loot and its coin reward arrive as one.
 */
public final class MailReasons {

    private MailReasons() {
    }

    /** The topic a reason belongs to; deliveries of the same topic in one tick share a mail. */
    public static String topic(String reason) {
        String r = reason == null ? "" : reason.toUpperCase(Locale.ROOT);
        if (r.startsWith("PLAYER_PAYMENT")) {
            return "payment";
        }
        return switch (r) {
            case "AUCTION_BUYOUT_ITEM" -> "auction_bought";
            case "AUCTION_WON_ITEM" -> "auction_won";
            case "AUCTION_SOLD_PAYOUT" -> "auction_sold";
            case "AUCTION_EXPIRED_RETURN" -> "auction_expired";
            case "AUCTION_CANCELLED_RETURN" -> "auction_cancelled";
            case "COIN_DEPOSIT_FAILED" -> "coins_returned";
            case "SHOP_REMOVED_STOCK" -> "shop_removed";
            case "UNDELIVERED_ITEMS" -> "undelivered";
            case "UNDELIVERED_EXTRAS" -> "undelivered_extras";
            case "MAIL_RESTORED" -> "restored";
            case "DUEL_WIN" -> "duel_win";
            case "DUEL_DRAW_REFUND" -> "duel_draw";
            case "DUNGEON_LOOT", "DUNGEON_REWARD" -> "dungeon";
            case "RAID_LOOT", "RAID_REWARD" -> "raid";
            case "ARENA_LOOT", "ARENA_REWARD" -> "arena";
            default -> "external";
        };
    }

    public static MailKind kind(String reason) {
        return switch (topic(reason)) {
            case "duel_win", "duel_draw", "dungeon", "raid", "arena", "external" -> MailKind.REWARD;
            default -> MailKind.SYSTEM;
        };
    }

    /** The mail's words: the topic's title and text, with the payer's name for a payment. */
    public static MailContent content(String reason) {
        String topic = topic(reason);
        List<String> args = List.of();
        if (topic.equals("payment")) {
            int colon = reason.indexOf(':');
            args = List.of(colon >= 0 ? reason.substring(colon + 1) : "?");
        }
        return MailContent.translated("economy_ld.mail.title." + topic, "economy_ld.mail.body." + topic, args);
    }

    /** Who a mail says it's from: its topic's sender lang key (the client translates it). */
    public static String sender(String reason) {
        return switch (kind(reason)) {
            case REWARD -> "economy_ld.mail.sender.rewards";
            default -> "economy_ld.mail.sender.system";
        };
    }
}
