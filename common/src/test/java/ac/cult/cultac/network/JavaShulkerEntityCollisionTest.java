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
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ShulkerData;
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
    private static final double FALL = 0.0784000015258789;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD_RIGHT_JUMP =
            new ServerboundPlayerInput(true, false, false, true, true, false, false);
    // The x of a player whose box touches the shulker's side.
    private static final double BESIDE = 1.300000011920929;
    private static final int SHULKER = 100;
    private static final int PLAYER = 101;
    // A 1.21.4 client's offset from the shulker's position, the block centre the shulker sits on.
    private static final double X = 0.66393651849273;
    private static final double Z = 0.37791566111454;

    /**
     * A 1.21.4 client rides a closing shulker down: twenty client ticks after it handles DATA_PEEK_ID 0, its last
     * fall of the closing reaches the closed box, 0.0061528 below.
     */
    @Test
    void aPlayerRidingAClosingShulkerDownLandsOnItsClosedBox() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            peek(f, 100);
            ticks(f, 20);
            peek(f, 0);
            ticks(f, 20);
            stand(f, FLOOR_Y + 1.00615283846855);

            PredictionResult landing = f.tick(at(FLOOR_Y + 1), true);
            assertTrue(exact(landing), describe(landing));
        }
    }

    /**
     * Closing from DATA_PEEK_ID 100 to 30 takes fourteen Shulker#updatePeekAmount steps; each move's box reaches the
     * larger of the peeks before and after that tick's step.
     */
    @Test
    void aShulkerClosingToAPeekAnimatesEachStep() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            peek(f, 100);
            ticks(f, 20);
            peek(f, 30);
            assertTop(f, FLOOR_Y + 2);
            ticks(f, 13);
            assertTop(f, FLOOR_Y + 1 + physicalPeek(0.35F));
            ticks(f, 1);
            assertTrue(f.player.compensatedWorld.openShulkerBoxes.isEmpty(), "the lid rests at the peek");
        }
    }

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

    /** A scale 3 shulker opening from DATA_PEEK_ID 0 to 100 grows its box by three times each step's peek. */
    @Test
    void aScaledShulkerOpensOneStepAtATime() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            scale(f, 3.0F);
            peek(f, 100);
            ticks(f, 1);
            assertTop(f, FLOOR_Y + 3 + 3 * physicalPeek(0.1F));

            stand(f, FLOOR_Y + 4.5);
            PredictionResult hover = f.tick(at(FLOOR_Y + 4.5), true);
            assertFalse(exact(hover), describe(hover));
        }
    }

    /** Shulker#onPeekAmountChange pushes only while Shulker#getPhysicalPeek grows: opening, never closing. */
    @Test
    void onlyAnOpeningShulkerPushes() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            peek(f, 30);
            ticks(f, 6);
            peek(f, 100);
            assertTrue(f.player.compensatedWorld.openShulkerBoxes.stream().anyMatch(ShulkerData::canPushEntities));
            ticksToRest(f);
            peek(f, 30);
            assertFalse(f.player.compensatedWorld.openShulkerBoxes.isEmpty());
            assertTrue(f.player.compensatedWorld.openShulkerBoxes.stream().noneMatch(ShulkerData::canPushEntities));
        }
    }

    /**
     * A 1.21.11 client's packets, x - 1025, y - 35 and z - 1091: it jumps along the side of a shulker that opens to
     * DATA_PEEK_ID 30. Shulker#onPeekAmountChange moves only an entity inside the space the peek grows into, above the
     * closed box, so the jump's own velocity carries on whichever of the opening's ticks it falls in.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void aJumpBesideAnOpeningShulkerKeepsItsVelocity(int phase) throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            shulker(f);
            peek(f, 30);
            ticks(f, phase);
            Vec3 start = new Vec3(1.363819327798, FLOOR_Y, 0.2267065525057);
            Vec3 last = start.subtract(new Vec3(1.4334816469259, FLOOR_Y, 0.0286530094606));
            f.place(start, new Vec3(last.x * (0.6F * 0.91F), -FALL, last.z * (0.6F * 0.91F)));
            f.player.lastOnGround = true;
            f.input(FORWARD);
            f.player.xRot = 21.177135F;
            PredictionResult reached = f.tick(new Vec3(BESIDE, FLOOR_Y, 0.426226279754), true);
            assertTrue(exact(reached), describe(reached));
            f.input(FORWARD_JUMP);
            f.player.xRot = 21.84239F;
            PredictionResult jump = f.tick(new Vec3(BESIDE, FLOOR_Y + 0.41999998688697815, 0.6261297233684), false);
            assertTrue(exact(jump), describe(jump));
            f.input(FORWARD_RIGHT_JUMP);
            f.player.xRot = 20.95538F;
            PredictionResult rise = f.tick(new Vec3(BESIDE, FLOOR_Y + 0.7531999805212024, 0.743427393468), false);
            assertTrue(exact(rise), describe(rise));
            f.player.xRot = 13.548828F;
            PredictionResult next = f.tick(new Vec3(BESIDE, FLOOR_Y + 1.0013359791121424, 0.860604509927), false);
            assertTrue(exact(next), describe(next));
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

    /**
     * A jump off the lid in the client tick of the first step, which ClientLevel#tickEntities runs after the player: the
     * player is above the space the lid grows into, and the jump's velocity carries on.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_3"})
    void aJumpOffAShulkerThatStartsToOpenKeepsItsVelocity(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            shulker(f);
            stand(f, FLOOR_Y + 1);
            PredictionResult still = f.tick(at(FLOOR_Y + 1), true);
            assertTrue(exact(still), describe(still));
            peek(f, 100);
            f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));
            double y = FLOOR_Y + 1, velocity = 0.42F;
            for (int tick = 0; tick < 4; tick++) {
                y += velocity;
                PredictionResult jump = f.tick(at(y), false);
                assertTrue(exact(jump), "tick " + tick + " " + describe(jump));
                velocity = (velocity - 0.08D) * 0.98F;
            }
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

    /** Beside the lid, no step of an unanswered opening holds a player in the air. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPlayerBesideAnUnansweredOpeningCannotHover(boolean onGround) throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            shulker(f);
            sendPeek(f, 100);
            Vec3 hover = new Vec3(BESIDE + 0.01, FLOOR_Y + 1.3, Z);
            f.place(hover, Vec3.ZERO);
            f.player.onGround = f.player.lastOnGround = false;
            f.input(NONE);
            int held = 0;
            while (held < 5 && f.tick(hover, onGround).getFlags().isEmpty()) held++;
            assertTrue(held <= 1, "held for " + held + " ticks");
        }
    }

    /** Entity#collide stops a fast fall on the lid, which has moved the player by one step at most. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_3"})
    void aFastFallOntoAnOpeningShulkerEndsOnItsNextStep(ClientVersion version) throws Exception {
        for (double above : new double[] {0, 0.05, 0.3}) {
            try (var f = fixture(version)) {
                shulker(f);
                peek(f, 100);
                ticks(f, 5);
                f.place(at(FLOOR_Y + 1 + (double) physicalPeek(version, peekAfter(5))), new Vec3(0, -0.5, 0));
                f.player.onGround = f.player.lastOnGround = false;
                f.input(NONE);
                double step = FLOOR_Y + 1 + (double) physicalPeek(version, peekAfter(6));
                PredictionResult landing = f.tick(at(step + above), true);
                assertEquals(above == 0, landing.getFlags().isEmpty(), above + " " + describe(landing));
            }
        }
    }

    /** Shulker#getRawPeekAmount reads DATA_PEEK_ID as a signed byte. */
    @Test
    void aNegativePeekRaisesTheBox() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            peek(f, -56);
            assertEquals(13, ticksToRest(f));
            stand(f, FLOOR_Y + 1 + physicalPeek(-0.56F));
            PredictionResult still = f.tick(at(FLOOR_Y + 1 + physicalPeek(-0.56F)), true);
            assertTrue(exact(still), describe(still));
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

    /**
     * Mth#clamp in Shulker#updatePeekAmount returns its maximum when the minimum exceeds it. A step that grows
     * Shulker#getPhysicalPeek may push in the move after it, so an opening animates one tick past its last step.
     */
    @Test
    void peekStepsFollowMthClamp() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            peek(f, 100);
            assertEquals(21, ticksToRest(f));
            peek(f, 30);
            assertEquals(14, ticksToRest(f));
            peek(f, 127);
            assertEquals(20, ticksToRest(f));
            // 1.27F clamps to 1.0F, then rises by 0.05F steps to 1.1F.
            peek(f, 110);
            assertEquals(4, ticksToRest(f));
        }
    }

    /**
     * Below zero, Shulker#updatePeekAmount's rise clamps to 0.0F: one tick toward DATA_PEEK_ID -30 moves -0.56F to
     * 0.0F, and DATA_PEEK_ID -100 then takes twenty steps, each one growing Shulker#getPhysicalPeek.
     */
    @Test
    void aPeekRetargetedMidAnimationStepsFromWhereItIs() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            peek(f, -56);
            ticksToRest(f);
            peek(f, -30);
            ticks(f, 1);
            assertTop(f, FLOOR_Y + 1 + physicalPeek(-0.05F));
            peek(f, -100);
            ticks(f, 15);
            assertTrue(f.player.compensatedWorld.openShulkerBoxes.stream().anyMatch(ShulkerData::canPushEntities));
            assertEquals(6, ticksToRest(f));
            stand(f, FLOOR_Y + 2);
            PredictionResult still = f.tick(at(FLOOR_Y + 2), true);
            assertTrue(exact(still), describe(still));
        }
    }

    /** A shulker closing toward any peek below the one it holds never grows Shulker#getPhysicalPeek. */
    @Test
    void aShulkerRetargetedWhileClosingNeverPushes() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            peek(f, 100);
            ticksToRest(f);
            peek(f, 0);
            ticks(f, 4);
            peek(f, 30);
            assertNoPushUntilRest(f);

            peek(f, 0);
            ticksToRest(f);
            peek(f, 100);
            ticks(f, 10);
            peek(f, 30);
            ticks(f, 1);
            assertNoPushUntilRest(f);
        }
    }

    /** Until the client answers the ping after DATA_PEEK_ID, it may not have handled it, nor started stepping. */
    @Test
    void anUnansweredPeekKeepsTheShulkerAnimating() throws Exception {
        try (var f = legacyFixture()) {
            shulker(f);
            int proof = sendPeek(f, 100);
            ticks(f, 25);
            assertTop(f, FLOOR_Y + 2);
            assertTrue(f.player.compensatedWorld.openShulkerBoxes.stream().anyMatch(ShulkerData::canPushEntities));
            f.pongThrough(proof);
            assertEquals(21, ticksToRest(f));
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

    /**
     * A plugin's DATA_PEEK_ID of 127 opens the peek to 1.27, and 100 then closes it. Through 26.3
     * Shulker#updatePeekAmount caps a closing peek at 1, so it is fully open again after one tick; from 26.4
     * Mth#approach closes it by 0.05 a tick, over six.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aPeekPastFullyOpenClosesByItsVersionsStep(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            shulker(f);
            peek(f, 100);
            ticks(f, 20);
            double open = top(f);
            assertEquals(FLOOR_Y + 2, open, 1.0E-6);

            peek(f, 127);
            ticks(f, 6);
            double past = top(f);
            assertTrue(past < open - 0.1, "past " + past);

            peek(f, 100);
            ticks(f, 1);
            if (version == ClientVersion.V_26_4) {
                assertTrue(top(f) > past + 0.01 && top(f) < open - 0.05, "one tick " + top(f));
                ticks(f, 4);
                assertTrue(top(f) < open, "five ticks " + top(f));
                ticks(f, 1);
            }
            assertEquals(open, top(f));
        }
    }

    /** The top of the box the shulker has after the client tick that ended last. */
    private static double top(JavaTickFixture f) {
        PacketEntityShulker shulker = (PacketEntityShulker) f.player.compensatedEntities.getEntity(SHULKER);
        return shulker.tickedBoundingBox(shulker.getPossibleMovementCollisionBoxes().copy()).maxY;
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

    /** The client ticks until the shulker's box rests and no push is left to show. */
    private static int ticksToRest(JavaTickFixture f) {
        int ticks = 0;
        while (f.player.compensatedWorld.openShulkerBoxes.stream().anyMatch(ShulkerData::isAnimationActive)
                && ticks < 100) {
            ticks(f, 1);
            ticks++;
        }
        return ticks;
    }

    private static void assertNoPushUntilRest(JavaTickFixture f) {
        for (int tick = 0; !f.player.compensatedWorld.openShulkerBoxes.isEmpty(); tick++) {
            assertTrue(tick < 100, "the lid rests");
            assertTrue(f.player.compensatedWorld.openShulkerBoxes.stream().noneMatch(ShulkerData::canPushEntities));
            ticks(f, 1);
        }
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
