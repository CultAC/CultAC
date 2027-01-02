package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A crouching 26.3 client walks or sprints as a west piston fires. Minecraft#tick runs Level#tickBlockEntities
 * after the travel and before LocalPlayer#sendChanges, so each packet holds a travel and then a
 * PistonMovingBlockEntity#moveCollidedEntities shove that leaves the box 0.01 past the head's face. Entity#move with
 * MoverType.PISTON keeps the travel's input in Entity#deltaMovement and clears Entity#onGround.
 */
class JavaPistonSneakCarryTest {
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput RIGHT_SHIFT =
            new ServerboundPlayerInput(false, false, false, true, false, true, false);
    private static final ServerboundPlayerInput LEFT_SHIFT =
            new ServerboundPlayerInput(false, false, true, false, false, true, false);
    private static final ServerboundPlayerInput FORWARD_LEFT_SHIFT =
            new ServerboundPlayerInput(true, false, true, false, false, true, false);
    private static final ServerboundPlayerInput FORWARD_SHIFT =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double HALF_WIDTH = 0.6F / 2.0F;
    // LocalPlayer#modifyInput: the right key's strafe, scaled by 0.98F and the 0.3 sneaking speed.
    private static final double SNEAK_RIGHT = -1.0F * 0.98F * 0.3F;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    @Test
    void theSpeedOffTheShovedAxisDecidesTheTravelInputThatCarries() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 at = sprintIntoShove(f, -30.0F);
            assertExact(f.tick(at.add(carried), true));
        }
    }

    @Test
    void aCarryOfMoreThanTheTravelInputStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 at = sprintIntoShove(f, -30.0F);
            assertRejected(f.tick(at.add(carried).add(0.004, 0, 0), true), "NoSneakSlow");
        }
    }

    @Test
    void aShovePastTheOneFromTheTravelsEndStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            fire(f, LEFT_SHIFT);
            double x = pushedPast(0.5 - SNEAK_RIGHT * 0.1F, 0.5) - 0.03;
            assertRejected(f.tick(new Vec3(x, FLOOR_Y, 0.5), false), "NoSneakSlow");
        }
    }

    /** Entity#collide gathers the sweep through the reach of the keys, past what the carried velocity reaches. */
    @Test
    void aSweepOnlyTheKeysReachLeavesTheOtherSideUncollided() throws Exception {
        try (var f = new JavaTickFixture()) {
            fire(f, RIGHT_SHIFT, -0.33);
            PredictionResult away = f.tick(new Vec3(-0.33 + SNEAK_RIGHT * 0.1F, FLOOR_Y, 0.5), true);
            assertExact(away);
            assertFalse(away.getCollideAxisData().getX().isLikelyCollide(), describe(away));
        }
    }

    @Test
    void unslowedAirInputAfterASweepBehindTheTravelStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            double x = sweepBehind(f);
            double unslowed = (-1.0F * 0.98F) * 0.02F;
            assertRejected(f.tick(new Vec3(x + velocity + unslowed, FLOOR_Y, 0.5), true), "NoSneakSlow");
        }
    }

    /** Entity#collide stops the travel at the wall beside the client, whatever the speed that ran into it. */
    @Test
    void aSprintAlongAWallIntoAShoveCarriesItsSpeed() throws Exception {
        try (var f = new JavaTickFixture()) {
            for (int x = -3; x <= 0; x++) {
                for (int y = 0; y < 2; y++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y + y, 1),
                            REGISTRY.block("minecraft:stone").defaultState());
                }
            }
            double z = 1.0 - HALF_WIDTH;
            float yaw = 85.0F;
            standBeforeShove(f, z);
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD);
            f.player.xRot = yaw;
            Vec3 travel = standingInput(yaw, 0.13F);
            Vec3 at = new Vec3(pushedPast(REST + travel.x, 0.0), FLOOR_Y, z);
            assertExact(f.tick(at, false));
            double carry = travel.x * GROUND_FRICTION + standingInput(yaw, 0.025999999F).x;
            assertExact(f.tick(at.add(carry, 0, 0), true));
        }
    }

    private static final double REST = 0.15;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    /** A client standing out of the first pass's reach at Z {@code z}, up to the tick the second pass shoves it. */
    private static void standBeforeShove(JavaTickFixture f, double z) throws Exception {
        fire(f, NONE, REST, z);
        assertExact(f.tick(new Vec3(REST, FLOOR_Y, z), true));
    }

    /** Entity#getInputVector of the forward key at {@code speed} for a standing player. */
    private static Vec3 standingInput(float yaw, float speed) {
        return forwardInput(yaw, speed).scale(1.0 / 0.3F);
    }

    private Vec3 carried;

    /**
     * Plays a crouching sprint at {@code yaw} into the second pass's shove; returns where they leave the player, and
     * {@link #carried} holds the move that follows from it in the air.
     */
    private Vec3 sprintIntoShove(JavaTickFixture f, float yaw) throws Exception {
        double rest = 0.15;
        fire(f, SHIFT, rest);
        assertExact(f.tick(new Vec3(rest, FLOOR_Y, 0.5), true));
        f.command(PlayerCommandAction.START_SPRINTING);
        f.input(FORWARD_SHIFT);
        f.player.xRot = yaw;
        Vec3 travel = forwardInput(yaw, 0.13F);
        Vec3 at = new Vec3(pushedPast(rest + travel.x, 0.0), FLOOR_Y, 0.5 + travel.z);
        assertExact(f.tick(at, false));
        carried = travel.scale(GROUND_FRICTION).add(forwardInput(yaw, 0.025999999F));
        return at;
    }

    /** Entity#getInputVector of the forward key at {@code speed} for a crouching player. */
    private static Vec3 forwardInput(float yaw, float speed) {
        float radians = yaw * 0.017453292F;
        double input = 0.98F * 0.3F * speed;
        return new Vec3(
                -input * VanillaMath.sin(ClientVersion.V_26_3, radians),
                0.0,
                input * VanillaMath.cos(ClientVersion.V_26_3, radians));
    }

    private double velocity;

    /**
     * Plays a travel the head's first pass does not reach, then a travel and the second pass's shove; returns the X
     * they leave and {@link #velocity} holds the carried X. The moving head never lies past the travels' west face.
     */
    private double sweepBehind(JavaTickFixture f) throws Exception {
        double rest = 0.15;
        fire(f, RIGHT_SHIFT, rest);
        double travel = SNEAK_RIGHT * 0.1F;
        double x = rest + travel;
        PredictionResult away = f.tick(new Vec3(x, FLOOR_Y, 0.5), true);
        assertExact(away);
        // VoxelShape#collideX: no cell of the head's sweep starts west of the box's west face.
        assertFalse(away.getCollideAxisData().getX().isLikelyCollide(), describe(away));

        travel = travel * GROUND_FRICTION + SNEAK_RIGHT * 0.1F;
        x = pushedPast(x + travel, 0.0);
        velocity = travel * GROUND_FRICTION;
        assertExact(f.tick(new Vec3(x, FLOOR_Y, 0.5), false));
        return x;
    }

    /** A crouching player at rest at the head's path while a west piston fires, holding {@code keys}. */
    private static void fire(JavaTickFixture f, ServerboundPlayerInput keys) throws Exception {
        fire(f, keys, 0.5);
    }

    /** {@link #fire(JavaTickFixture, ServerboundPlayerInput)} with the player at rest at X {@code restX}. */
    private static void fire(JavaTickFixture f, ServerboundPlayerInput keys, double restX) throws Exception {
        fire(f, keys, restX, 0.5);
    }

    private static void fire(JavaTickFixture f, ServerboundPlayerInput keys, double restX, double z) throws Exception {
        BlockPos base = new BlockPos(1, FLOOR_Y, 0);
        int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "west");
        f.player.compensatedWorld.updateBlock(base, piston);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

        Vec3 rest = new Vec3(restX, FLOOR_Y, z);
        f.place(rest, new Vec3(0, -0.0784000015258789, 0));
        f.player.onGround = true;
        f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.input(SHIFT);
        assertExact(f.tick(rest, true));
        assertExact(f.tick(rest, true));

        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), piston);
        f.input(keys);
    }

    /** Where a shove against the head's face at {@code face} leaves the travel's end {@code x}. */
    private static double pushedPast(double x, double face) {
        return x - (Math.min(x + HALF_WIDTH - face, 0.5) + 0.01);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    @Test
    void coastingIntoTheSecondPassCarriesTheWholeTravel() throws Exception {
        returnToHead(true, 0);
    }

    @Test
    void aTurnBeforeTheShoveKeepsTheApproachVelocity() throws Exception {
        returnToHead(false, 0);
    }

    @Test
    void theHeadCannotHideExtraInputAlongItsFace() throws Exception {
        returnToHead(true, 0.008);
        returnToHead(false, 0.008);
    }

    private static PredictionResult atHead(JavaTickFixture f, double z) {
        var packet = new ServerboundMovePlayer(-HALF_WIDTH, FLOOR_Y, z, 0, 0, true, true, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    // The first sweep misses. Travel toward the halfway face ends before the second sweep pushes the player
    // 0.01 clear. Ground drag carries the diagonal approach back to the face even with no new input.
    // Turning on the shove tick leaves a shorter approach that needs the next air input to reach it.
    private static void returnToHead(boolean coast, double extra) throws Exception {
        try (var f = new JavaTickFixture()) {
            float yaw = coast ? -45 : 15;
            ServerboundPlayerInput next = coast ? SHIFT : FORWARD_SHIFT;
            ServerboundPlayerInput approach = coast ? FORWARD_LEFT_SHIFT : LEFT_SHIFT;
            ServerboundPlayerInput returning = coast ? SHIFT : LEFT_SHIFT;
            fire(f, approach, 0.1);
            f.player.xRot = yaw;
            Vec3 walk = ClientMoveInput.of(f, approach, 0.3F, 0.1F, yaw);
            Vec3 at = new Vec3(0.1, FLOOR_Y, 0.5).add(walk);
            assertExact(f.tick(at, true));

            f.player.xRot = 0;
            f.input(next);
            Vec3 travel = walk.scale(GROUND_FRICTION).add(ClientMoveInput.of(f, next, 0.3F, 0.1F, 0));
            Vec3 end = at.add(travel);
            Vec3 pushed = new Vec3(pushedPast(end.x, 0.0), FLOOR_Y, end.z);
            PredictionResult shove = f.tick(pushed, false);
            assertExact(shove);

            f.input(returning);
            Vec3 carry = travel.scale(GROUND_FRICTION);
            Vec3 wanted = carry.add(ClientMoveInput.of(f, returning, 0.3F, 0.02F, 0));
            assertTrue(wanted.x > 0.01);
            PredictionResult landed = atHead(f, pushed.z + wanted.z + extra);
            if (extra != 0) {
                assertRejected(landed, "NoSneakSlow");
            } else {
                assertExact(landed);
                assertEquals(pushed.x - end.x, shove.getPositionOnlyDelta().x, 1.0E-9);
                assertEquals(carry.x, landed.getInitialStartingVel().x, 1.0E-9);
            }
        }
    }
}
