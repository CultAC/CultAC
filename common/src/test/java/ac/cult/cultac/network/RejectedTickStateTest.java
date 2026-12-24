package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsE;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * After a stall the client's queued ticks arrive together, and the timer rejects the movement of one of them, or the
 * end of one that sent none. The client ran that tick, so what it sent then belongs to it and the next tick is a new
 * one: LocalPlayer#sendPosition has started its position reminder again, and Minecraft#tick handles the keys afresh.
 */
class RejectedTickStateTest {
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRejectedPositionStartsTheReminderAgain(ClientVersion version) throws Exception {
        try (Client c = new Client(version, BadPacketsE.class)) {
            for (int tick = 0; tick < 14; tick++) c.lookTick();
            c.rejected(() -> c.move(true));
            c.tickEnd();
            for (int tick = 0; tick < 12; tick++) c.lookTick();
            assertEquals(0, c.violations(BadPacketsE.class));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void twentyLooksInARowFlagWithRejectedOnesAmongThem(ClientVersion version) throws Exception {
        for (int rejected = 0; rejected <= 3; rejected++) {
            try (Client c = new Client(version, BadPacketsE.class)) {
                for (int tick = 0; tick < 19; tick++) {
                    if (tick < rejected * 5 && tick % 5 == 0) {
                        c.rejected(() -> c.move(false));
                        c.tickEnd();
                        c.acceptCorrection();
                    }
                    c.lookTick();
                }
                assertEquals(0, c.violations(BadPacketsE.class));
                c.lookTick();
                assertEquals(1, c.violations(BadPacketsE.class), rejected + " rejected");
            }
        }
    }

    private static final class Client implements AutoCloseable {
        private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);

        final JavaTickFixture f;
        private float yaw;

        Client(ClientVersion version, Class<? extends Check> type) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            f.player.setExperimentalChecks(true);
            f.player.checkManager.getCheck(type).setEnabled(true);
            f.fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
            });
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(AT, Vec3.ZERO));
            f.place(AT, Vec3.ZERO);
            move(true);
            tickEnd();
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
        }

        void lookTick() {
            move(false);
            tickEnd();
        }

        /** LocalPlayer#sendPosition's reminder position, or a look. */
        void move(boolean position) {
            send(new ServerboundMovePlayer(AT.x, AT.y, AT.z, ++yaw, 0, true, false, position, true));
        }

        private void send(ServerboundMovePlayer packet) {
            receive(f.fixture.encode(ServerboundPackets.MOVE_PLAYER, packet));
        }

        void tickEnd() {
            receive(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
        }

        private void receive(ByteBuf frame) {
            f.fixture.channel.writeInbound(frame);
        }

        /** {@code packet} is over DumbTimer's backlog limit. */
        void rejected(Runnable packet) throws Exception {
            DumbTimer timer = f.player.checkManager.getListener(DumbTimer.class);
            int ticks = f.player.packetStateData.acceptedClientTick;
            JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", 1_000_000_000L);
            JavaTickFixture.setField(DumbTimer.class, timer, "balance", (double) System.nanoTime());
            packet.run();
            JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", -1L);
            JavaTickFixture.setField(DumbTimer.class, timer, "balance", Double.NEGATIVE_INFINITY);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "nothing was rejected");
            assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the packet ended a tick");
        }

        /** ClientPacketListener#handleMovePlayer for the correction in flight, which starts no position reminder. */
        void acceptCorrection() {
            for (TeleportData teleport : List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports)) {
                f.pongThrough(teleport.getTransaction());
                Vec3 at = teleport.getLocation();
                var packet = new ServerboundAcceptTeleportation(
                        teleport.getTeleportId(),
                        new Vec3d(at.x, at.y, at.z),
                        teleport.getFinalYaw(),
                        teleport.getFinalPitch());
                var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
                new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
                f.listener.onAcceptTeleportation(event, f.player, packet);
            }
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "the correction was not accepted");
        }

        double violations(Class<? extends Check> type) {
            return f.player.checkManager.getCheck(type).getViolations();
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
