package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * MultiPlayerGameMode#useItemOn writes its prediction into the ClientLevel whether or not the server receives the use,
 * and Minecraft#pick selects from that level until ClientLevel#handleBlockChangedAck restores the server's state.
 */
class ClientOnlyBlockVisibilityTest {
    private static final BlockPos SUPPORT = new BlockPos(0, 64, 1);
    private static final BlockPos PLACED = SUPPORT.north();

    @Test
    void aWithheldPlacementIntoFlowingWaterShowsItsFacesToTheNextUse() throws Exception {
        try (var setup = new Setup()) {
            setup.withholdUses();
            setup.use(SUPPORT, Direction.NORTH, 1);
            assertEquals(water(3), setup.player.compensatedWorld.getBlockStateIdAt(PLACED));
            assertTrue(setup.player.compensatedWorld.holdsClientOnly());
            setup.tickEnd();

            setup.use(PLACED, Direction.NORTH, 2);

            assertEquals(0, setup.visibility().violations);
        }
    }

    @Test
    void aUseOnAFaceOfFlowingWaterTheClientNeverCoveredStillFlags() throws Exception {
        try (var setup = new Setup()) {
            setup.withholdUses();

            setup.use(PLACED, Direction.NORTH, 1);

            assertTrue(setup.visibility().violations > 0);
        }
    }

    @Test
    void aBlockOnlyTheClientHoldsStaysHiddenBehindTheServersBlocks() throws Exception {
        try (var setup = new Setup()) {
            setup.withholdUses();
            setup.use(SUPPORT, Direction.NORTH, 1);
            setup.tickEnd();
            setup.block(PLACED.north(), "stone");
            setup.block(PLACED.north().above(), "stone");

            setup.use(PLACED, Direction.NORTH, 2);

            assertTrue(setup.visibility().violations > 0);
        }
    }

    @Test
    void aBlockTheClientRestoredOnTheAnswerToItsUseNoLongerShowsItsFaces() throws Exception {
        try (var setup = new Setup()) {
            setup.withholdUses();
            setup.use(SUPPORT, Direction.NORTH, 1);
            setup.confirm(setup.output());
            assertFalse(setup.player.compensatedWorld.holdsClientOnly());
            setup.tickEnd();

            setup.use(PLACED, Direction.NORTH, 2);

            assertTrue(setup.visibility().violations > 0);
        }
    }

    /**
     * The first use places the client's last block, so the second passes with an empty hand and MultiPlayerGameMode
     * places nothing: the block behind stays in view.
     */
    @Test
    void aUseWithTheStackAWithheldUseEmptiedPlacesNothing() throws Exception {
        try (var setup = new Setup()) {
            setup.hold(1);
            setup.withholdUses();
            setup.use(SUPPORT, Direction.NORTH, 1);
            setup.tickEnd();
            setup.use(PLACED, Direction.NORTH, 2);
            setup.tickEnd();

            setup.use(PLACED, Direction.NORTH, 3);

            assertEquals(0, setup.visibility().violations);
        }
    }

    @Test
    void aUseBehindTheBlockASecondWithheldUsePlacedFlags() throws Exception {
        try (var setup = new Setup()) {
            setup.hold(2);
            setup.withholdUses();
            setup.use(SUPPORT, Direction.NORTH, 1);
            setup.tickEnd();
            setup.use(PLACED, Direction.NORTH, 2);
            setup.tickEnd();

            setup.use(PLACED, Direction.NORTH, 3);

            assertTrue(setup.visibility().violations > 0);
        }
    }

    /** The answer to the withheld use gives the client its block back. */
    @Test
    void theCorrectionRestoresTheStack() throws Exception {
        try (var setup = new Setup()) {
            setup.fixture.user.write(
                    new InventoryPackets.Slot(0, 1, 36, ItemUtil.modelItems().stack("minecraft:stone", 1)));
            setup.confirm(setup.output());
            setup.withholdUses();
            setup.use(SUPPORT, Direction.NORTH, 1);
            assertTrue(setup.player.getInventory().getHeldItem().isEmpty());
            setup.confirm(setup.output());

            assertEquals(1, setup.player.getInventory().getHeldItem().count());
        }
    }

