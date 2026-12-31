package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Entity#startRiding moves nothing, so a block used in the tick the client handles its mount is placed around a player
 * that still stands beside the vehicle: BlockItem#place asks EntityGetter#isUnobstructed about the player's own box
 * there, and the first Entity#rideTick seats the player afterwards.
 */
class MountTickUseTest {
    private static final int STAND = 900;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 STAND_AT = new Vec3(2.5, FLOOR_Y, 0.5);
    /** Beside the cell over the stand, which its rider's box fills. */
    private static final BlockPos WALL = new BlockPos(3, FLOOR_Y + 2, 0);

    private static final BlockPos RIDERS_CELL = WALL.relative(Direction.WEST);
    private static final BlockPos UNDER_START = new BlockPos(0, FLOOR_Y - 1, 0);
    private static final int STONE = state("stone");
    private static final int AIR = state("air");

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aBlockPlacedWhereTheRiderWillSitStandsForTheNextTicksDig(ClientVersion version) throws Exception {
        try (var s = mountedAtTickStart(version)) {
            look(s, new Vec3(WALL.getX(), WALL.getY() + 0.5, 0.5));
            useOn(s, WALL, Direction.WEST, new Vec3d(0.0, 0.5, 0.5));
            int placed = s.clientLevel(RIDERS_CELL);
            s.endTick();

            s.dig(RIDERS_CELL, Direction.WEST);
            s.endTick();
            assertEquals(0, s.flags.getOrDefault("AirLiquidBreak", 0), s.flags.toString());
            assertEquals(STONE, placed, "the client placed it");
        }
    }

    /** The player's own box still fills the cell it stands in: the client places nothing there. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aBlockUsedIntoTheCellThePlayerStandsInIsNotPlaced(ClientVersion version) throws Exception {
        try (var s = mountedAtTickStart(version)) {
            s.f.player.yRot = 90.0F;
            useOn(s, UNDER_START, Direction.UP, new Vec3d(0.5, 1.0, 0.5));
            BlockPos cell = UNDER_START.relative(Direction.UP);
            assertEquals(AIR, s.clientLevel(cell), "the player stands there");
            s.endTick();

            s.dig(cell, Direction.UP);
            s.endTick();
            assertTrue(s.flags.getOrDefault("AirLiquidBreak", 0) > 0, s.flags.toString());
        }
    }

    /** Once a ride tick has run, the rider's box is on its seat. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aBlockUsedIntoTheRidersCellAfterTheRideTickIsNotPlaced(ClientVersion version) throws Exception {
        try (var s = mountedAtTickStart(version)) {
            s.endTick();
            look(s, new Vec3(WALL.getX(), WALL.getY() + 0.5, 0.5));
            useOn(s, WALL, Direction.WEST, new Vec3d(0.0, 0.5, 0.5));
            assertEquals(AIR, s.clientLevel(RIDERS_CELL), "the rider sits there");
        }
    }

    /** At the start of the client tick whose first task seats the player on the stand. */
    private static Session mountedAtTickStart(ClientVersion version) throws Exception {
        Session s = Session.withBreakChecks(3);
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
        // The server has the rider on its seat and refuses the block there.
        s.placement = AIR;
        s.f.player.compensatedWorld.updateBlock(WALL, STONE);
        for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        s.move(START, true);
        s.endTick();
        s.f.addEntity(STAND, "minecraft:armor_stand", STAND_AT);
        for (int tick = 0; tick < 6; tick++) s.endTick();
        s.f.setPassengers(STAND, List.of(s.f.player.entityID));
        s.f.player.sendTransaction();
        for (int tick = 0; tick < 6 && !s.f.player.inVehicle(); tick++) s.endTick();
        assertTrue(s.f.player.compensatedEntities.getSelf().inVehicle(), "the client handled the mount");
        s.flags.clear();
        return s;
    }

    private static void look(Session s, Vec3 at) {
        double x = at.x - START.x;
        double y = at.y - (START.y + 1.62F);
        double z = at.z - START.z;
        s.f.player.xRot = (float) Math.toDegrees(Math.atan2(-x, z));
        s.f.player.yRot = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
    }

    private static void useOn(Session s, BlockPos support, Direction face, Vec3d cursor) {
        ByteBuf frame = s.f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
        Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
        Wire.writeBlockPos(frame, support);
        Wire.writeVarInt(frame, face.ordinal());
        frame.writeFloat((float) cursor.x()).writeFloat((float) cursor.y()).writeFloat((float) cursor.z());
        frame.writeBoolean(false).writeBoolean(false);
        Wire.writeVarInt(frame, 1);
        s.f.fixture.channel.writeInbound(frame);
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
