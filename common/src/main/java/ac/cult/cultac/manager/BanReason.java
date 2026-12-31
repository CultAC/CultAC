package ac.cult.cultac.manager;

import ac.cult.cultac.utils.anticheat.LogThrottle;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.net.URI;
import java.net.URISyntaxException;
import org.jetbrains.annotations.Nullable;

/**
 * What the cloud service bans a player for, as staff are told it and the player never is: the name of the
 * {@code group} of checks, and the web pages of the player and of the replay, null for none.
 */
public record BanReason(String group, @Nullable String player, @Nullable String replay) {
    static final int MAX_NAME = 64;
    private static final int MAX_URL = 512;
    private static final String UNNAMED = "Cloud";

    /** What the service's {@code ban} tells; {@code fallback} is the group's name where it tells none. */
    public static BanReason read(JsonObject ban, String fallback) {
        String group = name(ban.get("group"));
        if (group == null) group = name(fallback);
        return new BanReason(group == null ? UNNAMED : group, url(ban.get("link")), url(ban.get("evidence")));
    }

    private static @Nullable String name(@Nullable JsonElement value) {
        return value instanceof JsonPrimitive text && text.isString() ? name(text.getAsString()) : null;
    }

    private static @Nullable String name(String value) {
        String line = LogThrottle.oneLine(value.strip(), MAX_NAME);
        return line.isEmpty() ? null : line;
    }

    /** An https address that can stand inside a chat click and a Discord link. */
    private static @Nullable String url(@Nullable JsonElement value) {
        if (!(value instanceof JsonPrimitive text) || !text.isString()) return null;
        String url = text.getAsString();
        if (url.length() > MAX_URL || !url.startsWith("https://")) return null;
        if (!url.chars().allMatch(c -> c > ' ' && c < 0x7f && "()<>[]\"'\\`".indexOf(c) < 0)) return null;
        try {
            return new URI(url).getHost() == null ? null : url;
        } catch (URISyntaxException unusable) {
            return null;
        }
    }
}
