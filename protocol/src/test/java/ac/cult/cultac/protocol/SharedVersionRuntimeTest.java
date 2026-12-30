package ac.cult.cultac.protocol;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.Packets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class SharedVersionRuntimeTest {
    private static final int THREADS = 8;

    record Probe() implements ClientboundPacket {}

    private static ProtocolRuntime model() {
        return ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.MODEL));
    }

    /** Every binding of every version, on arbitrary payloads, a truncated or malformed one included. */
    @Test
    void sharedTablesDecodeOnManyThreadsWhatSeparateTablesDecode() throws Exception {
        var model = model();
        var expected = new EnumMap<ProtocolVersion, List<String>>(ProtocolVersion.class);
        for (var version : ProtocolVersion.values()) {
            var separate = ProtocolRuntime.create(ProtocolData.load(version), Packets.all());
            var outcomes = outcomes(separate);
            expected.put(version, outcomes);
            assertTrue(outcomes.stream()
                            .filter(outcome -> outcome.startsWith("value "))
                            .count()
                    > 500);
        }
        for (Map<ProtocolVersion, List<String>> actual : onEveryThread(() -> {
            var seen = new EnumMap<ProtocolVersion, List<String>>(ProtocolVersion.class);
            for (var version : ProtocolVersion.values()) seen.put(version, outcomes(model.forVersion(version)));
            return seen;
        })) {
            for (var version : ProtocolVersion.values())
                assertEquals(expected.get(version), actual.get(version), version.toString());
        }
    }

    private static <T> List<T> onEveryThread(Callable<T> work) throws Exception {
        var barrier = new CyclicBarrier(THREADS);
        try (var threads = Executors.newFixedThreadPool(THREADS)) {
            var running = new ArrayList<Future<T>>();
            for (int i = 0; i < THREADS; i++)
                running.add(threads.submit(() -> {
                    barrier.await();
                    return work.call();
                }));
            var results = new ArrayList<T>();
            for (var result : running) results.add(result.get());
            return results;
        }
    }

    private static List<String> outcomes(ProtocolRuntime runtime) {
        var outcomes = new ArrayList<String>();
        for (var phase : ConnectionPhase.values()) {
            for (var direction : PacketDirection.values()) {
                int size = runtime.data().packets(phase, direction).size();
                for (int id = 0; id < size; id++) {
                    var bound = runtime.binding(phase, direction, id);
                    if (bound == null) {
                        outcomes.add("unbound");
                        continue;
                    }
                    for (int sample = 0; sample < 24; sample++) outcomes.add(outcome(runtime, bound, id, sample));
                }
            }
        }
        return outcomes;
    }

    private static String outcome(ProtocolRuntime runtime, ProtocolRuntime.ResolvedPacket<?> bound, int id, int seed) {
        var random = new Random(31L * id + seed);
        byte[] bytes = new byte[seed * 3];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) random.nextInt(seed % 2 == 0 ? 3 : 256);
        ByteBuf input = Unpooled.wrappedBuffer(bytes);
        try {
            Object packet = runtime.decode(bound, input, CodecState.EMPTY);
            return "value " + describe(packet) + " " + input.readableBytes();
        } catch (RuntimeException failure) {
            return failure.getClass().getName() + " " + failure.getMessage();
        } finally {
            input.release();
        }
    }

    private static String describe(Object value) {
        if (value == null) return "null";
        if (value instanceof ByteBuf buffer) return ByteBufUtil.hexDump(buffer);
        if (value.getClass().isArray()) {
            var parts = new ArrayList<String>();
            for (int i = 0; i < Array.getLength(value); i++) parts.add(describe(Array.get(value, i)));
            return parts.toString();
        }
        if (value instanceof Iterable<?> values) {
            var parts = new ArrayList<String>();
            for (Object part : values) parts.add(describe(part));
            return parts.toString();
        }
        if (!value.getClass().isRecord()) return value.toString();
        var parts = new ArrayList<String>();
        for (var component : value.getClass().getRecordComponents()) {
            try {
                component.getAccessor().setAccessible(true);
                parts.add(describe(component.getAccessor().invoke(value)));
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(component.toString(), failure);
            }
        }
        return value.getClass().getSimpleName() + parts;
    }
}
