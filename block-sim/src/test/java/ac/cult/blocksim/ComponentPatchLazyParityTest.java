package ac.cult.blocksim;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.ComponentPatch;
import ac.cult.blocksim.data.ComponentWireEncoding;
import ac.cult.blocksim.data.Components;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.data.ItemRegistry;
import ac.cult.blocksim.data.nbt.NbtJson;
import ac.cult.blocksim.data.nbt.NbtValue;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ComponentPatchLazyParityTest {
    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Test
    void lazyFromNbtMatchesEagerComponentsAcrossValuesJsonIntegerIdentityAndWireEncodings() throws Exception {
        var items = new ItemRegistry(DataTables.defaults());
        var prototype = items.defaults("minecraft:diamond_sword");

        var food = new NbtValue.Compound(Map.of(
                "nutrition", new NbtValue.Numeric(NbtValue.Kind.INT, 4),
                "saturation", new NbtValue.Numeric(NbtValue.Kind.FLOAT, 0.0F)));
        var tooltip = new NbtValue.Compound(Map.of(
                "hide_tooltip", new NbtValue.Numeric(NbtValue.Kind.BYTE, (byte) 1),
                "hidden_components", new NbtValue.Sequence(List.of(new NbtValue.Text("minecraft:enchantments")))));
        var bundleItem = new NbtValue.Compound(Map.of(
                "id", new NbtValue.Text("minecraft:stone"),
                "count", new NbtValue.Numeric(NbtValue.Kind.INT, 2),
                "components", new NbtValue.Compound(Map.of(
                        "minecraft:repair_cost", new NbtValue.Numeric(NbtValue.Kind.INT, 5)))));
        var compound = new NbtValue.Compound(Map.of(
                "minecraft:damage", new NbtValue.Numeric(NbtValue.Kind.INT, 12),
                "minecraft:custom_name", new NbtValue.Text("Blade"),
                "minecraft:custom_data", new NbtValue.Compound(Map.of("tier", new NbtValue.Numeric(NbtValue.Kind.INT, 3))),
                "minecraft:food", food,
                "minecraft:tooltip_display", tooltip,
                "minecraft:bundle_contents", new NbtValue.Sequence(List.of(bundleItem)),
                "test:numeric_text", new NbtValue.Text("42"),
                "!minecraft:unbreakable", new NbtValue.Compound(Map.of())));
        var layouts = new NbtValue.Compound(Map.of(
                "minecraft:food", new NbtValue.Compound(Map.of(
                        "negative_zero", new NbtValue.Compound(Map.of(
                                "saturation", new NbtValue.Numeric(NbtValue.Kind.INT, 5)))))));

        var damageWire = new ComponentWireEncoding(774, new byte[] {12}, Map.of());
        var childRepairWire = new ComponentWireEncoding(774, new byte[] {5}, Map.of());
        var bundleWire = new ComponentWireEncoding(
                774, new byte[] {1, 2, 3}, Map.of("minecraft:item", Map.of(1, "minecraft:stone")),
                Map.of("0", Map.of("minecraft:repair_cost", childRepairWire)));
        var strayWire = new ComponentWireEncoding(774, new byte[] {99}, Map.of());
        var wireMap = Map.of(
                "minecraft:damage", damageWire,
                "minecraft:bundle_contents", bundleWire,
                "minecraft:unbreakable", strayWire,
                "minecraft:absent", strayWire);

        var lazyPatch = ComponentPatch.fromNbt(compound, layouts, wireMap);
        var lazy = lazyPatch.added();

        var eagerValues = new HashMap<String, JsonElement>();
        var eagerEncoded = new HashMap<String, NbtValue>();
        var eagerLayouts = new HashMap<String, NbtValue.Compound>();
        compound.values().forEach((key, value) -> {
            if (!key.startsWith("!")) {
                eagerValues.put(key, NbtJson.encode(value));
                eagerEncoded.put(key, value);
                if (layouts.values().get(key) instanceof NbtValue.Compound layout) eagerLayouts.put(key, layout);
            }
        });
        var eager = new Components(eagerValues, eagerEncoded, eagerLayouts).withWireEncodings(wireMap);

        // Non-JSON operations on lazy Components must not eagerly materialize the JSON cache.
        assertEquals(eager.keys(), lazy.keys());
        assertTrue(lazy.has("minecraft:damage"));
        assertFalse(lazy.has("minecraft:unbreakable"));
        assertEquals(12, lazy.integer("minecraft:damage", -1));
        assertEquals(-1, lazy.integer("minecraft:absent", -1));
        assertEquals(eager, lazy);
        assertEquals(lazy, eager);
        assertEquals(eager.hashCode(), lazy.hashCode());
        for (String key : eager.keys()) {
            assertTrue(lazy.sameValue(key, eager), key);
            assertTrue(eager.sameValue(key, lazy), key);
            assertSame(eager.wireEncoding(key), lazy.wireEncoding(key), key);
        }
        assertNull(lazy.wireEncoding("minecraft:unbreakable"));
        assertNull(lazy.wireEncoding("minecraft:absent"));
        assertFalse(lazy.sameValue("minecraft:custom_name", prototype));
        assertFalse(prototype.sameValue("minecraft:custom_name", lazy));
        assertTrue(lazy.sameValue("minecraft:absent", prototype));

        var overlaidLazy = lazyPatch.sanitized(prototype).applyToCapturedPrototype(prototype);
        var overlaidEager = new ComponentPatch(eager, Set.of("minecraft:unbreakable"))
                .sanitized(prototype)
                .applyToCapturedPrototype(prototype);
        assertEquals(12, overlaidLazy.integer("minecraft:damage", -1));
        assertEquals(overlaidEager.integer("minecraft:max_damage", -1), overlaidLazy.integer("minecraft:max_damage", -1));
        assertEquals(overlaidEager, overlaidLazy);
        assertEquals(overlaidEager.hashCode(), overlaidLazy.hashCode());
        assertNull(field(field(lazy, "values"), "cache"), "non-JSON reads must keep lazy cache empty");

        // Subset keeps laziness and preserves wire encodings.
        var subset = lazy.subset(Set.of("minecraft:damage", "minecraft:bundle_contents"));
        assertNull(field(field(subset, "values"), "cache"));
        assertSame(damageWire, subset.wireEncoding("minecraft:damage"));
        assertSame(bundleWire, subset.wireEncoding("minecraft:bundle_contents"));

        // Bundle child wire encodings attach directly when constructed via fromNbt.
        assertEquals(1, lazy.bundle().items().size());
        assertSame(childRepairWire, lazy.bundle().items().get(0).patch().added().wireEncoding("minecraft:repair_cost"));

        // JSON queries, negative-zero restoration, string-backed integer, and reflection Map equality.
        assertEquals(42, lazy.integer("test:numeric_text", -1));
        assertEquals(42, overlaidLazy.integer("test:numeric_text", -1));
        assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(ItemComponents.food(lazy).saturation()));
        assertEquals(JsonParser.parseString(eager.json()), JsonParser.parseString(lazy.json()));
        assertEquals(JsonParser.parseString(overlaidEager.json()), JsonParser.parseString(overlaidLazy.json()));
        for (String name : List.of("values", "encodedNbt", "layouts", "wireEncodings")) {
            assertEquals(field(eager, name), field(lazy, name), name);
            assertEquals(field(lazy, name), field(eager, name), name);
            assertEquals(field(overlaidEager, name), field(overlaidLazy, name), "overlay:" + name);
        }

        // get() returns a defensive copy that cannot mutate cached JSON.
        var copy = lazy.get("minecraft:custom_data");
        copy.getAsJsonObject().addProperty("tier", 99);
        assertEquals(3, lazy.get("minecraft:custom_data").getAsJsonObject().get("tier").getAsInt());
    }

    @Test
    void fromNbtValidatesNullLeavesAndComponentWireEncodingKeepsDefensiveCopies() {
        var nullNumeric = new NbtValue.Compound(Map.of("minecraft:damage", new NbtValue.Numeric(NbtValue.Kind.INT, null)));
        assertThrows(NullPointerException.class, () -> ComponentPatch.fromNbt(nullNumeric));
        var nullText = new NbtValue.Compound(Map.of("minecraft:custom_name", new NbtValue.Text(null)));
        assertThrows(NullPointerException.class, () -> ComponentPatch.fromNbt(nullText));

        byte[] raw = new byte[] {1, 2, 3};
        var refs = new HashMap<String, Map<Integer, String>>();
        var inner = new HashMap<Integer, String>();
        inner.put(7, "minecraft:sharpness");
        refs.put("minecraft:enchantment", inner);
        var wire = new ComponentWireEncoding(774, raw, refs);
        raw[0] = 99;
        inner.put(7, "minecraft:smite");
        refs.clear();
        assertArrayEquals(new byte[] {1, 2, 3}, wire.bytes());
        assertTrue(wire.matches(774, (reg, name) -> reg.equals("minecraft:enchantment") && name.equals("minecraft:sharpness") ? 7 : -1));
        byte[] exported = wire.bytes();
        exported[1] = 88;
        assertArrayEquals(new byte[] {1, 2, 3}, wire.bytes());

        // Adopting already-immutable maps preserves matches and contents.
        var immutableRefs = Map.of("minecraft:enchantment", Map.of(7, "minecraft:sharpness"));
        var adopted = ComponentWireEncoding.adopting(774, new byte[] {4, 5}, immutableRefs, Map.of());
        assertArrayEquals(new byte[] {4, 5}, adopted.bytes());
        assertTrue(adopted.matches(774, (reg, name) -> reg.equals("minecraft:enchantment") && name.equals("minecraft:sharpness") ? 7 : -1));
    }
}
