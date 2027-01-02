package net.ledok.economy_ld.data;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Data files the code relies on. */
class ResourcesTest {
    private static JsonObject json(String path) throws IOException {
        try (InputStream in = ResourcesTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path + " is missing");
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void machinesCantBreakOrMoveShops() throws IOException {
        for (String tag : List.of("/data/create/tags/block/non_breakable.json", "/data/create/tags/block/non_movable.json",
                "/data/c/tags/block/relocation_not_supported.json")) {
            String values = json(tag).get("values").toString();
            assertTrue(values.contains("\"economy_ld:shop_block\"") && values.contains("\"economy_ld:admin_shop_block\""), tag);
        }
    }

    /** Minecraft fills only %s (and %1$s) in translations; anything else shows the raw line. */
    @Test
    void translationsUseOnlyPlaceholdersMinecraftFills() throws IOException {
        TreeSet<String> bad = new TreeSet<>();
        for (String lang : List.of("en_us", "uk_ua")) {
            for (var entry : json("/assets/economy_ld/lang/" + lang + ".json").entrySet()) {
                if (entry.getValue().getAsString().replaceAll("%(\\d+\\$)?s|%%", "").matches("(?s).*%[\\d$.]*[a-zA-Z].*")) {
                    bad.add(lang + " " + entry.getKey());
                }
            }
        }
        assertEquals(new TreeSet<String>(), bad);
    }
}
