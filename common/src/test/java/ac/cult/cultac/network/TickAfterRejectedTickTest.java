package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityFirework;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPolarBear;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRavager;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a movement reads of the entities in the client tick after one whose end the timer rejected. The client ran
 * ClientLevel#tickEntities in both, so every read matches that of a client whose tick end was accepted.
 */
class TickAfterRejectedTickTest {
    private static final int ENTITY = 100;
    private static final int RIDER = 101;
    private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final Vec3 NEAR = AT.add(3, 0, 0);
    private static final int REJECTED = 1;

    private enum Scene {
        BOAT("oak_boat", null),
        PIG("pig", null),
        SHULKER_OPENS("shulker", null),
        SCALED_ZOMBIE("zombie", null),
        POLAR_BEAR_STANDS("polar_bear", null),
        FIREWORK_BELOW_THE_WORLD("firework_rocket", null),
        ZOMBIE_IN_MINECART("minecart", "zombie"),
        ZOMBIE_WITH_ITS_OWN_PATH("minecart", "zombie"),
        SHULKER_BESIDE_THE_PLAYER("minecart", "shulker");

        private final String type;
        private final String rider;

        Scene(String type, String rider) {
            this.type = type;
            this.rider = rider;
        }
    }

    @ParameterizedTest
    @EnumSource(Scene.class)
    void theTickAfterReadsWhatAnAcceptedOneReads(Scene scene) throws Exception {
        for (var version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)) {
            var reads = new ArrayList<String>();
            try (var accepted = scene(version, scene);
                    var rejected = scene(version, scene)) {
                for (int tick = 0; tick < 5; tick++) {
                    String when = version + ", tick " + tick;
                    reads.add(movementRead(accepted));
                    assertEquals(reads.getLast(), movementRead(rejected), when);
                    if (accepted.player.inVehicle()) {
                        RejectedRideTickTest.rot(accepted);
                        RejectedRideTickTest.rot(rejected);
                    }
                    accepted.tickEnd();
                    if (tick == REJECTED) RejectedRideTickTest.rejectedTickEnd(rejected);
                    else rejected.tickEnd();
                    assertEquals(read(accepted), read(rejected), when + ", at its end");
                    if (tick == REJECTED - 1) {
                        start(scene, accepted);
                        start(scene, rejected);
                    }
                }
            }
            assertTrue(reads.stream().distinct().count() > 1, version + ": nothing changed");
        }
    }

    /** Ravager#aiStep roars once, in the tick its countdown reaches 10. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRavagerRoarsOnceInARejectedTick(boolean rejects) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_4)) {
            f.player.packetStateData.playerLoadedIntoLevel = true;
            f.place(AT, Vec3.ZERO);
            f.addEntity(ENTITY, "minecraft:ravager", NEAR);
            pong(f);
            for (int tick = 0; tick < 25; tick++) f.tickEnd();
            var ravager = (PacketEntityRavager) entity(f, ENTITY);
            JavaTickFixture.setField(PacketEntityRavager.class, ravager, "roarTicks", 11);
            assertTrue(ravager.roarsThisTick(f.player));
            if (rejects) RejectedRideTickTest.rejectedTickEnd(f);
            else f.tickEnd();
            assertFalse(ravager.roarsThisTick(f.player), "before its next step");
            ravager.onMovement(f.player);
            assertFalse(ravager.roarsThisTick(f.player), "after its next step");
        }
    }

    /** Entity#rideTick seats a rider that mounted from the ground at the end of its first tick on the vehicle. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRejectedTickIsTheFirstOneOfARide(boolean rejects) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            f.player.packetStateData.playerLoadedIntoLevel = true;
            f.place(AT, Vec3.ZERO);
            f.addEntity(ENTITY, "minecraft:minecart", NEAR);
            f.addEntity(RIDER, "minecraft:zombie", AT.add(1, 0, 0));
            pong(f);
            for (int tick = 0; tick < 25; tick++) f.tickEnd();
            f.setPassengers(ENTITY, List.of(RIDER));
            pong(f);
            assertTrue(entity(f, RIDER).ridesFirstTickFromItsMount(f.player.packetStateData.acceptedClientTick));
            if (rejects) RejectedRideTickTest.rejectedTickEnd(f);
            else f.tickEnd();
            assertFalse(entity(f, RIDER).ridesFirstTickFromItsMount(f.player.packetStateData.acceptedClientTick));
        }
    }

    /** What the tick that will be rejected steps, for the scenes one tick runs out in. */
    private static void start(Scene scene, JavaTickFixture f) {
        switch (scene) {
            case SCALED_ZOMBIE -> entity(f, ENTITY).onScaleAttribute(2, f.player.lastTransactionReceived.get());
            case FIREWORK_BELOW_THE_WORLD ->
                teleport(f, ENTITY, new Vec3(NEAR.x, f.player.compensatedWorld.getMinY() - 70, NEAR.z));
            default -> {}
        }
    }

    private static JavaTickFixture scene(ClientVersion version, Scene scene) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(AT, Vec3.ZERO);
        f.addEntity(ENTITY, "minecraft:" + scene.type, NEAR);
        if (scene.rider != null) f.addEntity(RIDER, "minecraft:" + scene.rider, NEAR);
        pong(f);
        if (scene == Scene.SHULKER_BESIDE_THE_PLAYER) f.setPassengers(ENTITY, List.of(f.player.entityID, RIDER));
        if (scene == Scene.ZOMBIE_IN_MINECART) f.setPassengers(ENTITY, List.of(RIDER));
        pong(f);
        for (int tick = 0; tick < 25; tick++) {
            if (f.player.inVehicle()) RejectedRideTickTest.rot(f);
            f.tickEnd();
        }
        switch (scene) {
            case POLAR_BEAR_STANDS -> {
                ((PacketEntityPolarBear) entity(f, ENTITY)).onStanding(true, f.player.lastTransactionReceived.get());
                pong(f);
            }
            case SHULKER_OPENS -> ((PacketEntityShulker) entity(f, ENTITY)).onShapeData(null, (byte) 100);
            case SHULKER_BESIDE_THE_PLAYER -> ((PacketEntityShulker) entity(f, RIDER)).onShapeData(null, (byte) 100);
            case ZOMBIE_WITH_ITS_OWN_PATH -> {
                teleport(f, RIDER, NEAR.add(0, 0, 1.2));
                f.setPassengers(ENTITY, List.of(RIDER));
                pong(f);
            }
            case BOAT, PIG, ZOMBIE_IN_MINECART -> teleport(f, ENTITY, NEAR.add(0.4, 0, 0.8));
            default -> {}
        }
        return f;
    }

    private static PacketEntity entity(JavaTickFixture f, int id) {
        return f.player.compensatedEntities.getEntity(id);
    }

    private static void pong(JavaTickFixture f) {
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    private static String movementRead(JavaTickFixture f) {
        var entities = f.player.compensatedEntities;
        entities.beginMovementPositionReads();
        try {
            return read(f);
        } finally {
            entities.endMovementPositionReads();
        }
    }

    private static String read(JavaTickFixture f) {
        var read = new StringBuilder();
        for (int id : new int[] {ENTITY, RIDER}) {
            PacketEntity entity = entity(f, id);
            if (entity == null) continue;
            for (var box : entity.getPossibleMovementCollisionBoxCandidates()) {
                if (entity instanceof PacketEntityPolarBear bear) box = bear.toPushBox(f.player, box.copy());
                append(read, box);
            }
            if (entity.hasRiderInterpolation())
                for (var box : entity.interpolatedRiderPushBoxes(f.player)) append(read.append(" path"), box);
            read.append(" scale before ").append(entity.scaleBeforeTickRefresh(f.player));
            if (entity.isBoat()) read.append(" status ").append(entity.boatStatusThisTick(f.player));
            if (entity instanceof PacketEntityFirework rocket)
                read.append(" in level ").append(rocket.inClientLevel(f.player));
        }
        return read.toString();
    }

    private static void append(StringBuilder read, SimpleCollisionBox box) {
        read.append(String.format(" [%.5f %.5f to %.5f %.5f]", box.minX, box.minZ, box.maxX, box.maxY));
    }

    private static void teleport(JavaTickFixture f, int id, Vec3 to) {
        var packet = new ClientboundTeleportEntity(id, new Vec3d(to.x, to.y, to.z), Vec3d.ZERO, 0, 0, Set.of(), true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        pong(f);
    }
}
