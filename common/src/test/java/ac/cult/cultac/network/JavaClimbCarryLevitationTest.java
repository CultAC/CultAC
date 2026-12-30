package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveMobEffect;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateMobEffect;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A player pushes into the wall behind a ladder. LivingEntity#handleRelativeFrictionAndCalculateMovement leaves 0.2
 * after the horizontal collision, and LivingEntity#travelInAir moves that 0.2 by a fifth of the way to
 * 0.05 * (amplifier + 1) in place of gravity while the player holds levitation, so the next move rises
 * (0.2 + (0.05 * (amplifier + 1) - 0.2) * 0.2) * 0.98F.
 */
class JavaClimbCarryLevitationTest {
    private static final String LEVITATION = "minecraft:levitation";
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double SLIDE = -0.15F;
    private static final double GRAVITY_CLIMB = (0.2 - 0.08) * 0.98F;
    private static final double FLOATING_CLIMB = 0.2 * 0.98F;
    // LivingEntity#travelInWater: the climbing 0.2, its 0.8F and a sixteenth of gravity, whatever the effects.
    private static final double WATER_CLIMB = 0.2 * 0.8F - 0.08 / 16.0;
    // Against the north-facing ladder's plate at z = 13/16, well above the floor.
    private static final Vec3 AT_LADDER = new Vec3(0.5, FLOOR_Y + 4, 0.8125 - 0.3);

