package ac.cult.cultac.cloud.labels;

import ac.cult.cultac.checks.info.CheckCategory;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.jetbrains.annotations.Nullable;

/**
 * The cheats a label may name, as the cloud service serves them: the pickable ones in picker order, {@code other} among
 * them, and the legacy ones that only appear on stored labels. The plugin ships a copy and uses it until the service
 * answers.
 */
public final class LabelCatalog {
    public static final String OTHER = "other";
    static final String RESOURCE = "/labels/catalog.json";

    private static final AtomicReference<LabelCatalog> CURRENT = new AtomicReference<>(bundled());
    /** Ids that name the same cheat under the service's current and previous catalogs. */
    private static final Map<String, String> SYNONYMS = Map.of("killaura", "aimassist", "aimassist", "killaura");

    /**
     * One cheat: its wire id, its display name, its description, null when it has none, and the check category it
     * belongs to, null when the service names none or one this build does not know.
     */
    public record Entry(
            String id, String name, @Nullable String description, @Nullable CheckCategory category) {}

    private final String version;
    private final List<Entry> cheats;
    private final List<Entry> picker;
    private final List<String> ids;
    private final Map<String, String> pickable;
    private final Map<String, String> legacy;

    private LabelCatalog(String version, List<Entry> cheats, Map<String, String> legacy) {
        this.version = version;
        this.cheats = List.copyOf(cheats);
        this.picker = picker(this.cheats);
        Map<String, String> pickable = new LinkedHashMap<>();
        for (Entry cheat : this.cheats) pickable.put(cheat.id(), cheat.name());
        this.pickable = Collections.unmodifiableMap(pickable);
        this.legacy = Collections.unmodifiableMap(legacy);
        this.ids = List.copyOf(pickable.keySet());
    }

    private static List<Entry> picker(List<Entry> cheats) {
        Map<CheckCategory, List<Entry>> byCategory = new EnumMap<>(CheckCategory.class);
        List<Entry> rest = new ArrayList<>();
        Entry other = null;
        for (Entry cheat : cheats) {
            if (cheat.id().equals(OTHER)) {
                other = cheat;
            } else if (cheat.category() == null) {
                rest.add(cheat);
            } else {
                byCategory.computeIfAbsent(cheat.category(), ignored -> new ArrayList<>()).add(cheat);
            }
        }
        List<Entry> picker = new ArrayList<>();
        byCategory.values().forEach(picker::addAll);
        picker.addAll(rest);
        if (other != null) picker.add(other);
        return List.copyOf(picker);
    }

    /** The catalog in use: the bundled one until the service answers with a valid one. */
    public static LabelCatalog current() {
        return CURRENT.get();
    }

    /** Makes {@code catalog} the one in use. */
    public static void use(LabelCatalog catalog) {
        CURRENT.set(catalog);
    }

    /** The copy shipped in the plugin. */
    public static LabelCatalog bundled() {
        try (InputStream in = LabelCatalog.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("missing " + RESOURCE);
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return parse(JsonParser.parseReader(reader).getAsJsonObject());
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * The catalog in a service answer; unknown fields, and a category this build does not know, are ignored.
     *
     * @throws IllegalArgumentException when it names no pickable cheat, or not {@code other}
     */
    public static LabelCatalog parse(JsonObject body) {
        JsonElement version = body.get("version");
        Map<String, Entry> pickable = entries(body.get("cheats"));
        if (pickable.isEmpty()) throw new IllegalArgumentException("the catalog names no cheat");
        if (!pickable.containsKey(OTHER)) throw new IllegalArgumentException("the catalog has no " + OTHER);
        Map<String, String> legacy = new LinkedHashMap<>();
        for (Entry entry : entries(body.get("legacy")).values()) {
            if (!pickable.containsKey(entry.id())) legacy.put(entry.id(), entry.name());
        }
        return new LabelCatalog(
                version != null && version.isJsonPrimitive() ? version.getAsString() : "",
                List.copyOf(pickable.values()),
                legacy);
    }

    private static Map<String, Entry> entries(JsonElement list) {
        Map<String, Entry> entries = new LinkedHashMap<>();
        if (list == null || !list.isJsonArray()) return entries;
        JsonArray array = list.getAsJsonArray();
        for (JsonElement item : array) {
            if (!item.isJsonObject()) continue;
            JsonElement id = item.getAsJsonObject().get("id");
            JsonElement name = item.getAsJsonObject().get("name");
            JsonElement description = item.getAsJsonObject().get("description");
            JsonElement category = item.getAsJsonObject().get("category");
            if (id == null || !id.isJsonPrimitive() || id.getAsString().isBlank()) continue;
            String key = id.getAsString().strip().toLowerCase(Locale.ROOT);
            String display = name != null
                            && name.isJsonPrimitive()
                            && !name.getAsString().isBlank()
                    ? name.getAsString().strip()
                    : key;
            CheckCategory group = category != null && category.isJsonPrimitive()
                    ? CheckCategory.byId(category.getAsString().strip())
                    : null;
            String about = description != null
                            && description.isJsonPrimitive()
                            && !description.getAsString().isBlank()
                    ? description.getAsString().strip()
                    : null;
            entries.putIfAbsent(key, new Entry(key, display, about, group));
        }
        return entries;
    }

    public String version() {
        return version;
    }

    /** The pickable cheats in the service's order. */
    public List<Entry> cheats() {
        return cheats;
    }

    /**
     * The pickable cheats as the picker shows them: by category in category order, each category's in the service's
     * order, then the uncategorized and {@code other} last.
     */
    public List<Entry> picker() {
        return picker;
    }

    /** The pickable cheats' ids in the service's order. */
    public List<String> ids() {
        return ids;
    }

    /** Whether a new label may name {@code id}. */
    public boolean pickable(String id) {
        return pickable.containsKey(id);
    }

    /** The pickable id {@code id} stands for: itself, or the synonym this catalog lists in its place. */
    public String resolve(String id) {
        if (pickable.containsKey(id)) return id;
        String synonym = SYNONYMS.get(id);
        return synonym != null && pickable.containsKey(synonym) ? synonym : id;
    }

    /** The display name of a pickable or legacy cheat, else {@code id} itself. */
    public String name(String id) {
        String name = pickable.get(id);
        if (name != null) return name;
        return legacy.getOrDefault(id, id);
    }
}
