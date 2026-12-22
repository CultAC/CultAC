package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Minecraft#continueAttack swings every tick the attack key is held on a block; those swings are not clicks. */
class AutoclickerDigSwingsTest {
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final BlockPos STONE = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, 0);

    @Test
    void swingsCountOnceAnAbortedDigsBlockIsNoLongerLookedAt() throws Exception {
        try (var f = digging()) {
            f.dig(PlayerAction.ABORT_DESTROY_BLOCK, STONE, Direction.UP);
            swing(f);
            assertEquals(0, violations(f));

            look(f, -90);
            swing(f);
            assertTrue(violations(f) > 0);
        }
    }

    @Test
    void swingsAtTheBlockOfAnAbortedDigDoNotCountAfterLookingBack() throws Exception {
        try (var f = digging()) {
            f.dig(PlayerAction.ABORT_DESTROY_BLOCK, STONE, Direction.UP);
            look(f, -90);
            for (int tick = 0; tick < 5; tick++) tickEnd(f);
            look(f, 90);
            tickEnd(f);
            swing(f);
            assertEquals(0, violations(f));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = PlayerAction.class,
            names = {"DROP_ITEM", "DROP_ALL_ITEMS", "SWAP_ITEM_WITH_OFFHAND"})
    void anItemActionDuringADigKeepsItsSwingsOut(PlayerAction action) throws Exception {
        try (var f = digging()) {
            f.dig(action, BlockPos.ZERO, Direction.DOWN);
            swing(f);
            assertEquals(0, violations(f));
        }
    }

    private static JavaTickFixture digging() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        var f = new JavaTickFixture();
        f.player.nettyScheduler.removeScheduler();
        f.fixture.channel.runPendingTasks();
        f.fixture.registrar.register(routes -> {
            f.listener.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
            routes.registerReceiveListener(PacketListenerPriority.LOW, f.listener);
            routes.registerListener(PacketListenerPriority.LOWEST, new PacketPingListener());
        });
        f.place(STANDING, Vec3.ZERO);
        f.pongThrough(f.player.lastTransactionSent.get());
        look(f, 90);
        f.dig(PlayerAction.START_DESTROY_BLOCK, STONE, Direction.UP);
        tickEnd(f);
        return f;
    }

    private static void look(JavaTickFixture f, float pitch) {
        f.player.yRot = f.player.lastTickYRot = pitch;
    }

    private static void swing(JavaTickFixture f) throws Exception {
        for (int tick = 0; tick < 40; tick++) {
            f.resetTimerBalances();
            for (int i = 0; i < 10; i++) f.fixture.forward(f.fixture.id(ServerboundPackets.SWING, "punch"));
            tickEnd(f);
        }
    }

    private static void tickEnd(JavaTickFixture f) {
        f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(AutoclickerLimit.class).violations;
    }
}
