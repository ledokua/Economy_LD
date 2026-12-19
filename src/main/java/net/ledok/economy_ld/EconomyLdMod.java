package net.ledok.economy_ld;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.ledok.economy_ld.block.ModBlocks;
import net.ledok.economy_ld.command.AuctionCommand;
import net.ledok.economy_ld.command.BalanceCommand;
import net.ledok.economy_ld.command.BaltopCommand;
import net.ledok.economy_ld.command.CoinCommand;
import net.ledok.economy_ld.command.EcoAdminCommand;
import net.ledok.economy_ld.command.PayCommand;
import net.ledok.economy_ld.auction.AuctionExpiryTicker;
import net.ledok.economy_ld.item.ModItems;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.network.AuctionNetworking;
import net.ledok.economy_ld.network.CoinNetworking;
import net.ledok.economy_ld.network.EcoNotices;
import net.ledok.economy_ld.network.ShopNetworking;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.ledok.economy_ld.screen.ModMenus;
import net.ledok.economy_ld.util.ServerRegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class EconomyLdMod implements ModInitializer {
    public static final String MOD_ID = "economy_ld";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        EconomyManager.initialize(LOGGER);
        ModBlocks.register();
        net.ledok.economy_ld.block.ShopBlock.registerProtection();
        ModItems.register();
        ModMenus.register();
        ShopNetworking.registerPayloadTypes();
        AuctionNetworking.registerPayloadTypes();
        EcoNotices.registerPayloadType();
        CoinNetworking.registerPayloadTypes();
        ShopNetworking.registerServerReceivers();
        AuctionNetworking.registerServerReceivers();
        CoinNetworking.registerServerReceivers();

        if (FabricLoader.getInstance().isModLoaded("ftbquests")) {
            // fabric.mod.json only suggests ftbquests "*": a version whose API moved must not stop the server.
            try {
                net.ledok.economy_ld.integration.ftbquests.FtbQuestsIntegration.register();
            } catch (LinkageError | Exception e) {
                LOGGER.warn("FTB Quests integration disabled: this FTB Quests version is not compatible "
                        + "(the Economy_LD currency reward is unavailable)", e);
            }
        }
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            BalanceCommand.register(dispatcher);
            BaltopCommand.register(dispatcher);
            PayCommand.register(dispatcher);
            CoinCommand.register(dispatcher);
            EcoAdminCommand.register(dispatcher);
            AuctionCommand.register(dispatcher);
        });

        net.ledok.economy_ld.util.PermissionHelper.initialize();
        ServerLifecycleEvents.SERVER_STARTING.register(server -> EconomyManager.getInstance().start(server));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> ServerRegistryAccess.set(server.registryAccess()));

        AuctionExpiryTicker auctionTicker = new AuctionExpiryTicker();
        ServerTickEvents.END_SERVER_TICK.register(auctionTicker::onServerTick);
        // Mail: one tick's deliveries become one mail each; whose mail changed is reported once per tick.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (EconomyManager.getInstance().isRunning()) {
                net.ledok.economy_ld.mail.MailBatcher.flush();
            }
            net.ledok.economy_ld.mail.MailNotifier.drain(server);
        });
        // SERVER_STOPPING fires at the start of stopServer, on the server thread, before players are saved and
        // kicked: refuse new economy actions, then finish what is in flight — database tasks and the
        // server-thread follow-ups they post (a paid buy's items, a claimed mail's items, a withdraw's
        // coins) — while the players are still online to receive it.
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            try {
                EconomyManager.getInstance().drainForShutdown(server, 15_000L);
            } catch (Exception e) {
                LOGGER.error("Error while finishing economy work before the server stops", e);
            }
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.player;
            // Touching the balance creates the wallet row and refreshes a changed name, so by-name
            // commands resolve everyone who has joined, not only players who have used money.
            EconomyManager.getInstance().getBalance(player.getUUID(), player.getName().getString())
                    .exceptionally(e -> {
                        LOGGER.warn("Failed to create a wallet for {}", player.getName().getString(), e);
                        return 0L;
                    });
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            EconomyManager.getInstance().clearAdminMode(handler.player.getUUID());
            net.ledok.economy_ld.auction.AuctionViewers.closed(handler.player.getUUID());
            net.ledok.economy_ld.util.ActionLimiter.forget(handler.player.getUUID());
        });

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            // Players are disconnected after SERVER_STOPPING, and disconnect handlers (other mods'
            // rewards, an offline /pay finishing) can still queue mail: send it before the database
            // closes, and keep the registry access until the executor has drained, since queued
            // mail inserts serialize items with it.
            boolean drained = false;
            try {
                if (EconomyManager.getInstance().isRunning()) {
                    net.ledok.economy_ld.mail.MailBatcher.flush();
                }
                drained = EconomyManager.getInstance().shutdown();
            } catch (Exception e) {
                LOGGER.error("Error while shutting down economy manager", e);
            } finally {
                if (drained) {
                    ServerRegistryAccess.clear();
                } else {
                    // Tasks still on the database thread may serialize items: leave them the registry
                    // access (the next server start replaces it) rather than failing them halfway.
                    LOGGER.error("Economy database thread did not finish; keeping the registry access for it");
                }
            }
        });
    }

}
