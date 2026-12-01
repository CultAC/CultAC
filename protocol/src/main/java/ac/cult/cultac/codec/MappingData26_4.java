package ac.cult.cultac.codec;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.IdTable;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.shaded.vialib.api.data.BiMappings;
import ac.cult.shaded.vialib.api.data.FullMappings;
import ac.cult.shaded.vialib.api.data.FullMappingsBase;
import ac.cult.shaded.vialib.api.data.IntArrayMappings;
import ac.cult.shaded.vialib.api.data.MappingDataBase;
import ac.cult.shaded.vialib.api.data.MappingDataLoader.IdentifiersPair;
import ac.cult.shaded.vialib.api.data.ParticleMappings;
import ac.cult.shaded.vialib.api.minecraft.RegistryType;
import ac.cult.shaded.vialib.api.minecraft.TagData;
import ac.cult.shaded.vialib.util.Key;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The registry tables of one direction between 26.3 and 26.4, computed by name from Cult's own registry tables
 * because the pinned ViaVersion carries no mapping file for 26.4. {@link Content26_4} names the target of each entry
 * the other version lacks.
 */
final class MappingData26_4 extends MappingDataBase {
    private final boolean forward;
    /** Fluid IDs of the source version to those of the target: none, one, or a still fluid and its flowing fluid. */
    private int[][] fluids;

    /** {@code forward} maps 26.3 IDs to 26.4 IDs; otherwise 26.4 IDs to those an older client is shown. */
    MappingData26_4(boolean forward) {
        super(forward ? "26.3" : "26.4", forward ? "26.4" : "26.3");
        this.forward = forward;
    }

    @Override
    public void load() {
        var source = ModelRegistryData.load(forward ? ProtocolVersion.V26_3 : ProtocolVersion.V26_4);
        var target = ModelRegistryData.load(forward ? ProtocolVersion.V26_4 : ProtocolVersion.V26_3);
        blockMappings = registry(source, target, "minecraft:block", true);
        itemMappings = registry(source, target, "minecraft:item", true);
        entityMappings = registry(source, target, "minecraft:entity_type", true);
        soundMappings = registry(source, target, "minecraft:sound_event", true);
        // A component the target lacks has no stand-in: the stack loses it.
        itemDataSerializerMappings = registry(source, target, "minecraft:data_component_type", false);
        particleMappings = new ParticleMappings(
                names(source, target, "minecraft:particle_type"),
                BiMappings.of(IntArrayMappings.of(
                        ids(source, target, "minecraft:particle_type", true),
                        target.registry("minecraft:particle_type").size())));
        blockStateMappings = IntArrayMappings.of(
                blockStates(source, target), target.blockStates().size());
        fluids = fluids(source.registry("minecraft:fluid"), target.registry("minecraft:fluid"));
        if (forward) tags = tags(source, target);
    }

    /** The target fluid IDs a tag member with source ID {@code id} becomes; empty where the target has none. */
    int[] fluids(int id) {
        return id >= 0 && id < fluids.length ? fluids[id] : new int[0];
    }

    private FullMappings registry(ModelRegistryData source, ModelRegistryData target, String registry, boolean total) {
        return new FullMappingsBase(
                names(source, target, registry),
                BiMappings.of(IntArrayMappings.of(
                        ids(source, target, registry, total),
                        target.registry(registry).size())));
    }

    /** Via's identifier lists carry no vanilla namespace. */
    private static IdentifiersPair names(ModelRegistryData source, ModelRegistryData target, String registry) {
        return new IdentifiersPair(
                source.registry(registry).names().stream()
                        .map(Key::stripMinecraftNamespace)
                        .toList(),
                target.registry(registry).names().stream()
                        .map(Key::stripMinecraftNamespace)
                        .toList());
    }

    /**
     * Each source ID's target: the entry of the same name, else the one {@link Content26_4} names. A {@code total}
     * registry must name one for every entry, so that an ID never projects to nothing.
     */
    private int[] ids(ModelRegistryData source, ModelRegistryData target, String registry, boolean total) {
        IdTable names = source.registry(registry), mapped = target.registry(registry);
        var ids = new int[names.size()];
        for (int id = 0; id < ids.length; id++) {
            ids[id] = mapped.id(targetName(registry, names.name(id), mapped));
            if (ids[id] < 0 && total)
                throw new IllegalStateException(
                        "No " + mappedVersion + " " + registry + " for " + unmappedVersion + " " + names.name(id));
        }
        return ids;
    }

