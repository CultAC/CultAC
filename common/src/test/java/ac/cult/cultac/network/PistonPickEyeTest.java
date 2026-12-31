package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#tick runs Level#tickEntities, whose LocalPlayer#sendPosition reports the position, then
 * Level#tickBlockEntities, where PistonMovingBlockEntity#moveCollidedEntities shoves the player. The next tick's pick
 * and handleKeybinds run from the shoved position before any packet reports it.
 */
class PistonPickEyeTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    /** The player's back is flush with the piston's front face. */
    private static final double START_Z = (double) (0.6F / 2.0F);

    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, START_Z);
    /** Where the head's two sweeps, to z 0.5 and to z 1.0, leave the player. */
    private static final double FIRST_Z = START_Z + 0.51;

    private static final BlockPos PISTON = new BlockPos(0, FLOOR_Y + 1, -1);
    /** Straight east of the player's eyes after the second shove, and after the first. */
    private static final BlockPos SECOND_ROW = new BlockPos(4, FLOOR_Y + 1, 1);

    private static final BlockPos FIRST_ROW = new BlockPos(4, FLOOR_Y + 1, 0);

    @Test
    void aUseAfterAShoveIsPickedFromWhereThePistonLeftThePlayer() throws Exception {
        try (var s = shovedTwice(ClientVersion.V_1_21_11, SECOND_ROW, 0)) {
            useOn(s, SECOND_ROW);
            assertEquals(0, placeFlags(s), s.flags.toString());
        }
    }

    @Test
    void aUseThroughAWallFromWhereThePistonFoundThePlayerFlags() throws Exception {
        try (var s = shovedTwice(ClientVersion.V_1_21_11, FIRST_ROW, 1)) {
            useOn(s, FIRST_ROW);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
            assertTrue(s.flags.containsKey("RotationPlace"), s.flags.toString());
        }
    }

    @Test
    void theSameUseWithNoMovingPistonFlags() throws Exception {
        try (var s = session(ClientVersion.V_1_21_11, new Vec3(0.5, FLOOR_Y, FIRST_Z), SECOND_ROW, 0)) {
            useOn(s, SECOND_ROW);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
            assertTrue(s.flags.containsKey("RotationPlace"), s.flags.toString());
        }
    }

    /** 26.3 sends the position after the block entities. */
    @Test
    void aClientThatReportsAfterThePistonsPicksFromTheReportedPosition() throws Exception {
        try (var s = session(ClientVersion.V_26_3, START, SECOND_ROW, 0)) {
            extend(s, PISTON, Direction.SOUTH);
            tick(s, START);
            assertEquals(START, s.f.player.pickPosition());
        }
    }

    /** PistonMovingBlockEntity#moveStuckEntities carries a player that stands on a moving honey block. */
    @Test
    void aMovingHoneyBlockCarriesThePlayerOnIt() throws Exception {
        BlockPos pusher = new BlockPos(0, FLOOR_Y, -1);
        // The second stands past the block's edge, where Entity#isSupportedBy alone holds it.
        for (Vec3 onHoney : List.of(new Vec3(0.5, FLOOR_Y + 0.9375, 0.5), new Vec3(-0.2, FLOOR_Y + 0.9375, 0.5))) {
            aMovingHoneyBlockCarries(pusher, onHoney);
        }
    }

    private static void aMovingHoneyBlockCarries(BlockPos pusher, Vec3 onHoney) throws Exception {
        try (var s = session(ClientVersion.V_1_21_11, onHoney, SECOND_ROW, 0)) {
            block(s, PISTON, "minecraft:air");
            piston(s, pusher, "south");
            block(s, new BlockPos(0, FLOOR_Y, 0), "minecraft:honey_block");
            settle(s);
            extend(s, pusher, Direction.SOUTH);
            s.f.player.onGround = true;
            tick(s, onHoney);
            assertPick(onHoney.add(new Vec3(0, 0, 0.5)), s.f.player.pickPosition());
        }
    }

    /** The first shove is reported, the second is not. */
    private static Session shovedTwice(ClientVersion version, BlockPos target, int wallZ) throws Exception {
        Session s = session(version, START, target, wallZ);
        extend(s, PISTON, Direction.SOUTH);
        tick(s, START);
        tick(s, new Vec3(0.5, FLOOR_Y, s.f.player.pickPosition().z));
        s.flags.clear();
        return s;
    }

    /** {@code target} is four blocks east, and a wall closes the row {@code wallZ} right beside the player. */
    private static Session session(ClientVersion version, Vec3 at, BlockPos target, int wallZ) throws Exception {
        Session s = new Session(0, at, -90F, 0F);
        s.f.fixture.registrar.register(
                routes -> routes.registerReceiveListener(PacketListenerPriority.LOW, new PacketPlayerDigging()));
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
        // RotationBreak is an experimental check.
        s.f.player.setExperimentalChecks(true);
        block(s, target, "minecraft:dirt");
        block(s, new BlockPos(1, FLOOR_Y, wallZ), "minecraft:stone");
        block(s, new BlockPos(1, FLOOR_Y + 1, wallZ), "minecraft:stone");
        piston(s, PISTON, "south");
        settle(s);
        tick(s, at);
        s.settle();
        s.flags.clear();
        return s;
    }

    private static void block(Session s, BlockPos pos, String name) {
        s.f.player.compensatedWorld.updateBlock(pos, REGISTRY.block(name).defaultState());
    }

    private static void piston(Session s, BlockPos pos, String facing) {
        s.f.player.compensatedWorld.updateBlock(
                pos, REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", facing));
    }

    private static void settle(Session s) {
        for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** Level#blockEvent reaches PistonBaseBlock#triggerEvent before the next tick's LocalPlayer#tick. */
    private static void extend(Session s, BlockPos pos, Direction facing) {
        JavaPistonSlimeLaunchTest.blockEvent(
                s.f, pos, 0, facing.get3DDataValue(), s.f.player.compensatedWorld.getBlockStateIdAt(pos));
    }

    private static void tick(Session s, Vec3 at) {
        s.move(at, true);
        s.endTick();
    }

    private static void assertPick(Vec3 expected, Vec3 actual) {
        assertEquals(expected.x, actual.x, 1.0E-7, "x");
        assertEquals(expected.y, actual.y, 1.0E-7, "y");
        assertEquals(expected.z, actual.z, 1.0E-7, "z");
    }

    private static int placeFlags(Session s) {
        int flags = 0;
        for (String check : List.of("RotationPlace", "PlaceVisibility", "FarPlace"))
            flags += s.flags.getOrDefault(check, 0);
        return flags;
    }

    private static void useOn(Session s, BlockPos pos) {
        ByteBuf frame = s.f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
        Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
        Wire.writeBlockPos(frame, pos);
        Wire.writeVarInt(frame, Direction.WEST.ordinal());
        frame.writeFloat(0F).writeFloat(0.62F).writeFloat(0.31F);
        frame.writeBoolean(false).writeBoolean(false);
        Wire.writeVarInt(frame, 1);
        s.f.fixture.channel.writeInbound(frame);
        report(s);
    }

    /** LocalPlayer#sendPosition after the action: the position it was made from and its look, east. */
    private static void report(Session s) {
        Vec3 at = s.f.player.pickPosition();
        s.f.fixture.channel.writeInbound(s.f.fixture.encode(
                ServerboundPackets.MOVE_PLAYER,
                new ServerboundMovePlayer(at.x, at.y, at.z, -90F, 0F, true, false, true, true)));
        s.endTick();
    }
}
