package net.ledok.economy_ld.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.db.EconomyDatabase;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.util.CurrencyFormatter;
import net.ledok.economy_ld.util.PermissionHelper;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collection;
import java.util.concurrent.CompletableFuture;

public final class EcoAdminCommand {
    private static final SuggestionProvider<CommandSourceStack> KNOWN_PLAYERS = CommandSuggestions.KNOWN_PLAYERS;
    /** Selectors while one is being typed, otherwise every known name, offline players included. */
    private static final SuggestionProvider<CommandSourceStack> TARGETS = (context, builder) ->
            builder.getRemaining().startsWith("@")
                    ? EntityArgument.players().listSuggestions(context, builder)
                    : KNOWN_PLAYERS.getSuggestions(context, builder);

    private EcoAdminCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("eco")
                .then(Commands.literal("give")
                        .requires(source -> PermissionHelper.check(source, "economy_ld.admin.give", 2))
                        .then(Commands.argument("targets", EntityArgument.players())
                                .suggests(TARGETS)
                                .then(Commands.argument("amount", LongArgumentType.longArg(1))
                                        .executes(ctx -> forTargets(ctx, LongArgumentType.getLong(ctx, "amount"), EcoAdminCommand::give)))))
                .then(Commands.literal("take")
                        .requires(source -> PermissionHelper.check(source, "economy_ld.admin.take", 2))
                        .then(Commands.argument("player", StringArgumentType.string())
                                .suggests(KNOWN_PLAYERS)
                                .then(Commands.argument("amount", LongArgumentType.longArg(1))
                                        .executes(ctx -> take(
                                                ctx.getSource(),
                                                StringArgumentType.getString(ctx, "player"),
                                                LongArgumentType.getLong(ctx, "amount")
                                        )))))
                .then(Commands.literal("set")
                        .requires(source -> PermissionHelper.check(source, "economy_ld.admin.set", 2))
                        .then(Commands.argument("targets", EntityArgument.players())
                                .suggests(TARGETS)
                                .then(Commands.argument("amount", LongArgumentType.longArg(0))
                                        .executes(ctx -> forTargets(ctx, LongArgumentType.getLong(ctx, "amount"), EcoAdminCommand::set)))))
                .then(Commands.literal("balance")
                        .requires(source -> PermissionHelper.check(source, "economy_ld.admin.balance", 2))
                        .then(Commands.argument("player", StringArgumentType.string())
                                .suggests(KNOWN_PLAYERS)
                                .executes(ctx -> balance(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player")
                                ))))
                .then(Commands.literal("adminmode")
                        .requires(source -> PermissionHelper.check(source, "economy_ld.admin.adminmode", 2))
                        .executes(context -> {
                            ServerPlayer player = context.getSource().getPlayerOrException();
                            boolean nowOn = EconomyManager.getInstance().toggleAdminMode(player.getUUID());
                            context.getSource().sendSuccess(() -> Component.translatable(nowOn
                                    ? "economy_ld.command.eco.adminmode.on"
                                    : "economy_ld.command.eco.adminmode.off"), false);
                            return 1;
                        }))
                .then(Commands.literal("history")
                        .requires(source -> PermissionHelper.check(source, "economy_ld.admin.history", 2))
                        .then(Commands.argument("player", StringArgumentType.string())
                                .suggests(KNOWN_PLAYERS)
                                .executes(ctx -> history(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"),
                                        10
                                ))
                                .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 50))
                                        .executes(ctx -> history(
                                                ctx.getSource(),
                                                StringArgumentType.getString(ctx, "player"),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count")
                                        )))))
                .then(Commands.literal("expired")
                        .requires(source -> PermissionHelper.check(source, "economy_ld.admin.expired", 2))
                        .then(Commands.argument("player", StringArgumentType.string())
                                .suggests(KNOWN_PLAYERS)
                                .executes(ctx -> expiredList(ctx.getSource(), StringArgumentType.getString(ctx, "player")))
                                .then(Commands.literal("restore")
                                        .executes(ctx -> expiredRestore(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "player"))))))
                .then(Commands.literal("reload")
                        .requires(source -> PermissionHelper.check(source, "economy_ld.admin.reload", 2))
                        .executes(ctx -> reload(ctx.getSource()))));
    }

    private static int history(CommandSourceStack source, String username, int count) {
        KnownPlayers.resolve(source, username)
                .thenCompose(target -> EconomyManager.getInstance().getTransactionHistory(target.uuid(), count))
                .whenComplete((entries, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        KnownPlayers.sendFailure(source, error, username, "economy_ld.command.eco.history.error");
                        return;
                    }
                    if (entries.isEmpty()) {
                        source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.history.empty", username), false);
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.history.header", username, entries.size()), false);
                    java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter
                            .ofPattern("dd.MM HH:mm")
                            .withZone(java.time.ZoneId.systemDefault());
                    for (var entry : entries) {
                        String when = fmt.format(java.time.Instant.ofEpochSecond(entry.timestamp()));
                        String from = entry.fromName() == null ? "—" : entry.fromName();
                        String to = entry.toName() == null ? "—" : entry.toName();
                        String note = entry.note() == null ? "" : " (" + entry.note() + ")";
                        source.sendSuccess(() -> Component.literal(
                                "[" + when + "] " + entry.type() + ": " + from + " → " + to + " " +
                                        CurrencyFormatter.format(entry.amount()) + note
                        ), false);
                    }
                }));
        return 1;
    }

    /**
     * Runs a by-name handler for every player a selector matched. A plain name that matches nobody
     * online falls back to the wallet table, so offline players are reachable by name.
     */
    private static int forTargets(CommandContext<CommandSourceStack> ctx, long amount, NamedHandler handler)
            throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        if (!EconomyManager.getInstance().isAcceptingActions()) { // audit L3: the server is stopping
            source.sendFailure(Component.translatable("economy_ld.toast.stopping.body"));
            return 0;
        }
        Collection<ServerPlayer> targets;
        try {
            targets = EntityArgument.getPlayers(ctx, "targets");
        } catch (CommandSyntaxException e) {
            String raw = rawArgument(ctx, "targets");
            if (raw != null && raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                raw = raw.substring(1, raw.length() - 1);
            }
            if (raw == null || raw.isEmpty() || raw.startsWith("@") || raw.contains("-")) {
                throw e;
            }
            handler.run(source, KnownPlayers.resolve(source, raw), raw, amount);
            return 1;
        }
        for (ServerPlayer target : targets) {
            String name = target.getName().getString();
            handler.run(source, CompletableFuture.completedFuture(new KnownPlayers.Resolved(target.getUUID(), name)), name, amount);
        }
        return targets.size();
    }

    @FunctionalInterface
    private interface NamedHandler {
        void run(CommandSourceStack source, CompletableFuture<KnownPlayers.Resolved> target, String username, long amount);
    }

    private static String rawArgument(CommandContext<CommandSourceStack> ctx, String name) {
        for (ParsedCommandNode<CommandSourceStack> node : ctx.getNodes()) {
            if (node.getNode().getName().equals(name)) {
                return node.getRange().get(ctx.getInput());
            }
        }
        return null;
    }

    private static void give(CommandSourceStack source, CompletableFuture<KnownPlayers.Resolved> resolved, String username, long amount) {
        EconomyManager manager = EconomyManager.getInstance();
        // Refused, not clamped, when the wallet would go over the cap (audit L8).
        resolved.thenCompose(target -> manager.giveWithinCap(target.uuid(), target.username(), amount)
                        .thenCompose(added -> Boolean.TRUE.equals(added)
                                ? logQuietly("ADMIN_GIVE", null, target.uuid(), target.username(), amount, source).thenApply(v -> target)
                                : CompletableFuture.completedFuture((KnownPlayers.Resolved) null)))
                .whenComplete((target, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        KnownPlayers.sendFailure(source, error, username, "economy_ld.command.eco.give.error");
                        return;
                    }
                    if (target == null) {
                        source.sendFailure(Component.translatable("economy_ld.command.eco.give.over_cap", username,
                                CurrencyFormatter.format(EconomyDatabase.MAX_BALANCE)));
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.give.success",
                            CurrencyFormatter.format(amount), target.username()), true);
                }));
    }

    /**
     * The balance change has already committed, so a failed log line must not report the command as failed:
     * an admin who retries would give twice.
     */
    private static CompletableFuture<Void> logQuietly(String type, java.util.UUID from, java.util.UUID to, String username,
                                                      long amount, CommandSourceStack source) {
        return EconomyManager.getInstance()
                .logTransaction(type, from, to, amount, "by " + source.getTextName())
                .exceptionally(e -> {
                    EconomyLdMod.LOGGER.warn("Failed to log {} for {}", type, username, e);
                    return null;
                });
    }

    private static int take(CommandSourceStack source, String username, long amount) {
        if (!EconomyManager.getInstance().isAcceptingActions()) { // audit L3: the server is stopping
            source.sendFailure(Component.translatable("economy_ld.toast.stopping.body"));
            return 0;
        }
        EconomyManager manager = EconomyManager.getInstance();
        KnownPlayers.resolve(source, username).thenCompose(target -> manager.take(target.uuid(), target.username(), amount)
                        .thenCompose(success -> Boolean.TRUE.equals(success)
                                ? logQuietly("ADMIN_TAKE", target.uuid(), null, target.username(), amount, source).thenApply(v -> success)
                                : CompletableFuture.completedFuture(success)))
                .whenComplete((success, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        KnownPlayers.sendFailure(source, error, username, "economy_ld.command.eco.take.error");
                        return;
                    }
                    if (!success) {
                        source.sendFailure(Component.translatable("economy_ld.command.eco.take.insufficient", username));
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.take.success", CurrencyFormatter.format(amount), username), true);
                }));
        return 1;
    }

    private static void set(CommandSourceStack source, CompletableFuture<KnownPlayers.Resolved> resolved, String username, long amount) {
        if (amount > EconomyDatabase.MAX_BALANCE) {
            source.sendFailure(Component.translatable("economy_ld.command.eco.set.over_cap",
                    CurrencyFormatter.format(EconomyDatabase.MAX_BALANCE)));
            return;
        }
        EconomyManager manager = EconomyManager.getInstance();
        resolved.thenCompose(target -> manager.set(target.uuid(), target.username(), amount)
                        .thenCompose(v -> logQuietly("ADMIN_SET", null, target.uuid(), target.username(), amount, source))
                        .thenApply(v -> target))
                .whenComplete((target, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        KnownPlayers.sendFailure(source, error, username, "economy_ld.command.eco.set.error");
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.set.success",
                            target.username(), CurrencyFormatter.format(amount)), true);
                }));
    }

    private static int balance(CommandSourceStack source, String username) {
        EconomyManager.getInstance().getBalanceByUsername(username)
                .whenComplete((balanceOpt, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        source.sendFailure(Component.translatable("economy_ld.command.eco.balance.error", username));
                        return;
                    }
                    if (balanceOpt.isEmpty()) {
                        source.sendFailure(Component.translatable("economy_ld.command.eco.balance.no_wallet", username));
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable(
                            "economy_ld.command.eco.balance.success",
                            username,
                            CurrencyFormatter.format(balanceOpt.getAsLong())
                    ), false);
                }));
        return 1;
    }

    /** The items of a player's mail that expired unclaimed and can still be mailed back (audit M1). */
    private static int expiredList(CommandSourceStack source, String username) {
        KnownPlayers.resolve(source, username)
                .thenCompose(target -> EconomyManager.getInstance().mailDatabase()
                        .listExpiredMailItems(target.uuid(), false, 20))
                .whenComplete((items, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        KnownPlayers.sendFailure(source, error, username, "economy_ld.command.eco.expired.error");
                        return;
                    }
                    if (items.isEmpty()) {
                        source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.expired.empty", username), false);
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.expired.header", username,
                            items.size()), false);
                    java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter
                            .ofPattern("dd.MM HH:mm")
                            .withZone(java.time.ZoneId.systemDefault());
                    for (var item : items) {
                        String when = fmt.format(java.time.Instant.ofEpochSecond(item.expiredAt()));
                        Component name = itemName(source, item.itemNbt());
                        source.sendSuccess(() -> Component.literal("[" + when + "] " + (item.mailId() < 0 ? "shop stock" : "mail #" + item.mailId()) + ": "
                                + item.count() + " × ").append(name), false);
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.expired.hint", username), false);
                }));
        return 1;
    }

    private static int expiredRestore(CommandSourceStack source, String username) {
        if (!EconomyManager.getInstance().isAcceptingActions()) {
            source.sendFailure(Component.translatable("economy_ld.toast.stopping.body"));
            return 0;
        }
        KnownPlayers.resolve(source, username)
                .thenCompose(target -> EconomyManager.getInstance().mailDatabase().restoreExpiredMailItems(target.uuid()))
                .whenComplete((sent, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        KnownPlayers.sendFailure(source, error, username, "economy_ld.command.eco.expired.error");
                        return;
                    }
                    if (sent == 0) {
                        source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.expired.empty", username), false);
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.expired.restored", sent,
                            username), true);
                }));
        return 1;
    }

    /** A kept item's name for the list; its stored text when it can't be read (its mod is missing). */
    private static Component itemName(CommandSourceStack source, String encoded) {
        try {
            net.minecraft.world.item.ItemStack stack = net.ledok.economy_ld.util.ItemStackSerializationUtil
                    .fromBase64(encoded, source.getServer().registryAccess());
            if (stack != null && !stack.isEmpty()) {
                return stack.getHoverName();
            }
        } catch (RuntimeException ignored) {
            // shown as unreadable below
        }
        return Component.translatable("economy_ld.command.eco.expired.unreadable");
    }

    private static int reload(CommandSourceStack source) {
        EconomyManager.getInstance().reloadConfig()
                .whenComplete((ignored, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        // The file name and the JSON error (line and column), so the admin knows what to fix.
                        Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                                ? error.getCause() : error;
                        source.sendFailure(Component.translatable("economy_ld.command.eco.reload.error_detail",
                                String.valueOf(cause.getMessage())));
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.eco.reload.success"), true);
                }));
        return 1;
    }
}
