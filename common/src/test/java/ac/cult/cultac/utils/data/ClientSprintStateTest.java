package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import org.junit.jupiter.api.Test;

class ClientSprintStateTest {
    private static ClientSprintState sprinting() {
        ClientSprintState state = new ClientSprintState();
        // LocalPlayer#aiStep -> setSprinting(true), then START_SPRINTING.
        state.onClientTick(true);
        assertTrue(state.flag());
        assertTrue(state.modifier());
        return state;
    }

    @Test
    void restoringAnEarlierStateDropsLaterOutcomesButNotCertainEvents() {
        ClientSprintState state = sprinting();
        var server = new AttributeModifier("minecraft:sprinting", 3.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        state.onServerModifier(server);
        state.onAttack(ClientSprintState.AttackReset.POSSIBLE);
        state.onClientTick(true);
        state.onOutcomesAccepted(true, true);
        ClientSprintState.Outcomes tie = state.outcomes();
        // A move the engine later sets back from resolved the tie.
        state.onClientTick(true);
        state.onOutcomesAccepted(true, false);
        assertFalse(state.outcomeOpen());
        state.restore(tie);
        assertSame(server, state.heldModifier());
        assertTrue(state.canonicalPossible());

        // A server snapshot after the earlier state is certain and survives the restore.
        state.onServerModifier(CompensatedEntities.SPRINTING_SPEED_MODIFIER);
        state.restore(tie);
        assertSame(CompensatedEntities.SPRINTING_SPEED_MODIFIER, state.heldModifier());
        assertFalse(state.canonicalPossible());
    }

    @Test
    void restoringPastAPossibleAttackResetKeepsVanillasModifierPossible() {
        ClientSprintState state = sprinting();
        var server = new AttributeModifier("minecraft:sprinting", 3.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        state.onServerModifier(server);
        ClientSprintState.Outcomes anchor = state.outcomes();
        state.onAttack(ClientSprintState.AttackReset.POSSIBLE);
        state.onClientTick(true);
        state.onOutcomesAccepted(true, false);
        assertFalse(state.outcomeOpen());
        // The teleport does not undo the attack's reset, which aiStep may have followed with vanilla's modifier.
        state.restore(anchor);
        assertSame(server, state.heldModifier());
        assertTrue(state.canonicalPossible());

        // This tick's own possible reset keeps deciding its candidates by their damping.
        state.onServerModifier(server);
        anchor = state.outcomes();
        state.onAttack(ClientSprintState.AttackReset.POSSIBLE);
        state.onClientTick(true);
        state.restore(anchor);
        assertTrue(state.resetOutcomePending());
        assertFalse(state.canonicalPossible());
        // Set back without a committed candidate, the reset stays undecided.
        state.settleReset();
        assertTrue(state.canonicalPossible());
        assertFalse(state.resetOutcomePending());
    }

    @Test
    void restoringAnAnchorOlderThanACertainEventReturnsToThatEvent() {
        ClientSprintState state = sprinting();
        var server = new AttributeModifier("minecraft:sprinting", 3.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        state.onServerModifier(server);
        ClientSprintState.Outcomes anchor = state.outcomes();
        state.onServerModifier(server);
        state.onAttack(ClientSprintState.AttackReset.POSSIBLE);
        state.onClientTick(true);
        state.onOutcomesAccepted(false, true);
        assertFalse(state.canonicalPossible());
        state.restore(anchor);
        assertSame(server, state.heldModifier());
        assertTrue(state.canonicalPossible());

        // The certain event itself stays.
        anchor = state.outcomes();
        var other = new AttributeModifier("minecraft:sprinting", 1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        state.onServerModifier(other);
        state.restore(anchor);
        assertSame(other, state.heldModifier());
        assertFalse(state.canonicalPossible());
    }

    @Test
    void attackThatCannotResetSprintKeepsDesyncedModifier() {
        ClientSprintState state = sprinting();
        state.onServerModifier(null);
        state.onClientTick(true);
        // A mob hit or a weak hit never reaches Player#causeExtraKnockback's setSprinting(false).
        state.onAttack(ClientSprintState.AttackReset.NONE);
        state.onClientTick(true);
        assertTrue(state.flag());
        assertFalse(state.modifier());
    }
}
