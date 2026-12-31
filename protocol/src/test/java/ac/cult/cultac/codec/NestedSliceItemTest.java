package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.cultac.protocol.PlayerTextCodec;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredData;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataContainer;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataKey;
import ac.cult.shaded.vialib.api.minecraft.item.Item;
import ac.cult.shaded.vialib.api.minecraft.item.StructuredItem;
import ac.cult.shaded.vialib.api.type.types.item.StructuredDataTypeBase;
import ac.cult.shaded.vialib.nbt.tag.StringTag;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A stack in a nested slice, which netty duplicates at the root buffer's indices, decodes as it does in a plain buffer. */
class NestedSliceItemTest {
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

    @Test
    void nestedSlicesDecodeAsPlainBuffers() {
        for (var version : ProtocolVersion.values()) {
            var registries = registries(version);
            byte[] item = stack(version);
            String read = read(version, registries, Unpooled.wrappedBuffer(item));
            String reused = reused(version, registries, Unpooled.wrappedBuffer(item));
            byte[] entry = ByteBufUtil.getBytes(Unpooled.buffer()
                    .writeByte(8)
                    .writeByte(ITEM_SERIALIZER)
                    .writeBytes(item)
                    .writeByte(255));
            String metadata = metadata(version, registries, Unpooled.wrappedBuffer(entry));
            // The shifts include the distance between two of the stack's components.
            for (int shift = 1; shift <= item.length; shift++) {
                for (boolean direct : new boolean[] {false, true}) {
                    var allocator = PooledByteBufAllocator.DEFAULT;
                    ByteBuf root = direct ? allocator.directBuffer() : allocator.heapBuffer();
                    root.writeZero(shift).writeBytes(item).writeZero(shift).writeBytes(entry);
                    ByteBuf outer = root.readRetainedSlice(root.writerIndex());
                    ByteBuf nested = outer.slice(shift, item.length);
                    String name = version + " shift " + shift + " direct " + direct;
                    assertNotEquals(nested.readerIndex(), nested.duplicate().readerIndex(), name);
                    assertEquals(read, read(version, registries, nested), name);
                    nested.readerIndex(0);
                    assertEquals(reused, reused(version, registries, nested), name);
                    ByteBuf packet = outer.slice(shift + item.length + shift, entry.length);
                    assertNotEquals(packet.readerIndex(), packet.duplicate().readerIndex(), name);
                    assertEquals(metadata, metadata(version, registries, packet), name);
                    outer.release();
                    root.release();
                }
            }
        }
    }

    /** A named stack inside a length-prefixed container component: the cuts are positions in the buffer handed in. */
    @Test
    void textCutsOfNestedSlicesArePositionsInTheSlice() {
        for (var version : ProtocolVersion.values()) {
            if (!version.atLeast(ProtocolVersion.V1_21_5)) continue;
            var types = PrivateCodecService.types(version);
            var model = ModelRegistryData.load(version);
            int item = model.registry("minecraft:item").id("minecraft:stone");
            var named = new StructuredItem(item, 1, new StructuredDataContainer(new StructuredData<?>[] {
                component(types.structuredData(), model, "custom_name", new StringTag("Bob"))
            }));
            var holder = new StructuredItem(item, 1, new StructuredDataContainer(new StructuredData<?>[] {
                component(types.structuredData(), model, "container", new Item[] {named})
            }));
            ByteBuf output = Unpooled.buffer();
            types.lengthPrefixedItem().write(output, holder);
            byte[] stack = ByteBufUtil.getBytes(output);
            var values = new PlayerTextValues(version);
            List<String> plain = cuts(values, Unpooled.wrappedBuffer(stack));
            assertFalse(plain.isEmpty(), version.toString());

            ByteBuf root =
                    PooledByteBufAllocator.DEFAULT.heapBuffer().writeZero(5).writeBytes(stack);
            ByteBuf outer = root.readRetainedSlice(root.writerIndex());
            ByteBuf nested = outer.slice(5, stack.length);
            assertNotEquals(nested.readerIndex(), nested.duplicate().readerIndex());
            assertEquals(plain, cuts(values, nested), version.toString());
            outer.release();
            root.release();
        }
    }

