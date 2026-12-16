package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredData;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataContainer;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataKey;
import ac.cult.shaded.vialib.api.minecraft.item.StructuredItem;
import ac.cult.shaded.vialib.api.minecraft.item.data.Enchantments;
import ac.cult.shaded.vialib.nbt.tag.CompoundTag;
import ac.cult.shaded.vialib.util.Unit;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * An item metadata value decodes, consumes and fails exactly as the same stack read on its own does, on valid,
 * componentless, empty, unknown, oversized, truncated and corrupted stacks.
 */
class MetadataItemParityTest {
    private static final int SAMPLES = 3_000;
    private static final int ITEM_SERIALIZER = 7;

    private static PrivateCodecService decoder;

    @BeforeAll
    static void open() throws Exception {
        decoder = new PrivateCodecService();
    }

    @AfterAll
    static void close() {
        if (decoder != null) decoder.close();
    }

    /** A decoded stack without its wire patch, which only a standalone read keeps, and where its read ended. */
    private record Outcome(WireValueDecoder.DecodedItem<NbtValue> item, int end, String failure) {}

    @Test
    void metadataItemsDecodeAsTheirStandaloneStack() {
        int componentless = 0, components = 0, failed = 0;
        for (var version : ProtocolVersion.values()) {
            var types = PrivateCodecService.types(version);
            assertSame(
                    types.item(),
                    types.entityDataTypes().values()[ITEM_SERIALIZER].type(),
                    version.toString());
            var registries = registries(version);
            var random = new Random(version.ordinal() * 131L + 5);
            for (int sample = 0; sample < SAMPLES; sample++) {
                byte[] item = item(random, version);
                var expected = standalone(version, registries, item);
                var actual = inMetadata(version, registries, item);
                assertEquals(expected, actual, version + " sample " + sample + " " + ByteBufUtil.hexDump(item));
                if (expected.failure() != null) failed++;
                else if (expected.item().componentEncodings().isEmpty()) componentless++;
                else components++;
            }
        }
        assertTrue(
                componentless > 2_000 && components > 2_000 && failed > 2_000,
                componentless + " " + components + " " + failed);
    }

    private static Outcome standalone(ProtocolVersion version, WireValueDecoder.Registries registries, byte[] item) {
        // The entry header stays in front, so buffer indices in failure messages match the metadata read.
        ByteBuf input = Unpooled.buffer().writeByte(8);
        Wire.writeVarInt(input, ITEM_SERIALIZER);
        int header = input.writerIndex();
        input.writeBytes(item).writeBytes(trailer()).readerIndex(header);
        try {
            var decoded = decoder.item(version, input, false, registries, PortableNbtTest.MODEL);
            return new Outcome(withoutWirePatch(decoded), input.readerIndex() - header, null);
        } catch (RuntimeException failure) {
            return new Outcome(null, -1, failure.getClass().getName() + ": " + failure.getMessage());
        } finally {
            input.release();
        }
    }

    @SuppressWarnings("unchecked")
    private static Outcome inMetadata(ProtocolVersion version, WireValueDecoder.Registries registries, byte[] item) {
        ByteBuf input = Unpooled.buffer().writeByte(8);
        Wire.writeVarInt(input, ITEM_SERIALIZER);
        int header = input.writerIndex();
        input.writeBytes(item).writeBytes(trailer());
        var first = new Outcome[1];
        try {
            decoder.metadata(
                    version, input, registries, PortableNbtTest.MODEL, (index, kind, value, offset, length) -> {
                        assertEquals("item", kind);
                        var decoded = (WireValueDecoder.DecodedItem<NbtValue>) value;
                        assertNull(decoded.wirePatch());
                        first[0] = new Outcome(withoutWirePatch(decoded), offset + length - header, null);
                        throw new FirstEntry();
                    });
            throw new AssertionError("No entry");
        } catch (FirstEntry read) {
            return first[0];
        } catch (RuntimeException failure) {
            return new Outcome(null, -1, failure.getClass().getName() + ": " + failure.getMessage());
        } finally {
            input.release();
        }
    }

    /** Ends a metadata read at its first entry, the stack; the bytes after it belong to no stack. */
    private static final class FirstEntry extends RuntimeException {
        FirstEntry() {
            super(null, null, false, false);
        }
    }

    /** The bytes after the stack, the same in both reads for a stack that runs into them. */
    private static byte[] trailer() {
        byte[] trailer = new byte[16];
        Arrays.fill(trailer, (byte) 255);
        return trailer;
    }

    private static WireValueDecoder.DecodedItem<NbtValue> withoutWirePatch(
            WireValueDecoder.DecodedItem<NbtValue> item) {
        return new WireValueDecoder.DecodedItem<>(
                item.id(), item.count(), item.components(), item.componentLayouts(), item.componentEncodings(), null);
    }

