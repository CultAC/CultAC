package ac.cult.cultac.protocol;

import static ac.cult.cultac.protocol.ConnectionPhase.CONFIGURATION;
import static ac.cult.cultac.protocol.ConnectionPhase.PLAY;
import static ac.cult.cultac.protocol.PacketDirection.CLIENTBOUND;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.Packets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundShowDialog;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * ConfigurationProtocols and GameProtocols each register their own CLIENTBOUND_SHOW_DIALOG and CLIENTBOUND_CLEAR_DIALOG;
 * the configuration show_dialog carries Dialog.CONTEXT_FREE_STREAM_CODEC, the play one Dialog.STREAM_CODEC.
 */
class ConfigurationDialogTest {
    private static final ProtocolRuntime MODEL =
            ProtocolRuntime.create(ProtocolData.load(ProtocolVersion.V26_3), Packets.all());

    @Test
    void configurationDialogsHaveNoPlayFamilyAndForwardUndecoded() {
        for (var packets : wires()) {
            var wire = packets.observed();
            for (String name : List.of("show_dialog", "clear_dialog")) {
                String label = wire.data().version() + " configuration " + name;
                ByteBuf input = frame(wire, CONFIGURATION, name);
                if (name.equals("show_dialog")) input.writeBytes(notice());
                byte[] original = ByteBufUtil.getBytes(input);
                try {
                    int id = wire.data().packets(CONFIGURATION, CLIENTBOUND).id("minecraft:" + name);
                    assertNull(packets.type(CONFIGURATION, CLIENTBOUND, id), label);
                    assertNull(
                            packets.readOne(CONFIGURATION, CLIENTBOUND, input, CodecState.EMPTY, type -> true), label);
                    assertEquals(0, input.readerIndex(), label);
                    assertArrayEquals(original, ByteBufUtil.getBytes(input), label);
                } finally {
                    input.release();
                }
            }
        }
    }

    @Test
    void playDialogsStillDecodeAsTheirFamilies() {
        for (var packets : wires()) {
            var wire = packets.observed();
            String label = wire.data().version() + " play";
            ByteBuf show = frame(wire, PLAY, "show_dialog");
            byte[] body = inlineNotice();
            show.writeBytes(body);
            ByteBuf clear = frame(wire, PLAY, "clear_dialog");
            try {
                int showId = wire.data().packets(PLAY, CLIENTBOUND).id("minecraft:show_dialog");
                assertSame(ClientboundPackets.SHOW_DIALOG, packets.type(PLAY, CLIENTBOUND, showId), label);
                var dialog = packets.readOne(PLAY, CLIENTBOUND, show, CodecState.EMPTY, type -> true);
                assertArrayEquals(body, ((ClientboundShowDialog) dialog).body().bytes(), label);
                var cleared = packets.readOne(PLAY, CLIENTBOUND, clear, CodecState.EMPTY, type -> true);
                assertSame(ClientboundPackets.CLEAR_DIALOG, ((Opaque) cleared).type(), label);
            } finally {
                show.release();
                clear.release();
            }
        }
    }

    /** Every wire with configuration dialogs, natively and translated to the model. */
    private static List<ProjectedPackets> wires() {
        var wires = new ArrayList<ProjectedPackets>();
        for (var version : ProtocolVersion.values()) {
            var data = ProtocolData.load(version);
            if (data.packets(CONFIGURATION, CLIENTBOUND).id("minecraft:show_dialog") < 0) continue;
            var observed = version == ProtocolVersion.V26_3 ? MODEL : MODEL.forData(data);
            wires.add(new ProjectedPackets(observed, MODEL, () -> {
                throw new AssertionError("no dialog reads model values");
            }));
        }
        assertTrue(wires.size() >= 2);
        return wires;
    }

    private static ByteBuf frame(ProtocolRuntime runtime, ConnectionPhase phase, String name) {
        var bytes = Unpooled.buffer();
        Wire.writeVarInt(bytes, runtime.data().packets(phase, CLIENTBOUND).id("minecraft:" + name));
        return bytes;
    }

    /** Dialog.STREAM_CODEC's inline form: holder marker 0, then the context-free dialog. */
    private static byte[] inlineNotice() {
        byte[] nbt = notice();
        byte[] bytes = new byte[nbt.length + 1];
        System.arraycopy(nbt, 0, bytes, 1, nbt.length);
        return bytes;
    }

    /** Dialog.CONTEXT_FREE_STREAM_CODEC: an unnamed network NBT compound of a notice dialog. */
    private static byte[] notice() {
        var out = new ByteArrayOutputStream();
        out.write(10);
        string(out, "type", "minecraft:notice");
        string(out, "title", "Rules");
        out.write(0);
        return out.toByteArray();
    }

    private static void string(ByteArrayOutputStream out, String key, String value) {
        out.write(8);
        utf(out, key);
        utf(out, value);
    }

    private static void utf(ByteArrayOutputStream out, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.write(bytes.length >> 8);
        out.write(bytes.length);
        out.writeBytes(bytes);
    }
}
