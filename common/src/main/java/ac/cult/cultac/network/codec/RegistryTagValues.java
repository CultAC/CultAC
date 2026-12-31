/*
 * Framing adapted from PacketEvents WrapperPlayServerTags
 * at 5da85d7ad888f69732e0726aad8dde8f0e0ef4c1.
 * Copyright (C) 2022-2026 retrooper and contributors.
 * Licensed under GPL-3.0-or-later; see https://www.gnu.org/licenses/.
 */
package ac.cult.cultac.network.codec;

import ac.cult.cultac.network.packet.RegistryTags;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.ClientWorldRegistries;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Registry identifiers and varint tag members; no native objects or shared tag rebinding. */
public final class RegistryTagValues {
    static final Set<String> STATIC =
            Set.of("minecraft:block", "minecraft:item", "minecraft:entity_type", "minecraft:fluid");

    private RegistryTagValues() {}

    public static RegistryTags read(ByteBuf input) {
        int count = Wire.readLength(input, input.readableBytes());
        var registries = new LinkedHashMap<String, RegistryTags.Payload>();
        for (int index = 0; index < count; index++) {
            String name = Wire.readIdentifier(input);
            registries.remove(name);
            registries.put(name, readPayload(input));
        }
        return new RegistryTags(registries);
    }

    public static RegistryTags.Payload readPayload(ByteBuf input) {
        int count = Wire.readLength(input, input.readableBytes());
        var tags = new LinkedHashMap<String, List<Integer>>();
        for (int index = 0; index < count; index++) {
            String name = Wire.readIdentifier(input);
            int size = Wire.readLength(input, input.readableBytes());
            var members = new ArrayList<Integer>(size);
            for (int member = 0; member < size; member++) members.add(Wire.readVarInt(input));
            tags.remove(name);
            tags.put(name, members);
        }
        return new RegistryTags.Payload(tags);
    }

    /** Project received member IDs through their source names using the same raw tag reader. */
    static RegistryTags readProjected(ByteBuf input, ProtocolVersion version, WireRegistryState names) {
        return project(read(input), version, names);
    }

    /** Binds source wire member IDs through the current received names to model IDs. */
    static RegistryTags project(RegistryTags received, ProtocolVersion version, WireRegistryState names) {
        var registries = new LinkedHashMap<String, RegistryTags.Payload>();
        for (var wire : received.tags().entrySet()) {
            String registry = wire.getKey();
            var payload = wire.getValue();
            if (!names.hasModelRegistry(registry)) continue;
            // These dynamic tag families are not consumed. Via may inject their registry
            // packets outside the host codec; missing those IDs must not abort login.
            boolean hasMembers = hasMembers(payload);
            if (!names.hasWireRegistry(registry) && !ClientWorldRegistries.REGISTRIES.contains(registry) && hasMembers)
                continue;
            var entries = payload.entries();
            Map<String, List<String>> tags = LinkedHashMap.newLinkedHashMap(entries.size());
            // Vanilla resolves only actual members. Via may add empty dynamic-registry
            // payloads without sending their contents; those require no wire ID table.
            int registrySize = hasMembers ? names.size(registry) : 0;
            for (var entry : entries.entrySet()) {
                var memberIds = entry.getValue();
                int count = memberIds.size();
                List<String> resolved;
                if (count == 0 || registrySize == 0) {
                    resolved = List.of();
                } else {
                    var list = new ArrayList<String>(count);
                    for (int i = 0; i < count; i++) {
                        int id = memberIds.get(i);
                        // Vanilla TagNetworkSerialization resolves members with Registry.get
                        // and flatMap(Optional::stream), retaining tags but omitting unknown IDs.
                        if (id >= 0 && id < registrySize) list.add(names.name(registry, id));
                    }
                    resolved = list;
                }
                tags.put(entry.getKey(), resolved);
            }
            if (STATIC.contains(registry))
                tags = ProtocolCodecs.projectTags(registry, tags, version, version, ProtocolVersion.MODEL);
            var projected = LinkedHashMap.<String, List<Integer>>newLinkedHashMap(tags.size());
            boolean isDimensionType = registry.equals("minecraft:dimension_type");
            for (var entry : tags.entrySet()) {
                var members = entry.getValue();
                int count = members.size();
                var ids = new ArrayList<Integer>(count);
                for (int i = 0; i < count; i++) {
                    String member = members.get(i);
                    int id = isDimensionType ? names.id(registry, member) : names.modelId(registry, member);
                    if (id >= 0) ids.add(id);
                }
                projected.put(entry.getKey(), ids);
            }
            registries.put(registry, new RegistryTags.Payload(projected));
        }
        return new RegistryTags(registries);
    }

    private static boolean hasMembers(RegistryTags.Payload payload) {
        for (var members : payload.entries().values()) {
            if (!members.isEmpty()) return true;
        }
        return false;
    }
}
