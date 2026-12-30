package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Speed;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Strafe;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A client may send use_item for its next use before it has handled the server's completion (entity event 9) of the use
 * it holds. Its Minecraft#handleKeybinds starts that use as soon as the completion ends the held one, so
 * LocalPlayer#modifyInput keeps scaling the keys by the use's multiplier. Such a client keeps a restarted consumable
 * slowing whatever the server answers; vanilla completes a use only on the server (LivingEntity#updateUsingItem),
 * so the item's use duration caps the restart, and LocalPlayer#canStartSprinting proves the use no longer slows a
 * sprint start.
 */
class ItemUseRestartBeforeCompletionTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SPRINT_KEY_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double SLOWED = (double) (0.98F * 0.2F) * (double) 0.1F;
    private static final double SPRINT = (double) 0.98F * (double) 0.13F;
    private static final double KNOCKBACK = 0.3;
    /** A knockback across, against and along the walk, as set_entity_motion sends them to a player on the floor. */
    private static final List<Vec3> KNOCKBACKS = List.of(
            new Vec3(KNOCKBACK, RESTING_Y, 0.0),
            new Vec3(0.0, RESTING_Y, -KNOCKBACK),
            new Vec3(0.0, RESTING_Y, KNOCKBACK));
    /** Shares of a knockback a client may take instead of all of it. */
    private static final double[] PART_TAKEN = {0.0, 0.5, 0.9};
    /** Item#getUseDuration of a golden apple: its consumable component's consume_seconds in ticks. */
    private static final int USE_DURATION = 32;

    private static final Vec3 GLIDE_FROM = new Vec3(8.5, FLOOR_Y + 40, 8.5);
    private static final Vec3 GLIDE_CARRIED = new Vec3(0.5, -0.1, 0.8);
    private static final int HORSE = 100;

    /** JavaTickFixture#useItem numbers its use_item sequences from 1; the first use here is sequence 0. */
    private int uses;

    @Test
    void aMealCanStartAfterACompletionThatOnlyPossiblyFilledThePlayer() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = afterUncertainMeal(f);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertExact(f, walk.next(SLOWED));
            assertFalse(f.player.clientItemUse.hasObligation());
            assertEquals(20, f.player.food);
            assertTrue(rejectsKeys(f.tick(walk.peek((WALK + SLOWED) / 2), true)));
        }
    }

    @Test
    void provenFullFoodRefusesTheNextMeal() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = afterUncertainMeal(f);
            ItemUseTestSupport.ackTrailingProof(f.player, ItemUseTestSupport.health(f.player, 20));
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertTrue(rejectsKeys(f.tick(walk.peek(SLOWED), true)));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void foodCorrectionAndCompletionApplyInClientOrder(boolean healthFirst) throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = afterUncertainMeal(f);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertExact(f, walk.next(SLOWED));
            // ClientboundSetHealth replaces FoodData. Event 9 can add the bread's five points
            // only if the client started it, and only a later health packet overwrites that result.
            if (healthFirst) ItemUseTestSupport.ackTrailingProof(f.player, ItemUseTestSupport.health(f.player, 15));
            handleCompletion(f, sendCompletion(f));
            if (!healthFirst) ItemUseTestSupport.ackTrailingProof(f.player, ItemUseTestSupport.health(f.player, 15));
            assertEquals(healthFirst ? 20 : 15, f.player.food);
            assertEquals(healthFirst, f.player.clientItemUse.possiblyFull());
            assertExact(f, walk.next(WALK));
            // Test the next meal independently of the unconfirmed hotbar stacks.
            f.selectHotbarSlot(2);
            ItemUseTestSupport.setOffhand(f.player, ItemUtil.modelItems().stack("minecraft:bread", 1));
            f.useItem(Hand.OFF_HAND, 0, 0);
            assertExact(f, walk.next(healthFirst ? WALK : SLOWED));
            assertEquals(!healthFirst, f.player.clientItemUse.hasObligation());
        }
    }

    @Test
    void fullFoodReceivedDuringEatingDoesNotEndTheUse() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = afterUncertainMeal(f);
            var health = ItemUseTestSupport.health(f.player, 20);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertExact(f, walk.next(SLOWED));
            ItemUseTestSupport.ackTrailingProof(f.player, health);
            assertFalse(f.player.clientItemUse.possiblyFull());
            // LivingEntity#updateUsingItem completes on the server only.
            for (int i = 0; i < USE_DURATION; i++) assertExact(f, walk.next(SLOWED));
            f.releaseUsingItem();
            // Some clients keep the slowdown for a bounded run of ticks after the use.
            for (int i = 0; i < 11; i++) assertExact(f, walk.next(SLOWED));
            assertTrue(rejectsKeys(f.tick(walk.peek(SLOWED), true)));
        }
    }

    @Test
    void retryAfterFullFoodCannotStillSlowByTheEarlierMeal() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = afterUncertainMeal(f);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertExact(f, walk.next(WALK));
            ItemUseTestSupport.ackTrailingProof(f.player, ItemUseTestSupport.health(f.player, 20));
            // The full client never began eating. Holding use retries after the four-tick click delay.
            for (int i = 1; i < 4; i++) assertExact(f, walk.next(WALK));
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertExact(f, walk.next(WALK));
            var result = f.tick(walk.peek(SLOWED), true);
            assertTrue(rejectsKeys(result), flags(result));
            assertFalse(f.player.clientItemUse.possiblyUsing());
        }
    }

    private static Walk afterUncertainMeal(JavaTickFixture f) {
        var walk = new Walk();
        f.player.xRot = 0;
        f.place(walk.peek(0), new Vec3(0, RESTING_Y, 0));
        f.player.food = 15;
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:milk_bucket", 1));
        storage.setItem(Inventory.HOTBAR_OFFSET + 1, ItemUtil.modelItems().stack("minecraft:bread", 3));
        // A metadata start can bind to either stack. Only the bread would fill the player.
        usingFlags(f, (byte) 1);
        f.input(FORWARD);
        assertExact(f, walk.next(SLOWED));
        handleCompletion(f, sendCompletion(f));
        assertTrue(f.player.clientItemUse.possiblyFull());
        for (int i = 0; i < 15; i++) assertExact(f, walk.next(WALK));
        f.selectHotbarSlot(1);
        return walk;
    }

    @Test
    void theRestartedUseSlowsTheKeysUntilTheClientHandlesTheServersAnswer() throws Exception {
        try (var f = new JavaTickFixture()) {
            slowedThroughTheServersAnswer(f);
        }
    }

    @Test
    void aRestartAnsweredManyTicksLaterSlowsTheKeysUntilTheClientHandlesTheAnswer() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            int restart = restart(f, walk, 1);
            for (int tick = 0; tick < 20; tick++) assertExact(f, walk.next(SLOWED));
            answer(f, restart, (byte) 3);
            assertExact(f, walk.next(SLOWED));
            assertNoFlags(f);
        }
    }

    /** The client may equally have handled the completion with its keys unslowed. */
    @Test
    void walkingUnslowedAfterTheCompletionStaysLegalDuringTheRestart() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            restart(f, walk, 1);
            assertExact(f, walk.next(WALK));
            assertNoFlags(f);
        }
    }

    /** A vanilla client sends use_item only after it handled the completion; nothing extends its keys' slowdown. */
    @Test
    void aVanillaOrderChainEatIsPredictedFromTheUseItAlone() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            slowedWalk(f, walk, Hand.OFF_HAND);
            int completion = sendCompletion(f);
            assertExact(f, walk.next(SLOWED));
            handleCompletion(f, completion);
            assertFalse(f.player.clientItemUse.restartsBeforeCompletion());
            assertExact(f, walk.next(WALK));
            int next = useItem(f, Hand.OFF_HAND);
            assertExact(f, walk.next(SLOWED));
            answer(f, next, (byte) 3);
            assertExact(f, walk.next(SLOWED));
            assertNoFlags(f);
        }
    }

    /** The cap counts the use duration as the server's LivingEntity#updateUsingItem counts it. */
    @Test
    void walkingAtTheUseSpeedOnceTheUseDurationHasPassedIsFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            int restart = restart(f, walk, 1);
            answer(f, restart, (byte) -1);
            for (int tick = 1; tick < USE_DURATION - 1; tick++) assertExact(f, walk.next(SLOWED));
            assertTrue(rejectsKeys(f.tick(walk.peek(SLOWED), true)));
        }
    }

    /** Once the server started the restarted use, the walking speed flags NoSlow as for a use held without a restart. */
    @Test
    void walkingAtTheWalkingSpeedWhileTheServerStartedUseIsHeldIsFlaggedAsWithoutARestart() throws Exception {
        String held;
        double heldViolations;
        uses = 0;
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            slowedWalk(f, walk, Hand.OFF_HAND);
            for (int tick = 0; tick < 3; tick++) assertExact(f, walk.next(SLOWED));
            held = flags(f.tick(walk.peek(WALK), true));
            heldViolations = f.player.checkManager.getCheck(NoSlow.class).violations;
        }
        uses = 0;
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            int restart = restart(f, walk, 1);
            answer(f, restart, (byte) 3);
            for (int tick = 0; tick < 2; tick++) assertExact(f, walk.next(SLOWED));
            assertEquals(held, flags(f.tick(walk.peek(WALK), true)));
            double violations = f.player.checkManager.getCheck(NoSlow.class).violations;
            assertTrue(violations > 0);
            assertEquals(heldViolations, violations);
        }
    }

    /** LivingEntity#travelFallFlying adds no keys, so the restart changes nothing a glide decides. */
    @ParameterizedTest
    @EnumSource(value = Phase.class, names = "COMPLETED")
    void aGlideDuringTheRestartIsJudgedAsWithoutIt(Phase phase) throws Exception {
        assertSameDecision(phase, (f, walk) -> {
            f.player
                    .getInventory()
                    .inventory
                    .getInventoryStorage()
                    .setItem(Inventory.SLOT_CHESTPLATE, OfflineCultTestBootstrap.item("minecraft:elytra"));
            f.place(GLIDE_FROM, GLIDE_CARRIED);
            f.command(PlayerCommandAction.START_FLYING_WITH_ELYTRA);
            assertTrue(f.player.isGliding);
            return f.tick(GLIDE_FROM.add(GLIDE_CARRIED.x, 0.0, GLIDE_CARRIED.z + 1.0), false);
        });
    }

    /** LocalPlayer#modifyInput leaves a passenger's keys unscaled, so the restart changes nothing a ride decides. */
    @ParameterizedTest
    @EnumSource(value = Phase.class, names = "COMPLETED")
    void aRideDuringTheRestartIsJudgedAsWithoutIt(Phase phase) throws Exception {
        assertSameDecision(phase, (f, walk) -> {
            Vec3 horseAt = new Vec3(0.5, FLOOR_Y, 3.5);
            f.place(horseAt.add(0, 1, 0), Vec3.ZERO);
            f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, horseAt, 0, 0, 0);
            ((PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE)).hasSaddle = true;
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            return f.rideTick(horseAt.add(0, 0, 1.0), true);
        });
    }

    /** Knockback replaces the velocity; the restart adds only the slowed keys to it. */
    @ParameterizedTest
    @EnumSource(value = Phase.class, names = {"COMPLETED", "LATE"})
    void underKnockbackTheRestartAddsOnlyTheSlowedInput(Phase phase) throws Exception {
        assertExact(afterRestart(
                phase, this::knockedBack, walk -> new Vec3(0.5 + KNOCKBACK, FLOOR_Y, walk.z + SLOWED), true));
        PredictionResult between = afterRestart(
                phase,
                this::knockedBack,
                walk -> new Vec3(0.5 + KNOCKBACK, FLOOR_Y, walk.z + (SLOWED + WALK) / 2),
                true);
        assertTrue(flagged(between), flags(between));
    }

    /** A client that takes the server's knockback in full and keeps the slowed keys passes AntiKB. */
    @ParameterizedTest
    @EnumSource(value = Phase.class, names = "COMPLETED")
    void aFullKnockbackWithTheSlowedKeysPassesAntiKb(Phase phase) throws Exception {
        for (Vec3 knockback : KNOCKBACKS) {
            assertKnockback(phase, knockback, walk -> knocked(walk, knockback, 1.0, SLOWED), false);
        }
    }

    /** Knockback the client did not take in full flags AntiKB, whichever input the restart allows it adds. */
    @ParameterizedTest
    @EnumSource(value = Phase.class, names = "COMPLETED")
    void aKnockbackTheClientDidNotTakeInFullFlagsAntiKb(Phase phase) throws Exception {
        for (Vec3 knockback : KNOCKBACKS) {
            for (double input : new double[] {SLOWED, WALK}) {
                for (double taken : PART_TAKEN) {
                    assertKnockback(phase, knockback, walk -> knocked(walk, knockback, taken, input), true);
                }
                assertKnockback(phase, knockback, walk -> walk.peek(input), true);
            }
        }
    }

    /**
     * The client releases and changes its slot before it has handled the completion, and takes a knockback sent before
     * that completion at the release tick: its restarted use slows the keys through all of it.
     */
    @Test
    void theRestartedUseSlowsTheKeysThroughAReleaseAndASlotChangeBeforeTheCompletionIsHandled() throws Exception {
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            var drift = new Drift();
            int completion = releaseBeforeTheCompletion(f, walk);
            walk.velocity = 0.0;
            assertExact(f, drift.knocked(walk.next(SLOWED)));
            assertExact(f, drift.next(walk.next(SLOWED)));
            f.selectHotbarSlot(1);
            assertExact(f, drift.next(walk.next(SLOWED)));
            handleCompletion(f, completion);
            for (int tick = 0; tick < 2; tick++) assertExact(f, drift.next(walk.next(SLOWED)));
            f.releaseUsingItem();
            for (int tick = 0; tick < 4; tick++) assertExact(f, drift.next(walk.next(SLOWED)));
            assertExact(f, drift.next(walk.next(WALK)));
            assertNoFlags(f);
            assertEquals(0, antiKb(f));
        }
    }

    @Test
    void sprintingAtTheSprintingSpeedAfterASprintStartDuringTheRestartIsPredicted() throws Exception {
        assertExact(afterRestart(this::sprinting, walk -> walk.peek(SPRINT), true));
    }

    /** Bedrock movement models its item use apart from LocalPlayer and counts no Java completion. */
    @Test
    void aBedrockPlayerStartsNoRestart() throws Exception {
        try (var f = new JavaTickFixture()) {
            slowedWalk(f, new Walk(), Hand.OFF_HAND);
            f.player.movementPlatform = MovementPlatform.BEDROCK;
            var packet = new ClientboundEntityEvent(f.player.entityID, (byte) 9);
            var event = ItemUseTestSupport.sendEvent(f.player, ClientboundPackets.ENTITY_EVENT, packet);
            f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            assertFalse(f.player.clientItemUse.restartsBeforeCompletion());
        }
    }

    /**
     * Six slowed ticks, the completion sent, the use_item received before the client handled it and one more slowed
     * tick, then the completion handled: three slowed ticks before the server's answer and one after its start.
     */
    private void slowedThroughTheServersAnswer(JavaTickFixture f) {
        var walk = new Walk();
        int restart = restart(f, walk, 1);
        for (int tick = 0; tick < 3; tick++) assertExact(f, walk.next(SLOWED));
        answer(f, restart, (byte) 3);
        assertExact(f, walk.next(SLOWED));
        assertNoFlags(f);
    }

    /**
     * A slowed walk, the completion sent, {@code useItems} use_item packets received before the client handles it and
     * one slowed tick, then the completion handled. Returns the last use_item's sequence.
     */
    private int restart(JavaTickFixture f, Walk walk, int useItems) {
        slowedWalk(f, walk, Hand.OFF_HAND);
        return restartAfterSlowedWalk(f, walk, Hand.OFF_HAND, useItems);
    }

    private int restartAfterSlowedWalk(JavaTickFixture f, Walk walk, Hand hand, int useItems) {
        int completion = sendCompletion(f);
        int last = -1;
        for (int i = 0; i < useItems; i++) last = useItem(f, hand);
        assertExact(f, walk.next(SLOWED));
        handleCompletion(f, completion);
        return last;
    }

    /** A player walking +z from rest at z -6 through six ticks of a golden apple use in {@code hand}. */
    private void slowedWalk(JavaTickFixture f, Walk walk, Hand hand) {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(hand == Hand.OFF_HAND ? Inventory.SLOT_OFFHAND : Inventory.HOTBAR_OFFSET, food());
        ItemUseTestSupport.use(f.player, hand, uses);
        usingFlags(f, hand == Hand.OFF_HAND ? (byte) 3 : (byte) 1);
        f.player.xRot = 0;
        f.place(new Vec3(0.5, FLOOR_Y, walk.z), new Vec3(0, -0.0784000015258789, 0));
        f.input(FORWARD);
        for (int tick = 0; tick < 6; tick++) assertExact(f, walk.next(SLOWED));
    }

    /** One tick to {@code to} in a fresh fixture, after a restart with one use_item and {@code setup}. */
    private PredictionResult afterRestart(
            BiConsumer<JavaTickFixture, Walk> setup, Function<Walk, Vec3> to, boolean onGround) throws Exception {
        return afterRestart(Phase.COMPLETED, setup, to, onGround);
    }

    /** One tick to {@code to} in a fresh fixture, after a restart left open at {@code phase} and {@code setup}. */
    private PredictionResult afterRestart(
            Phase phase, BiConsumer<JavaTickFixture, Walk> setup, Function<Walk, Vec3> to, boolean onGround)
            throws Exception {
        uses = 0;
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            openRestart(f, walk, phase);
            setup.accept(f, walk);
            return f.tick(to.apply(walk), onGround);
        }
    }

    /** Where in an open restart the next tick falls. */
    private enum Phase {
        /** Right after the client handled the completion. */
        COMPLETED,
        /** After the client handled the server's refusal of the restarted use_item. */
        REFUSED,
        /** After a release and a main-hand slot change. */
        RELEASED,
        /** After the refusal, two ticks before the use duration ends. */
        LATE
    }

    /** A restart with one use_item, left open at {@code phase} with every tick slowed. */
    private void openRestart(JavaTickFixture f, Walk walk, Phase phase) {
        int restart = restart(f, walk, 1);
        switch (phase) {
            case COMPLETED -> {}
            case REFUSED -> {
                answer(f, restart, (byte) -1);
                assertExact(f, walk.next(SLOWED));
            }
            case RELEASED -> {
                f.releaseUsingItem();
                f.selectHotbarSlot(1);
                assertExact(f, walk.next(SLOWED));
            }
            case LATE -> {
                answer(f, restart, (byte) -1);
                for (int tick = 2; tick < USE_DURATION - 2; tick++) assertExact(f, walk.next(SLOWED));
            }
        }
    }

    /** One tick to {@code to} after {@code knockback} at {@code phase}: AntiKB flags it, or it is predicted exactly. */
    private void assertKnockback(Phase phase, Vec3 knockback, Function<Walk, Vec3> to, boolean flags) throws Exception {
        uses = 0;
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            openRestart(f, walk, phase);
            f.pongThrough(f.velocity(knockback));
            PredictionResult result = f.tick(to.apply(walk), true);
            if (flags) {
                assertTrue(antiKb(f) > 0, phase + " " + knockback + " " + flags(result));
            } else {
                assertExact(result);
                assertEquals(0, antiKb(f), phase + " " + knockback + " " + flags(result));
            }
        }
    }

    /** A knockback replaces the velocity: {@code taken} of it and the keys' {@code input}. */
    private static Vec3 knocked(Walk walk, Vec3 knockback, double taken, double input) {
        return new Vec3(0.5 + taken * knockback.x, FLOOR_Y, walk.z + taken * knockback.z + input);
    }

    private static double antiKb(JavaTickFixture f) {
        return f.player.checkManager.getKnockbackHandler().violations;
    }

    /**
     * A main-hand restart whose completion the server sent after a knockback; the client takes one slowed tick, sends
     * RELEASE_USE_ITEM and handles the knockback, but not yet the completion. Returns the completion's ping.
     */
    private int releaseBeforeTheCompletion(JavaTickFixture f, Walk walk) {
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET + 1, sword());
        slowedWalk(f, walk, Hand.MAIN_HAND);
        int knockback = f.velocity(new Vec3(KNOCKBACK, RESTING_Y, 0.0));
        int completion = sendCompletion(f);
        useItem(f, Hand.MAIN_HAND);
        assertExact(f, walk.next(SLOWED));
        f.releaseUsingItem();
        f.pongThrough(knockback);
        return completion;
    }

    /**
     * One tick from {@code tick} in two fresh fixtures, after a completion the client handled without a restart and
     * with one left open at {@code phase}: both decide the same and flag.
     */
    private void assertSameDecision(Phase phase, BiFunction<JavaTickFixture, Walk, PredictionResult> tick)
            throws Exception {
        String without;
        uses = 0;
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            slowedWalk(f, walk, Hand.OFF_HAND);
            int completion = sendCompletion(f);
            assertExact(f, walk.next(SLOWED));
            handleCompletion(f, completion);
            without = flags(tick.apply(f, walk));
        }
        uses = 0;
        try (var f = new JavaTickFixture()) {
            var walk = new Walk();
            openRestart(f, walk, phase);
            PredictionResult with = tick.apply(f, walk);
            assertTrue(flagged(with), flags(with));
            // The ticks before a later phase carry into the tick's offset, not into the checks that flag it.
            if (phase == Phase.COMPLETED) assertEquals(without, flags(with));
            else assertEquals(checks(without), checks(flags(with)));
        }
    }

    /** The names of the checks a {@link #flags} text lists. */
    private static List<String> checks(String flags) {
        return Arrays.stream(flags.split(" "))
                .filter(word -> word.contains("="))
                .map(word -> word.substring(0, word.indexOf('=')))
                .toList();
    }

    private void knockedBack(JavaTickFixture f, Walk walk) {
        f.pongThrough(f.velocity(new Vec3(KNOCKBACK, RESTING_Y, 0.0)));
    }

    private void sprinting(JavaTickFixture f, Walk walk) {
        f.command(PlayerCommandAction.START_SPRINTING);
        f.input(SPRINT_KEY_FORWARD);
    }

    private int useItem(JavaTickFixture f, Hand hand) {
        f.useItem(hand, f.player.xRot, f.player.yRot);
        return ++uses;
    }

    /** Entity event 9 and its trailing ping, unanswered; the ping's id. */
    private static int sendCompletion(JavaTickFixture f) {
        var packet = new ClientboundEntityEvent(f.player.entityID, (byte) 9);
        var event = ItemUseTestSupport.sendEvent(f.player, ClientboundPackets.ENTITY_EVENT, packet);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        var ping = (ClientboundPing) event.writesAfter().getLast().packet();
        event.tasksAfter().forEach(Runnable::run);
        return ping.id();
    }

    private static void handleCompletion(JavaTickFixture f, int ping) {
        assertTrue(f.player.addTransactionResponse(ping));
        assertFalse(f.player.isClientUsingItem(), "still using after the completion");
    }

    /**
     * The server's answer to use_item {@code sequence}, handled by the client: the living flags {@code flags} when it
     * started the use (negative when it refused), then ServerGamePacketListenerImpl#handleUseItem's acknowledgement.
     */
    private static void answer(JavaTickFixture f, int sequence, byte flags) {
        if (flags >= 0) usingFlags(f, flags);
        var packet = new ClientboundBlockChangedAck(sequence);
        var event = ItemUseTestSupport.sendEvent(f.player, ClientboundPackets.BLOCK_CHANGED_ACK, packet);
        new BasePacketWorldReader().onBlockChangedAck(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void usingFlags(JavaTickFixture f, byte flags) {
        InputKeysTest.selfMetadata(f, WatchableIndexUtil.LIVING_ENTITY_FLAGS, flags);
    }

    private static SimItemStack food() {
        return ItemUtil.modelItems().stack("minecraft:golden_apple", 3);
    }

    private static SimItemStack sword() {
        return ItemUtil.modelItems().stack("minecraft:diamond_sword", 1);
    }

    private static void assertExact(JavaTickFixture f, Vec3 to) {
        assertExact(f.tick(to, true));
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), flags(result));
    }

    private static boolean flagged(PredictionResult result) {
        return !result.getFlags().isEmpty();
    }

    /**
     * The travel adds exactly the input of the reported keys; a move short of it flags InputKeys, and what is left of a
     * move flags Speed or Strafe.
     */
    private static boolean rejectsKeys(PredictionResult result) {
        return result.hasFlag(InputKeys.class) || result.hasFlag(Speed.class) || result.hasFlag(Strafe.class);
    }

    private static String flags(PredictionResult result) {
        StringBuilder text = new StringBuilder(describe(result));
        for (PredictionResult.Flag flag : result.getFlags()) {
            text.append(' ').append(flag.getCheck().getCheckName()).append('=').append(flag.getSeverity());
        }
        return text.toString();
    }

    private static void assertNoFlags(JavaTickFixture f) {
        assertEquals(0, f.player.checkManager.getCheck(Speed.class).violations);
        assertEquals(0, f.player.checkManager.getCheck(Strafe.class).violations);
        assertEquals(0, f.player.checkManager.getCheck(OffsetHandler.class).violations);
    }

    /** A ground walk along +z at yaw 0 on stone: each move adds the carried velocity and the tick's input. */
    private static final class Walk {
        double z = -6.0;
        double velocity;

        Vec3 next(double input) {
            z += velocity + input;
            velocity = (velocity + input) * FRICTION;
            return new Vec3(0.5, FLOOR_Y, z);
        }

        Vec3 peek(double input) {
            return new Vec3(0.5, FLOOR_Y, z + velocity + input);
        }
    }

    /** The x of a walk the knockback pushed across; the walk keeps the horizontal velocity above aiStep's cutoff. */
    private static final class Drift {
        double x = 0.5;
        double velocity;

        Vec3 knocked(Vec3 at) {
            x += KNOCKBACK;
            velocity = KNOCKBACK * FRICTION;
            return new Vec3(x, at.y, at.z);
        }

        Vec3 next(Vec3 at) {
            x += velocity;
            velocity *= FRICTION;
            return new Vec3(x, at.y, at.z);
        }
    }
}
