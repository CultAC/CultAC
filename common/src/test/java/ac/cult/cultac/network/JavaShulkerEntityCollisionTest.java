package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Shulker#canBeCollidedWith admits every living shulker, so Entity#collide stops a player on its bounding box,
 * Shulker#makeBoundingBox: the closed box grown away from the attach face by Shulker#getPhysicalPeek of
 * currentPeekAmount, which Shulker#updatePeekAmount moves by 0.05F toward DATA_PEEK_ID * 0.01F each client tick.
 */
class JavaShulkerEntityCollisionTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FALL = 0.0784000015258789;
    // The x of a player whose box touches the shulker's side.
    private static final double BESIDE = 1.300000011920929;
    private static final int SHULKER = 100;
    private static final int PLAYER = 101;
    // A 1.21.4 client's offset from the shulker's position, the block centre the shulker sits on.
    private static final double X = 0.66393651849273;
    private static final double Z = 0.37791566111454;

    /** Shulker#sanitizeScale caps the scale at 3, so a scale 5 shulker's closed box is three blocks tall. */
    @Test
    void aShulkerScaledPastThreeIsThreeBlocksTall() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            scale(f, 5.0F);
            stand(f, FLOOR_Y + 3);
            PredictionResult still = f.tick(at(FLOOR_Y + 3), true);
            assertTrue(exact(still), describe(still));

            stand(f, FLOOR_Y + 5);
            PredictionResult hover = f.tick(at(FLOOR_Y + 5), true);
            assertFalse(exact(hover), describe(hover));
        }
    }

    /** A player beside an opening shulker rises by nothing the shulker does. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_3"})
    void aPlayerBesideAnOpeningShulkerIsNotLifted(ClientVersion version) throws Exception {
        for (int phase = 0; phase < 5; phase++) {
            try (var f = fixture(version)) {
                shulker(f);
                peek(f, 100);
                ticks(f, phase);
                f.place(new Vec3(BESIDE, FLOOR_Y, 0.5), new Vec3(0, -FALL, 0));
                f.player.lastOnGround = true;
                f.input(NONE);
                PredictionResult lifted = f.tick(new Vec3(BESIDE, FLOOR_Y + 0.05, 0.5), false);
                assertFalse(lifted.getFlags().isEmpty(), "phase " + phase + " " + describe(lifted));
            }
        }
    }

    /** Entity#collide sweeps the input too, so a player at rest against a shulker sprints along its side. */
    @Test
    void aSprintStartedAgainstAShulkerSlidesAlongIt() throws Exception {
        PredictionResult result = sprintAlongShulker(55.0F);
        assertTrue(exact(result) && result.getFlags().isEmpty(), describe(result));
    }

    @Test
    void aSidewaysSprintFacingAwayFromAShulkerIsFlagged() throws Exception {
        PredictionResult result = sprintAlongShulker(-55.0F);
        assertTrue(result.hasFlag(InputKeys.class), describe(result));
    }

    /** The first tick of a sprint facing {@code yaw} from rest against the shulker's side, moving along +z only. */
    private static PredictionResult sprintAlongShulker(float yaw) throws Exception {
        try (var f = fixture(ClientVersion.V_26_3)) {
            shulker(f);
            f.place(new Vec3(BESIDE, FLOOR_Y, 0.5), new Vec3(0, -FALL, 0));
            f.player.onGround = f.player.lastOnGround = true;
            f.player.xRot = yaw;
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD);
            double input = (double) 0.98F * (float) ((double) 0.1F * (1.0D + (double) 0.3F));
            double z = input * VanillaMath.cos(ClientVersion.V_26_3, yaw * 0.017453292f);
            return f.tick(new Vec3(BESIDE, FLOOR_Y, 0.5 + z), true);
        }
    }

    /**
     * Shulker#onPeekAmountChange lifts a player on the lid by each growth of Shulker#getPhysicalPeek, in the move of
     * that client tick or of the next, as ClientLevel#tickEntities ticks the shulker before or after the player.
     */
    @ParameterizedTest
    @CsvSource({"V_1_21_4,0", "V_1_21_11,0", "V_26_3,0", "V_1_21_4,1", "V_1_21_11,1", "V_26_3,1"})
    void anOpeningShulkerLiftsThePlayerOnItsLid(ClientVersion version, int later) throws Exception {
        try (var f = fixture(version)) {
            shulker(f);
            stand(f, FLOOR_Y + 1);
            peek(f, 100);
            float peek = 0.0F;
            for (int tick = 1; tick <= 22; tick++) {
                if (tick > later) peek = Math.min(peek + 0.05F, 1.0F);
                PredictionResult lifted = f.tick(at(FLOOR_Y + 1 + (double) physicalPeek(version, peek)), true);
                assertTrue(exact(lifted), "tick " + tick + " " + describe(lifted));
            }
        }
    }

    /** No Shulker#updatePeekAmount step grows the peek by more than 0.05F. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_3"})
    void anOpeningShulkerLiftsNoFurtherThanItsStep(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            shulker(f);
            stand(f, FLOOR_Y + 1);
            peek(f, 100);
            for (int step = 1; step <= 5; step++) {
                f.tick(at(FLOOR_Y + 1 + (double) physicalPeek(version, step * 0.05F)), true);
            }
            PredictionResult lifted = f.tick(at(FLOOR_Y + 1 + (double) physicalPeek(version, 0.5F)), true);
            assertFalse(lifted.getFlags().isEmpty(), describe(lifted));
        }
    }

    /** Unanswered, no step lifts the player past the open lid, a block above the closed one. */
    @ParameterizedTest
    @ValueSource(doubles = {0.005, 0.05, 0.5})
    void anUnansweredOpeningLiftsNoFurtherThanTheOpenLid(double rise) throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            shulker(f);
            stand(f, FLOOR_Y + 1);
            sendPeek(f, 100);
            double top = lift(f, 20);
            assertEquals(FLOOR_Y + 2, top);
            PredictionResult risen = f.tick(at(top + rise), true);
            assertFalse(risen.getFlags().isEmpty(), describe(risen));
        }
    }

    /** Unanswered, a step still lifts the player by its growth only, wherever in the opening the lid is. */
    @ParameterizedTest
    @ValueSource(ints = {1, 5, 10, 15, 19})
    void anUnansweredOpeningLiftsNoFurtherThanItsStep(int steps) throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            shulker(f);
            stand(f, FLOOR_Y + 1);
            sendPeek(f, 100);
            double top = lift(f, steps);
            PredictionResult lifted = f.tick(at(top + 0.1), true);
            assertFalse(lifted.getFlags().isEmpty(), describe(lifted));
        }
    }

    /** ClientLevel#tickEntities skips a shulker TickRateManager#isEntityFrozen reports, so its peek holds. */
    @Test
    void aFrozenShulkerHoldsItsPeek() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            peek(f, 100);
            ticks(f, 2);
            f.player.packetStateData.serverTicksFrozen = true;
            ticks(f, 30);
            double lid = FLOOR_Y + 1 + physicalPeek(0.1F);
            assertTop(f, lid);
            stand(f, lid);
            PredictionResult still = f.tick(at(lid), true);
            assertTrue(exact(still), describe(still));
            stand(f, FLOOR_Y + 2);
            PredictionResult hover = f.tick(at(FLOOR_Y + 2), true);
            assertFalse(exact(hover), describe(hover));
        }
    }

    /** TickRateManager#isEntityFrozen spares a player, so a shulker riding one keeps stepping its peek. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aShulkerRidingAPlayerStepsWhileFrozen(boolean self) throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            var entities = f.player.compensatedEntities;
            if (!self) entities.addEntity(PLAYER, EntityTypeIds.PLAYER, new Vec3(5.0, FLOOR_Y, 5.0), 0, 0, 0);
            PacketEntityShulker shulker = (PacketEntityShulker) entities.getEntity(SHULKER);
            shulker.mount(self ? entities.getSelf() : entities.getEntity(PLAYER));
            peek(f, 100);
            f.player.packetStateData.serverTicksFrozen = true;
            ticks(f, 10);
            float amount = 0.0F;
            for (int tick = 0; tick < 10; tick++) amount += 0.05F;
            SimpleCollisionBox closed = new SimpleCollisionBox(0.0, FLOOR_Y, 0.0, 1.0, FLOOR_Y + 1, 1.0);
            double grow = Math.max(physicalPeek(amount), physicalPeek(amount + 0.05F));
            assertEquals(FLOOR_Y + 1 + grow, shulker.boundingBox(closed).maxY);
        }
    }

    /** The shulker's scale attribute, handled by the client. */
    private static void scale(JavaTickFixture f, float scale) {
        var shulker = f.player.compensatedEntities.getEntity(SHULKER);
        shulker.onScale(scale);
        shulker.refreshDimensions(f.player);
    }

    private static SimpleCollisionBox box(double y) {
        return new SimpleCollisionBox(0.4, y, 0.4, 0.6, y + 0.1, 0.6);
    }

    private static JavaTickFixture legacyFixture() throws Exception {
        return fixture(ClientVersion.V_1_21_4);
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        return f;
    }

    /** A shulker attached to the floor below it, on the block centre (0.5, 0.5). */
    private static void shulker(JavaTickFixture f) {
        f.player.compensatedEntities.addEntity(SHULKER, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
        assertEquals(
                1, f.player.compensatedEntities.getEntity(SHULKER).getPossibleMovementCollisionBoxes().maxY - FLOOR_Y);
    }

    /** The server's DATA_PEEK_ID, handled by the client. */
    private static void peek(JavaTickFixture f, int peek) {
        f.pongThrough(sendPeek(f, peek));
    }

    /** The server's DATA_PEEK_ID and the ping after it; the ping's transaction. */
    private static int sendPeek(JavaTickFixture f, int peek) {
        int proof = f.player.lastTransactionSent.get() + 1;
        f.player.compensatedEntities.updateEntityMetadata(
                SHULKER,
                List.of(new EntityMetadata.Entry(WatchableIndexUtil.SHULKER_PEEK, (byte) peek, ByteBuffer.allocate(0))),
                proof);
        assertEquals(proof, f.player.sendTrailingTransaction());
        return proof;
    }

    private static void ticks(JavaTickFixture f, int ticks) {
        for (int tick = 0; tick < ticks; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** The animating shulker's box reaches {@code top} in the next move, and no higher. */
    private static void assertTop(JavaTickFixture f, double top) {
        assertTrue(f.player.compensatedWorld.hasOpenShulkerCollision(box(top - 0.09)), "the box reaches " + top);
        assertFalse(f.player.compensatedWorld.hasOpenShulkerCollision(box(top + 0.001)), "the box stops at " + top);
    }

    // Shulker#getPhysicalPeek on a 1.21.4 client.
    private static float physicalPeek(float peekAmount) {
        return physicalPeek(ClientVersion.V_1_21_4, peekAmount);
    }

    private static float physicalPeek(ClientVersion version, float peekAmount) {
        return 0.5F - VanillaMath.sin(version, (0.5F + peekAmount) * (float) Math.PI) * 0.5F;
    }

    /** The player on the ground at {@code y} after a grounded tick, LivingEntity#travel's gravity next. */
    private static void stand(JavaTickFixture f, double y) {
        f.place(at(y), new Vec3(0, -FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.input(NONE);
    }

    /** currentPeekAmount after {@code steps} steps of an opening. */
    private static float peekAfter(int steps) {
        float peek = 0.0F;
        for (int step = 0; step < steps; step++) peek += 0.05F;
        return Math.min(peek, 1.0F);
    }

    /** The lid lifts the player by {@code steps} steps; the y it then stands at. */
    private static double lift(JavaTickFixture f, int steps) {
        double top = FLOOR_Y + 1;
        for (int step = 1; step <= steps; step++) {
            top = FLOOR_Y + 1 + (double) physicalPeek(ClientVersion.V_1_21_11, peekAfter(step));
            PredictionResult lifted = f.tick(at(top), true);
            assertTrue(exact(lifted), "step " + step + " " + describe(lifted));
        }
        return top;
    }

    private static Vec3 at(double y) {
        return new Vec3(X, y, Z);
    }
}
