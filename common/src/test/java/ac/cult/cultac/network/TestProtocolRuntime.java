package ac.cult.cultac.network;

import ac.cult.cultac.network.codec.ClientPacketCodecs;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.utils.latency.ClientWorldRegistries;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Production catalog using the bundled model tables for offline fixtures. */
public final class TestProtocolRuntime {
    /** A runtime and its handler schemas never change, so every fixture of a version shares them. */
    private static final Map<ProtocolVersion, PacketHandlerScanner> SHARED = new ConcurrentHashMap<>();

    private TestProtocolRuntime() {}

    static ProtocolRuntime shared(ProtocolVersion version) {
        return scanner(version).runtime();
    }

    /** Configures {@code manager} for {@code version} with a dispatcher of its own and no platform behind it. */
    static void configure(CultNetworkManager manager, ProtocolVersion version) {
        manager.configureTransport(
                new PacketDispatcher(scanner(version)),
                () -> {},
                () -> {},
                () -> CompletableFuture.completedFuture(null));
    }

    private static PacketHandlerScanner scanner(ProtocolVersion version) {
        return SHARED.computeIfAbsent(version, key -> new PacketHandlerScanner(create(ProtocolData.load(key))));
    }

    public static ProtocolRuntime create(ProtocolData data) {
        return ProtocolRuntime.create(data, catalog());
    }

    public static List<PacketType<?>> catalog() {
        return ClientPacketCodecs.catalog(
                context -> ModelRegistryNamesState.defaults(),
                context -> context.state().require(ClientWorldRegistries.class));
    }
}
