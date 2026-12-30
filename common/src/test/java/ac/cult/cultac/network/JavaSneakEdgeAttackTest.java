package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client holding shift at the floor's x = 9 edge attacks a player on a tick the edge shortens. Minecraft#tick
 * runs Player#attack before LocalPlayer#tick, so Player#causeExtraKnockback's (0.6, 1, 0.6) damping and
 * setSprinting(false) come before LivingEntity#travel builds the delta Player#maybeBackOffFromEdge shortens, and
 * deltaMovement keeps that whole delta for the next tick.
 */
class JavaSneakEdgeAttackTest {
    private static final int TARGET = 200;
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_IN_WATER =
            new ServerboundPlayerInput(true, false, true, false, false, true, false);
    private static final ServerboundPlayerInput WADE =
            new ServerboundPlayerInput(true, false, true, false, false, false, false);
    private static final ServerboundPlayerInput RUN =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput RUN_SHIFT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    // The floor ends at x = 9; the player's box overhangs it by 0.299.
    private static final double EDGE_X = 9.299;
    private static final float STONE_FRICTION = 0.6F;

    /**
     * Flowing water over the edge pushes the crouched player toward the drop while the edge holds its x. An attack
     * with knockback on a held tick damps the carried delta before the current and the keys add to it, and the
     * release moves on all of it.
     */
    @Test
    void anAttackOnAWaterEdgeTickCarriesTheHeldDeltaMovement() throws Exception {
        try (var s = new Scene()) {
            PredictionResult release = s.waterRelease(0.0);
            assertTrue(s.attackTick.isSneakEdgeCarried(), describe(s.attackTick));
            assertTrue(exact(release), describe(release));
        }
    }

    /**
     * A sprinting player holding shift on a dry edge attacks on a held tick. setSprinting(false) removes the sprint
     * modifier, LocalPlayer#aiStep cannot sprint again while crouching, and the held delta is built at the
     * non-sprinting getSpeed(): the release moves on it.
     */
    @Test
    void aSprintingAttackOnADryEdgeTickCarriesTheNonSprintDelta() throws Exception {
        try (var s = new Scene()) {
            PredictionResult release = s.groundRelease();
            assertTrue(s.attackTick.isSneakEdgeCarried(), describe(s.attackTick));
            assertTrue(exact(release), describe(release));
        }
    }

    /**
     * The next tick starts only from the damped delta built at the non-sprinting getSpeed(): neither the delta built
     * at the sprinting getSpeed() nor one without the damping.
     */
    @Test
    void aDryEdgeAttackTickCarriesNeitherTheSprintSpeedNorTheUndampedDelta() throws Exception {
        try (var s = new Scene()) {
            PredictionResult release = s.groundRelease();
            double walk = s.nextStartX(0.1F, 0.6D);
            assertTrue(Math.abs(s.nextStartX(0.13F, 0.6D) - walk) > 1.0E-3);
            assertTrue(Math.abs(s.nextStartX(0.1F, 1.0D) - walk) > 1.0E-3);
            // A client that slows by the shift key on the tick that presses it keeps less of that tick's input.
            double slowedAtPress = walk - s.pressInputGap * 0.6D * STONE_FRICTION * 0.91F;
            for (PredictionResult reality : release.getRealities()) {
                double x = reality.getInitialStartingVel().x;
                assertEquals(
                        Math.abs(x - walk) < Math.abs(x - slowedAtPress) ? walk : slowedAtPress,
                        x,
                        1.0E-7,
                        describe(release));
            }
        }
    }

    private static final class Scene implements AutoCloseable {
        private final JavaTickFixture f;
        private final PacketPlayerAttack attacks = new PacketPlayerAttack();
        private PredictionResult attackTick;
        // The ground scene's deltaMovement before the attack tick's damping.
        private double beforeAttackX;
        // What the pressing tick's unslowed input keeps over a slowed one until the attack tick.
        private double pressInputGap;

        Scene() throws Exception {
            f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        }

        /**
         * The crouched wader held at the edge for four ticks, an attack on the fifth, then the release {@code further}
         * past the deltaMovement on x.
         */
        PredictionResult waterRelease(double further) {
            int flowing = DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "1");
            for (int z = -8; z <= 8; z++) {
                for (int x = -8; x <= 8; x++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.WATER.defaultState());
                }
                f.player.compensatedWorld.updateBlock(new BlockPos(9, FLOOR_Y, z), flowing);
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.combatAttributes.onServerSnapshot(
                    new AttributeSnapshot("minecraft:attack_knockback", 1.0D, List.of()));
            float yaw = 0.0F;
            rotate(yaw, 20.0F);
            double x = EDGE_X;
            double z = 0.5;
            f.place(new Vec3(x, FLOOR_Y, z), Vec3.ZERO);
            f.addRemotePlayer(TARGET, new Vec3(x, FLOOR_Y, z + 1.5), GameMode.SURVIVAL);
            fullStrength();
            // The source at x = 8 and the level-1 water at x = 9 both flow +x: the player current is 0.014 along x.
            f.input(SHIFT);
            assertTrue(exact(tick(new Vec3(EDGE_X, FLOOR_Y, z), true)));
            double velocityX = 0.014D * 0.8F;
            double velocityZ = 0.0;

