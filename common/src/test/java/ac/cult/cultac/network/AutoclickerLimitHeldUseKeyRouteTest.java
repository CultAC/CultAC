package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;

/**
 * A held use key repeating bone meal onto a crop, through the receive listeners: BoneMealItem#useOn succeeds on a
 * crop that can grow and Minecraft#startUseItem swings, and it passes on stone without a swing.
 */
class AutoclickerLimitHeldUseKeyRouteTest {
    private static final String REPEAT_USES_PER_TICK =
            "2121212121211221212112121212121212121212121212121212121212121212121212121121212121212121212121212121"
                    + "2121212121211212121212121212121212121212121212112122121121212121212121212121212121212121211212122";
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final BlockPos CROP = new BlockPos(0, JavaTickFixture.FLOOR_Y, 2);
    private static final BlockPos STONE = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, -2);

    @Test
    void aHeldUseKeyOnACropIsNotAnAutoclicker() throws Exception {
        try (var f = fixture()) {
            holdUse(f, CROP, false);
            assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
        }
    }

    /**
     * Before 26.3, ClientPacketListener#handleAnimate swings the local player for a self animate the server sends, at the
     * start of the client's next tick; those swings are not clicks and leave the run unbroken.
     */
    @Test
    void aHeldUseKeyAnsweringSelfAnimatesIsNotAnAutoclicker() throws Exception {
        try (var f = fixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            holdUse(f, CROP, true);
            assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
        }
    }

    @Test
    void swingsAfterUsesThatPassStillCount() throws Exception {
        try (var f = fixture()) {
            holdUse(f, STONE, false);
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    private static void holdUse(JavaTickFixture f, BlockPos target, boolean animates) throws Exception {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        var chars = REPEAT_USES_PER_TICK.toCharArray();
        for (int tick = 0; tick < chars.length; tick++) {
            storage.setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
            f.resetTimerBalances();
            if (animates && tick % 6 == 5) {
                echo(f);
                echo(f);
            }
            for (int i = 0; i < chars[tick] - '0'; i++) {
                f.useItemOn(target, Direction.UP);
                swing(f);
            }
            // LocalPlayer#sendPosition sends the unchanged position every 20 ticks.
            if (tick % 20 == 19) f.move(STANDING, true);
            f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
        }
    }

    /** A main-hand self animate between its pings, which the client answers, swinging while it handles the animate. */
    private static void echo(JavaTickFixture f) {
        ByteBuf frame = f.fixture.id(ClientboundPackets.ANIMATE, "animate");
        Wire.writeVarInt(frame, f.player.entityID);
        frame.writeByte(0);
        f.fixture.channel.write(frame);
        f.fixture.channel.flush();
        f.fixture.channel.releaseOutbound();
        int response = f.player.lastTransactionSent.get();
        pong(f, response - 1);
        swing(f);
        pong(f, response);
    }

    private static void pong(JavaTickFixture f, int transaction) {
        for (int id = f.player.lastTransactionReceived.get() + 1; id <= transaction; id++) {
            Integer wireId = f.player.wireIdOf(id);
            assertNotNull(wireId, "ping " + id + " was sent");
            f.fixture.channel.writeInbound(f.fixture.pong(wireId));
        }
    }

    /** LocalPlayer#swing's main-hand ServerboundSwingPacket; from 26.3 a punch. */
    private static void swing(JavaTickFixture f) {
        if (f.fixture.data.version().atLeast(ProtocolVersion.V26_3)) {
            f.fixture.forward(f.fixture.id(ServerboundPackets.SWING, "punch"));
            return;
        }
        ByteBuf frame = f.fixture.id(ServerboundPackets.SWING, "swing");
        Wire.writeVarInt(frame, 0);
        f.fixture.forward(frame);
    }

    private static JavaTickFixture fixture() throws Exception {
        return fixture(ProtocolVersion.MODEL, ClientVersion.V_26_3);
    }

    private static JavaTickFixture fixture(ProtocolVersion decoded, ClientVersion client) throws Exception {
        OfflineCultTestBootstrap.installConfig();
        var f = decoded == ProtocolVersion.MODEL
                ? new JavaTickFixture(decoded, client)
                : JavaTickFixture.olderHost(decoded, client);
        f.player.nettyScheduler.removeScheduler();
        f.fixture.channel.runPendingTasks();
        var selfMetadata = new PacketSelfMetadataListener();
        f.fixture.registrar.register(routes -> {
            routes.send(ClientboundPackets.ANIMATE, PacketListenerPriority.HIGH, selfMetadata::onAnimate);
            f.listener.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
            routes.registerReceiveListener(PacketListenerPriority.LOW, f.listener);
            routes.registerListener(PacketListenerPriority.LOWEST, new PacketPingListener());
        });
        f.player.recordProvenance(true);
        var registry = DataTables.defaults().registry();
        f.player.compensatedWorld.updateBlock(CROP.offset(0, -1, 0), BlockIds.FARMLAND.defaultState());
        f.player.compensatedWorld.updateBlock(CROP, registry.block("minecraft:wheat").defaultState());
        f.place(STANDING, Vec3.ZERO);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
