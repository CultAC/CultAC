package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.SneakEdgeClient.EDGE_X;
import static ac.cult.cultac.network.SneakEdgeClient.SNEAK;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A client holds shift and walks into the floor's edge at +x, then on one tick may or may not have started eating.
 * Player#maybeBackOffFromEdge takes the whole move toward the drop off either way, and Entity#move moves the
 * deltaMovement plus the input LocalPlayer#modifyInput scaled by the one item-use multiplier the client travelled with:
 * the back-off and the input of the tick come from that one multiplier.
 */
class JavaSneakEdgeUseStartTest {
    private static final ServerboundPlayerInput SNEAK_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_FORWARD_RIGHT =
            new ServerboundPlayerInput(true, false, false, true, false, true, false);
    private static final float TOWARD_EDGE_YAW = -90.0F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final float USING = 0.2F;
    /** A four-bite cake's +x side, at head height over the drop. */
    private static final double CAKE_SIDE_X = 9.0 + 9.0 / 16.0;
    /** From here the same approach ends its crouched ticks about 1.04E-4 short of the cake's side. */
    private static final double CAKE_APPROACH_X = 8.3808;
    /** Crouching, then four walking ticks and three crouched ones from here end one tick short of the edge with a carried delta. */
    private static final double APPROACH_X = 8.3935;

