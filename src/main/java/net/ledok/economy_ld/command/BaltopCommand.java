package net.ledok.economy_ld.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.util.CurrencyFormatter;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

public final class BaltopCommand {
    private static final int DEFAULT_COUNT = 10;

    private BaltopCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("baltop")
                .executes(ctx -> execute(ctx.getSource(), DEFAULT_COUNT))
                .then(Commands.argument("count", IntegerArgumentType.integer(1, 25))
                        .executes(ctx -> execute(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "count")))));
    }

    private static int execute(CommandSourceStack source, int count) {
        EconomyManager.getInstance().getTopBalances(count)
                .whenComplete((top, error) -> EconomyManager.onServer(source.getServer(), () -> {
                    if (error != null) {
                        source.sendFailure(Component.translatable("economy_ld.command.baltop.error"));
                        return;
                    }
                    if (top.isEmpty()) {
                        source.sendSuccess(() -> Component.translatable("economy_ld.command.baltop.empty"), false);
                        return;
                    }
                    source.sendSuccess(() -> Component.translatable("economy_ld.command.baltop.header", top.size()), false);
                    int rank = 1;
                    for (var entry : top) {
                        int r = rank++;
                        source.sendSuccess(() -> Component.translatable(
                                "economy_ld.command.baltop.row",
                                r,
                                entry.username(),
                                CurrencyFormatter.format(entry.balance())
                        ), false);
                    }
                }));
        return 1;
    }
}
