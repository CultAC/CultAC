package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A piston lifts the block under a ridden horse. Each pass of PistonMovingBlockEntity#moveCollidedEntities leaves the
 * horse .01 above the block, and the travel after it lands the horse on the block's face.
 */
class JavaPistonLiftsAHorseTest {
    private static final int HORSE = 100;
    private static final float SPEED = 0.2F;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, false", "V26_2, V_26_2, false", "V1_21_11, V_1_21_11, true", "V26_2, V_26_2, true"
    })
    void aLiftedHorseStandsOnTheBlock(ProtocolVersion protocol, ClientVersion version, boolean walks) throws Exception {
        assertEquals("", play(protocol, version, walks, 0));
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2"})
    void aHorseAboveTheBlockFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        assertFalse(play(protocol, version, false, 0.05).isEmpty());
    }

    private static String play(ProtocolVersion protocol, ClientVersion version, boolean walks, double extra)
            throws Exception {
        StringBuilder bad = new StringBuilder();
        try (var f = new JavaTickFixture(protocol, version)) {
            var registry = DataTables.defaults().registry();
            int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    BlockPos base = new BlockPos(x, FLOOR_Y - 2, z);
                    f.player.compensatedWorld.updateBlock(base, piston);
                    f.player.compensatedWorld.updateBlock(
                            base.relative(Direction.UP), BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.2);
            f.player.xRot = 0;
            f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, at, 0, 0, 0);
            var horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
            horse.hasSaddle = true;
            horse.isTame = true;
            horse.movementSpeedAttribute = SPEED;
            horse.onGround = true;
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            ServerboundPlayerInput keys = walks ? FORWARD : NONE;
            f.input(keys);
            f.tickEnd();
            var processor = f.player.checkManager.getSimulationProcessor();
            processor.seedStartingVelocity(new Vec3(0.0, JavaTickFixture.RESTING_Y, 0.0));
            processor.setLastOnGround(DesyncStatus.TRUE);
            double z = 0;
            for (int tick = 0; tick < (walks ? 5 : 4) && bad.isEmpty(); tick++) {
                if (tick == 1) {
                    for (int x = -1; x <= 1; x++) {
                        for (int bz = -1; bz <= 1; bz++) {
                            JavaPistonSlimeLaunchTest.blockEvent(f, new BlockPos(x, FLOOR_Y - 2, bz), 0, 1, piston);
                        }
                    }
                }
                f.input(keys);
                if (walks) z += ClientMoveInput.of(f, keys, 1.0F, SPEED, 0).z;
                double y = FLOOR_Y + Math.min(1.0, 0.5 * Math.max(0, tick - 1)) + (tick == 3 ? extra : 0);
                at = new Vec3(at.x, y, at.z + z);
                if (!walks && tick < 2) {
                    // A resting vehicle commits no prediction.
                    f.moveVehicle(at, 0, 0, true);
                    f.tickEnd();
                    continue;
                }
                PredictionResult result = f.rideTick(at, true);
                z *= 0.6F * 0.91F;
                if (!exact(result)) bad.append("tick ").append(tick).append(' ').append(describe(result));
            }
        }
        return bad.toString();
    }
}
