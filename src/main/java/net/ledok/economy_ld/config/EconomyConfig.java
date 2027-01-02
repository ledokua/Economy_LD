package net.ledok.economy_ld.config;

public final class EconomyConfig {
    public Sqlite sqlite = new Sqlite();
    public Currency currency = new Currency();
    public Auction auction = new Auction();
    public Mail mail = new Mail();
    public Shop shop = new Shop();
    public History history = new History();

    public void sanitize() {
        if (sqlite == null) {
            sqlite = new Sqlite();
        }
        if (currency == null) {
            currency = new Currency();
        }
        if (auction == null) {
            auction = new Auction();
        }
        if (mail == null) {
            mail = new Mail();
        }
        if (shop == null) {
            shop = new Shop();
        }
        if (history == null) {
            history = new History();
        }
        sqlite.sanitize();
        currency.sanitize();
        auction.sanitize();
        mail.sanitize();
        shop.sanitize();
        history.sanitize();
    }

    /** The transaction log and the shops' sales history. */
    public static final class History {
        /** Shortest time rows are kept (days), so a typo such as 1 can't wipe nearly the whole log. */
        public static final int MIN_KEEP_DAYS = 7;
        /**
         * How long rows of {@code transactions} (/eco history) and {@code shop_sales} are kept (days, 7–3650); older ones
         * are deleted for good at server start and once a day. 0 keeps everything.
         */
        public int keepDays = 40;

        private void sanitize() {
            keepDays = keepDays <= 0 ? 0 : Math.max(MIN_KEEP_DAYS, Math.min(3650, keepDays));
        }
    }

    /** Mail: rewards, auction results, payments and staff messages, read in Eden_LD's Mail tab. */
    public static final class Mail {
        /** Item slots a staff mail may carry (1–36). */
        public int maxItems = 12;
        /** The longest a staff mail may stay before it's deleted (days). */
        public int maxExpiryDays = 30;
        /** How long automatic mail (rewards, auction results, payments) stays (days). */
        public int systemExpiryDays = 7;

        private void sanitize() {
            // At most the main inventory, so a staff mail can always be claimed in one go.
            maxItems = Math.max(1, Math.min(36, maxItems));
            maxExpiryDays = Math.max(1, Math.min(365, maxExpiryDays));
            systemExpiryDays = Math.max(1, Math.min(365, systemExpiryDays));
        }
    }

    /** Shop selling: the day behind per-player daily sell limits, and the anti-farm cap on admin shops. */
    public static final class Shop {
        /** When the shop day starts ("HH:mm"), in {@link #dailyResetZone}: daily sell limits reset then. */
        public String dailyResetTime = "05:00";
        /** The time zone of {@link #dailyResetTime} (an IANA id such as "Europe/Kyiv"). */
        public String dailyResetZone = "Europe/Kyiv";
        /**
         * The most coins one player may earn per shop day by selling to admin shops, across all of them
         * (0 = no cap). The LuckPerms meta {@code economy_ld.shop_daily_sell_coins} replaces it per group or player.
         */
        public long adminSellDailyCoins = 0;
        /**
         * Most listings one shop may hold (1–256). A shop's listings travel to its visitors in one packet, so this and
         * {@link #maxListingItemBytes} keep that packet under the network limit (audit M5). Shops already above it
         * keep their listings but can't add more.
         */
        public int maxListingsPerShop = 48;
        /** Largest item a listing may hold, as its saved data in bytes (1024–32000): books and heavy lore are big. */
        public int maxListingItemBytes = 16384;

        private void sanitize() {
            try {
                java.time.LocalTime.parse(dailyResetTime);
            } catch (Exception e) {
                dailyResetTime = "05:00";
            }
            try {
                java.time.ZoneId.of(dailyResetZone);
            } catch (Exception e) {
                dailyResetZone = "Europe/Kyiv";
            }
            adminSellDailyCoins = Math.max(0L, adminSellDailyCoins);
            maxListingsPerShop = Math.max(1, Math.min(256, maxListingsPerShop));
            maxListingItemBytes = Math.max(1024, Math.min(32000, maxListingItemBytes));
        }
    }

    public static final class Sqlite {
        public String file = "economy_ld.db";

        private void sanitize() {
            if (file == null || file.isBlank()) {
                file = "economy_ld.db";
            }
        }
    }

    public static final class Currency {
        public String name = "LC";
        public String symbol = "LC";

        private void sanitize() {
            if (name == null || name.isBlank()) {
                name = "LC";
            }
            if (symbol == null || symbol.isBlank()) {
                symbol = "LC";
            }
        }
    }

    public static final class Auction {
        public int listingFeePercent = 5;
        public int serverTaxPercent = 10;
        public int defaultMaxListingsPerPlayer = 10;
        public boolean buyoutEnabled = true;
        // How players open the auction house: "command" (/ah only), "block"
        // (Auction Block only; /ah needs the economy_ld.auction.remote permission),
        // or "both".
        public String accessMode = "both";
        // Bids landing with less than antiSnipeWindowSeconds left extend the auction
        // to antiSnipeExtensionSeconds from now (0 disables).
        public int antiSnipeWindowSeconds = 60;
        public int antiSnipeExtensionSeconds = 120;
        /**
         * Largest item that can be listed, as its saved data in bytes (1024-262144). Every auction travels to everyone
         * who has the auction house open; auctions already running are kept.
         */
        public int maxListingItemBytes = 65536;

        private void sanitize() {
            listingFeePercent = Math.max(0, Math.min(100, listingFeePercent));
            serverTaxPercent = Math.max(0, Math.min(100, serverTaxPercent));
            defaultMaxListingsPerPlayer = Math.max(1, defaultMaxListingsPerPlayer);
            antiSnipeWindowSeconds = Math.max(0, Math.min(3600, antiSnipeWindowSeconds));
            antiSnipeExtensionSeconds = Math.max(0, Math.min(3600, antiSnipeExtensionSeconds));
            maxListingItemBytes = Math.max(1024, Math.min(262144, maxListingItemBytes));
            if (accessMode == null) {
                accessMode = "both";
            }
            accessMode = accessMode.toLowerCase();
            if (!accessMode.equals("command") && !accessMode.equals("block") && !accessMode.equals("both")) {
                accessMode = "both";
            }
        }
    }
}
