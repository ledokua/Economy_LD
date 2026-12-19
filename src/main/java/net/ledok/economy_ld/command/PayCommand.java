package net.ledok.economy_ld.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.util.CurrencyFormatter;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.concurrent.CompletionException;

public final class PayCommand {
    private PayCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("pay")
                .then(Commands.argument("player", StringArgumentType.string())
                        .suggests(CommandSuggestions.KNOWN_PLAYERS)
                        .then(Commands.argument("amount", LongArgumentType.longArg(1))
                                .executes(ctx -> execute(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"),
                                        LongArgumentType.getLong(ctx, "amount")
                                )))));
    }

    private static int execute(CommandSourceStack source, String targetName, long amount) {
        ServerPlayer sender;
        try {
            sender = source.getPlayerOrException();
        } catch (Exception e) {
            source.sendFailure(Component.translatable("economy_ld.command.pay.players_only"));
            return 0;
        }
        if (!EconomyManager.getInstance().acceptsActionFrom(sender)) {
            return 0; // audit L3: the server is stopping
        }

        ServerPlayer onlineTarget = source.getServer().getPlayerList().getPlayers().stream()
                .filter(player -> player.getName().getString().equalsIgnoreCase(targetName))
                .findFirst()
                .orElse(null);

        if (onlineTarget != null) {
            payOnline(source, sender, onlineTarget, amount);
            return 1;
        }
        payOffline(source, sender, targetName, amount);
        return 1;
    }

    private static void payOnline(CommandSourceStack source, ServerPlayer sender, ServerPlayer target, long amount) {
        if (target.getUUID().equals(sender.getUUID())) {
            source.sendFailure(Component.translatable("economy_ld.command.pay.self"));
            return;
        }
        EconomyManager.getInstance()
                .transfer(sender.getUUID(), sender.getName().getString(), target.getUUID(), target.getName().getString(), amount)
                .whenComplete((success, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        source.sendFailure(Component.translatable("economy_ld.command.pay.error", errorMessage(error)));
                        return;
                    }
                    if (!success) {
                        source.sendFailure(Component.translatable("economy_ld.command.pay.insufficient_funds"));
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable(
                            "economy_ld.command.pay.sent",
                            target.getName().getString(),
                            CurrencyFormatter.format(amount)
                    ), false);
                    target.sendSystemMessage(Component.translatable(
                            "economy_ld.command.pay.received",
                            sender.getName().getString(),
                            CurrencyFormatter.format(amount)
                    ));
                }));
    }

    /**
     * Pays an offline player: the amount is taken from the sender and delivered to the
     * target's inbox, so they see who paid them when they next open it.
     */
    private static void payOffline(CommandSourceStack source, ServerPlayer sender, String targetName, long amount) {
        EconomyManager manager = EconomyManager.getInstance();
        manager.getUuidByUsername(targetName)
                .thenCompose(uuidOpt -> {
                    if (uuidOpt.isEmpty()) {
                        return java.util.concurrent.CompletableFuture.completedFuture(OfflinePayResult.UNKNOWN_PLAYER);
                    }
                    if (uuidOpt.get().equals(sender.getUUID())) {
                        return java.util.concurrent.CompletableFuture.completedFuture(OfflinePayResult.SELF);
                    }
                    var targetUuid = uuidOpt.get();
                    return manager.take(sender.getUUID(), sender.getName().getString(), amount)
                            .thenCompose(taken -> {
                                if (!Boolean.TRUE.equals(taken)) {
                                    return java.util.concurrent.CompletableFuture.completedFuture(OfflinePayResult.INSUFFICIENT);
                                }
                                // Sent straight away rather than batched, so a failed insert really reaches the refund below.
                                return net.ledok.economy_ld.mail.MailBatcher.send(targetUuid,
                                                "PLAYER_PAYMENT:" + sender.getName().getString(), java.util.List.of(), amount)
                                        .thenCompose(v -> manager.logTransaction("PAY", sender.getUUID(), targetUuid, amount, "offline")
                                                .exceptionally(logError -> {
                                                    EconomyLdMod.LOGGER.warn("Failed to log an offline payment", logError);
                                                    return null;
                                                }))
                                        .thenApply(v -> OfflinePayResult.SENT)
                                        .exceptionallyCompose(deliverError -> {
                                            EconomyLdMod.LOGGER.error("Offline payment delivery failed, refunding {}", sender.getName().getString(), deliverError);
                                            return manager.give(sender.getUUID(), sender.getName().getString(), amount)
                                                    .thenApply(v -> OfflinePayResult.FAILED);
                                        });
                            });
                })
                .whenComplete((result, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null || result == null) {
                        source.sendFailure(Component.translatable("economy_ld.command.pay.error", errorMessage(error)));
                        return;
                    }
                    switch (result) {
                        case UNKNOWN_PLAYER -> source.sendFailure(Component.translatable("economy_ld.command.eco.unknown_player", targetName));
                        case SELF -> source.sendFailure(Component.translatable("economy_ld.command.pay.self"));
                        case INSUFFICIENT -> source.sendFailure(Component.translatable("economy_ld.command.pay.insufficient_funds"));
                        case FAILED -> source.sendFailure(Component.translatable("economy_ld.command.pay.error", "delivery failed"));
                        case SENT -> source.sendSuccess(() -> Component.translatable(
                                "economy_ld.command.pay.sent_offline",
                                targetName,
                                CurrencyFormatter.format(amount)
                        ), false);
                    }
                }));
    }

    private enum OfflinePayResult {
        SENT, UNKNOWN_PLAYER, SELF, INSUFFICIENT, FAILED
    }

    private static String errorMessage(Throwable error) {
        if (error instanceof CompletionException && error.getCause() != null) {
            return error.getCause().getMessage();
        }
        return error == null ? "unknown" : error.getMessage();
    }
}
