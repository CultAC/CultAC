package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.blockplace.ClientEntityQueries;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Level#isUnobstructed asks EntitySectionStorage for the entities near a placed block, which looks only into the
 * sections within 2 blocks of it. An ender dragon's box reaches 8 blocks, so a block at its edge misses it when its
 * position is in another section.
 */
class EntitySectionSearchTest {
    private static final int DRAGON = 700;
    private static final double Y = FLOOR_Y + 2.0;

    @Test
    void aBlockAtTheEdgeOfADragonInAnotherSectionIsPlaced() throws Exception {
        try (var f = dragonAt(new Vec3(8.0, FLOOR_Y, -13.2))) {
            assertTrue(unobstructed(f, 9.0, Y, -22.0));
        }
    }

    /** The search reaches 2 blocks past the block, into the dragon's section. */
    @Test
    void aBlockWithinTwoBlocksOfTheDragonsSectionIsObstructed() throws Exception {
        try (var f = dragonAt(new Vec3(8.0, FLOOR_Y, -13.2))) {
            assertFalse(unobstructed(f, 9.0, Y, -19.0));
        }
    }

    @Test
    void aBlockInTheDragonsOwnSectionIsObstructed() throws Exception {
        try (var f = dragonAt(new Vec3(8.0, FLOOR_Y, -16.2))) {
            assertFalse(unobstructed(f, 9.0, Y, -24.0));
        }
    }

    /** An entity no wider than the search's margin is found from any section. */
    @Test
    void aSmallEntityAcrossASectionBorderObstructs() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            f.addEntity(DRAGON, "minecraft:cow", new Vec3(8.0, Y, -15.8));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(unobstructed(f, 7.0, Y, -17.0));
        }
    }

    private static JavaTickFixture dragonAt(Vec3 position) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2);
        f.addEntity(DRAGON, "minecraft:ender_dragon", position);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static boolean unobstructed(JavaTickFixture f, double x, double y, double z) {
        return new ClientEntityQueries(f.player).isUnobstructed(Shapes.block().move(x, y, z));
    }
}
