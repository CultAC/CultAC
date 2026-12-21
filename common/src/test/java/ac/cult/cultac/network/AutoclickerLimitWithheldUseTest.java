package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.impl.scaffolding.FarPlace;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.Random;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

/**
 * A held use key repeating bone meal onto cave vines at about 30 uses a second. The server handles nine uses in a
 * window (ServerGamePacketListenerImpl#checkLimit) and the proxy withholds the rest, each followed by the swing of
 * Minecraft#startUseItem.
 */
class AutoclickerLimitWithheldUseTest {
    // Uses per client tick of a 1.21.11 held use key repeating bone meal onto cave vines.
    private static final String REPEAT_USES_PER_TICK =
            "212121212121212121212121212121212121212121212121212121212121212121212121212121212121211212121212121"
                + "212121212121212121212121122121121212121212121212121212121212121212121212121212121212121212121212121"
                + "2121212121212121212";
    private static final long TICK_NANOS = 50_000_000L;
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final BlockPos VINES = new BlockPos(-2, JavaTickFixture.FLOOR_Y + 1, 0);
    private static final BlockPos STONE = new BlockPos(-2, JavaTickFixture.FLOOR_Y - 1, 0);
    private static final Vec3d EAST_FACE = new Vec3d(0.9375, 0.4489608108997345, 0.5190056562423706);
    private static final Vec3d STONE_TOP = new Vec3d(0.5, 1.0, 0.5);
    private static final Vec3d SOUTH_FACE = new Vec3d(0.5, 0.5, 1.0);
    private static final int HORSE = 5666;

    @Test
    void aHeldUseKeyPastTheServersUseLimitIsNotAnAutoclicker() throws Exception {
        try (var f = fixture()) {
            int withheld = holdUse(f, VINES, Direction.EAST, EAST_FACE, REPEAT_USES_PER_TICK.toCharArray());
            assertTrue(withheld > 0, "the server's use limit withholds some uses");
            assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
        }
    }

