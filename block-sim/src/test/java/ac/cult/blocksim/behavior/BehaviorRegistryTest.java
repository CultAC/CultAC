package ac.cult.blocksim.behavior;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BehaviorRegistryTest {
    @Test void resolveEachAncestryOnceInDeclarationOrderWithinOneRegistry() {
        var families = Map.of("Child", "child", "Base", "base");
        var visited = new ArrayList<String>();
        var resolve = BehaviorRegistry.byHierarchy(type -> {
            visited.add(type);
            return families.get(type);
        }, "none");

        assertEquals("child", resolve.apply("Concrete,Child,Base"));
        assertEquals("child", resolve.apply(new String("Concrete,Child,Base")));
        assertEquals("base", resolve.apply("Concrete,Base"));
        assertEquals("none", resolve.apply("Unknown"));
        assertEquals("none", resolve.apply("Unknown"));
        assertEquals(List.of("Concrete", "Child", "Concrete", "Base", "Unknown"), visited);

        var independent = BehaviorRegistry.byHierarchy(Map.of("Base", "other")::get, null);
        assertEquals("other", independent.apply("Concrete,Child,Base"));
        assertNull(independent.apply("Unknown"));
    }
}
