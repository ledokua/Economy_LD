package net.ledok.economy_ld.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.ledok.economy_ld.EconomyLdMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Per-player client settings in {@code config/economy_ld-client.json}, separate from the server config.
 * Read once on first use, written whenever a setting changes in game.
 */
public final class EcoClientConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("economy_ld-client.json");
    private static EcoClientConfig instance;

    /** The look of every Economy screen and toast: {@code "parchment"} (light) or {@code "vanilla"} (dark). */
    public String theme = "parchment";

    public static synchronized EcoClientConfig get() {
        if (instance == null) {
            instance = load();
        }
        return instance;
    }

    public boolean darkTheme() {
        return "vanilla".equalsIgnoreCase(theme);
    }

    public void darkTheme(boolean dark) {
        theme = dark ? "vanilla" : "parchment";
        save();
    }

    private static EcoClientConfig load() {
        EcoClientConfig config = null;
        try {
            if (Files.exists(FILE)) {
                config = GSON.fromJson(Files.readString(FILE), EcoClientConfig.class);
            }
        } catch (Exception e) {
            EconomyLdMod.LOGGER.warn("Could not read {}; using defaults", FILE, e);
        }
        if (config == null) {
            config = new EcoClientConfig();
        }
        if (config.theme == null) {
            config.theme = "parchment";
        }
        config.save();
        return config;
    }

    private void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(this));
        } catch (IOException e) {
            EconomyLdMod.LOGGER.warn("Could not write {}", FILE, e);
        }
    }
}
