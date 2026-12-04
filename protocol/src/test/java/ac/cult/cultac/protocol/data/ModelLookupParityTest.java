package ac.cult.cultac.protocol.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolResolutionException;
import ac.cult.cultac.protocol.ProtocolVersion;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * IdTable, ModelRegistryData and ModelIdMappings answer every name, key and id of the bundled data, and absent ones,
 * as the Map.copyOf lookups they replace: the same id, table, value or exception.
 */
class ModelLookupParityTest {
    private static final List<String> MAPPING_KEYS = List.of("blockstates", "blocks", "items", "entities", "sounds");

    @Test
    void idTablesAnswerEveryNameAsTheCopiedMap() {
        int tables = 0;
        for (ProtocolVersion version : ProtocolVersion.values()) {
            ModelRegistryData model = ModelRegistryData.load(version);
            for (String key : model.registryKeys()) {
                checkTable(model.registry(key));
                tables++;
            }
            ProtocolData protocol = ProtocolData.load(version);
            for (IdTable table : protocol.registries().values()) checkTable(table);
            for (ConnectionPhase phase : ConnectionPhase.values())
                for (PacketDirection direction : PacketDirection.values()) {
                    IdTable table = protocol.packets(phase, direction);
                    if (table != null) checkTable(table);
                }
        }
        assertTrue(tables > 0);
        checkTable(new IdTable("empty", List.of()));
        checkTable(new IdTable("one", List.of("minecraft:")));
    }

