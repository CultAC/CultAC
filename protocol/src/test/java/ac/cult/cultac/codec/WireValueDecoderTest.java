package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.nbt.BinaryNbt;
import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.data.*;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.shaded.vialib.api.minecraft.*;
import ac.cult.shaded.vialib.api.minecraft.data.*;
import ac.cult.shaded.vialib.api.minecraft.data.predicate.DataComponentMatchers;
import ac.cult.shaded.vialib.api.minecraft.data.predicate.DataComponentPredicate;
import ac.cult.shaded.vialib.api.minecraft.entitydata.EntityData;
import ac.cult.shaded.vialib.api.minecraft.entitydata.EntityDataType;
import ac.cult.shaded.vialib.api.minecraft.item.*;
import ac.cult.shaded.vialib.api.minecraft.item.data.*;
import ac.cult.shaded.vialib.api.minecraft.item.data.consumable.*;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.nbt.tag.*;
import ac.cult.shaded.vialib.util.Either;
import ac.cult.shaded.vialib.util.Unit;
import io.netty.buffer.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
    void completePatchesRetainOpaqueValuesAndEveryRemovalAcrossWireVersions() {
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var ids = ModelRegistryData.load(version).registry("minecraft:data_component_type");
            var names = names(version);
            var entries = new ArrayList<StructuredData<?>>();
            // Components the movement/action engine does not inspect still affect stack identity.
            for (String name : List.of(
                    "repair_cost", "custom_name", "lore", "enchantment_glint_override", "intangible_projectile")) {
                int id = ids.id("minecraft:" + name);
                Object value = switch (name) {
                    case "repair_cost" -> 19;
                    case "enchantment_glint_override" -> true;
                    case "intangible_projectile" -> null;
                    case "lore" -> new ac.cult.shaded.vialib.nbt.tag.Tag[] {new StringTag("opaque lore")};
                    default -> new StringTag("opaque name");
                };
                entries.add(data(types.structuredData().key(id), value, id));
            }
            for (int id = 0; id < ids.size(); id++) {
                String name = ids.name(id);
                if (Set.of(
                                "minecraft:repair_cost",
                                "minecraft:custom_name",
                                "minecraft:lore",
                                "minecraft:enchantment_glint_override",
                                "minecraft:intangible_projectile")
                        .contains(name)) continue;
                var key = types.structuredData().key(id);
                assertNotNull(key, version + "/" + name);
                entries.add(StructuredData.empty(key, id));
            }
            var nested = new StructuredItem(
                    names.id("minecraft:item", "minecraft:stone"),
                    2,
                    new StructuredDataContainer(entries.toArray(StructuredData[]::new)));
            var outer = new ArrayList<StructuredData<?>>();
            for (String name : List.of(
                    "bundle_contents", "container", "charged_projectiles", "use_remainder", "sulfur_cube_content")) {
                int id = ids.id("minecraft:" + name);
                if (id < 0) continue;
                Object value = switch (name) {
                    case "use_remainder", "sulfur_cube_content" -> nested;
                    case "container" ->
                        version.atLeast(ProtocolVersion.V26_1)
                                ? new Item[] {null, nested, null}
                                : new Item[] {StructuredItem.empty(), nested, StructuredItem.empty()};
                    default -> new Item[] {nested};
                };
                outer.add(data(types.structuredData().key(id), value, id));
            }
            for (boolean creative : List.of(false, true)) {
                var input = Unpooled.buffer();
                try {
                    var item = new StructuredItem(
                            names.id("minecraft:item", "minecraft:stone"),
                            3,
                            new StructuredDataContainer(outer.toArray(StructuredData[]::new)));
                    (creative && version.atLeast(ProtocolVersion.V1_21_5) ? types.lengthPrefixedItem() : types.item())
                            .write(input, item);
                    var result = checkedItem(version, input, creative, names);
                    assertFalse(input.isReadable());
                    var layoutBytes = result.componentLayouts();
                    assertNotNull(layoutBytes);
                    byte layoutStart = layoutBytes[0];
                    layoutBytes[0] = 0;
                    assertEquals(layoutStart, result.componentLayouts()[0], "Result owns layout bytes");
                    var layouts = Unpooled.wrappedBuffer(result.componentLayouts());
                    try {
                        assertEquals(
                                3,
                                Types.COMPOUND_TAG
                                        .read(layouts)
                                        .getCompoundTag("minecraft:container")
                                        .getInt("slots"),
                                "Trailing optional slots survive the persistent component encoding");
                        assertFalse(layouts.isReadable());
                    } finally {
                        layouts.release();
                    }
                    var encoded = result.components();
                    byte original = encoded[0];
                    encoded[0] = 0;
                    assertEquals(original, result.components()[0], "Result owns its bytes");
                    var buffer = Unpooled.wrappedBuffer(result.components());
                    try {
                        var patch = Types.COMPOUND_TAG.read(buffer);
                        for (var entry : outer) {
                            String name = entry.key().identifier();
                            CompoundTag child = switch (name) {
                                case "container" ->
                                    patch.getListTag("minecraft:" + name, CompoundTag.class)
                                            .get(0)
                                            .getCompoundTag("item");
                                case "use_remainder", "sulfur_cube_content" ->
                                    patch.getCompoundTag("minecraft:" + name);
                                default ->
                                    patch.getListTag("minecraft:" + name, CompoundTag.class)
                                            .get(0);
                            };
                            var components = child.getCompoundTag("components");
                            assertEquals(ids.size(), components.size(), version + "/" + name);
                            assertEquals(19, components.getInt("minecraft:repair_cost"));
                            assertEquals("opaque name", components.getString("minecraft:custom_name"));
                            assertEquals(
                                    "opaque lore",
                                    components
                                            .getListTag("minecraft:lore", StringTag.class)
                                            .get(0)
                                            .getValue());
                            assertTrue(components.getBoolean("minecraft:enchantment_glint_override"));
                            assertTrue(components
                                    .getCompoundTag("minecraft:intangible_projectile")
                                    .isEmpty());
                            for (var data : entries)
                                if (data.isEmpty())
                                    assertTrue(
                                            components.get("!minecraft:"
                                                            + data.key().identifier())
                                                    instanceof CompoundTag,
                                            version + "/" + name + "/"
                                                    + data.key().identifier());
                            if (name.equals("container"))
                                assertEquals(
                                        1,
                                        patch.getListTag("minecraft:container", CompoundTag.class)
                                                .get(0)
                                                .getInt("slot"));
                        }
                    } finally {
                        buffer.release();
                    }
                } finally {
                    input.release();
                }
            }
        }
    }

    @Test
    void numericRecordSignsSurviveEveryWireVersionWithoutChangingRawNbt() {
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var names = names(version);
            int toolId = ModelRegistryData.load(version)
                    .registry("minecraft:data_component_type")
                    .id("minecraft:tool");
            int rawId = ModelRegistryData.load(version)
                    .registry("minecraft:data_component_type")
                    .id("minecraft:custom_data");
            for (boolean creative : List.of(false, true))
                for (float number : new float[] {0.0F, -0.0F}) {
                    var raw = new CompoundTag();
                    raw.putFloat("value", -0.0F);
                    var item = new StructuredItem(
                            names.id("minecraft:item", "minecraft:stone"),
                            1,
                            new StructuredDataContainer(new StructuredData[] {
                                data(
                                        types.structuredData().key(toolId),
                                        new ToolProperties(new ToolRule[0], number, 1, true),
                                        toolId),
                                data(types.structuredData().key(rawId), raw, rawId)
                            }));
                    var input = Unpooled.buffer();
                    try {
                        (creative && version.atLeast(ProtocolVersion.V1_21_5)
                                        ? types.lengthPrefixedItem()
                                        : types.item())
                                .write(input, item);
                        var result = checkedItem(version, input, creative, names);
                        assertFalse(input.isReadable());
                        boolean negative = Float.floatToRawIntBits(number) == Integer.MIN_VALUE;
                        assertEquals(negative, result.componentLayouts() != null);
                        if (negative) {
                            var encoded = Unpooled.wrappedBuffer(result.componentLayouts());
                            try {
                                var detail = Types.COMPOUND_TAG.read(encoded);
                                assertEquals(
                                        5,
                                        detail.getCompoundTag("minecraft:tool")
                                                .getCompoundTag("negative_zero")
                                                .getInt("default_mining_speed"));
                                assertFalse(detail.contains("minecraft:custom_data"));
                            } finally {
                                encoded.release();
                            }
                        }
                    } finally {
                        input.release();
                    }
                }
        }
    }

    @Test
    void adventureStateMatchersKeepOrderAndRepeatedNamesAcrossWireVersions() {
        var properties = new StatePropertyMatcher[] {
            new StatePropertyMatcher("axis", Either.left("x")), new StatePropertyMatcher("axis", Either.left("y"))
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
                        null, properties, null, new DataComponentMatchers(exact, new DataComponentPredicate[0]));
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
                                Files.createDirectories(fixture.getParent());
                                Files.write(fixture, decoded.components());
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
    void staticHolderNamesUseTheSourceVersionsDirectedMappings() {
        for (var version : ProtocolVersion.values()) {
            var context = new ValueContext(names(version), version, decoder.mappings(version, ProtocolVersion.MODEL));
            var source = ModelRegistryData.load(version);
            for (String registry :
                    List.of("minecraft:block", "minecraft:item", "minecraft:entity_type", "minecraft:sound_event")) {
                var ids = source.registry(registry);
                for (int id = 0; id < ids.size(); id++) {
                    if (registry.equals("minecraft:entity_type")
                            && ModelIdMappings.project(version, ProtocolVersion.MODEL)
                                            .entity(id)
                                    < 0) continue;
                    var mapped = context.registryKey(registry, id).toString();
                    assertTrue(
                            ModelRegistryData.load(ProtocolVersion.MODEL)
                                            .registry(registry)
                                            .id(mapped)
                                    >= 0,
                            version + "/" + registry + "/" + ids.name(id));
                }
            }
        }
    }

    @Test
    void metadataRetainsEveryOriginalEntryAndUsesVersionedSerializers() throws Exception {
        {
            for (var version : ProtocolVersion.values()) {
                var types = PrivateCodecService.types(version);
                var data = types.entityDataTypes();
                var entries = List.of(
                        new EntityData(0, field(data, "byteType"), (byte) 2),
                        new EntityData(9, field(data, "floatType"), 1.5f),
                        new EntityData(6, field(data, "poseType"), 3),
                        new EntityData(8, field(data, "optionalVarIntType"), 0));
                var input = Unpooled.buffer();
                try {
                    types.entityDataList().write(input, entries);
                    byte[] original = ByteBufUtil.getBytes(input);
                    var decoded = decoder.metadata(version, input, names(version));
                    assertEquals(4, decoded.size());
                    assertFalse(input.isReadable());
                    assertEquals("pose", decoded.get(2).kind());
                    assertEquals(3, decoded.get(2).value());
                    assertEquals("optional_int", decoded.get(3).kind());
                    assertEquals(0, decoded.get(3).value());
                    var output = Unpooled.buffer();
                    try {
                        decoded.forEach(entry -> output.writeBytes(input, entry.offset(), entry.length()));
                        output.writeByte(255);
                        assertArrayEquals(original, ByteBufUtil.getBytes(output));
                    } finally {
                        output.release();
                    }
                } finally {
                    input.release();
                }
            }
        }
    }

    /** Camel's LAST_POSE_CHANGE_TICK is the only long the model reads. */
    @Test
    void metadataLongsAreDecoded() throws Exception {
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var entries = List.of(new EntityData(20, field(types.entityDataTypes(), "longType"), -1234L));
            var input = Unpooled.buffer();
            try {
                types.entityDataList().write(input, entries);
                var decoded = decoder.metadata(version, input, names(version));
                assertEquals(1, decoded.size());
                assertEquals("value", decoded.getFirst().kind(), version.toString());
                assertEquals(-1234L, decoded.getFirst().value(), version.toString());
                assertFalse(input.isReadable());
            } finally {
                input.release();
            }
        }
    }

    /** TamableAnimal's DATA_OWNERUUID_ID: an optional UUID, an optional living entity reference from 1.21.5. */
    @Test
    void metadataOptionalUuidsAreDecoded() throws Exception {
        var owner = new UUID(0x0123456789abcdefL, -2L);
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var uuid = field(types.entityDataTypes(), "optionalUUIDType");
            var entries = List.of(new EntityData(18, uuid, owner), new EntityData(19, uuid, null));
            var input = Unpooled.buffer();
            try {
                types.entityDataList().write(input, entries);
                var decoded = decoder.metadata(version, input, names(version));
                assertEquals(2, decoded.size());
                assertEquals("optional_uuid", decoded.get(0).kind(), version.toString());
                assertEquals(owner, decoded.get(0).value(), version.toString());
                assertEquals("optional_uuid", decoded.get(1).kind(), version.toString());
                assertNull(decoded.get(1).value(), version.toString());
                assertFalse(input.isReadable());
            } finally {
                input.release();
            }
        }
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

    private static byte[] repeat(byte[] bytes, int times) {
        var output = new ByteArrayOutputStream();
        for (int index = 0; index < times; index++) output.writeBytes(bytes);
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

    /** One container of {@code slots} items, each a container of {@code children} empty items. */
    private static byte[] containerBreadth(ProtocolVersion version, boolean lengthPrefixed, int slots, int children) {
        var types = PrivateCodecService.types(version);
        int container = componentId(version, "minecraft:container");
        int stone = itemId(version, "minecraft:stone");
        boolean template = types.itemTemplate() != types.item();
        boolean optional = types.optionalItemTemplate() != types.itemTemplate();
        byte[] empty = template ? concat(varInt(stone), varInt(0), varInt(0), varInt(0)) : varInt(0);
        byte[] childContents = concat(varInt(children), repeat(optional ? concat(varInt(1), empty) : empty, children));
        byte[] child = template
                ? concat(varInt(stone), varInt(1), varInt(1), varInt(0), varInt(container), childContents)
                : concat(varInt(1), varInt(stone), varInt(1), varInt(0), varInt(container), childContents);
        byte[] rootContents = concat(varInt(slots), repeat(optional ? concat(varInt(1), child) : child, slots));
        return stackItem(version, container, rootContents, lengthPrefixed);
    }

    /** A chain of nested can_place_on exact predicates around one repair_cost value. */
    private static byte[] predicateChain(ProtocolVersion version, int levels) {
        int canPlaceOn = componentId(version, "minecraft:can_place_on");
        int repairCost = componentId(version, "minecraft:repair_cost");
        byte[] predicate;
        var innermost = Unpooled.buffer();
        try {
            Wire.writeVarInt(innermost, 1); // One block predicate.
            Types.OPTIONAL_HOLDER_SET.write(innermost, null);
            innermost.writeBoolean(false); // No property matchers.
            Types.OPTIONAL_COMPOUND_TAG.write(innermost, null);
            Wire.writeVarInt(innermost, 1); // One exact predicate.
            Wire.writeVarInt(innermost, repairCost);
            Wire.writeVarInt(innermost, 19);
            Wire.writeVarInt(innermost, 0); // No partial predicates.
            predicate = ByteBufUtil.getBytes(innermost);
        } finally {
            innermost.release();
        }
        for (int level = 0; level < levels; level++) {
            var buffer = Unpooled.buffer();
            try {
                Wire.writeVarInt(buffer, 1); // One block predicate.
                Types.OPTIONAL_HOLDER_SET.write(buffer, null);
                buffer.writeBoolean(false); // No property matchers.
                Types.OPTIONAL_COMPOUND_TAG.write(buffer, null);
                Wire.writeVarInt(buffer, 1); // One exact predicate.
                Wire.writeVarInt(buffer, canPlaceOn);
                buffer.writeBytes(predicate);
                Wire.writeVarInt(buffer, 0); // No partial predicates.
                predicate = ByteBufUtil.getBytes(buffer);
            } finally {
                buffer.release();
            }
        }
        return stackItem(version, canPlaceOn, predicate, false);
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
    void deepContainerChainsAreRejectedBeforeMaterialization() {
        for (var version : ProtocolVersion.values()) {
            for (boolean creative : List.of(false, true)) {
                boolean lengthPrefixed = creative && version.atLeast(ProtocolVersion.V1_21_5);
                if (creative && !lengthPrefixed) continue;
                var input = Unpooled.wrappedBuffer(containerChain(version, lengthPrefixed, 6000));
                try {
                    assertThrows(
                            PacketResourceLimitException.class,
                            () -> decoder.item(version, input, creative, names(version)),
                            version + " creative=" + creative);
                } finally {
                    input.release();
                }
            }
        }
    }

    @Test
    void wideContainerNestingIsRejectedBeforeMaterialization() {
        for (var version : ProtocolVersion.values()) {
            for (boolean creative : List.of(false, true)) {
                boolean lengthPrefixed = creative && version.atLeast(ProtocolVersion.V1_21_5);
                if (creative && !lengthPrefixed) continue;
                var input = Unpooled.wrappedBuffer(containerBreadth(version, lengthPrefixed, 256, 38));
                try {
                    assertThrows(
                            PacketResourceLimitException.class,
                            () -> decoder.item(version, input, creative, names(version)),
                            version + " creative=" + creative);
                } finally {
                    input.release();
                }
            }
        }
    }

    @Test
    void adventurePredicateNestingIsBounded() {
        for (var version : ProtocolVersion.values()) {
            if (!version.atLeast(ProtocolVersion.V1_21_5)) continue;
            var input = Unpooled.wrappedBuffer(predicateChain(version, 64));
            try {
                assertThrows(
                        PacketResourceLimitException.class,
                        () -> decoder.item(version, input, false, names(version)),
                        version.toString());
            } finally {
                input.release();
            }
            byte[] small = predicateChain(version, 2);
            var guarded = Unpooled.wrappedBuffer(small);
            try {
                ItemStructureGuard.scanItemStack(PrivateCodecService.types(version), version, guarded, false);
                assertEquals(small.length, guarded.readerIndex(), version.toString());
            } finally {
                guarded.release();
            }
        }
    }

    /** Direct-holder painting variant whose title is one optional tag entry. */
    private static byte[] paintingVariantWithTitle(byte[] title) {
        return concat(
                varInt(0), // Inline holder.
                varInt(4), // Width.
                varInt(3), // Height.
                varInt(10),
                "test:asset".getBytes(StandardCharsets.UTF_8),
                concat(new byte[] {1}, title));
    }

    /** One root-level array tag: type byte, big-endian element count (root tags carry no name). */
    private static byte[] arrayTag(int type, int count) {
        return concat(new byte[] {
            (byte) type, (byte) (count >>> 24), (byte) (count >>> 16), (byte) (count >>> 8), (byte) count
        });
    }

    @Test
    void paintingVariantTitleArrayClaimsAreRejectedBeforeAllocation() {
        // PaintingVariant.TYPE1_21_2 reads the inline title/author through the unbounded
        // TRUSTED_OPTIONAL_TAG limiter. These counts stay just below its Integer.MAX_VALUE
        // cap, so a trusted reader allocates ~2 GiB and only then hits the absent payload;
        // the guard must reject the claim before any allocation.
        for (var version : ProtocolVersion.values()) {
            int painting = componentId(version, "minecraft:painting/variant");
            if (painting < 0) continue;
            for (int[] claim : List.of(
                    new int[] {11, 0x1FFFFFFE}, // TAG_Int_Array
                    new int[] {12, 0x0FFFFFFF}, // TAG_Long_Array
                    new int[] {7, 0x7FFFFFFA})) { // TAG_Byte_Array
                for (boolean creative : List.of(false, true)) {
                    boolean lengthPrefixed = creative && version.atLeast(ProtocolVersion.V1_21_5);
                    if (creative && !lengthPrefixed) continue;
                    byte[] payload = paintingVariantWithTitle(arrayTag(claim[0], claim[1]));
                    var input = Unpooled.wrappedBuffer(stackItem(version, painting, payload, lengthPrefixed));
                    try {
                        assertThrows(
                                MalformedPacketException.class,
                                () -> decoder.item(version, input, creative, names(version)),
                                version + " creative=" + creative + " tag=" + claim[0]);
                        // The rejection happens on the scan's view: no reader ever touched the frame.
                        assertEquals(0, input.readerIndex(), version + " creative=" + creative);
                    } finally {
                        input.release();
                    }
                }
            }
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

    @Test
    void metadataItemParticlesAreStructureChecked() throws Exception {
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var particle = field(types.entityDataTypes(), "particleType");
            var particles = field(types.entityDataTypes(), "particlesType");
            int itemParticle = ModelRegistryData.load(version)
                    .registry("minecraft:particle_type")
                    .id("minecraft:item");
            var input = Unpooled.buffer();
            try {
                input.writeByte(0); // Metadata index.
                Wire.writeVarInt(input, particle.typeId());
                Wire.writeVarInt(input, itemParticle);
                input.writeBytes(concat(varInt(1), varInt(itemId(version, "minecraft:stone")), varInt(0), varInt(0)));
                input.writeByte(255);
                var decoded = decoder.metadata(version, input, names(version));
                assertEquals(1, decoded.size());
                assertEquals("particle", decoded.getFirst().kind());
                assertFalse(input.isReadable(), version.toString());
            } finally {
                input.release();
            }
            var bomb = Unpooled.buffer();
            try {
                bomb.writeByte(0);
                Wire.writeVarInt(bomb, particle.typeId());
                Wire.writeVarInt(bomb, itemParticle);
                bomb.writeBytes(containerChain(version, false, 6000));
                bomb.writeByte(255);
                assertThrows(
                        PacketResourceLimitException.class,
                        () -> decoder.metadata(version, bomb, names(version)),
                        version.toString());
            } finally {
                bomb.release();
            }
            var many = Unpooled.buffer();
            try {
                many.writeByte(0);
                Wire.writeVarInt(many, particles.typeId());
                Wire.writeVarInt(many, 100_000); // Particle list beyond the metadata budget.
                many.writeByte(255);
                assertThrows(
                        PacketResourceLimitException.class,
                        () -> decoder.metadata(version, many, names(version)),
                        version.toString());
            } finally {
                many.release();
            }
        }
    }

    @Test
    void paintingMetadataKeepsReceivedNamesAndInlineDimensions() throws Exception {
        var names = new WireValueDecoder.Registries() {
            public String name(String registry, int id) {
                assertEquals("minecraft:painting_variant", registry);
                assertEquals(3, id);
                return "test:wide";
            }

            public int id(String registry, String key) {
                return 3;
            }
        };
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var painting = field(types.entityDataTypes(), "paintingVariantType");
            var input = Unpooled.buffer();
            try {
                types.entityDataList()
                        .write(input, List.of(new EntityData(8, painting, Holder.<PaintingVariant>of(3))));
                var reference = decoder.metadata(version, input, names).getFirst();
                assertEquals("painting_variant", reference.kind());
                assertEquals("test:wide", reference.value());
                types.entityDataList()
                        .write(
                                input,
                                List.of(new EntityData(
                                        8, painting, Holder.of(new PaintingVariant(4, 3, "test:asset")))));
                var inline = decoder.metadata(version, input, names).getFirst();
                assertArrayEquals(new int[] {4, 3}, (int[]) inline.value());
                assertFalse(input.isReadable());
            } finally {
                input.release();
            }
        }
    }

    @Test
    void nestedItemEncodingsHoldEachChildComponentsOwnBytes() {
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var ids = ModelRegistryData.load(version).registry("minecraft:data_component_type");
            var names = names(version);
            int repairCost = ids.id("minecraft:repair_cost");
            int customName = ids.id("minecraft:custom_name");
            // One component per child: a nested item writes its components in hash-map iteration order.
            var large = new StructuredItem(
                    names.id("minecraft:item", "minecraft:stone"), 2, new StructuredDataContainer(new StructuredData[] {
                        data(types.structuredData().key(customName), new StringTag("a much longer name"), customName)
                    }));
            var small = new StructuredItem(
                    names.id("minecraft:item", "minecraft:dirt"), 1, new StructuredDataContainer(new StructuredData[] {
                        data(types.structuredData().key(repairCost), 3, repairCost)
                    }));
            var outer = new ArrayList<StructuredData<?>>();
            for (String name : List.of("bundle_contents", "container")) {
                int id = ids.id("minecraft:" + name);
                if (id < 0) continue;
                Item[] children = name.equals("container") ? new Item[] {small, large} : new Item[] {large, small};
                outer.add(data(types.structuredData().key(id), children, id));
            }
            assertEquals(2, outer.size(), version.toString());
            var item = new StructuredItem(
                    names.id("minecraft:item", "minecraft:stone"),
                    1,
                    new StructuredDataContainer(outer.toArray(StructuredData[]::new)));
            var input = Unpooled.buffer();
            try {
                types.item().write(input, item);
                var encodings = decoder.item(version, input, false, names).componentEncodings();
                for (var parent : outer) {
                    var encoding = encodings.get("minecraft:" + parent.key().identifier());
                    assertArrayEquals(
                            written(parent),
                            encoding.bytes(),
                            version + "/" + parent.key().identifier());
                    var children = (Item[]) parent.value();
                    assertEquals(children.length, encoding.items().size());
                    for (int slot = 0; slot < children.length; slot++) {
                        var components = encoding.items().get(Integer.toString(slot));
                        var childData = children[slot].dataContainer().data().values();
                        assertEquals(childData.size(), components.size());
                        for (var child : childData)
                            assertArrayEquals(
                                    written(child),
                                    components
                                            .get("minecraft:" + child.key().identifier())
                                            .bytes(),
                                    version + "/" + parent.key().identifier() + "/" + slot + "/"
                                            + child.key().identifier());
                    }
                }
            } finally {
                input.release();
            }
        }
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void componentEncodingsAreEachComponentsOwnBytesWhateverThePatchSize() {
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            var ids = ModelRegistryData.load(version).registry("minecraft:data_component_type");
            var names = names(version);
            int customName = ids.id("minecraft:custom_name");
            int repairCost = ids.id("minecraft:repair_cost");
            int damage = ids.id("minecraft:damage");
            StructuredDataKey nameKey = types.structuredData().key(customName);
            var shortName = data(nameKey, new StringTag("a"), customName);
            var longName = data(nameKey, new StringTag("n".repeat(700)), customName);
            var cost = data(types.structuredData().key(repairCost), 3, repairCost);
            var removal = StructuredData.empty(types.structuredData().key(damage), damage);
            List<StructuredData<?>[]> patches = List.of(
                    new StructuredData<?>[0],
                    new StructuredData<?>[] {removal},
                    new StructuredData<?>[] {cost},
                    new StructuredData<?>[] {cost, removal},
                    new StructuredData<?>[] {shortName, cost},
                    new StructuredData<?>[] {longName},
                    new StructuredData<?>[] {cost, longName, removal});
            for (var patch : patches) {
                var item = new StructuredItem(
                        names.id("minecraft:item", "minecraft:stone"), 1, new StructuredDataContainer(patch));
                var input = Unpooled.buffer();
                try {
                    types.item().write(input, item);
                    int start = input.readerIndex();
                    var direct = decoder.item(version, input, names, PortableNbtTest.MODEL, noReuse());
                    input.readerIndex(start);
                    var value = decoder.item(version, input, false, names);
                    input.readerIndex(start);
                    var components = ComponentValues.components(
                            types.item().read(input),
                            new ValueContext(names, version, decoder.mappings(version, ProtocolVersion.MODEL)));
                    var hinted = new ArrayList<Map<String, WireValueDecoder.ComponentEncoding>>(
                            List.of(direct.componentEncodings(), value.componentEncodings()));
                    for (int capacity : new int[] {0, 1, 256}) hinted.add(components.encodings(capacity));
                    for (var encodings : hinted) {
                        var present = new HashMap<String, byte[]>();
                        for (var data : patch)
                            if (!data.isEmpty())
                                present.put("minecraft:" + data.key().identifier(), written(data));
                        assertEquals(present.keySet(), encodings.keySet(), version + "/" + patch.length);
                        for (var entry : present.entrySet())
                            assertArrayEquals(
                                    entry.getValue(),
                                    encodings.get(entry.getKey()).bytes(),
                                    version + "/" + entry.getKey());
                    }
                } finally {
                    input.release();
                }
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

    private static byte[] written(StructuredData<?> data) {
        var buffer = Unpooled.buffer();
        try {
            data.write(buffer);
            return ByteBufUtil.getBytes(buffer);
        } finally {
            buffer.release();
        }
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
                original.components() == null ? null : BinaryNbt.read(original.components()),
                direct.components(),
                version + "/components");
        assertEquals(
                original.componentLayouts() == null ? null : BinaryNbt.read(original.componentLayouts()),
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