    private static int water(int level) {
        var registry = DataTables.defaults().registry();
        return registry.with(registry.block("minecraft:water").defaultState(), "level", Integer.toString(level));
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture = new RecordReceiveFixture(ProtocolVersion.MODEL, false);
        final CultPlayer player;

        Setup() throws Exception {
            services.useNetwork(fixture.manager);
            CultAPI.INSTANCE.getPlayerDataManager().addUser(fixture.user);
            player = fixture.user.getCultPlayer();
            assertNotNull(player);
            player.platformPlayer = mock(PlatformPlayer.class);
            var platformWorld = mock(PlatformWorld.class);
            when(player.platformPlayer.getWorld()).thenReturn(platformWorld);
            when(platformWorld.getName()).thenReturn("world");
            fixture.user.bind(player.platformPlayer);
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            player.checkManager.getCheck(PlaceVisibility.class).setEnabled(true);
            player.gamemode = GameMode.SURVIVAL;
            player.x = .5;
            player.y = 64;
            player.z = -1.5;
            player.packetStateData.clientSidePosition = new Vec3(.5, 64, -1.5);
            player.boundingBox = new SimpleCollisionBox(.2, 64, -1.8, .8, 65.8, -1.2);
            player.registryState = new ClientComponentRegistries();
            SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.ensureValidationChunkLoaded(0, 0);
            world.ensureValidationChunkLoaded(0, -1);
            block(SUPPORT, "stone");
            world.applyBlockChangeRawDANGER(PLACED.x(), PLACED.y(), PLACED.z(), water(3));
            player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone", 3));
            fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
                checks.registerForwardingSendPackets(routes, PacketListenerPriority.LOW);
                routes.registerListener(PacketListenerPriority.LOWEST, new PacketPingListener());
                routes.registerSendListener(PacketListenerPriority.HIGH, new BasePacketWorldReader());
            });
        }

        PlaceVisibility visibility() {
            return player.checkManager.getCheck(PlaceVisibility.class);
        }

        void hold(int count) {
            player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone", count));
        }

        void block(BlockPos pos, String name) {
            player.compensatedWorld.applyBlockChangeRawDANGER(pos.x(), pos.y(), pos.z(), state(name));
        }

        /** A correction the client has not accepted withholds its uses from the server. */
        void withholdUses() {
            SetbackFixtures.requireCorrection(
                    player.getSetbackTeleportUtil(),
                    new SetBackData(
                            new TeleportData(new Vec3(.5, 64, -1.5), new RelativeFlag(0), 20, 1),
                            0,
                            0,
                            Vec3.ZERO,
                            false,
                            false));
            assertTrue(player.getSetbackTeleportUtil().withholdsClientActions());
        }

        void use(BlockPos pos, Direction face, int sequence) {
            var packet = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, pos, face, new Vec3d(.5, .5, face == Direction.NORTH ? 0 : .5), false, false,
                    sequence);
            var frame = fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, packet.hand().ordinal());
            Wire.writeBlockPos(frame, packet.blockPosition());
            Wire.writeVarInt(frame, packet.blockFace().ordinal());
            frame.writeFloat((float) packet.cursor().x());
            frame.writeFloat((float) packet.cursor().y());
            frame.writeFloat((float) packet.cursor().z());
            frame.writeBoolean(packet.insideBlock()).writeBoolean(false);
            Wire.writeVarInt(frame, packet.sequence());
            assertFalse(fixture.channel.writeInbound(frame));
            assertNull(fixture.channel.readInbound());
        }

        List<Object> output() {
            List<Object> packets = new ArrayList<>();
            ByteBuf frame;
            while ((frame = fixture.channel.readOutbound()) != null) {
                try {
                    int id = Wire.readVarInt(frame);
                    Object packet = fixture.codec.read(PacketDirection.CLIENTBOUND, id, frame);
                    if (packet != null) packets.add(packet);
                } finally {
                    frame.release();
                }
            }
            return packets;
        }

        /** The client answers every ping written to it. */
        void confirm(List<Object> packets) {
            packets.stream()
                    .filter(ClientboundPing.class::isInstance)
                    .map(ClientboundPing.class::cast)
                    .forEach(ping -> fixture.channel.writeInbound(
                            fixture.encode(ServerboundPackets.PONG, new ServerboundPong(ping.id()))));
        }

        void tickEnd() {
            ByteBuf frame = fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end");
            fixture.channel.writeInbound(frame);
            Object forwarded = fixture.channel.readInbound();
            if (forwarded instanceof ByteBuf buf) buf.release();
        }

        @Override
        public void close() throws Exception {
            try {
                fixture.close();
            } finally {
                services.close();
            }
        }
    }
}
