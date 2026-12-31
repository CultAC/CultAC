package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.PlayerTextCodec;
import ac.cult.cultac.protocol.PlayerTextWire;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.IdTable;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataKey;
import ac.cult.shaded.vialib.api.minecraft.entitydata.EntityDataType;
import ac.cult.shaded.vialib.api.minecraft.item.data.TooltipDisplay;
import ac.cult.shaded.vialib.api.type.Type;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.util.Key;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The per-version tables {@link PlayerTextValues} reads by: Via's against the vanilla registry reports. */
class PlayerTextValuesTest {
    private static PrivateCodecService decoder;

    @BeforeAll
    static void open() {
        decoder = new PrivateCodecService();
    }

    @AfterAll
    static void close() {
        if (decoder != null) decoder.close();
    }

    @Test
    void everyComponentIdNamesTheVanillaComponent() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            IdTable vanilla = ModelRegistryData.load(version).registry("minecraft:data_component_type");
            var types = PrivateCodecService.types(version);
            for (int id = 0; id < vanilla.size(); id++) {
                assertEquals(
                        vanilla.name(id),
                        Key.namespaced(types.structuredData().key(id).identifier()),
                        version + " component " + id);
            }
            assertNull(types.structuredData().key(vanilla.size()), version + " has more components than vanilla");
        }
    }

    @Test
    void theFirstEntityDataSerializersAreTheSameOnEveryVersion() {
        List<Type<?>> first = List.of(
                Types.BYTE,
                Types.VAR_INT,
                Types.VAR_LONG,
                Types.FLOAT,
                Types.STRING,
                Types.TRUSTED_TAG,
                Types.TRUSTED_OPTIONAL_TAG);
        for (ProtocolVersion version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            EntityDataType[] serializers = types.entityDataTypes().values();
            for (int id = 0; id < first.size(); id++)
                assertSame(first.get(id), serializers[id].type(), version + " " + id);
            assertSame(types.item(), serializers[7].type(), version + " item");
            assertSame(Types.BOOLEAN, serializers[8].type(), version + " boolean");
        }
    }

    @Test
    void everyEntityDataSerializerIsReadOrKnownToCarryNoText() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            PlayerTextValues values = new PlayerTextValues(version);
            int serializers =
                    PrivateCodecService.types(version).entityDataTypes().values().length;
            for (int id = 0; id < serializers; id++) {
                assertNotEquals(PlayerTextValues.EntityValue.UNKNOWN, values.entityValue(id), version + " " + id);
            }
            assertEquals(PlayerTextValues.EntityValue.UNKNOWN, values.entityValue(serializers), version + " past");
        }
    }

    @Test
    void theEmptyProfileReadsAsAProfileToItsLastByte() {
        ByteBuf empty = Unpooled.wrappedBuffer(new byte[8]);
        assertNotNull(Types.RESOLVABLE_PROFILE.read(empty));
        assertFalse(empty.isReadable());
    }

    @Test
    void tooltipDisplaySkipMatchesViaTypeAcrossEveryProtocolVersion() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            IdTable components = ModelRegistryData.load(version).registry("minecraft:data_component_type");
            int tooltipId = components.id("minecraft:tooltip_display");
            if (!version.atLeast(ProtocolVersion.V1_21_5)) {
                assertEquals(-1, tooltipId, version + " has no tooltip_display");
                continue;
            }
            assertTrue(tooltipId >= 0, version + " missing tooltip_display");
            var types = PrivateCodecService.types(version);
            StructuredDataKey<?> key = types.structuredData().key(tooltipId);
            boolean v264 = version.atLeast(ProtocolVersion.V26_4);
            assertSame(v264 ? Components26_4.TOOLTIP_DISPLAY : TooltipDisplay.TYPE, key.type(), version.name());

            int customNameId = components.id("minecraft:custom_name");
            int loreId = components.id("minecraft:lore");
            PlayerTextValues values = new PlayerTextValues(version);

            for (int[] hidden : new int[][] {{}, {loreId}, {customNameId, loreId, 200}}) {
                ByteBuf stack = Unpooled.buffer();
                try {
                    Wire.writeVarInt(stack, 1); // Count.
                    Wire.writeVarInt(stack, 1); // Item id.
                    Wire.writeVarInt(stack, 2); // Added components: tooltip_display + custom_name.
                    Wire.writeVarInt(stack, 0); // Removed components.
                    Wire.writeVarInt(stack, tooltipId);
                    if (v264) stack.writeBoolean(true); // split_lines
                    stack.writeBoolean(hidden.length == 0); // hide_tooltip
                    Wire.writeVarInt(stack, hidden.length);
                    for (int h : hidden) Wire.writeVarInt(stack, h);
                    Wire.writeVarInt(stack, customNameId);
                    byte[] label = "Bob".getBytes(StandardCharsets.UTF_8);
                    stack.writeByte(8).writeShort(label.length).writeBytes(label);
                    stack.writeByte(0x5A); // Sentinel byte after stack.

                    ByteBuf viaBuf = stack.duplicate();
                    types.item().read(viaBuf);
                    int viaEnd = viaBuf.readerIndex();

                    ByteBuf walkBuf = stack.duplicate();
                    PlayerTextWire.Edits edits = new PlayerTextWire.Edits();
                    values.stack(walkBuf, new PlayerTextCodec.Cuts() {
                        @Override
                        public void cut(int start, int end, byte[] replacement) {
                            edits.add(start, end, replacement);
                        }

                        @Override
                        public String skin(String textures) {
                            return null;
                        }

                        @Override
                        public void work(int units) {}
                    });
                    assertEquals(viaEnd, walkBuf.readerIndex(), version + " cursor mismatch");
                    assertEquals(0x5A, walkBuf.readByte(), version + " sentinel");
                    assertFalse(edits.isEmpty(), version + " custom_name cut expected");
                } finally {
                    stack.release();
                }
            }

            // Truncated payload and negative count are rejected.
            ByteBuf truncated = Unpooled.buffer();
            ByteBuf negative = Unpooled.buffer();
            try {
                Wire.writeVarInt(truncated, 1);
                Wire.writeVarInt(truncated, 1);
                Wire.writeVarInt(truncated, 1);
                Wire.writeVarInt(truncated, 0);
                Wire.writeVarInt(truncated, tooltipId);
                if (v264) truncated.writeBoolean(false);
                assertThrows(
                        RuntimeException.class,
                        () -> values.stack(truncated, new PlayerTextCodec.Cuts() {
                            @Override
                            public void cut(int start, int end, byte[] replacement) {}

                            @Override
                            public String skin(String textures) {
                                return null;
                            }

                            @Override
                            public void work(int units) {}
                        }),
                        version + " truncated tooltip_display");

                Wire.writeVarInt(negative, 1);
                Wire.writeVarInt(negative, 1);
                Wire.writeVarInt(negative, 1);
                Wire.writeVarInt(negative, 0);
                Wire.writeVarInt(negative, tooltipId);
                if (v264) negative.writeBoolean(false);
                negative.writeBoolean(false);
                Wire.writeVarInt(negative, -1);
                assertThrows(
                        MalformedPacketException.class,
                        () -> values.stack(negative, new PlayerTextCodec.Cuts() {
                            @Override
                            public void cut(int start, int end, byte[] replacement) {}

                            @Override
                            public String skin(String textures) {
                                return null;
                            }

                            @Override
                            public void work(int units) {}
                        }),
                        version + " negative tooltip_display count");
            } finally {
                truncated.release();
                negative.release();
            }
        }
    }
}
