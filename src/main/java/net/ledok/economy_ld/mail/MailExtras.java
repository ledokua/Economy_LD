package net.ledok.economy_ld.mail;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * A mail's {@link MailExtra}s as stored in the {@code mail.extras} column: a JSON array of {@code {"type", "data"}}
 * objects, or an empty string for none (what every mail written before 1.0.8 has). Plain Java, so it is unit-tested.
 */
public final class MailExtras {

    private static final Gson GSON = new Gson();

    private MailExtras() {
    }

    public static String toJson(List<MailExtra> extras) {
        if (extras.isEmpty()) {
            return "";
        }
        JsonArray array = new JsonArray();
        for (MailExtra extra : extras) {
            JsonObject object = new JsonObject();
            object.addProperty("type", extra.type());
            object.addProperty("data", extra.data());
            array.add(object);
        }
        return GSON.toJson(array);
    }

    /**
     * The extras in a stored value; empty for none or a value that isn't an array. An entry that can't be read is
     * skipped rather than losing the whole mail (its type is then simply missing).
     */
    public static List<MailExtra> fromJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (JsonParseException e) {
            return List.of();
        }
        if (!root.isJsonArray()) {
            return List.of();
        }
        List<MailExtra> extras = new ArrayList<>();
        for (JsonElement element : root.getAsJsonArray()) {
            try {
                JsonObject object = element.getAsJsonObject();
                JsonElement data = object.get("data");
                extras.add(new MailExtra(object.get("type").getAsString(),
                        data == null || data.isJsonNull() ? "" : data.getAsString()));
            } catch (RuntimeException e) {
                // Not an object, no type, too long: skipped.
            }
        }
        return List.copyOf(extras);
    }
}
