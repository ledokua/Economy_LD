package net.ledok.economy_ld.util;

import net.ledok.economy_ld.manager.EconomyManager;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Permission checks: a player's LuckPerms node decides when it is set (true grants it, false
 * takes it away — from an operator too); unset, or without LuckPerms, the op level does. The
 * console, command blocks and RCON always use the op level.
 */
public final class PermissionHelper {
    private static final boolean LUCKPERMS_PRESENT =
            FabricLoader.getInstance().isModLoaded("luckperms");

    /** Nodes that gate commands: a change to any of them resends the player's command list. */
    private static final List<String> COMMAND_NODES = List.of(
            "economy_ld.balance.others",
            "economy_ld.admin.give", "economy_ld.admin.take", "economy_ld.admin.set",
            "economy_ld.admin.balance", "economy_ld.admin.adminmode", "economy_ld.admin.history",
            "economy_ld.admin.reload", "economy_ld.admin.auction_limit");
    /** Op fallbacks of {@link #COMMAND_NODES}, in order. */
    private static final int[] COMMAND_FALLBACKS = {0, 2, 2, 2, 2, 2, 2, 2, 2};

    /** Which command nodes each online player had when their command list was last sent. */
    private static final Map<UUID, Integer> SENT = new ConcurrentHashMap<>();

    private PermissionHelper() {
    }

    /** A command source: a player's node when set, else the source's op level. */
    public static boolean check(CommandSourceStack source, String node, int fallbackOpLevel) {
        ServerPlayer player = source.getPlayer();
        if (player != null) {
            Boolean value = luckPerms(player, node);
            if (value != null) {
                return value;
            }
        }
        return source.hasPermission(fallbackOpLevel);
    }

    /** A player: their node when set, else their op level. */
    public static boolean check(ServerPlayer player, String node, int fallbackOpLevel) {
        Boolean value = luckPerms(player, node);
        return value != null ? value : player.hasPermissions(fallbackOpLevel);
    }

    /**
     * An integer LuckPerms meta value for a player LuckPerms has loaded (online, or just
     * logging in/out), e.g. {@code /lp group prime meta set economy_ld.auction_max_listings 25};
     * null when unset, unreadable, offline or without LuckPerms.
     */
    public static Integer metaInt(UUID player, String key) {
        if (!LUCKPERMS_PRESENT) {
            return null;
        }
        try {
            return Hook.metaInt(player, key);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * A client only shows the commands it was sent, so a LuckPerms edit that changes a command
     * node resends that player's command list at once (no relog).
     */
    public static void initialize() {
        if (!LUCKPERMS_PRESENT) {
            return;
        }
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                SENT.put(handler.player.getUUID(), commandBits(handler.player)));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SENT.remove(handler.player.getUUID()));
        ServerLifecycleEvents.SERVER_STARTED.register(Hook::subscribe);
    }

    private static void resendIfChanged(MinecraftServer server, UUID uuid) {
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        if (player == null) {
            return;
        }
        int now = commandBits(player);
        Integer before = SENT.put(uuid, now);
        if (before != null && before != now) {
            server.getCommands().sendCommands(player);
        }
    }

    private static int commandBits(ServerPlayer player) {
        int bits = 0;
        for (int i = 0; i < COMMAND_NODES.size(); i++) {
            if (check(player, COMMAND_NODES.get(i), COMMAND_FALLBACKS[i])) {
                bits |= 1 << i;
            }
        }
        return bits;
    }

    /** True/false when LuckPerms has the node set for the player (directly or inherited), else null. */
    private static Boolean luckPerms(ServerPlayer player, String node) {
        if (!LUCKPERMS_PRESENT) {
            return null;
        }
        try {
            return Hook.permission(player, node);
        } catch (Exception e) {
            // LuckPerms not fully initialized yet — fall back.
            return null;
        }
    }

    /** The only class touching LuckPerms types. */
    private static final class Hook {
        /**
         * Checked in the player's current contexts (server, world, gamemode...), so nodes scoped with
         * {@code server=} or {@code world=} apply where they should.
         */
        static Boolean permission(ServerPlayer player, String node) {
            net.luckperms.api.LuckPerms luckPerms = net.luckperms.api.LuckPermsProvider.get();
            net.luckperms.api.model.user.User user = luckPerms.getUserManager().getUser(player.getUUID());
            if (user == null) {
                return null;
            }
            net.luckperms.api.cacheddata.CachedPermissionData data;
            try {
                data = user.getCachedData().getPermissionData(luckPerms.getContextManager().getQueryOptions(player));
            } catch (RuntimeException e) {
                // The player isn't a subject LuckPerms knows here: the user's own contexts (or the
                // server's static ones when LuckPerms has none for them).
                data = user.getCachedData().getPermissionData();
            }
            net.luckperms.api.util.Tristate result = data.checkPermission(node);
            return result == net.luckperms.api.util.Tristate.UNDEFINED ? null : result.asBoolean();
        }

        static Integer metaInt(UUID uuid, String key) {
            net.luckperms.api.model.user.User user = net.luckperms.api.LuckPermsProvider.get()
                    .getUserManager().getUser(uuid);
            if (user == null) {
                return null;
            }
            String value = user.getCachedData().getMetaData().getMetaValue(key);
            if (value == null) {
                return null;
            }
            try {
                return Integer.parseInt(value.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }

        static void subscribe(MinecraftServer server) {
            try {
                net.luckperms.api.LuckPermsProvider.get().getEventBus().subscribe(
                        net.luckperms.api.event.user.UserDataRecalculateEvent.class,
                        event -> {
                            UUID uuid = event.getUser().getUniqueId();
                            EconomyManager.onServer(server, () -> resendIfChanged(server, uuid));
                        });
            } catch (IllegalStateException e) {
                // LuckPerms not enabled; command lists update on relog.
            }
        }
    }
}