    @Test
    void aClimbRisesWithLevitationOn12111() throws Exception {
        climbsAtEveryAmplifier(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    @Test
    void aClimbRisesWithLevitationOn262() throws Exception {
        climbsAtEveryAmplifier(ProtocolVersion.V26_2, ClientVersion.V_26_2);
    }

    @Test
    void aClimbRisesWithLevitationOn263() throws Exception {
        climbsAtEveryAmplifier(ProtocolVersion.V26_3, ClientVersion.V_26_3);
    }

    @Test
    void levitationStartsWithTheTickThatHandlesIt() throws Exception {
        try (var f = onALadder()) {
            slide(f);
            int added = add(f, LEVITATION, 0);
            assertExact(rise(f, GRAVITY_CLIMB));
            f.pongThrough(added);
            assertExact(rise(f, GRAVITY_CLIMB));
            assertExact(rise(f, climb(0)));
            assertExact(rise(f, climb(0)));
        }
        try (var f = onALadder()) {
            slide(f);
            add(f, LEVITATION, 0);
            assertRejected(rise(f, climb(0)), "VerticalOffset");
        }
        try (var f = onALadder()) {
            slide(f);
            f.pongThrough(add(f, LEVITATION, 0));
            assertRejected(rise(f, climb(0)), "VerticalOffset");
        }
    }

    @Test
    void levitationEndsWithTheTickThatHandlesItsRemoval() throws Exception {
        try (var f = levitatingOnALadder(0)) {
            slide(f);
            int removed = remove(f, LEVITATION);
            assertExact(rise(f, climb(0)));
            f.pongThrough(removed);
            assertExact(rise(f, climb(0)));
            assertExact(rise(f, GRAVITY_CLIMB));
        }
        try (var f = levitatingOnALadder(0)) {
            slide(f);
            f.pongThrough(remove(f, LEVITATION));
            assertExact(rise(f, climb(0)));
            assertRejected(rise(f, climb(0)), "VerticalOffset");
        }
    }

    @Test
    void aNewAmplifierStartsWithTheTickThatHandlesIt() throws Exception {
        try (var f = levitatingOnALadder(0)) {
            slide(f);
            int changed = add(f, LEVITATION, 1);
            assertExact(rise(f, climb(0)));
            f.pongThrough(changed);
            assertExact(rise(f, climb(0)));
            assertExact(rise(f, climb(1)));
        }
        try (var f = levitatingOnALadder(0)) {
            slide(f);
            f.pongThrough(add(f, LEVITATION, 1));
            assertRejected(rise(f, climb(1)), "VerticalOffset");
        }
    }

    /** LivingEntity#travelInAir takes the gravity of its own tick off the 0.2. */
    @Test
    void newGravityStartsWithTheTickThatHandlesIt() throws Exception {
        try (var f = onALadder()) {
            var self = f.player.compensatedEntities.getSelf();
            slide(f);
            self.gravity = 0.0;
            assertExact(rise(f, GRAVITY_CLIMB));
            assertExact(rise(f, FLOATING_CLIMB));
            self.gravity = 0.08;
            assertExact(rise(f, FLOATING_CLIMB));
            assertExact(rise(f, GRAVITY_CLIMB));
        }
        try (var f = onALadder()) {
            slide(f);
            f.player.compensatedEntities.getSelf().gravity = 0.0;
            assertRejected(rise(f, FLOATING_CLIMB), "VerticalOffset");
        }
    }

    @Test
    void levitationReplacesSlowFallingAndMissingGravity() throws Exception {
        try (var f = levitatingOnALadder(0)) {
            f.pongThrough(add(f, "minecraft:slow_falling", 0));
            slide(f);
            assertExact(rise(f, climb(0)));
            assertExact(rise(f, climb(0)));
        }
        try (var f = levitatingOnALadder(0)) {
            f.player.compensatedEntities.getSelf().hasGravity = false;
            slide(f);
            assertExact(rise(f, climb(0)));
            assertExact(rise(f, climb(0)));
        }
    }

    @Test
    void aClimbInWaterIgnoresLevitation() throws Exception {
        try (var f = inWaterAtALadder(true)) {
            assertExact(rise(f, WATER_CLIMB));
        }
        for (double other : new double[] {GRAVITY_CLIMB, climb(0), climb(4), 0.5}) {
            assertEquals(waterOffset(false, other), waterOffset(true, other), "rise " + other);
        }
        assertTrue(waterOffset(true, 0.5) > 0.1);
    }

    private static double waterOffset(boolean levitating, double y) throws Exception {
        try (var f = inWaterAtALadder(levitating)) {
            return rise(f, y).getOffset();
        }
    }

    @Test
    void noOtherClimbIsAccepted() throws Exception {
        for (double other : new double[] {climb(1), GRAVITY_CLIMB}) {
            try (var f = levitatingOnALadder(0)) {
                slide(f);
                for (int tick = 0; tick < 2; tick++) assertExact(rise(f, climb(0)));
                PredictionResult result = rise(f, other);
                assertFalse(exact(result) || result.isExempt(), describe(result));
            }
        }
        try (var f = onALadder()) {
            slide(f);
            assertExact(rise(f, GRAVITY_CLIMB));
            assertRejected(rise(f, climb(0)), "VerticalOffset");
        }
    }

    private static void climbsAtEveryAmplifier(ProtocolVersion protocol, ClientVersion client) throws Exception {
        for (int amplifier : new int[] {0, 1, 4}) {
            try (var f = ladder(new JavaTickFixture(protocol, client))) {
                f.pongThrough(add(f, LEVITATION, amplifier));
                slide(f);
                for (int tick = 0; tick < 3; tick++) assertExact(rise(f, climb(amplifier)));
            }
        }
    }

    private static double climb(int amplifier) {
        return (0.2 + (0.05 * (amplifier + 1) - 0.2) * 0.2) * 0.98F;
    }

    private static JavaTickFixture onALadder() throws Exception {
        return ladder(new JavaTickFixture());
    }

    private static JavaTickFixture levitatingOnALadder(int amplifier) throws Exception {
        var f = onALadder();
        f.pongThrough(add(f, LEVITATION, amplifier));
        return f;
    }

    /** A ladder column and its wall, the player falling against the plate faster than the climbable clamp. */
    private static JavaTickFixture ladder(JavaTickFixture f) {
        column(f, BlockIds.LADDER.defaultState());
        f.place(AT_LADDER, new Vec3(0, -0.2, 0));
        f.input(FORWARD);
        return f;
    }

    /** A player in water, after one tick at rest against a waterlogged ladder. */
    private static JavaTickFixture inWaterAtALadder(boolean levitating) throws Exception {
        var f = new JavaTickFixture();
        f.water(new BlockPos(-3, FLOOR_Y, -3), new BlockPos(3, FLOOR_Y + 9, 3));
        column(f, BlockProps.WATERLOGGED.with(BlockIds.LADDER.defaultState(), true));
        if (levitating) f.pongThrough(add(f, LEVITATION, 0));
        f.place(AT_LADDER, Vec3.ZERO);
        f.input(FORWARD);
        assertExact(rise(f, 0));
        return f;
    }

    private static void column(JavaTickFixture f, int ladder) {
        for (int y = FLOOR_Y; y < FLOOR_Y + 10; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), ladder);
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 1), BlockIds.STONE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = f.player.lastTickXRot = 0.0F;
        f.player.yRot = f.player.lastTickYRot = 0.0F;
    }

    private static void slide(JavaTickFixture f) {
        assertExact(rise(f, SLIDE));
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    /** The next client tick, {@code y} above the last one and still against the wall. */
    private static PredictionResult rise(JavaTickFixture f, double y) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        Vec3 to = new Vec3(f.player.x, f.player.y + y, f.player.z);
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, f.player.xRot, f.player.yRot, false, true, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(result != before, "the tick committed no prediction");
        return result;
    }

    /** The transaction that proves the client handled the effect. */
    private static int add(JavaTickFixture f, String effect, int amplifier) {
        var packet = new ClientboundUpdateMobEffect(f.player.entityID, effect, amplifier);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_MOB_EFFECT, packet, false);
        f.player.packetEntityReplication.onUpdateMobEffect(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static int remove(JavaTickFixture f, String effect) {
        var packet = new ClientboundRemoveMobEffect(f.player.entityID, effect);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_MOB_EFFECT, packet, false);
        f.player.packetEntityReplication.onRemoveMobEffect(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }
}
