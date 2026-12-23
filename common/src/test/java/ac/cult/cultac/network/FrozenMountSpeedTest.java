package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * LivingEntity#aiStep runs removeFrost and tryAddFrost only in a ServerLevel, so a ridden horse on the client keeps the
 * minecraft:powder_snow modifier of the last attribute packet and travels at that speed. The attribute is a recorded
 * frozen horse's.
 */
class FrozenMountSpeedTest {
    private static final int HORSE = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final double BASE = 0.23916818864374403;
    private static final double ARMOR = 0.07;
    private static final double FROST = -0.05000000074505806;

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_4, V_26_4"})
    void aFrozenHorseTravelsAtTheSpeedTheServerSent(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            PredictionResult result = rideFrozen(f, BASE + ARMOR + FROST);
            assertTrue(exact(result), describe(result));
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_4, V_26_4"})
    void aFrozenHorseAtItsWarmSpeedFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            PredictionResult result = rideFrozen(f, BASE + ARMOR);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** The first ground tick, from rest and with forward held, of a horse that travels at {@code speed}. */
    private static PredictionResult rideFrozen(JavaTickFixture f, double speed) {
        f.player.setExperimentalChecks(true);
        Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
        offset.setEnabled(true);
        offset.reload();
        f.place(START, Vec3.ZERO);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, START, 0, 0, 0);
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.hasSaddle = true;
        horse.isTame = true;
        horse.onGround = true;
        var attributes = new ClientboundUpdateAttributes(
                HORSE,
                List.of(new AttributeSnapshot(
                        "minecraft:movement_speed",
                        BASE,
                        List.of(
                                new AttributeModifier("test:armor", ARMOR, AttributeModifier.Operation.ADD_VALUE),
                                new AttributeModifier(
                                        "minecraft:powder_snow", FROST, AttributeModifier.Operation.ADD_VALUE)))));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, attributes, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, attributes);
        event.tasksAfter().forEach(Runnable::run);
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, -0.0784000015258789, 0));
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        float ground = (float) speed * (0.21600002F / (0.6F * 0.6F * 0.6F));
        return f.rideTick(START.add(0, 0, 0.98F * ground), true);
    }
}
