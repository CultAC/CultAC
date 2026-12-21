package ac.cult.blocksim.data;

import ac.cult.blocksim.data.nbt.BinaryNbt;
import ac.cult.blocksim.data.nbt.NbtJson;
import com.google.gson.*;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** Version defaults or the adapter's received registry snapshot; never server-world state. */
public final class InteractionRegistries {
    private static final class Defaults {
        static final InteractionRegistries VALUE;
        static { try { VALUE = load(DataTables.VERSION); } catch (IOException e) { throw new ExceptionInInitializerError(e); } }
    }
    public static InteractionRegistries defaults() { return Defaults.VALUE; }
    private final JsonObject values;
    private final Map<String, Map<String, byte[]>> encoded;
    public InteractionRegistries(JsonObject values) { this(values.deepCopy(), Map.of()); }
    private InteractionRegistries(JsonObject values, Map<String, Map<String, byte[]>> encoded) {
        this.values = values;
        this.encoded = Map.copyOf(encoded);
    }
    public static InteractionRegistries load(String version) throws IOException {
        String path = "/block-sim/" + version + "/interaction-registries.json";
        var stream = InteractionRegistries.class.getResourceAsStream(path);
        if (stream == null) throw new IOException("Missing interaction registries " + path);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return new InteractionRegistries(JsonParser.parseReader(reader).getAsJsonObject());
        }
    }
    public JsonElement resolve(String registry, JsonElement holder) {
        if (!holder.isJsonPrimitive()) return holder.deepCopy();
        String key = holder.getAsString(); if (!key.contains(":")) key = "minecraft:" + key;
        var received = encoded.get(registry);
        if (received != null) {
            if (!received.containsKey(key)) throw new IllegalArgumentException("Unknown received " + registry + " entry " + key);
            byte[] data = received.get(key);
            // A selected known-pack reference resolves against the bundled definition.
            return data == null ? defaults().resolve(registry, holder)
                    : NbtJson.encode(BinaryNbt.read(data));
        }
        var result = values.getAsJsonObject(registry).get(key);
        if (result == null) throw new IllegalArgumentException("Unknown received " + registry + " entry " + key);
        return result.deepCopy();
    }
    public Map<String, JsonElement> entries(String registry) {
        var received = encoded.get(registry);
        if (received != null) {
            var result = new HashMap<String, JsonElement>();
            received.keySet().forEach(key -> result.put(key, resolve(registry, new JsonPrimitive(key))));
            return Map.copyOf(result);
        }
        if (!values.has(registry)) return Map.of();
        var result = new HashMap<String, JsonElement>();
        values.getAsJsonObject(registry).entrySet().forEach(entry -> result.put(entry.getKey(), entry.getValue().deepCopy()));
        return Map.copyOf(result);
    }
    /** A received registry replaces that registry's defaults, including an empty replacement. */
    public InteractionRegistries withRegistry(String registry, Map<String, JsonElement> entries) {
        var replacement = new JsonObject();
        entries.forEach((key, value) -> replacement.add(key, value.deepCopy()));
        var snapshot = values.deepCopy();
        snapshot.add(registry, replacement);
        var remaining = new HashMap<>(encoded);
        remaining.remove(registry);
        return new InteractionRegistries(snapshot, remaining);
    }

    /** Retain immutable wire payloads; an unused definition never builds an NBT/JSON tree. */
    public InteractionRegistries withEncodedRegistry(String registry, Map<String, byte[]> entries) {
        var received = new HashMap<String, byte[]>();
        entries.forEach((key, data) -> received.put(key, data == null ? null : data.clone()));
        var snapshot = new HashMap<>(encoded);
        snapshot.put(registry, Collections.unmodifiableMap(received));
        return new InteractionRegistries(values, snapshot);
    }
}
