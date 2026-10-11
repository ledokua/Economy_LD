package net.ledok.economy_ld.mail;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A mail's words, one of two shapes:
 * <ul>
 *   <li><b>written</b> (staff mail): a title and a Markdown body per language, and which language
 *   is the default — each reader gets their own language, else the default;</li>
 *   <li><b>translated</b> (automatic mail): lang keys for the title and body and their values,
 *   translated by each reader's game like any other text.</li>
 * </ul>
 * Stored as JSON in the {@code mail.content} column.
 */
public record MailContent(@Nullable String defaultLanguage, Map<String, Text> texts,
                          @Nullable String titleKey, @Nullable String bodyKey, List<String> args) {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** One language's title and Markdown body. */
    public record Text(String title, String body) {
    }

    public MailContent {
        texts = texts == null ? Map.of() : Map.copyOf(texts);
        args = args == null ? List.of() : List.copyOf(args);
    }

    /** Staff mail: {@code texts} by language code ({@code en_us}, {@code uk_ua}…). */
    public static MailContent written(String defaultLanguage, Map<String, Text> texts) {
        return new MailContent(defaultLanguage, new LinkedHashMap<>(texts), null, null, List.of());
    }

    /** Automatic mail: lang keys (the body may be null) and the values they take. */
    public static MailContent translated(String titleKey, @Nullable String bodyKey, List<String> args) {
        return new MailContent(null, Map.of(), titleKey, bodyKey, args);
    }

    public boolean isTranslated() {
        return titleKey != null;
    }

    /** The written text for a reader's language, else the default, else any; null for translated mail. */
    @Nullable
    public Text forLanguage(String language) {
        if (texts.isEmpty()) {
            return null;
        }
        Text exact = texts.get(language);
        if (exact != null) {
            return exact;
        }
        Text fallback = defaultLanguage == null ? null : texts.get(defaultLanguage);
        return fallback != null ? fallback : texts.values().iterator().next();
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public static MailContent fromJson(String json) {
        try {
            MailContent content = GSON.fromJson(json, MailContent.class);
            return content != null ? new MailContent(content.defaultLanguage, content.texts, content.titleKey,
                    content.bodyKey, content.args) : translated("economy_ld.mail.title.external", null, List.of());
        } catch (JsonSyntaxException e) {
            return translated("economy_ld.mail.title.external", null, List.of());
        }
    }
}
