package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 1.21.11 {@code Entity#moveOrInterpolateTo} calls {@code setPos} for an entity whose {@code getInterpolation()} is
 * null, such as a falling block; only an {@code InterpolationHandler} carries local movement into its target.
 */
class PlacedEntityPositionTest {
    @Test
    void primedTntFallsBelowItsLastServerPositionAndBouncesAfterDrag() throws Exception {
        for (var version : List.of(
                ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_2, ClientVersion.V_26_3)) {
            try (var f = new JavaTickFixture()) {
                var player = f.player;
                JavaTickFixture.setField(CultPlayer.class, player, "resolvedClientVersion", version);
                double floor = JavaTickFixture.FLOOR_Y;
                player.compensatedEntities.addEntity(10, EntityTypeIds.TNT, new Vec3(.5, floor + 2, .5), 0, 0, 0);
                var tnt = player.compensatedEntities.getEntity(10);
                tnt.deltaMovement = new Vec3(.1, -.25, 0);
                if (version == ClientVersion.V_26_3) {
                    var path = EntityPositionPath.linear(new Vec3(.5, floor + .25, .5));
                    tnt.onPositionPath(path, true, null, null, player);
                } else {
                    tnt.onBundleTransaction(false, true, .5, floor + .25, .5, player);
                }
                assertEquals(floor + .25, minY(tnt), 1e-9);
                tick(player, tnt, 1);
                assertEquals(floor, minY(tnt), 1e-9);
                assertEquals(floor + .98F, tnt.getPossibleMovementCollisionBoxes().maxY, 1e-9);
                double drag = version == ClientVersion.V_1_21_11 || version == ClientVersion.V_26_1 ? .98 : (double) .98F;
                // In 26.3 Entity#move already restitutes to zero against stone on the client.
                double rebound = version == ClientVersion.V_26_3 ? 0 : (-.25 - .04) * drag * -.5;
                assertEquals(rebound, tnt.deltaMovement.y, 1e-12);
                assertEquals(.1 * drag * .7, tnt.deltaMovement.x, 1e-12);
                tick(player, tnt, 1);
                assertEquals(floor + Math.max(0, rebound - .04), minY(tnt), 1e-9);
            }
        }
    }

    @Test
    void fallingBlockFollowsEveryServerPosition() throws Exception {
        try (var f = new JavaTickFixture()) {
            CultPlayer player = f.player;
            JavaTickFixture.setField(CultPlayer.class, player, "resolvedClientVersion", ClientVersion.V_1_21_11);
            player.compensatedEntities.addEntity(10, EntityTypeIds.FALLING_BLOCK, new Vec3(0.5, 86, 0.5), 0, 0, 0);
            PacketEntity block = player.compensatedEntities.getEntity(10);
            // No gravity, so FallingBlockEntity#tick adds no local movement between server positions.
            block.hasGravity = false;

            block.onBundleTransaction(false, true, 0.5, 85.9599609375, 0.5, player);
            tick(player, block, 3);
            assertEquals(85.9599609375, minY(block), 1e-9);

            double[] moves = {-2.35693359375, -2.547607421875, -2.5478515625};
            double y = 85.9599609375;
            for (double move : moves) {
                y += move;
                block.onBundleFirstTransaction(false, true, 0.5, y, 0.5, player);
                block.onSecondTransaction();
                tick(player, block, 20);
                assertEquals(y, minY(block), 1e-9);
            }
        }
    }

    private static void tick(CultPlayer player, PacketEntity entity, int ticks) {
        for (int i = 0; i < ticks; i++) entity.onMovement(player, true);
    }

    private static double minY(PacketEntity entity) {
        SimpleCollisionBox box = entity.getPossibleMovementCollisionBoxes();
        return box.minY;
    }
}
