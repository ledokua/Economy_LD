package net.ledok.economy_ld.client.screen;

import net.ledok.economy_ld.network.packet.s2c.ShopSalesS2CPacket;
import net.ledok.economy_ld.shop.ShopListing;
import net.minecraft.client.resources.language.I18n;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class ShopClientState {
    private static final Map<UUID, List<ShopListing>> LISTINGS_BY_SHOP = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> OWNER_BY_SHOP = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> ADMIN_BY_SHOP = new ConcurrentHashMap<>();
    private static final Map<UUID, String> OWNER_LABEL_BY_SHOP = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> OPEN_BALANCE_BY_SHOP = new ConcurrentHashMap<>();
    /** What the opener sold today, per listing id (every shop's listings in one map). */
    private static final Map<UUID, Long> SOLD_TODAY = new ConcurrentHashMap<>();
    /** Per shop: the opener's admin-shop coins earned today and their daily cap (0 = none). */
    private static final Map<UUID, long[]> ADMIN_COINS_BY_SHOP = new ConcurrentHashMap<>();
    private static final AtomicReference<UUID> LAST_SHOP_ID = new AtomicReference<>(new UUID(0L, 0L));
    private static final AtomicInteger SYNC_VERSION = new AtomicInteger(0);
    /** The shop whose screen is open (zero: none known); syncs for any other shop are ignored. */
    private static final AtomicReference<UUID> OPEN_SHOP_ID = new AtomicReference<>(new UUID(0L, 0L));

    /** The last sales history the server sent; the open sales window takes it (null: none waiting). */
    private static final AtomicReference<ShopSalesS2CPacket> SALES = new AtomicReference<>();

    private ShopClientState() {
    }

    // Must reset every field to its initial value; state is per-server and must not leak across sessions.
    public static void clear() {
        LISTINGS_BY_SHOP.clear();
        OWNER_BY_SHOP.clear();
        ADMIN_BY_SHOP.clear();
        OWNER_LABEL_BY_SHOP.clear();
        OPEN_BALANCE_BY_SHOP.clear();
        SOLD_TODAY.clear();
        ADMIN_COINS_BY_SHOP.clear();
        SALES.set(null);
        LAST_SHOP_ID.set(new UUID(0L, 0L));
        SYNC_VERSION.set(0);
        OPEN_SHOP_ID.set(new UUID(0L, 0L));
    }

    /**
     * A shop screen opened for this shop: drops every cached shop so nothing from an earlier visit shows before the
     * fresh sync arrives, and from now on accepts syncs for this shop only, so a late sync for the previous shop can't
     * overwrite it (audit L15). The open packet is handled before the sync the server sends after it.
     */
    public static void beginShop(UUID shopId) {
        LISTINGS_BY_SHOP.clear();
        OWNER_BY_SHOP.clear();
        ADMIN_BY_SHOP.clear();
        OWNER_LABEL_BY_SHOP.clear();
        OPEN_BALANCE_BY_SHOP.clear();
        SOLD_TODAY.clear();
        ADMIN_COINS_BY_SHOP.clear();
        SALES.set(null);
        OPEN_SHOP_ID.set(shopId);
        LAST_SHOP_ID.set(shopId);
        SYNC_VERSION.incrementAndGet();
    }

    public static void setListings(UUID shopId, boolean adminShop, boolean ownerOrOperator, String ownerLabel, long openerBalance, List<ShopListing> listings,
                                   Map<UUID, Long> soldToday, long adminCoinsToday, long adminCoinsCap) {
        UUID open = OPEN_SHOP_ID.get();
        if (!open.equals(new UUID(0L, 0L)) && !open.equals(shopId)) {
            return;
        }
        for (ShopListing listing : listings) {
            SOLD_TODAY.remove(listing.id());
        }
        SOLD_TODAY.putAll(soldToday);
        ADMIN_COINS_BY_SHOP.put(shopId, new long[]{adminCoinsToday, adminCoinsCap});
        LISTINGS_BY_SHOP.put(shopId, new ArrayList<>(listings));
        OWNER_BY_SHOP.put(shopId, ownerOrOperator);
        ADMIN_BY_SHOP.put(shopId, adminShop);
        OWNER_LABEL_BY_SHOP.put(shopId, ownerLabel);
        OPEN_BALANCE_BY_SHOP.put(shopId, openerBalance);
        LAST_SHOP_ID.set(shopId);
        SYNC_VERSION.incrementAndGet();
    }

    public static void setSales(ShopSalesS2CPacket sales) {
        SALES.set(sales);
    }

    /** The sales history that arrived for this shop since the last call, if any. */
    public static @Nullable ShopSalesS2CPacket takeSales(UUID shopId) {
        ShopSalesS2CPacket sales = SALES.getAndSet(null);
        return sales != null && sales.shopId().equals(shopId) ? sales : null;
    }

    /** Items the opener sold to this listing today. */
    public static long soldToday(UUID listingId) {
        return SOLD_TODAY.getOrDefault(listingId, 0L);
    }

    /** {coins earned from admin shops today, the daily cap (0 = none)} for the opener of this shop. */
    public static long[] adminCoins(UUID shopId) {
        return ADMIN_COINS_BY_SHOP.getOrDefault(shopId, new long[]{0L, 0L});
    }

    public static int getSyncVersion() {
        return SYNC_VERSION.get();
    }

    public static List<ShopListing> getListings(UUID shopId) {
        if (shopId.equals(new UUID(0L, 0L))) {
            UUID last = LAST_SHOP_ID.get();
            return LISTINGS_BY_SHOP.getOrDefault(last, Collections.emptyList());
        }
        return LISTINGS_BY_SHOP.getOrDefault(shopId, Collections.emptyList());
    }

    public static UUID getLastShopId() {
        return LAST_SHOP_ID.get();
    }

    public static boolean canManage(UUID shopId) {
        UUID resolved = shopId.equals(new UUID(0L, 0L)) ? LAST_SHOP_ID.get() : shopId;
        return OWNER_BY_SHOP.getOrDefault(resolved, false);
    }

    public static boolean isAdminShop(UUID shopId) {
        UUID resolved = shopId.equals(new UUID(0L, 0L)) ? LAST_SHOP_ID.get() : shopId;
        return ADMIN_BY_SHOP.getOrDefault(resolved, false);
    }

    public static String ownerLabel(UUID shopId) {
        UUID resolved = shopId.equals(new UUID(0L, 0L)) ? LAST_SHOP_ID.get() : shopId;
        String label = OWNER_LABEL_BY_SHOP.get(resolved);
        return label != null && !label.isEmpty() ? label : I18n.get("economy_ld.screen.shop.owner.unknown");
    }

    public static long openerBalance(UUID shopId) {
        UUID resolved = shopId.equals(new UUID(0L, 0L)) ? LAST_SHOP_ID.get() : shopId;
        return OPEN_BALANCE_BY_SHOP.getOrDefault(resolved, 0L);
    }
}