    /** {@code version}'s model registries with one wire enchantment; any other enchantment ID is unknown. */
    private static WireValueDecoder.Registries registries(ProtocolVersion version) {
        var data = ModelRegistryData.load(version);
        return new WireValueDecoder.Registries() {
            public String name(String registry, int id) {
                if (registry.equals("minecraft:enchantment")) {
                    if (id == 0) return "minecraft:efficiency";
                    throw new MalformedPacketException("Unknown wire enchantment ID " + id);
                }
                return data.registry(registry).name(id);
            }

            public int id(String registry, String name) {
                if (registry.equals("minecraft:enchantment")) return name.equals("minecraft:efficiency") ? 0 : -1;
                return data.registry(registry).id(name);
            }
        };
    }

    private static byte[] item(Random random, ProtocolVersion version) {
        ByteBuf output = Unpooled.buffer();
        try {
            if (random.nextInt(3) == 0) header(random, output);
            else written(random, version, output);
            byte[] item = ByteBufUtil.getBytes(output);
            switch (random.nextInt(8)) {
                case 0 -> item = Arrays.copyOf(item, random.nextInt(item.length + 1));
                case 1 -> {
                    if (item.length > 0) item[random.nextInt(item.length)] ^= (byte) (1 << random.nextInt(8));
                }
                case 2 -> {
                    if (item.length > 0) item[random.nextInt(item.length)] = (byte) random.nextInt(256);
                }
                default -> {}
            }
            return item;
        } finally {
            output.release();
        }
    }

    /** A hand-framed count, item ID and component counts, with removal markers or garbage after them. */
    private static void header(Random random, ByteBuf output) {
        int[] counts = {-3, -1, 0, 0, 1, 2, 64, 99, 127, 128, 300, Integer.MAX_VALUE};
        int count = counts[random.nextInt(counts.length)];
        Wire.writeVarInt(output, count);
        int[] ids = {0, 1, 2, 30, 900, 1_500, 100_000, -1};
        Wire.writeVarInt(output, ids[random.nextInt(ids.length)]);
        switch (random.nextInt(6)) {
            case 0, 1, 2 -> {
                Wire.writeVarInt(output, 0);
                Wire.writeVarInt(output, 0);
            }
            case 3 -> {
                int markers = 1 + random.nextInt(3);
                Wire.writeVarInt(output, 0);
                Wire.writeVarInt(output, markers);
                for (int i = 0; i < markers; i++) Wire.writeVarInt(output, random.nextInt(120));
            }
            case 4 -> {
                Wire.writeVarInt(output, random.nextBoolean() ? 600 : -1);
                Wire.writeVarInt(output, 0);
            }
            default -> {
                byte[] garbage = new byte[random.nextInt(8)];
                random.nextBytes(garbage);
                output.writeBytes(garbage);
            }
        }
    }

    /** A stack the schema's own writer frames, with a few simple, compound and registry-backed components. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void written(Random random, ProtocolVersion version, ByteBuf output) {
        var types = PrivateCodecService.types(version);
        var ids = ModelRegistryData.load(version).registry("minecraft:data_component_type");
        var items = ModelRegistryData.load(version).registry("minecraft:item");
        String[] names = {"damage", "max_stack_size", "repair_cost", "glider", "custom_data", "enchantments"};
        var data = new ArrayList<StructuredData<?>>();
        for (int i = random.nextInt(4); i > 0; i--) {
            String name = names[random.nextInt(names.length)];
            int id = ids.id("minecraft:" + name);
            if (id < 0) continue;
            StructuredDataKey key = types.structuredData().key(id);
            if (data.stream().anyMatch(present -> present.key() == key)) continue;
            if (random.nextInt(4) == 0) {
                data.add(StructuredData.empty(key, id));
                continue;
            }
            Object value = switch (name) {
                case "glider" -> Unit.INSTANCE;
                case "custom_data" -> {
                    var tag = new CompoundTag();
                    tag.putInt("answer", random.nextInt());
                    yield tag;
                }
                case "enchantments" -> {
                    var enchantments = new Enchantments(true);
                    enchantments.add(random.nextInt(3) == 0 ? 1 + random.nextInt(4) : 0, 1 + random.nextInt(5));
                    yield enchantments;
                }
                default -> random.nextInt(100);
            };
            data.add(StructuredData.of(key, value, id));
        }
        int item = random.nextInt(10) == 0 ? 0 : items.id(random.nextBoolean() ? "minecraft:stone" : "minecraft:stick");
        int count = random.nextInt(10) == 0 ? 0 : 1 + random.nextInt(64);
        var stack = new StructuredItem(item, count, new StructuredDataContainer(data.toArray(new StructuredData[0])));
        types.item().write(output, stack);
    }
}
