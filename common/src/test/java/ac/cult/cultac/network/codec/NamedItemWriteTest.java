package ac.cult.cultac.network.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.inventory.ItemUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class NamedItemWriteTest {
    @ParameterizedTest
    @EnumSource(ProtocolVersion.class)
    void anAuthoredItemNameWithTranslationsReachesTheWire(ProtocolVersion version) {
        var values = new ModelItemValues(
                ProtocolCodecs.decoder(), version, new WireRegistryState(version, () -> null), ItemUtil.modelItems());
        var translated = new LinkedHashMap<String, NbtValue>();
        translated.put("translate", new NbtValue.Text("key.sodium.example"));
        translated.put("fallback", new NbtValue.Text(""));
        var name = new LinkedHashMap<String, NbtValue>();
        name.put("text", new NbtValue.Text("n0|"));
        name.put("extra", new NbtValue.Sequence(List.of(new NbtValue.Compound(translated))));
        SimItemStack stack = ItemUtil.modelItems().stack("minecraft:paper", 1);
        stack.setComponent("minecraft:custom_name", new NbtValue.Compound(name));

        ByteBuf output = Unpooled.buffer();
        values.write(output, stack);
        SimItemStack read = values.sentItem(output);

        assertEquals(0, output.readableBytes());
        assertEquals(stack.patch(), read.patch());
    }
}
