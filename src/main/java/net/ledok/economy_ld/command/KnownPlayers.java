package net.ledok.economy_ld.command;

import net.ledok.economy_ld.manager.EconomyManager;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Resolves a typed player name to a wallet, online players first, then the wallet table. */
final class KnownPlayers {
    private KnownPlayers() {
    }

    record Resolved(UUID uuid, String username) {
    }

    /** Fails with {@link UnknownPlayerException} when nobody by that name has a wallet. */
    static CompletableFuture<Resolved> resolve(CommandSourceStack source, String username) {
        ServerPlayer onlineMatch = source.getServer().getPlayerList().getPlayers().stream()
                .filter(player -> player.getName().getString().equalsIgnoreCase(username))
                .findFirst()
                .orElse(null);
        if (onlineMatch != null) {
            return CompletableFuture.completedFuture(new Resolved(onlineMatch.getUUID(), onlineMatch.getName().getString()));
        }
        EconomyManager manager = EconomyManager.getInstance();
        return manager.getUuidByUsername(username).thenCompose(uuidOpt -> {
            if (uuidOpt.isEmpty()) {
                return CompletableFuture.failedFuture(new UnknownPlayerException(username));
            }
            return manager.getUsernameByUuid(uuidOpt.get())
                    .thenApply(nameOpt -> new Resolved(uuidOpt.get(), nameOpt.orElse(username)));
        });
    }

    /**
     * Reports a failed command future: the friendly unknown-player line when that is the cause,
     * otherwise {@code errorKey} with the underlying message.
     */
    static void sendFailure(CommandSourceStack source, Throwable error, String username, String errorKey) {
        if (unwrap(error) instanceof UnknownPlayerException) {
            source.sendFailure(Component.translatable("economy_ld.command.eco.unknown_player", username));
        } else {
            source.sendFailure(Component.translatable(errorKey, errorMessage(error)));
        }
    }

    static String errorMessage(Throwable error) {
        Throwable cause = unwrap(error);
        return cause == null || cause.getMessage() == null ? "unknown error" : cause.getMessage();
    }

    private static Throwable unwrap(Throwable error) {
        return error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    }

    static final class UnknownPlayerException extends RuntimeException {
        UnknownPlayerException(String username) {
            super("Unknown player " + username, null, false, false);
        }
    }
}
