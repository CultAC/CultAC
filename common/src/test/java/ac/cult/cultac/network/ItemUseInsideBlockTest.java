package ac.cult.cultac.network;

import static ac.cult.cultac.network.ItemUseTestSupport.fixture;
import static ac.cult.cultac.network.ItemUseTestSupport.setOffhand;
import static ac.cult.cultac.network.ItemUseTestSupport.useOffhand;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.ItemUseAnalyzer;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.InsideBlock;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/**
 * A 26.2 client holding up an offhand shield in the air, sprint speed 0.026, inside a suffocating block with free
 * neighbors east and south. LocalPlayer#aiStep runs moveTowardsClosestSpace before travel: each axis keeps its velocity
 * or is set to 0.1 towards a free neighbor, then LivingEntity#moveRelative adds the input, which LocalPlayer#modifyInput
 * scaled by the shield's 0.2 and reshaped to the square of side 0.98 * 0.2.
 */
class ItemUseInsideBlockTest {
    private static final float YAW = -27.426095962524414F;
    private static final double SPEED = 0.025999998673796654;
    private static final Vec3 START = new Vec3(0.0, -0.0784000015258789, 0.0);

    /** The pushed x and the kept z, moved by the forward and left keys at the shield's square corner. */
    @Test
    void aSlowedDiagonalFromTheKeptAxisIsNotNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            assertFalse(flags(player, new Vec3(0.10687009182356633, -0.0784000015258789, 0.0021762812393717468)));
        }
    }

    /** The same keys at the full input, as a client that ignores the shield's slowdown moves. */
    @Test
    void anUnslowedDiagonalFromThePushIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            assertTrue(flags(player, input(0.98 * SPEED, 0.98 * SPEED).add(0.1, 0.0, 0.0)));
        }
    }

    /** Input past the shield's square from the push on both axes, so no single escape absorbs it. */
    @Test
    void aPartialNoSlowFromBothPushesIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            double axis = 0.98F * 0.2F * SPEED;
            assertTrue(flags(player, input(axis + 0.003, axis + 0.003).add(0.1, 0.0, 0.1)));
        }
    }

    /** A sideways input the escape box spans but no escape leaves: half the step towards the south neighbor. */
    @Test
    void anInputOnlyTheEscapeBoxSpansIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            assertTrue(flags(player, input(0.0, 0.0).add(0.1, 0.0, 0.05)));
        }
    }

    /** LivingEntity#moveRelative of {@code strafe} (left) and {@code forward} at the yaw, added to {@link #START}. */
    private static Vec3 input(double strafe, double forward) {
        double f = Math.sin(YAW * 0.017453292F);
        double g = Math.cos(YAW * 0.017453292F);
        return new Vec3(strafe * g - forward * f, START.y, forward * g + strafe * f);
    }

    private static CultPlayer blocking(RecordReceiveFixture fixture) {
        var player = fixture.player;
        player.gamemode = GameMode.SURVIVAL;
        player.canInstabuild = false;
        player.isInvulnerable = false;
        player.entityID = 7;
        setOffhand(player, OfflineCultTestBootstrap.item("minecraft:shield"));
        useOffhand(player, 1);
        assertTrue(player.isClientUsingItem());
        return player;
    }

    /** One tick pushed out of the block from {@link #START}, the accepted move being {@code target}. */
    private static boolean flags(CultPlayer player, Vec3 target) {
        var check = player.checkManager.getListener(NoSlow.class);
        double before = check.violations;
        player.packetStateData.acceptedClientTick++;
        var snapshot = ItemUseInventory.prepare(player);
        var world = mock(WorldData.class);
        when(world.isMightBeInBlock()).thenReturn(true);
        when(world.getClosestSpaceEscapes()).thenReturn(WorldData.ESCAPE_EAST | WorldData.ESCAPE_SOUTH);
        var context = mock(SimulationContext.class);
        when(context.getItemUse()).thenReturn(snapshot);
        when(context.getVersion()).thenReturn(ClientVersion.V_26_2);
        when(context.getXRot()).thenReturn(YAW);
        when(context.getWorldData()).thenReturn(world);
        when(context.getMaxSprintInputSpeed(any(), any())).thenReturn(SPEED);
        when(context.getPose()).thenReturn(Pose.STANDING);
        when(context.getScale()).thenReturn(1.0F);
        var realities = new ArrayList<PredictionResult>();
        var velocity = new PredVector(START);
        var result = new PredictionResult(player, velocity, context, target, null, realities, realities);
        result.setProfilePredictionVector(
                new InsideBlock().handleUncertainty(player, null, result, context, null, velocity, target));
        realities.add(result);
        new ItemUseAnalyzer().handleResult(player, result, null);
        check.onPredictionComplete(new PredictionComplete(result));
        return check.violations > before;
    }
}
