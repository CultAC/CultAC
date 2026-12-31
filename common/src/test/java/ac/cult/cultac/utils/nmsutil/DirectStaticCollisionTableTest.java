package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.behavior.BehaviorRegistry;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.engine.BlockPos;
import ac.cult.blocksim.engine.BlockSimClientVersion;
import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.blocksim.engine.SimLevel;
import org.junit.jupiter.api.Test;

class DirectStaticCollisionTableTest {
    private static final DataTables DATA = DataTables.defaults();
    private static final BlockPos[] POSITIONS = {
        new BlockPos(0, 0, 0), new BlockPos(-17, -60, 33), new BlockPos(5, 200, -9)
    };

    @Test
    void everyEntryIsTheShapeTheBehaviorGivesWithoutReadingTheWorld() {
        var registry = DATA.registry();
        var behaviors = new BehaviorRegistry(DATA);
        int entries = 0;
        for (var version : new BlockSimClientVersion[] {BlockSimClientVersion.V26_3, BlockSimClientVersion.V26_4}) {
            var level = new SimLevel(null, registry, behaviors, version);
            for (int id = 0; id < registry.stateCount(); id++) {
                int state = id;
                var direct = ClientBlockGeometry.directStaticCollision(state);
                if (direct == null) continue;
                entries++;
                for (var pos : POSITIONS) {
                    for (boolean descending : new boolean[] {false, true}) {
                        for (String held : new String[] {null, "minecraft:air", "minecraft:scaffolding"}) {
                            for (double bottom : new double[] {pos.y() - 1.0, pos.y(), pos.y() + 1.0}) {
                                var context = new EntityCollisionContext(
                                        bottom, descending, 0, false, false, held, false, false, false);
                                assertSame(
                                        level.behavior(state).collisionShape(level, state, pos, context),
                                        direct,
                                        () -> "state " + state + " under " + version);
                            }
                        }
                    }
                }
            }
        }
        assertTrue(entries > registry.stateCount(), "entries: " + entries);
    }

    @Test
    void statesResolvedPerPlayerHaveNoEntry() {
        var registry = DATA.registry();
        for (int state = 0; state < registry.stateCount(); state++) {
            if (registry.facts(state).has(StateFacts.AIR)
                    || BlockIds.is(state, BlockIds.MOVING_PISTON)
                    || JavaCollisionState.readsActor(state)) {
                assertNull(ClientBlockGeometry.directStaticCollision(state), "state " + state);
            }
        }
        assertNull(ClientBlockGeometry.directStaticCollision(-1));
        assertNull(ClientBlockGeometry.directStaticCollision(registry.stateCount()));
    }
}
