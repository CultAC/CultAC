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
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.util.List;
import org.junit.jupiter.api.Test;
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
    private static final int COBBLESTONE = state("cobblestone");
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** Past the middle of the floor's last block, the feet still on it. */
    private static final Vec3 EDGE = new Vec3(9.2, FLOOR_Y, 0.5);
    /** No box further east rests on the floor. */
    private static final double FLOOR_END = 9.0 + HALF_WIDTH;

    /** No tick of a walk off the floor ends further east: it covers less than 0.22. */
    private static final double LEFT_FLOOR = FLOOR_END + 0.22;

    private static final BlockPos PAST_FLOOR = new BlockPos(9, FLOOR_Y - 1, 0);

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
    @ValueSource(ints = {0, 6, 12, 30, 100, 900})
    void theSameTowerOnAcceptedPlacementsClimbs(int late) throws Exception {
        try (var s = new Session(late)) {
            var client = client(s, START);
            for (int level = 0; level < 6; level++) {
                client.pillar();
                for (int standing = 0; standing < 3; standing++) s.endTick();
            }

            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(0, s.setbacks);
            assertEquals(START.y + 6, s.highest);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 900})
    void aClimbOnPlacementsTheServerRefusesAgainstAWallIsCorrected(int late) throws Exception {
        try (var s = new Session(late)) {
            for (int y = FLOOR_Y; y < FLOOR_Y + 8; y++) {
                s.f.player.compensatedWorld.updateBlock(new BlockPos(1, y, 0), STONE);
            }
            for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            s.placement = AIR;
            var client = client(s, START);
            for (int level = 0; level < 6; level++) {
                client.pillar(new BlockPos(1, (int) client.at.y, 0), Direction.WEST);
            }
            for (int tick = 0; tick < 20; tick++) s.endTick();
            client.catchUp();

            assertEquals(2, s.placesHandled, "the server receives the second use on the wall");
            assertEquals(START.y + 1, s.highest);
            assertFalse(client.corrected.isEmpty(), "the client is corrected");
            for (Vec3 corrected : client.corrected) {
                assertTrue(
                        corrected.y <= START.y + 1 + JUMP_HEIGHT + 1.0E-9, "a correction above a jump: " + corrected);
            }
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

    @ParameterizedTest
    @ValueSource(ints = {200, 900})
    void stairsOnPlacementsTheServerRefusesAreCorrected(int late) throws Exception {
        try (var s = new Session(late, EDGE, WEST, 90F)) {
            s.placement = AIR;
            var client = client(s, EDGE);
            for (int stair = 0; stair < 6; stair++) {
                client.pillar();
                client.bridge();
            }
            for (int tick = 0; tick < 20; tick++) s.endTick();
            client.catchUp();

            assertTrue(s.placesHandled > 0, "the server refused no placement");
            assertEquals(List.of(), s.groundPast(FLOOR_END, EDGE.y + 1), s.flags.toString());
            assertEquals(EDGE.y + 1, s.highest);
            assertFalse(client.corrected.isEmpty(), "the client is corrected");
            for (Vec3 corrected : client.corrected) {
                assertTrue(corrected.x < LEFT_FLOOR, "a correction past the floor: " + corrected);
                assertTrue(corrected.y <= EDGE.y + 1 + JUMP_HEIGHT + 1.0E-9, "a correction above a jump: " + corrected);
            }
            assertEquals(EDGE.y, client.at.y);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 6, 12, 30, 100, 900})
    void theSameStairsOnAcceptedPlacementsClimb(int late) throws Exception {
        try (var s = new Session(late, EDGE, WEST, 90F)) {
            var client = client(s, EDGE);
            for (int stair = 0; stair < 6; stair++) {
                client.pillar();
                for (int standing = 0; standing < 3; standing++) s.endTick();
                client.bridge();
            }

            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(0, s.setbacks);
            assertEquals(EDGE.y + 6, s.highest);
            assertEquals(EDGE.x + 6.0, s.furthestEast, 0.05);
        }
    }

    @Test
    void aClientStandsOnEachPlacementUntilHandleBlockChangedAck() throws Exception {
        try (var s = new Session(30)) {
            s.placement = AIR;
            var client = client(s, START);
            for (int placement = 0; placement < 3; placement++) {
                client.pillar();
                for (int standing = 0; standing < 3; standing++) s.endTick();
                assertEquals(START.y + 1, client.at.y);
                client.drop();
                client.walkEast(1.0);
            }

            assertEquals(3, s.placesHandled);
            assertTrue(client.corrected.isEmpty(), client.corrected.toString());
            assertEquals(0, s.setbacks);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(START.y + 1, s.highest);
            assertEquals(START.x + 3.0, s.furthestEast, 0.05);
        }
    }

    @Test
    void aPositionOnAPlacementTheServerRefusedIsNoSetbackTarget() throws Exception {
        try (var s = new Session(40, EDGE, WEST, 90F)) {
            s.placement = AIR;
            var client = client(s, EDGE);
            client.bridge();
            for (int tick = 0; tick < 6; tick++) s.endTick();

            assertTrue(client.corrected.isEmpty(), client.corrected.toString());
            assertEquals(0, s.setbacks);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(EDGE.x + 1.0, s.furthestEast, 0.05);
            assertEquals(STONE, s.world(PAST_FLOOR), "the client has not applied the acknowledgement");
            double safe = s.f.player.getSetbackTeleportUtil().safePosition().getPos().x;
            assertTrue(safe < LEFT_FLOOR, "the setback target left the floor: x " + safe);
        }
    }

    @Test
    void aPlacementIsPredictedAgainstABlockTheServerHolds() throws Exception {
        try (var s = new Session(200, EDGE, WEST, 90F)) {
            s.placement = AIR;
            var client = client(s, EDGE);
            client.place(new BlockPos(8, FLOOR_Y - 1, 0), Direction.EAST);
            client.place(PAST_FLOOR, Direction.EAST);
            s.endTick();

            assertEquals(2, s.placesHandled);
            var world = s.f.player.compensatedWorld;
            Vec3 first = new Vec3(9.5, FLOOR_Y, 0.5);
            Vec3 second = new Vec3(10.5, FLOOR_Y, 0.5);
            assertFalse(
                    world.meetsRefusalUnderClient(first, first, () -> standing(first), () -> standing(first)),
                    "the client stands on its first placement");
            assertTrue(
                    world.meetsRefusalUnderClient(second, second, () -> standing(second), () -> standing(second)),
                    "the second stands against no server block");
        }
    }

    @Test
    void aPlacementRefusedAwayFromThePlayerChangesNothingForIt() throws Exception {
        try (var s = new Session(3)) {
            s.placement = AIR;
            var client = client(s, START);
            client.place(new BlockPos(3, FLOOR_Y - 1, 0), Direction.UP);
            s.endTick();
            client.walkEast(1.0);
            for (int tick = 0; tick < 6; tick++) s.endTick();

            assertEquals(1, s.placesHandled);
            assertEquals(0, s.setbacks);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(new BlockPos(3, FLOOR_Y, 0)));
            double safe = s.f.player.getSetbackTeleportUtil().safePosition().getPos().x;
            assertTrue(safe > START.x + 0.9, "the setback target stayed at x " + safe);
        }
    }

    @Test
    void aPlacementTheServerAcceptsTicksLateCarriesThePlayer() throws Exception {
        try (var s = new Session(3, EDGE, WEST, 90F)) {
            s.answerLate = 2;
            var client = client(s, EDGE);
            client.bridge();
            for (int tick = 0; tick < 6; tick++) s.endTick();

            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(0, s.setbacks);
            assertEquals(EDGE.x + 1.0, s.furthestEast, 0.05);
            assertEquals(STONE, s.world(PAST_FLOOR));
            double safe = s.f.player.getSetbackTeleportUtil().safePosition().getPos().x;
            assertTrue(safe > FLOOR_END + 0.5, "the setback target stayed at x " + safe);
        }
    }

    @Test
    void theBlockTheServerLeavesInPlaceOfAPlacementStandsFromItsAnswerOn() throws Exception {
        try (var s = new Session(12, EDGE, WEST, 90F)) {
            s.placement = COBBLESTONE;
            var client = client(s, EDGE);
            client.place(new BlockPos(8, FLOOR_Y - 1, 0), Direction.EAST);
            assertEquals(STONE, s.world(PAST_FLOOR), "the server has not answered");
            s.endTick();
            assertEquals(STONE, s.world(PAST_FLOOR), "the client has not applied the acknowledgement");
            for (int tick = 0; tick < 12; tick++) s.endTick();
            assertEquals(COBBLESTONE, s.world(PAST_FLOOR));
            assertFalse(s.f.player.compensatedWorld.hasPendingBlockPrediction(PAST_FLOOR));

            client.await();
            client.walkEast(1.0);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(EDGE.x + 1.0, s.furthestEast, 0.05);
            client.bridge();
            assertEquals(2, s.placesHandled, "the server receives the use on the block it left");
            for (int tick = 0; tick < 14; tick++) s.endTick();
            assertEquals(COBBLESTONE, s.world(PAST_FLOOR));
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(0, s.setbacks);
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

    private static void assertAt(Vec3 expected, Vec3 actual) {
        assertEquals(expected.x, actual.x, 1.0E-6, actual.toString());
        assertEquals(expected.y, actual.y, 1.0E-6, actual.toString());
        assertEquals(expected.z, actual.z, 1.0E-6, actual.toString());
    }

    private static double jumpHeight() {
        double height = 0;
        for (double velocity = 0.42F; velocity > 0; velocity = (velocity - 0.08) * (double) 0.98F) height += velocity;
        return height;
    }

    /** The box of a standing player at {@code at}. */
    private static SimpleCollisionBox standing(Vec3 at) {
        return GetBoundingBox.getBoundingBoxFromPosAndSize(at.x, at.y, at.z, 0.6F, 1.8F);
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
