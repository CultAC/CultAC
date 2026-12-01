package ac.cult.cultac.codec;

import ac.cult.shaded.vialib.api.minecraft.RegistryType;
import ac.cult.shaded.vialib.api.minecraft.TagData;
import ac.cult.shaded.vialib.api.protocol.Protocol;
import ac.cult.shaded.vialib.api.protocol.SimpleProtocol.DummyPacketTypes;
import ac.cult.shaded.vialib.api.protocol.packet.PacketWrapper;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.rewriter.TagRewriter;
import ac.cult.shaded.vialib.util.Key;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tags across the hop between 26.3 and 26.4. Via's own rewriter leaves fluid IDs alone and maps entity types through
 * an entity rewriter; 26.4 changes the fluid registry and this hop has no packet rewriters, so block, item, entity
 * type and fluid members all map through {@link MappingData26_4}.
 *
 * <p>Toward 26.4 a member without a 26.4 entry is dropped, the renamed entity type tags take their 26.4 names, and
 * each 26.4 tag the 26.3 host has no tag for is added with its vanilla members. Toward 26.3 a member 26.3 lacks becomes
 * the entry an older client is shown, a liquid is joined by its flowing fluid, the renamed tags take their 26.3 names,
 * and the tags only 26.4 reads are left out.
 */
final class TagRewriter26_4 extends TagRewriter<DummyPacketTypes> {
    private final MappingData26_4 mappings;
    private final boolean forward;

    TagRewriter26_4(Protocol<DummyPacketTypes, ?, ?, ?> protocol, MappingData26_4 mappings, boolean forward) {
        super(protocol);
        this.mappings = mappings;
        this.forward = forward;
    }

    @Override
    public void handle(PacketWrapper wrapper, RegistryType type) {
        int count = wrapper.read(Types.VAR_INT);
        var received = new ArrayList<TagData>(count);
        for (int index = 0; index < count; index++) {
            String name = wrapper.read(Types.STRING);
            received.add(new TagData(name, members(type, wrapper.read(Types.VAR_INT_ARRAY_PRIMITIVE))));
        }
        var tags = type != RegistryType.ENTITY ? received : forward ? renamed(received) : merged(received);
        if (!forward) {
            var added = Content26_4.TAGS.get(Key.namespaced(type.identifier()));
            if (added != null) tags.removeIf(tag -> added.containsKey(Key.stripMinecraftNamespace(tag.identifier())));
        } else if (getNewTags(type) != null) {
            var present = new HashSet<String>();
            for (TagData tag : tags) present.add(Key.stripMinecraftNamespace(tag.identifier()));
            for (TagData tag : getNewTags(type))
                if (!present.contains(Key.stripMinecraftNamespace(tag.identifier())))
                    tags.add(new TagData(tag.identifier(), tag.entries().clone()));
        }
        wrapper.write(Types.VAR_INT, tags.size());
        for (TagData tag : tags) {
            wrapper.write(Types.STRING, tag.identifier());
            wrapper.write(Types.VAR_INT_ARRAY_PRIMITIVE, tag.entries());
        }
    }

    /** Each member's entry in the other version, in order; one without an entry there is left out. */
    private int[] members(RegistryType type, int[] ids) {
        // A liquid becomes two 26.3 fluids; no other member becomes more than one.
        var mapped = new int[ids.length * 2];
        int size = 0;
        for (int id : ids) {
            if (type == RegistryType.FLUID) {
                for (int fluid : mappings.fluids(id)) mapped[size++] = fluid;
                continue;
            }
            int target = switch (type) {
                case BLOCK -> mappings.getBlockMappings().getNewId(id);
                case ITEM -> mappings.getItemMappings().getNewId(id);
                case ENTITY -> mappings.getEntityMappings().getNewId(id);
                default -> id;
            };
            if (target != -1) mapped[size++] = target;
        }
        return Arrays.copyOf(mapped, size);
    }

    /** A 26.3 entity type tag under each 26.4 name that took over its members. */
    private static List<TagData> renamed(List<TagData> tags) {
        var result = new ArrayList<TagData>(tags.size());
        for (TagData tag : tags) {
            var names = Content26_4.ENTITY_TAGS.get(Key.stripMinecraftNamespace(tag.identifier()));
            if (names == null) result.add(tag);
            else
                for (String name : names)
                    result.add(new TagData(Key.namespaced(name), tag.entries().clone()));
        }
        return result;
    }

    /**
     * The 26.4 entity type tags under their 26.3 names. Where 26.4 split one 26.3 tag, an entity type is in the 26.3
     * tag when it is in every 26.4 tag that took over from it: the 26.3 tag grants all of their effects at once.
     */
    private static List<TagData> merged(List<TagData> tags) {
        Map<String, int[]> latest = new LinkedHashMap<>();
        for (TagData tag : tags) latest.put(Key.stripMinecraftNamespace(tag.identifier()), tag.entries());
        Set<String> successors = new HashSet<>();
        Content26_4.ENTITY_TAGS.values().forEach(successors::addAll);
        var result = new ArrayList<TagData>(tags.size());
        for (TagData tag : tags)
            if (!successors.contains(Key.stripMinecraftNamespace(tag.identifier()))) result.add(tag);
        for (var renamed : Content26_4.ENTITY_TAGS.entrySet()) {
            int[] members = null;
            boolean sent = false;
            for (String successor : renamed.getValue()) {
                int[] entries = latest.get(successor);
                sent |= entries != null;
                if (entries == null) entries = new int[0];
                members = members == null ? entries : common(members, entries);
            }
            if (sent) result.add(new TagData(Key.namespaced(renamed.getKey()), members));
        }
        return result;
    }

    private static int[] common(int[] first, int[] second) {
        var kept = new int[first.length];
        int size = 0;
        for (int id : first) if (Arrays.stream(second).anyMatch(other -> other == id)) kept[size++] = id;
        return Arrays.copyOf(kept, size);
    }
}
