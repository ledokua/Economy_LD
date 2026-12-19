package net.ledok.economy_ld.manager;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Transaction type and note as stored: type upper-cased and cut to the column's 16 characters, note to 255. */
class LogFieldsTest {
    @Test
    void typeIsNormalized() {
        assertEquals("RAID_REWARD", EconomyManager.logType(" raid_reward "));
        assertEquals("ABCDEFGHIJKLMNOP", EconomyManager.logType("abcdefghijklmnopqrstuv"));
        assertEquals("EXTERNAL", EconomyManager.logType(null));
        assertEquals("EXTERNAL", EconomyManager.logType("  "));
    }

    @Test
    void noteIsCut() {
        assertNull(EconomyManager.logNote(null));
        assertEquals(255, EconomyManager.logNote("x".repeat(300)).length());
        assertEquals("short", EconomyManager.logNote("short"));
    }
}
