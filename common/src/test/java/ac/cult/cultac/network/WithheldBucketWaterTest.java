package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.ClientClocks;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.ClientEnvironment;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#handleKeybinds runs BucketItem#use before Level#tickEntities, and BucketItem#emptyContents writes the
 * water into the ClientLevel whether or not the server receives the use. Entity#baseTick then reads that water, so a
 * client sinking through a cobweb travels in it until it applies the correction.
 */
class WithheldBucketWaterTest {
    // Sink positions through the cobweb, offset by (DY, DZ) onto the fixture's loaded chunks.
    private static final double DY = 2;
    private static final double DZ = -9984;
    private static final BlockPos WEB = new BlockPos(-1, 62 + (int) DY, 9991 + (int) DZ);
    private static final BlockPos WATER = WEB.above();
    private static final int WATER_SLOT = 5;

    private record Move(double x, double y, double z, float yaw, float pitch) {
        Vec3 at() {
            return new Vec3(x, y + DY, z + DZ);
        }
    }

    private static final Move SINK_0 =
            new Move(-0.42164188573755673, 62.82758039853113, 9991.636828187948, -140.77001953125F, 38.08771514892578F);
    private static final Move SINK_1 = new Move(
            -0.4212119441032326, 62.82366039839643, 9991.64180966792, -139.93421936035156F, 34.86399841308594F);
    private static final Move SINK_2 =
            new Move(-0.4174164559593096, 62.81974039826172, 9991.644908743516, -140.77001953125F, 36.41615295410156F);
    private static final Move SINK_3 = new Move(
            -0.41298070141070026, 62.815820398127016, 9991.6469905892, -154.85887145996094F, 50.62440490722656F);
    private static final Move USE_TICK =
            new Move(-0.408091202833403, 62.81190039799231, 9991.646669957594, -183.7529754638672F, 71.87709045410156F);
    private static final Move AFTER_USE_1 = new Move(
            -0.408091202833403, 62.811650397988586, 9991.646669957594, -185.42454528808594F, 72.83226776123047F);
    private static final Move AFTER_USE_2 = new Move(
            -0.40763851004810664, 62.81140039798486, 9991.651549001494, -185.30514526367188F, 72.83226776123047F);
    private static final Move AFTER_USE_3 = new Move(
            -0.40719564137781983, 62.81115039798114, 9991.65642894699, -185.1857452392578F, 72.83226776123047F);
    private static final Move AFTER_USE_4 = new Move(
            -0.4067022685946902, 62.81090039797741, 9991.661304045121, -185.78274536132812F, 73.19046783447266F);

