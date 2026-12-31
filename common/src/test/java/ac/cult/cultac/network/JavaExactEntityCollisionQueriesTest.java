package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** CollisionGetter#noCollision and Player#updatePlayerPose leave out the local player's own riding tree. */
class JavaExactEntityCollisionQueriesTest {
    private static final Vec3 START = new Vec3(2.5, FLOOR_Y + 2, 0.5);

    /**
     * Entity#canCollideWith refuses Entity#isPassengerOfSameVehicle, which compares Entity#getRootVehicle: a boat
     * carrying a pig that carries a strider the local player rides is the player's own root, however many vehicles lie
     * between them.
     */
    @ParameterizedTest
    @CsvSource({"V_1_21_4, false", "V_1_21_4, true", "V_26_3, false", "V_26_3, true"})
    void aBoatAtTheRootOfTheLocalPlayersRidingTreeBlocksNeitherItsPoseNorItsMove(ClientVersion version, boolean riding)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.place(START, Vec3.ZERO);
            var entities = f.player.compensatedEntities;
            // The boat's box crosses the standing box at head height.
            entities.addEntity(100, EntityTypeIds.OAK_BOAT, START.add(0, 1.6, 0), 0, 0, 0);
            if (riding) rideThroughPigAndStrider(f);
            f.place(START, Vec3.ZERO);
            assertEquals(
                    riding, f.player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.STANDING, START.x, START.y, START.z));
            assertEquals(
                    riding, f.player.mayPlayerFitWithinBlocksAndEntitiesWhen(Pose.STANDING, START.x, START.y, START.z));
            assertEquals(riding ? 0 : 1, f.player.entityCollisionBoxes().size());
        }
    }

    /** Boat 100 carries a pig, the pig a strider, and the strider the local player. */
    private static void rideThroughPigAndStrider(JavaTickFixture f) {
        var entities = f.player.compensatedEntities;
        entities.addEntity(101, EntityTypeIds.PIG, START.add(3, 0, 0), 0, 0, 0);
        entities.addEntity(102, EntityTypeIds.STRIDER, START.add(3, 0, 0), 0, 0, 0);
        f.setPassengers(100, List.of(101));
        f.setPassengers(101, List.of(102));
        f.setPassengers(102, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(entities.getSelf().inVehicle());
        assertSame(entities.getEntity(100), entities.rootOfSelf());
    }
}
