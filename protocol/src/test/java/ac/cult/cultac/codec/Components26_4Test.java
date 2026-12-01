package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.shaded.vialib.api.minecraft.Holder;
import ac.cult.shaded.vialib.api.minecraft.SoundEvent;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredData;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataContainer;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataKey;
import ac.cult.shaded.vialib.api.minecraft.item.StructuredItem;
import ac.cult.shaded.vialib.api.minecraft.item.data.Equippable;
import ac.cult.shaded.vialib.api.minecraft.item.data.TooltipDisplay;
import ac.cult.shaded.vialib.api.minecraft.item.data.consumable.Consumable1_21_2;
import ac.cult.shaded.vialib.api.minecraft.item.data.consumable.ConsumeEffect;
import ac.cult.shaded.vialib.api.type.Type;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.libs.fastutil.ints.IntLinkedOpenHashSet;
import ac.cult.shaded.vialib.nbt.tag.CompoundTag;
import ac.cult.shaded.vialib.nbt.tag.StringTag;
import ac.cult.shaded.vialib.nbt.tag.Tag;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The item components and particles whose 26.4 wire format differs from 26.3: each is read from its wire, held as the
 * model's persistent value, and written back to the same and to the other version's wire with its meaning kept.
 */
class Components26_4Test {
    private static final ProtocolVersion OLDER = ProtocolVersion.V26_3, NEWER = ProtocolVersion.V26_4;
    /** Whether the model's persistent consumable and equippable leave a field out for no sound. */
    private static final boolean OPTIONAL = ProtocolVersion.MODEL.atLeast(NEWER);

    private static PrivateCodecService decoder;

    @BeforeAll
    static void open() {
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
                if (!registry.equals("minecraft:block_transformer")) return data.registry(registry).name(id);
                assertEquals(0, id);
                return "minecraft:axe";
            }

