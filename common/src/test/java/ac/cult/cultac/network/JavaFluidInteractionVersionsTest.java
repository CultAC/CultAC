package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.FluidTypeFlowing;
import ac.cult.cultac.utils.nmsutil.Friction;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** EntityFluidInteraction from 26.4: one update a tick, one summed current, and jumps chosen by each fluid's depth. */
class JavaFluidInteractionVersionsTest {
    private static final double LAVA_FLOW = 0.0023333333333333335D;
    private static final double MINIMUM_PUSH = 0.0045000000000000005D;

    /**
     * A player drifting at 0.0025 with an overworld lava current. Through 26.3 the weak current grows to the minimum
     * push because the velocity before it is under 0.003; from 26.4 the pushed velocity is not, and it stays weak.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aWeakCurrentGrowsOnlyWhereItsVersionTestsTheVelocity(ClientVersion version) throws Exception {
        double summed = 0.0025D + LAVA_FLOW, raised = 0.0025D + MINIMUM_PUSH;
        boolean sums = version == ClientVersion.V_26_4;
        assertEquals(0.0D, driftOffset(version, sums ? summed : raised), 1.0E-13D);
        assertTrue(driftOffset(version, sums ? raised : summed) > 1.0E-4D);
    }

    private static double driftOffset(ClientVersion version, double movedX) throws Exception {
        try (var f = fixture(version)) {
            int lava = BlockIds.LAVA.defaultState();
            // The lava beside and below the source's east face is the only neighbour that gives it a flow.
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), lava);
            f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y - 1, 0), lava);
            FluidPools.settle(f);
            Vec3 start = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(start, new Vec3(0.0025D, 0, 0));
            f.input(FluidPools.NONE);
            var result = f.tick(start.add(movedX, 0, 0), true);
            if (result.getOffset() < 1.0E-13D) assertTrue(exact(result), FluidPools.report(result));
            return result.getOffset();
        }
    }

    /**
     * A fall that ends in flowing water. Through 26.3 LivingEntity#checkFallDamage refreshes the fluids inside that
     * Entity#move and pushes by the current at once; from 26.4 the next Entity#baseTick is the first to see the water.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aMoveIntoWaterIsPushedOnlyByTheTickThatRefreshesFluids(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            int water = BlockIds.WATER.defaultState();
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), water);
            f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y - 1, 0), water);
            FluidPools.settle(f);
            Vec3 start = new Vec3(0.5, FLOOR_Y + 1.0, 0.5);
            f.place(start, new Vec3(0, -0.3D, 0));
            f.input(FluidPools.NONE);
            var result = f.tick(start.add(0, -0.3D, 0), false);
            assertTrue(exact(result), describe(result));
            var carry = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
            // The shallow contact's current is under the minimum push, which travelInAir's 0.91F then drags.
            double pushed = MINIMUM_PUSH * 0.91F;
            for (Vec3 velocity : carry)
                assertEquals(version == ClientVersion.V_26_4 ? 0.0D : pushed, velocity.x, 1.0E-15D, carry.toString());
        }
    }

    /**
     * LivingEntity#jumpOutOfFluid after a horizontally collided water travel with a free block above. From 26.4 the
     * hop needs LivingEntity#jumping (or swimming, or a controlling passenger).
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aFluidHopNeedsTheJumpKeyFromTwentySixFour(ClientVersion version) throws Exception {
        assertEquals(version != ClientVersion.V_26_4, hops(version, false));
        assertTrue(hops(version, true));
    }

    private static boolean hops(ClientVersion version, boolean jump) throws Exception {
        try (var f = fixture(version)) {
            int water = BlockIds.WATER.defaultState();
            for (int x = -1; x <= 0; x++)
                for (int z = -1; z <= 1; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), water);
            for (int z = -1; z <= 1; z++)
                f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, z), BlockIds.STONE.defaultState());
            FluidPools.settle(f);
            Vec3 start = new Vec3(0.69, FLOOR_Y + 0.5, 0.5);
            f.place(start, new Vec3(0.05, 0.14, 0));
            f.input(new ServerboundPlayerInput(false, false, false, false, jump, false, false));
            // LivingEntity#jumpInLiquid adds 0.04F to a jumping player's deltaMovement before the travel.
            double y = jump ? 0.14 + (double) 0.04F : 0.14;
            var moved = f.tick(new Vec3(1 - (double) (0.6F / 2), start.y + y, 0.5), false);
            assertTrue(exact(moved), describe(moved));
            var carry = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
            boolean hop = carry.stream().anyMatch(v -> v.y == (double) 0.3F);
            assertTrue(hop || carry.stream().noneMatch(v -> v.y > 0.29), carry.toString());
            return hop;
        }
    }

    /**
     * A grounded player rising at 0.1 and holding jump in deep water and shallow lava at once. Through 26.3
     * LivingEntity#aiStep reads lava's depth for both fluids and jumps from the ground; from 26.4 the deep water alone
     * makes it swim up by 0.04F.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aJumpInTwoFluidsReadsEachFluidsDepthFromTwentySixFour(ClientVersion version) throws Exception {
        Vec3 swimUp = new Vec3(0, 0.1D + (double) 0.04F, 0), groundJump = new Vec3(0, 0.42F, 0);
        boolean depths = version == ClientVersion.V_26_4;
        assertEquals(0.0D, jumpOffset(version, depths ? swimUp : groundJump), 1.0E-13D);
        assertTrue(jumpOffset(version, depths ? groundJump : swimUp) > 0.03D);
    }

    private static double jumpOffset(ClientVersion version, Vec3 moved) throws Exception {
        try (var f = fixture(version)) {
            var registry = DataTables.defaults().registry();
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.WATER.defaultState());
            // Three ninths of a block: under Entity#getFluidJumpThreshold's 0.4.
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(1, FLOOR_Y, 0), registry.with(BlockIds.LAVA.defaultState(), "level", "5"));
            FluidPools.settle(f);
            Vec3 start = new Vec3(1.0, FLOOR_Y, 0.5);
            f.place(start, new Vec3(0, 0.1D, 0));
            f.input(FluidPools.JUMP);
            var result = f.tick(start.add(moved), false);
            if (result.getOffset() < 1.0E-13D) assertTrue(exact(result), FluidPools.report(result));
            return result.getOffset();
        }
    }

    /**
     * LivingEntity#travelFlying of a ridden happy ghast touching water and lava at once: water's 0.8F through 26.3,
     * the least drag of the two, lava's 0.5F, from 26.4.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aFlyingMountInTwoFluidsTakesTheLeastDragFromTwentySixFour(ClientVersion version) {
        CultPlayer player = mock(CultPlayer.class);
        SimulationContext context = mock(SimulationContext.class);
        when(context.getVehicle()).thenReturn(mock(PacketEntityHappyGhast.class));
        when(context.getVersion()).thenReturn(version);
        Vec3 velocity = new Vec3(0.3, -0.2, 0.1);
        assertEquals(
                List.of(velocity.scale(version == ClientVersion.V_26_4 ? 0.5D : 0.8F)), drag(player, context, true, true));
        assertEquals(List.of(velocity.scale(0.8F)), drag(player, context, true, false));
        assertEquals(List.of(velocity.scale(0.5D)), drag(player, context, false, true));
        assertEquals(List.of(velocity.scale(0.91F)), drag(player, context, false, false));
    }

    private static List<Vec3> drag(CultPlayer player, SimulationContext context, boolean water, boolean lava) {
        var out = new ArrayList<Vec3>();
        Friction.applyTravelDrag(
                player, false, Vec3.ZERO, new Vec3(0.3, -0.2, 0.1), context, true, 0.08D, water, lava, false, out);
        return out;
    }

    /**
     * WaterloggedTransparentBlock#getFluidState beside a wall: a falling source through 26.3, whose
     * FlowingFluid#getFlow points down, and a plain source without a flow from 26.4.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aWaterloggedGrateFlowsDownOnlyThroughTwentySixThree(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            var registry = DataTables.defaults().registry();
            BlockPos grate = new BlockPos(0, FLOOR_Y, 0);
            f.player.compensatedWorld.updateBlock(
                    grate,
                    registry.with(registry.block("minecraft:copper_grate").defaultState(), "waterlogged", "true"));
            f.player.compensatedWorld.updateBlock(grate.east(), BlockIds.STONE.defaultState());
            Vec3 flow = FluidTypeFlowing.flow(
                    f.player, grate, ClientFluidQueries.fluidAt(f.player.compensatedWorld, grate));
            assertEquals(version == ClientVersion.V_26_4 ? Vec3.ZERO : new Vec3(0, -1, 0), flow);
        }
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        return version == ClientVersion.V_26_4
                ? new JavaTickFixture(ProtocolVersion.V26_4, ClientVersion.V_26_4)
                : new JavaTickFixture(ProtocolVersion.MODEL, version);
    }
}
