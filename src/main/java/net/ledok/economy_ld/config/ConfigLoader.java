package net.ledok.economy_ld.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.fabricmc.loader.api.FabricLoader;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.io.IOException;
import java.math.BigDecimal;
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
        JsonElement wrongKeepDays = null;
        try {
            JsonElement tree = JsonParser.parseString(Files.readString(configPath));
            wrongKeepDays = takeWrongKeepDays(tree);
            loaded = GSON.fromJson(tree, EconomyConfig.class);
        } catch (Exception e) {
            throw new ConfigException("Economy_LD config " + configPath.toAbsolutePath() + " is not valid: "
                    + e.getMessage() + " (fix or delete the file; it was left unchanged)", e);
        }
        if (loaded == null) {
            throw new ConfigException("Economy_LD config " + configPath.toAbsolutePath()
                    + " is empty (fix or delete the file; it was left unchanged)", null);
        }
        loaded.sanitize();
        if (wrongKeepDays != null) {
            logger.error("Economy_LD config {}: history.keepDays is {}, which is not a whole number of days. No old "
                    + "transactions are deleted until it is fixed; everything else runs normally.",
                    configPath.toAbsolutePath(), wrongKeepDays);
        }
        try {
            Files.createDirectories(configPath.getParent());
            Files.writeString(configPath, toJson(loaded, wrongKeepDays));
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

    /**
     * A {@code history.keepDays} that isn't a whole number must neither stop the server (it restarts unattended) nor
     * delete anything: it is replaced by 0 (keep everything) in {@code tree} and returned, so it can be reported and
     * written back as it was — with 0 in the file, the mistake would be reported once and then forgotten.
     *
     * @return the wrong value, or null when the key is fine or missing
     */
    static @Nullable JsonElement takeWrongKeepDays(JsonElement tree) {
        if (!tree.isJsonObject() || !(tree.getAsJsonObject().get("history") instanceof JsonObject history)
                || !history.has("keepDays")) {
            return null;
        }
        JsonElement value = history.get("keepDays");
        if (value instanceof JsonPrimitive primitive && !primitive.isBoolean()) {
            try {
                BigDecimal days = new BigDecimal(primitive.getAsString().trim());
                if (days.stripTrailingZeros().scale() <= 0) {
                    // Far out of int range is still a number: sanitize() bounds it.
                    history.addProperty("keepDays", days.max(BigDecimal.ZERO).min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValue());
                    return null;
                }
            } catch (NumberFormatException e) {
                // reported below
            }
        }
        history.addProperty("keepDays", 0);
        return value;
    }

    /** The config as it is written to the file, with a wrong {@code history.keepDays} put back for the admin to fix. */
    static String toJson(EconomyConfig config, @Nullable JsonElement wrongKeepDays) {
        JsonObject tree = GSON.toJsonTree(config).getAsJsonObject();
        if (wrongKeepDays != null) {
            tree.getAsJsonObject("history").add("keepDays", wrongKeepDays);
        }
        // With nulls: a dropped "keepDays": null would read as the default next time, and delete.
        return GSON.newBuilder().serializeNulls().create().toJson(tree);
    }

    private static void save(Path path, EconomyConfig config) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, toJson(config, null));
    }
}
