package ac.cult.cultac.manager.config.managed;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToLongFunction;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * One config the website made for this server.
 *
 * @param id the service's name for it, 64 hex digits
 * @param number the version people see
 * @param files whether it changes what the server's own files say, else it stands in their place
 * @param values each key it sets
 * @param words of each switch it sets that staff set too, whose word is the newer one
 */
public record Revision(String id, int number, boolean files, Map<String, Object> values, Map<String, Word> words) {
    /**
     * @param at when this server took the revision's value of a switch
     * @param own what the server's own files said of it then, {@link #STAFF} once staff set it since, and null until
     *     {@link Revision#heard}
     */
    record Word(long at, @Nullable String own) {
        static final String STAFF = "staff";

        /** Whether staff set the switch, which the files now have as {@code now}, after this. */
        boolean staff(String now) {
            return own != null && !own.equals(now);
        }
    }

    /** The version of the saved form this build writes, and the newest it reads. */
    static final int FORMAT = 1;

    private static final String FILES = "files";
    private static final String DEFAULT = "default";
    private static final String WORDS = "words";
    private static final Pattern ID = Pattern.compile("[a-f0-9]{64}");

    public Revision {
        if (!isId(id)) throw new IllegalArgumentException("a revision is named by 64 hex digits");
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        words = Collections.unmodifiableMap(new LinkedHashMap<>(words));
    }

    public Revision(String id, int number, boolean files, Map<String, Object> values) {
        this(id, number, files, values, Map.of());
    }

    public static boolean isId(String text) {
        return ID.matcher(text).matches();
    }

    /** Whether a server that takes it runs its own files as they are. */
    public boolean setsNothing() {
        return files && values.isEmpty();
    }

    /** This revision under another number. */
    public Revision numbered(int number) {
        return new Revision(id, number, files, values, words);
    }

    /**
     * This revision as a server takes it that ran {@code before}, null for none: a switch it sets anew is the website's
     * word from {@code now} on, and one it leaves as it was stays whose it is.
     */
    Revision taken(@Nullable Revision before, ToLongFunction<String> now) {
        Map<String, Word> taken = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (!ServerFiles.isSwitch(key)) return;
            boolean same = before != null && value.equals(before.values.get(key));
            Word word = same ? before.words.get(key) : new Word(now.applyAsLong(key), null);
            if (word != null) taken.put(key, word);
        });
        return new Revision(id, number, files, values, taken);
    }

    /** This revision once a server runs it over {@code files}: a switch they have otherwise than before is staff's. */
    Revision heard(ServerFiles files) {
        Map<String, Word> heard = new LinkedHashMap<>();
        for (String key : values.keySet()) {
            String now = files.switched(key);
            if (now == null) continue;
            Word word = words.getOrDefault(key, new Word(0, null));
            heard.put(key, new Word(word.at, word.own == null ? now : word.staff(now) ? Word.STAFF : word.own));
        }
        return heard.equals(words) ? this : new Revision(id, number, this.files, values, heard);
    }

    /** This revision with staff's word of {@code at} on the switch {@code key} as the newer one, if it is. */
    Revision staffSet(String key, long at) {
        if (!values.containsKey(key) || !ServerFiles.isSwitch(key)) return this;
        Word word = words.getOrDefault(key, new Word(0, null));
        if (at < word.at) return this;
        Map<String, Word> set = new LinkedHashMap<>(words);
        set.put(key, new Word(word.at, Word.STAFF));
        return new Revision(id, number, files, values, set);
    }

    /** @throws IllegalArgumentException when {@code json} is no revision with all its parts */
    public static Revision read(JsonObject json) {
        String id = text(json, "revision");
        String base = text(json, "base");
        if (!base.equals(FILES) && !base.equals(DEFAULT)) throw new IllegalArgumentException("base is " + base);
        if (!(json.get("number") instanceof JsonPrimitive number)
                || !number.isNumber()
                || !(ConfigValues.read(number) instanceof Integer version)) {
            throw new IllegalArgumentException("number is no whole number");
        }
        if (!(json.get("values") instanceof JsonObject given)) throw new IllegalArgumentException("values is missing");
        Map<String, Object> values = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> value : given.entrySet())
            values.put(value.getKey(), ConfigValues.read(value.getValue()));
        return new Revision(id, version, base.equals(FILES), values);
    }

    private static String text(JsonObject json, String key) {
        if (json.get(key) instanceof JsonPrimitive text && text.isString()) return text.getAsString();
        throw new IllegalArgumentException(key + " is missing");
    }

    /** @throws IllegalArgumentException when {@code saved} is not what {@link #saved()} writes, or a newer form of it */
    static Revision read(String saved) {
        JsonElement json;
        try {
            json = JsonParser.parseString(saved);
        } catch (JsonParseException | StackOverflowError malformed) {
            throw new IllegalArgumentException("it is no JSON", malformed);
        }
        if (!(json instanceof JsonObject object)) throw new IllegalArgumentException("it is no JSON object");
        if (!(object.get("format") instanceof JsonPrimitive format)
                || !format.isNumber()
                || format.getAsInt() != FORMAT) throw new IllegalArgumentException("a newer build wrote it");
        Revision revision = read(object);
        Map<String, Word> words = new LinkedHashMap<>();
        if (object.get(WORDS) instanceof JsonObject written)
            written.entrySet().forEach(word -> {
                if (word.getValue() instanceof JsonObject said
                        && said.get("at") instanceof JsonPrimitive at
                        && at.isNumber())
                    words.put(
                            word.getKey(),
                            new Word(
                                    at.getAsLong(),
                                    said.get("own") instanceof JsonPrimitive own ? own.getAsString() : null));
            });
        return new Revision(revision.id, revision.number, revision.files, revision.values, words);
    }

    String saved() {
        JsonObject json = new JsonObject();
        json.addProperty("format", FORMAT);
        json.addProperty("revision", id);
        json.addProperty("number", number);
        json.addProperty("base", files ? FILES : DEFAULT);
        json.add("values", ConfigValues.json(values));
        JsonObject written = new JsonObject();
        words.forEach((key, word) -> {
            JsonObject said = new JsonObject();
            said.addProperty("at", word.at);
            if (word.own != null) said.addProperty("own", word.own);
            written.add(key, said);
        });
        if (!words.isEmpty()) json.add(WORDS, written);
        return json.toString();
    }
}
