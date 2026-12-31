package ac.cult.cultac.codec;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredData;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataContainer;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataKey;
import ac.cult.shaded.vialib.api.minecraft.item.StructuredItem;
import ac.cult.shaded.vialib.nbt.tag.StringTag;
import ac.cult.shaded.vialib.nbt.tag.Tag;
import io.netty.buffer.ByteBuf;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ComponentEncodingScratchTest {
    @Test
    void publicComponentEncodingPreservesDefensiveCopiesAndAdoptingSharesReadOnlyBytes() {
        byte[] raw = new byte[] {1, 2, 3};
        var refs = new HashMap<String, Map<Integer, String>>();
        var inner = new HashMap<Integer, String>();
        inner.put(1, "minecraft:sharpness");
        refs.put("minecraft:enchantment", inner);

        var encoding = new WireValueDecoder.ComponentEncoding(774, raw, refs);
        raw[0] = 99;
        inner.put(1, "minecraft:smite");
        refs.clear();
        assertArrayEquals(new byte[] {1, 2, 3}, encoding.bytes());
        assertEquals(Map.of("minecraft:enchantment", Map.of(1, "minecraft:sharpness")), encoding.references());
        byte[] out = encoding.bytes();
        out[2] = 77;
        assertArrayEquals(new byte[] {1, 2, 3}, encoding.bytes());

        byte[] owned = new byte[] {4, 5, 6};
        var immutableRefs = Map.of("minecraft:enchantment", Map.of(2, "minecraft:unbreaking"));
        var adopted = WireValueDecoder.ComponentEncoding.adopting(774, owned, immutableRefs, Map.of());
        assertSame(owned, adopted.sharedBytes());
        assertSame(immutableRefs, adopted.references());
        assertArrayEquals(new byte[] {4, 5, 6}, adopted.bytes());
        assertNotSame(owned, adopted.bytes());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void encodingsReuseBoundedScratchAndDropOversizedBuffers() throws Exception {
        try (var decoder = new PrivateCodecService()) {
            var version = ProtocolVersion.MODEL;
            var types = PrivateCodecService.types(version);
            var ids = ModelRegistryData.load(version).registry("minecraft:data_component_type");
            var names = new WireValueDecoder.Registries() {
                @Override
                public String name(String registry, int id) {
                    return ModelRegistryData.load(version).registry(registry).name(id);
                }

                @Override
                public int id(String registry, String name) {
                    return ModelRegistryData.load(version).registry(registry).id(name);
                }
            };
            int stone = names.id("minecraft:item", "minecraft:stone");
            int customNameId = ids.id("minecraft:custom_name");
            int loreId = ids.id("minecraft:lore");
            StructuredDataKey customName = types.structuredData().key(customNameId);
            StructuredDataKey lore = types.structuredData().key(loreId);
            var smallItem = new StructuredItem(
                    stone, 1, new StructuredDataContainer(new StructuredData<?>[] {
                        StructuredData.of(customName, new StringTag("short"), customNameId)
                    }));
            var chunk = new StringTag("x".repeat(20_000));
            var bigItem = new StructuredItem(
                    stone, 1, new StructuredDataContainer(new StructuredData<?>[] {
                        StructuredData.of(lore, new Tag[] {chunk, chunk, chunk, chunk}, loreId)
                    }));
            var mappings = decoder.mappings(version, ProtocolVersion.MODEL);
            Field scratchField = ComponentValues.class.getDeclaredField("SCRATCH");
            scratchField.setAccessible(true);
            var threadLocal = (ThreadLocal<WeakReference<ByteBuf>>) scratchField.get(null);
            threadLocal.remove();

            var first = ComponentValues.components(smallItem, new ValueContext(names, version, mappings))
                    .encodings(64);
            WeakReference<ByteBuf> ref1 = threadLocal.get();
            assertNotNull(ref1);
            ByteBuf buf1 = ref1.get();
            assertNotNull(buf1);
            assertEquals(0, buf1.readableBytes());
            assertTrue(buf1.capacity() <= 65536);

            var second = ComponentValues.components(smallItem, new ValueContext(names, version, mappings))
                    .encodings(64);
            assertSame(buf1, threadLocal.get().get());
            assertArrayEquals(
                    first.get("minecraft:custom_name").bytes(),
                    second.get("minecraft:custom_name").bytes());

            var huge = ComponentValues.components(bigItem, new ValueContext(names, version, mappings))
                    .encodings(90_000);
            assertTrue(huge.get("minecraft:lore").bytes().length > 65536);
            assertNull(threadLocal.get(), "oversized scratch buffer must not be retained");

            var after = ComponentValues.components(smallItem, new ValueContext(names, version, mappings))
                    .encodings(64);
            assertArrayEquals(
                    first.get("minecraft:custom_name").bytes(),
                    after.get("minecraft:custom_name").bytes());
            assertTrue(threadLocal.get().get().capacity() <= 65536);
        }
    }
}