    private static List<String> cuts(PlayerTextValues values, ByteBuf input) {
        var cuts = new ArrayList<String>();
        values.creativeStack(input, new PlayerTextCodec.Cuts() {
            @Override
            public void cut(int start, int end, byte[] replacement) {
                cuts.add(start + ".." + end + " " + ByteBufUtil.hexDump(replacement));
            }

            @Override
            public String skin(String textures) {
                return null;
            }

            @Override
            public void work(int units) {}
        });
        return cuts;
    }

    private static String read(ProtocolVersion version, WireValueDecoder.Registries registries, ByteBuf input) {
        var item = decoder.item(version, input, false, registries, PortableNbtTest.MODEL);
        return describe(item) + " to " + input.readerIndex();
    }

    private static String reused(ProtocolVersion version, WireValueDecoder.Registries registries, ByteBuf input) {
        return decoder.item(
                version, input, registries, PortableNbtTest.MODEL, new WireValueDecoder.ItemReuse<NbtValue, String>() {
                    @Override
                    public String reuse(ByteBuf buffer) {
                        return null;
                    }

                    @Override
                    public String decoded(
                            WireValueDecoder.DecodedItem<NbtValue> item, ByteBuf buffer, int start, int end) {
                        return describe(item) + " " + start + ".." + end + " to " + buffer.readerIndex();
                    }
                });
    }

    /** The entries read with a tag factory and without one. */
    private static String metadata(ProtocolVersion version, WireValueDecoder.Registries registries, ByteBuf input) {
        var plain = decoder.metadata(version, input.slice(), registries).getFirst();
        var tagged = decoder.metadata(version, input, registries, PortableNbtTest.MODEL)
                .getFirst();
        var item = (WireValueDecoder.ItemValue) plain.value();
        return item.id() + " " + item.count() + " " + ByteBufUtil.hexDump(item.components()) + " " + plain.offset()
                + "+" + plain.length() + " " + tagged;
    }

    private static String describe(WireValueDecoder.DecodedItem<NbtValue> item) {
        return item.id() + " " + item.count() + " " + item.components() + " "
                + ByteBufUtil.hexDump(item.wirePatch().bytes());
    }

    /** Four components of one width, so a shift by one component's width lands on the next. */
    private static byte[] stack(ProtocolVersion version) {
        var types = PrivateCodecService.types(version);
        var model = ModelRegistryData.load(version);
        String[] names = {"max_stack_size", "max_damage", "damage", "repair_cost"};
        var data = new StructuredData<?>[names.length];
        for (int i = 0; i < names.length; i++) {
            data[i] = component(types.structuredData(), model, names[i], 10 + i);
        }
        ByteBuf output = Unpooled.buffer();
        int item = model.registry("minecraft:item").id("minecraft:stone");
        types.item().write(output, new StructuredItem(item, 1, new StructuredDataContainer(data)));
        return ByteBufUtil.getBytes(output);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static StructuredData<?> component(
            StructuredDataTypeBase schema, ModelRegistryData model, String name, Object value) {
        int id = model.registry("minecraft:data_component_type").id("minecraft:" + name);
        return StructuredData.of((StructuredDataKey) schema.key(id), value, id);
    }

    private static WireValueDecoder.Registries registries(ProtocolVersion version) {
        var data = ModelRegistryData.load(version);
        return new WireValueDecoder.Registries() {
            @Override
            public String name(String registry, int id) {
                return data.registry(registry).name(id);
            }

            @Override
            public int id(String registry, String name) {
                return data.registry(registry).id(name);
            }
        };
    }
}