            f.input(SNEAK_IN_WATER);
            Vec3 input = ClientMoveInput.of(f, SNEAK_IN_WATER, 0.3F, 0.02F, yaw);
            for (int tick = 0; tick < 5; tick++) {
                if (tick == 4) {
                    attack();
                    velocityX *= 0.6D;
                    velocityZ *= 0.6D;
                }
                velocityX += 0.014D + input.x;
                velocityZ += input.z;
                x += backedOff(x, velocityX);
                z += velocityZ;
                PredictionResult result = tick(new Vec3(x, FLOOR_Y, z), true);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
                if (tick == 4) attackTick = result;
                velocityX *= 0.8F;
                velocityZ *= 0.8F;
            }

            // Still crouched from the held shift.
            Vec3 release = ClientMoveInput.of(f, WADE, 0.3F, 0.02F, yaw);
            f.input(WADE);
            return tick(
                    new Vec3(x + velocityX + 0.014D + release.x + further, FLOOR_Y, z + velocityZ + release.z), true);
        }

        /**
         * A sprinting player holds shift at the edge, which takes every move toward the drop back to nothing, and on
         * the third held tick attacks, sending STOP_SPRINTING; the next tick releases every key and moves on the
         * delta the attack tick built at the non-sprinting getSpeed().
         */
        PredictionResult groundRelease() {
            f.addRemotePlayer(TARGET, new Vec3(EDGE_X, FLOOR_Y, 2.0), GameMode.SURVIVAL);
            float yaw = -90.0F;
            rotate(yaw, 0.0F);
            double velocityX = 0.1;
            fullStrength();
            f.place(new Vec3(EDGE_X, FLOOR_Y, 0.5), new Vec3(velocityX, 0.0, 0.0));
            f.input(RUN_SHIFT);
            f.command(PlayerCommandAction.START_SPRINTING);

            for (int tick = 0; tick < 3; tick++) {
                float speed = 0.13F;
                if (tick == 2) {
                    attack();
                    f.command(PlayerCommandAction.STOP_SPRINTING);
                    beforeAttackX = velocityX;
                    velocityX *= 0.6D;
                    speed = 0.1F;
                }
                // The crouch LocalPlayer#aiStep sets from shift reaches LocalPlayer#modifyInput a tick later.
                Vec3 input = ClientMoveInput.of(f, RUN, tick == 0 ? 1.0F : 0.3F, frictionInfluenced(speed), yaw);
                PredictionResult result =
                        tick(new Vec3(EDGE_X + backedOff(EDGE_X, velocityX + input.x), FLOOR_Y, 0.5), true);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
                if (tick == 2) attackTick = result;
                if (tick == 0) pressInputGap = input.x * (1.0F - 0.3F);
                if (tick < 2) pressInputGap *= STONE_FRICTION * 0.91F;
                velocityX = (velocityX + input.x) * STONE_FRICTION * 0.91F;
            }
            f.input(NONE);
            return tick(new Vec3(EDGE_X + velocityX, FLOOR_Y, 0.5), true);
        }

        /**
         * The ground scene's start after the attack tick for a delta built at {@code speed} from the deltaMovement
         * {@code damping} kept: LivingEntity#travel's friction on stone.
         */
        double nextStartX(float speed, double damping) {
            Vec3 input = ClientMoveInput.of(f, RUN, 0.3F, frictionInfluenced(speed), -90.0F);
            return (beforeAttackX * damping + input.x) * STONE_FRICTION * 0.91F;
        }

        /** Player#maybeBackOffFromEdge's x of {@code deltaX} at {@code x}: 0.05 steps back while the box could fall. */
        private static double backedOff(double x, double deltaX) {
            double moved = deltaX;
            while (moved != 0.0 && x - 0.3 + 1.0E-7 + moved >= 9.0) {
                moved = Math.abs(moved) <= 0.05 ? 0.0 : moved - 0.05;
            }
            return moved;
        }

        /** LivingEntity#getFrictionInfluencedSpeed on stone. */
        private static float frictionInfluenced(float speed) {
            return speed * (0.21600002F / (STONE_FRICTION * STONE_FRICTION * STONE_FRICTION));
        }

        /** Player#getAttackStrengthScale reaches full strength over twenty idle client ticks. */
        private void fullStrength() {
            for (int tick = 0; tick < 20; tick++) tickEnd();
        }

        private void attack() {
            var packet =
                    new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            attacks.onInteract(f.event(ServerboundPackets.INTERACT, packet), f.player, packet);
        }

        private void tickEnd() {
            var packet = ServerboundPackets.CLIENT_TICK_END.opaqueValue();
            attacks.onClientTickEnd(f.event(ServerboundPackets.CLIENT_TICK_END, packet), f.player, packet);
            f.tickEnd();
        }

        private PredictionResult tick(Vec3 to, boolean onGround) {
            PredictionResult before =
                    f.player.checkManager.getSimulationProcessor().getLastPrediction();
            f.move(to, onGround);
            tickEnd();
            PredictionResult result =
                    f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertNotNull(result);
            assertTrue(result != before, "the tick committed no prediction");
            return result;
        }

        private void rotate(float yaw, float pitch) {
            f.player.xRot = yaw;
            f.player.yRot = pitch;
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
