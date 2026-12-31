package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A flagged move's velocity carries into the next travel, so that travel is no second violation. The distance it covers
 * beyond the engine's own prediction still counts toward the setback on every tick: a client that keeps adding to its
 * move, or coasts on what it added, is set back on the tick it would be if the prediction had never followed it.
 */
class CarriedMoveBudgetTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double AIR = 0.91F;
    private static final double STONE = 0.6F * 0.91F;
    private static final double ICE = 0.98F * 0.91F;
    private static final double WATER = 0.8F;
    /** AbstractBoat#floatBoat's invFriction in water. */
    private static final double BOAT = 0.9F;
    /** Pig#getRiddenInput's forward 1 through LivingEntity#moveRelative at Pig#getRiddenSpeed on ice. */
    private static final double PIG_INPUT = (float) (0.25 * 0.225) * (0.21600002F / (0.98F * 0.98F * 0.98F));

    private static final int ICE_BLOCK =
            DataTables.defaults().registry().block("minecraft:ice").defaultState();
    private static final int TICKS = 40;
    /** Each period starts with the pushes and coasts for the rest. */
    private static final int PERIOD = 12;
    private static final int MOUNT = 100;

    @Test
    void anUnpressedSidewaysPushInTheAir() throws Exception {
        assertEquals(4, falling(NONE, 0.0255, 0, PERIOD));
    }

    @Test
    void movingBackwardInTheAirWithForwardHeld() throws Exception {
        assertEquals(2, falling(FORWARD, 0, -0.0196, PERIOD));
    }

    @Test
    void coastingOnPushesInTheAir() throws Exception {
        assertEquals(18, falling(NONE, 0.0255, 0, 3));
    }

    @Test
    void walkingFasterThanTheKeys() throws Exception {
        assertEquals(16, onFoot(FORWARD, BlockIds.STONE.defaultState(), STONE, 0.127, PERIOD));
    }

    @Test
    void slidingOnIceWithoutKeys() throws Exception {
        assertEquals(3, onFoot(NONE, ICE_BLOCK, ICE, 0.03, PERIOD));
    }

    @Test
    void coastingOnIceAfterThreePushes() throws Exception {
        assertEquals(14, onFoot(NONE, ICE_BLOCK, ICE, 0.03, 3));
    }

    @Test
    void driftingInWaterWithoutKeys() throws Exception {
        try (var f = fixture()) {
            f.water(new BlockPos(-8, FLOOR_Y, -8), new BlockPos(8, FLOOR_Y + 3, 8));
            assertEquals(13, sliding(f, NONE, WATER, 0.02, PERIOD));
        }
    }

    @ParameterizedTest
    @CsvSource({"minecraft:horse,1", "minecraft:camel,1", "minecraft:oak_boat,1"})
    void pushingAMountWithoutKeys(String mount, int setback) throws Exception {
        assertEquals(setback, riding(mount, 0.09, 12), mount);
        assertEquals(setback, riding(mount, 0.09, TICKS), mount);
    }

    @ParameterizedTest
    @CsvSource({"minecraft:horse,38", "minecraft:camel,38", "minecraft:oak_boat,38"})
    void coastingOnAMountAfterPushes(String mount, int setback) throws Exception {
        assertEquals(setback, riding(mount, 0.064, 2), mount);
    }

    @ParameterizedTest
    @CsvSource({"40,6", "2,35"})
    void pushingAFloatingBoatWithoutKeys(int pushes, int setback) throws Exception {
        try (var f = fixture()) {
            Vec3 at = afloat(f);
            double z = 0;
            int pending = -1;
            for (int tick = 0; tick < TICKS && pending < 0; tick++) {
                z = z * BOAT + (tick % PERIOD < pushes ? 0.0195 : 0);
                at = at.add(0, 0, z);
                f.rideTick(at, false);
                if (f.player.getSetbackTeleportUtil().isPendingSetback()) pending = tick;
            }
            assertEquals(setback, pending);
        }
    }

    /** LivingEntity#travel and AbstractBoat#floatBoat damp the deltaMovement the root moved with, whoever knew of it. */
    @ParameterizedTest
    @CsvSource({"minecraft:horse,0.03", "minecraft:oak_boat,0.0195"})
    void aMountGoesOnFromItsFlaggedMove(String mount, double z) throws Exception {
        try (var f = fixture()) {
            boolean boat = mount.endsWith("boat");
            Vec3 at = boat ? afloat(f) : mounted(f, mount, new Vec3(0.5, FLOOR_Y, -6.5));
            for (int tick = 0; tick < 4; tick++) {
                at = at.add(0, 0, z);
                PredictionResult result = f.rideTick(at, !boat);
                assertEquals(tick != 0, exact(result), tick + ": " + describe(result));
                assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "tick " + tick);
                z *= boat ? BOAT : STONE;
            }
        }
    }

    /**
     * LivingEntity#aiStep damps a pig whose rider lets go of the carrot on a stick, and Entity#removePassenger leaves its
     * delta movement alone: the velocity a wrong move left is still in it when the rider takes control again.
     */
    @ParameterizedTest
    @CsvSource({"0.03,4,21", "0.095,4,12", "0.06,12,17"})
    void losingControlOfAPigKeepsTheCharge(double push, int period, int setback) throws Exception {
        assertEquals(setback, slidingPig(push, period, Break.ITEM, 0));
    }

    @ParameterizedTest
    @EnumSource(Break.class)
    void aLeftPigKeepsTheChargeAndOneWrongTickIsNotSetBack(Break kind) throws Exception {
        assertEquals(-1, slidingPig(0.012, TICKS, kind, PIG_INPUT));
    }

    @Test
    void oneWrongTickFlagsOnceAndIsNotSetBack() throws Exception {
        try (var f = fixture()) {
            Vec3 at = new Vec3(0.5, FLOOR_Y + 40, 0.5);
            f.place(at, new Vec3(0.2, 0, 0));
            double x = 0.2, y = 0;
            for (int tick = 0; tick < 20; tick++) {
                if (tick == 1) x += 0.02;
                at = at.add(x, y, 0);
                PredictionResult result = f.tick(at, false);
                assertEquals(tick != 1, exact(result), tick + ": " + describe(result));
                assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "tick " + tick);
                x *= AIR;
                y = (y - 0.08) * (double) 0.98F;
            }
        }
    }

    /** The tick that set a falling client back which adds {@code x}, {@code z} on {@code pushes} ticks of each period, or -1. */
    private static int falling(ServerboundPlayerInput keys, double x, double z, int pushes) throws Exception {
        try (var f = fixture()) {
            Vec3 at = new Vec3(0.5, FLOOR_Y + 120, 0.5);
            f.place(at, Vec3.ZERO);
            f.input(keys);
            double dx = 0, dy = 0, dz = 0;
            for (int tick = 0; tick < TICKS; tick++) {
                dx = dx * AIR + (tick % PERIOD < pushes ? x : 0);
                dz = dz * AIR + (tick % PERIOD < pushes ? z : 0);
                at = at.add(dx, dy, dz);
                f.tick(at, false);
                if (f.player.getSetbackTeleportUtil().isPendingSetback()) return tick;
                dy = (dy - 0.08) * (double) 0.98F;
            }
            return -1;
        }
    }

    private static int onFoot(ServerboundPlayerInput keys, int floor, double friction, double push, int pushes)
            throws Exception {
        try (var f = fixture()) {
            for (int x = -8; x <= 8; x++)
                for (int z = -8; z <= 8; z++)
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), floor);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            return sliding(f, keys, friction, push, pushes);
        }
    }

    private static int sliding(JavaTickFixture f, ServerboundPlayerInput keys, double friction, double push, int pushes)
            throws Exception {
        Vec3 at = new Vec3(0.5, FLOOR_Y, -6.5);
        f.place(at, Vec3.ZERO);
        f.input(keys);
        f.tick(at, true);
        double z = 0;
        for (int tick = 0; tick < TICKS; tick++) {
            z = z * friction + (tick % PERIOD < pushes ? push : 0);
            at = at.add(0, 0, z);
            f.tick(at, true);
            if (f.player.getSetbackTeleportUtil().isPendingSetback()) return tick;
        }
        return -1;
    }

    private static int riding(String mount, double push, int pushes) throws Exception {
        try (var f = fixture()) {
            Vec3 at = mounted(f, mount, new Vec3(0.5, FLOOR_Y, -6.5));
            double z = 0;
            for (int tick = 0; tick < TICKS; tick++) {
                z = z * STONE + (tick % PERIOD < pushes ? push : 0);
                at = at.add(0, 0, z);
                f.rideTick(at, true);
                if (f.player.getSetbackTeleportUtil().isPendingSetback()) return tick;
            }
            return -1;
        }
    }

    /** A rider at rest in control of {@code mount}, and where that mount stands. */
    private static Vec3 mounted(JavaTickFixture f, String mount, Vec3 at) throws Exception {
        boolean onGround = at.y == FLOOR_Y;
        f.place(at.add(0, 1, 0), Vec3.ZERO);
        f.addEntity(MOUNT, mount, at);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.setPassengers(MOUNT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        if (!mount.endsWith("boat")) {
            for (int tick = 0; tick < 20; tick++) f.rideTick();
            f.equip(MOUNT, EquipmentSlot.SADDLE, ItemUtil.modelItems().stack("minecraft:saddle", 1));
            f.pongThrough(f.player.lastTransactionSent.get());
        }
        f.rideTick(at, false);
        for (int tick = 0; tick < 4; tick++) f.rideTick(at, onGround);
        assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "at rest");
        return at;
    }

    /** A driven boat at rest where AbstractBoat#floatBoat's buoyancy equals its gravity. */
    private static Vec3 afloat(JavaTickFixture f) throws Exception {
        f.water(new BlockPos(-8, FLOOR_Y, -8), new BlockPos(8, FLOOR_Y + 2, 8));
        double surface = FLOOR_Y + 2 + 8.0F / 9.0F;
        return mounted(f, "minecraft:oak_boat", new Vec3(0.5, surface - 0.65 * 0.5625F, -6.5));
    }

    /** How the rider loses control of its mount for a tick. */
    private enum Break {
        ITEM,
        OTHER_MOUNT,
        DISMOUNT
    }

    /**
     * The tick that set back the rider of a pig on ice, which gains {@code input} each tick and {@code push} once each
     * period, after which the rider loses control of it; -1 for none.
     */
    private static int slidingPig(double push, int period, Break kind, double input) throws Exception {
        try (var f = fixture()) {
            for (int x = -8; x <= 8; x++)
                for (int z = -8; z <= 24; z++)
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), ICE_BLOCK);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:carrot_on_a_stick", 1));
            Vec3 at = mounted(f, "minecraft:pig", new Vec3(0.5, FLOOR_Y, -6.5));
            // Standing still was no move of a pig its rider drives on: start from rest with nothing carried over.
            if (input != 0)
                f.player
                        .checkManager
                        .getSimulationProcessor()
                        .seedStartingVelocity(new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            f.addEntity(MOUNT + 1, "minecraft:pig", at.add(4, 0, 0));
            f.pongThrough(f.player.lastTransactionSent.get());
            double z = 0;
            for (int tick = 0; tick < TICKS; tick++) {
                z = z * ICE + (tick % period == 0 ? push : 0) + input;
                if (z < 0.003) z = 0;
                at = at.add(0, 0, z);
                f.rideTick(at, true);
                if (f.player.getSetbackTeleportUtil().isPendingSetback()) return tick;
                if (tick % period != 0) continue;
                f.selectHotbarSlot(1);
                f.rideTick();
                z *= (double) 0.98F;
                var simulation = f.player.checkManager.getSimulationProcessor();
                Vec3 charged = simulation.getCarriedDifference();
                assertNotEquals(Vec3.ZERO, charged);
                if (kind == Break.OTHER_MOUNT) ride(f, MOUNT + 1, List.of(f.player.entityID));
                if (kind == Break.DISMOUNT) ride(f, MOUNT, List.of());
                if (kind != Break.ITEM) {
                    assertEquals(Vec3.ZERO, simulation.getCarriedDifference());
                    ride(f, MOUNT, List.of(f.player.entityID));
                }
                assertEquals(charged, simulation.getCarriedDifference());
                f.selectHotbarSlot(0);
            }
            return -1;
        }
    }

    private static void ride(JavaTickFixture f, int vehicle, List<Integer> passengers) {
        f.setPassengers(vehicle, passengers);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static JavaTickFixture fixture() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        f.player.xRot = 0;
        return f;
    }
}
