package ac.cult.cultac.network;

import static ac.cult.cultac.network.HorsePushedBeforeSaddleTest.HORSE;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * A client mounts a rearing horse with the forward key held. AbstractHorse#mobInteract runs doPlayerRide on the client,
 * whose clearStanding lets AbstractHorse#getRiddenInput steer the first ride tick, before the server's flags say so.
 */
class HorseRearingMountTest {
    private static final Vec3 HORSE_AT = new Vec3(0.5, FLOOR_Y, 3.5);
    private static final Vec3 RIDER_AT = new Vec3(0.5, FLOOR_Y, 1.3);
    private static final double SPEED = 0.225F * 0.98F;

    @Test
    void theClickThatMountsARearingHorseLetsItWalk() throws Exception {
        try (var ignored = observeOnly();
                var f = mounted(true, 0x22)) {
            PredictionResult first = f.rideTick(HORSE_AT.add(0.0, 0.0, SPEED), true);
            assertTrue(exact(first) && !first.hasEffectiveFlags(), describe(first));
        }
    }

    /** The server's mount without a click leaves the horse rearing on the client, which holds it in place. */
    @Test
    void aMountWithoutAClickKeepsTheHorseInPlace() throws Exception {
        try (var ignored = observeOnly();
                var f = mounted(false, 0x22)) {
            PredictionResult first = f.rideTick(HORSE_AT.add(0.0, 0.0, SPEED), true);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /** The click gives the horse no more than its speed. */
    @Test
    void aFasterFirstMoveFlags() throws Exception {
        try (var ignored = observeOnly();
                var f = mounted(true, 0x22)) {
            PredictionResult first = f.rideTick(HORSE_AT.add(0.0, 0.0, SPEED + 0.05), true);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /** Flags the server syncs after the click rule again. */
    @Test
    void theNextSyncedRearingHoldsTheHorse() throws Exception {
        try (var ignored = observeOnly();
                var f = mounted(true, 0x22)) {
            PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
            assertTrue(horse.mayHaveClearedStanding);
            flags(f, 0x22);
            assertFalse(horse.mayHaveClearedStanding);
            PredictionResult first = f.rideTick(HORSE_AT.add(0.0, 0.0, SPEED), true);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    private static JavaTickFixture mounted(boolean clicks, int flags) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        f.player.setExperimentalChecks(true);
        var check = f.player.checkManager.getCheck(VehicleOffset.class);
        check.setEnabled(true);
        check.reload();
        f.place(RIDER_AT, new Vec3(0.0, JavaTickFixture.RESTING_Y, 0.0));
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.addEntity(HORSE, "minecraft:horse", HORSE_AT);
        f.pongThrough(f.player.lastTransactionSent.get());
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.onGround = true;
        flags(f, flags);
        horse.hasSaddle = true;
        for (int tick = 0; tick < 5; tick++) f.tick(RIDER_AT, true);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        if (clicks) click(f);
        f.tick(RIDER_AT.add(0.0, 0.0, 0.1F * 0.98F), true);
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        return f;
    }

    private static void click(JavaTickFixture f) {
        var packet = new ServerboundInteract(HORSE, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false);
        new PacketPlayerAttack()
                .onInteract(
                        new PacketReceiveEvent<>(
                                f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet),
                        f.player,
                        packet);
    }

    /** AbstractHorse's DATA_ID_FLAGS: 0x02 FLAG_TAME, 0x20 FLAG_STANDING. */
    private static void flags(JavaTickFixture f, int flags) {
        f.player.compensatedEntities.updateEntityMetadata(
                HORSE, List.of(new EntityMetadata.Entry(18, (byte) flags, ByteBuffer.allocate(0))));
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
