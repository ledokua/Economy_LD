package net.ledok.economy_ld.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ConfigLoader {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "economy_ld.json";

    private ConfigLoader() {
    }

    /** The config file can't be read or isn't valid JSON; the message names the file and the error. */
    public static final class ConfigException extends RuntimeException {
        public ConfigException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Reads the config: a missing file is created with the defaults; an existing one is read, sanitized and
     * written back normalized. A file that can't be read or parsed is never replaced with defaults — fees,
     * taxes, the anti-farm cap and the database file would silently change — so this throws instead, and the
     * broken file stays as it is for the admin to fix.
     *
     * @throws ConfigException when the file exists but can't be read or isn't valid config JSON
     */
    public static EconomyConfig load(Logger logger) {
        Path configPath = FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        if (Files.notExists(configPath)) {
            EconomyConfig defaults = new EconomyConfig();
            defaults.sanitize();
            try {
                save(configPath, defaults);
                logger.info("Created default config at {}", configPath);
            } catch (IOException e) {
                logger.warn("Couldn't write the default config to {}", configPath, e);
            }
            return defaults;
        }

        EconomyConfig loaded;
        try {
            String json = Files.readString(configPath);
            loaded = GSON.fromJson(json, EconomyConfig.class);
        } catch (Exception e) {
            throw new ConfigException("Economy_LD config " + configPath.toAbsolutePath() + " is not valid: "
                    + e.getMessage() + " (fix or delete the file; it was left unchanged)", e);
        }
        if (loaded == null) {
            throw new ConfigException("Economy_LD config " + configPath.toAbsolutePath()
                    + " is empty (fix or delete the file; it was left unchanged)", null);
        }
        loaded.sanitize();
        try {
            save(configPath, loaded);
        } catch (IOException e) {
            logger.warn("Couldn't write the normalized config back to {}", configPath, e);
        }
        return loaded;
    }

    /**
     * {@link #load} for mod initialization, before any database is open: a broken file logs the error and
     * gives the defaults (the file is left unchanged), since a server start loads it again with {@link #load}
     * and refuses to open a database with a broken config.
     */
    public static EconomyConfig loadOrDefaults(Logger logger) {
        try {
            return load(logger);
        } catch (ConfigException e) {
            logger.error("{}. Using defaults until a server starts; the server will refuse to start with it.",
                    e.getMessage(), e);
            EconomyConfig fallback = new EconomyConfig();
            fallback.sanitize();
            return fallback;
        }
    }

    private static void save(Path path, EconomyConfig config) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, GSON.toJson(config));
    }
}
