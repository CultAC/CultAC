package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsC;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsH;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAutoJump;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ValidMovements;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.PalettedSection;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ClientAutoJumpTest {
    @Test
    void onlyTheQueuedVanillaJumpSurvivesAReleasedInputTick() {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_2)) {
            prepare(f);
            stone(f, 0, 64, 1);
            var engine = f.player.checkManager.getListener(JavaAutoJump.class);
            var complete = complete();
            engine.onPredictionComplete(complete);
            assertFalse(engine.jumpedThisTick());
            f.player.packetStateData.knownInput = new KnownInput(false, false, false, false, true, false, false);
            engine.onPredictionComplete(complete);
            assertTrue(engine.jumpedThisTick());
            assertFalse(MultiActionsC.isVerboseInput(f.player));
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            var check = spy(new MultiActionsH(f.player));
            doReturn(true).when(check).flag();
            check.onPlayerTickEnd(null);
            verify(check, never()).flag();
            f.player.packetStateData.knownInput = KnownInput.DEFAULT;
            engine.onPredictionComplete(complete);
            assertFalse(engine.jumpedThisTick());
        }
    }

    @Test
    void flatGroundTallObstaclesAndLowCeilingsCannotScheduleAnAutomaticJump() {
        for (int layout = 0; layout < 3; layout++) {
            try (var f = new RecordReceiveFixture(ProtocolVersion.V26_2)) {
                prepare(f);
                if (layout != 0) stone(f, 0, 64, 1);
                if (layout == 1) stone(f, 0, 65, 1);
                if (layout == 2) stone(f, 0, 65, 0);
                var engine = f.player.checkManager.getListener(JavaAutoJump.class);
                engine.onPredictionComplete(complete());
                f.player.packetStateData.knownInput = KnownInput.DEFAULT;
                engine.onPredictionComplete(complete());
                assertFalse(engine.jumpedThisTick(), "layout " + layout);
            }
        }
    }

    /**
     * A section received with a non-empty count short of its blocks reads as air once block updates take the count to
     * 0 (LevelChunk#getBlockState), so no box crosses LocalPlayer#updateAutoJump's look-ahead rays there.
     */
    @Test
    void aStepInASectionWhoseCountReachedZeroLeavesNothingAheadOfAnAutomaticJump() {
        assertFalse(canAutoJumpAtAStepInASectionSentWithCount(2));
    }

    @Test
    void aStepInASectionWithItsFullCountCanBeAutomaticallyJumped() {
        assertTrue(canAutoJumpAtAStepInASectionSentWithCount(4));
    }

    /**
     * A block collider and an entity collider each keep an automatic jump possible on their own, under the feet (the
     * move may have landed) and at the look-ahead rays' height, with or without the other.
     */
    @Test
    void blockAndEntityCollidersEachLeaveAnAutomaticJumpPossible() {
        var outcomes = new StringBuilder();
        for (int layout = 0; layout < 16; layout++) {
            try (var f = new RecordReceiveFixture(ProtocolVersion.V26_2)) {
                prepare(f);
                var player = f.player;
                player.x = 8.5;
                player.z = 8.598;
                player.boundingBox = GetBoundingBox.getPlayerBoundingBox(player, player.x, player.y, player.z);
                for (int x = -1; x <= 1; x++)
                    for (int z = -1; z <= 1; z++) player.compensatedWorld.ensureValidationChunkLoaded(x, z);
                if ((layout & 1) != 0) stone(f, 8, 63, 8);
                if ((layout & 2) != 0)
                    player.compensatedEntities.addEntity(1001, EntityTypeIds.SHULKER, new Vec3(8.5, 63, 8.5), 0, 0, 0);
                if ((layout & 4) != 0) stone(f, 8, 64, 9);
                if ((layout & 8) != 0)
                    player.compensatedEntities.addEntity(1002, EntityTypeIds.SHULKER, new Vec3(8.5, 64, 9.5), 0, 0, 0);
                var engine = player.checkManager.getListener(JavaAutoJump.class);
                var complete = complete();
                var result = complete.getPredictionResult();
                var movements = mock(ValidMovements.class);
                when(movements.getCollisionIgnoredMaxStartingVelExtents())
                        .thenReturn(new SimpleCollisionBox(-0.1, 0, 0, 0.1, 0, 0.1));
                when(result.getValidMovements()).thenReturn(movements);
                when(result.getSimulationContext().getStart())
                        .thenReturn(new Vec3(player.x, player.y, player.z - 0.098));
                when(result.getSimulationContext().getFromActualPose(any()))
                        .thenReturn(GetBoundingBox.getPlayerBoundingBox(player, player.x, player.y, player.z - 0.098));
                engine.onPredictionComplete(complete);
                outcomes.append(engine.canFireIn(player.packetStateData.acceptedClientTick) ? 'T' : 'F');
            }
        }
        assertEquals("FFTTTTTTTTTTTTTT", outcomes.toString());
    }

    /**
     * Only LocalPlayer#aiStep's flight toggle reads the answer, and it needs Abilities#mayfly. Without it a move is
     * judged by its keys alone, so look-ahead rays that cross nothing leave an automatic jump possible.
     */
    @Test
    void aMoveIsJudgedByItsKeysAloneUnlessThePlayerMayFly() {
        var forward = new KnownInput(true, false, false, false, false, false, false);
        assertFalse(canAutoJumpAtAStepInASectionSentWithCount(2, true, forward));
        assertTrue(canAutoJumpAtAStepInASectionSentWithCount(2, false, forward));
        assertFalse(canAutoJumpAtAStepInASectionSentWithCount(4, false, KnownInput.DEFAULT));
    }

    private static boolean canAutoJumpAtAStepInASectionSentWithCount(int count) {
        return canAutoJumpAtAStepInASectionSentWithCount(
                count, true, new KnownInput(true, false, false, false, false, false, false));
    }

    private static boolean canAutoJumpAtAStepInASectionSentWithCount(int count, boolean mayFly, KnownInput keys) {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V1_21_11)) {
            prepare(f);
            var player = f.player;
            player.canFly = mayFly;
            player.packetStateData.knownInput = keys;
            player.x = 8.5;
            player.z = 8.598;
            player.boundingBox = GetBoundingBox.getPlayerBoundingBox(player, player.x, player.y, player.z);
            CompensatedWorld world = player.compensatedWorld;
            for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) world.ensureValidationChunkLoaded(x, z);
            int stone = DataTables.defaults().registry().block("minecraft:stone").defaultState();
            int air = DataTables.defaults().registry().block("minecraft:air").defaultState();
            int[][] cleared = {{1, 70, 1}, {2, 70, 1}, {3, 70, 1}};
            PalettedSection states = PalettedSection.blocks();
            states.getAndSet(CachedChunk.index(8, 0, 9), stone);
            for (int[] cell : cleared) states.getAndSet(CachedChunk.index(cell[0], cell[1] - 64, cell[2]), stone);
            world.getChunk(0, 0)
                    .setSection((64 - world.getMinHeight()) >> 4, CachedSection.received(states, count, -1));
            for (int[] cell : cleared) world.updateBlock(cell[0], cell[1], cell[2], air);
            var engine = player.checkManager.getListener(JavaAutoJump.class);
            var complete = complete();
            when(complete.getPredictionResult().getSimulationContext().getStart())
                    .thenReturn(new Vec3(player.x, player.y, player.z - 0.098));
            engine.onPredictionComplete(complete);
            player.packetStateData.knownInput = KnownInput.DEFAULT;
            return engine.canFireIn(player.packetStateData.acceptedClientTick);
        }
    }

    /**
     * LocalPlayer#updateAutoJump skips a move whose dot with Entity#getForward is below -0.15F. Entity#getForward is
     * Vec3#directionFromRotation of the rotation in the client's Mth table: in the 1.21.11 to 26.3 table the dot is
     * just below it at -621.37573 and just above it at 1178.6298, and the rounded 26.4 table reverses both.
     */
    @ParameterizedTest
    @CsvSource({
        "V_26_2, -621.37573, false",
        "V_26_2, 1178.6298, true",
        "V_26_4, -621.37573, true",
        "V_26_4, 1178.6298, false"
    })
    void anAutomaticJumpFollowsTheClientsForwardVector(ClientVersion version, float yaw, boolean jumps)
            throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.V26_2)) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            prepare(f);
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            stone(f, 0, 64, 1);
            var engine = f.player.checkManager.getListener(JavaAutoJump.class);
            engine.onPredictionComplete(complete());
            f.player.packetStateData.knownInput = new KnownInput(false, false, false, false, true, false, false);
            engine.onPredictionComplete(complete());
            assertEquals(jumps, engine.jumpedThisTick());
        }
    }

    private static void prepare(RecordReceiveFixture f) {
        var player = f.player;
        player.x = 0.5;
        player.y = 64;
        player.z = 0.598;
        player.boundingBox = GetBoundingBox.getPlayerBoundingBox(player, player.x, player.y, player.z);
        player.onGround = true;
        player.canFly = true;
        player.compensatedEntities.getSelf().playerSpeed = 0.1;
        player.compensatedWorld.ensureValidationChunkLoaded(0, 0);
        player.packetStateData.knownInput = new KnownInput(true, false, false, false, false, false, false);
    }

    private static void stone(RecordReceiveFixture f, int x, int y, int z) {
        f.player.compensatedWorld.updateBlock(
                new BlockPos(x, y, z),
                DataTables.defaults().registry().block("minecraft:stone").defaultState());
    }

    private static PredictionComplete complete() {
        var result = mock(PredictionResult.class);
        var context = mock(SimulationContext.class, RETURNS_DEEP_STUBS);
        when(result.getTarget()).thenReturn(new Vec3(0, 0, 0.098));
        when(result.getSimulationContext()).thenReturn(context);
        when(context.getLastStuckSpeed()).thenReturn(new Vec3(1, 1, 1));
        when(result.getCollideAxisData())
                .thenReturn(new CollideAxisData(null, null, new CollideAxisData.CollideResult(true, 0), null));
        return new PredictionComplete(result);
    }
}
