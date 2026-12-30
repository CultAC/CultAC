package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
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
 * A rider leaves a horse standing in a cobweb and mounts it again. Entity#stuckSpeedMultiplier of the horse's last
 * ridden tick stays until its next Entity#move, and the client moves no horse it does not control.
 */
class JavaRemountInWebTest {
    private static final int HORSE = 100;
    private static final float SPEED = 0.2F;
    private static final double WEB = 0.25;
    private static final Vec3 BESIDE = new Vec3(3.5, FLOOR_Y, 0.5);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2"})
    void theFirstMoveAfterTheMountIsStuck(ProtocolVersion protocol, ClientVersion version) throws Exception {
        assertEquals("", play(protocol, version, 1));
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2"})
    void aFasterFirstMoveFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        assertFalse(play(protocol, version, 2).isEmpty());
    }

    private static String play(ProtocolVersion protocol, ClientVersion version, double remountScale) throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 2; z++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y, z), BlockIds.COBWEB.defaultState());
                }
            }
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.2);
            f.player.xRot = 0;
            f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, at, 0, 0, 0);
            var horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
            horse.hasSaddle = true;
            horse.isTame = true;
            horse.movementSpeedAttribute = SPEED;
            horse.onGround = true;
            f.place(BESIDE, new Vec3(0.0, JavaTickFixture.RESTING_Y, 0.0));
            f.input(FORWARD);
            mount(f);
            var processor = f.player.checkManager.getSimulationProcessor();
            processor.seedStartingVelocity(new Vec3(0.0, JavaTickFixture.RESTING_Y, 0.0));
            processor.setLastOnGround(DesyncStatus.TRUE);
            double walk = ClientMoveInput.of(f, FORWARD, 1.0F, SPEED, 0).z;
            double[] ridden = {walk, (walk + walk * 0.6F * 0.91F) * WEB, walk * WEB};
            for (int tick = 0; tick < ridden.length; tick++) {
                at = at.add(0, 0, ridden[tick]);
                var result = f.rideTick(at, true);
                if (!exact(result)) return "ridden tick " + tick + ' ' + describe(result);
            }
            f.setPassengers(HORSE, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            f.place(BESIDE, new Vec3(0.0, JavaTickFixture.RESTING_Y, 0.0));
            f.input(NONE);
            f.tick(BESIDE, true);
            f.input(FORWARD);
            f.tick(BESIDE.add(0, 0, ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, 0).z), true);
            mount(f);
            at = at.add(0, 0, walk * WEB * remountScale);
            var result = f.rideTick(at, true);
            return exact(result) ? "" : describe(result);
        }
    }

    private static void mount(JavaTickFixture f) {
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
