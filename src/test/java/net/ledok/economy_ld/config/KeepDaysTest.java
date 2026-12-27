package net.ledok.economy_ld.config;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** history.keepDays: a typo must neither stop an unattended restart nor delete the log. */
class KeepDaysTest {
    private static EconomyConfig read(JsonElement tree) {
        EconomyConfig config = new Gson().fromJson(tree, EconomyConfig.class);
        config.sanitize();
        return config;
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"forty\"", "forty", "\"\"", "40.5", "\"40 days\"", "true", "null", "[40]", "{}", "NaN"})
    void aWrongValueKeepsEverythingAndStaysInTheFile(String written) {
        JsonElement tree = JsonParser.parseString("{\"history\": {\"keepDays\": " + written + "}, \"mail\": {\"maxItems\": 5}}");
        JsonElement wrong = ConfigLoader.takeWrongKeepDays(tree);
        assertNotNull(wrong, written);
        EconomyConfig config = read(tree);
        assertEquals(0, config.history.keepDays);
        assertEquals(5, config.mail.maxItems, "the other keys still apply");

        // Written back unchanged, so the next start reports it again and still deletes nothing.
        JsonElement again = JsonParser.parseString(ConfigLoader.toJson(config, wrong));
        assertEquals(wrong, ConfigLoader.takeWrongKeepDays(again));
        assertEquals(0, read(again).history.keepDays);
    }

    @ParameterizedTest
    @CsvSource({"40, 40", "0, 0", "-3, 0", "1, 7", "\"90\", 90", "40.0, 40", "99999999999, 3650", "-99999999999, 0"})
    void aNumberIsBounded(String written, int days) {
        JsonElement tree = JsonParser.parseString("{\"history\": {\"keepDays\": " + written + "}}");
        assertNull(ConfigLoader.takeWrongKeepDays(tree));
        assertEquals(days, read(tree).history.keepDays);
    }

    @Test
    void anOlderConfigGetsTheDefault() {
        JsonElement tree = JsonParser.parseString("{\"mail\": {\"maxItems\": 5}}");
        assertNull(ConfigLoader.takeWrongKeepDays(tree));
        assertEquals(40, read(tree).history.keepDays);
        assertEquals(40, JsonParser.parseString(ConfigLoader.toJson(read(tree), null)).getAsJsonObject()
                .getAsJsonObject("history").get("keepDays").getAsInt());
    }
}
