package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 sprint-swimmer on the floor of a deep pool, held by shift at the floor's x = 9 edge, that takes a server
 * velocity while it holds the edge and then releases shift. ClientPacketListener#handleSetEntityMotion replaces
 * deltaMovement, LocalPlayer#modifyInput does not slow a swimmer, and Player#maybeBackOffFromEdge shortens only the move,
 * so the swim input the edge hid after the velocity moves the swimmer once shift is released.
 */
class JavaSneakEdgeSwimKnockbackTest {
    private static final ServerboundPlayerInput SWIM =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput SWIM_SHIFT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final float YAW = -90.0F;
    private static final float PITCH = 20.0F;
    private static final Vec3 KNOCKBACK = new Vec3(0.004, -0.005, 0.009);
    private static final int HELD_AFTER_KNOCKBACK = 2;

    @Test
    void releasingShiftAfterAKnockbackOnTheEdgeMovesTheHiddenSwimInput() throws Exception {
        PredictionResult release = holdKnockbackRelease(0.0);
        assertTrue(exact(release), describe(release));
    }

    /** The release moving 0.01 further along x than the hidden swim input and its own. */
    @Test
    void aReleaseBeyondTheHiddenSwimInputFlagsSpeed() throws Exception {
        PredictionResult release = holdKnockbackRelease(0.01);
        assertTrue(
                release.getFlags().stream()
                        .anyMatch(flag -> flag.getCheck().getCheckName().equals("Strafe")
                                || flag.getCheck().getCheckName().equals("Speed")),
                describe(release));
    }

    /** The release keeping the velocity the edge hid before the knockback replaced it. */
    @Test
    void aReleaseKeepingTheVelocityTheKnockbackReplacedFlags() throws Exception {
        PredictionResult release = holdKnockbackRelease(Double.NaN);
        assertFalse(release.getFlags().isEmpty(), describe(release));
    }

    /**
     * Swims toward the edge, holds it with shift until the edge hides input, takes {@link #KNOCKBACK} while holding,
     * holds {@link #HELD_AFTER_KNOCKBACK} more ticks and releases shift. A NaN {@code extraX} releases with the
     * velocity the edge hid before the knockback, not the one after it.
     */
    private static PredictionResult holdKnockbackRelease(double extraX) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            deepPool(f);
            f.player.xRot = YAW;
            f.player.yRot = PITCH;
            double x = 8.8;
            double z = 0.5;
            f.place(new Vec3(x, FLOOR_Y, z), Vec3.ZERO);
            f.input(SWIM);
            var sprint = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
            new PacketEntityAction()
                    .onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, sprint), f.player, sprint);

            Vec3 input = ClientMoveInput.of(f, SWIM, 1.0F, 0.02F, YAW);
            double[] velocity = {0.0, 0.0};
            double[] position = {x, z};
            int hidden = 0;
            for (int tick = 0; tick < 14; tick++) {
                boolean shift = tick >= 3;
                f.input(shift ? SWIM_SHIFT : SWIM);
                if (move(f, input, velocity, position, shift)) hidden++;
            }
            assertTrue(hidden >= 3, "hidden ticks " + hidden);
            double hiddenBeforeKnockback = velocity[0];

            f.pongThrough(f.velocity(KNOCKBACK));
            velocity[0] = KNOCKBACK.x;
            velocity[1] = KNOCKBACK.z;
            f.input(SWIM_SHIFT);
            assertTrue(move(f, input, velocity, position, true), "knockback tick hid its move");
            for (int tick = 0; tick < HELD_AFTER_KNOCKBACK; tick++) {
                f.input(SWIM_SHIFT);
                move(f, input, velocity, position, true);
            }

            f.input(SWIM);
            double carried = Double.isNaN(extraX) ? hiddenBeforeKnockback : velocity[0] + extraX;
            // Released, the box leaves the floor: no goDownInWater, and Player#travel pulls the zero y toward the look.
            double lookY = ReachUtils.getLook(f.player, YAW, PITCH).getY();
            double deltaY = lookY * (lookY < -0.2 ? 0.085 : 0.06);
            return f.tick(
                    new Vec3(position[0] + carried + input.x, FLOOR_Y + deltaY, position[1] + velocity[1] + input.z),
                    false);
        }
    }

    /**
     * One swim tick on the floor from {@code velocity}; Player#maybeBackOffFromEdge steps the x move back by 0.05 while
     * the deflated box could fall. Returns whether the edge hid the whole x move.
     */
    private static boolean move(JavaTickFixture f, Vec3 input, double[] velocity, double[] position, boolean shift) {
        double deltaX = velocity[0] + input.x;
        double movedX = deltaX;
        while (shift && movedX != 0.0 && position[0] - 0.3 + 1.0E-7 + movedX >= 9.0) {
            movedX = Math.abs(movedX) <= 0.05 ? 0.0 : movedX - 0.05;
        }
        position[0] += movedX;
        position[1] += velocity[1] + input.z;
        PredictionResult result = f.tick(new Vec3(position[0], FLOOR_Y, position[1]), true);
        assertTrue(exact(result), describe(result));
        // LivingEntity#travelInWater slows a sprinting player by 0.9F.
        velocity[0] = deltaX * 0.9F;
        velocity[1] = (velocity[1] + input.z) * 0.9F;
        return shift && movedX == 0.0;
    }

    /** Water four blocks deep over the floor, which ends at x = 9 above a water-filled drop. */
    private static void deepPool(JavaTickFixture f) {
        for (int x = -8; x <= 12; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = FLOOR_Y; y <= FLOOR_Y + 3; y++) water(f, x, y, z);
                if (x >= 9) {
                    water(f, x, FLOOR_Y - 1, z);
                    water(f, x, FLOOR_Y - 2, z);
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void water(JavaTickFixture f, int x, int y, int z) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.WATER.defaultState());
    }
}
