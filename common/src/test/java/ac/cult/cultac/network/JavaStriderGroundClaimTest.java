package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Strider#floatStrider grounds only a strider in lava, above the lower half of its block, with no lava over it. */
class JavaStriderGroundClaimTest {
    private static final int VEHICLE = 100;
    /** Strider#getRiddenSpeed on lava and out of it; Pig#getRiddenSpeed. LivingEntity#getFlyingSpeed takes a tenth. */
    private static final float WARM = (float) ((double) 0.175F * 0.55F);

    private static final float COLD = (float) ((0.175D + 0.175D * -0.34F) * 0.35F);
    private static final float PIG = (float) (0.25D * 0.225D);

    /** {@code depth} blocks of lava from FLOOR_Y at z of {@code lavaFromZ} and more; the root starts airborne. */
    private record Case(String name, int type, int depth, int lavaFromZ, Vec3 start, double fall, float input) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final List<Case> CASES = List.of(
            new Case("beside the lava", EntityTypeIds.STRIDER, 1, 1, new Vec3(0.5, 0.75, 0.4), -0.1, COLD),
            new Case("above the lava", EntityTypeIds.STRIDER, 1, -3, new Vec3(0.5, 1.2, 0.5), -0.1, WARM),
            new Case("under lava", EntityTypeIds.STRIDER, 3, -3, new Vec3(0.5, 0.8, 0.5), -0.1, WARM),
            new Case("in the lower half", EntityTypeIds.STRIDER, 1, -3, new Vec3(0.5, 0.4, 0.5), -0.1, WARM),
            new Case("another vehicle", EntityTypeIds.PIG, 1, -3, new Vec3(0.5, 0.95, 0.5), -0.1, PIG));

    @ParameterizedTest(name = "{0} {2}")
    @MethodSource("claims")
    void aGroundClaimWithoutFloatStriderOrALandingIsFlagged(String release, ClientVersion version, Case c)
            throws Exception {
        for (boolean claim : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                Vec3 at = mount(f, version, c);
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, c.fall, 0));
                var result = f.rideTick(at.add(0, c.fall, c.input * 0.1F), claim);
                assertTrue(result.getFlags().isEmpty(), release + " " + claim + ": " + describe(result));
                assertEquals(
                        claim ? 1.0D : 0.0D,
                        f.player.checkManager.getCheck(VehicleGround.class).violations,
                        release + " claim " + claim);
            }
        }
    }

    /** On the surface the strider's ground speed is the most a move gains, in the lava its air speed. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aStriderFasterThanItsRiddenSpeedIsFlagged(String release, ClientVersion version) throws Exception {
        for (boolean surface : new boolean[] {true, false}) {
            var c = new Case("", EntityTypeIds.STRIDER, surface ? 1 : 3, -3, new Vec3(0.5, 0.7, 0.5), -0.1, 0);
            for (boolean faster : new boolean[] {false, true}) {
                try (var f = new JavaTickFixture()) {
                    Vec3 at = mount(f, version, c);
                    f.player.compensatedEntities.getEntity(VEHICLE).onGround = surface;
                    f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.fromBoolean(surface));
                    f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, c.fall, 0));
                    double vanilla = surface ? WARM : WARM * 0.1F;
                    var result = f.rideTick(at.add(0, c.fall, faster ? vanilla + 0.0104D : vanilla), surface);
                    if (faster) JavaTickFixture.assertRejected(result, "VehicleOffset");
                    else assertTrue(result.getFlags().isEmpty(), release + ": " + describe(result));
                }
            }
        }
    }

    private static Vec3 mount(JavaTickFixture f, ClientVersion version, Case c) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        for (int x = -3; x <= 3; x++) {
            for (int z = c.lavaFromZ; z <= 4; z++) {
                for (int y = 0; y < c.depth; y++)
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y + y, z), BlockIds.LAVA.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 at = c.start.add(0, FLOOR_Y, 0);
        f.place(at, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(VEHICLE, c.type, at, 0, 0, 0);
        var vehicle = (PacketEntityRideable) f.player.compensatedEntities.getEntity(VEHICLE);
        vehicle.hasSaddle = true;
        String steering =
                c.type == EntityTypeIds.PIG ? "minecraft:carrot_on_a_stick" : "minecraft:warped_fungus_on_a_stick";
        f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack(steering, 1));
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        vehicle.onGround = false;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
        return at;
    }

    static Stream<Arguments> claims() {
        return releases()
                .flatMap(release -> CASES.stream().map(c -> Arguments.of(release.get()[0], release.get()[1], c)));
    }

    static Stream<Arguments> releases() {
        return Stream.of(
                Arguments.of("1.21.11", ClientVersion.V_1_21_11),
                Arguments.of("26.2", ClientVersion.V_26_2),
                Arguments.of("26.3", ClientVersion.V_26_3));
    }
}