            public int id(String registry, String name) {
                if (!registry.equals("minecraft:block_transformer")) return data.registry(registry).id(name);
                assertEquals("minecraft:axe", name);
                return 0;
            }
        };
    }

    private static int id(ProtocolVersion version, String registry, String name) {
        int id = ModelRegistryData.load(version).registry("minecraft:" + registry).id("minecraft:" + name);
        assertTrue(id >= 0, version + " " + name);
        return id;
    }

    private static Holder<SoundEvent> sound(ProtocolVersion version, String name) {
        return Holder.of(id(version, "sound_event", name));
    }

    @SuppressWarnings("unchecked")
    private static Type<Object> type(ProtocolVersion version, String component) {
        StructuredDataKey<?> key =
                PrivateCodecService.types(version).structuredData().key(id(version, "data_component_type", component));
        assertNotNull(key, version + " " + component);
        assertEquals(component, key.identifier());
        return (Type<Object>) key.type();
    }

    private static byte[] wire(ProtocolVersion version, String component, Object value) {
        var buffer = Unpooled.buffer();
        try {
            type(version, component).write(buffer, value);
            return ByteBufUtil.getBytes(buffer);
        } finally {
            buffer.release();
        }
    }

    /** The model's persistent value of {@code component}, sent as {@code payload} in a {@code version} stack. */
    private static Tag model(ProtocolVersion version, String component, byte[] payload) {
        var buffer = Unpooled.buffer();
        try {
            Wire.writeVarInt(buffer, 1);
            Wire.writeVarInt(buffer, id(version, "item", "stone"));
            Wire.writeVarInt(buffer, 1);
            Wire.writeVarInt(buffer, 0);
            Wire.writeVarInt(buffer, id(version, "data_component_type", component));
            buffer.writeBytes(payload);
            var item = decoder.item(version, buffer, false, names(version));
            assertFalse(buffer.isReadable(), version + " " + component);
            // The component's own bytes stay with the stack for the same wire.
            assertArrayEquals(
                    payload, item.componentEncodings().get("minecraft:" + component).bytes());
            var patch = Unpooled.wrappedBuffer(item.components());
            try {
                Tag value = Types.COMPOUND_TAG.read(patch).get("minecraft:" + component);
                assertNotNull(value, version + " " + component);
                return value;
            } finally {
                patch.release();
            }
        } finally {
            buffer.release();
        }
    }

    /** {@code value}, a model's persistent value of {@code component}, as a {@code version} wire sends it. */
    private static byte[] encode(ProtocolVersion version, String component, Tag value) {
        ByteBuf tag = Unpooled.buffer(), output = Unpooled.buffer();
        try {
            Types.TAG.write(tag, value);
            decoder.writeComponent(
                    version, output, "minecraft:" + component, ByteBufUtil.getBytes(tag), names(version));
            return ByteBufUtil.getBytes(output);
        } finally {
            tag.release();
            output.release();
        }
    }

    private static Object decode(ProtocolVersion version, String component, byte[] payload) {
        var buffer = Unpooled.wrappedBuffer(payload);
        try {
            Object value = type(version, component).read(buffer);
            assertFalse(buffer.isReadable(), version + " " + component);
            return value;
        } finally {
            buffer.release();
        }
    }

    /** Reads {@code payload}, holds it as the model's value and writes it back to the wire it came from. */
    private static Tag returns(ProtocolVersion version, String component, byte[] payload) {
        Tag value = model(version, component, payload);
        assertArrayEquals(payload, encode(version, component, value), version + " " + component + " " + value);
        return value;
    }

    private static Consumable1_21_2 consumable(Holder<SoundEvent> sound) {
        return new Consumable1_21_2(0.8F, 2, sound, false, new ConsumeEffect<?>[0]);
    }

    private static Equippable equippable(Holder<SoundEvent> equip, Holder<SoundEvent> shearing) {
        return new Equippable(4, equip, "minecraft:iron", null, null, true, false, true, false, true, shearing);
    }

    private static String field(Tag value, String field) {
        return ((CompoundTag) value).get(field) instanceof StringTag text ? text.getValue() : null;
    }

    @Test
    void every26_4ComponentHasItsType() {
        var names = ModelRegistryData.load(NEWER).registry("minecraft:data_component_type");
        assertEquals(123, names.size());
        var types = PrivateCodecService.types(NEWER).structuredData();
        for (int id = 0; id < names.size(); id++) {
            assertNotNull(types.key(id), names.name(id));
            assertEquals(names.name(id), "minecraft:" + types.key(id).identifier());
        }
        assertNull(types.key(names.size()));
        assertSame(Components26_4.CONSUMABLE, type(NEWER, "consumable"));
        assertSame(Components26_4.EQUIPPABLE, type(NEWER, "equippable"));
        assertSame(Components26_4.TOOLTIP_DISPLAY, type(NEWER, "tooltip_display"));
        assertSame(Types.TAG, type(NEWER, "dispense_behavior"));
        assertEquals(45, names.id("minecraft:dispense_behavior"));
    }

    @Test
    void aConsumableSoundMayBeAbsentOnThe26_4Wire() {
        byte[] silent = wire(NEWER, "consumable", consumable(null));
        // Seconds, animation, no sound, no particles, no effects.
        assertEquals(4 + 1 + 1 + 1 + 1, silent.length);
        assertEquals(0, silent[5]);
        Tag none = returns(NEWER, "consumable", silent);
        assertEquals(OPTIONAL ? null : "minecraft:intentionally_empty", field(none, "sound"));

        byte[] eating = wire(NEWER, "consumable", consumable(sound(NEWER, "entity.generic.eat")));
        assertEquals(1, eating[5]);
        Tag eat = returns(NEWER, "consumable", eating);
        // Leaving the field out names the eating sound through 26.3 and no sound from 26.4.
        assertEquals(OPTIONAL ? "minecraft:entity.generic.eat" : null, field(eat, "sound"));

        byte[] drinking = wire(NEWER, "consumable", consumable(sound(NEWER, "entity.generic.drink")));
        Tag drink = returns(NEWER, "consumable", drinking);
        assertEquals("minecraft:entity.generic.drink", field(drink, "sound"));
        Tag inline = returns(
                NEWER, "consumable", wire(NEWER, "consumable", consumable(Holder.of(new SoundEvent("cult:sip", 3F)))));
        assertEquals("cult:sip", field(((CompoundTag) inline).get("sound"), "sound_id"));
    }

    @Test
    void aConsumableKeepsItsSoundBetweenTheTwoWires() {
        // The 26.3 wire always names a sound; its silent event has no 26.4 entry.
        byte[] silent = wire(OLDER, "consumable", consumable(sound(OLDER, "intentionally_empty")));
        Tag none = returns(OLDER, "consumable", silent);
        assertEquals(OPTIONAL ? null : "minecraft:intentionally_empty", field(none, "sound"));
        assertNull(((Consumable1_21_2) decode(NEWER, "consumable", encode(NEWER, "consumable", none))).sound());

        byte[] eating = wire(OLDER, "consumable", consumable(sound(OLDER, "entity.generic.eat")));
        Tag eat = returns(OLDER, "consumable", eating);
        assertEquals(OPTIONAL ? "minecraft:entity.generic.eat" : null, field(eat, "sound"));
        assertEquals(
                sound(NEWER, "entity.generic.eat"),
                ((Consumable1_21_2) decode(NEWER, "consumable", encode(NEWER, "consumable", eat))).sound());

        // And back: an absent 26.4 sound is the silent event for a 26.3 client.
        Tag absent = model(NEWER, "consumable", wire(NEWER, "consumable", consumable(null)));
        assertArrayEquals(silent, encode(OLDER, "consumable", absent));
        byte[] newer = wire(NEWER, "consumable", consumable(sound(NEWER, "entity.generic.eat")));
        Tag present = model(NEWER, "consumable", newer);
        assertArrayEquals(eating, encode(OLDER, "consumable", present));
    }

    @Test
    void anEquippablesSoundsMayBeAbsentOnThe26_4Wire() {
        Tag silent = returns(NEWER, "equippable", wire(NEWER, "equippable", equippable(null, null)));
        assertEquals(OPTIONAL ? null : "minecraft:intentionally_empty", field(silent, "equip_sound"));
        assertEquals(OPTIONAL ? null : "minecraft:intentionally_empty", field(silent, "shearing_sound"));

        var defaults = equippable(sound(NEWER, "item.armor.equip_generic"), sound(NEWER, "item.shears.snip"));
        Tag standard = returns(NEWER, "equippable", wire(NEWER, "equippable", defaults));
        assertEquals(OPTIONAL ? "minecraft:item.armor.equip_generic" : null, field(standard, "equip_sound"));
        assertEquals(OPTIONAL ? "minecraft:item.shears.snip" : null, field(standard, "shearing_sound"));

        var mixed = equippable(sound(NEWER, "item.armor.equip_iron"), null);
        Tag iron = returns(NEWER, "equippable", wire(NEWER, "equippable", mixed));
        assertEquals("minecraft:item.armor.equip_iron", field(iron, "equip_sound"));
        assertEquals("head", field(iron, "slot"));
    }

    @Test
    void anEquippableKeepsItsSoundsBetweenTheTwoWires() {
        byte[] older = wire(
                OLDER,
                "equippable",
                equippable(sound(OLDER, "intentionally_empty"), sound(OLDER, "item.shears.snip")));
        Tag value = returns(OLDER, "equippable", older);
        assertEquals(OPTIONAL ? null : "minecraft:intentionally_empty", field(value, "equip_sound"));
        assertEquals(OPTIONAL ? "minecraft:item.shears.snip" : null, field(value, "shearing_sound"));
        var newer = (Equippable) decode(NEWER, "equippable", encode(NEWER, "equippable", value));
        assertNull(newer.soundEvent());
        assertEquals(sound(NEWER, "item.shears.snip"), newer.shearingSound());
        // And back, from the 26.4 wire.
        assertArrayEquals(
                older, encode(OLDER, "equippable", model(NEWER, "equippable", wire(NEWER, "equippable", newer))));
    }

    @Test
    void aTooltipDisplaySaysWhetherItsLinesAreSplit() {
        int damage = id(NEWER, "data_component_type", "damage"), lore = id(NEWER, "data_component_type", "lore");
        byte[] joined = wire(
                NEWER, "tooltip_display", new Components26_4.TooltipDisplay(false, true, new int[] {damage, lore}));
        assertArrayEquals(new byte[] {0, 1, 2, (byte) damage, (byte) lore}, joined);
        var value = (CompoundTag) returns(NEWER, "tooltip_display", joined);
        assertEquals(0, value.getByteTag("split_lines").asByte());
        assertEquals(1, value.getByteTag("hide_tooltip").asByte());
        assertEquals(
                List.of("minecraft:damage", "minecraft:lore"),
                value.getListTag("hidden_components", StringTag.class).stream()
                        .map(StringTag::getValue)
                        .toList());
        // Lines are split unless the value says otherwise.
        byte[] split = wire(NEWER, "tooltip_display", new Components26_4.TooltipDisplay(true, false, new int[0]));
        var standard = (CompoundTag) returns(NEWER, "tooltip_display", split);
        assertTrue(standard.isEmpty());

        // The 26.3 value has no such field and stays with its own bytes.
        var hidden = new IntLinkedOpenHashSet();
        hidden.add(id(OLDER, "data_component_type", "damage"));
        var older = (CompoundTag)
                model(OLDER, "tooltip_display", wire(OLDER, "tooltip_display", new TooltipDisplay(true, hidden)));
        assertFalse(older.contains("split_lines"));
        assertEquals(1, older.getByteTag("hide_tooltip").asByte());
    }

    @Test
    void aBlockTransformerAndADispenseBehaviorReturnToThe26_4Wire() {
        for (var version : List.of(OLDER, NEWER)) {
            Tag axe = returns(version, "block_transformer", wire(version, "block_transformer", 0));
            assertEquals("minecraft:axe", ((StringTag) axe).getValue());
        }
        // dispense_behavior takes the ID after villager_food, which moves every later component.
        assertEquals(
                id(OLDER, "data_component_type", "villager_food") + 1,
                id(NEWER, "data_component_type", "dispense_behavior"));
        assertEquals(
                id(OLDER, "data_component_type", "stored_enchantments") + 1,
                id(NEWER, "data_component_type", "stored_enchantments"));

        byte[] named = wire(NEWER, "dispense_behavior", new StringTag("minecraft:shoot_projectile"));
        assertEquals(8, named[0]); // An NBT string, without a name.
        Tag behavior = returns(NEWER, "dispense_behavior", named);
        assertEquals("minecraft:shoot_projectile", ((StringTag) behavior).getValue());
    }

    @Test
    void entityDataCarriesTheParticleOptionsOf26_4() {
        var types = Protocol26_3To26_4.TYPES;
        var input = Unpooled.buffer();
        try {
            input.writeByte(9);
            Wire.writeVarInt(input, types.entityDataTypes().particleType.typeId());
            Wire.writeVarInt(input, id(NEWER, "particle_type", "current_down"));
            input.writeFloat(0.5F);
            input.writeByte(10);
            Wire.writeVarInt(input, types.entityDataTypes().particlesType.typeId());
            Wire.writeVarInt(input, 4);
            Wire.writeVarInt(input, id(NEWER, "particle_type", "bubble_column_up"));
            input.writeFloat(0.25F);
            Wire.writeVarInt(input, id(NEWER, "particle_type", "freezing"));
            Wire.writeVarInt(input, id(NEWER, "particle_type", "item"));
            Wire.writeVarInt(input, id(NEWER, "item", "snowball"));
            Wire.writeVarInt(input, 1);
            Wire.writeVarInt(input, 0);
            Wire.writeVarInt(input, 0);
            Wire.writeVarInt(input, id(NEWER, "particle_type", "dust"));
            input.writeInt(0xFF00FF);
            input.writeFloat(1F);
            input.writeByte(255);
            int length = input.readableBytes();
            var decoded = decoder.metadata(NEWER, input, names(NEWER));
            assertFalse(input.isReadable());
            assertEquals(
                    List.of("particle", "particles"),
                    decoded.stream().map(WireValueDecoder.MetadataValue::kind).toList());
            assertEquals(2 + 1 + 4, decoded.get(0).length());
            assertEquals(length - 1 - decoded.get(0).length(), decoded.get(1).length());
        } finally {
            input.release();
        }
        // The same two particles take no options in 26.3.
        var older = Unpooled.buffer();
        try {
            older.writeByte(9);
            Wire.writeVarInt(older, PrivateCodecService.metadataTypes(PrivateCodecService.types(OLDER)).particle());
            Wire.writeVarInt(older, id(OLDER, "particle_type", "current_down"));
            older.writeByte(255);
            assertEquals(1, decoder.metadata(OLDER, older, names(OLDER)).size());
            assertFalse(older.isReadable());
        } finally {
            older.release();
        }
    }
}
