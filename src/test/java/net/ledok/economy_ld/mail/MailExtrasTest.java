package net.ledok.economy_ld.mail;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MailExtrasTest {

    @Test
    void noExtrasIsAnEmptyColumn() {
        assertEquals("", MailExtras.toJson(List.of()));
        assertTrue(MailExtras.fromJson("").isEmpty());
        assertTrue(MailExtras.fromJson(null).isEmpty());
    }

    @Test
    void roundTrip() {
        List<MailExtra> extras = List.of(new MailExtra("eden_ld:wardrobe", "theme:eden_ld:dark"),
                new MailExtra("eden_ld:wardrobe", "title:beta \"autumn\" 2026"), new MailExtra("mymod:x", ""));
        assertEquals(extras, MailExtras.fromJson(MailExtras.toJson(extras)));
    }

    @Test
    void brokenValuesLoseNothingElse() {
        assertTrue(MailExtras.fromJson("not json").isEmpty());
        assertTrue(MailExtras.fromJson("{\"type\":\"a:b\"}").isEmpty());
        List<MailExtra> read = MailExtras.fromJson(
                "[{\"type\":\"a:b\",\"data\":\"1\"}, 5, {\"data\":\"no type\"}, {\"type\":\"\"}, {\"type\":\"c:d\"}]");
        assertEquals(List.of(new MailExtra("a:b", "1"), new MailExtra("c:d", "")), read);
    }

    @Test
    void typeAndDataAreBounded() {
        assertThrows(IllegalArgumentException.class, () -> new MailExtra(" ", "x"));
        assertThrows(IllegalArgumentException.class, () -> new MailExtra("a".repeat(MailExtra.MAX_TYPE + 1), ""));
        assertThrows(IllegalArgumentException.class, () -> new MailExtra("a:b", "x".repeat(MailExtra.MAX_DATA + 1)));
    }
}
