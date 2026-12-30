package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A piston pushes a block sideways into a ridden boat on the floor. PistonMovingBlockEntity#moveCollidedEntities is an
 * Entity#move without a downward part, which clears Entity#onGround. From 26.3 Minecraft#tick sends the vehicle's move
 * after that pass; an older client sends it before.
 */
class BoatShovedByPistonTest {
    private static final int BOAT = 100;
    private static final double OVERLAP = 0.07;
    private static final double HALF = 1.375F / 2.0F;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 1.0 - OVERLAP + HALF);

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_4, V_26_3", "V26_4, V_26_4"})
    void aSidewaysShoveClearsTheGroundItReports(ProtocolVersion protocol, ClientVersion version) throws Exception {
        for (boolean lies : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(protocol, version);
                    var ignored = observeOnly()) {
                boolean reportsShove = version.isNewerThanOrEquals(ClientVersion.V_26_3);
                VehicleGround ground = mount(f);
                int piston = piston();
                BlockPos base = new BlockPos(0, FLOOR_Y, -2);
                f.player.compensatedWorld.updateBlock(base, piston);
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(0, FLOOR_Y, -1), BlockIds.STONE.defaultState());
                for (int tick = 0; tick < 3; tick++) f.rideTick(AT, true);
                assertEquals(0, ground.violations);

                JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.SOUTH.get3DDataValue(), piston);
                assertVehicleExact(f.rideTick(AT, !lies), 0);
                assertEquals(lies, ground.violations > 0);
                if (lies) continue;
                Vec3 shoved = AT.add(0, 0, OVERLAP + 0.01);
                assertVehicleExact(f.rideTick(reportsShove ? shoved : AT, !reportsShove), 1);
                for (int tick = 2; tick < 5; tick++) assertVehicleExact(f.rideTick(shoved, true), tick);
                assertEquals(0, ground.violations);
                f.rideTick(shoved, false);
                assertTrue(ground.violations > 0);
            }
        }
    }

    /**
     * The server puts the boat back where a slime block shoved it. ClientPacketListener#handleMoveVehicle snaps the
     * position alone, so the launch of PistonMovingBlockEntity#moveCollidedEntities is the next travel.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, true",
        "V26_2, V_26_2, true",
        "V1_21_11, V_1_21_11, false",
        "V26_2, V_26_2, false"
    })
    void aSlimeLaunchOutlivesAMoveVehicle(ProtocolVersion protocol, ClientVersion version, boolean slime)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mount(f);
            BlockPos base = new BlockPos(0, FLOOR_Y, -2);
            f.player.compensatedWorld.updateBlock(base, piston());
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y - 1, -1), BlockIds.OBSIDIAN.defaultState());
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(0, FLOOR_Y, -1), (slime ? BlockIds.SLIME_BLOCK : BlockIds.STONE).defaultState());
            for (int tick = 0; tick < 3; tick++) f.rideTick(AT, true);
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.SOUTH.get3DDataValue(), piston());
            for (int tick = 0; tick < 2; tick++) assertVehicleExact(f.rideTick(AT, true), tick);

            Vec3 at = AT.add(0, 0, OVERLAP + 0.01);
            int before = f.player.lastTransactionSent.get();
            f.serverMoveVehicle(at, 0, 0);
            f.pongThrough(before);
            f.moveVehicle(at, 0, 0, false);
            f.pongThrough(f.player.lastTransactionSent.get());
            double velocity = 1;
            for (int tick = 2; tick < 5; tick++) {
                velocity *= 0.6F;
                at = at.add(0, 0, velocity);
                PredictionResult result = f.rideTick(at, true);
                if (slime) assertVehicleExact(result, tick);
                else assertTrue(tick > 2 || !result.getFlags().isEmpty(), describe(result));
            }
        }
    }

    /** Pistons lift the boat by half a block a tick; floatBoat's gravity presses it onto the risen block. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, 0", "V26_2, V_26_2, 0", "V1_21_11, V_1_21_11, 0.05", "V26_2, V_26_2, 0.05"
    })
    void aLiftedBoatStandsOnTheBlock(ProtocolVersion protocol, ClientVersion version, double extra) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mount(f);
            var registry = DataTables.defaults().registry();
            int up = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
            for (int x = -1; x <= 1; x++) {
                for (int z = 0; z <= 2; z++) {
                    BlockPos base = new BlockPos(x, FLOOR_Y - 2, z);
                    f.player.compensatedWorld.updateBlock(base, up);
                    f.player.compensatedWorld.updateBlock(
                            base.relative(Direction.UP), BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.rideTick(AT, true);
            for (int x = -1; x <= 1; x++) {
                for (int z = 0; z <= 2; z++) {
                    JavaPistonSlimeLaunchTest.blockEvent(
                            f, new BlockPos(x, FLOOR_Y - 2, z), 0, Direction.UP.get3DDataValue(), up);
                }
            }
            assertVehicleExact(f.rideTick(AT, true), 0);
            assertVehicleExact(f.rideTick(AT.add(0, 0.5, 0), true), 1);
            PredictionResult result = f.rideTick(AT.add(0, 1 + extra, 0), true);
            if (extra == 0) {
                assertVehicleExact(result, 2);
                assertVehicleExact(f.rideTick(AT.add(0, 1, 0), true), 3);
            } else assertTrue(!result.getFlags().isEmpty(), describe(result));
        }
    }

    private static int piston() {
        var registry = DataTables.defaults().registry();
        return registry.with(registry.block("minecraft:piston").defaultState(), "facing", "south");
    }

    private static VehicleGround mount(JavaTickFixture f) throws Exception {
        VehicleGround ground = f.player.checkManager.getCheck(VehicleGround.class);
        ground.setEnabled(true);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(AT, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, AT, 0, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        return ground;
    }
}
