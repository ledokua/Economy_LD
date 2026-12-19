package net.ledok.economy_ld.db;

import net.fabricmc.loader.api.FabricLoader;
import net.ledok.economy_ld.config.EconomyConfig;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;

public final class DatabaseFactory {
    private DatabaseFactory() {
    }

    /** As {@link #create(EconomyConfig, ExecutorService, MinecraftServer)} without a server: the game directory. */
    public static EconomyDatabase create(EconomyConfig config, ExecutorService executor) {
        return create(config, executor, null);
    }

    /** Opens the SQLite database at {@link #sqlitePath} for this server. */
    public static EconomyDatabase create(EconomyConfig config, ExecutorService executor, @Nullable MinecraftServer server) {
        return new SqliteEconomyDatabase(sqlitePath(config, server), executor);
    }

    /**
     * Where {@code sqlite.file} lives: an absolute path as it is; a relative one against the world folder in single
     * player (an integrated server — each world keeps its own balances, shops and mail, audit L14), and against the
     * game directory on a dedicated server (unchanged) or without a server.
     */
    public static Path sqlitePath(EconomyConfig config, @Nullable MinecraftServer server) {
        boolean integrated = server != null && !server.isDedicatedServer();
        return resolve(config.sqlite.file, FabricLoader.getInstance().getGameDir(), integrated,
                integrated ? server.getWorldPath(LevelResource.ROOT) : null);
    }

    /** {@link #sqlitePath}'s rule, without the game: {@code worldDir} is used only when {@code integrated}. */
    static Path resolve(String file, Path gameDir, boolean integrated, @Nullable Path worldDir) {
        Path configured = Path.of(file);
        if (configured.isAbsolute()) {
            return configured;
        }
        if (integrated && worldDir != null) {
            return worldDir.resolve(configured).toAbsolutePath().normalize();
        }
        return gameDir.resolve(file);
    }
}
