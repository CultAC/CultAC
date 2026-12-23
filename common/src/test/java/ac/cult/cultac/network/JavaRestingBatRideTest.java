package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A 26.4 client riding a bat that rests as the server starts to lower it. Bat#tick hangs a resting bat from the block
 * above its feet's cell after each interpolation step, and InterpolationHandler#interpolate carries that move into the
 * steps it still owes, except for a target that arrived since. The rider leaves from the seat the last step gave it.
 * The heights are a real client's.
 */
class JavaRestingBatRideTest {
    private static final int BAT = 100;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final double BAT_HEIGHT = 0.9F;
    private static final double BAT_Y = 72.10009765625;
    /** A block down over 3 ticks, then 2596/4096 over 1 tick. */
    private static final double FIRST_TARGET = BAT_Y - 1.0;

    private static final double SECOND_TARGET = FIRST_TARGET - 2596.0 / 4096.0;
    /** Entity#positionRider: the bat's passenger attachment is its height, the player's vehicle attachment 0.6. */
    private static final double SEAT = 70.84449868632672;
    /** LivingEntity#travelInAir: one tick of gravity from the zero delta Entity#rideTick left, then 0.98 drag. */
    private static final double FALL = -0.08 * 0.98F;

    @Test
    void theRiderLeavesFromWhereTheRestingBatHung() throws Exception {
        PredictionResult free = leave(true, SEAT);
        assertTrue(exact(free), describe(free));
    }

    /** An awake bat follows its steps alone, so the same place is two thirds of a block below its rider. */
    @Test
    void theSamePlaceBelowAnAwakeBatStillFlags() throws Exception {
        assertRejected(leave(false, SEAT), "VerticalOffset");
    }

    @Test
    void aPlaceBelowTheRestingBatsSeatStillFlags() throws Exception {
        assertRejected(leave(true, SEAT - 0.1), "VerticalOffset");
    }

    private static PredictionResult leave(boolean resting, double seat) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4);
                var ignored = JavaTickFixture.observeOnly()) {
            f.input(NONE);
            f.place(new Vec3(0.5, BAT_Y + BAT_HEIGHT - 0.6F, 0.5), Vec3.ZERO);
            f.addEntity(BAT, "minecraft:bat", new Vec3(0.5, BAT_Y - 0.0625, 0.5));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.setPassengers(BAT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            move(f, BAT_Y, 3);
            for (int tick = 0; tick < 4; tick++) f.rideTick();
            rest(f, resting);
            for (int tick = 0; tick < 2; tick++) f.rideTick();

            move(f, FIRST_TARGET, 3);
            f.rideTick();
            f.rideTick();
            move(f, SECOND_TARGET, 1);
            rest(f, false);
            f.rideTick();

            f.setPassengers(BAT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            return f.tick(new Vec3(0.5, seat + FALL, 0.5), false);
        }
    }

    private static void rest(JavaTickFixture f, boolean resting) {
        f.player.compensatedEntities.updateEntityMetadata(
                BAT, List.of(new EntityMetadata.Entry(16, (byte) (resting ? 1 : 0), ByteBuffer.allocate(0))));
    }

    /** An entity_position_sync whose path has one step of {@code ticks} to {@code y}, answered by the client. */
    private static void move(JavaTickFixture f, double y, int ticks) {
        var path = new PositionPath.Stepped(List.of(new PositionPath.Step(new Vec3d(0.5, y, 0.5), ticks)));
        var sync = new ClientboundEntityPositionSync(BAT, path, 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
