package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.data.*;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.shaded.vialib.api.minecraft.*;
import ac.cult.shaded.vialib.api.minecraft.data.*;
import ac.cult.shaded.vialib.api.minecraft.entitydata.EntityData;
import ac.cult.shaded.vialib.api.minecraft.entitydata.EntityDataType;
import ac.cult.shaded.vialib.api.minecraft.item.*;
import ac.cult.shaded.vialib.api.minecraft.item.data.*;
import ac.cult.shaded.vialib.api.minecraft.item.data.consumable.*;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.nbt.tag.*;
import ac.cult.shaded.vialib.util.Unit;
import io.netty.buffer.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;

class WireValueDecoderTest {
    private static PrivateCodecService decoder;

    @BeforeAll
    static void open() throws Exception {
        decoder = new PrivateCodecService();
    }

    @AfterAll
    static void close() {
        if (decoder != null) decoder.close();
    }

    private static WireValueDecoder.Registries names(ProtocolVersion version) {
        var data = ModelRegistryData.load(version);
        return new WireValueDecoder.Registries() {
            public String name(String registry, int id) {
                if (registry.equals("minecraft:enchantment")) {
                    assertEquals(0, id);
                    return "minecraft:efficiency";
                }
                if (registry.equals("minecraft:block_transformer")) {
                    assertEquals(0, id);
                    return "minecraft:axe";
                }
                if (registry.equals("minecraft:painting_variant")) {
                    assertEquals(0, id);
                    return "test:wide";
                }
                if (registry.equals("minecraft:trim_pattern")) {
                    assertEquals(0, id);
                    return "minecraft:sentry";
                }
                return data.registry(registry).name(id);
            }

            public int id(String registry, String name) {
                if (registry.equals("minecraft:enchantment")) {
                    assertEquals("minecraft:efficiency", name);
                    return 0;
                }
                if (registry.equals("minecraft:trim_pattern")) {
                    assertEquals("minecraft:sentry", name);
                    return 0;
                }
                return data.registry(registry).id(name);
            }
        };
    }

