package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Minecraft#continueAttack swings every tick the attack key is held on a block; those swings are not clicks. */
class AutoclickerDigSwingsTest {
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final BlockPos STONE = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, 0);
    private static final int HORSE = 5666;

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
            names = {
                "CHANGE_DESTROY_DIRECTION",
                "DROP_ITEM",
                "DROP_ALL_ITEMS",
                "RELEASE_USE_ITEM",
                "SWAP_ITEM_WITH_OFFHAND",
                "STAB"
            })
    void anotherActionDuringADigKeepsItsSwingsOut(PlayerAction action) throws Exception {
        try (var f = digging()) {
            f.dig(action, BlockPos.ZERO, Direction.DOWN);
            swing(f);
            assertEquals(0, violations(f));
        }
    }

    /** From 26.4 LocalPlayer#cancelUsingItem sends an action of its own. */
    @Test
    void aCancelledUseDuringADigKeepsItsSwingsOut() throws Exception {
        try (var f = digging(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            f.dig(PlayerAction.CANCEL_USE_ITEM, BlockPos.ZERO, Direction.DOWN);
            swing(f);
            assertEquals(0, violations(f));
        }
    }

    /** A 1.21.11 Minecraft#startAttack swings once per click with a piercing weapon, also with a dig still open. */
    @Test
    void stabSwingsCountDuringADig() throws Exception {
        try (var f = digging(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            for (int tick = 0; tick < 40; tick++) {
                f.resetTimerBalances();
                for (int i = 0; i < 10; i++) {
                    f.dig(PlayerAction.STAB, BlockPos.ZERO, Direction.DOWN);
                    swingOnce(f);
                }
                tickEnd(f);
            }
            assertTrue(violations(f) > 0);
        }
    }

    @Test
    void swingsAtAnAbortedDigsBlockAtEyeLevelDoNotCount() throws Exception {
        try (var f = digging()) {
            abortDigAt(f, new BlockPos(0, JavaTickFixture.FLOOR_Y + 1, 1));
            swing(f);
            assertEquals(0, violations(f));
        }
    }

    /** The block is in view from the saddle and above the view from the horse's own position. */
    @Test
    void aRidersSwingsAtAnAbortedDigsBlockDoNotCount() throws Exception {
        try (var f = digging()) {
            f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, STANDING, 0, 0, 0);
            ((PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE)).hasSaddle = true;
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            f.moveVehicle(STANDING, f.player.xRot, f.player.yRot, true);
            abortDigAt(f, new BlockPos(0, JavaTickFixture.FLOOR_Y + 2, 1));
            swing(f);
            assertEquals(0, violations(f));
        }
    }

    /** Looks straight ahead at {@code block}, starts a dig there and aborts it. */
    private static void abortDigAt(JavaTickFixture f, BlockPos block) {
        f.player.compensatedWorld.updateBlock(block, BlockIds.STONE.defaultState());
        look(f, 0);
        f.dig(PlayerAction.START_DESTROY_BLOCK, block, Direction.NORTH);
        f.dig(PlayerAction.ABORT_DESTROY_BLOCK, block, Direction.NORTH);
    }

    private static JavaTickFixture digging() throws Exception {
        return digging(ProtocolVersion.MODEL, ClientVersion.V_26_3);
    }

    private static JavaTickFixture digging(ProtocolVersion decoded, ClientVersion client) throws Exception {
        OfflineCultTestBootstrap.installConfig();
        var f = decoded == ProtocolVersion.MODEL
                ? new JavaTickFixture(decoded, client)
                : JavaTickFixture.olderHost(decoded, client);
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
            // The fixture predicts no vehicle move, which is what passes a rider's client tick to the instances.
            if (f.player.inVehicle()) f.player.lastInstanceManager.tick();
            for (int i = 0; i < 10; i++) swingOnce(f);
            tickEnd(f);
        }
    }

    /** LocalPlayer#swing's main-hand ServerboundSwingPacket; from 26.3 a punch. */
    private static void swingOnce(JavaTickFixture f) {
        if (f.fixture.data.version().atLeast(ProtocolVersion.V26_3)) {
            f.fixture.forward(f.fixture.id(ServerboundPackets.SWING, "punch"));
            return;
        }
        ByteBuf frame = f.fixture.id(ServerboundPackets.SWING, "swing");
        Wire.writeVarInt(frame, 0);
        f.fixture.forward(frame);
    }

    private static void tickEnd(JavaTickFixture f) {
        f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(AutoclickerLimit.class).violations;
    }
}
