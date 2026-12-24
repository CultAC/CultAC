package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A ridden horse on the floor. ServerboundMoveVehiclePacket#fromEntity reports the ground its own Entity#move left, and
 * ServerGamePacketListenerImpl#handleMoveVehicle applies it to the horse's fall.
 */
class JavaRiddenGroundClaimTest {
    private static final int HORSE = 100;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);

    /** The control: a standing horse reports the ground. */
    @Test
    void aStandingHorseReportsTheGround() throws Exception {
        try (var f = riding()) {
            for (int tick = 0; tick < 4; tick++) {
                assertTrue(ride(f, AT, true).getPacket().onGround(), "tick " + tick);
                assertEquals(0.0, claims(f), "tick " + tick);
            }
        }
    }

    @Test
    void aRepeatedAirborneHoverOverTheFloorStaysOnTheServersGround() throws Exception {
        try (var f = riding()) {
            Vec3 above = AT.add(0, 0.002, 0);
            for (int tick = 0; tick < 10; tick++) {
                double before = claims(f);
                PacketReceiveEvent<ServerboundMoveVehicle> move = ride(f, above, false);
                PredictionResult result =
                        f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertFalse(move.isCancelled(), "tick " + tick + " " + describe(result));
                assertTrue(move.getPacket().onGround(), "the server received the airborne claim of tick " + tick);
                assertEquals(1.0, claims(f) - before, 0.1, "the claim of tick " + tick + " " + describe(result));
            }
        }
    }

    /** A root that ends clear of the floor its move hit made another move, which VehicleOffset reports. */
    @Test
    void anAirborneClaimOfAFlaggedMoveRaisesOnlyItsOffsetAndReachesTheServerOnTheGround() throws Exception {
        try (var f = riding()) {
            PacketReceiveEvent<ServerboundMoveVehicle> move = ride(f, AT.add(0, 0.02, 0), false);
            assertEquals(1, f.player.checkManager.getListener(VehicleOffset.class).violations);
            assertEquals(0, f.player.checkManager.getNoFallPseudo().violations);
            assertTrue(move.getPacket().onGround(), "the server received the airborne claim");
        }
    }

    /** VehicleGround and GroundSpoof violations together: one claim raises one of them. */
    private static double claims(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations
                + f.player.checkManager.getListener(NoFallPseudo.class).violations;
    }

    private static PacketReceiveEvent<ServerboundMoveVehicle> ride(JavaTickFixture f, Vec3 to, boolean onGround) {
        var rot = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, onGround, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        var event = f.moveVehicle(to, f.player.xRot, f.player.yRot, onGround);
        f.tickEnd();
        return event;
    }

    private static JavaTickFixture riding() throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.place(AT.add(0, 1, 0), Vec3.ZERO);
        f.addEntity(HORSE, "minecraft:horse", AT);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 20; tick++) f.rideTick();
        f.equip(HORSE, EquipmentSlot.SADDLE, ItemUtil.modelItems().stack("minecraft:saddle", 1));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        // The horse's delta has decayed to nothing: its first ridden Entity#move collides with nothing.
        f.rideTick(AT, false);
        for (int tick = 0; tick < 4; tick++) f.rideTick(AT, true);
        f.player.checkManager.getCheck(VehicleGround.class).violations = 0;
        f.player.checkManager.getListener(NoFallPseudo.class).violations = 0;
        return f;
    }
}
