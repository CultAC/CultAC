package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;

/**
 * A boat steps into or out of the standing box of a player who sends nothing in one tick. The client ran that tick
 * whether or not the timer accepts its end, so Player#updatePlayerPose leaves the same poses either way.
 */
class JavaPoseRejectedTickTest {
    private static final int BOAT = 101;
    private static final int TICKS = 6;
    private static final Vec3 START = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final Vec3 FAR = START.add(1.5, 0.7, 0);
    private static final Vec3 NEAR = START.add(0.6, 0.7, 0);

    static List<Arguments> rows() {
        var rows = new ArrayList<Arguments>();
        for (var version : List.of(
                ClientVersion.V_1_21_4, ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3))
            for (boolean boatFirst : new boolean[] {true, false})
                for (boolean closer : new boolean[] {true, false})
                    for (int silent = 0; silent < 3; silent++)
                        rows.add(Arguments.of(version, boatFirst, closer, silent));
        return rows;
    }

    @ParameterizedTest
    @MethodSource("rows")
    void aRejectedTickLeavesThePosesOfAnAcceptedOne(
            ClientVersion version, boolean boatFirst, boolean closer, int silent) throws Exception {
        var accepted = poses(version, boatFirst, closer, silent, false);
        assertTrue(
                accepted.stream().map(pose -> pose.substring(2)).distinct().count() > 1,
                "the boat changes the pose: " + accepted);
        assertEquals(accepted, poses(version, boatFirst, closer, silent, true));
    }

    /** The pose behind the last report before the boat moves and each one after it; tick {@code silent} sends none. */
    private static List<String> poses(
            ClientVersion version, boolean boatFirst, boolean closer, int silent, boolean rejected) throws Exception {
        var poses = new ArrayList<String>();
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", true);
            f.fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
            });
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(START, Vec3.ZERO));
            f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            f.place(START, Vec3.ZERO);
            f.fixture.channel.writeInbound(f.fixture.encode(
                    ServerboundPackets.MOVE_PLAYER,
                    new ServerboundMovePlayer(START.x, START.y, START.z, 1, 0, true, false, true, true)));
            end(f);
            f.addEntity(BOAT, "minecraft:oak_boat", closer ? FAR : NEAR);
            f.pongThrough(f.player.lastTransactionSent.get());
            if (boatFirst) f.player.compensatedEntities.appendSelfToClientTickOrder();
            f.move(START.add(0, 0, 0.001), true);
            end(f);
            f.move(START, true);
            poses.add("0 " + f.player.pose);
            end(f);
            sync(f, closer ? NEAR : FAR);
            for (int tick = 0; tick < TICKS; tick++) {
                if (tick != silent) f.move(START.add(0, 0, tick % 2 == 0 ? 0.001 : 0), true);
                if (tick != silent) poses.add(tick + 1 + " " + f.player.pose);
                if (tick == silent && rejected) endRejected(f);
                else end(f);
            }
        }
        return poses;
    }

    private static void end(JavaTickFixture f) {
        f.fixture.channel.writeInbound(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
    }

    private static void endRejected(JavaTickFixture f) throws Exception {
        var timer = f.player.checkManager.getCheck(TimerCheck.class);
        int accepted = f.player.packetStateData.acceptedClientTick;
        timer.setEnabled(true);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", false);
        end(f);
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", true);
        timer.setEnabled(false);
        f.resetTimerBalances();
        assertEquals(accepted, f.player.packetStateData.acceptedClientTick, "the timer took the tick");
    }

    private static void sync(JavaTickFixture f, Vec3 to) {
        var packet = new ClientboundEntityPositionSync(
                BOAT, new PositionPath.Linear(new Vec3d(to.x, to.y, to.z)), 0F, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
