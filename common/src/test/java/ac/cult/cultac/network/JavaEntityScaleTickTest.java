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
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * LivingEntity#tick pushes from aiStep and ends with refreshDirtyAttributes, so an entity whose scale the client
 * handled pushes once more with the box it had, and its riders keep their seats until it ticks.
 */
class JavaEntityScaleTickTest {
    private static final int ENTITY = 100;
    private static final int RIDER = 101;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 10, 0.5);
    /** Shulker#setPos rounds the height of a shulker 1.6 above to one between a crouching and a standing head. */
    private static final Vec3 UNDER = START.add(0, 0.3, 0);
    private static final double FIRST_FALL = fall(0);
    private static final double SECOND_FALL = fall(FIRST_FALL);
    private static final double THIRD_FALL = fall(SECOND_FALL);
    private static final Vec3 CONTACT = START.add(0, FIRST_FALL, 0);
    private static final Vec3 SECOND = CONTACT.add(0, SECOND_FALL, 0);
    /** Out of the player's box at scale 1, inside it at scale 3. */
    private static final Vec3 BESIDE = START.add(0, -1, 1);
    /** Entity#push from 1 along Z. */
    private static final Vec3 PUSH = new Vec3(0, 0, -0.05F);

    @Test
    void aShrunkEntityPushesOnceMoreWithTheBoxItHad() throws Exception {
        try (var f = falling(3)) {
            scale(f, ENTITY, 1);
            assertExact(f.tick(CONTACT, false));
            assertExact(f.tick(SECOND.add(PUSH), false));
        }
    }

    @Test
    void aShrunkEntityPushesNoSecondTime() throws Exception {
        try (var f = falling(3)) {
            scale(f, ENTITY, 1);
            assertExact(f.tick(CONTACT, false));
            assertExact(f.tick(SECOND.add(PUSH), false));
            PredictionResult pushed = f.tick(SECOND.add(0, THIRD_FALL, 2.91 * PUSH.z), false);
            assertFalse(exact(pushed), describe(pushed));
        }
    }

    @Test
    void aGrownEntityPushesOnlyFromTheTickAfterItGrew() throws Exception {
        try (var f = falling(1)) {
            scale(f, ENTITY, 3);
            assertExact(f.tick(CONTACT, false));
            PredictionResult pushed = f.tick(SECOND.add(PUSH), false);
            assertFalse(exact(pushed), describe(pushed));
        }
        try (var f = falling(1)) {
            scale(f, ENTITY, 3);
            assertExact(f.tick(CONTACT, false));
            assertExact(f.tick(SECOND, false));
            assertExact(f.tick(SECOND.add(0, THIRD_FALL, PUSH.z), false));
        }
    }

    /** ClientPacketListener#handleRespawn in a retained level adds the new LocalPlayer after every entity. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aPoseMeetsTheNewSizeOnlyOfAnEntityTickingBeforeThePlayer(ProtocolVersion protocol, ClientVersion client)
            throws Exception {
        for (int type : new int[] {EntityTypeIds.SHULKER, EntityTypeIds.HAPPY_GHAST}) {
            for (boolean respawned : new boolean[] {false, true}) {
                for (boolean grows : new boolean[] {false, true}) {
                    try (var f = new JavaTickFixture(protocol, client)) {
                        f.place(UNDER, Vec3.ZERO);
                        f.input(NONE);
                        var entities = f.player.compensatedEntities;
                        // HappyGhast#sanitizeScale caps the scale at 1.
                        double small = type == EntityTypeIds.SHULKER ? 1 : .5;
                        double beside = type == EntityTypeIds.SHULKER ? 1 : 1.9;
                        entities.addEntity(ENTITY, type, UNDER.add(0, 1.6, beside), 0, 0, 0);
                        PacketEntity entity = entities.getEntity(ENTITY);
                        if (entity instanceof PacketEntityHappyGhast ghast) ghast.staysStill = true;
                        scale(f, ENTITY, grows ? small : 2 * small);
                        entity.refreshDimensions(f.player);
                        if (respawned) entities.appendSelfToClientTickOrder();
                        assertEquals(grows, standingFits(f));
                        scale(f, ENTITY, grows ? 2 * small : small);
                        assertEquals(grows != respawned, standingFits(f), type + " " + respawned + " " + grows);
                        assertTrue(f.player.canPlayerFitWithinBlocksAndEntitiesWhen(
                                Pose.CROUCHING, UNDER.x, UNDER.y, UNDER.z));
                    }
                }
            }
        }
    }

    /** The player starts inside the old box, which HappyGhast#canBeCollidedWith refuses, and above the new top. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aFallOntoAHappyGhastThatShrankBeforeThePlayerTickedEndsThere(ProtocolVersion protocol, ClientVersion client)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, client)) {
            f.place(START, Vec3.ZERO);
            f.input(NONE);
            var entities = f.player.compensatedEntities;
            Vec3 landing = START.add(0, -0.04, 0);
            entities.addEntity(ENTITY, EntityTypeIds.HAPPY_GHAST, landing.add(0, -2, 0), 0, 0, 0);
            entities.appendSelfToClientTickOrder();
            assertExact(f.tick(START, false));
            scale(f, ENTITY, .5);
            assertExact(f.tick(landing, true));
        }
    }

    /** A player on the old top is below the new one, which HappyGhast#canBeCollidedWith refuses, and falls inside. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aPlayerOnAHappyGhastThatGrewFallsOnceTheGhastHasTicked(ProtocolVersion protocol, ClientVersion client)
            throws Exception {
        for (boolean respawned : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(protocol, client)) {
                f.place(START, new Vec3(0, FIRST_FALL, 0));
                f.input(NONE);
                var entities = f.player.compensatedEntities;
                entities.addEntity(ENTITY, EntityTypeIds.HAPPY_GHAST, START.add(0, -2, 0), 0, 0, 0);
                scale(f, ENTITY, .5);
                entities.getEntity(ENTITY).refreshDimensions(f.player);
                if (respawned) entities.appendSelfToClientTickOrder();
                assertExact(f.tick(START, true));
                assertExact(f.tick(START, true));
                scale(f, ENTITY, 1);
                if (!respawned) assertExact(f.tick(START, true));
                assertExact(f.tick(CONTACT, false));
                assertExact(f.tick(SECOND, false));
            }
        }
    }

    private static boolean standingFits(JavaTickFixture f) {
        f.player.compensatedEntities.beginMovementPositionReads();
        try {
            return f.player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.STANDING, UNDER.x, UNDER.y, UNDER.z);
        } finally {
            f.player.compensatedEntities.endMovementPositionReads();
        }
    }

    @Test
    void aRiderKeepsItsSeatUntilItsVehicleTicks() throws Exception {
        try (var f = falling(1)) {
            var entities = f.player.compensatedEntities;
            entities.addEntity(RIDER, EntityTypeIds.ZOMBIE, BESIDE, 0, 0, 0);
            f.setPassengers(ENTITY, List.of(RIDER));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertExact(f.tick(CONTACT, false));
            PacketEntity rider = entities.getEntity(RIDER);
            double seat = entities.currentMovementBox(rider).minY;
            scale(f, ENTITY, 3);
            assertEquals(seat, entities.currentMovementBox(rider).minY);
            f.tick(SECOND, false);
            assertTrue(entities.currentMovementBox(rider).minY > seat + 1);
        }
    }

    /** A free fall about to start beside an entity whose last tick sized it at this scale. */
    private static JavaTickFixture falling(double scale) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.place(START, Vec3.ZERO);
        f.input(NONE);
        f.player.compensatedEntities.addEntity(ENTITY, EntityTypeIds.ZOMBIE, BESIDE, 0, 0, 0);
        scale(f, ENTITY, scale);
        assertExact(f.tick(START, false));
        return f;
    }

    /** LivingEntity#travel: gravity, then the 0.98F air drag. */
    private static double fall(double velocity) {
        return (velocity - 0.08) * 0.98F;
    }

    /** The entity's minecraft:scale update_attributes, answered through its ping. */
    private static void scale(JavaTickFixture f, int id, double scale) {
        var packet = new ClientboundUpdateAttributes(
                id, List.of(new AttributeSnapshot("minecraft:scale", scale, List.of())));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, packet, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
