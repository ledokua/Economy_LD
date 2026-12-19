package net.ledok.economy_ld.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.item.Coins;
import net.ledok.economy_ld.util.CurrencyFormatter;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** {@code /withdraw <amount>} turns balance into coins; {@code /deposit} turns every carried coin back. */
public final class CoinCommand {
    private CoinCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("withdraw")
                .then(Commands.argument("amount", LongArgumentType.longArg(1))
                        .executes(ctx -> withdraw(ctx.getSource(), LongArgumentType.getLong(ctx, "amount")))));
        dispatcher.register(Commands.literal("deposit")
                .executes(ctx -> deposit(ctx.getSource())));
    }

    private static int withdraw(CommandSourceStack source, long amount) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.translatable("economy_ld.command.coins.players_only"));
            return 0;
        }
        Coins.WithdrawResult result = Coins.withdraw(player, amount, (success, error) -> {
            if (error != null) {
                EconomyLdMod.LOGGER.error("Coin withdrawal of {} for {} failed", amount, player.getName().getString(), error);
                source.sendFailure(Component.translatable("economy_ld.command.withdraw.error"));
            } else if (!success) {
                source.sendFailure(Component.translatable("economy_ld.command.pay.insufficient_funds"));
            } else {
                source.sendSuccess(() -> Component.translatable("economy_ld.command.withdraw.success",
                        CurrencyFormatter.format(amount)), false);
            }
        });
        if (result == Coins.WithdrawResult.NO_SPACE) {
            source.sendFailure(Component.translatable("economy_ld.command.withdraw.no_space",
                    String.format(java.util.Locale.ROOT, "%,d", Coins.coinCount(Coins.breakdown(amount)))));
            return 0;
        }
        return 1;
    }

    private static int deposit(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.translatable("economy_ld.command.coins.players_only"));
            return 0;
        }
        if (!net.ledok.economy_ld.manager.EconomyManager.getInstance().isAcceptingActions()) {
            source.sendFailure(Component.translatable("economy_ld.toast.stopping.body"));
            return 0;
        }
        if (player.isCreative()) {
            source.sendFailure(Component.translatable("economy_ld.coin.toast.creative.body"));
            return 0;
        }
        if (Coins.depositAll(player) == 0L) {
            source.sendFailure(Component.translatable("economy_ld.command.deposit.none"));
            return 0;
        }
        return 1;
    }
}
