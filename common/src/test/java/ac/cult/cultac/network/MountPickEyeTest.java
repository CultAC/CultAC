package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.provider.CsvSource;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * ClientPacketListener#handleSetEntityPassengersPacket runs Entity#startRiding, which moves nothing; the first
 * Entity#positionRider runs in ClientLevel#tickEntities, after Minecraft#tick's pick and handleKeybinds. A dig in the
 * tick the client handles the mount is picked from where the player stood, however far the vehicle is.
 */
class MountPickEyeTest {
    private static final int STAND = 900;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** Out of block interaction range of {@link #START}. */
    private static final Vec3 STAND_AT = new Vec3(0.5, FLOOR_Y, 14.5);
    /** At the client's eyes, east of {@link #START}; its west face faces them. */
    private static final BlockPos AT_EYES = new BlockPos(1, FLOOR_Y + 1, 0);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aDigInTheTickTheClientHandlesTheMountIsPickedFromWhereThePlayerStood(ClientVersion version) throws Exception {
        try (var s = new Session(0)) {
            JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
            setUp(s);
            mountAtTickStart(s);
            assertNotNull(s.f.player.compensatedEntities.getSelf().getRiding(), "the client handled the mount");

            dig(s, AT_EYES);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    /** Entity#rideTick seats the player on the vehicle at the first tick's end, so the next pick is from the seat. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aDigAfterTheFirstRideTickIsPickedFromTheSeat(ClientVersion version) throws Exception {
        try (var s = new Session(0)) {
            JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
            setUp(s);
            mountAtTickStart(s);
            s.endTick();

            dig(s, AT_EYES);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    /** An armor stand interpolates to its sync, so ClientPacketListener#handleEntityPositionSync seats nobody. */
    @Test
    void aSyncOfTheVehicleInTheTickOfTheMountLeavesTheEye() throws Exception {
        try (var s = new Session(0)) {
            setUp(s);
            assertTrue(s.f.player.compensatedEntities.isTicking(
                    s.f.player.compensatedEntities.getEntity(STAND)));
            s.f.setPassengers(STAND, List.of(s.f.player.entityID));
            var packet = new ClientboundEntityPositionSync(
                    STAND, new PositionPath.Linear(new Vec3d(STAND_AT.x + 1.0, STAND_AT.y, STAND_AT.z)), 0F, 0F, false);
            var event = new PacketSendEvent<>(
                    s.f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            s.f.player.packetEntityReplication.onEntityPositionSync(event, s.f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            s.f.player.sendTransaction();
            s.endTick();
            s.flags.clear();

            dig(s, AT_EYES);
            assertEquals(0, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    @Test
    void aClientBefore12111PicksFromTheSeat() throws Exception {
        try (var s = new Session(0)) {
            setUp(s);
            Field version = CultPlayer.class.getDeclaredField("resolvedClientVersion");
            version.setAccessible(true);
            version.set(s.f.player, ClientVersion.V_1_21_9);
            mountAtTickStart(s);

            dig(s, AT_EYES);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    private static void setUp(Session s) {
        s.f.player.compensatedWorld.updateBlock(
                AT_EYES, DataTables.defaults().registry().block("minecraft:dirt").defaultState());
        for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        s.move(START, true);
        s.endTick();
        s.f.addEntity(STAND, "minecraft:armor_stand", STAND_AT);
        s.settle();
    }

    /** The server seats the player; the client answers the ping after it at the next tick's start. */
    private static void mountAtTickStart(Session s) {
        s.f.setPassengers(STAND, List.of(s.f.player.entityID));
        s.f.player.sendTransaction();
        s.endTick();
        s.flags.clear();
    }

    /** MultiPlayerGameMode#startDestroyBlock on the middle of the west face, looked at from {@link #START}'s eyes. */
    private static void dig(Session s, BlockPos pos) {
        double x = pos.getX() - START.x;
        double y = pos.getY() + 0.5 - (START.y + 1.62F);
        double z = pos.getZ() + 0.5 - START.z;
        s.f.player.xRot = (float) Math.toDegrees(Math.atan2(-x, z));
        s.f.player.yRot = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
        ByteBuf frame = s.f.fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
        Wire.writeVarInt(frame, PlayerAction.START_DESTROY_BLOCK.ordinal());
        Wire.writeBlockPos(frame, pos);
        frame.writeByte(Direction.WEST.ordinal());
        Wire.writeVarInt(frame, 1);
        s.f.fixture.channel.writeInbound(frame);
    }

    /**
     * Minecraft#tick picks before the ride tick, so the digs and uses of a tick whose end the timer rejects start where
     * the player stood, whether its Rot arrived ahead of the end or not.
     */
    @ParameterizedTest
    @CsvSource({"V_1_21_11, true", "V_1_21_11, false", "V_26_2, true", "V_26_2, false", "V_26_3, true", "V_26_3, false"})
    void aDigInARejectedTickIsPickedFromWhereThePlayerStood(ClientVersion version, boolean rot) throws Exception {
        for (boolean fromTheSeat : new boolean[] {false, true}) {
            try (var s = new Session(0)) {
                setUp(s);
                JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
                BlockPos atSeat = new BlockPos(1, FLOOR_Y + 3, 14);
                s.f.player.compensatedWorld.updateBlock(
                        atSeat, DataTables.defaults().registry().block("minecraft:dirt").defaultState());
                mountAtTickStart(s);
                assertNotNull(s.f.player.compensatedEntities.getSelf().getRiding(), "the client handled the mount");

                dig(s, fromTheSeat ? atSeat : AT_EYES);
                TimerCheck timer = s.f.player.checkManager.getCheck(TimerCheck.class);
                int ticks = s.f.player.packetStateData.acceptedClientTick;
                timer.setEnabled(true);
                JavaTickFixture.setField(
                        AbstractTimerCheck.class, timer, "timerBalanceRealTime", Long.MAX_VALUE / 2);
                if (rot) {
                    var look = new ServerboundMovePlayer(
                            0, 0, 0, s.f.player.xRot, s.f.player.yRot, false, false, false, true);
                    s.f.listener.onMovePlayer(s.f.event(ServerboundPackets.MOVE_PLAYER, look), s.f.player, look);
                }
                s.f.tickEnd();
                assertEquals(ticks, s.f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
                s.flags.remove("Timer");
                if (fromTheSeat) assertTrue(s.flags.containsKey("BreakVisibility"), s.flags.toString());
                else assertTrue(s.flags.isEmpty(), s.flags.toString());
            }
        }
    }
}
