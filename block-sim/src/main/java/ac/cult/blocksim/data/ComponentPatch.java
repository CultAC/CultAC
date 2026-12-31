package ac.cult.blocksim.data;

import ac.cult.blocksim.data.nbt.BinaryNbt;
import ac.cult.blocksim.data.nbt.NbtJson;
import ac.cult.blocksim.data.nbt.NbtValue;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

/** Component additions/removals; live stacks sanitize against their captured prototype. */
public record ComponentPatch(Components added, Set<String> removed) {
    public static final ComponentPatch EMPTY = new ComponentPatch(Components.EMPTY, Set.of());
    private static final NbtValue.Compound EMPTY_COMPOUND = new NbtValue.Compound(Map.of());
    private static final BiConsumer<String, NbtValue> VALIDATE_ENTRY = (key, value) -> validate(value);
    public ComponentPatch { Objects.requireNonNull(added); removed = Set.copyOf(removed); }

    /** Complete network values from the private wire decoder, without native codec parsing. */
    public static ComponentPatch fromNetwork(byte[] bytes, byte[] layouts) {
        return fromNetwork(bytes, layouts, Map.of());
    }
    public static ComponentPatch fromNetwork(byte[] bytes, byte[] layouts,
                                             Map<String, ComponentWireEncoding> wireEncodings) {
        if (bytes == null) return EMPTY;
        var compound = (NbtValue.Compound) BinaryNbt.read(bytes);
        var details = layouts == null ? EMPTY_COMPOUND
                : (NbtValue.Compound) BinaryNbt.read(layouts);
        return fromNbt(compound, details, wireEncodings);
    }
    public static ComponentPatch fromNbt(NbtValue.Compound compound) {
        return fromNbt(compound, EMPTY_COMPOUND, Map.of());
    }
    public static ComponentPatch fromNbt(NbtValue.Compound compound,
                                       NbtValue.Compound layouts) {
        return fromNbt(compound, layouts, Map.of());
    }
    public static ComponentPatch fromNbt(NbtValue.Compound compound,
                                       NbtValue.Compound layouts,
                                       Map<String, ComponentWireEncoding> wireEncodings) {
        var source = compound.values();
        if (source.isEmpty()) return EMPTY;
        var layoutValues = layouts.values();
        var encoded = HashMap.<String, NbtValue>newHashMap(source.size());
        HashSet<String> removed = null;
        HashMap<String, NbtValue.Compound> details = null;
        HashMap<String, ComponentWireEncoding> wire = null;
        for (var entry : source.entrySet()) {
            String key = entry.getKey();
            if (key.startsWith("!")) {
                if (removed == null) removed = new HashSet<>();
                removed.add(key.substring(1));
            } else {
                NbtValue value = entry.getValue();
                validate(value);
                encoded.put(key, value);
                if (!layoutValues.isEmpty() && layoutValues.get(key) instanceof NbtValue.Compound layout) {
                    if (details == null) details = new HashMap<>();
                    details.put(key, layout);
                    if (layout.values().get("negative_zero") instanceof NbtValue signs)
                        ComponentNumbers.restore(NbtJson.encode(value), signs);
                }
                if (!wireEncodings.isEmpty()) {
                    var encoding = wireEncodings.get(key);
                    if (encoding != null) {
                        if (wire == null) wire = HashMap.newHashMap(wireEncodings.size());
                        wire.put(key, encoding);
                    }
                }
            }
        }
        return encoded.isEmpty() && removed == null ? EMPTY
                : new ComponentPatch(
                        Components.fromNbt(encoded, details == null ? Map.of() : details, wire == null ? Map.of() : wire),
                        removed == null ? Set.of() : removed);
    }

    private static void validate(NbtValue value) {
        if (value instanceof NbtValue.Numeric numeric) Objects.requireNonNull(numeric.value());
        else if (value instanceof NbtValue.Text text) Objects.requireNonNull(text.value());
        else if (value instanceof NbtValue.Compound compound) compound.values().forEach(VALIDATE_ENTRY);
        else if (value instanceof NbtValue.Sequence sequence) {
            var list = sequence.values();
            for (int i = 0, n = list.size(); i < n; i++) validate(list.get(i));
        }
    }

    /** Authored codec values; received values use fromNbt to retain their exact NBT kinds. */
    public static ComponentPatch fromJson(JsonObject object) {
        var values = new HashMap<String, JsonElement>();
        var removed = new HashSet<String>();
        object.entrySet().forEach(entry -> {
            String key = entry.getKey();
            if (key.startsWith("!")) removed.add(HolderSets.identifier(key.substring(1)));
            else values.put(HolderSets.identifier(key), entry.getValue());
        });
        return values.isEmpty() && removed.isEmpty() ? EMPTY : new ComponentPatch(new Components(values), removed);
    }

    public static ComponentPatch between(Components prototype, Components effective) {
        if (prototype != null && prototype == effective) return EMPTY;
        Set<String> added = null, removed = null;
        for (String key : effective.keys()) if (!effective.sameValue(key, prototype)) {
            if (added == null) added = new HashSet<>();
            added.add(key);
        }
        for (String key : prototype.keys()) if (!effective.has(key)) {
            if (removed == null) removed = new HashSet<>();
            removed.add(key);
        }
        if (added == null && removed == null) return EMPTY;
        return new ComponentPatch(added == null ? Components.EMPTY : effective.subset(added), removed == null ? Set.of() : removed);
    }
    public Components apply(Components prototype) { return prototype.overlay(added, removed); }
    /** Sharing is safe only when the enclosing stack also keeps these immutable inputs. */
    public Components applyToCapturedPrototype(Components prototype) {
        return prototype.overlayCapturedPrototype(added, removed);
    }
    /** PatchedDataComponentMap.fromPatch sanitizes only the patch against its captured prototype. */
    public ComponentPatch sanitized(Components prototype) {
        if (this == EMPTY) return this;
        if (added.keys().isEmpty() && removed.isEmpty()) return EMPTY;
        // PatchedDataComponentMap.fromPatch shares a patch which is already
        // sanitized. Immutable captured maps need no second set of subsets.
        boolean alreadySanitized = true;
        for (String key : added.keys()) if (added.sameValue(key, prototype)) {
            alreadySanitized = false;
            break;
        }
        if (alreadySanitized) for (String key : removed) if (!prototype.has(key) || added.has(key)) {
            alreadySanitized = false;
            break;
        }
        if (alreadySanitized && added.hasOnlyValueMetadata()) return this;
        Set<String> keptAdded = null, keptRemoved = null;
        for (String key : added.keys()) if (!added.sameValue(key, prototype)) {
            if (keptAdded == null) keptAdded = new HashSet<>();
            keptAdded.add(key);
        }
        for (String key : removed) if (prototype.has(key) && !added.has(key)) {
            if (keptRemoved == null) keptRemoved = new HashSet<>();
            keptRemoved.add(key);
        }
        if (keptAdded == null && keptRemoved == null) return EMPTY;
        // Keep the same typed/layout/wire subset as between(prototype, apply(prototype)),
        // including dropping metadata which did not belong to a surviving value.
        return new ComponentPatch(keptAdded == null ? Components.EMPTY : added.subset(keptAdded),
                keptRemoved == null ? Set.of() : keptRemoved);
    }
}