    @Test
    void theWithheldWaterSlowsTheSinkThroughTheCobweb() throws Exception {
        try (var f = sinking()) {
            useWithheldBucket(f);
            assertExact(f, USE_TICK);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, true));
            assertExact(f, AFTER_USE_1);
            f.input(new ServerboundPlayerInput(false, true, false, false, false, false, true));
            assertExact(f, AFTER_USE_2);
            assertExact(f, AFTER_USE_3);
            assertExact(f, AFTER_USE_4);
        }
    }

    @Test
    void aClientClaimingWaterItNeverPlacedFlags() throws Exception {
        try (var f = sinking()) {
            assertExact(f, USE_TICK);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, true));
            JavaTickFixture.assertRejected(tick(f, AFTER_USE_1), "VerticalOffset");
        }
    }

    @Test
    void aClientKeepingTheWaterAfterItsCorrectionFlags() throws Exception {
        try (var f = sinking()) {
            int sequence = useWithheldBucket(f);
            assertExact(f, USE_TICK);
            f.player.compensatedWorld.handlePredictionConfirmation(sequence, f.player.lastTransactionReceived.get());
            assertTrue(!f.player.compensatedWorld.holdsClientOnly(), "the correction ends the client's water");
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, true));
            assertExact(f, AFTER_USE_1);
            f.input(new ServerboundPlayerInput(false, true, false, false, false, false, true));
            JavaTickFixture.assertRejected(tick(f, AFTER_USE_2), "VerticalOffset");
        }
    }

    @Test
    void aClientJumpingInItsWithheldWaterIsReturnedToTheServersPosition() throws Exception {
        try (var f = sinking()) {
            useWithheldBucket(f);
            assertExact(f, USE_TICK);
            f.input(new ServerboundPlayerInput(false, false, false, false, true, false, true));
            // LivingEntity#jumpInLiquid on the -0.005 the water left, moved at the cobweb's 0.05F.
            double rise = (-0.08 / 16.0 + 0.04F) * 0.05F;
            Move swum = new Move(USE_TICK.x, USE_TICK.y + rise, USE_TICK.z, AFTER_USE_1.yaw, AFTER_USE_1.pitch);
            PredictionResult result = tick(f, swum);
            assertTrue(result.isClientOnlyWorld(), JavaTickFixture.describe(result));
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "the client is resynced");
        }
    }

    /** The client sinks through {@link #WEB} with a water bucket in hotbar slot 5. */
    private static JavaTickFixture sinking() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        f.player.setExperimentalChecks(false);
        plains(f, WEB.getX() >> 4, WEB.getZ() >> 4);
        f.player.compensatedWorld.updateBlock(WEB, state("cobweb"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(
                        Inventory.HOTBAR_OFFSET + WATER_SLOT,
                        ItemUtil.modelItems().stack("minecraft:water_bucket", 1));
        f.player.getInventory().selectHotbarSlot(WATER_SLOT);
        f.place(SINK_0.at(), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        f.input(new ServerboundPlayerInput(false, true, false, true, false, false, true));
        tick(f, SINK_1);
        f.input(new ServerboundPlayerInput(false, false, false, true, false, false, true));
        tick(f, SINK_2);
        assertExact(f, SINK_3);
        return f;
    }

    /** A bucket use the server rejects: the client keeps its own water until it applies the correction. */
    private static int useWithheldBucket(JavaTickFixture f) {
        f.player.xRot = USE_TICK.yaw;
        f.player.yRot = USE_TICK.pitch;
        f.player.packetStateData.clientSidePosition = SINK_3.at();
        int sequence = f.player.compensatedWorld.clientPredictionSequence() + 1;
        var use = new ServerboundUseItem(Hand.MAIN_HAND, sequence, USE_TICK.yaw, USE_TICK.pitch);
        f.player.compensatedWorld.advanceClientPredictionSequence(sequence);
        var prediction = PlaceHandler.handleWithheldUseItem(f.player, use);
        f.player.blockActionReconciler.rejectUse(use, prediction);
        assertEquals(state("air"), f.player.compensatedWorld.getBlockStateIdAt(WATER));
        assertTrue(f.player.compensatedWorld.holdsClientOnly(), "the client holds the water");
        return sequence;
    }

    private static PredictionResult tick(JavaTickFixture f, Move move) {
        f.player.xRot = move.yaw;
        f.player.yRot = move.pitch;
        return f.tick(move.at(), false);
    }

    private static void assertExact(JavaTickFixture f, Move move) {
        PredictionResult result = tick(f, move);
        assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
    }

    /** The overworld's plains in the chunk, which BucketItem#emptyContents reads for WATER_EVAPORATES. */
    private static void plains(JavaTickFixture f, int chunkX, int chunkZ) throws Exception {
        var world = f.player.compensatedWorld;
        int[][] palettes = new int[world.getLastClientboundSectionCount()][64];
        int plains = ModelRegistryNamesState.defaults().id("minecraft:worldgen/biome", "minecraft:plains");
        for (int[] palette : palettes) Arrays.fill(palette, plains);
        world.applyClientBiomes(world.getVisibleDimension(), chunkX, chunkZ, palettes);
        Field environment = CompensatedWorld.class.getDeclaredField("clientEnvironment");
        Field clocks = CompensatedWorld.class.getDeclaredField("clientClocks");
        environment.setAccessible(true);
        clocks.setAccessible(true);
        ((ClientEnvironment) environment.get(world))
                .configure(
                        f.player
                                .getWorldRegistries()
                                .dimension("minecraft:overworld")
                                .environment()
                                .get(),
                        (ClientClocks) clocks.get(world));
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
