package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.ItemUseAnalyzer;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.InsideBlock;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.CollideAxisData.CollideResult;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client eating while standing inside snow blocks that leave only the south side free: LocalPlayer#aiStep
 * sets Z to 0.1 through LocalPlayer#moveTowardsClosestSpace and keeps X, then walks backward and right at the 0.2 use
 * slowdown. LocalPlayer#moveTowardsClosestSpace only steps towards a neighbor that does not suffocate.
 */
class InsideBlockPushTest {
    private static final Vec3 CARRIED = new Vec3(0.00414641789460856, -0.0784000015258789, 0.09581257256349403);
    private static final Vec3 SLOWED_TARGET = new Vec3(0.012963013689841318, 0.0, 0.12908449647875386);
    private static final float YAW = 208.13622F;
    private static final double SPEED = 0.10000000149011612 + 0.01 - 3.571428533177823E-4;

    @Test
    void thePushStepsOnlyTowardsAFreeNeighbor() {
        Vec3 pushed = push(CARRIED, SLOWED_TARGET, WorldData.ESCAPE_SOUTH);
        assertEquals(CARRIED.x, pushed.x, 0);
        assertEquals(0.1, pushed.z, 0);

        // With no free neighbor on X, a move along X gains nothing from the push.
        Vec3 sideways = push(CARRIED, new Vec3(0.1, 0, 0.1), WorldData.ESCAPE_SOUTH);
        assertEquals(CARRIED.x, sideways.x, 0);
        Vec3 north = push(CARRIED, new Vec3(0, 0, -0.1), WorldData.ESCAPE_SOUTH);
        assertEquals(CARRIED.z, north.z, 0);

        Vec3 east = push(CARRIED, new Vec3(0.2, 0, 0), WorldData.ESCAPE_EAST);
        assertEquals(0.1, east.x, 0);
        assertEquals(CARRIED.z, east.z, 0);

        // Two corners stepping towards different free neighbors set both axes.
        Vec3 both = push(CARRIED, new Vec3(-0.2, 0, 0.2), WorldData.ESCAPE_WEST | WorldData.ESCAPE_SOUTH);
        assertEquals(-0.1, both.x, 0);
        assertEquals(0.1, both.z, 0);
    }

    @Test
    void aClientWhosePushWasNotReadKeepsTheBoxOnBothAxes() {
        Vec3 sideways = push(CARRIED, new Vec3(0.1, 0, 0.1), WorldData.ESCAPE_SOUTH, ClientVersion.V_1_21_9);
        assertEquals(0.1, sideways.x, 0);
        assertEquals(0.1, sideways.z, 0);
    }

    @Test
    void theSlowedInputAfterThePushDoesNotFlagNoSlow() {
        try (var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            fixture.user.bind(mock(PlatformPlayer.class));
            CultPlayer player = fixture.player;
            player.gamemode = GameMode.SURVIVAL;
            Vec3 pushed = push(CARRIED, SLOWED_TARGET, WorldData.ESCAPE_SOUTH);
            assertTrue(noSlowOffset(player, pushed, SLOWED_TARGET) <= 1e-5);
            // The X the push leaves untouched is the input's: snapping it to the target loses that input.
            assertTrue(noSlowOffset(player, new Vec3(SLOWED_TARGET.x, 0, 0.1), SLOWED_TARGET) > 0.001);
        }
    }

    @Test
    void anUnslowedInputAfterThePushStillFlagsNoSlow() {
        try (var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            fixture.user.bind(mock(PlatformPlayer.class));
            CultPlayer player = fixture.player;
            player.gamemode = GameMode.SURVIVAL;
            double yaw = Math.toRadians(YAW);
            // LivingEntity#moveRelative normalizes the unslowed diagonal to the unit circle.
            double strafe = -SPEED / Math.sqrt(2);
            double forward = -SPEED / Math.sqrt(2);
            Vec3 input = new Vec3(
                    strafe * Math.cos(yaw) - forward * Math.sin(yaw),
                    0,
                    forward * Math.cos(yaw) + strafe * Math.sin(yaw));
            Vec3 target = new Vec3(CARRIED.x + input.x, 0, 0.1 + input.z);
            Vec3 pushed = push(CARRIED, target, WorldData.ESCAPE_SOUTH);
            assertTrue(noSlowOffset(player, pushed, target) > 0.001);
        }
    }

    private static Vec3 push(Vec3 carried, Vec3 end, int escapes) {
        return push(carried, end, escapes, ClientVersion.V_1_21_11);
    }

    private static Vec3 push(Vec3 carried, Vec3 end, int escapes, ClientVersion version) {
        var world = mock(WorldData.class);
        when(world.isMightBeInBlock()).thenReturn(true);
        when(world.getClosestSpaceEscapes()).thenReturn(escapes);
        var context = mock(SimulationContext.class);
        when(context.getWorldData()).thenReturn(world);
        when(context.getVersion()).thenReturn(version);
        return new InsideBlock().handleUncertainty(null, null, null, context, null, new PredVector(carried), end);
    }

    /** NoSlow's offset for a ground move to {@code target} from {@code closest} during a required 0.2 use. */
    private static double noSlowOffset(CultPlayer player, Vec3 closest, Vec3 target) {
        var context = mock(SimulationContext.class);
        when(context.getItemUse())
                .thenReturn(new ClientItemUseState.Snapshot(1, 0, 1, 0.2F, 0.2F, 0.2F, false, true, true));
        when(context.getVersion()).thenReturn(ClientVersion.V_1_21_11);
        when(context.getXRot()).thenReturn(YAW);
        when(context.getMaxSprintInputSpeed(any(), any())).thenReturn(SPEED);
        var realities = new ArrayList<PredictionResult>();
        var result = new PredictionResult(
                player, new PredVector(CARRIED), context, target, null, realities, realities);
        result.setProfilePredictionVector(new Vec3(closest.x, 0, closest.z));
        result.setCollideAxisData(new CollideAxisData(
                new CollideResult(false, target.x, 0),
                new CollideResult(false, 0),
                new CollideResult(true, 0),
                new CollideResult(false, target.z, 0),
                List.of()));
        realities.add(result);
        new ItemUseAnalyzer().handleResult(player, result, null);
        var check = player.checkManager.getListener(NoSlow.class);
        double before = check.violations;
        check.onPredictionComplete(new PredictionComplete(result));
        double offset = result.getItemUseResult().legalOffset();
        assertEquals(offset > check.threshold(), check.violations > before, "offset " + offset);
        return offset;
    }
}
