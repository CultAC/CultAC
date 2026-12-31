package ac.cult.blocksim;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.ComponentPatch;
import ac.cult.blocksim.data.ComponentWireEncoding;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.ItemRegistry;
import ac.cult.blocksim.engine.SimItemStack;
import com.google.gson.JsonParser;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ComponentSharingTest {

    @Test void stackCopiesKeepLivePrototypesAndIndependentMutations() {
        var data = DataTables.defaults(); var items = new ItemRegistry(data);
        var prototype = items.defaults("minecraft:stone"); var visible = new AtomicReference<>(prototype);
        var patch = ComponentPatch.fromJson(JsonParser.parseString("{\"test:value\":{\"nested\":1}}").getAsJsonObject());
        var stack = new SimItemStack(items.stack("minecraft:stone", 1).definition(), 5, prototype, patch, visible::get);
        var wire = new ComponentWireEncoding(777, new byte[] {1, 2, 3}, Map.of()); stack.wirePatch(wire);
        var copy = stack.copy();
        assertNotSame(stack, copy); assertSame(stack.components(), copy.components());
        copy.count(3); assertEquals(5, stack.count()); assertSame(wire, copy.wirePatch());
        visible.set(prototype.with("test:prototype", JsonParser.parseString("3")));
        assertSame(visible.get(), stack.prototype()); assertSame(visible.get(), copy.prototype());
        assertSame(prototype, copy.capturedPrototype());
        copy.removeComponent("test:value");
        assertNull(copy.wirePatch()); assertSame(wire, stack.wirePatch());
        assertTrue(stack.components().has("test:value")); assertFalse(copy.components().has("test:value"));
        assertSame(SimItemStack.empty(), SimItemStack.empty().copy());
    }
}
