package ac.cult.cultac.protocol.codec.connection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolContext;
import ac.cult.cultac.protocol.ProtocolResolutionException;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

class OpenScreenCodecTest {
    private final OpenScreenCodec codec = new OpenScreenCodec();

    @Test
    void anAuthoredAnvilReadsBackWithAnEmptyTitleOnEveryRelease() {
        for (var version : ProtocolVersion.values()) {
            ProtocolContext context = context(version);
            ByteBuf wire = Unpooled.buffer();
            codec.write(wire, context, new ClientboundOpenScreen(120, "minecraft:anvil"));
            assertEquals(new ClientboundOpenScreen(120, "minecraft:anvil"), codec.read(wire, context), version.name());
            assertEquals(8, wire.readByte(), version.name());
            assertEquals(0, wire.readShort(), version.name());
            assertEquals(0, wire.readableBytes(), version.name());
        }
    }

    @Test
    void aMenuTheReleaseLacksIsNotWritten() {
        assertThrows(
                ProtocolResolutionException.class,
                () -> codec.write(
                        Unpooled.buffer(),
                        context(ProtocolVersion.MODEL),
                        new ClientboundOpenScreen(1, "minecraft:none")));
    }

    private static ProtocolContext context(ProtocolVersion version) {
        return new ProtocolContext(
                ClientboundPackets.OPEN_SCREEN, ProtocolData.load(version), ConnectionPhase.PLAY, "open_screen", 0, 0);
    }
}
