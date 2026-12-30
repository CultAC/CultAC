package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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
    /** A hop from here clears the walls and the water. */
    private static final double WALL_TOP = 2.45;
    /** The sink the horse lands from, and how far above the floor it starts. */
    private static final double SINK = -0.38256221753731146;
    private static final double ABOVE_FLOOR = 0.05568513103004591;
    /** Less than the tolerance of a height comparison. */
    private static final double HAIR = 0.0004;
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

    /** Entity#move sets onGround only on a vertical collision, so a sink that ends a hair above the floor has none. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aSinkThatEndsJustAboveTheFloorIsOffTheGround(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (JavaTickFixture f = sinkTo(new JavaTickFixture(protocol, version), HAIR);
                var ignored = observeOnly()) {
            assertVehicleExact(f.rideTick(CORNER.add(0, HAIR, 0), false), 1);
            assertEquals(0, f.player.checkManager.getCheck(VehicleGround.class).violations);
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aSinkOntoTheFloorIsOnTheGround(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (JavaTickFixture f = sinkTo(new JavaTickFixture(protocol, version), -0.01);
                var ignored = observeOnly()) {
            PredictionResult landing = f.rideTick(CORNER, false);
            assertTrue(f.player.checkManager.getCheck(VehicleGround.class).violations > 0, describe(landing));
        }
    }

    /**
     * LivingEntity#jumpOutOfFluid and #floatInWaterWhileRidden set the rise at a wall's top, and
     * Entity#applyEffectsFromBlocks then takes the 0.03 of a magma column from it.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11, true", "V26_4, V_26_3, true", "V26_4, V_26_3, false", "V26_4, V_26_4, true"})
    void aRiddenHorseHopsOutOfAColumnAtAWall(ProtocolVersion protocol, ClientVersion client, boolean column)
            throws Exception {
        double hop = (double) 0.3F + FLOAT - (column ? 0.03D : 0.0D);
        for (boolean vanilla : new boolean[] {true, false}) {
            try (JavaTickFixture f = mount(new JavaTickFixture(protocol, client), CORNER.add(0, WALL_TOP, 0))) {
                for (int x = -3; x <= 3; x++) {
                    for (int z = -3; z <= 3; z++)
                        f.player.compensatedWorld.updateBlock(
                                new BlockPos(x, FLOOR_Y + 3, z), BlockIds.AIR.defaultState());
                }
                if (column) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(0, FLOOR_Y + 2, -1),
                            BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), true));
                }
                for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, FLOAT, 0));
                Vec3 at = CORNER.add(0, WALL_TOP + FLOAT, 0);
                assertVehicleExact(f.rideTick(at, false), 0);
                PredictionResult rise = f.rideTick(at.add(0, vanilla ? hop : hop + 0.01, 0), false);
                if (vanilla) assertVehicleExact(rise, 1);
                else assertEquals(0.01, rise.getOffset(), 1.0E-5, describe(rise));
            }
        }
    }

    /**
     * LivingEntity#jumpOutOfFluid tests the space above the wall before #floatInWaterWhileRidden raises the motion: a
     * horse whose float alone would clear the wall's top rises on and hops a tick later.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, true",
        "V1_21_11, V_1_21_11, false",
        "V26_4, V_26_3, true",
        "V26_4, V_26_3, false",
        "V26_4, V_26_4, true",
        "V26_4, V_26_4, false"
    })
    void aRiddenHorseHopsOnceItsMotionWithoutTheFloatClearsTheWall(
            ProtocolVersion protocol, ClientVersion client, boolean column) throws Exception {
        double pull = column ? 0.03D : 0.0D;
        double rise = 0.022316;
        // The probe's box starts .6 and the unfloated motion above the horse.
        double start = 3.0 - 0.6F - (rise * FLUID_DRAG - FLUID_GRAVITY) - 0.01;
        try (JavaTickFixture f = mount(new JavaTickFixture(protocol, client), CORNER.add(0, start, 0))) {
            for (int x = -3; x <= 3; x++) {
                for (int z = -3; z <= 3; z++)
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y + 3, z), BlockIds.AIR.defaultState());
            }
            if (column) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(0, FLOOR_Y + 2, -1),
                        BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), true));
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, rise, 0));
            Vec3 at = CORNER.add(0, start + rise, 0);
            assertVehicleExact(f.rideTick(at, false), 0);
            rise = rise * FLUID_DRAG - FLUID_GRAVITY + FLOAT - pull;
            at = at.add(0, rise, 0);
            assertVehicleExact(f.rideTick(at, false), 1);
            assertVehicleExact(f.rideTick(at.add(0, (double) 0.3F + FLOAT - pull, 0), false), 2);
        }
    }

    /** One tick of {@link #SINK} in deep water, after which the floated travel ends {@code above} the floor. */
    private static JavaTickFixture sinkTo(JavaTickFixture f, double above) {
        Vec3 at = CORNER.add(0, above - (SINK * FLUID_DRAG - FLUID_GRAVITY + FLOAT), 0);
        mount(f, at.add(0, -SINK, 0));
        f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
        f.player.setExperimentalChecks(true);
        VehicleGround ground = f.player.checkManager.getCheck(VehicleGround.class);
        ground.setEnabled(true);
        ground.reload();
        assertVehicleExact(f.rideTick(at, false), 0);
        assertEquals(0, ground.violations);
        return f;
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
        return mount(f, CORNER.add(0, ABOVE_FLOOR, 0));
    }

    private static JavaTickFixture mount(JavaTickFixture f, Vec3 start) {
        f.water(new BlockPos(-3, FLOOR_Y, -3), new BlockPos(3, FLOOR_Y + 3, 3));
        for (int y = FLOOR_Y; y < FLOOR_Y + 3; y++) {
            for (int i = -3; i <= 3; i++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(-1, y, i), BlockIds.STONE.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(i, y, 0), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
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
