package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A ridden horse walks along a wall off a ledge two blocks high. Entity#collide tries a step up the wall, which leads
 * nowhere, so no collision touches the fall and each tick of it starts from the fall of the tick before.
 */
class HorseLedgeFallTest {
    private static final int HORSE = 100;
    private static final float SPEED = 0.14814077F;
    private static final float YAW = -45.0F;
    private static final double LEDGE = FLOOR_Y + 2;
    /** Half a horse's width from the wall's face. */
    private static final double Z = 1.0 - 1.3964844F / 2.0F;

    private static final float GROUND_FRICTION = 0.6F * 0.91F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_1, V_26_1", "V26_2, V_26_2", "V26_3, V_26_3"})
    void theFallGoesOn(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var horse = new WalkedOff(protocol, version)) {
            for (int tick = 0; tick < 4; tick++) assertExact(horse.airborne());
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_1, V_26_1", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aFallThatStartsAgainFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var horse = new WalkedOff(protocol, version)) {
            double next = (horse.fall - 0.08) * (double) 0.98F;
            horse.fall = 0.0;
            PredictionResult result = horse.airborne();
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
            assertEquals(horse.fall - next, result.getOffset(), 1.0E-5, describe(result));
        }
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    /** The horse at the end of its first tick without a floor. */
    private static final class WalkedOff implements AutoCloseable {
        final JavaTickFixture f;
        private Vec3 at = new Vec3(1.5, LEDGE, Z);
        /** The x of deltaMovement after LivingEntity#travelInAir's friction, which it reads before the move. */
        private double carried;

        double fall = JavaTickFixture.RESTING_Y;

        WalkedOff(ProtocolVersion protocol, ClientVersion version) throws Exception {
            f = new JavaTickFixture(protocol, version);
            for (int x = -2; x <= 7; x++) {
                for (int y = 0; y <= 6; y++) stone(x, y, 1);
                for (int z = -2; z <= 0 && x <= 0; z++) stone(x, 1, z);
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.xRot = YAW;
            f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, at, YAW, 0, 0);
            var horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
            horse.hasSaddle = true;
            horse.isTame = true;
            horse.movementSpeedAttribute = SPEED;
            horse.onGround = true;
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(FORWARD);
            f.tickEnd();
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0.0, fall, 0.0));
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
            for (int tick = 0; tick < 3; tick++) {
                boolean ledge = tick < 2;
                assertExact(move(SPEED, ledge ? 0.0 : fall, GROUND_FRICTION, ledge));
            }
        }

        /** LivingEntity#travelInAir after the tick before: gravity and drag, then the move. */
        PredictionResult airborne() {
            fall = (fall - 0.08) * (double) 0.98F;
            return move(SPEED * 0.1F, fall, 0.91F, false);
        }

        private PredictionResult move(float speed, double y, float friction, boolean onGround) {
            double x = carried + ClientMoveInput.of(f, FORWARD, 1.0F, speed, YAW).x;
            carried = x * friction;
            at = at.add(x, y, 0.0);
            return f.rideTick(at, onGround);
        }

        private void stone(int x, int y, int z) {
            f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + y, z), BlockIds.STONE.defaultState());
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
