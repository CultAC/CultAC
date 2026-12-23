package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A ridden horse on mud beside a water source, whose surface is a little over its feet, steps up one block.
 * LivingEntity#getFluidFallingAdjustedMovement leaves it a fall of 0.005, so Entity#move sets verticalCollisionBelow on
 * the step and the next travel is on the ground. The recorded client was 1.21.11.
 */
class HorseShallowWaterStepTest {
    private static final int HORSE = 100;
    private static final double MUD = 0.875;
    private static final Vec3 BEFORE = new Vec3(0.25, FLOOR_Y + MUD, 0.1917);
    private static final double SPEED = 0.295F;
    /** LivingEntity#travelInWater's acceleration and slowdown. */
    private static final double WATER_INPUT = 0.98F * 0.02F;

    private static final double WATER_DRAG = 0.8F;
    /** Entity#updateFluidHeightAndDoFluidPushing's water scale, times the normalized flow away from the higher mud. */
    private static final double CURRENT = 0.014;
    /** The travels before the one that brings the horse's front past the higher mud's face, in each water. */
    private static final int FLOWING_WADES = 7;

    private static final int STILL_WADES = 3;

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @Test
    void theStepLandsAndTheNextTravelIsOnTheGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            Vec3 at = wade(f, true);
            double travel = travel(FLOWING_WADES, CURRENT);
            at = at.add(0, 1, travel);
            PredictionResult step = f.rideTick(at, true);
            assertFalse(step.hasFlag(VehicleOffset.class), describe(step));
            assertEquals(0, f.player.checkManager.getCheck(VehicleGround.class).violations, describe(step));
            PredictionResult after = f.rideTick(at.add(0, 0, travel * WATER_DRAG + 0.98F * SPEED), true);
            assertFalse(after.hasFlag(VehicleOffset.class), describe(after));
        }
    }

    /** Still water carries the horse nowhere, so LivingEntity#jumpOutOfFluid cannot have run before the step. */
    @Test
    void anAirborneClaimOnTheStepFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            Vec3 at = wade(f, false);
            PredictionResult step = f.rideTick(at.add(0, 1, travel(STILL_WADES, 0)), false);
            assertTrue(f.player.checkManager.getCheck(VehicleGround.class).violations > 0, describe(step));
        }
    }

    /** The horizontal move of travel {@code n} from rest in the water: LivingEntity#aiStep drops a carry below 0.003. */
    private static double travel(int n, double current) {
        double travel = 0;
        for (int i = 0; i <= n; i++) {
            double carried = travel * WATER_DRAG - current;
            travel = (Math.abs(carried) < 0.003 ? 0 : carried) + WATER_INPUT;
        }
        return travel;
    }

    private static Vec3 wade(JavaTickFixture f, boolean flowing) {
        f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
        f.player.setExperimentalChecks(true);
        for (var type : List.of(VehicleOffset.class, VehicleGround.class)) {
            var check = f.player.checkManager.getCheck(type);
            check.setEnabled(true);
            check.reload();
        }
        int mud = DataTables.defaults().registry().block("minecraft:mud").defaultState();
        for (int x = -2; x <= 2; x++) {
            for (int z = -3; z <= 3; z++) {
                set(f, x, FLOOR_Y, z, x < 0 && z <= 0 ? BlockIds.WATER.defaultState() : mud);
                if (z > 0) set(f, x, FLOOR_Y + 1, z, mud);
            }
        }
        // Water flows away behind the horse. The engine bounds that current, so the horse may have touched the higher
        // mud a tick early and LivingEntity#jumpOutOfFluid may have run.
        for (int x = -2; flowing && x < 0; x++) {
            set(f, x, FLOOR_Y, -2, BlockIds.WATER.defaultState() + 1);
            set(f, x, FLOOR_Y, -3, BlockIds.AIR.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(BEFORE, Vec3.ZERO);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.addEntity(HORSE, "minecraft:horse", BEFORE);
        f.pongThrough(f.player.lastTransactionSent.get());
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.hasSaddle = true;
        horse.isTame = true;
        horse.onGround = true;
        horse.movementSpeedAttribute = (float) SPEED;
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.rideTick(BEFORE, true);
        f.input(FORWARD);
        f.rideTick(BEFORE, true);
        f.player.checkManager.getCheck(VehicleGround.class).violations = 0;
        Vec3 at = BEFORE;
        for (int tick = 0; tick < (flowing ? FLOWING_WADES : STILL_WADES); tick++) {
            at = at.add(0, 0, travel(tick, flowing ? CURRENT : 0));
            PredictionResult wade = f.rideTick(at, true);
            assertFalse(wade.hasFlag(VehicleOffset.class), "tick " + tick + " " + describe(wade));
        }
        return at;
    }

    private static void set(JavaTickFixture f, int x, int y, int z, int block) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), block);
    }
}
