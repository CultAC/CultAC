package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.ItemUtil;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClientItemUseStateTest {
    @Test
    void completionRequiresTheSameOffhandStackObjectUntilTheNextEntityTick() {
        var state = new ClientItemUseState();
        var food = food();
        var offhand = new ClientItemUseState.Completions(
                List.of(new ClientItemUseState.Completion(Hand.OFF_HAND, 40)), false);
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        assertEquals(offhand, state.completions(hotbar(SimItemStack.EMPTY), food));
        var replacement = food.copy();
        assertEquals(
                new ClientItemUseState.Completions(List.of(), true),
                state.completions(hotbar(SimItemStack.EMPTY), replacement));
        state.prepare(0, 3, ClientVersion.V_1_21_2, SimItemStack.EMPTY, replacement, hotbar(SimItemStack.EMPTY));
        assertEquals(offhand, state.completions(hotbar(SimItemStack.EMPTY), replacement));
    }

    @Test
    void anyEqualHotbarStackCanComplete() {
        var state = new ClientItemUseState();
        var first = food();
        var second = food();
        var hotbar = List.of(first, second, first, first, first, first, first, first, first);
        state.start(Hand.MAIN_HAND, first, ClientItemUseState.duration(first), true);
        state.prepare(0, 3, ClientVersion.V_1_21_2, first, SimItemStack.EMPTY, hotbar);
        var completions = state.completions(hotbar, SimItemStack.EMPTY);
        assertFalse(completions.skipped());
        assertEquals(9, completions.completions().size());
        assertEquals(
                new ClientItemUseState.Completion(Hand.MAIN_HAND, 1),
                completions.completions().get(1));
        // An empty slot is a possible silent stop: completion may do nothing.
        var mixed = List.of(first, second, SimItemStack.EMPTY, first, first, first, first, first, first);
        state.prepare(1, 3, ClientVersion.V_1_21_2, first, SimItemStack.EMPTY, mixed);
        assertTrue(state.completions(mixed, SimItemStack.EMPTY).skipped());
    }

    @Test
    void anUnreportedSelectionCanCompleteAnyBoundSlot() {
        var state = new ClientItemUseState();
        var hotbar = new ArrayList<SimItemStack>();
        for (int slot = 0; slot < 9; slot++) hotbar.add(food());
        state.start(Hand.MAIN_HAND, hotbar.get(4), ClientItemUseState.duration(hotbar.get(4)), true);
        state.prepare(0, 3, ClientVersion.V_1_21_2, hotbar.get(4), SimItemStack.EMPTY, hotbar);
        var expected = new ArrayList<ClientItemUseState.Completion>();
        for (int slot = 0; slot < 9; slot++) expected.add(new ClientItemUseState.Completion(Hand.MAIN_HAND, slot));
        assertEquals(
                new ClientItemUseState.Completions(expected, false), state.completions(hotbar, SimItemStack.EMPTY));
    }

    @Test
    void uncertainStartRequiresNoSlowdown() {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.OFF_HAND, food, 32, false);
        var snapshot =
                state.prepare(0, 3, ClientVersion.V_1_21_2, SimItemStack.EMPTY, food, hotbar(SimItemStack.EMPTY));
        assertEquals(1, snapshot.legalMultiplier());
        assertFalse(snapshot.definitelyUsing());
        assertEquals(Hand.OFF_HAND, state.hand());
        assertFalse(snapshot.required());
    }

    @Test
    void equalStacksKeepOneCandidateEach() {
        var state = new ClientItemUseState();
        var hotbar = new ArrayList<SimItemStack>();
        for (int slot = 0; slot < 9; slot++) hotbar.add(food());
        state.start(Hand.MAIN_HAND, hotbar.getFirst(), 32, false);
        state.serverFlags(true, Hand.MAIN_HAND, hotbar.getFirst(), SimItemStack.EMPTY, hotbar);
        var expected = new ArrayList<ClientItemUseState.Completion>();
        for (int slot = 0; slot < 9; slot++) expected.add(new ClientItemUseState.Completion(Hand.MAIN_HAND, slot));
        for (int tick = 0; tick < 3; tick++) {
            var snapshot =
                    state.prepare(tick, 3, ClientVersion.V_1_21_2, hotbar.getFirst(), SimItemStack.EMPTY, hotbar);
            assertEquals(new ClientItemUseState.Snapshot(1, tick, 3, 0.2F, 0.2F, 0.2F, false, true, true), snapshot);
            assertEquals(
                    new ClientItemUseState.Completions(expected, false), state.completions(hotbar, SimItemStack.EMPTY));
            assertEquals(Hand.MAIN_HAND, state.hand());
            assertTrue(state.handKnown());
        }
    }

    @Test
    void throughOneTwentyOneFourAReleaseHandsOverTheStackTheLastEntityTickBound() {
        var state = new ClientItemUseState();
        var charged = trident(1);
        state.start(Hand.MAIN_HAND, charged, ClientItemUseState.duration(charged), true);
        // A number key selected an apple in the release tick's handleKeybinds, before the release.
        var releases = state.releases(ClientVersion.V_1_21_4, food(), SimItemStack.EMPTY);
        assertEquals(1, releases.size());
        assertEquals(Hand.MAIN_HAND, releases.getFirst().hand());
        assertEquals(1, riptide(releases.getFirst().stack()));
        // From 1.21.5 the release reads the hand again: an apple is not the same item, so nothing is released.
        assertEquals(List.of(), state.releases(ClientVersion.V_1_21_5, food(), SimItemStack.EMPTY));
    }

    @Test
    void fromOneTwentyOneFiveAReleaseHandsOverTheTridentTheHandHolds() {
        var state = new ClientItemUseState();
        var charged = trident(1);
        var held = trident(3);
        var hotbar = List.of(charged, held);
        state.start(Hand.MAIN_HAND, charged, ClientItemUseState.duration(charged), true);
        state.prepare(0, 1, ClientVersion.V_26_3, charged, SimItemStack.EMPTY, hotbar);
        assertEquals(
                List.of(new ClientItemUseState.Release(Hand.MAIN_HAND, held)),
                state.releases(ClientVersion.V_26_3, held, SimItemStack.EMPTY));
        // Through 1.21.4 an unreported selection leaves every trident the entity tick may have bound.
        state.prepare(1, 1, ClientVersion.V_1_21_4, charged, SimItemStack.EMPTY, hotbar);
        assertEquals(
                List.of(1, 3),
                state.releases(ClientVersion.V_1_21_4, held, SimItemStack.EMPTY).stream()
                        .map(release -> riptide(release.stack()))
                        .toList());
    }

    private static SimItemStack trident(int riptide) {
        var trident = ItemUtil.modelItems().stack("minecraft:trident", 1);
        trident.setComponent("minecraft:enchantments", CanonicalSnbt.parse("{'minecraft:riptide':" + riptide + "}"));
        return trident;
    }

    private static int riptide(SimItemStack stack) {
        return ItemUtil.enchantmentLevel(stack, "minecraft:riptide");
    }

    private static SimItemStack food() {
        return ItemUtil.modelItems().stack("minecraft:golden_apple", 1);
    }

    private static List<SimItemStack> hotbar(SimItemStack stack) {
        return Collections.nCopies(9, stack);
    }

    @Test
    void everySupportedClientKeepsConsumptionActiveUntilTheServerCompletion() {
        for (ClientVersion version : ClientVersion.values()) {
            if (version.isOlderThan(ClientVersion.V_1_21_2)) continue;
            var state = new ClientItemUseState();
            var food = food();
            state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
            for (int tick = 0; tick < 100; tick++) {
                var snapshot = state.prepare(tick, 4, version, SimItemStack.EMPTY, food, hotbar(SimItemStack.EMPTY));
                assertEquals(0.2F, snapshot.legalMultiplier(), 1e-6);
                assertTrue(snapshot.required());
                assertTrue(snapshot.definitelyUsing());
            }
            state.release(); // Player.handleEntityEvent(9), not a guessed client duration.
            assertFalse(state.prepare(100, 5, version, SimItemStack.EMPTY, food, hotbar(SimItemStack.EMPTY))
                    .required());
        }
    }

    @Test
    void unreportedDifferentItemCanStopLocallyWithoutForgivingTheUseObligation() {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.MAIN_HAND, food, ClientItemUseState.duration(food), true);
        var snapshot = state.prepare(
                0, 3, ClientVersion.V_1_21_2, food, SimItemStack.EMPTY, List.of(food, SimItemStack.EMPTY));
        assertEquals(1, snapshot.legalMultiplier());
        assertEquals(0.2F, snapshot.requiredMultiplier());
        assertTrue(snapshot.required());
        assertFalse(snapshot.definitelyUsing());
        // The silently stopped candidate survives after scroll restores the original slot.
        assertEquals(
                1,
                state.prepare(1, 3, ClientVersion.V_1_21_2, food, SimItemStack.EMPTY, hotbar(food))
                        .legalMultiplier());
    }

    @Test
    void sameItemSlotChangeOnlyClosesTheServerMainHandObligation() {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.MAIN_HAND, food, ClientItemUseState.duration(food), true);
        state.claimedSlotChanged(0);
        var snapshot = state.prepare(0, 3, ClientVersion.V_1_21_2, food, SimItemStack.EMPTY, hotbar(food));
        assertTrue(snapshot.definitelyUsing());
        assertEquals(0.2F, snapshot.legalMultiplier());
        assertFalse(snapshot.required());
    }

    @Test
    void aUseOfTheSameItemInTheNewSlotIsRequiredHoweverLongTheChangeWasAgo() {
        // Every hotbar slot holds the same food, so the client's use goes on through the change.
        for (int wait : new int[] {0, 1, 50, 150}) {
            var state = new ClientItemUseState();
            var food = food();
            state.start(Hand.MAIN_HAND, food, ClientItemUseState.duration(food), true);
            state.claimedSlotChanged(0);
            int tick = 0;
            for (; tick < wait; tick++)
                state.prepare(tick, 3, ClientVersion.V_1_21_11, food, SimItemStack.EMPTY, hotbar(food));
            state.start(Hand.MAIN_HAND, food, ClientItemUseState.duration(food), true);
            assertTrue(state.hasObligation(), wait + " ticks");
            assertTrue(state.prepare(tick, 3, ClientVersion.V_1_21_11, food, SimItemStack.EMPTY, hotbar(food))
                    .required());
        }
    }

    @Test
    void mainHandSlotChangesDoNotReleaseOffhandUse() {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        state.claimedSlotChanged(0);
        assertTrue(state.prepare(0, 3, ClientVersion.V_1_21_2, SimItemStack.EMPTY, food, hotbar(SimItemStack.EMPTY))
                .required());
    }

    @Test
    void repeatedMetadataDoesNotReplaceAnAlreadyActiveLocalHand() {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        state.serverFlags(true, Hand.MAIN_HAND, food, food, hotbar(food));
        assertEquals(Hand.OFF_HAND, state.hand());
        assertTrue(state.prepare(0, 3, ClientVersion.V_1_21_2, food, food, hotbar(food))
                .definitelyUsing());
    }

    @Test
    void sprintPermissionIsIndependentOfTheSpeedMultiplierAndVersion() {
        var food = food();
        food.components(food.components()
                .with(
                        "minecraft:use_effects",
                        JsonParser.parseString("{\"can_sprint\":true,\"speed_multiplier\":0.1}")));
        var state = new ClientItemUseState();
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        var modern = state.prepare(0, 1, ClientVersion.V_1_21_11, SimItemStack.EMPTY, food, hotbar(SimItemStack.EMPTY));
        assertTrue(modern.canSprint());
        assertEquals(0.1F, modern.legalMultiplier());
        var legacy = state.prepare(1, 1, ClientVersion.V_1_21_2, SimItemStack.EMPTY, food, hotbar(SimItemStack.EMPTY));
        assertFalse(legacy.canSprint());
        assertEquals(0.2F, legacy.legalMultiplier());
    }

    @Test
    void everyPossibleUseKeepsItsOwnMultiplier() {
        var spyglass = ItemUtil.modelItems().stack("minecraft:spyglass", 1);
        var bow = ItemUtil.modelItems().stack("minecraft:bow", 1);
        bow.components(
                bow.components().with("minecraft:use_effects", JsonParser.parseString("{\"speed_multiplier\":0.5}")));
        var hotbar = new ArrayList<>(Collections.nCopies(9, SimItemStack.EMPTY));
        hotbar.set(0, spyglass);
        hotbar.set(1, bow);
        var state = new ClientItemUseState();
        // Metadata starts the use of whichever hotbar stack the client selected; an empty slot may start none.
        state.serverFlags(true, Hand.MAIN_HAND, spyglass, SimItemStack.EMPTY, hotbar);
        var snapshot = state.prepare(0, 1, ClientVersion.V_1_21_11, bow, SimItemStack.EMPTY, hotbar);
        assertEquals(1, snapshot.legalMultiplier());
        assertEquals(0.2F, snapshot.slowestMultiplier());
        assertEquals(List.of(1.0F, 0.2F, 0.5F), snapshot.multipliers());
    }

    @Test
    void releaseAfterMovementCannotRetroactivelyClearTheTravelSnapshot() {
        var state = new ClientItemUseState();
        var food = food();
        state.start(Hand.OFF_HAND, food, ClientItemUseState.duration(food), true);
        var before = state.prepare(0, 1, ClientVersion.V_1_21_2, food, food, hotbar(food));
        state.release();
        assertSame(before, state.prepare(0, 2, ClientVersion.V_1_21_2, food, food, hotbar(food)));
        assertFalse(state.prepare(1, 2, ClientVersion.V_1_21_2, food, food, hotbar(food))
                .required());
    }

    @Test
    void brushCallbackCanReleaseWithoutSendingTheGameModeReleasePacket() {
        var brush = ItemUtil.modelItems().stack("minecraft:brush", 1);
        var state = new ClientItemUseState();
        state.start(Hand.OFF_HAND, brush, ClientItemUseState.duration(brush), true);
        var snapshot = state.prepare(0, 1, ClientVersion.V_1_21_2, food(), brush, hotbar(food()));
        assertEquals(1, snapshot.legalMultiplier());
        assertTrue(snapshot.required());
    }
}
