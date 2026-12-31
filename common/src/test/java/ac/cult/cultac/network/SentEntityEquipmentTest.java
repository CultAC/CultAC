package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.TrackerData;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** On a connection's model wire and on an older one, equipment of an entity the server sent is read by item. */
class SentEntityEquipmentTest {
    private static final int SENT = 42, UNKNOWN = 43, DAMAGE = 5;

    @Test
    void onlyASaddleOfASentEntityKeepsItsComponents() throws Exception {
        for (var version : List.of(ProtocolVersion.MODEL, ProtocolVersion.V1_21_11)) {
            try (var services = new RecordConsumerServices();
                    var fixture = RecordReceiveFixture.olderHost(version)) {
                var read = new ArrayList<InventoryPackets.Equipment>();
                fixture.registrar.register(routes -> routes.sendRoute(
                        fixture.registrar.runtime().typeForKey("clientbound.set_equipment"),
                        PacketListenerPriority.NORMAL,
                        (event, player, packet) -> read.add((InventoryPackets.Equipment) packet)));
                var entities = fixture.player.compensatedEntities;
                entities.serverPositionsMap.put(SENT, new TrackerData(0, 64, 0, 0, 0, EntityTypeIds.PLAYER, 0));
                int[] ids = {SENT, UNKNOWN, fixture.player.entityID};
                for (int id : ids) assertTrue(fixture.channel.writeOutbound(equipment(fixture, version, id)));
                assertEquals(ids.length, read.size(), version.toString());
                for (int index = 0; index < ids.length; index++) {
                    var packet = read.get(index);
                    assertEquals(ids[index], packet.entityId());
                    var sword = packet.slots().get(0).item();
                    assertEquals("minecraft:diamond_sword", sword.itemKey());
                    assertEquals(ids[index] == SENT ? 0 : DAMAGE, sword.getDamageValue(), version + " " + ids[index]);
                    var saddle = packet.slots().get(1).item();
                    assertEquals("minecraft:diamond_pickaxe", saddle.itemKey());
                    assertEquals(DAMAGE, saddle.getDamageValue());
                }
            }
        }
    }

    /** set_equipment with a damaged sword in MAINHAND and a damaged pickaxe in SADDLE. */
    private static ByteBuf equipment(RecordReceiveFixture fixture, ProtocolVersion version, int entity) {
        var frame = Unpooled.buffer();
        Wire.writeVarInt(
                frame,
                fixture.data
                        .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                        .id("minecraft:set_equipment"));
        Wire.writeVarInt(frame, entity);
        frame.writeByte(128);
        damaged(frame, version, "minecraft:diamond_sword");
        frame.writeByte(7);
        damaged(frame, version, "minecraft:diamond_pickaxe");
        return frame;
    }

    private static void damaged(ByteBuf output, ProtocolVersion version, String item) {
        var names = ModelRegistryData.load(version);
        Wire.writeVarInt(output, 1);
        Wire.writeVarInt(output, names.registry("minecraft:item").id(item));
        Wire.writeVarInt(output, 1);
        Wire.writeVarInt(output, 0);
        Wire.writeVarInt(output, names.registry("minecraft:data_component_type").id("minecraft:damage"));
        Wire.writeVarInt(output, DAMAGE);
    }
}
