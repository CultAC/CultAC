package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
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
 * A slow-falling player slides down a ladder into its wall. LivingEntity#handleRelativeFrictionAndCalculateMovement
 * leaves 0.2 after the horizontal collision, and LivingEntity#travelInAir subtracts LivingEntity#getEffectiveGravity,
 * which reads the clamped fall still stored in deltaMovement and the effects of that tick: slow falling leaves
 * (0.2 - 0.01) * 0.98F for the next move, whatever the client handles before that move.
 */
class JavaClimbCarrySlowFallingTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double SLIDE = -0.15F;
    private static final double SLOW_FALLING_CARRY = (0.2 - 0.01) * 0.98F;
    private static final double CARRY = (0.2 - 0.08) * 0.98F;
    private static final double NO_GRAVITY_CARRY = 0.2 * 0.98F;
    // Against the north-facing ladder's plate at z = 13/16, well above the floor.
    private static final Vec3 AT_LADDER = new Vec3(0.5, FLOOR_Y + 6, 0.8125 - 0.3);

    @Test
    void theCarryKeepsSlowFallingRemovedAfterTheSlide() throws Exception {
        try (var f = onALadder()) {
            slide(f);
            f.pongThrough(removeSlowFalling(f));
            PredictionResult result = carry(f, SLOW_FALLING_CARRY);
            assertTrue(exact(result), describe(result));
        }
        try (var f = onALadder()) {
            slide(f);
            f.pongThrough(removeSlowFalling(f));
            PredictionResult result = carry(f, NO_GRAVITY_CARRY);
            assertFalse(exact(result), describe(result));
        }
    }

    @Test
    void theCarryDropsSlowFallingRemovedBeforeTheSlide() throws Exception {
        try (var f = onALadder()) {
            f.pongThrough(removeSlowFalling(f));
            slide(f);
            PredictionResult result = carry(f, CARRY);
            assertTrue(exact(result), describe(result));
        }
        try (var f = onALadder()) {
            f.pongThrough(removeSlowFalling(f));
            slide(f);
            PredictionResult result = carry(f, SLOW_FALLING_CARRY);
            assertFalse(exact(result), describe(result));
        }
    }

    @Test
    void theCarryKeepsGravityWhenSlowFallingArrivesAfterTheSlide() throws Exception {
        try (var f = onALadder(false)) {
            slide(f);
            f.pongThrough(slowFalling(f));
            PredictionResult result = carry(f, CARRY);
            assertTrue(exact(result), describe(result));
        }
        try (var f = onALadder(false)) {
            slide(f);
            f.pongThrough(slowFalling(f));
            PredictionResult result = carry(f, SLOW_FALLING_CARRY);
            assertFalse(exact(result), describe(result));
        }
    }

    @Test
    void aSlowFallThroughOpenAirGainsOnlyItsOwnGravity() throws Exception {
        double first = -0.01 * 0.98F;
        assertTrue(exact(secondTickOfASlowFall(first, (first - 0.01) * 0.98F)), "slow falling");
        assertFalse(exact(secondTickOfASlowFall(first, (first - 0.02) * 0.98F)), "a faster fall");
        assertFalse(exact(secondTickOfASlowFall(first, first)), "a glide");
    }

    /** LivingEntity#travelInFluid reads the gravity before the move, while the player still rises. */
    @Test
    void aCeilingInWaterLeavesARiseItsFullGravity() throws Exception {
        PredictionResult sinks = underAWaterCeiling(-0.08 / 16);
        assertTrue(exact(sinks), describe(sinks));
        assertFalse(exact(underAWaterCeiling(-0.007)), "a faster sink");
    }

    private static PredictionResult underAWaterCeiling(double sink) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 7, 0), BlockIds.STONE.defaultState());
            f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, FLOOR_Y + 6, 2));
            f.pongThrough(slowFalling(f));
            Vec3 start = new Vec3(0.5, FLOOR_Y + 7 - (double) 1.8F - 0.1, 0.5);
            f.place(start, new Vec3(0, 0.3, 0));
            PredictionResult hit = f.tick(start.add(0, 0.1, 0), false);
            assertTrue(exact(hit), "ceiling: " + describe(hit));
            return f.tick(start.add(0, 0.1 + sink, 0), false);
        }
    }

    private static PredictionResult secondTickOfASlowFall(double first, double second) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.pongThrough(slowFalling(f));
            Vec3 start = new Vec3(0.5, FLOOR_Y + 6, 0.5);
            f.place(start, new Vec3(0, first, 0));
            PredictionResult result = move(f, start.add(0, first, 0));
            assertTrue(exact(result), describe(result));
            return move(f, start.add(0, first + second, 0));
        }
    }

    private static JavaTickFixture onALadder() throws Exception {
        return onALadder(true);
    }

    /** A ladder column and its wall, the player falling against the plate at the climbable clamp. */
    private static JavaTickFixture onALadder(boolean slowFalling) throws Exception {
        var f = new JavaTickFixture();
        for (int y = FLOOR_Y; y < FLOOR_Y + 10; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), BlockIds.LADDER.defaultState());
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 1), BlockIds.STONE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = f.player.lastTickXRot = 0.0F;
        f.player.yRot = f.player.lastTickYRot = 0.0F;
        if (slowFalling) f.pongThrough(slowFalling(f));
        f.place(AT_LADDER, new Vec3(0, (SLIDE - (slowFalling ? 0.01 : 0.08)) * 0.98F, 0));
        f.input(FORWARD);
        return f;
    }

    private static void slide(JavaTickFixture f) {
        PredictionResult result = move(f, AT_LADDER.add(0, SLIDE, 0));
        assertTrue(exact(result), "slide: " + describe(result));
    }

    private static PredictionResult carry(JavaTickFixture f, double y) {
        return move(f, AT_LADDER.add(0, SLIDE + y, 0));
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, f.player.xRot, f.player.yRot, false, true, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(result != before, "the tick committed no prediction");
        return result;
    }

    private static int slowFalling(JavaTickFixture f) {
        var packet = new ClientboundUpdateMobEffect(f.player.entityID, "minecraft:slow_falling", 0);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_MOB_EFFECT, packet, false);
        f.player.packetEntityReplication.onUpdateMobEffect(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static int removeSlowFalling(JavaTickFixture f) {
        var packet = new ClientboundRemoveMobEffect(f.player.entityID, "minecraft:slow_falling");
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_MOB_EFFECT, packet, false);
        f.player.packetEntityReplication.onRemoveMobEffect(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }
}
