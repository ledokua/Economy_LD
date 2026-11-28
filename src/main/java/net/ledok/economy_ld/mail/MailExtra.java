package net.ledok.economy_ld.mail;

/**
 * Something other than items and coins that a mail carries for another mod to hand out — Eden_LD's wardrobe unlocks,
 * for instance ({@code eden_ld:wardrobe} with {@code theme:eden_ld:dark}). Economy_LD only stores it and asks the
 * {@link MailExtraHandler} registered for {@code type} ({@link EconomyMail#registerExtra}) whether it can be claimed,
 * and to give it; {@code data} means whatever that handler says.
 *
 * @param type the handler's id, namespaced by the mod that registers it ({@code mymod:thing}), at most
 *             {@link #MAX_TYPE} characters
 * @param data the handler's own value, at most {@link #MAX_DATA} characters
 */
public record MailExtra(String type, String data) {

    public static final int MAX_TYPE = 64;
    public static final int MAX_DATA = 512;

    public MailExtra {
        type = type == null ? "" : type.strip();
        data = data == null ? "" : data;
        if (type.isEmpty() || type.length() > MAX_TYPE) {
            throw new IllegalArgumentException("A mail extra needs a type of 1-" + MAX_TYPE + " characters: " + type);
        }
        if (data.length() > MAX_DATA) {
            throw new IllegalArgumentException("A mail extra's data is longer than " + MAX_DATA + " characters");
        }
    }
}
