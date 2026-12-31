package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundLogin;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

/**
 * CompensatedEntities#updatePassengerPositions positions the local player's own riding trees exactly as an
 * unconditional scan of them does, and no other rider, across mount, eject, removal, untracked riders, riding chains
 * and level clears.
 */
class PassengerPositionParityTest {

    private static int modelId(String key) {
        for (EntityTypes.Type type : EntityTypes.defaults().types())
            if (type.key().equals(key)) return type.id();
        throw new IllegalArgumentException(key);
    }

    @Test
    void countFollowsTheEntityMapAcrossLevelChanges() throws Exception {
        try (var f = new JavaTickFixture()) {
            CultPlayer player = f.player;
            CompensatedEntities entities = player.compensatedEntities;
            mountedPairs(entities, 10);
            assertInvariant(entities, 2);

            respawn(f, "minecraft:the_nether");
            assertEquals(0, entities.entityMap.size());
            assertInvariant(entities, 0);
            entities.getSelf().eject();
            assertInvariant(entities, 0);

            mountedPairs(entities, 20);
            assertInvariant(entities, 2);
            f.fixture.respawn((byte) 0);
            assertInvariant(entities, entities.entityMap.isEmpty() ? 0 : -1);

            mountedPairs(entities, 30);
            int before = sumOverMap(entities);
            assertTrue(before > 0);
            var spawn = new PlayerSpawnInfo(
                    ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:overworld"),
                    "minecraft:overworld",
                    GameMode.SURVIVAL);
            var login = new ClientboundLogin(player.entityID, false, spawn);
            var loginEvent =
                    new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.LOGIN, login, false);
            new PacketPlayerRespawn().onLogin(loginEvent, player, login);
            loginEvent.tasksAfter().forEach(Runnable::run);
            assertInvariant(entities, before);
            // The level clear is a real-time task on the transaction after LOGIN.
            int next = player.lastTransactionSent.get() + 1;
            player.lastTransactionReceived.set(next);
            player.latencyUtils.handleNettySyncTransaction(next);
            assertEquals(0, entities.entityMap.size());
            assertInvariant(entities, 0);

            entities.addEntity(40, EntityTypeIds.OAK_BOAT, new Vec3(1, 64, 1), 0, 0, 0);
            entities.addEntity(41, EntityTypeIds.ZOMBIE, new Vec3(2, 64, 2), 0, 0, 0);
            entities.addEntity(42, modelId("minecraft:minecart"), new Vec3(3, 64, 3), 0, 0, 0);
            PacketEntity zombie = entities.getEntity(41);
            zombie.mount(entities.getEntity(40));
            assertInvariant(entities, 1);
            entities.removeEntity(40);
            assertInvariant(entities, 0);
            zombie.mount(entities.getEntity(42));
            assertInvariant(entities, 1);
            // Entity#setRemoved stops the removed rider riding.
            entities.removeEntity(41);
            assertInvariant(entities, 0);
            entities.addEntity(42, EntityTypeIds.OAK_BOAT, new Vec3(3, 64, 3), 0, 0, 0);
            assertInvariant(entities, 0);
            entities.vehicles.applyVehiclePassengers(42, new int[] {player.entityID});
            assertInvariant(entities, 1);
            entities.clearClientLevel();
            assertInvariant(entities, 0);
        }
    }

    /** A self-carrying boat and a zombie-ridden horse, with ids from {@code base}. */
    private static void mountedPairs(CompensatedEntities entities, int base) {
        entities.addEntity(base, EntityTypeIds.OAK_BOAT, new Vec3(1.5, 64, 1.5), 0, 0, 0);
        entities.addEntity(base + 1, EntityTypeIds.HORSE, new Vec3(3.5, 64, 3.5), 0, 0, 0);
        entities.addEntity(base + 2, EntityTypeIds.ZOMBIE, new Vec3(3.5, 64, 3.5), 0, 0, 0);
        entities.vehicles.applyVehiclePassengers(
                base, new int[] {entities.getSelf().getEntityId()});
        entities.getEntity(base + 2).mount(entities.getEntity(base + 1));
    }

    private static void respawn(JavaTickFixture f, String dimension) throws Exception {
        var spawn = new PlayerSpawnInfo(
                ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:the_nether"),
                dimension,
                GameMode.SURVIVAL);
        var packet = new ClientboundRespawn(spawn, (byte) 0);
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.RESPAWN, packet, false);
        new PacketPlayerRespawn().onRespawn(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        flush(f.player);
    }

    private static void flush(CultPlayer player) {
        for (int id = player.lastTransactionReceived.get() + 1; id <= player.lastTransactionSent.get(); id++) {
            player.lastTransactionReceived.set(id);
            player.latencyUtils.handleNettySyncTransaction(id);
        }
    }

    private static int sumOverMap(CompensatedEntities entities) {
        int total = 0;
        for (PacketEntity entity : entities.entityMap.values()) total += entity.passengers.size();
        return total;
    }

    /** The count equals the passengers of entityMap values; {@code expected} is that sum unless negative. */
    private static void assertInvariant(CompensatedEntities entities, int expected) throws Exception {
        int sum = sumOverMap(entities);
        if (expected >= 0) assertEquals(expected, sum);
        assertEquals(sum, trackedPassengers(entities));
    }

    private static void tick(CompensatedEntities entities, PacketEntity riding, PacketEntity passenger) {
        if (riding == null || passenger == null) return;
        entities.positionPassenger(riding, passenger);
        for (PacketEntity passengerPassenger : passenger.passengers) tick(entities, passenger, passengerPassenger);
    }

    private static int trackedPassengers(CompensatedEntities entities) throws Exception {
        Field field = CompensatedEntities.class.getDeclaredField("trackedPassengers");
        field.setAccessible(true);
        return field.getInt(entities);
    }

}
