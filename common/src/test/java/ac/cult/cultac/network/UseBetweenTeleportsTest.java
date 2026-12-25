package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Minecraft#runTick handles every packet before Minecraft#tick picks. A client that takes two teleports in one tick
 * answers both, and its use of that tick is picked from the second one's position, in the columns it still holds.
 */
class UseBetweenTeleportsTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 FAR_AWAY = new Vec3(12000, 100, 12000);
    private static final Vec3 BACK = new Vec3(0.5, FLOOR_Y, 6.5);
    /** Three blocks east of {@link #BACK}, out of reach and behind the wall from {@link #START}. */
    private static final BlockPos BESIDE_BACK = new BlockPos(4, FLOOR_Y + 1, 6);

    private static final BlockPos BESIDE_START = new BlockPos(4, FLOOR_Y + 1, 0);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aUseAfterBothAnswersIsPickedFromTheSecondPosition(ClientVersion version) throws Exception {
        try (var s = session(version)) {
            teleportTwice(s);
            useOn(s, BESIDE_BACK);
            assertFalse(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
            assertFalse(s.flags.containsKey("FarPlace"), s.flags.toString());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aUseOnABlockBesideTheOldPositionFlags(ClientVersion version) throws Exception {
        try (var s = session(version)) {
            teleportTwice(s);
            useOn(s, BESIDE_START);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
        }
    }

    private static void teleportTwice(Session s) {
        int transaction = s.f.player.sendTrailingTransaction();
        s.f.player
                .getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(FAR_AWAY, Vec3.ZERO, transaction, new RelativeFlag(0), true, 1001, 0, 0, 0, 0);
        int next = s.f.player.sendTrailingTransaction();
        s.f.player
                .getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(BACK, Vec3.ZERO, next, new RelativeFlag(0), true, 1002, 0, 0, -90, 0);
        accept(s, 1001, transaction, FAR_AWAY, 0);
        accept(s, 1002, next, BACK, -90);
        assertEquals(BACK, s.f.player.pickPosition());
        s.flags.clear();
    }

    /** ClientPacketListener#handleMovePlayer's acceptance, which carries the position it took on this wire. */
    private static void accept(Session s, int id, int transaction, Vec3 target, float yaw) {
        s.f.pongThrough(transaction);
        var packet = new ServerboundAcceptTeleportation(id, new Vec3d(target.x, target.y, target.z), yaw, 0);
        new PacketServerTeleport()
                .onAcceptTeleportation(
                        s.f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), s.f.player, packet);
    }

    private static Session session(ClientVersion version) throws Exception {
        Session s = new Session(0, START, -90F, 0F);
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
        for (BlockPos pos : new BlockPos[] {
            BESIDE_BACK, BESIDE_START, new BlockPos(1, FLOOR_Y, 3), new BlockPos(1, FLOOR_Y + 1, 3)
        }) {
            s.f.player.compensatedWorld.updateBlock(
                    pos, DataTables.defaults().registry().block("minecraft:stone").defaultState());
        }
        s.move(START, true);
        s.endTick();
        s.settle();
        return s;
    }

    private static void useOn(Session s, BlockPos pos) {
        ByteBuf frame = s.f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
        Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
        Wire.writeBlockPos(frame, pos);
        Wire.writeVarInt(frame, Direction.WEST.ordinal());
        frame.writeFloat(0F).writeFloat(0.62F).writeFloat(0.5F);
        frame.writeBoolean(false).writeBoolean(false);
        Wire.writeVarInt(frame, 1);
        s.f.fixture.channel.writeInbound(frame);
    }
}
