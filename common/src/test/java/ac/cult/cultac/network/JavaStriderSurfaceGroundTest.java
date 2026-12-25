package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Strider#tick runs Strider#floatStrider after LivingEntity#tick. A strider in lava that ends above the 0.5-high
 * liquid column of its block, with no lava over it, is set on the ground by Entity#setOnGround(true), even when its
 * own move went up and collided with nothing. ServerboundMoveVehiclePacket#fromEntity reports that ground, and the
 * next ridden travel accelerates with it.
 */
class JavaStriderSurfaceGroundTest {
    private static final int STRIDER = 100;
    private static final float RIDDEN_SPEED = (float) ((double) 0.175F * 0.55F);

    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aStriderRisingOutOfTheColumnIsGroundedAndWalksOnTheSurface(String release, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.checkManager.getNoFall().setEnabled(true);
            pool(f);
            Vec3 position = new Vec3(0.5, FLOOR_Y + 0.49D, 0.5);
            var strider = mount(f, position);
            strider.onGround = false;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
            Vec3 velocity = new Vec3(0, 0.02D, 0);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(velocity);

            // Airborne at the start, LivingEntity#travelInAir rises through the column's top with air input.
            if (version.isOlderThan(ClientVersion.V_1_21_5)) velocity = velocity.scale(0.98D);
            Vec3 rise = new Vec3(0, velocity.y, RIDDEN_SPEED * 0.1F);
            position = position.add(rise);
            assertTrue(position.y > FLOOR_Y + 0.5D);
            var risen = f.rideTick(position, true);
            assertTrue(exact(risen), release + ": " + describe(risen));
            assertTrue(strider.onGround, release + ": floatStrider's ground must carry to the next travel");
            assertEquals(
                    DesyncStatus.TRUE,
                    f.player.checkManager.getSimulationProcessor().getLastOnGround(),
                    release);
            // On the surface floatStrider grounds the strider and leaves the delta movement unscaled.
            velocity = new Vec3(0, (rise.y - 0.08D) * 0.98F, rise.z * 0.91F);
            var carried = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
            assertFalse(carried.isEmpty());
            for (Vec3 actual : carried) {
                assertEquals(velocity.y, actual.y, 1.0E-12, release);
                assertEquals(velocity.z, actual.z, 1.0E-12, release);
            }

            // Grounded, the next travel takes the full ridden speed and lands on the column's top.
            if (version.isOlderThan(ClientVersion.V_1_21_5)) velocity = velocity.scale(0.98D);
            Vec3 walk = new Vec3(0, FLOOR_Y + 0.5D - position.y, velocity.z + RIDDEN_SPEED);
            var walked = f.rideTick(position.add(walk), true);
            assertTrue(exact(walked), release + ": " + describe(walked));
        }
    }

    /**
     * A strider falling through the lava's surface collides with nothing. Before 26.1 it is in lava when its tick starts
     * under the surface; from 26.1 LivingEntity#checkFallDamage also refreshes that at the end of the move.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("fallsIntoTheLava")
    void aStriderFallingIntoTheUpperHalfIsGroundedWithoutALanding(
            String release, ClientVersion version, double height, double fallen) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
            pool(f);
            Vec3 position = new Vec3(0.5, FLOOR_Y + height, 0.5);
            var strider = mount(f, position);
            strider.onGround = false;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, fallen - height, 0));

            f.rideTick(new Vec3(0.5, FLOOR_Y + fallen, 0.5 + RIDDEN_SPEED * 0.1F), true);
            assertEquals(0.0D, f.player.checkManager.getCheck(VehicleGround.class).violations, release);
            assertTrue(strider.onGround, release + ": floatStrider's ground must carry to the next travel");
            assertEquals(
                    DesyncStatus.TRUE,
                    f.player.checkManager.getSimulationProcessor().getLastOnGround(),
                    release);
        }
    }

    /** A strider in lava when its tick starts stays in it for floatStrider, also where its move leaves the lava. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aStriderRisingOutOfTheLavaIsGrounded(String release, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
            pool(f);
            Vec3 position = new Vec3(0.5, FLOOR_Y + 0.85D, 0.5);
            var strider = mount(f, position);
            strider.onGround = false;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, 0.1D, 0));

            f.rideTick(position.add(0, 0.1D, RIDDEN_SPEED * 0.1F), true);
            assertEquals(0.0D, f.player.checkManager.getCheck(VehicleGround.class).violations, release);
            assertTrue(strider.onGround, release);
        }
    }

    static Stream<Arguments> fallsIntoTheLava() {
        return Stream.of(
                Arguments.of("1.21.11", ClientVersion.V_1_21_11, fallen(2), fallen(3)),
                Arguments.of("26.2", ClientVersion.V_26_2, fallen(1), fallen(2)),
                Arguments.of("26.3", ClientVersion.V_26_3, fallen(1), fallen(2)));
    }

    /** The height over the pool's floor a strider that stepped off a block beside it has after {@code ticks} ticks. */
    private static double fallen(int ticks) {
        double height = 1.0D;
        double velocity = 0.0D;
        for (int tick = 0; tick < ticks; tick++) {
            velocity = (velocity - 0.08D) * 0.98F;
            height += velocity;
        }
        return height;
    }

    static Stream<Arguments> releases() {
        return Stream.of(
                Arguments.of("1.21.11", ClientVersion.V_1_21_11),
                Arguments.of("26.2", ClientVersion.V_26_2),
                Arguments.of("26.3", ClientVersion.V_26_3));
    }

    private static void pool(JavaTickFixture f) {
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++)
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.LAVA.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static PacketEntityStrider mount(JavaTickFixture f, Vec3 position) throws Exception {
        f.place(position, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(STRIDER, EntityTypeIds.STRIDER, position, 0, 0, 0);
        var strider = (PacketEntityStrider) f.player.compensatedEntities.getEntity(STRIDER);
        strider.hasSaddle = true;
        f.player
                .getInventory()
                .inventory
                .setHeldItem(ItemUtil.modelItems().stack("minecraft:warped_fungus_on_a_stick", 1));
        f.setPassengers(STRIDER, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        return strider;
    }
}
