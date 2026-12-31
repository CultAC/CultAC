package ac.cult.cultac.manager.config.managed;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * {@code config-rules.json}: the type and limits of each setting the website may set, when a server takes a change up,
 * and the keys that never leave a server. The cloud service holds the same file byte for byte, and no type or limit of a
 * setting is written anywhere else. A setting this build has no default for is none of its settings.
 */
public final class ConfigRules {
    static final String RESOURCE = "/config-rules.json";

    public enum Type {
        SWITCH,
        NUMBER,
        TEXT,
        MESSAGE,
        COLOR,
        URL,
        LIST,
        CHOICE,
        /** The build a proxy starts on; the loader reads it before the plugin runs. */
        BUILD
    }

    /**
     * One setting's rule.
     *
     * @param off a value beside the range that turns the setting off, or null
     * @param pattern whether the text, or each entry of the list, is a regular expression
     * @param applies when a server takes a change up: {@code now}, or at the next {@code join}, {@code restart} or
     *     {@code start}
     */
    public record Rule(
            Type type,
            @Nullable Double min,
            @Nullable Double max,
            @Nullable Object off,
            boolean whole,
            List<String> choices,
            boolean pattern,
            String applies) {}

    /** The longest text and pattern, the most entries of a list, and the longest command. */
    public record Limits(int text, int pattern, int entries, int command) {}

    private static final class Loaded {
        static final ConfigRules RULES = read();
    }

    private final String sha;
    private final Limits limits;
    private final Map<String, Rule> settings;
    private final Set<String> serverOnly;
    private final Set<String> notManaged;

    private ConfigRules(String sha, JsonObject file) {
        this.sha = sha;
        JsonObject limits = file.getAsJsonObject("limits");
        this.limits = new Limits(
                limits.get("text").getAsInt(),
                limits.get("pattern").getAsInt(),
                limits.get("entries").getAsInt(),
                limits.get("command").getAsInt());
        Map<String, Rule> settings = new LinkedHashMap<>();
        file.getAsJsonObject("settings").entrySet().forEach(setting -> {
            if (ServerFiles.hasDefault(setting.getKey()))
                settings.put(setting.getKey(), rule(setting.getValue().getAsJsonObject()));
        });
        this.settings = Collections.unmodifiableMap(settings);
        this.serverOnly = keys(file.getAsJsonObject("serverOnly"));
        Set<String> notManaged = new HashSet<>(keys(file.getAsJsonObject("internal")));
        notManaged.addAll(keys(file.getAsJsonObject("notManaged")));
        this.notManaged = Set.copyOf(notManaged);
    }

    public static ConfigRules get() {
        return Loaded.RULES;
    }

    private static ConfigRules read() {
        try (InputStream in = ConfigRules.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException(RESOURCE + " is missing from the jar");
            byte[] bytes = in.readAllBytes();
            return new ConfigRules(
                    ConfigValues.sha256(bytes),
                    JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8))
                            .getAsJsonObject());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static Rule rule(JsonObject rule) {
        JsonElement off = rule.get("off");
        List<String> choices = new ArrayList<>();
        if (rule.has("choices"))
            for (JsonElement choice : rule.getAsJsonArray("choices")) choices.add(choice.getAsString());
        return new Rule(
                Type.valueOf(rule.get("type").getAsString().toUpperCase(Locale.ROOT)),
                rule.has("min") ? rule.get("min").getAsDouble() : null,
                rule.has("max") ? rule.get("max").getAsDouble() : null,
                off == null ? null : ConfigValues.read(off),
                rule.has("whole") && rule.get("whole").getAsBoolean(),
                List.copyOf(choices),
                rule.has("pattern") && rule.get("pattern").getAsBoolean(),
                rule.get("applies").getAsString());
    }

    private static Set<String> keys(JsonObject byFile) {
        Set<String> keys = new HashSet<>();
        for (Map.Entry<String, JsonElement> file : byFile.entrySet())
            for (JsonElement key : file.getValue().getAsJsonArray()) keys.add(key.getAsString());
        return Set.copyOf(keys);
    }

    /** The hex SHA-256 of the file. */
    public String sha() {
        return sha;
    }

    public Limits limits() {
        return limits;
    }

    /** The rule of the setting {@code key}; null when the website or this build has no such setting. */
    public @Nullable Rule rule(String key) {
        return settings.get(key);
    }

    /** The settings of this build the website may set. */
    public Set<String> settings() {
        return settings.keySet();
    }

    /** Whether {@code key} is a password, key, token, address or other value that never leaves a server. */
    public boolean serverOnly(String key) {
        return serverOnly.contains(key);
    }

    Set<String> serverOnly() {
        return serverOnly;
    }

    /** The keys that say how a file is read, and the settings the website leaves out. */
    Set<String> notManaged() {
        return notManaged;
    }
}
