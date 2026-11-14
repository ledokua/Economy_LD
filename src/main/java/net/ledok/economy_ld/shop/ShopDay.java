package net.ledok.economy_ld.shop;

import net.ledok.economy_ld.config.EconomyConfig;

import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * The shop day behind daily sell limits: it starts at {@code shop.dailyResetTime} in {@code shop.dailyResetZone}
 * (05:00 Kyiv by default, with the daily restart) and is keyed by its start date, "yyyy-MM-dd" — so keys sort in
 * date order as plain strings.
 */
public final class ShopDay {
    private ShopDay() {
    }

    /** The key of the shop day running now. */
    public static String today(EconomyConfig.Shop config) {
        return key(config, 0);
    }

    /** The key of the shop day {@code daysAgo} days before today's. */
    public static String key(EconomyConfig.Shop config, int daysAgo) {
        ZoneId zone = ZoneId.of(config.dailyResetZone);
        LocalTime reset = LocalTime.parse(config.dailyResetTime);
        Duration sinceMidnight = Duration.between(LocalTime.MIDNIGHT, reset);
        ZonedDateTime shifted = ZonedDateTime.now(zone).minus(sinceMidnight);
        return shifted.toLocalDate().minusDays(daysAgo).toString();
    }
}
