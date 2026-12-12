package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A ridden horse sinks onto the floor of deep water in a corner and floats up along the walls while its rider drives
 * into them. LivingEntity#travelInWater scales the vertical motion by 0.8F and takes gravity / 16, then
 * LivingEntity#floatInWaterWhileRidden adds 0.04F. Entity#collide tries a step only from the ground or onto ground the
 * move falls on, and Entity#setOnGroundWithMovement leaves no supporting block once the horse is off the floor, so the
 * rising horse never steps and the float carries from tick to tick.
 */
class HorseWaterFloatTest {
    private static final int HORSE = 100;
    /** Half of the horse's 1.3964844F width: its faces touch the walls west and south of it. */
    private static final Vec3 CORNER = new Vec3(0.6982421875, FLOOR_Y, -0.6982421875);
    private static final float YAW = 33.024487F;
    private static final ServerboundPlayerInput SPRINT_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, true);
    private static final double FLUID_DRAG = 0.8F;
    private static final double FLUID_GRAVITY = 0.08D / 16.0D;
    private static final double FLOAT = 0.04F;
    /** The sink the horse lands from, and how far above the floor it starts. */
    private static final double SINK = -0.38256221753731146;
    private static final double ABOVE_FLOOR = 0.05568513103004591;
    /** The first rise off the floor: the landing leaves no vertical motion. */
    private static final double FIRST_RISE = 0.0D * FLUID_DRAG - FLUID_GRAVITY + FLOAT;

    @Test
    void aRiddenHorseFloatsUpOutOfACorner() throws Exception {
        try (JavaTickFixture f = mount(new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11))) {
            floatUp(f, 8);
        }
    }

    @Test
    void aRiddenHorseFloatsUpOutOfACornerOn263() throws Exception {
        try (JavaTickFixture f = mount(new JavaTickFixture())) {
            floatUp(f, 8);
        }
    }

    /** A rise one carried float ahead of vanilla's, on the first tick no float lineage can explain. */
    @Test
    void aRiddenHorseCannotRiseFasterOutOfACorner() throws Exception {
        try (JavaTickFixture f = mount(new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11))) {
            Vec3 at = floatUp(f, 3);
            double extra = FLOAT * FLUID_DRAG;
            PredictionResult faster = f.rideTick(at.add(0, rise(3) + extra, 0), false);
            assertEquals(extra, faster.getOffset(), 1.0E-5, describe(faster));
            assertRejected(faster, "VehicleOffset");
        }
    }

    /** Lands the horse on the floor, then floats it up for {@code ticks} ticks; where it ends. */
    private static Vec3 floatUp(JavaTickFixture f, int ticks) {
        assertVehicleExact(f.rideTick(CORNER, true), -1);
        Vec3 at = CORNER;
        for (int tick = 0; tick < ticks; tick++) {
            at = at.add(0, rise(tick), 0);
            assertVehicleExact(f.rideTick(at, false), tick);
        }
        return at;
    }

    /** The vertical move of the {@code tick}th tick off the floor. */
    private static double rise(int tick) {
        double motion = FIRST_RISE;
        for (int i = 0; i < tick; i++) motion = motion * FLUID_DRAG - FLUID_GRAVITY + FLOAT;
        return motion;
    }

    /**
     * Water three blocks deep with stone walls west and south, and the player seated on a saddled horse sinking onto
     * the floor in their corner, sprinting into them with jump held.
     */
    private static JavaTickFixture mount(JavaTickFixture f) {
        f.water(new BlockPos(-3, FLOOR_Y, -3), new BlockPos(3, FLOOR_Y + 3, 3));
        for (int y = FLOOR_Y; y < FLOOR_Y + 3; y++) {
            for (int i = -3; i <= 3; i++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(-1, y, i), BlockIds.STONE.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(i, y, 0), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 start = CORNER.add(0, ABOVE_FLOOR, 0);
        f.player.xRot = f.player.lastTickXRot = YAW;
        f.player.yRot = f.player.lastTickYRot = 0.0F;
        f.place(start, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, start, 0, YAW, 0);
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.hasSaddle = true;
        horse.isTame = true;
        horse.onGround = false;
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(f.player.sendTrailingTransaction());
        f.tickEnd();
        f.input(SPRINT_JUMP);
        f.player.boatData.useNextInputForBoatTick();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, SINK, 0));
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
        horse.onGround = false;
        return f;
    }
}
