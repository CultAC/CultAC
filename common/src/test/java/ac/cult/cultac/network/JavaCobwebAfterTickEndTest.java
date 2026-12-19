package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The client handles a server block update between its ticks, after the last ended tick's
 * LivingEntity#aiStep ran applyEffectsFromBlocks: a cobweb placed into the player slows the move after the next one,
 * Entity#move consuming the multiplier the tick before set.
 */
class JavaCobwebAfterTickEndTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput STILL =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double SLOWED = (double) (0.98F * 0.2F) * (double) 0.1F;
    /** WebBlock#entityInside under Weaving. */
    private static final double STUCK = 0.5;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aCobwebHandledAfterTheTickEndSlowsTheMoveAfterTheNext(ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            var walk = webbed(f);
            PredictionResult free = f.tick(walk.next(SLOWED), true);
            assertExact(free);
            for (PredictionResult reality : free.getRealities())
                assertNull(reality.getSimulationContext().getRequiredCurrentMoveStuckSpeed(), describe(free));
            assertExact(f.tick(walk.stuck(SLOWED), true));
            assertExact(f.tick(walk.stuck(SLOWED), true));
            assertEquals(0, f.player.checkManager.getCheck(NoSlow.class).violations);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void walkingUnslowedOnTheMoveAfterTheUpdateFlagsNoSlow(ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            var walk = webbed(f);
            PredictionResult unslowed = f.tick(walk.next(WALK), true);
            assertTrue(f.player.checkManager.getCheck(NoSlow.class).violations > 0, describe(unslowed));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aTickEndWithoutMovementBeforeTheMoveStillFlagsAnUnslowedWalk(ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            var walk = webbedStanding(f);
            f.tickEnd();
            assertEquals(0, f.player.checkManager.getCheck(NoSlow.class).violations);
            f.input(FORWARD);
            PredictionResult unslowed = f.tick(walk.next(WALK), true);
            assertTrue(f.player.checkManager.getCheck(NoSlow.class).violations > 0, describe(unslowed));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aTickEndWithoutMovementAfterTheUpdateSlowsTheNextMove(ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            var walk = webbedStanding(f);
            f.tickEnd();
            f.input(FORWARD);
            assertExact(f.tick(walk.stuck(SLOWED), true));
            assertEquals(0, f.player.checkManager.getCheck(NoSlow.class).violations);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aSecondCobwebAfterATickEndWithoutMovementKeepsTheFirstSlowingTheNextMove(ClientVersion client)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            var walk = webbedStanding(f);
            f.tickEnd();
            web(f, BlockPos.containing(0.5, FLOOR_Y + 1, walk.z));
            f.input(FORWARD);
            assertExact(f.tick(walk.stuck(SLOWED), true));
            assertEquals(0, f.player.checkManager.getCheck(NoSlow.class).violations);
        }
    }

    /**
     * LocalPlayer#tick skips LivingEntity#aiStep before the level loads, so a tick end then sets no multiplier and the
     * first move after the load is unslowed; that move's own aiStep slows the one after it.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aTickEndBeforeTheLevelLoadsLeavesTheNextMoveUnslowed(ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            var walk = webbedStanding(f);
            f.player.packetStateData.playerLoadedIntoLevel = false;
            f.tickEnd();
            f.player.packetStateData.playerLoadedIntoLevel = true;
            f.input(FORWARD);
            assertExact(f.tick(walk.next(SLOWED), true));
            assertExact(f.tick(walk.stuck(SLOWED), true));
            assertEquals(0, f.player.checkManager.getCheck(NoSlow.class).violations);
        }
    }

    /**
     * A Weaving player walking +z through six ticks of a golden apple use in the offhand, then a cobweb the server
     * places into its feet, handled by the client after that tick's end.
     */
    private static Walk webbed(JavaTickFixture f) {
        return webbed(f, FORWARD, SLOWED);
    }

    /** As {@link #webbed(JavaTickFixture)}, the player standing still without input. */
    private static Walk webbedStanding(JavaTickFixture f) {
        return webbed(f, STILL, 0.0);
    }

    private static Walk webbed(JavaTickFixture f, ServerboundPlayerInput input, double move) {
        var walk = new Walk();
        f.player.compensatedEntities.getSelf().addPotionEffect(MovementEffect.WEAVING, 0);
        f.player.getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.SLOT_OFFHAND, ItemUtil.modelItems().stack("minecraft:golden_apple", 3));
        ItemUseTestSupport.use(f.player, Hand.OFF_HAND, 0);
        InputKeysTest.selfMetadata(f, WatchableIndexUtil.LIVING_ENTITY_FLAGS, (byte) 3);
        f.player.xRot = 0;
        f.place(new Vec3(0.5, FLOOR_Y, walk.z), new Vec3(0, -0.0784000015258789, 0));
        f.input(input);
        for (int tick = 0; tick < 6; tick++) assertExact(f.tick(walk.next(move), true));
        web(f, BlockPos.containing(0.5, FLOOR_Y, walk.z));
        return walk;
    }

    /** A cobweb the server places at {@code pos}, bound by a trailing ping the client answers. */
    private static void web(JavaTickFixture f, BlockPos pos) {
        f.player.compensatedWorld.queueServerBlockUpdate(
                pos.getX(), pos.getY(), pos.getZ(), BlockIds.COBWEB.defaultState(), f.player.sendTrailingTransaction());
        assertEquals(BlockIds.AIR.defaultState(), f.player.compensatedWorld.getBlockStateIdAt(pos));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertEquals(BlockIds.COBWEB.defaultState(), f.player.compensatedWorld.getBlockStateIdAt(pos));
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    /** A ground walk along +z at yaw 0 on stone: each move adds the carried velocity and the tick's input. */
    private static final class Walk {
        double z = -5.5;
        double velocity;

        Vec3 next(double input) {
            z += velocity + input;
            velocity = (velocity + input) * FRICTION;
            return new Vec3(0.5, FLOOR_Y, z);
        }

        /** Entity#move scales the move by the stuck multiplier and zeroes the velocity. */
        Vec3 stuck(double input) {
            z += (velocity + input) * STUCK;
            velocity = 0.0;
            return new Vec3(0.5, FLOOR_Y, z);
        }
    }
}
