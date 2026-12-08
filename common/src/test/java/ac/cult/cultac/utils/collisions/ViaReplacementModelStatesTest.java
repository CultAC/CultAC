package ac.cult.cultac.utils.collisions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelBlockStates;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import java.util.BitSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * A host's ViaVersion that does not know the model translates among the states of the newest protocol it knows; the
 * replacements it gives an older client are carried to the model's states of the same name.
 */
class ViaReplacementModelStatesTest {
    @Test
    void aReplacementFoundAmong26_3StatesIsKeyedByItsModelStates() {
        var base = ModelRegistryData.load(ProtocolVersion.V26_3);
        var states = ModelBlockStates.load(ProtocolVersion.V26_3, ProtocolVersion.MODEL);
        var registry = DataTables.defaults().registry();
        int honey = base.blockStateId("minecraft:honey_block");
        int slime = base.blockStateId("minecraft:slime_block");
        int modelHoney = registry.block("minecraft:honey_block").defaultState();
        int modelSlime = registry.block("minecraft:slime_block").defaultState();
        // 26.4 put new states before these blocks, so their numbers differ between the two registries.
        assertNotEquals(honey, modelHoney);
        assertNotEquals(slime, modelSlime);

        // A client that has every 26.3 state but honey, which it is sent as slime.
        BitSet represented = new BitSet();
        represented.set(0, states.sourceCount());
        represented.clear(honey);
        var mappings = ViaClientBlockShapeMappings.replacements(
                states.sourceCount(),
                represented,
                state -> state == honey ? slime : state,
                state -> state,
                states::toModel);

        assertEquals(Set.of(modelHoney), mappings.replacements().keySet());
        assertEquals(modelSlime, mappings.replacements().get(modelHoney).stateId());
        assertEquals(Set.of(registry.blockIndex(modelHoney)), mappings.needsReplacementMaterials());
    }

    @Test
    void aHostThatKnowsTheModelKeepsItsOwnStateNumbers() {
        var registry = DataTables.defaults().registry();
        int honey = registry.block("minecraft:honey_block").defaultState();
        int slime = registry.block("minecraft:slime_block").defaultState();
        BitSet represented = new BitSet();
        represented.set(0, registry.stateCount());
        represented.clear(honey);
        var mappings = ViaClientBlockShapeMappings.replacements(
                registry.stateCount(),
                represented,
                state -> state == honey ? slime : state,
                state -> state,
                state -> state);

        assertEquals(Set.of(honey), mappings.replacements().keySet());
        assertEquals(slime, mappings.replacements().get(honey).stateId());
    }

    @Test
    void aStateTheClientCannotBeSentNeedsAReplacementButGetsNone() {
        var registry = DataTables.defaults().registry();
        int honey = registry.block("minecraft:honey_block").defaultState();
        BitSet represented = new BitSet();
        represented.set(0, registry.stateCount());
        represented.clear(honey);
        var mappings = ViaClientBlockShapeMappings.replacements(
                registry.stateCount(),
                represented,
                state -> state == honey ? -1 : state,
                state -> state,
                state -> state);

        assertEquals(Set.of(), mappings.replacements().keySet());
        assertEquals(Set.of(registry.blockIndex(honey)), mappings.needsReplacementMaterials());
    }
}