    @Test
    void anIrregularUseMacroPastTheServersUseLimitStillCounts() throws Exception {
        try (var f = fixture()) {
            int withheld = holdUse(f, VINES, Direction.EAST, EAST_FACE, irregularUses());
            assertTrue(withheld > 0, "the server's use limit withholds some uses");
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    /** BoneMealItem#useOn passes on stone without a client swing, withheld or not. */
    @Test
    void swingsAfterWithheldUsesThatPassStillCount() throws Exception {
        try (var f = fixture()) {
            int withheld = holdUse(f, STONE, Direction.UP, STONE_TOP, REPEAT_USES_PER_TICK.toCharArray());
            assertTrue(withheld > 0, "the server's use limit withholds some uses");
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    /**
     * Stone placed at the held-key rhythm against supports out of reach: FarPlace cancels each placement from its
     * cancel VL on, so the proxy withholds that use_item_on, and its swing is a click.
     */
    @Test
    void aSteadyPlaceMacroThatAPlaceCheckCancelsStillCounts() throws Exception {
        try (var f = fixture()) {
            f.player.checkManager.getCheck(FarPlace.class).setEnabled(true);
            var uses = REPEAT_USES_PER_TICK.toCharArray();
            int total = 0;
            for (char use : uses) total += use - '0';
            for (int use = 0; use < total; use++) {
                f.player.compensatedWorld.updateBlock(farSupport(use), BlockIds.STONE.defaultState());
            }
            IntFunction<BlockPos> support = AutoclickerLimitWithheldUseTest::farSupport;
            int withheld = holdUse(f, "minecraft:stone", support, Direction.SOUTH, SOUTH_FACE, uses);
            assertEquals(total - 4, withheld, "FarPlace cancels every placement from its cancel VL of 5");
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    /** The block breaks and the key goes down in the next client tick, inside the 300 ms the dig's swings stay out. */
    @Test
    void aHeldUseKeyRightAfterADigIsNotAnAutoclicker() throws Exception {
        try (var f = fixture()) {
            f.player.yRot = f.player.lastTickYRot = 90;
            f.dig(PlayerAction.START_DESTROY_BLOCK, STONE, Direction.UP);
            swing(f);
            tickEnd(f);
            f.dig(PlayerAction.STOP_DESTROY_BLOCK, STONE, Direction.UP);
            swing(f);
            tickEnd(f);
            assertHeldUseKeyDoesNotCount(f);
        }
    }

    /** A stab leaves the dig open and its swing is a click; the dig is then aborted by looking away. */
    @Test
    void aHeldUseKeyAfterAStabInADigIsNotAnAutoclicker() throws Exception {
        try (var f = fixture()) {
            f.player.yRot = f.player.lastTickYRot = 90;
            f.dig(PlayerAction.START_DESTROY_BLOCK, STONE, Direction.UP);
            swing(f);
            tickEnd(f);
            f.dig(PlayerAction.STAB, BlockPos.ZERO, Direction.DOWN);
            swing(f);
            tickEnd(f);
            f.player.yRot = f.player.lastTickYRot = 0;
            f.dig(PlayerAction.ABORT_DESTROY_BLOCK, STONE, Direction.DOWN);
            assertHeldUseKeyDoesNotCount(f);
        }
    }

    /** The clicks of a stab macro stay clicks while the use key repeats on the block. */
    @Test
    void stabsDuringAHeldUseKeyStillCount() throws Exception {
        try (var f = fixture()) {
            f.dig(PlayerAction.START_DESTROY_BLOCK, STONE, Direction.UP);
            tickEnd(f);
            for (int tick = 0; tick < 40; tick++) {
                for (int i = 0; i < 10; i++) {
                    f.dig(PlayerAction.STAB, BlockPos.ZERO, Direction.DOWN);
                    swing(f);
                }
                holdUse(f, VINES, Direction.EAST, EAST_FACE, new char[] {(char) ('1' + tick % 2)});
            }
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    /** From the saddle, right after a dig the rider aborted by looking away. */
    @Test
    void aRidersHeldUseKeyIsNotAnAutoclicker() throws Exception {
        try (var f = fixture()) {
            mount(f);
            assertHeldUseKeyDoesNotCount(f);
        }
    }

    @Test
    void aRidersIrregularUseMacroStillCounts() throws Exception {
        try (var f = fixture()) {
            mount(f);
            assertTrue(holdUse(f, VINES, Direction.EAST, EAST_FACE, irregularUses()) > 0);
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    private static void mount(JavaTickFixture f) throws Exception {
        f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, STANDING, 0, 0, 0);
        ((PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE)).hasSaddle = true;
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.rideTick();
        f.moveVehicle(STANDING, f.player.xRot, f.player.yRot, true);
        f.dig(PlayerAction.START_DESTROY_BLOCK, STONE, Direction.UP);
        f.dig(PlayerAction.ABORT_DESTROY_BLOCK, STONE, Direction.DOWN);
        tickEnd(f);
        assertTrue(f.player.inVehicle());
    }

    private static void assertHeldUseKeyDoesNotCount(JavaTickFixture f) throws Exception {
        int withheld = holdUse(f, VINES, Direction.EAST, EAST_FACE, REPEAT_USES_PER_TICK.toCharArray());
        assertTrue(withheld > 0, "the server's use limit withholds some uses");
        assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
    }

    private static char[] irregularUses() {
        var random = new Random(7);
        var uses = new char[REPEAT_USES_PER_TICK.length()];
        for (int tick = 0; tick < uses.length; tick++) uses[tick] = (char) ('1' + random.nextInt(2));
        return uses;
    }

    /** A distinct support per use, 12 blocks south and beyond any block interaction range. */
    private static BlockPos farSupport(int use) {
        return new BlockPos(-10 + use % 21, JavaTickFixture.FLOOR_Y + use / 21, 12);
    }

    private static int holdUse(JavaTickFixture f, BlockPos target, Direction face, Vec3d cursor, char[] uses)
            throws Exception {
        return holdUse(f, "minecraft:bone_meal", use -> target, face, cursor, uses);
    }

    /**
     * Plays one client tick of uses per entry of {@code uses}, each use_item_on followed by its swing, the server's
     * self animates echoed every sixth tick. Returns how many uses the server's use limit withheld.
     */
    private static int holdUse(
            JavaTickFixture f, String item, IntFunction<BlockPos> target, Direction face, Vec3d cursor, char[] uses)
            throws Exception {
        long[] nanos = {0};
        ServerUseLimitTest.clock(f.player, nanos);
        f.player.blockActionReconciler.serverUseThreshold(300, false);
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        int sequence = 0;
        int withheld = 0;
        for (int tick = 0; tick < uses.length; tick++) {
            nanos[0] = tick * TICK_NANOS;
            storage.setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item(item, 64));
            f.resetTimerBalances();
            if (tick % 6 == 5) {
                echo(f);
                echo(f);
            }
            for (int i = 0; i < uses[tick] - '0'; i++) {
                var packet = new ServerboundUseItemOn(
                        Hand.MAIN_HAND, target.apply(sequence), face, cursor, false, false, ++sequence);
                var event = f.event(ServerboundPackets.USE_ITEM_ON, packet);
                f.listener.onUseItemOn(event, f.player, packet);
                if (event.isCancelled()) withheld++;
                else f.player.blockActionReconciler.useReachedServer();
                swing(f);
            }
            // LocalPlayer#sendPosition sends the unchanged position every 20 ticks.
            if (tick % 20 == 19 && !f.player.inVehicle()) f.move(STANDING, true);
            tickEnd(f);
        }
        return withheld;
    }

    private static void tickEnd(JavaTickFixture f) {
        // The fixture predicts no vehicle move, which is what passes a rider's client tick to the instances.
        if (f.player.inVehicle()) f.player.lastInstanceManager.tick();
        f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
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

    /** LocalPlayer#swing's main-hand ServerboundSwingPacket. */
    private static void swing(JavaTickFixture f) {
        ByteBuf frame = f.fixture.id(ServerboundPackets.SWING, "swing");
        Wire.writeVarInt(frame, 0);
        f.fixture.forward(frame);
    }

    private static JavaTickFixture fixture() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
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
        f.player.compensatedWorld.updateBlock(VINES.offset(0, 1, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(
                VINES, registry.block("minecraft:cave_vines").defaultState());
        f.place(STANDING, Vec3.ZERO);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
