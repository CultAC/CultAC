package ac.cult.cultac.network;

import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import java.util.Set;

/** One immutable publication, indexed by the runtime's canonical family slots. */
final class PacketRoutes {
    /** The packets that take a client out of a server's level and into the next one's. */
    static final Set<PacketType<?>> SWITCHES = Set.of(
            ClientboundPackets.START_CONFIGURATION,
            ServerboundPackets.CONFIGURATION_ACKNOWLEDGED,
            ClientboundPackets.LOGIN);

    private final ProtocolRuntime runtime;
    private final PacketDispatcher.Route[] entries;

    PacketRoutes(ProtocolRuntime runtime, PacketDispatcher.Route[] routes, boolean lobby) {
        this.runtime = runtime;
        entries = routes.clone();
        for (var type : ConnectionLifecycle.types()) structural(type);
        structural(ClientboundPackets.BUNDLE_DELIMITER);
        // The play login gives the client its level back; it is placed whether or not a listener wants it.
        structural(ClientboundPackets.LOGIN);
        // CultConnection runs the tasks that wait for the client's tick end once one is forwarded.
        if (lobby) structural(ServerboundPackets.CLIENT_TICK_END);
    }

    private void structural(PacketType<?> type) {
        if (runtime.supports(type) && entries[runtime.slot(type)] == null) {
            entries[runtime.slot(type)] = new PacketDispatcher.Route(type, null, null);
        }
    }

    PacketDispatcher.Route get(PacketDirection direction, ConnectionPhase phase, int id) {
        var binding = runtime.binding(phase, direction, id);
        return binding == null ? null : entries[binding.slot()];
    }

    PacketDispatcher.Route get(PacketType<?> type) {
        int slot = runtime.slotOrAbsent(type);
        return slot >= 0 ? entries[slot] : null;
    }

    PacketDispatcher.Route get(int slot) {
        return entries[slot];
    }
}