    @Test
    void modelRegistryDataAnswersEveryKeyAndStateAsTheCopiedMaps() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            ModelRegistryData model = ModelRegistryData.load(version);
            Map<String, IdTable> tables = new HashMap<>();
            for (String key : model.registryKeys()) tables.put(key, model.registry(key));
            Map<String, IdTable> oldTables = Map.copyOf(tables);
            for (String key : probes(oldTables.keySet())) {
                assertEquals(oldTables.containsKey(key), model.hasRegistry(key), key);
                IdTable old = oldTables.get(key);
                if (old == null) {
                    var thrown = assertThrows(ProtocolResolutionException.class, () -> model.registry(key));
                    assertEquals("Unknown static registry " + key, thrown.getMessage());
                } else {
                    assertSame(old, model.registry(key));
                }
            }
            Map<String, Integer> ids = new HashMap<>();
            for (int id = 0; id < model.blockStates().size(); id++) ids.put(model.blockStates().get(id), id);
            Map<String, Integer> oldIds = Map.copyOf(ids);
            for (String state : probes(oldIds.keySet()))
                assertEquals((int) oldIds.getOrDefault(state, -1), model.blockStateId(state), state);
            assertThrows(NullPointerException.class, () -> oldTables.get(null));
            assertThrows(NullPointerException.class, () -> model.registry(null));
            assertThrows(NullPointerException.class, () -> oldTables.containsKey(null));
            assertThrows(NullPointerException.class, () -> model.hasRegistry(null));
            assertThrows(NullPointerException.class, () -> oldIds.getOrDefault(null, -1));
            assertThrows(NullPointerException.class, () -> model.blockStateId(null));
            assertEquals(Set.copyOf(oldTables.keySet()), Set.copyOf(model.registryKeys()));
            assertThrows(UnsupportedOperationException.class, () -> model.registryKeys().remove(key(model)));
        }
    }

    @Test
    void modelIdMappingsAnswerEveryIdAsTheCopiedMap() {
        ProtocolVersion latest = ProtocolVersion.V26_3;
        for (ProtocolVersion version : ProtocolVersion.values()) {
            checkMappings(expand(version, latest));
            checkMappings(expand(latest, version));
        }
        Map<String, int[]> full = expand(ProtocolVersion.V1_21_3, latest);
        for (String missing : MAPPING_KEYS) {
            Map<String, int[]> partial = new HashMap<>(full);
            partial.remove(missing);
            checkMappings(partial);
        }
        checkMappings(Map.of());
    }

    private static void checkTable(IdTable table) {
        Map<String, Integer> ids = new HashMap<>();
        for (int id = 0; id < table.names().size(); id++) ids.put(table.names().get(id), id);
        Map<String, Integer> old = Map.copyOf(ids);
        for (String name : probes(table.names()))
            assertEquals((int) old.getOrDefault(name, -1), table.id(name), name);
        assertThrows(NullPointerException.class, () -> old.getOrDefault(null, -1));
        assertThrows(NullPointerException.class, () -> table.id(null));
    }

    /** Every present name, and names next to them that are absent unless the data holds them too. */
    private static Set<String> probes(Iterable<String> present) {
        Set<String> probes = new LinkedHashSet<>();
        probes.add("");
        probes.add(":");
        probes.add("minecraft:");
        probes.add("minecraft:absent");
        for (String name : present) {
            probes.add(name);
            probes.add(name + "_");
            probes.add(name.toUpperCase(Locale.ROOT));
            probes.add(name.isEmpty() ? "x" : name.substring(1));
            probes.add(name.isEmpty() ? "y" : name.substring(0, name.length() - 1));
            int colon = name.indexOf(':');
            if (colon >= 0) probes.add(name.substring(colon + 1));
        }
        return probes;
    }

    private static String key(ModelRegistryData model) {
        return model.registryKeys().iterator().next();
    }

    /** The arrays of the directed projection, read back through its accessors. */
    private static Map<String, int[]> expand(ProtocolVersion source, ProtocolVersion target) {
        ModelIdMappings mappings = ModelIdMappings.project(source, target);
        ModelRegistryData model = ModelRegistryData.load(source);
        Map<String, int[]> ids = new HashMap<>();
        ids.put("blockstates", read(mappings.blockStateCount(), mappings::blockState));
        ids.put("blocks", read(mappings.blockCount(), mappings::block));
        ids.put("items", read(mappings.itemCount(), mappings::item));
        ids.put("entities", read(mappings.entityCount(), mappings::entity));
        ids.put("sounds", read(model.registry("minecraft:sound_event").size(), mappings::sound));
        return ids;
    }

    private static int[] read(int count, IntUnaryOperator mapped) {
        int[] values = new int[count];
        for (int id = 0; id < count; id++) values[id] = mapped.applyAsInt(id);
        return values;
    }

    private static void checkMappings(Map<String, int[]> ids) {
        Map<String, int[]> old = Map.copyOf(ids);
        ModelIdMappings mappings = new ModelIdMappings(ids);
        int longest = 0;
        for (int[] values : ids.values()) longest = Math.max(longest, values.length);
        for (int id = -2; id <= longest + 1; id++) {
            int at = id;
            same(() -> oldMapped(old, "blockstates", at), () -> mappings.blockState(at));
            same(() -> oldMapped(old, "blocks", at), () -> mappings.block(at));
            same(() -> oldMapped(old, "items", at), () -> mappings.item(at));
            same(() -> oldMapped(old, "entities", at), () -> mappings.entity(at));
            same(() -> oldMapped(old, "sounds", at), () -> mappings.sound(at));
        }
        same(() -> old.get("blockstates").length, mappings::blockStateCount);
        same(() -> old.get("items").length, mappings::itemCount);
        same(() -> old.get("blocks").length, mappings::blockCount);
        same(
                () -> {
                    var values = old.get("entities");
                    if (values == null) throw new ProtocolResolutionException("Missing directed entity mappings");
                    return values.length;
                },
                mappings::entityCount);
    }

    /** ModelIdMappings#mapped as a Map.copyOf lookup per call. */
    private static int oldMapped(Map<String, int[]> ids, String key, int id) {
        var values = ids.get(key);
        if (id < 0 || id >= values.length) throw new MalformedPacketException("Unknown source " + key + " ID " + id);
        return values[id];
    }

    private static void same(Supplier<Integer> old, Supplier<Integer> current) {
        Object expected = outcome(old);
        Object actual = outcome(current);
        assertEquals(expected, actual);
    }

    /** The value, or the exception's class and, for this module's exceptions, its message. */
    private static Object outcome(Supplier<Integer> lookup) {
        try {
            return lookup.get();
        } catch (MalformedPacketException | ProtocolResolutionException failure) {
            return failure.getClass().getName() + ": " + failure.getMessage();
        } catch (RuntimeException failure) {
            return failure.getClass().getName();
        }
    }
}
