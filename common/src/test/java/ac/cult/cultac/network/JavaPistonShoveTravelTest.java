package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * An east piston shoves a client that walks west. PistonMovingBlockEntity#moveCollidedEntities moves it 0.51 east and
 * leaves Entity#deltaMovement alone; the next travel then moves it west by its key input, which stays in
 * deltaMovement. One packet carries both, and the walk after it starts from that velocity.
 */
class JavaPistonShoveTravelTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double SHOVE = 0.51;
    // The box reaches more than one full shove into where the pushed block ends, which clips no travel out of it.
    private static final Vec3 AT = new Vec3(1.35, FLOOR_Y, 0.5);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void theWalkKeepsTheTravelInsideTheShove(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            PredictionResult walked = walk(f, 0.0);
            assertTrue(exact(walked), "walked " + describe(walked));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aFasterWalkAfterTheShoveFlags(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            assertRejected(walk(f, 0.01), "Speed");
        }
    }

    /**
     * Walking on with the shove is the longest move of its packet. A shove to the side leaves the ground open, so the
     * key input it is judged by is the one on the ground.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aMoveBeyondTheShoveAndTheKeysFlags(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            PredictionResult longest = f.tick(AT.add(SHOVE + east(f, 0.02F), 0, 0), true);
            assertTrue(exact(longest), "longest " + describe(longest));
        }
        try (var f = shoved(version)) {
            PredictionResult longer = f.tick(AT.add(SHOVE + east(f, 0.1F) + 0.01, 0, 0), true);
            assertFalse(longer.getFlags().isEmpty(), "longer " + describe(longer));
        }
    }

    /** Entity#collide steps a travel up only what it meets, and the shove leaves this client on open floor. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11, 0.3", "V_1_21_11, 0.5", "V_1_21_11, 0.6", "V_26_2, 0.3", "V_26_2, 0.5", "V_26_2, 0.6"})
    void aRiseOnOpenFloorAfterTheShoveFlags(ClientVersion version, double rise) throws Exception {
        for (boolean onGround : new boolean[] {true, false}) {
            try (var f = shoved(version)) {
                PredictionResult risen = f.tick(AT.add(SHOVE + east(f, 0.02F), rise, 0), onGround);
                assertFalse(risen.getFlags().isEmpty(), "ground " + onGround + " " + describe(risen));
            }
        }
    }

    /** A client pushed aside in the air was off the ground before the pass and cannot jump after it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aJumpInTheAirUnderASidewaysShoveFlags(ClientVersion version) throws Exception {
        for (double pushed : new double[] {0, SHOVE}) {
            try (var f = shoved(version, FLOOR_Y + 1, AT.add(0, 1.2, 0), false)) {
                f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));
                PredictionResult jump = f.tick(AT.add(pushed, 1.2 + 0.42F, 0), false);
                assertFalse(jump.getFlags().isEmpty(), pushed + " " + describe(jump));
            }
        }
    }

    private static double east(JavaTickFixture f, float speed) {
        f.player.xRot = -90.0F;
        f.input(FORWARD);
        return ClientMoveInput.of(f, FORWARD, 1.0F, speed, -90.0F).x;
    }

    /**
     * The block that shoves the client ends over it, so Player#updatePlayerPose makes it crawl and the next travel
     * takes the crawling factor. The crawling box passes under a block the standing one would stop at, and the client
     * keeps that velocity after it is out from under the block.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aClientCrawlsFromUnderTheBlockThatShovedIt(ClientVersion version) throws Exception {
        try (var f = crawling(version)) {
            Vec3 at = crawlOut(f);
            PredictionResult out = f.tick(at.add(crawled(f).x * 0.546F, 0, crawled(f).z * 0.546F + full(f)), true);
            assertTrue(exact(out), "out " + describe(out));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aSlowedStepOutFromUnderTheBlockFlags(ClientVersion version) throws Exception {
        try (var f = crawling(version)) {
            Vec3 at = crawlOut(f);
            double slowed = 0.3F * full(f);
            assertRejected(f.tick(at.add(crawled(f).x * 0.546F, 0, crawled(f).z * 0.546F + slowed), true), "InputKeys");
        }
    }

    private static final float NORTH = 180.0F;
    /** A little east of north. */
    private static final float NORTH_EAST = -160.0F;

    private static JavaTickFixture crawling(ClientVersion version) throws Exception {
        var f = shoved(version, FLOOR_Y + 1, new Vec3(1.35, FLOOR_Y, -0.25));
        // The standing box ends at the west face of this block, and the crawling one passes under it.
        f.player.compensatedWorld.updateBlock(new BlockPos(2, FLOOR_Y + 1, 0), BlockIds.STONE.defaultState());
        return f;
    }

    /** The shoved client's travel off the ground, then its crawling step out; the position after both. */
    private static Vec3 crawlOut(JavaTickFixture f) {
        f.player.xRot = NORTH;
        f.input(FORWARD);
        double air = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, NORTH).z;
        // Entity#collide ends the shove where the box meets the block's face.
        double shove = 2.0 - (1.35 + (double) (0.6F / 2.0F));
        Vec3 at = new Vec3(1.35 + shove, FLOOR_Y, -0.25 + air);
        PredictionResult carried = f.tick(at, true);
        assertTrue(exact(carried), "carried " + describe(carried));
        f.player.xRot = NORTH_EAST;
        at = at.add(crawled(f));
        PredictionResult crawled = f.tick(at, true);
        assertTrue(exact(crawled), "crawled " + describe(crawled));
        f.player.xRot = NORTH;
        return at;
    }

    private static Vec3 crawled(JavaTickFixture f) {
        double air = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, NORTH).z;
        return ClientMoveInput.of(f, FORWARD, 0.3F, 0.1F, NORTH_EAST).add(0, 0, air * 0.91F);
    }

    private static double full(JavaTickFixture f) {
        return ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, NORTH).z;
    }

    /** The packet with the shove and a travel off the ground, then a step on the ground {@code extra} longer. */
    private static PredictionResult walk(JavaTickFixture f, double extra) {
        f.input(FORWARD);
        double inAir = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 90.0F).x;
        Vec3 at = AT.add(SHOVE + inAir, 0, 0);
        PredictionResult carried = f.tick(at, true);
        assertTrue(exact(carried), "carried " + describe(carried));
        double onGround = ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, 90.0F).x;
        return f.tick(at.add(inAir * 0.91F + onGround - extra, 0, 0), true);
    }

    private static JavaTickFixture shoved(ClientVersion version) throws Exception {
        return shoved(version, FLOOR_Y, AT);
    }

    /** The client standing at {@code stand} at the end of the tick whose pass, of a piston at {@code y}, shoves it. */
    private static JavaTickFixture shoved(ClientVersion version, int y, Vec3 stand) throws Exception {
        return shoved(version, y, stand, true);
    }

    private static JavaTickFixture shoved(ClientVersion version, int y, Vec3 stand, boolean onGround)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        BlockPos base = new BlockPos(-1, y, 0);
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 90.0F;
        f.input(NONE);
        Vec3 away = new Vec3(stand.x, onGround ? stand.y : FLOOR_Y, stand.z + 4);
        f.place(away, new Vec3(0, -0.08 * (double) 0.98F, 0));
        f.player.onGround = f.player.lastOnGround = true;
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.EAST.get3DDataValue(), piston);
        PredictionResult before = f.tick(away, true);
        assertTrue(exact(before), "before " + describe(before));
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.playerPosition(stand, Vec3.ZERO, Set.of());
        PredictionResult accepted = f.tick(stand, onGround);
        assertTrue(exact(accepted), "accepted " + describe(accepted));
        return f;
    }
}
