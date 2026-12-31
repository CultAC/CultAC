package ac.cult.blocksim;

import static ac.cult.blocksim.AnalogSignalsFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.InteractionRegistries;
import ac.cult.blocksim.data.ItemRegistry;
import ac.cult.blocksim.engine.AnalogSignals;
import ac.cult.blocksim.engine.BlockEntityData;
import ac.cult.blocksim.engine.BlockPos;
import ac.cult.blocksim.engine.Direction;
import ac.cult.blocksim.engine.ParentAnalogSignals;
import ac.cult.blocksim.engine.SimLevel;
import org.junit.jupiter.api.Test;

/** Current AnalogSignals against the parent oracle: public outputs and per-instance binding ownership. */
class AnalogSignalsParityTest {

    private record Pair(AnalogSignals current, ParentAnalogSignals parent) {
        static Pair of(DataTables data, ItemRegistry items, InteractionRegistries registries) {
            return new Pair(new AnalogSignals(data, items, registries), new ParentAnalogSignals(data, items, registries));
        }
        static Pair defaults() { return of(DATA, ITEMS, REGISTRIES); }
        boolean hasOutput(SimLevel level, int state) {
            boolean value = current.hasOutput(level, state);
            assertEquals(parent.hasOutput(level, state), value, () -> "hasOutput " + level.registry().serialize(state));
            return value;
        }
        String output(SimLevel level, int state, BlockPos pos) {
            String value = outcome(() -> current.output(level, state, pos, Direction.NORTH));
            assertEquals(outcome(() -> parent.output(level, state, pos, Direction.NORTH)), value, () -> "output " + level.registry().serialize(state));
            return value;
        }
        String at(World world, SimLevel level, BlockPos pos) { return output(level, world.stateAt(pos), pos); }
    }

    @Test void everyDefaultStateMatchesParentWithoutBlockEntities() {
        var world = new World(); var level = level(world); var pair = Pair.defaults();
        int mapped = 0, nonZero = 0;
        for (int state = 0; state < DATA.registry().stateCount(); state++) {
            world.states.put(POS, state);
            if (pair.hasOutput(level, state)) mapped++;
            if (!pair.output(level, state, POS).equals("v:0")) nonZero++;
        }
        assertTrue(mapped > 1000, "mapped states " + mapped);
        assertTrue(nonZero > 100, "non-zero outputs " + nonZero);
        assertFalse(pair.hasOutput(level, state("stone")));
        assertTrue(pair.hasOutput(level, state("chest")) && pair.hasOutput(level, state("jukebox")) && pair.hasOutput(level, state("cauldron")));
    }

    @Test void containerAndChestOutputsMatchParent() {
        var world = new World(); var level = level(world); var pair = Pair.defaults();
        put(world, POS, state("hopper"), entity("minecraft:hopper", "{\"Items\":[{\"Slot\":0,\"id\":\"minecraft:stone\",\"count\":64}]}"));
        assertEquals("v:3", pair.at(world, level, POS));
        put(world, POS, state("furnace"), entity("minecraft:furnace", "{\"Items\":[{\"Slot\":2,\"id\":\"minecraft:stone\",\"count\":32}]}"));
        assertEquals("v:3", pair.at(world, level, POS));
        put(world, POS, state("decorated_pot"), entity("minecraft:decorated_pot", "{\"item\":{\"id\":\"minecraft:stone\",\"count\":1}}"));
        assertEquals("v:1", pair.at(world, level, POS));
        put(world, POS, state("shulker_box"), entity("minecraft:shulker_box", items(0, 13)));
        assertEquals("v:7", pair.at(world, level, POS));
        put(world, POS, state("barrel"), entity("minecraft:barrel", "{}"));
        assertEquals("v:0", pair.at(world, level, POS));
        put(world, POS, state("chest"), entity("minecraft:chest", items(0, 10)));
        assertEquals("v:6", pair.at(world, level, POS));

        var east = POS.relative(Direction.EAST);
        int left = with(with(state("chest"), "facing", "north"), "type", "left");
        int right = with(left, "type", "right");
        put(world, POS, left, entity("minecraft:chest", items(0, 20)));
        put(world, east, right, entity("minecraft:chest", items(0, 7)));
        assertEquals("v:8", pair.at(world, level, POS));
        assertEquals("v:8", pair.at(world, level, east));
        world.entities.remove(east);
        assertEquals("v:11", pair.at(world, level, POS));
        put(world, east, right, entity("minecraft:chest", items(0, 7)));
        world.cats.add(east);
        assertEquals("v:0", pair.at(world, level, POS));
        world.cats.clear();
        world.states.put(POS.relative(Direction.UP), state("stone"));
        assertEquals("v:0", pair.at(world, level, POS));
        assertEquals("v:0", pair.at(world, level, east));
        world.states.remove(POS.relative(Direction.UP));
        world.entities.remove(POS);
        assertEquals("v:0", pair.at(world, level, POS));
    }

    private static void put(World world, BlockPos pos, int state, BlockEntityData entity) {
        world.states.put(pos, state);
        world.entities.put(pos, entity);
    }
    private static String items(int firstSlot, int fullStacks) {
        var text = new StringBuilder("{\"Items\":[");
        for (int i = 0; i < fullStacks; i++) {
            if (i > 0) text.append(',');
            text.append("{\"Slot\":").append(firstSlot + i).append(",\"id\":\"minecraft:stone\",\"count\":64}");
        }
        return text.append("]}").toString();
    }
    private static BlockEntityData jukebox(String disc) {
        return entity("minecraft:jukebox", "{\"RecordItem\":{\"id\":\"" + disc + "\",\"count\":1}}");
    }
}
