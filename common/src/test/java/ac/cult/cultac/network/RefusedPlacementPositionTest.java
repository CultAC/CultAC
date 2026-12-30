package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.ClientOnlyBlockPositionTest.Client;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ServerGamePacketListenerImpl#handleUseItemOn answers a use-on with the block it left there and the acknowledgement
 * of the sequence, and ClientLevel#handleBlockChangedAck then leaves that block in place of the client's prediction.
 * From the acknowledgement on, the position holds the server's block for every client, however late it reads. Until
 * it applies the acknowledgement the client stands on the block MultiPlayerGameMode#useItemOn placed.
 */
class RefusedPlacementPositionTest {
    private static final double HALF_WIDTH = 0.6F / 2.0;
    private static final float WEST = 90F;
    private static final int AIR = state("air");
    private static final int STONE = state("stone");
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** Past the middle of the floor's last block, the feet still on it. */
    private static final Vec3 EDGE = new Vec3(9.2, FLOOR_Y, 0.5);
    /** No box further east rests on the floor. */
    private static final double FLOOR_END = 9.0 + HALF_WIDTH;

    /** No tick of a walk off the floor ends further east: it covers less than 0.22. */
    private static final double LEFT_FLOOR = FLOOR_END + 0.22;

    /** The height of a jump: LivingEntity#jumpFromGround and the gravity of LivingEntity#travel. */
    private static final double JUMP_HEIGHT = jumpHeight();

    @ParameterizedTest
    @ValueSource(ints = {200, 900})
    void aPathOverPlacementsTheServerRefusesIsCorrected(int late) throws Exception {
        try (var s = new Session(late, EDGE, WEST, 90F)) {
            s.placement = AIR;
            var client = client(s, EDGE);
            for (int block = 0; block < 10; block++) client.bridge();
            for (int tick = 0; tick < 20; tick++) s.endTick();
            client.catchUp();

            assertTrue(s.placesHandled > 0, "the server refused no placement");
            assertTrue(s.furthestEast >= FLOOR_END, "the client stood on its first placement: " + s.furthestEast);
            assertEquals(List.of(), s.groundPast(FLOOR_END + 1.0, EDGE.y), s.flags.toString());
            assertEquals(EDGE.y, s.highest);
            assertFalse(client.corrected.isEmpty(), "the client is corrected");
            for (Vec3 corrected : client.corrected) {
                assertTrue(corrected.x < LEFT_FLOOR, "a correction past the floor: " + corrected);
                assertEquals(EDGE.y, corrected.y, corrected.toString());
            }
            for (int x = 9; x < 20; x++) assertEquals(AIR, s.world(new BlockPos(x, FLOOR_Y - 1, 0)));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 6, 12, 30, 100, 900})
    void theSamePathOverAcceptedPlacementsIsCarried(int late) throws Exception {
        try (var s = new Session(late, EDGE, WEST, 90F)) {
            var client = client(s, EDGE);
            for (int block = 0; block < 10; block++) client.bridge();

            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(0, s.setbacks);
            assertEquals(EDGE.x + 10.0, s.furthestEast, 0.05);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 900})
    void aTowerOnPlacementsTheServerRefusesIsCorrected(int late) throws Exception {
        try (var s = new Session(late)) {
            s.placement = AIR;
            var client = client(s, START);
            for (int level = 0; level < 6; level++) client.pillar();
            for (int tick = 0; tick < 20; tick++) s.endTick();
            client.catchUp();

            assertTrue(s.placesHandled > 0, "the server refused no placement");
            assertEquals(START.y + 1, s.highest);
            assertFalse(client.corrected.isEmpty(), "the client is corrected");
            for (Vec3 corrected : client.corrected) {
                assertTrue(
                        corrected.y <= START.y + 1 + JUMP_HEIGHT + 1.0E-9, "a correction above a jump: " + corrected);
            }
            assertEquals(START.y, client.at.y);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 200})
    void aClimbOnPlacementsSentAsTheClientLandsIsCorrected(int late) throws Exception {
        try (var s = new Session(late)) {
            for (int y = FLOOR_Y; y < FLOOR_Y + 8; y++) {
                s.f.player.compensatedWorld.updateBlock(new BlockPos(1, y, 0), STONE);
            }
            for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            s.placement = AIR;
            s.answerLate = 3;
            var client = client(s, START);
            for (int level = 0; level < 6; level++) {
                client.pillar(new BlockPos(1, (int) client.at.y, 0), Direction.WEST, true);
            }
            for (int tick = 0; tick < 20; tick++) s.endTick();
            client.catchUp();

            assertTrue(s.highest <= START.y + 2, "the client climbed to " + s.highest);
            assertFalse(client.corrected.isEmpty(), "the client is corrected");
            for (Vec3 corrected : client.corrected) {
                assertTrue(
                        corrected.y <= START.y + 1 + JUMP_HEIGHT + 1.0E-9, "a correction above a jump: " + corrected);
            }
            assertEquals(START.y, client.at.y);
        }
    }

    /** A client at rest at {@code at} that reads what the server writes as late as it answers pings. */
    private static Client client(Session s, Vec3 at) {
        var client = new Client(s, at);
        s.readsTeleports = true;
        s.move(at, true);
        s.endTick();
        s.settle();
        return client;
    }

    private static double jumpHeight() {
        double height = 0;
        for (double velocity = 0.42F; velocity > 0; velocity = (velocity - 0.08) * (double) 0.98F) height += velocity;
        return height;
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