    @Test
    void adventureStateMatchersKeepOrderAndRepeatedNamesAcrossWireVersions() {
        var properties = new StatePropertyMatcher[] {
            new StatePropertyMatcher("axis", ac.cult.shaded.vialib.util.Either.left("x")),
            new StatePropertyMatcher("axis", ac.cult.shaded.vialib.util.Either.left("y"))
        };
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var names = names(version);
            var predicate = new BlockPredicate(null, properties, null);
            if (version.atLeast(ProtocolVersion.V1_21_5)) {
                int damage = ModelRegistryData.load(version)
                        .registry("minecraft:data_component_type")
                        .id("minecraft:damage");
                var exact = new StructuredData<?>[] {
                    data(types.structuredData().key(damage), 7, damage),
                    data(types.structuredData().key(damage), 8, damage)
                };
                predicate = new BlockPredicate(
                        null,
                        properties,
                        null,
                        new ac.cult.shaded.vialib.api.minecraft.data.predicate.DataComponentMatchers(
                                exact,
                                new ac.cult.shaded.vialib.api.minecraft.data.predicate.DataComponentPredicate[0]));
            }
            var value = new AdventureModePredicate(new BlockPredicate[] {predicate});
            for (String component : List.of("can_break", "can_place_on"))
                for (boolean creative : List.of(false, true)) {
                    int id = ModelRegistryData.load(version)
                            .registry("minecraft:data_component_type")
                            .id("minecraft:" + component);
                    var item = new StructuredItem(
                            names.id("minecraft:item", "minecraft:stone"),
                            1,
                            new StructuredDataContainer(new StructuredData[] {
                                data(types.structuredData().key(id), value, id)
                            }));
                    var input = Unpooled.buffer();
                    try {
                        (creative && version.atLeast(ProtocolVersion.V1_21_5)
                                        ? types.lengthPrefixedItem()
                                        : types.item())
                                .write(input, item);
                        var decoded = checkedItem(version, input, creative, names);
                        assertFalse(input.isReadable());
                        var detail = Unpooled.wrappedBuffer(decoded.componentLayouts());
                        try {
                            var layout = Types.COMPOUND_TAG.read(detail).getCompoundTag("minecraft:" + component);
                            var matchers = layout.getCompoundTag("states").getListTag("0", CompoundTag.class);
                            assertEquals(2, matchers.size());
                            assertEquals("axis", matchers.get(0).getString("name"));
                            assertEquals("x", matchers.get(0).getString("value"));
                            assertEquals("axis", matchers.get(1).getString("name"));
                            assertEquals("y", matchers.get(1).getString("value"));
                            if (version.atLeast(ProtocolVersion.V1_21_5)) {
                                var exact = layout.getCompoundTag("exact").getListTag("0", CompoundTag.class);
                                assertEquals(2, exact.size());
                                assertEquals("minecraft:damage", exact.get(0).getString("type"));
                                assertEquals(7, exact.get(0).getInt("value"));
                                assertEquals(8, exact.get(1).getInt("value"));
                            }
                        } finally {
                            detail.release();
                        }
                    } finally {
                        input.release();
                    }
                }
        }
    }

    @Test
    void versionedItemsPreserveConsumedComponentsTagsRemovalsAndNestedStacks() throws Exception {
        {
            for (var version : ProtocolVersion.values()) {
                var types = PrivateCodecService.types(version);
                var ids = ModelRegistryData.load(version).registry("minecraft:data_component_type");
                var names = names(version);
                String chain =
                        names.id("minecraft:item", "minecraft:chain") >= 0 ? "minecraft:chain" : "minecraft:iron_chain";
                String potion = names.id("minecraft:entity_type", "minecraft:potion") >= 0
                        ? "minecraft:potion"
                        : "minecraft:splash_potion";
                var enchantments = new Enchantments(true);
                enchantments.add(names.id("minecraft:enchantment", "minecraft:efficiency"), 3);
                var tag = new CompoundTag();
                tag.putInt("answer", 42);
                var blockData = new CompoundTag();
                blockData.putString("id", "minecraft:chest");
                var entityData = new CompoundTag();
                entityData.putString("id", potion);
                var samples = new HashMap<String, Object>();
                samples.put(
                        "tool",
                        new ToolProperties(
                                new ToolRule[] {
                                    new ToolRule(HolderSet.of("cult:mineable"), 5f, true),
                                    new ToolRule(HolderSet.of(new int[] {names.id("minecraft:block", chain)}), 3f, true)
                                },
                                2f,
                                1,
                                true));
                samples.put("food", new FoodProperties1_21_2(4, .6f, true));
                samples.put(
                        "consumable",
                        new Consumable1_21_2(
                                1.25f,
                                1,
                                Holder.of(names.id("minecraft:sound_event", "minecraft:entity.generic.eat")),
                                true,
                                new ConsumeEffect[0]));
                samples.put(
                        "equippable",
                        new Equippable(
                                1,
                                Holder.of(names.id("minecraft:sound_event", "minecraft:item.armor.equip_generic")),
                                null,
                                null,
                                HolderSet.of("cult:equippable"),
                                true,
                                false,
                                true));
                samples.put("glider", Unit.INSTANCE);
                samples.put("enchantments", enchantments);
                samples.put("use_cooldown", new UseCooldown(2f, "cult:cooldown"));
                samples.put("damage", 7);
                samples.put("max_damage", 99);
                samples.put("max_stack_size", 16);
                var nested = new StructuredDataContainer(new StructuredData[] {
                    data(
                            types.structuredData().key(ids.id("minecraft:creative_slot_lock")),
                            Unit.INSTANCE,
                            ids.id("minecraft:creative_slot_lock")),
                    data(
                            types.structuredData().key(ids.id("minecraft:map_post_processing")),
                            1,
                            ids.id("minecraft:map_post_processing")),
                    data(
                            types.structuredData().key(ids.id("minecraft:can_break")),
                            new AdventureModePredicate(new BlockPredicate[0]),
                            ids.id("minecraft:can_break")),
                    StructuredData.empty(
                            types.structuredData().key(ids.id("minecraft:max_stack_size")),
                            ids.id("minecraft:max_stack_size"))
                });
                samples.put(
                        "bundle_contents",
                        new Item[] {new StructuredItem(names.id("minecraft:item", chain), 2, nested)});
                var predicate = new AdventureModePredicate(
                        new BlockPredicate[] {new BlockPredicate(HolderSet.of("cult:allowed"), null, null)});
                samples.put("can_place_on", predicate);
                samples.put("can_break", predicate);
                samples.put(
                        "writable_book_content",
                        new WritableBook(new FilterableString[] {new FilterableString("page", null)}));
                samples.put("custom_data", tag);
                samples.put("block_state", new BlockStateProperties(Map.of("facing", "east")));
                samples.put("block_entity_data", blockData);
                samples.put("entity_data", entityData);
                samples.put("potion_contents", new PotionContents(null, 0x123456, new PotionEffect[0]));
                samples.put("dyed_color", new DyedColor(0x123456));
                samples.put("creative_slot_lock", Unit.INSTANCE);
                samples.put("map_post_processing", 0);
                samples.put("map_id", 123);
                samples.put("painting_variant", Holder.of(new PaintingVariant(4, 3, "test:asset")));
                int brick = names.id("minecraft:item", "minecraft:brick");
                samples.put(
                        "pot_decorations",
                        version.atLeast(ProtocolVersion.V26_3)
                                ? new PotDecorations26_3(
                                        new StructuredItemTemplate(brick, 1, new StructuredDataContainer()),
                                        null,
                                        null,
                                        null)
                                : new PotDecorations1_20_5(new int[] {brick}));
                for (String component : WireValueDecoder.PROJECTED_COMPONENTS) {
                    int id = ids.id("minecraft:" + component);
                    if (id < 0) continue; // This component did not exist in this wire schema.
                    var key = types.structuredData().key(id);
                    Object value = samples.get(component);
                    if (component.equals("block_transformer")) value = 0;
                    if (component.equals("block_entity_data") && key.type().getOutputClass() != CompoundTag.class)
                        value = new BlockEntityData(
                                names.id("minecraft:block_entity_type", "minecraft:chest"), blockData);
                    if (component.equals("entity_data") && key.type().getOutputClass() != CompoundTag.class)
                        value = new ac.cult.shaded.vialib.api.minecraft.item.data.EntityData(
                                names.id("minecraft:entity_type", potion), entityData);
                    assertNotNull(value, component);
                    var stack = new StructuredItem(
                            names.id("minecraft:item", "minecraft:stone"),
                            2,
                            new StructuredDataContainer(new StructuredData[] {data(key, value, id)}));
                    for (boolean creative : List.of(false, true)) {
                        var input = Unpooled.buffer();
                        try {
                            (creative && version.atLeast(ProtocolVersion.V1_21_5)
                                            ? types.lengthPrefixedItem()
                                            : types.item())
                                    .write(input, stack);
                            var decoded = checkedItem(version, input, creative, names);
                            if (!creative) {
                                var fixture = Path.of(
                                        System.getProperty("wireValueFixtures"), version.name(), component + ".nbt");
                                java.nio.file.Files.createDirectories(fixture.getParent());
                                java.nio.file.Files.write(fixture, decoded.components());
                            }
                            assertFalse(input.isReadable(), version + "/" + component);
                            assertEquals(stack.identifier(), decoded.id());
                            assertEquals(2, decoded.count());
                            var patch = Unpooled.wrappedBuffer(decoded.components());
                            try {
                                var nbt = Types.COMPOUND_TAG.read(patch);
                                assertNotNull(nbt.get("minecraft:" + component), version + "/" + component);
                                if (component.equals("tool")) {
                                    assertEquals(
                                            "#cult:mineable",
                                            nbt.getCompoundTag("minecraft:tool")
                                                    .getListTag("rules", CompoundTag.class)
                                                    .get(0)
                                                    .getString("blocks"));
                                    assertEquals(
                                            "minecraft:iron_chain",
                                            nbt.getCompoundTag("minecraft:tool")
                                                    .getListTag("rules", CompoundTag.class)
                                                    .get(1)
                                                    .getString("blocks"));
                                }
                                if (component.equals("entity_data"))
                                    assertEquals(
                                            "minecraft:splash_potion",
                                            nbt.getCompoundTag("minecraft:entity_data")
                                                    .getString("id"));
                                if (component.equals("bundle_contents"))
                                    assertEquals(
                                            "minecraft:iron_chain",
                                            nbt.getListTag("minecraft:bundle_contents", CompoundTag.class)
                                                    .get(0)
                                                    .getString("id"));
                                if (component.equals("can_place_on"))
                                    assertEquals(
                                            "#cult:allowed",
                                            nbt.getListTag("minecraft:can_place_on", CompoundTag.class)
                                                    .get(0)
                                                    .getString("blocks"));
                                if (component.equals("pot_decorations")) {
                                    var decorations = nbt.getCompoundTag("minecraft:pot_decorations");
                                    assertEquals(
                                            "minecraft:brick",
                                            decorations.getCompoundTag("back").getString("id"));
                                    assertEquals(
                                            version.atLeast(ProtocolVersion.V26_3)
                                                    ? Set.of("back")
                                                    : Set.of("back", "left", "right", "front"),
                                            decorations.keySet());
                                }
                                assertFalse(patch.isReadable());
                            } finally {
                                patch.release();
                            }
                        } catch (Throwable failure) {
                            throw new AssertionError(version + "/" + component, failure);
                        } finally {
                            input.release();
                        }
                    }
                    var removed =
                            new StructuredItem(stack.identifier(), 1, new StructuredDataContainer(new StructuredData[] {
                                StructuredData.empty(key, id)
                            }));
                    var input = Unpooled.buffer();
                    try {
                        types.item().write(input, removed);
                        var decoded = decoder.item(version, input, false, names);
                        var bytes = Unpooled.wrappedBuffer(decoded.components());
                        try {
                            assertNotNull(Types.COMPOUND_TAG.read(bytes).get("!minecraft:" + component));
                        } finally {
                            bytes.release();
                        }
                    } finally {
                        input.release();
                    }
                }
            }
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static StructuredData<?> data(StructuredDataKey key, Object value, int id) {
        return StructuredData.of(key, value, id);
    }

    @Test
    void metadataOfEveryLengthIsAnImmutableListInWireOrder() throws Exception {
        for (var version : ProtocolVersion.values()) {
            var byteType = field(PrivateCodecService.types(version).entityDataTypes(), "byteType");
            for (int count = 0; count <= 5; count++) {
                var entries = new ArrayList<EntityData>();
                for (int i = 0; i < count; i++) entries.add(new EntityData(10 + i, byteType, (byte) i));
                var input = Unpooled.buffer();
                try {
                    PrivateCodecService.types(version).entityDataList().write(input, entries);
                    var decoded = decoder.metadata(version, input, names(version));
                    assertEquals(count, decoded.size());
                    for (int i = 0; i < count; i++) {
                        assertEquals(10 + i, decoded.get(i).index());
                        assertEquals((byte) i, decoded.get(i).value());
                    }
                    assertSame(decoded, List.copyOf(decoded), version + " " + count);
                    assertEquals(List.copyOf(new ArrayList<>(decoded)).getClass(), decoded.getClass());
                    assertThrows(UnsupportedOperationException.class, () -> decoded.add(null));
                } finally {
                    input.release();
                }
            }
        }
    }

    private static EntityDataType field(Object value, String field) throws Exception {
        return (EntityDataType) value.getClass().getField(field).get(value);
    }

    private static byte[] varInt(int value) {
        var buffer = Unpooled.buffer();
        try {
            Wire.writeVarInt(buffer, value);
            return ByteBufUtil.getBytes(buffer);
        } finally {
            buffer.release();
        }
    }

    private static byte[] concat(byte[]... parts) {
        var output = new ByteArrayOutputStream();
        for (byte[] part : parts) output.writeBytes(part);
        return output.toByteArray();
    }

    private static int itemId(ProtocolVersion version, String name) {
        return ModelRegistryData.load(version).registry("minecraft:item").id(name);
    }

    private static int componentId(ProtocolVersion version, String name) {
        return ModelRegistryData.load(version)
                .registry("minecraft:data_component_type")
                .id(name);
    }

    /** Packet-level stack framing: amount, id, value components, removal markers. */
    private static byte[] stackItem(ProtocolVersion version, int component, byte[] payload, boolean lengthPrefixed) {
        byte[] value = lengthPrefixed
                ? concat(varInt(component), varInt(payload.length), payload)
                : concat(varInt(component), payload);
        return concat(varInt(1), varInt(itemId(version, "minecraft:stone")), varInt(1), varInt(0), value);
    }

    /** A chain of {@code levels} nested container stack items around an empty item. */
    private static byte[] containerChain(ProtocolVersion version, boolean lengthPrefixed, int levels) {
        var types = PrivateCodecService.types(version);
        int container = componentId(version, "minecraft:container");
        int stone = itemId(version, "minecraft:stone");
        boolean template = types.itemTemplate() != types.item();
        boolean optional = types.optionalItemTemplate() != types.itemTemplate();
        byte[] chain = template
                ? concat(varInt(stone), varInt(0), varInt(0), varInt(0)) // Empty 26.x sub-item template.
                : varInt(0); // Empty 1.20.5+ stack.
        for (int level = 1; level < levels; level++) {
            byte[] contents = concat(varInt(1), optional ? concat(varInt(1), chain) : chain);
            chain = template
                    ? concat(varInt(stone), varInt(1), varInt(1), varInt(0), varInt(container), contents)
                    : concat(varInt(1), varInt(stone), varInt(1), varInt(0), varInt(container), contents);
        }
        byte[] rootContents = concat(varInt(1), optional ? concat(varInt(1), chain) : chain);
        return stackItem(version, container, rootContents, lengthPrefixed);
    }

    @Test
    void structureGuardWalksBenignNestingExactly() {
        for (var version : ProtocolVersion.values()) {
            for (boolean creative : List.of(false, true)) {
                boolean lengthPrefixed = creative && version.atLeast(ProtocolVersion.V1_21_5);
                if (creative && !lengthPrefixed) continue;
                byte[] wire = containerChain(version, lengthPrefixed, 4);
                var guarded = Unpooled.wrappedBuffer(wire);
                try {
                    ItemStructureGuard.scanItemStack(
                            PrivateCodecService.types(version), version, guarded, lengthPrefixed);
                    assertEquals(wire.length, guarded.readerIndex(), version + " creative=" + creative);
                } finally {
                    guarded.release();
                }
                var input = Unpooled.wrappedBuffer(wire);
                try {
                    decoder.item(version, input, creative, names(version));
                    assertFalse(input.isReadable(), version + " creative=" + creative);
                } finally {
                    input.release();
                }
            }
        }
    }

    @Test
    void itemOnlyConsumesWhatItemConsumesAndFailsWhereItsStructureChecksFail() {
        for (var version : ProtocolVersion.values()) {
            byte[] plain = concat(varInt(3), varInt(itemId(version, "minecraft:stone")), varInt(0), varInt(0));
            byte[] damaged = stackItem(version, componentId(version, "minecraft:damage"), varInt(5), false);
            for (byte[] wire : List.of(varInt(0), plain, damaged, containerChain(version, false, 4))) {
                var whole = Unpooled.wrappedBuffer(wire, new byte[] {1, 2, 3});
                var stepped = Unpooled.wrappedBuffer(wire, new byte[] {1, 2, 3});
                try {
                    var expected = decoder.item(version, whole, false, names(version));
                    var read = decoder.itemOnly(version, stepped);
                    assertEquals(expected.id(), read.id(), version.toString());
                    assertEquals(expected.count(), read.count(), version.toString());
                    assertNull(read.components(), version.toString());
                    assertEquals(whole.readerIndex(), stepped.readerIndex(), version.toString());
                } finally {
                    whole.release();
                    stepped.release();
                }
                for (int length = 0; length < wire.length; length++) {
                    var cut = Unpooled.wrappedBuffer(wire, 0, length);
                    var cutAgain = Unpooled.wrappedBuffer(wire, 0, length);
                    var expected = assertThrows(
                            RuntimeException.class, () -> decoder.item(version, cut, false, names(version)));
                    var failure = assertThrows(RuntimeException.class, () -> decoder.itemOnly(version, cutAgain));
                    assertEquals(expected.getClass(), failure.getClass(), version.toString());
                    assertEquals(expected.getMessage(), failure.getMessage(), version.toString());
                }
            }
        }
    }

    @Test
    void largeTrimOverrideMapsAreRejectedBeforeMaterialization() {
        for (var version : ProtocolVersion.values()) {
            // 26.3 trim materials carry no overrides.
            if (version.atLeast(ProtocolVersion.V26_3)) continue;
            int trim = componentId(version, "minecraft:trim");
            int provides = componentId(version, "minecraft:provides_trim_material");
            for (boolean creative : List.of(false, true)) {
                boolean lengthPrefixed = creative && version.atLeast(ProtocolVersion.V1_21_5);
                if (creative && !lengthPrefixed) continue;
                for (int overrides : new int[] {2, 8192}) {
                    List<byte[]> stacks = new ArrayList<>();
                    stacks.add(stackItem(version, trim, trim(version, overrides), lengthPrefixed));
                    if (provides >= 0) {
                        byte[] material = trimMaterial(version, overrides);
                        if (!version.atLeast(ProtocolVersion.V26_1)) material = concat(new byte[] {1}, material);
                        stacks.add(stackItem(version, provides, material, lengthPrefixed));
                    }
                    for (byte[] stack : stacks) {
                        var input = Unpooled.wrappedBuffer(stack);
                        String what = version + " creative=" + creative + " overrides=" + overrides;
                        try {
                            if (overrides > ItemStructureGuard.MAX_TRIM_OVERRIDES) {
                                assertThrows(
                                        PacketResourceLimitException.class,
                                        () -> decoder.item(version, input, creative, names(version)),
                                        what);
                            } else {
                                decoder.item(version, input, creative, names(version));
                                assertFalse(input.isReadable(), what);
                            }
                        } finally {
                            input.release();
                        }
                    }
                }
            }
        }
    }

    /** A trim of a direct material with {@code overrides} armour overrides and a pattern by registry id. */
    private static byte[] trim(ProtocolVersion version, int overrides) {
        byte[] trim = concat(trimMaterial(version, overrides), varInt(1));
        return version.atLeast(ProtocolVersion.V1_21_5) ? trim : concat(trim, new byte[] {1});
    }

    /** A direct trim material holder with {@code overrides} armour overrides and an empty description. */
    private static byte[] trimMaterial(ProtocolVersion version, int overrides) {
        var out = Unpooled.buffer();
        try {
            Wire.writeVarInt(out, 0);
            Wire.writeString(out, "evil", 32767);
            if (!version.atLeast(ProtocolVersion.V1_21_5)) Wire.writeVarInt(out, itemId(version, "minecraft:stone"));
            if (!version.atLeast(ProtocolVersion.V1_21_4)) out.writeFloat(0.5f);
            Wire.writeVarInt(out, overrides);
            for (int i = 0; i < overrides; i++) {
                Wire.writeString(out, "%04x".formatted(i), 32767);
                Wire.writeString(out, "x", 32767);
            }
            out.writeBytes(new byte[] {8, 0, 0});
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }

    @Test
    void benignPaintingVariantsConsumeExactly() {
        for (var version : ProtocolVersion.values()) {
            int painting = componentId(version, "minecraft:painting/variant");
            if (painting < 0) continue;
            for (boolean creative : List.of(false, true)) {
                boolean lengthPrefixed = creative && version.atLeast(ProtocolVersion.V1_21_5);
                if (creative && !lengthPrefixed) continue;
                byte[] inline = concat(
                        varInt(0), // Inline holder.
                        varInt(4),
                        varInt(3),
                        varInt(10),
                        "test:asset".getBytes(StandardCharsets.UTF_8),
                        new byte[] {0, 0}); // No title or author.
                for (byte[] payload : List.of(inline, varInt(1))) { // Inline and registry reference.
                    var input = Unpooled.wrappedBuffer(stackItem(version, painting, payload, lengthPrefixed));
                    try {
                        decoder.item(version, input, creative, names(version));
                        assertFalse(input.isReadable(), version + " creative=" + creative);
                    } finally {
                        input.release();
                    }
                }
            }
        }
    }

    @Test
    void itemCostComponentsBeyondBudgetAreRejected() {
        for (var version : ProtocolVersion.values()) {
            var bomb = Unpooled.buffer();
            try {
                Wire.writeVarInt(bomb, itemId(version, "minecraft:stone"));
                Wire.writeVarInt(bomb, 1); // Costs allow non-positive amounts.
                Wire.writeVarInt(bomb, 100_000); // Component count beyond the per-item budget.
                assertThrows(
                        PacketResourceLimitException.class,
                        () -> decoder.itemCost(version, bomb, false, names(version)),
                        version.toString());
            } finally {
                bomb.release();
            }
            var benign = Unpooled.buffer();
            try {
                Wire.writeVarInt(benign, itemId(version, "minecraft:stone"));
                Wire.writeVarInt(benign, 1);
                Wire.writeVarInt(benign, 1);
                Wire.writeVarInt(benign, componentId(version, "minecraft:repair_cost"));
                Wire.writeVarInt(benign, 19);
                decoder.itemCost(version, benign, false, names(version));
                assertFalse(benign.isReadable(), version.toString());
            } finally {
                benign.release();
            }
        }
    }

    private static <T> WireValueDecoder.ItemReuse<T, WireValueDecoder.DecodedItem<T>> noReuse() {
        return new WireValueDecoder.ItemReuse<>() {
            public WireValueDecoder.DecodedItem<T> reuse(ByteBuf input) {
                return null;
            }

            public WireValueDecoder.DecodedItem<T> decoded(
                    WireValueDecoder.DecodedItem<T> value, ByteBuf input, int start, int end) {
                return value;
            }
        };
    }

    private static WireValueDecoder.ItemValue checkedItem(
            ProtocolVersion version, ByteBuf input, boolean creative, WireValueDecoder.Registries names) {
        int start = input.readerIndex();
        var original = decoder.item(version, input, creative, names);
        int end = input.readerIndex();
        input.readerIndex(start);
        var direct = decoder.item(version, input, creative, names, PortableNbtTest.MODEL);
        assertEquals(end, input.readerIndex());
        assertEquals(original.id(), direct.id());
        assertEquals(original.count(), direct.count());
        assertEquals(
                original.components() == null ? null : ac.cult.blocksim.data.nbt.BinaryNbt.read(original.components()),
                direct.components(),
                version + "/components");
        assertEquals(
                original.componentLayouts() == null
                        ? null
                        : ac.cult.blocksim.data.nbt.BinaryNbt.read(original.componentLayouts()),
                direct.componentLayouts(),
                version + "/layouts");
        for (var entry : original.componentEncodings().entrySet())
            assertArrayEquals(
                    entry.getValue().bytes(),
                    direct.componentEncodings().get(entry.getKey()).bytes());
        if (original.wirePatch() != null)
            assertArrayEquals(original.wirePatch().bytes(), direct.wirePatch().bytes());
        if (!creative) {
            input.readerIndex(start);
            var reused = decoder.item(version, input, names, PortableNbtTest.MODEL, noReuse());
            assertEquals(end, input.readerIndex());
            assertEquals(direct.components(), reused.components(), version + "/reused components");
            assertEquals(direct.componentLayouts(), reused.componentLayouts(), version + "/reused layouts");
            assertEquals(
                    direct.componentEncodings().keySet(),
                    reused.componentEncodings().keySet());
            for (var entry : direct.componentEncodings().entrySet())
                assertArrayEquals(
                        entry.getValue().bytes(),
                        reused.componentEncodings().get(entry.getKey()).bytes());
            if (direct.wirePatch() != null)
                assertArrayEquals(direct.wirePatch().bytes(), reused.wirePatch().bytes());
        }
        return original;
    }
}
