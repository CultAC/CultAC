package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * LivingEntity#tick ends with refreshDirtyAttributes, which resizes the local player to a scale handled before the
 * tick; an entity ticking after the player pushes that resized box, and the push lands in the next travel.
 */
class JavaSelfScalePushTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 10, 0.5);
    private static final double FIRST_FALL = fall(0);
    private static final double SECOND_FALL = fall(FIRST_FALL);
    private static final Vec3 CONTACT = START.add(0, FIRST_FALL, 0);
    /** Above the reach of the player's box at scale 1, inside it at scale 2. */
    private static final Vec3 ABOVE = new Vec3(0.5, START.y + 2.6, 1.0);
    /** Above the reach of the player's box at scale 2. */
    private static final Vec3 HIGH_ABOVE = new Vec3(0.5, START.y + 4.0, 1.0);
    /** Entity#push from 0.5 along Z. */
    private static final double PUSH = -0.05 * 0.5 / Math.sqrt(0.5);

    @Test
    void aGrowthHandledBeforeATickLetsAnEntityTickingAfterThePlayerPushTheGrownBox() throws Exception {
        try (var f = falling(1.0F)) {
            zombie(f, ABOVE);
            scale(f, 2.0F);

            PredictionResult grown = f.tick(CONTACT, false);
            assertExact(grown);
            assertEquals(0, grown.getSimulationContext().getWorldData().getNumPushing());
            assertEquals(1, grown.getSimulationContext().getWorldData().getNumCollidingTickingAfterPlayer());
            assertExact(f.tick(CONTACT.add(0, SECOND_FALL, PUSH), false));
        }
    }

    @Test
    void withoutTheGrowthTheEntityDoesNotPush() throws Exception {
        try (var f = falling(1.0F)) {
            zombie(f, ABOVE);

            assertExact(f.tick(CONTACT, false));
            PredictionResult pushed = f.tick(CONTACT.add(0, SECOND_FALL, PUSH), false);
            assertFalse(exact(pushed), describe(pushed));
        }
    }

    @Test
    void aGrownBoxDoesNotReachAnEntityAboveIt() throws Exception {
        try (var f = falling(1.0F)) {
            zombie(f, HIGH_ABOVE);
            scale(f, 2.0F);

            assertExact(f.tick(CONTACT, false));
            PredictionResult pushed = f.tick(CONTACT.add(0, SECOND_FALL, PUSH), false);
            assertFalse(exact(pushed), describe(pushed));
        }
    }

    @Test
    void aShrinkHandledBeforeATickDropsThePushOnTheShrunkBox() throws Exception {
        try (var f = falling(2.0F)) {
            zombie(f, ABOVE);
            scale(f, 1.0F);

            assertExact(f.tick(CONTACT, false));
            PredictionResult pushed = f.tick(CONTACT.add(0, SECOND_FALL, PUSH), false);
            assertFalse(exact(pushed), describe(pushed));
        }
    }

    @Test
    void aShrunkPlayerFallsFreelyPastTheEntity() throws Exception {
        try (var f = falling(2.0F)) {
            zombie(f, ABOVE);
            scale(f, 1.0F);

            assertExact(f.tick(CONTACT, false));
            assertExact(f.tick(CONTACT.add(0, SECOND_FALL, 0), false));
        }
    }

    private static JavaTickFixture falling(float scale) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.place(START, Vec3.ZERO);
        f.input(NONE);
        if (scale != 1.0F) scale(f, scale);
        assertExact(f.tick(START, false));
        return f;
    }

    /** LivingEntity#travel: gravity, then the 0.98F air drag. */
    private static double fall(double velocity) {
        return (velocity - 0.08) * 0.98F;
    }

    private static void zombie(JavaTickFixture f, Vec3 position) {
        f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, position, 0, 0, 0);
    }

    /** The player's own minecraft:scale update_attributes, answered through its ping. */
    private static void scale(JavaTickFixture f, float scale) {
        var packet = new ClientboundUpdateAttributes(
                f.player.entityID, List.of(new AttributeSnapshot("minecraft:scale", scale, List.of())));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, packet, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertEquals(scale, f.player.getScale());
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
