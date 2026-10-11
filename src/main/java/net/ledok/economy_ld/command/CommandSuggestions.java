package net.ledok.economy_ld.command;

import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.economy_ld.manager.EconomyManager;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;

import java.util.LinkedHashSet;
import java.util.Set;

public final class CommandSuggestions {
    /** Suggests online players plus every username known to the wallet database. */
    public static final SuggestionProvider<CommandSourceStack> KNOWN_PLAYERS = (context, builder) -> {
        Set<String> names = new LinkedHashSet<>();
        context.getSource().getServer().getPlayerList().getPlayers()
                .forEach(player -> names.add(player.getName().getString()));
        return EconomyManager.getInstance().getAllUsernames()
                .handle((known, error) -> {
                    if (error == null && known != null) {
                        names.addAll(known);
                    }
                    return SharedSuggestionProvider.suggest(names, builder).join();
                });
    };

    private CommandSuggestions() {
    }
}
