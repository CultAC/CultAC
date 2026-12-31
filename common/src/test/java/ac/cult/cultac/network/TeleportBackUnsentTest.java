package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * ClientPacketListener#handleMovePlayer moves the player and leaves LocalPlayer#xLast. A flight the server sets back
 * makes the same first step from the same place each time, and a tick that ends on the position sent before the
 * teleport sends nothing.
 */
class TeleportBackUnsentTest {
    private static final Vec3 SENT = new Vec3(0.5, FLOOR_Y, 0.98);
    private static final Vec3 SET_BACK = new Vec3(0.5, FLOOR_Y, 1.3);
    /** Only the row at z 0 leads past the wall to the target, and it is open to the eye at {@link #SENT} alone. */
    private static final BlockPos TARGET = new BlockPos(4, FLOOR_Y + 1, 0);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aTickThatEndsOnTheSentPositionPicksFromIt(ClientVersion version) throws Exception {
        try (var s = setBack(version, GameMode.SPECTATOR)) {
            s.endTick();
            assertEquals(SENT, s.f.player.pickPosition());
            useOn(s);
            assertFalse(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
        }
    }

    @Test
    void aFlyingPlayerPicksFromItToo() throws Exception {
        try (var s = setBack(ClientVersion.V_1_21_11, GameMode.CREATIVE)) {
            s.f.player.isFlying = true;
            s.endTick();
            assertEquals(SENT, s.f.player.pickPosition());
        }
    }

    @Test
    void aTickThatReportsTheTeleportsPositionPicksFromThere() throws Exception {
        try (var s = setBack(ClientVersion.V_26_2, GameMode.SPECTATOR)) {
            s.move(SET_BACK, false);
            s.endTick();
            useOn(s);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
        }
    }

    @Test
    void aPositionReportedAfterwardsEndsThePickFromTheSentOne() throws Exception {
        try (var s = setBack(ClientVersion.V_26_2, GameMode.SPECTATOR)) {
            s.endTick();
            s.move(SET_BACK, false);
            s.endTick();
            useOn(s);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
        }
    }

    /** The client answers the teleport before the tick it runs next, so a use of that tick is picked from there. */
    @Test
    void theTickOfTheTeleportPicksFromIt() throws Exception {
        try (var s = setBack(ClientVersion.V_26_2, GameMode.SPECTATOR)) {
            useOn(s);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
        }
    }

    private static Session setBack(ClientVersion version, GameMode mode) throws Exception {
        Session s = new Session(0, SENT, -90F, 0F);
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
        block(s, TARGET);
        block(s, new BlockPos(1, FLOOR_Y, 1));
        block(s, new BlockPos(1, FLOOR_Y + 1, 1));
        s.move(SENT, true);
        s.endTick();
        s.settle();
        s.f.player.gamemode = mode;
        s.f.teleport(SET_BACK, new RelativeFlag(0));
        assertEquals(SET_BACK, s.f.player.pickPosition());
        s.flags.clear();
        return s;
    }

    private static void block(Session s, BlockPos pos) {
        s.f.player.compensatedWorld.updateBlock(
                pos, DataTables.defaults().registry().block("minecraft:stone").defaultState());
    }

    private static void useOn(Session s) {
        ByteBuf frame = s.f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
        Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
        Wire.writeBlockPos(frame, TARGET);
        Wire.writeVarInt(frame, Direction.WEST.ordinal());
        frame.writeFloat(0F).writeFloat(0.62F).writeFloat(0.9F);
        frame.writeBoolean(false).writeBoolean(false);
        Wire.writeVarInt(frame, 1);
        s.f.fixture.channel.writeInbound(frame);
    }
}
