package ac.cult.cultac.network.codec;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

/** Recorded inventory wire values, as hex after the packet ID, read through the connection's codecs. */
public final class RecordedInventoryValues {
    private RecordedInventoryValues() {}

    public static InventoryClick click(ProtocolVersion version, String hex) {
        var values = new ModelInventoryValues(ProtocolCodecs.decoder(), version, registries(version));
        var input = Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump(hex));
        return (InventoryClick) values.read(input, "minecraft:container_click");
    }

    /** A stack in packet framing, as container_set_slot carries it. */
    public static SimItemStack stack(ProtocolVersion version, String hex) {
        var values = new ModelItemValues(ProtocolCodecs.decoder(), version, registries(version), ItemUtil.modelItems());
        return values.item(Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump(hex)), false);
    }

    private static WireRegistryState registries(ProtocolVersion version) {
        return new WireRegistryState(version, () -> null);
    }
}
