package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * The ticks around a ridden strider's last lava contact. Strider#checkFallDamage leaves the contact of a strider in
 * lava alone, so Strider#floatStrider still floats it where its move left the lava. Strider#tick reads the contact for
 * its warmth before Entity#baseTick updates it, so it is still warm one tick later.
 */
class JavaStriderLeavingLavaTest {
    private static final int STRIDER = 100;
    private static final double WARM = (float) ((double) 0.175F * 0.55F);
    private static final double COLD = (float) ((0.175D + 0.175D * -0.34F) * 0.35F);
    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    /** From the surface of a pool a step up onto its shore, then on over the stone. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aStriderStepsOntoTheShore(String release, ClientVersion version) throws Exception {
        // The timer rejects the end of none of the ticks, or of one.
        for (int rejected = -1; rejected < 4; rejected++) stepOntoTheShore(version, rejected);
    }

    private static void stepOntoTheShore(ClientVersion version, int rejected) throws Exception {
        try (var f = new JavaTickFixture()) {
            for (int z = -3; z <= 5; z++) {
                fill(f, z, (z < 2 ? BlockIds.LAVA : BlockIds.STONE).defaultState());
            }
            Vec3 at = new Vec3(0.5, FLOOR_Y + 0.5, 2 - 0.45 - 0.01);
            mount(f, version, at, 0);

            at = ride(f, at.add(0, 0.5, WARM), true, 0, rejected);
            double y = RESTING_Y * 0.5 + 0.05;
            double z = WARM * GROUND_FRICTION * 0.5;
            at = ride(f, at.add(0, y, z + WARM), false, 1, rejected);
            y = (y - 0.08) * 0.98F;
            z = (z + WARM) * GROUND_FRICTION;
            // Off the ground, the block under the strider's feet is the pool's again.
            at = ride(f, new Vec3(at.x, FLOOR_Y + 1, at.z + z + WARM * 0.1F), true, 2, rejected);
            z = (z + WARM * 0.1F) * 0.91F;
            ride(f, at.add(0, 0, z + COLD), true, 3, rejected);
        }
    }

    /** On stone beside a lava block that only the side of its box touches, away from it. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aStriderWalksOffTheSideOfALavaBlock(String release, ClientVersion version) throws Exception {
        // The timer rejects the end of none of the ticks, or of one.
        for (int rejected = -1; rejected < 3; rejected++) walkOffTheSide(version, rejected);
    }

    private static void walkOffTheSide(ClientVersion version, int rejected) throws Exception {
        try (var f = new JavaTickFixture()) {
            for (int z = 1; z <= 3; z++) fill(f, z, BlockIds.LAVA.defaultState());
            Vec3 at = new Vec3(0.5, FLOOR_Y, 1 - 0.45 + 0.01);
            mount(f, version, at, 180);

            at = ride(f, at.add(0, 0, -(double) 0.02F), true, 0, rejected);
            // LivingEntity#travelInLava halves the velocity and adds a quarter of the gravity, then floatStrider.
            double y = -0.02 * 0.5 + 0.05;
            double z = 0.02F * 0.5 * 0.5;
            at = ride(f, at.add(0, y, -(z + WARM)), false, 1, rejected);
            y = (y - 0.08) * 0.98F;
            z = (z + WARM) * GROUND_FRICTION;
            ride(f, at.add(0, y, -(z + COLD * 0.1F)), false, 2, rejected);
        }
    }

    private static Vec3 ride(JavaTickFixture f, Vec3 to, boolean onGround, int tick, int rejected) throws Exception {
        if (tick == rejected) f.rejectedTickEnd(() -> f.rideTick(to, onGround));
        else f.rideTick(to, onGround);
        var prediction = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(exact(prediction), "rejected " + rejected + ", tick " + tick + ": " + describe(prediction));
        assertEquals(0.0D, f.player.checkManager.getCheck(VehicleGround.class).violations, "tick " + tick);
        return to;
    }

    private static void fill(JavaTickFixture f, int z, int block) {
        for (int x = -3; x <= 3; x++) f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), block);
    }

    private static void mount(JavaTickFixture f, ClientVersion version, Vec3 at, float yaw) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(at, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(STRIDER, EntityTypeIds.STRIDER, at, 0, 0, 0);
        var strider = (PacketEntityStrider) f.player.compensatedEntities.getEntity(STRIDER);
        strider.hasSaddle = true;
        f.player
                .getInventory()
                .inventory
                .setHeldItem(ItemUtil.modelItems().stack("minecraft:warped_fungus_on_a_stick", 1));
        f.setPassengers(STRIDER, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        strider.onGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, RESTING_Y, 0));
        f.player.xRot = yaw;
    }

    static Stream<Arguments> releases() {
        return Stream.of(
                Arguments.of("1.21.11", ClientVersion.V_1_21_11),
                Arguments.of("26.2", ClientVersion.V_26_2),
                Arguments.of("26.3", ClientVersion.V_26_3));
    }
}
