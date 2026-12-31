package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * CompensatedEntities#forEachTrackedEntity matches an unconditional entityMap.values() traversal across empty maps,
 * entity ID 0, remote riders, own-tree and server-vehicle riders, self-passengers, dismount, removal, and direct map
 * insertions on both Java and Bedrock.
 */
class CompensatedEntitiesForEachTrackedParityTest {

    @ParameterizedTest
    @EnumSource(MovementPlatform.class)
    void emptyAndNullKeyMapMatchesValuesOrder(MovementPlatform platform) {
        CultPlayer player = createPlayer(platform);
        try {
            CompensatedEntities entities = player.compensatedEntities;
            List<PacketEntity> emptyActual = new ArrayList<>();
            entities.forEachTrackedEntity(emptyActual::add);
            assertTrue(emptyActual.isEmpty());

            // Entity ID 0 exercises fastutil's null-key slot alongside positive and negative IDs.
            entities.addEntity(0, EntityTypeIds.ZOMBIE, new Vec3(0, 64, 0), 0, 0, 0);
            entities.addEntity(17, EntityTypeIds.COW, new Vec3(2, 64, 0), 0, 0, 0);
            entities.addEntity(-5, EntityTypeIds.PIG, new Vec3(-2, 64, 0), 0, 0, 0);
            entities.addEntity(42, EntityTypeIds.OAK_BOAT, new Vec3(4, 64, 0), 0, 0, 0);

            assertMatchesReference(player);
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(MovementPlatform.class)
    void ridersOwnTreeServerVehicleDismountAndRemovalMatchReference(MovementPlatform platform) {
        CultPlayer player = createPlayer(platform);
        try {
            CompensatedEntities entities = player.compensatedEntities;
            entities.addEntity(0, EntityTypeIds.ZOMBIE, new Vec3(0, 64, 0), 0, 0, 0);
            entities.addEntity(10, EntityTypeIds.OAK_BOAT, new Vec3(2, 64, 0), 0, 0, 0);
            entities.addEntity(11, EntityTypeIds.ZOMBIE, new Vec3(2, 64, 0), 0, 0, 0);
            entities.addEntity(12, EntityTypeIds.SHULKER, new Vec3(2, 64, 0), 0, 0, 0);
            entities.addEntity(20, EntityTypeIds.HORSE, new Vec3(5, 64, 0), 0, 0, 0);
            entities.addEntity(21, EntityTypeIds.ZOMBIE, new Vec3(5, 64, 0), 0, 0, 0);
            entities.addEntity(30, EntityTypeIds.OAK_BOAT, new Vec3(8, 64, 0), 0, 0, 0);
            entities.addEntity(31, EntityTypeIds.ZOMBIE, new Vec3(8, 64, 0), 0, 0, 0);
            entities.addEntity(40, EntityTypeIds.PIG, new Vec3(10, 64, 0), 0, 0, 0);

            // Remote riders outside any self or server tree.
            entities.getEntity(11).mount(entities.getEntity(10));
            entities.getEntity(12).mount(entities.getEntity(10));
            // Entity 0 mounted directly on the local player (not in entityMap).
            entities.getEntity(0).mount(entities.getSelf());
            // Rider on entity 20 (will become self's tree) and entity 30 (will become server vehicle tree).
            entities.getEntity(21).mount(entities.getEntity(20));
            entities.getEntity(31).mount(entities.getEntity(30));

            assertMatchesReference(player);

            // Local player mounts vehicle 20: co-rider 21 joins the own tree and is no longer an untracked rider.
            entities.getSelf().mount(entities.getEntity(20));
            assertMatchesReference(player);

            // Server vehicle points to 30 while client still rides 20: rider 31 joins the server tree.
            entities.vehicles.serverPlayerVehicle = 30;
            assertMatchesReference(player);

            // Direct entityMap insertion with an already-mounted rider must never drift.
            PacketEntity directRider = new PacketEntity(player, 99, EntityTypeIds.ZOMBIE, 12, 64, 0);
            directRider.mount(entities.getEntity(40));
            entities.entityMap.put(99, directRider);
            assertMatchesReference(player);

            // Dismount remote rider 11 and self from 20.
            entities.getEntity(11).eject();
            entities.getSelf().eject();
            assertMatchesReference(player);

            // Clear server vehicle and remove boat 10 (which ejects shulker 12).
            entities.vehicles.clearServerVehicle();
            entities.removeEntity(10);
            assertMatchesReference(player);

            // Remove remaining riders so zero riders remain.
            entities.getEntity(0).eject();
            entities.getEntity(21).eject();
            entities.getEntity(31).eject();
            entities.entityMap.remove(99);
            assertMatchesReference(player);
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(MovementPlatform.class)
    void untrackedRidersAreSkippedWhileVehicleIsVisited(MovementPlatform platform) {
        CultPlayer player = createPlayer(platform);
        try {
            CompensatedEntities entities = player.compensatedEntities;
            entities.addEntity(100, EntityTypeIds.OAK_BOAT, new Vec3(0, 64, 0), 0, 0, 0);
            entities.addEntity(101, EntityTypeIds.CHICKEN, new Vec3(0, 64, 0), 0, 0, 0);
            entities.addEntity(102, EntityTypeIds.ZOMBIE, new Vec3(0, 64, 0), 0, 0, 0);
            PacketEntity boat = entities.getEntity(100);
            PacketEntity chicken = entities.getEntity(101);
            PacketEntity zombie = entities.getEntity(102);
            chicken.mount(boat);
            zombie.mount(boat);

            List<PacketEntity> visited = new ArrayList<>();
            entities.forEachTrackedEntity(visited::add);

            assertTrue(visited.contains(boat));
            assertFalse(visited.contains(chicken));
            assertFalse(visited.contains(zombie));
        } finally {
            close(player);
        }
    }

    /** Entity#collide stops a Java player on a shulker wherever it is seated, so its position stays simulated. */
    @ParameterizedTest
    @EnumSource(MovementPlatform.class)
    void aShulkerSeatedOnARootIsVisitedForJava(MovementPlatform platform) {
        CultPlayer player = createPlayer(platform);
        try {
            CompensatedEntities entities = player.compensatedEntities;
            entities.addEntity(100, EntityTypeIds.OAK_BOAT, new Vec3(0, 64, 0), 0, 0, 0);
            entities.addEntity(101, EntityTypeIds.SHULKER, new Vec3(0, 64, 0), 0, 0, 0);
            entities.addEntity(102, EntityTypeIds.SHULKER, new Vec3(0, 64, 0), 0, 0, 0);
            PacketEntity seated = entities.getEntity(101);
            PacketEntity stacked = entities.getEntity(102);
            seated.mount(entities.getEntity(100));
            stacked.mount(seated);

            List<PacketEntity> visited = new ArrayList<>();
            entities.forEachTrackedEntity(visited::add);

            assertEquals(platform == MovementPlatform.JAVA, visited.contains(seated));
            assertFalse(visited.contains(stacked));
        } finally {
            close(player);
        }
    }

    private static void assertMatchesReference(CultPlayer player) {
        CompensatedEntities entities = player.compensatedEntities;
        PacketEntity selfRoot = entities.selfRidingRoot();
        PacketEntity serverRoot = entities.serverVehicleRoot();

        List<PacketEntity> expected = new ArrayList<>();
        for (PacketEntity entity : entities.entityMap.values()) {
            if (!entities.isUntrackedRider(entity, selfRoot, serverRoot)) expected.add(entity);
        }

        List<PacketEntity> actual = new ArrayList<>();
        entities.forEachTrackedEntity(actual::add);

        assertEquals(expected, actual);
    }

    private static CultPlayer createPlayer(MovementPlatform platform) {
        OfflineCultTestBootstrap.installConfig();
        UUID uuid = UUID.randomUUID();
        User user = TestUsers.create(
                new User.Profile(uuid, ".Tracked_Parity"),
                new EmbeddedChannel(),
                OfflineCultTestBootstrap.platformConnection());
        CultPlayer player = platform == MovementPlatform.BEDROCK
                ? new CultPlayer(user, MovementPlatform.BEDROCK, new BedrockPlayerState(uuid))
                : new CultPlayer(user);
        user.bind(Mockito.mock(PlatformPlayer.class));
        player.entityID = 7;
        try {
            Field resolved = CultPlayer.class.getDeclaredField("resolvedClientVersion");
            resolved.setAccessible(true);
            resolved.set(player, ClientVersion.V_1_21_11);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return player;
    }

    private static void close(CultPlayer player) {
        Object channel = player.user.getChannel();
        player.onRemove();
        if (channel instanceof EmbeddedChannel embedded) {
            embedded.runPendingTasks();
            embedded.finishAndReleaseAll();
        }
    }
}
