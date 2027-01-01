package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.BinaryNbt;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.cultac.network.packet.RegistryData;
import ac.cult.cultac.network.packet.RegistryTags;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder.RegistryEntry;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SharedRegistryValuesTest {
    private static final ProtocolVersion MODEL = ProtocolVersion.MODEL;

    private static RegistryTags tags(int planks) {
        var blocks = new LinkedHashMap<String, List<Integer>>();
        blocks.put("minecraft:planks", List.of(planks, 2000));
        blocks.put("minecraft:logs", List.of(700));
        return new RegistryTags(Map.of(
                "minecraft:block", new RegistryTags.Payload(blocks),
                "minecraft:timeline",
                        new RegistryTags.Payload(
                                new LinkedHashMap<>(Map.of("minecraft:in_overworld", List.of(0, 1))))));
    }

    private static ClientComponentRegistries joined(int planks, int width) {
        return joined(planks, width, MODEL);
    }

    private static ClientComponentRegistries joined(int planks, int width, ProtocolVersion observed) {
        var state = new ClientComponentRegistries();
        state.worldRegistries(ClientWorldRegistries::modelDefaults);
        state.beginConfiguration();
        for (String registry : ClientWorldRegistries.REGISTRIES) {
            var entries = new ArrayList<RegistryEntry>();
            for (var definition :
                    ClientWorldRegistries.modelDefaults().registries().get(registry))
                entries.add(new RegistryEntry(definition.key(), null));
            if (registry.equals(ClientWorldRegistries.PAINTINGS))
                entries.add(new RegistryEntry(
                        "test:wide",
                        BinaryNbt.write(new NbtValue.Compound(Map.of(
                                "width", new NbtValue.Numeric(NbtValue.Kind.INT, width),
                                "height", new NbtValue.Numeric(NbtValue.Kind.INT, 1),
                                "asset_id", new NbtValue.Text("test:wide"))))));
            state.appendConfigurationRegistryData(new RegistryData(registry, entries));
        }
        state.appendConfigurationRegistryData(
                new RegistryData("minecraft:enchantment", List.of(new RegistryEntry("minecraft:efficiency", null))));
        state.appendConfigurationTags(tags(planks));
        state.publish(state.stageConfiguration(observed, observed, MODEL, null), observed);
        return state;
    }

    private static ClientWorldRegistries world(ClientComponentRegistries state) {
        return state.worldRegistries(() -> fail("already created"));
    }

    private static ClientComponentRegistries.SimulationActions actions(
            ClientComponentRegistries state, String... features) {
        return state.blockSimulatorActions(MODEL, MODEL, Set.of(features), DataTables.defaults());
    }

    @Test
    void connectionsWithTheSameContentsShareOneInstance() {
        var first = joined(3, 2);
        var second = joined(3, 2);
        assertSame(first.tagPayload("minecraft:block"), second.tagPayload("minecraft:block"));
        assertSame(
                first.receivedRegistries().get("minecraft:enchantment"),
                second.receivedRegistries().get("minecraft:enchantment"));
        assertSame(first.geometryTags(), second.geometryTags());
        assertSame(first.clientTags(MODEL, MODEL), second.clientTags(MODEL, MODEL));
        assertSame(world(first).snapshot(), world(second).snapshot());
        assertSame(
                actions(first, "minecraft:vanilla").simulator(),
                actions(second, "minecraft:vanilla").simulator());
        assertSame(actions(first, "minecraft:vanilla"), actions(first, "minecraft:vanilla"));
        assertNotSame(
                actions(first, "minecraft:vanilla").simulator(), actions(second).simulator());
    }

    @Test
    void differentContentsStayApart() {
        var first = joined(3, 2);
        var tagged = joined(4, 2);
        var painted = joined(3, 4);
        assertNotEquals(first.geometryTags().blocks(), tagged.geometryTags().blocks());
        assertNotSame(actions(first).simulator(), actions(tagged).simulator());
        assertSame(actions(first).simulator(), actions(painted).simulator());
        assertEquals(2, world(first).painting("test:wide").width());
        assertEquals(4, world(painted).painting("test:wide").width());
    }

    @Test
    void aReloadChangesOnlyItsOwnConnection() {
        var first = joined(3, 2);
        var second = joined(3, 2);
        var block = first.geometryTags();
        var simulator = actions(first).simulator();
        var timelines = world(first).snapshot().tags().get(ClientWorldRegistries.TIMELINES);
        var reload = new LinkedHashMap<>(tags(4).tags());
        reload.put(
                "minecraft:timeline",
                new RegistryTags.Payload(Map.of("minecraft:in_overworld", List.of())));
        second.appendTags(new RegistryTags(reload));
        assertSame(block, first.geometryTags());
        assertSame(simulator, actions(first).simulator());
        assertSame(timelines, world(first).snapshot().tags().get(ClientWorldRegistries.TIMELINES));
        assertNotEquals(block.blocks(), second.geometryTags().blocks());
        assertNotSame(simulator, actions(second).simulator());
        assertEquals(
                Map.of("minecraft:in_overworld", List.of()),
                world(second).snapshot().tags().get(ClientWorldRegistries.TIMELINES));
    }

    @Test
    void tagOrderIsPartOfTheContents() {
        var ordered = new LinkedHashMap<String, List<Integer>>();
        ordered.put("minecraft:a", List.of(1));
        ordered.put("minecraft:b", List.of(2));
        var reversed = new LinkedHashMap<String, List<Integer>>();
        reversed.put("minecraft:b", List.of(2));
        reversed.put("minecraft:a", List.of(1));
        assertNotEquals(new RegistryTags.Payload(ordered), new RegistryTags.Payload(reversed));
        assertEquals(new RegistryTags.Payload(ordered), new RegistryTags.Payload(new LinkedHashMap<>(ordered)));
    }

    @Test
    void equalContentsOfDifferentSourcesStayApart() {
        var older = joined(3, 2, ProtocolVersion.V26_1);
        assertSame(world(older).snapshot(), world(joined(3, 2, ProtocolVersion.V26_1)).snapshot());
        assertNotSame(world(older).snapshot(), world(joined(3, 2)).snapshot());
    }

    @Test
    void connectionsOnDifferentThreadsGetTheSameInstance() {
        var joins = IntStream.range(0, 16)
                .mapToObj(index -> CompletableFuture.supplyAsync(() -> {
                    var state = joined(5, 3);
                    actions(state);
                    return state;
                }))
                .toList();
        var states = joins.stream().map(CompletableFuture::join).toList();
        for (var state : states) {
            assertSame(states.getFirst().geometryTags(), state.geometryTags());
            assertSame(world(states.getFirst()).snapshot(), world(state).snapshot());
            assertSame(actions(states.getFirst()).simulator(), actions(state).simulator());
        }
    }

    @Test
    void sharedValuesGoWithTheirLastConnection() throws Exception {
        var first = joined(6, 5);
        var second = joined(6, 5);
        var simulator = new WeakReference<>(actions(first).simulator());
        assertSame(simulator.get(), actions(second).simulator());
        var world = new WeakReference<>(world(first).snapshot());
        first = null;
        System.gc();
        assertNotNull(simulator.get());
        assertSame(world.get(), world(second).snapshot());
        second = null;
        for (int i = 0; i < 100 && (simulator.get() != null || world.get() != null); i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(simulator.get());
        assertNull(world.get());
    }
}
