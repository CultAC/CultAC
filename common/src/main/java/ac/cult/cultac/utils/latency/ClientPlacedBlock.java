package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import com.google.gson.JsonElement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.jetbrains.annotations.Nullable;

/**
 * An item that a client mod of the network places as {@code state}, where vanilla places the item's own block: one
 * entry of {@link #KEY}. A stack is that item when it holds every value of {@code components}.
 */
public record ClientPlacedBlock(String item, Map<String, Object> components, int state) {
    public static final String KEY = "client-placed-blocks";
    public static final int NONE = -1;

    private static final Set<String> FIELDS = Set.of("item", "components", "placed-as");

    /** The usable entries of {@link #KEY}; {@code warn} takes one line for each of the others. */
    public static List<ClientPlacedBlock> read(@Nullable List<?> configured, Consumer<String> warn) {
        if (configured == null || configured.isEmpty()) return List.of();
        List<ClientPlacedBlock> entries = new ArrayList<>();
        for (Object entry : configured) {
            try {
                entries.add(entry(entry));
            } catch (IllegalArgumentException unusable) {
                warn.accept(KEY + " leaves out " + entry + ": " + unusable.getMessage());
            }
        }
        return List.copyOf(entries);
    }

    /** The state the first matching entry places {@code stack} as, or {@link #NONE}. */
    public static int stateOf(List<ClientPlacedBlock> entries, SimItemStack stack) {
        for (ClientPlacedBlock entry : entries) if (entry.matches(stack)) return entry.state;
        return NONE;
    }

    boolean matches(SimItemStack stack) {
        if (!stack.is(item)) return false;
        for (var component : components.entrySet()) {
            if (!holds(stack.components().get(component.getKey()), component.getValue())) return false;
        }
        return true;
    }

    private static ClientPlacedBlock entry(Object entry) {
        if (!(entry instanceof Map<?, ?> fields)) throw new IllegalArgumentException("not a section");
        for (Object field : fields.keySet()) {
            if (!FIELDS.contains(String.valueOf(field))) throw new IllegalArgumentException("unknown key " + field);
        }
        if (!(fields.get("item") instanceof String item)) throw new IllegalArgumentException("no item");
        if (!(fields.get("placed-as") instanceof String placedAs)) throw new IllegalArgumentException("no placed-as");
        String key = namespaced(item);
        if (DataTables.defaults().items().stream()
                .noneMatch(known -> known.key().equals(key))) throw new IllegalArgumentException("unknown item " + key);
        Map<String, Object> components = new LinkedHashMap<>();
        Object listed = fields.get("components");
        if (fields.containsKey("components") && holdsEmpty(listed))
            throw new IllegalArgumentException("components has an empty value");
        if (listed instanceof Map<?, ?> values) {
            values.forEach((name, value) -> components.put(namespaced(String.valueOf(name)), value));
        } else if (listed != null) {
            throw new IllegalArgumentException("components is not a section");
        }
        return new ClientPlacedBlock(key, components, state(placedAs));
    }

    private static boolean holdsEmpty(@Nullable Object value) {
        if (value instanceof Map<?, ?> fields)
            return fields.isEmpty() || fields.values().stream().anyMatch(ClientPlacedBlock::holdsEmpty);
        if (value instanceof List<?> elements) return elements.stream().anyMatch(ClientPlacedBlock::holdsEmpty);
        return value == null;
    }

    /** A block state as commands write it; properties left out keep the block's defaults. */
    private static int state(String text) {
        BlockRegistry blocks = DataTables.defaults().registry();
        int open = text.indexOf('[');
        if (open >= 0 && !text.endsWith("]")) throw new IllegalArgumentException("no block state " + text);
        int state = blocks.block(namespaced(open < 0 ? text : text.substring(0, open)))
                .defaultState();
        if (open < 0 || open + 1 == text.length() - 1) return state;
        for (String property : text.substring(open + 1, text.length() - 1).split(",")) {
            int equals = property.indexOf('=');
            String name = equals < 0 ? property : property.substring(0, equals).strip();
            if (equals < 0 || !blocks.hasProperty(state, name))
                throw new IllegalArgumentException("no block state " + text);
            state = blocks.with(state, name, property.substring(equals + 1).strip());
        }
        return state;
    }

    private static String namespaced(String key) {
        String stripped = key.strip();
        return stripped.indexOf(':') < 0 ? "minecraft:" + stripped : stripped;
    }

    /** Whether {@code value} holds {@code wanted}: a section by its listed keys, a list whole, anything else by value. */
    private static boolean holds(@Nullable JsonElement value, @Nullable Object wanted) {
        if (value == null || wanted == null) return false;
        if (wanted instanceof Map<?, ?> fields) {
            if (!value.isJsonObject()) return false;
            for (var field : fields.entrySet()) {
                if (!holds(value.getAsJsonObject().get(String.valueOf(field.getKey())), field.getValue())) return false;
            }
            return true;
        }
        if (wanted instanceof List<?> elements) {
            if (!value.isJsonArray() || value.getAsJsonArray().size() != elements.size()) return false;
            for (int i = 0; i < elements.size(); i++) {
                if (!holds(value.getAsJsonArray().get(i), elements.get(i))) return false;
            }
            return true;
        }
        if (!value.isJsonPrimitive()) return false;
        var primitive = value.getAsJsonPrimitive();
        // NBT has no boolean: a flag is a byte of 0 or 1.
        if (wanted instanceof Boolean flag) {
            return primitive.isBoolean()
                    ? primitive.getAsBoolean() == flag
                    : primitive.isNumber() && primitive.getAsDouble() == (flag ? 1 : 0);
        }
        if (wanted instanceof Number number) {
            return primitive.isNumber() && primitive.getAsDouble() == number.doubleValue();
        }
        return primitive.isString() && primitive.getAsString().equals(wanted.toString());
    }
}
