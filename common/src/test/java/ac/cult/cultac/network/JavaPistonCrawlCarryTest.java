package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class JavaPistonCrawlCarryTest {
    private static final ServerboundPlayerInput LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, false, false);
    private static final float YAW = -35.0F;
    private static final float GROUND_DRAG = 0.6F * 0.91F;

    @Test
    void crawlingUnderARetractingHeadKeepsTheTravelVelocity() throws Exception {
        assertExact(crawl(0.3F));
    }

    @Test
    void unslowedInputOnTheLastCrawlStillFlags() throws Exception {
        assertRejected(crawl(1.0F), "InputKeys");
    }

    private static PredictionResult crawl(float lastMultiplier) throws Exception {
        try (var f = new JavaTickFixture()) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            var registry = DataTables.defaults().registry();
            int west = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "west");
            BlockPos[] bases = {new BlockPos(1, FLOOR_Y + 1, 1), new BlockPos(1, FLOOR_Y + 1, 0)};
            for (BlockPos base : bases) f.player.compensatedWorld.updateBlock(base, west);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            // Walking east into the extending head ends 0.01 west of its half-block face.
            Vec3 at = new Vec3(0.5 - 0.6F / 2 - 0.01, FLOOR_Y, 1);
            f.place(at, new Vec3(0, RESTING_Y, 0));
            f.player.xRot = YAW;
            assertExact(f.tick(at, true));
            for (BlockPos base : bases) {
                JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), west);
            }
            // A correction just above the floor resets deltaMovement and keeps the ground state.
            double rise = 1.0 / 32;
            f.playerPosition(at.add(0, rise, 0), Vec3.ZERO, YAW, 0, Set.of());
            f.input(LEFT);
            Vec3 travel = ClientMoveInput.of(f, LEFT, 1.0F, 0.1F, YAW);
            at = at.add(0, 0, travel.z);
            assertExact(f.tick(at.add(0, rise, 0), false));

            // The shove cleared onGround. Player#updatePlayerPose puts the landing player under the
            // head before it retracts. Neither half of the retraction reaches the swimming box.
            for (BlockPos base : bases) {
                JavaPistonSlimeLaunchTest.blockEvent(f, base, 1, Direction.WEST.get3DDataValue(), west);
            }
            travel = travel.scale(GROUND_DRAG).add(ClientMoveInput.of(f, LEFT, 1.0F, 0.02F, YAW));
            at = at.add(travel);
            assertExact(f.tick(at, true));
            assertEquals(Pose.SWIMMING, f.player.pose);
            travel = travel.scale(0.91F).add(ClientMoveInput.of(f, LEFT, 0.3F, 0.1F, YAW));
            at = at.add(travel);
            assertExact(f.tick(at, true));
            assertEquals(Pose.SWIMMING, f.player.pose);
            travel = travel.scale(GROUND_DRAG).add(ClientMoveInput.of(f, LEFT, lastMultiplier, 0.1F, YAW));
            return f.tick(at.add(travel), true);
        }
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