    @ParameterizedTest
    @ValueSource(floats = {1.0F, USING})
    void holdingAtTheEdgeRaisesNoFlagUnderEitherMultiplier(float multiplier) throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = heldWithAUseStarted(f, multiplier);
            PredictionResult result = client.tick(SNEAK_FORWARD, true, 0.0);
            assertTrue(exact(result), describe(result));
        }
    }

    /** The move toward the drop that the input at the full multiplier leaves over the input at the eating one. */
    @ParameterizedTest
    @ValueSource(floats = {1.0F, USING})
    void creepingTowardTheDropByTheMultipliersInputGapFlags(float multiplier) throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = heldWithAUseStarted(f, multiplier);
            double gap = forwardInput(1.0F) - forwardInput(USING);
            PredictionResult result = client.tick(SNEAK_FORWARD, true, gap);
            assertFalse(result.getFlags().isEmpty(), describe(result));
        }
    }

    /**
     * Walking to the edge and pressing shift carries more deltaMovement than holding there: on the tick a use may start,
     * Player#maybeBackOffFromEdge takes one 0.05 step off the eating multiplier's delta and all of the full one's.
     */
    @ParameterizedTest
    @ValueSource(floats = {1.0F, USING})
    void approachingTheEdgeAsAUseMayStartRaisesNoFlagUnderEitherMultiplier(float multiplier) throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = approachedWithAUseStarted(f, multiplier);
            PredictionResult result = client.tick(SNEAK_FORWARD, true, 0.0);
            assertTrue(exact(result), describe(result));
        }
    }

    /** A move past the eating multiplier's backed-off delta, toward the drop and short of it. */
    @ParameterizedTest
    @ValueSource(floats = {1.0F, USING})
    void approachingPastTheEatingMultipliersBackOffFlags(float multiplier) throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = approachedWithAUseStarted(f, multiplier);
            PredictionResult result = client.tickTo(SNEAK_FORWARD, EDGE_X + 9.0E-4);
            assertFalse(result.getFlags().isEmpty(), describe(result));
        }
    }

    /**
     * The same approach, pressing right on the tick a use may start, into a wall {@code gap} past the box on +z:
     * Entity#collide stops the move at the wall, after Player#maybeBackOffFromEdge backed off the delta of the
     * multiplier the client travelled with.
     */
    @ParameterizedTest
    @CsvSource({"1.0, 0.004", "1.0, 0.0", "0.2, 0.004", "0.2, 0.0"})
    void approachingTheEdgeIntoAWallAsAUseMayStartRaisesNoFlag(float multiplier, double gap) throws Exception {
        try (var f = new JavaTickFixture()) {
            for (int x = -8; x <= 8; x++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, 1), BlockIds.STONE.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + 1, 1), BlockIds.STONE.defaultState());
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.xRot = TOWARD_EDGE_YAW;
            SneakEdgeClient client = new SneakEdgeClient(f, APPROACH_X, 1.0 - 0.3 - gap);
            client.faces(Double.POSITIVE_INFINITY, 1.0);
            approach(f, client, multiplier);
            PredictionResult result = client.tick(SNEAK_FORWARD_RIGHT, true, 0.0);
            assertTrue(result.getFlags().isEmpty(), describe(result));
        }
    }

    /**
     * The same approach toward a cake at head height: Entity#collide stops the box at the cake's side, short of where
     * Player#maybeBackOffFromEdge's one 0.05 step leaves either multiplier's delta, and Entity#move keeps the position,
     * as that collided move's squared length is under 1.0E-7 and the delta's vertical part is not.
     */
    @ParameterizedTest
    @ValueSource(floats = {1.0F, USING})
    void approachingTheEdgeShortOfACakeAsAUseMayStartRaisesNoFlag(float multiplier) throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = approachedACake(f, multiplier);
            for (int i = 0; i < 3; i++) {
                PredictionResult result = client.tick(SNEAK_FORWARD, true, 0.0);
                assertTrue(exact(result), "tick " + i + " " + describe(result));
            }
        }
    }

    /** The same approach, closing the gap to the cake's side that Entity#move keeps. */
    @ParameterizedTest
    @ValueSource(floats = {1.0F, USING})
    void approachingTheEdgeOntoACakesSideFlags(float multiplier) throws Exception {
        try (var f = new JavaTickFixture()) {
            SneakEdgeClient client = approachedACake(f, multiplier);
            PredictionResult result = client.tickTo(SNEAK_FORWARD, CAKE_SIDE_X - 0.3F);
            assertFalse(result.getFlags().isEmpty(), describe(result));
        }
    }

    private static SneakEdgeClient approachedACake(JavaTickFixture f, float multiplier) {
        var registry = DataTables.defaults().registry();
        int cake = registry.with(registry.block("minecraft:cake").defaultState(), "bites", "4");
        for (int z = -1; z <= 1; z++) f.player.compensatedWorld.updateBlock(new BlockPos(9, FLOOR_Y + 1, z), cake);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.player.xRot = TOWARD_EDGE_YAW;
        SneakEdgeClient client = new SneakEdgeClient(f, CAKE_APPROACH_X);
        client.faces(CAKE_SIDE_X, Double.POSITIVE_INFINITY);
        approach(f, client, multiplier);
        return client;
    }

    private static SneakEdgeClient approachedWithAUseStarted(JavaTickFixture f, float multiplier) {
        f.player.xRot = TOWARD_EDGE_YAW;
        SneakEdgeClient client = new SneakEdgeClient(f, APPROACH_X);
        approach(f, client, multiplier);
        return client;
    }

    private static void approach(JavaTickFixture f, SneakEdgeClient client, float multiplier) {
        client.tick(SNEAK, true, 0.0);
        for (int i = 0; i < 4; i++) {
            PredictionResult walk = client.tick(FORWARD, true, 0.0);
            assertTrue(exact(walk), "walk " + i + " " + describe(walk));
        }
        for (int i = 0; i < 3; i++) {
            PredictionResult edge = client.tick(SNEAK_FORWARD, true, 0.0);
            assertTrue(exact(edge), "edge " + i + " " + describe(edge));
        }
        startUse(f, client, multiplier);
    }

    private static SneakEdgeClient heldWithAUseStarted(JavaTickFixture f, float multiplier) {
        f.player.xRot = TOWARD_EDGE_YAW;
        SneakEdgeClient client = new SneakEdgeClient(f, EDGE_X);
        client.tick(SNEAK, true, 0.0);
        for (int i = 0; i < 4; i++) {
            PredictionResult held = client.tick(SNEAK_FORWARD, true, 0.0);
            assertTrue(exact(held), "held " + i + " " + describe(held));
        }
        startUse(f, client, multiplier);
        return client;
    }

    private static void startUse(JavaTickFixture f, SneakEdgeClient client, float multiplier) {
        var food = ItemUtil.modelItems().stack("minecraft:golden_apple", 1);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, food);
        f.player.clientItemUse.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), false);
        client.itemUse(multiplier);
    }

    /** Entity#getInputVector's length for the forward key while crouched, at {@code multiplier}. */
    private static double forwardInput(float multiplier) {
        Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(
                new Vec3(0.0D, 0.0D, 1.0D), multiplier, 0.3F);
        return modified.scale(0.1F).z;
    }
}
