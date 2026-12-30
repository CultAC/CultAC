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
import java.util.concurrent.ConcurrentHashMap;

/**
 * Production catalog using the bundled model tables for offline fixtures. Each version has one runtime and one scanner
 * per JVM: a scanner spins hundreds of handler classes that are never unloaded.
 */
public final class TestProtocolRuntime {
    private static final Map<ProtocolVersion, ProtocolRuntime> RUNTIMES = new ConcurrentHashMap<>();
    private static final Map<ProtocolRuntime, PacketHandlerScanner> SCANNERS = new ConcurrentHashMap<>();

    private TestProtocolRuntime() {}

    public static ProtocolRuntime create(ProtocolData data) {
        return RUNTIMES.computeIfAbsent(data.version(), version -> ProtocolRuntime.create(data, catalog()));
    }

    /** A dispatcher without routes on the JVM's one scanner for {@code runtime}. */
    public static PacketDispatcher dispatcher(ProtocolRuntime runtime) {
        return share(new PacketDispatcher(runtime));
    }

    /** Puts {@code dispatcher}, which has no routes yet, on the JVM's one scanner for its runtime. */
    public static PacketDispatcher share(PacketDispatcher dispatcher) {
        var scanner = SCANNERS.computeIfAbsent(dispatcher.runtime(), PacketHandlerScanner::new);
        try {
            var field = PacketDispatcher.class.getDeclaredField("scanner");
            field.setAccessible(true);
            field.set(dispatcher, scanner);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
        dispatcher.clear();
        return dispatcher;
    }

    public static List<PacketType<?>> catalog() {
        return ClientPacketCodecs.catalog(
                context -> ModelRegistryNamesState.defaults(),
                context -> context.state().require(ClientWorldRegistries.class));
    }
}
