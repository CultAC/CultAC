package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.NegativeTimerCheck;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;

/**
 * A teleport's acceptance restarts NegativeTimer's balance only when it is the client's first answer to a teleport the
 * server sent: an ID nobody sent, or a replay of one already answered, would forgive any lost time on demand.
 * Everything goes through the registered packet handlers on each release's own wire.
 */
class NegativeTimerTeleportAckTest {
    private static final Vec3 GROUND = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final long SECOND = 1_000_000_000L;

    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void anIdTheServerNeverSentDoesNotRestartTheBalance(String release, ClientVersion version) throws Exception {
        try (var f = connect(version)) {
            NegativeTimerCheck check = enable(f);
            behind(check, 5 * SECOND);
            receive(f, ack(f, version, 4242));
            assertStillBehind(check, release + ": an unknown ID restarted the balance");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void aSentTeleportRestartsOnceAndItsReplayDoesNot(String release, ClientVersion version) throws Exception {
        try (var f = connect(version)) {
            NegativeTimerCheck check = enable(f);
            behind(check, 5 * SECOND);
            int id = 9001;
            List<Integer> after = sendTeleport(f, id);
            // ClientPacketListener#handleMovePlayer: a PosRot then the ID through 1.21.3, the ID then a PosRot until
            // 26.3, and from 26.3 the ID carrying the position.
            if (version.isOlderThan(ClientVersion.V_1_21_4)) receive(f, posRot(f));
            receive(f, ack(f, version, id));
            if (version.isNewerThanOrEquals(ClientVersion.V_1_21_4) && version.isOlderThan(ClientVersion.V_26_3))
                receive(f, posRot(f));
            assertTrue(balance(check) > System.nanoTime(), release + ": the sent teleport kept the lost time");

            behind(check, 5 * SECOND);
            receive(f, ack(f, version, id));
            assertStillBehind(check, release + ": a replay before the next pong restarted the balance");

            for (int ping : after) receive(f, f.fixture.pong(ping));
            receive(f, ack(f, version, id));
            assertStillBehind(check, release + ": a replay after the teleport's pongs restarted the balance");
        }
    }

    static Stream<Arguments> releases() {
        return Stream.of(
                Arguments.of("1.21.2", ClientVersion.V_1_21_2),
                Arguments.of("1.21.11", ClientVersion.V_1_21_11),
                Arguments.of("26.2", ClientVersion.V_26_2),
                Arguments.of("26.3", ClientVersion.V_26_3));
    }

    private static JavaTickFixture connect(ClientVersion version) throws Exception {
        JavaTickFixture f = version == ClientVersion.V_26_3
                ? new JavaTickFixture()
                : JavaTickFixture.olderHost(ProtocolVersion.of(version.getProtocolVersion()), version);
        f.fixture.registrar.registerOwn(PacketManager::registerListeners);
        // An accepted teleport's prediction records the player's world.
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        return f;
    }

    private static NegativeTimerCheck enable(JavaTickFixture f) {
        f.player.setExperimentalChecks(true);
        f.place(GROUND, Vec3.ZERO);
        NegativeTimerCheck check = f.player.checkManager.getCheck(NegativeTimerCheck.class);
        check.endTrial();
        assertFalse(check.isSwitchedOff(), "NegativeTimer is switched off");
        return check;
    }

    /**
     * Sends a player_position to GROUND through the pipeline and answers the pings written before it, as the client
     * handles them first. Returns the pings written after it, which the client answers after the teleport.
     */
    private static List<Integer> sendTeleport(JavaTickFixture f, int id) {
        var packet =
                new ClientboundPlayerPosition(id, new Vec3d(GROUND.x, GROUND.y, GROUND.z), Vec3d.ZERO, 0, 0, Set.of());
        var encoded = f.fixture
                .connection
                .packets()
                .encode(
                        ConnectionPhase.PLAY,
                        ClientboundPackets.PLAYER_POSITION,
                        packet,
                        f.fixture.channel.alloc(),
                        f.fixture.connection);
        for (ByteBuf frame : encoded.frames()) f.fixture.channel.writeOutbound(frame);
        f.fixture.channel.flush();
        f.fixture.channel.runPendingTasks();
        var ids = f.fixture.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND);
        int pingType = ids.id("minecraft:ping");
        int positionType = ids.id("minecraft:player_position");
        boolean sent = false;
        List<Integer> after = new ArrayList<>();
        ByteBuf frame;
        while ((frame = f.fixture.channel.readOutbound()) != null) {
            try {
                int type = Wire.readVarInt(frame);
                if (type == positionType) sent = true;
                if (type != pingType) continue;
                int ping = frame.readInt();
                if (sent) after.add(ping);
                else receive(f, f.fixture.pong(ping));
            } finally {
                frame.release();
            }
        }
        assertTrue(sent, "the player_position was not written");
        return after;
    }

    private static ByteBuf ack(JavaTickFixture f, ClientVersion version, int id) {
        ByteBuf bytes = f.fixture.id(ServerboundPackets.ACCEPT_TELEPORTATION, "accept_teleportation");
        Wire.writeVarInt(bytes, id);
        if (version.isNewerThanOrEquals(ClientVersion.V_26_3))
            bytes.writeDouble(GROUND.x)
                    .writeDouble(GROUND.y)
                    .writeDouble(GROUND.z)
                    .writeFloat(0)
                    .writeFloat(0);
        return bytes;
    }

    private static ByteBuf posRot(JavaTickFixture f) {
        return f.fixture
                .id(ServerboundPackets.MOVE_PLAYER, "move_player_pos_rot")
                .writeDouble(GROUND.x)
                .writeDouble(GROUND.y)
                .writeDouble(GROUND.z)
                .writeFloat(0)
                .writeFloat(0)
                .writeByte(0);
    }

    private static void receive(JavaTickFixture f, ByteBuf frame) {
        f.fixture.channel.writeInbound(frame);
        f.fixture.channel.runPendingTasks();
        ByteBuf forwarded;
        while ((forwarded = f.fixture.channel.readInbound()) != null) forwarded.release();
    }

    private static void assertStillBehind(NegativeTimerCheck check, String message) throws Exception {
        assertTrue(balance(check) < System.nanoTime() - 4 * SECOND, message);
    }

    private static void behind(NegativeTimerCheck check, long nanos) throws Exception {
        JavaTickFixture.setField(AbstractTimerCheck.class, check, "timerBalanceRealTime", System.nanoTime() - nanos);
    }

    private static long balance(NegativeTimerCheck check) throws Exception {
        Field field = AbstractTimerCheck.class.getDeclaredField("timerBalanceRealTime");
        field.setAccessible(true);
        return field.getLong(check);
    }
}
