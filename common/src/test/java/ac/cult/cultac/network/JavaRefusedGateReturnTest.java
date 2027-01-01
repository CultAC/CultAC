package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A gate the client opened with a use the server does not receive closes again when the client applies the answer.
 * ClientLevel#syncBlockState then returns a client inside the gate to where it opened it; from 26.1 not after a
 * teleport in between.
 */
class JavaRefusedGateReturnTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockPos GATE = new BlockPos(0, FLOOR_Y, 1);
    private static final int OPEN = gate("true");
    private static final int CLOSED = gate("false");
    private static final int STONE = REGISTRY.block("minecraft:stone").defaultState();
    /** Against the closed gate, which is a quarter of a block thick. */
    private static final Vec3 AT_GATE = new Vec3(0.5, FLOOR_Y, 1.375 - 0.6F / 2.0);
    private static final Vec3 IN_GATE = new Vec3(0.5, FLOOR_Y, 1.5);
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double FRICTION = 0.6F * 0.91F;
    private static final int USE = 1;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_4"})
    void theClosingGateReturnsTheClientToWhereItOpenedIt(ClientVersion version) throws Exception {
        try (var f = insideTheGate(version)) {
            answer(f);
            assertEquals(AT_GATE.z, f.player.z, 1.0E-9, "the client stands where it opened the gate");
            PredictionResult pressed = f.tick(AT_GATE, true);
            assertTrue(pressed.getFlags().isEmpty(), describe(pressed));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_4"})
    void aWalkThroughTheClosedGateIsRejected(ClientVersion version) throws Exception {
        try (var f = insideTheGate(version)) {
            answer(f);
            PredictionResult walk = f.tick(new Vec3(AT_GATE.x, AT_GATE.y, AT_GATE.z + 0.4), true);
            assertTrue(walk.getOffset() > 0.1, describe(walk));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_4"})
    void aTeleportAfterTheUseKeepsOnlyNewerClientsWhereTheyAre(ClientVersion version) throws Exception {
        try (var f = insideTheGate(version)) {
            double inside = f.player.z;
            f.player.compensatedWorld.onClientTeleport();
            answer(f);
            double expected = version == ClientVersion.V_1_21_11 ? AT_GATE.z : inside;
            assertEquals(expected, f.player.z, 1.0E-9);
        }
    }

    /** The correction in flight vouches for a use made within a step of it, no higher and not inside a block. */
    @Test
    void aUseMadeWithACorrectionInFlightReturnsTheClientOnlyBesideTheCorrection() throws Exception {
        assertEquals(new Vec3(0.5, FLOOR_Y, 0.9), returnedTo(new Vec3(0.5, FLOOR_Y, 0.9)));
        assertEquals(IN_GATE, returnedTo(new Vec3(0.5, FLOOR_Y, 0.7)), "too far");
        assertEquals(IN_GATE, returnedTo(new Vec3(0.5, FLOOR_Y + 0.1, 0.9)), "higher");
        assertEquals(IN_GATE, returnedTo(new Vec3(0.5, FLOOR_Y - 0.1, 0.9)), "in the floor");
        assertEquals(IN_GATE, returnedTo(new Vec3(0.75, FLOOR_Y, 1.0)), "in the wall beside it");
    }

    /**
     * Where the answer to a use made at {@code at} leaves a client that walked into the gate, while the correction to
     * {@link #AT_GATE} is in flight.
     */
    private static Vec3 returnedTo(Vec3 at) throws Exception {
        try (var s = new Session(6, AT_GATE, 0.0F, 0.0F)) {
            var player = s.f.player;
            var world = player.compensatedWorld;
            world.updateBlock(GATE, CLOSED);
            world.updateBlock(new BlockPos(1, FLOOR_Y, 0), STONE);
            s.move(AT_GATE, true);
            s.endTick();
            s.settle();
            player.sendTransaction();
            s.f.pongThrough(player.lastTransactionSent.get());
            player.getSetbackTeleportUtil().executeForceResync("probe");
            assertTrue(player.getSetbackTeleportUtil().shouldBlockMovement(), "the correction is in flight");
            world.advanceClientPredictionSequence(USE);
            stand(player, at);
            world.holdClientOnly(GATE, OPEN, USE);
            stand(player, IN_GATE);
            world.handlePredictionConfirmation(USE);
            s.f.pongThrough(player.lastTransactionSent.get());
            assertFalse(world.holdsClientOnly(), "the client applied the answer");
            return new Vec3(player.x, player.y, player.z);
        }
    }

    private static void stand(CultPlayer player, Vec3 at) {
        player.x = at.x;
        player.y = at.y;
        player.z = at.z;
        player.boundingBox = GetBoundingBox.getBoundingBoxFromPosAndSize(at.x, at.y, at.z, 0.6F, 1.8F);
    }

    /** Two ticks of a walk into the gate the client opened. */
    private static JavaTickFixture insideTheGate(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var world = f.player.compensatedWorld;
        f.place(AT_GATE, Vec3.ZERO);
        f.tick(AT_GATE, true);
        world.updateBlock(GATE, CLOSED);
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
        world.advanceClientPredictionSequence(USE);
        world.holdClientOnly(GATE, OPEN, USE);
        f.input(FORWARD);
        double z = AT_GATE.z;
        double step = WALK;
        for (int tick = 0; tick < 2; tick++) {
            z += step;
            f.tick(new Vec3(AT_GATE.x, AT_GATE.y, z), true);
            step = step * FRICTION + WALK;
        }
        assertEquals(z, f.player.z, 1.0E-9, "the client walked into the open gate");
        return f;
    }

    private static void answer(JavaTickFixture f) throws Exception {
        var world = f.player.compensatedWorld;
        world.handlePredictionConfirmation(USE);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertFalse(world.holdsClientOnly(), "the client applied the answer");
        assertEquals(CLOSED, world.getBlockStateIdAt(GATE));
    }

    private static int gate(String open) {
        int state = REGISTRY.block("minecraft:oak_fence_gate").defaultState();
        return REGISTRY.with(REGISTRY.with(state, "facing", "south"), "open", open);
    }
}
