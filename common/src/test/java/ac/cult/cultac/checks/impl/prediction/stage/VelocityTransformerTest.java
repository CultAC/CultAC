package ac.cult.cultac.checks.impl.prediction.stage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.TrigHandler;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.util.List;
import org.junit.Test;

public class VelocityTransformerTest {
    private static Vec3 threshold(ClientVersion version, boolean player, Vec3 velocity) {
        return VelocityTransformer.applyMovementThreshold(List.of(new PredVector(velocity)), version, player)
                .getFirst();
    }

    @Test
    public void modernPlayersUseHorizontalLengthButVehiclesKeepPerAxisCutoffs() {
        Vec3 velocity = new Vec3(0.0025, 0.002, -0.0025);
        assertEquals(new Vec3(0.0025, 0, -0.0025), threshold(ClientVersion.V_1_21_5, true, velocity));
        assertEquals(Vec3.ZERO, threshold(ClientVersion.V_1_21_5, true, new Vec3(0.001, 0.002, -0.001)));
        assertEquals(Vec3.ZERO, threshold(ClientVersion.V_1_21_5, false, velocity));
    }

    @Test
    public void aNautilusControllerLooksThroughItsClientsMthTable() {
        // Entity#calculateViewVector at yaw 33.713, pitch 29.13: Mth rounds its index from 26.4.
        Vec3 rounded = VelocityTransformer.getExactNautilusDashLook(33.713F, 29.13F, true);
        assertEquals(new Vec3(-0x1.1c2a8cp-1F * 0x1.bf3d68p-1F, -0x1.f27adp-2F, 0x1.a9e73cp-1F * 0x1.bf3d68p-1F), rounded);
        Vec3 truncated = VelocityTransformer.getExactNautilusDashLook(33.713F, 29.13F, false);
        assertEquals(
                new Vec3(-0x1.1c2a8cp-1F * 0x1.bf4386p-1F, -0x1.f264dcp-2F, 0x1.a9e042p-1F * 0x1.bf4386p-1F), truncated);
        // AbstractNautilus#getRiddenInput: (xxa, -sin(pitch), cos(pitch)) while zza is held.
        Vec3 forward = new Vec3(0, 0, 1);
        assertEquals(
                new Vec3(0, -0x1.f27adp-2F, 0x1.bf3d68p-1F),
                VelocityTransformer.getExactNautilusRiddenInput(forward, 1.0F, 29.13F, true));
        assertEquals(
                new Vec3(0, -0x1.f264dcp-2F, 0x1.bf4386p-1F),
                VelocityTransformer.getExactNautilusRiddenInput(forward, 1.0F, 29.13F, false));
    }

    @Test
    public void loggedOneTwentyOneTwoGlideEntryMatchesClientMovement() {
        // flag-2-2026-09-05T00-00-31.149048116Z: first fall-flying tick.
        assertGlideEntry(
                new Vec3(0.0018736547541902846, -0.3015347236627735, 0.08470307270495961),
                new Vec3(-0.0025101238160800676, -0.32102270065252014, 0.10136327814836932),
                725.53986F,
                40.99986F);
    }

    @Test
    public void loggedOneTwentyOneTwoGlideEntryWithSmallZMatchesClientMovement() {
        // flag-1-2026-09-05T00-06-50.381895492Z: same cutoff on the Z axis.
        assertGlideEntry(
                new Vec3(0.2165662757952252, -0.22768848754498106, -0.0018852491752010354),
                new Vec3(0.23281205629342594, -0.23384168529646843, -0.003670572371675007),
                264.73898F,
                26.299835F);
    }

    private static void assertGlideEntry(Vec3 carried, Vec3 expected, float yaw, float pitch) {
        CultPlayer player = mock(CultPlayer.class);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_1_21_2);
        player.trigHandler = new TrigHandler(player);
        Vec3 predicted = ElytraTransform.getElytraMovement(
                player,
                threshold(ClientVersion.V_1_21_2, true, carried),
                ReachUtils.getLook(player, yaw, pitch),
                pitch,
                0.08);

        assertTrue("Logged glide offset: " + predicted.distanceTo(expected), predicted.distanceTo(expected) < 1.0E-12);
    }
}
