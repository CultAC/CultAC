package ac.cult.cultac.protocol.codec.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.UnsupportedOnVersionException;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** ServerboundPlayerActionPacket.Action by ordinal on each wire; 26.4 placed CANCEL_USE_ITEM at 7. */
class PlayerActionCodecTest {
    private static final List<PlayerAction> V1_21_3 = List.of(
            PlayerAction.START_DESTROY_BLOCK,
            PlayerAction.ABORT_DESTROY_BLOCK,
            PlayerAction.STOP_DESTROY_BLOCK,
            PlayerAction.DROP_ALL_ITEMS,
            PlayerAction.DROP_ITEM,
            PlayerAction.RELEASE_USE_ITEM,
            PlayerAction.SWAP_ITEM_WITH_OFFHAND);
    private static final List<PlayerAction> V26_3 = List.of(
            PlayerAction.START_DESTROY_BLOCK,
            PlayerAction.CHANGE_DESTROY_DIRECTION,
            PlayerAction.ABORT_DESTROY_BLOCK,
            PlayerAction.STOP_DESTROY_BLOCK,
            PlayerAction.DROP_ALL_ITEMS,
            PlayerAction.DROP_ITEM,
            PlayerAction.RELEASE_USE_ITEM,
            PlayerAction.SWAP_ITEM_WITH_OFFHAND,
            PlayerAction.STAB);
    private static final List<PlayerAction> V26_4 = List.of(
            PlayerAction.START_DESTROY_BLOCK,
            PlayerAction.CHANGE_DESTROY_DIRECTION,
            PlayerAction.ABORT_DESTROY_BLOCK,
            PlayerAction.STOP_DESTROY_BLOCK,
            PlayerAction.DROP_ALL_ITEMS,
            PlayerAction.DROP_ITEM,
            PlayerAction.RELEASE_USE_ITEM,
            PlayerAction.CANCEL_USE_ITEM,
            PlayerAction.SWAP_ITEM_WITH_OFFHAND,
            PlayerAction.STAB);

    @Test
    void everyWireReadsAndWritesItsOwnOrdinals() {
        assertWire(ProtocolVersion.V1_21_3, V1_21_3);
        assertWire(ProtocolVersion.V1_21_9, V1_21_3);
        var withStab = new ArrayList<>(V1_21_3);
        withStab.add(PlayerAction.STAB);
        assertWire(ProtocolVersion.V1_21_11, withStab);
        assertWire(ProtocolVersion.V26_2, withStab);
        assertWire(ProtocolVersion.V26_3, V26_3);
        assertWire(ProtocolVersion.V26_4, V26_4);
    }

    private static void assertWire(ProtocolVersion version, List<PlayerAction> ordinals) {
        var runtime = ProtocolRuntime.create(ProtocolData.load(version));
        int id = runtime.data()
                .packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND)
                .id("minecraft:player_action");
        ByteBuf bytes = Unpooled.buffer();
        ByteBuf written = Unpooled.buffer();
        try {
            for (int ordinal = 0; ordinal < ordinals.size(); ordinal++) {
                // Action, position, direction, sequence.
                bytes.clear();
                Wire.writeVarInt(bytes, ordinal);
                Wire.writeBlockPos(bytes, new BlockPos(-3, 70, 12));
                bytes.writeByte(Direction.UP.ordinal());
                Wire.writeVarInt(bytes, 41);
                var expected =
                        new ServerboundPlayerAction(ordinals.get(ordinal), new BlockPos(-3, 70, 12), Direction.UP, 41);
                assertEquals(
                        expected,
                        runtime.decode(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND, id, bytes.duplicate()),
                        version + " " + ordinal);
                assertEquals(ordinal, ordinals.get(ordinal).wireId(version));
                written.clear();
                runtime.encode(ConnectionPhase.PLAY, ServerboundPackets.PLAYER_ACTION, expected, written);
                assertEquals(id, Wire.readVarInt(written));
                assertEquals(ByteBufUtil.hexDump(bytes), ByteBufUtil.hexDump(written), version + " " + ordinal);
            }
            for (int invalid : new int[] {-1, ordinals.size()}) {
                bytes.clear();
                Wire.writeVarInt(bytes, invalid);
                Wire.writeBlockPos(bytes, new BlockPos(0, 0, 0));
                bytes.writeByte(0);
                Wire.writeVarInt(bytes, 0);
                assertThrows(
                        MalformedPacketException.class,
                        () -> runtime.decode(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND, id, bytes.duplicate()),
                        version + " " + invalid);
            }
            for (PlayerAction action : PlayerAction.values()) {
                if (ordinals.contains(action)) continue;
                assertThrows(UnsupportedOnVersionException.class, () -> action.wireId(version), version + " " + action);
            }
        } finally {
            bytes.release();
            written.release();
        }
    }
}
