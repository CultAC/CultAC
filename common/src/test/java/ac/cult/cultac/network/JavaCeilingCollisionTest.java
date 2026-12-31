package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Entity#collide moves along Y first, and Shapes#collide ends a rise at the nearest ceiling face over the box the
 * client's pose gives it (Entity#getDimensions): standing 1.8, crouching 1.5, crawling 0.6.
 */
class JavaCeilingCollisionTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput CROUCH =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final double KNOCKBACK = 0.6D;

    @Test
    void aRiseThroughACeilingFlags26_3() throws Exception {
        try (var f = standingUnder(new JavaTickFixture(), 2)) {
            f.pongThrough(f.velocity(new Vec3(0.0, 0.42, 0.0)));
            assertFlagged(f.tick(at(FLOOR_Y + 0.42), false));
        }
    }

    /** A standing box stops 0.2 under a ceiling two blocks up; the crouching box's face is not the client's. */
    @Test
    void aStandingRiseDoesNotStopAtTheCrouchingFace() throws Exception {
        try (var f = standingUnder(new JavaTickFixture(), 2)) {
            f.pongThrough(f.velocity(new Vec3(0.0, KNOCKBACK, 0.0)));
            assertFlagged(f.tick(at(FLOOR_Y + 2 - (double) Pose.CROUCHING.height), false));
        }
    }

    @Test
    void aCrouchingRiseDoesNotStopAtTheStandingFace() throws Exception {
        try (var f = crouchingUnder(new JavaTickFixture(), 2)) {
            f.pongThrough(f.velocity(new Vec3(0.0, KNOCKBACK, 0.0)));
            assertFlagged(f.tick(at(FLOOR_Y + 2 - (double) Pose.STANDING.height), false));
        }
    }

    @Test
    void aRiseIntoACornerPastEveryCeilingFlags() throws Exception {
        try (var f = cornerUnderCeilings(new JavaTickFixture())) {
            f.pongThrough(f.velocity(new Vec3(0.85, 2.3, 0.9)));
            assertFlagged(f.tick(cornerEnd(FLOOR_Y + 2.3), false));
        }
    }

    @Test
    void aRiseOnTheTickAfterAShrinkFlagsAtTheOldBoxFace() throws Exception {
        try (var f = standingUnder(new JavaTickFixture(), 2)) {
            f.pongThrough(sendScale(f, -0.5));
            assertExact(f.tick(at(FLOOR_Y), true));
            f.pongThrough(f.velocity(new Vec3(0.0, 1.5, 0.0)));
            assertFlagged(f.tick(at(FLOOR_Y + 2 - (double) Pose.STANDING.height), false));
        }
    }

    @Test
    void aRisePastTheFaceOfEveryPoseBoxFlags1_21_4() throws Exception {
        try (var f = crouchingUnder(new JavaTickFixture(ProtocolVersion.V1_21_4, ClientVersion.V_1_21_4), 2)) {
            f.pongThrough(f.velocity(new Vec3(0.0, 1.5, 0.0)));
            assertFlagged(f.tick(at(FLOOR_Y + 1.5), false));
        }
    }

    /** {@code f} standing on the floor, with a stone layer {@code blocks} above the floor. */
    private static JavaTickFixture standingUnder(JavaTickFixture f, int blocks) {
        layer(f, blocks);
        f.place(at(FLOOR_Y), new Vec3(0.0, RESTING_Y, 0.0));
        f.input(NONE);
        assertExact(f.tick(at(FLOOR_Y), true));
        assertEquals(Pose.STANDING, f.player.pose);
        return f;
    }

    /** {@code f} holding shift on the floor for a tick, so Player#updatePlayerPose has crouched it. */
    private static JavaTickFixture crouchingUnder(JavaTickFixture f, int blocks) {
        layer(f, blocks);
        f.place(at(FLOOR_Y), new Vec3(0.0, RESTING_Y, 0.0));
        f.input(CROUCH);
        assertExact(f.tick(at(FLOOR_Y), true));
        assertEquals(Pose.CROUCHING, f.player.pose);
        return f;
    }

    /**
     * {@code f} standing on the floor at the start column (0, 0), with ceilings 3, 2 and 4 blocks up over it, over
     * (1, 0) and over (0, 1), and one block on the floor at (1, 1).
     */
    private static JavaTickFixture cornerUnderCeilings(JavaTickFixture f) {
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 3, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y + 2, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 4, 1), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, 1), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(at(FLOOR_Y), new Vec3(0.0, RESTING_Y, 0.0));
        f.input(NONE);
        assertExact(f.tick(at(FLOOR_Y), true));
        return f;
    }

    /** The end of the corner rise at {@code y}: Z, then X, both above the block at (1, 1). */
    private static Vec3 cornerEnd(double y) {
        return new Vec3(0.5 + 0.85, y, 0.5 + 0.9);
    }

    /** An update_attributes adding {@code added} to the player's scale; the transaction of its trailing ping. */
    private static int sendScale(JavaTickFixture f, double added) {
        var packet = new ClientboundUpdateAttributes(
                f.player.entityID,
                List.of(new AttributeSnapshot(
                        "minecraft:scale",
                        1.0,
                        List.of(new AttributeModifier("test:modifier", added, AttributeModifier.Operation.ADD_VALUE)))));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, packet, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static void layer(JavaTickFixture f, int dy) {
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + dy, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static Vec3 at(double y) {
        return new Vec3(0.5, y, 0.5);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    private static void assertFlagged(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertTrue(
                result.getFlags().stream()
                        .map(flag -> flag.getCheck().getCheckName())
                        .anyMatch(name -> name.equals("VerticalOffset") || name.equals("Simulation")),
                describe(result));
    }
}