    private String targetName(String registry, String name, IdTable mapped) {
        if (mapped.id(name) >= 0) return name;
        String listed = forward ? Content26_4.newer(registry, name) : Content26_4.older(registry, name);
        return listed == null ? name : listed;
    }

    /**
     * Each source state's target: the same block, or the block that stands in for it, with the same value of every
     * property the target block has. A property only the target has takes its listed value; one only the source has
     * is dropped.
     */
    private int[] blockStates(ModelRegistryData source, ModelRegistryData target) {
        var states = source.blockStates();
        var ids = new int[states.size()];
        Map<String, List<String>> properties = null;
        for (int id = 0; id < ids.length; id++) {
            String state = states.get(id);
            int exact = target.blockStateId(state);
            if (exact < 0) {
                if (properties == null) properties = properties(target);
                exact = target.blockStateId(targetState(state, target, properties));
                if (exact < 0)
                    throw new IllegalStateException(
                            "No " + mappedVersion + " block state for " + unmappedVersion + " " + state);
            }
            ids[id] = exact;
        }
        return ids;
    }

    private String targetState(String state, ModelRegistryData target, Map<String, List<String>> properties) {
        int bracket = state.indexOf('[');
        String block = targetName(
                "minecraft:block",
                bracket < 0 ? state : state.substring(0, bracket),
                target.registry("minecraft:block"));
        var values = new HashMap<String, String>();
        if (bracket >= 0)
            for (String property :
                    state.substring(bracket + 1, state.length() - 1).split(",")) {
                int equals = property.indexOf('=');
                values.put(property.substring(0, equals), property.substring(equals + 1));
            }
        var names = properties.get(block);
        if (names == null || names.isEmpty()) return block;
        var result = new StringBuilder(block).append('[');
        for (String name : names) {
            String value = values.get(name);
            if (value == null) value = Content26_4.stateDefault(block, name);
            if (result.charAt(result.length() - 1) != '[') result.append(',');
            result.append(name).append('=').append(value);
        }
        return result.append(']').toString();
    }

    /** Each block's property names in the order its states spell them. */
    private static Map<String, List<String>> properties(ModelRegistryData data) {
        var properties = new HashMap<String, List<String>>();
        for (String state : data.blockStates()) {
            int bracket = state.indexOf('[');
            String block = bracket < 0 ? state : state.substring(0, bracket);
            if (properties.containsKey(block)) continue;
            var names = new ArrayList<String>();
            if (bracket >= 0)
                for (String property :
                        state.substring(bracket + 1, state.length() - 1).split(","))
                    names.add(property.substring(0, property.indexOf('=')));
            properties.put(block, names);
        }
        return properties;
    }

    /**
     * 26.4 has one fluid for each liquid where 26.3 has a still and a flowing fluid: a 26.3 flowing fluid has no 26.4
     * fluid, and a 26.4 fluid is its 26.3 still fluid and that one's flowing fluid.
     */
    private int[][] fluids(IdTable source, IdTable target) {
        var ids = new int[source.size()][];
        for (int id = 0; id < ids.length; id++) {
            String name = source.name(id);
            int same = target.id(name);
            int flowing = forward ? -1 : target.id(name.replace("minecraft:", "minecraft:flowing_"));
            ids[id] = same < 0 ? new int[0] : flowing < 0 ? new int[] {same} : new int[] {same, flowing};
        }
        return ids;
    }

    /** The 26.4 tags a 26.3 host has no tag for, each with its vanilla members that 26.3 has. */
    private static Map<RegistryType, List<TagData>> tags(ModelRegistryData source, ModelRegistryData target) {
        var tags = new EnumMap<RegistryType, List<TagData>>(RegistryType.class);
        for (var registry : Content26_4.TAGS.entrySet()) {
            IdTable known = source.registry(registry.getKey()), ids = target.registry(registry.getKey());
            var added = new ArrayList<TagData>();
            for (var tag : registry.getValue().entrySet())
                added.add(new TagData(
                        Key.namespaced(tag.getKey()),
                        tag.getValue().stream()
                                .filter(member -> known.id(member) >= 0)
                                .mapToInt(ids::id)
                                .toArray()));
            tags.put(RegistryType.getByKey(Key.stripMinecraftNamespace(registry.getKey())), added);
        }
        return tags;
    }
}
