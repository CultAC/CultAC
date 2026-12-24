package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityFirework;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The velocity a flagged move left counts toward the setback only while the client still has it. Every step of the client
 * tick that changes deltaMovement changes that part of it the same way: the glide's turn toward the look, a rocket's
 * boost, LivingEntity#aiStep's 0.003 cutoff, the climbable clamp, the edge backoff and a slime block.
 */
class CarriedMoveStepsTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SNEAK =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final double AIR = 0.91F;
    private static final double ICE = 0.98F * 0.91F;
    private static final double WATER = 0.8F;
    private static final int ICE_BLOCK =
            DataTables.defaults().registry().block("minecraft:ice").defaultState();
    private static final float PITCH = 5.0F;
    private static final int ROCKET = 4242;
    private static final int MOUNT = 100;

    /** The tick that set the client back, or -1, and the highest setback budget. */
    private record Run(int setback, double charged) {}

    /** One tick {@code push} further sideways, two ticks later a glide. */
    @ParameterizedTest
    @CsvSource({
        "V_26_3,0.01,0.078", "V_26_3,0.02,0.165", "V_26_3,0.025,0.209",
        "V_1_21_11,0.01,0.078", "V_1_21_11,0.02,0.165", "V_1_21_11,0.025,0.209"
    })
    void aGlideTurnsTheCarriedPushTowardTheLook(ClientVersion version, double push, double charged) throws Exception {
        assertWithin(charged, gliding(version, push, 0, -1, 80));
    }

    /** Along the look the glide keeps the push, and turns part of it into lift. */
    @ParameterizedTest
    @CsvSource({"0.01,0.291", "0.025,0.727"})
    void aGlideKeepsThePushAlongTheLook(double push, double charged) throws Exception {
        assertWithin(charged, gliding(ClientVersion.V_26_3, 0, push, -1, 40));
    }

    /** FireworkRocketEntity#tick keeps half of the glider's velocity, before 26.3 only after the report. */
    @ParameterizedTest
    @CsvSource({"V_26_3,0.025,0.252", "V_1_21_11,0.025,0.252"})
    void aRocketHalvesTheCarriedPush(ClientVersion version, double push, double charged) throws Exception {
        assertWithin(charged, gliding(version, push, 0, 3, 40));
    }

    @Test
    void theInertiaCutoffEndsTheCarriedPushOnIce() throws Exception {
        Run run = sliding(ICE_BLOCK, ICE, 0.095, 100, 60);
        assertEquals(-1, run.setback(), run.toString());
    }

    @Test
    void theInertiaCutoffEndsTheCarriedPushInWater() throws Exception {
        Run run = sliding(-1, WATER, 0.095, 20, 60);
        assertEquals(42, run.setback(), run.toString());
    }

    /** LivingEntity#handleOnClimbable clamps the travel with its input. */
    @Test
    void aClimbableClampsTheCarriedPush() throws Exception {
        try (var f = fixture(ClientVersion.V_26_3)) {
            for (int y = FLOOR_Y; y < FLOOR_Y + 40; y++)
                for (int z = -7; z <= 7; z++) f.player.compensatedWorld.updateBlock(new BlockPos(0, y, z), vine());
            settle(f);
            Vec3 at = new Vec3(0.5, FLOOR_Y + 30, -6.5);
            f.place(at, new Vec3(0, 0, 0.14));
            f.input(FORWARD);
            double input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0).z;
            double z = 0.14 / AIR, y = 0;
            var budget = new Budget();
            for (int tick = 0; tick < 30; tick++) {
                z = Math.min(z * AIR + input - (tick == 4 ? 0.03 : 0), 0.15F);
                double dy = Math.max(y, -0.15F);
                at = at.add(0, dy, z);
                f.tick(at, false);
                if (budget.setBack(f, tick)) break;
                y = (dy - 0.08) * (double) 0.98F;
            }
            assertWithin(0.049, budget.run());
        }
    }

    /** Player#maybeBackOffFromEdge shortens the move with the push and the move without it by whole steps each. */
    @ParameterizedTest
    @CsvSource({"0.03,0.049", "0.06,0.048", "0.09,0.047"})
    void anEdgeBacksOffTheCarriedPush(double push, double charged) throws Exception {
        try (var f = fixture(ClientVersion.V_26_3)) {
            floor(f, ICE_BLOCK);
            Vec3 at = new Vec3(9.25, FLOOR_Y, 0.5);
            f.place(at, Vec3.ZERO);
            f.input(SNEAK);
            f.player.isSneaking = true;
            f.tick(at, true);
            f.tick(at, true);
            double x = 0;
            var budget = new Budget();
            for (int tick = 0; tick < 40; tick++) {
                x = x * ICE + (tick == 1 ? push : 0);
                if (Math.abs(x) < 0.003) x = 0;
                double moved = x;
                while (moved != 0 && at.x + moved - 0.3 + 1.0E-7 >= 9.0) moved = moved <= 0.05 ? 0 : moved - 0.05;
                at = at.add(moved, 0, 0);
                f.tick(at, true);
                if (budget.setBack(f, tick)) break;
            }
            assertWithin(charged, budget.run());
        }
    }

    /** SlimeBlock#stepOn slows the velocity the travel left. */
    @Test
    void slimeSlowsTheCarriedPush() throws Exception {
        assertWithin(
                0.128, sliding(BlockIds.SLIME_BLOCK.defaultState(), 0.8F * AIR * (0.4 + 0.0784 * 0.2), 0.09, 100, 30));
    }

    /** A passenger packet and the one that ends the ride in the same tick leave the on-foot velocity as it was. */
    @Test
    void aMountAndDismountInOneTickKeepTheCarriedPush() throws Exception {
        Run onFoot = falling(false), mounted = falling(true);
        assertTrue(onFoot.setback() > 6, onFoot.toString());
        assertEquals(onFoot.setback(), mounted.setback());
    }

    private static Run falling(boolean mount) throws Exception {
        try (var f = fixture(ClientVersion.V_26_3)) {
            Vec3 at = new Vec3(0.5, FLOOR_Y + 60, 0.5);
            f.place(at, Vec3.ZERO);
            f.input(NONE);
            double x = 0, y = 0;
            var budget = new Budget();
            for (int tick = 0; tick < 40; tick++) {
                x = x * AIR + (tick < 4 ? 0.0255 : 0);
                at = at.add(x, y, 0);
                f.tick(at, false);
                if (budget.setBack(f, tick)) break;
                y = (y - 0.08) * (double) 0.98F;
                if (mount && tick == 4) {
                    // The server writes no velocity of its own with either packet.
                    try (var ignored = JavaTickFixture.observeOnly()) {
                        f.addEntity(MOUNT, "minecraft:minecart", at);
                        f.setPassengers(MOUNT, List.of(f.player.entityID));
                        f.pongThrough(f.player.lastTransactionSent.get());
                        f.setPassengers(MOUNT, List.of());
                        f.pongThrough(f.player.lastTransactionSent.get());
                    }
                }
            }
            return budget.run();
        }
    }

    /** A fall in which the client moves {@code x}, {@code z} further once and keeps it, then a glide. */
    private static Run gliding(ClientVersion version, double x, double z, int rocketAt, int ticks) throws Exception {
        try (var f = fixture(version)) {
            f.player.yRot = PITCH;
            Vec3 at = new Vec3(0.5, FLOOR_Y + 200, -7);
            Vec3 v = new Vec3(0, -0.3, 0.4);
            f.place(at, v);
            for (int tick = 0; tick < 3; tick++) {
                if (tick == 1) v = v.add(x, 0, z);
                at = at.add(v);
                f.tick(at, false);
                v = new Vec3(v.x * AIR, (v.y - 0.08) * (double) 0.98F, v.z * AIR);
            }
            f.player.isGliding = true;
            f.player.refreshPlayerPose();
            Vector3dm look = ReachUtils.getLook(f.player, 0, PITCH);
            var budget = new Budget();
            for (int tick = 0; tick < ticks; tick++) {
                if (tick == rocketAt) attachRocket(f);
                if (Math.abs(v.y) < 0.003) v = new Vec3(v.x, 0, v.z);
                v = ElytraTransform.getElytraMovement(f.player, v, look, PITCH, 0.08);
                at = at.add(v);
                f.tick(at, false);
                if (budget.setBack(f, tick)) break;
                if (rocketAt >= 0 && tick >= rocketAt)
                    v = v.add(
                            look.getX() * 0.1 + (look.getX() * 1.5 - v.x) * 0.5,
                            look.getY() * 0.1 + (look.getY() * 1.5 - v.y) * 0.5,
                            look.getZ() * 0.1 + (look.getZ() * 1.5 - v.z) * 0.5);
            }
            return budget.run();
        }
    }

    /** One push every {@code period} ticks that coasts below the cutoff, on {@code floor} or, at -1, in water. */
    private static Run sliding(int floor, double friction, double push, int period, int ticks) throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            if (floor == -1) f.water(new BlockPos(-8, FLOOR_Y, -8), new BlockPos(8, FLOOR_Y + 3, 8));
            else floor(f, floor);
            Vec3 at = new Vec3(0.5, FLOOR_Y, -6.5);
            f.place(at, Vec3.ZERO);
            f.input(NONE);
            f.tick(at, true);
            double z = 0;
            var budget = new Budget();
            for (int tick = 0; tick < ticks; tick++) {
                z = z * friction + (tick % period == 2 ? push : 0);
                at = at.add(0, 0, z);
                f.tick(at, true);
                if (budget.setBack(f, tick)) break;
            }
            return budget.run();
        }
    }

    private static void attachRocket(JavaTickFixture f) {
        var entities = f.player.compensatedEntities;
        entities.addEntity(
                ROCKET, EntityTypeIds.FIREWORK_ROCKET, new Vec3(f.player.x, f.player.y, f.player.z), 0, 0, 0);
        var rocket = (PacketEntityFirework) entities.getEntity(ROCKET);
        rocket.attachment = f.player.entityID;
        f.player.compensatedFireworks.addNewFirework(ROCKET);
    }

    private static int vine() {
        return DataTables.defaults().registry().block("minecraft:vine").defaultState();
    }

    private static void floor(JavaTickFixture f, int state) {
        for (int x = -8; x <= 8; x++)
            for (int z = -8; z <= 8; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), state);
        settle(f);
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.xRot = 0;
        return f;
    }

    /** No setback, and no more than {@code charged}: what the budget holds when the prediction never follows the push. */
    private static void assertWithin(double charged, Run run) {
        assertEquals(-1, run.setback(), run.toString());
        assertTrue(run.charged() <= charged + 0.005, run + " over " + charged);
    }

    /** Follows OffsetHandler's setback budget. */
    private static final class Budget {
        private int setback = -1;
        private double charged;

        boolean setBack(JavaTickFixture f, int tick) throws Exception {
            Field field = OffsetHandler.class.getDeclaredField("advantageGained");
            field.setAccessible(true);
            double now = field.getDouble(f.player.checkManager.getOffsetHandler());
            charged = Math.max(charged, now);
            if (f.player.getSetbackTeleportUtil().isPendingSetback()) setback = tick;
            return setback != -1;
        }

        Run run() {
            return new Run(setback, charged);
        }
    }
}
