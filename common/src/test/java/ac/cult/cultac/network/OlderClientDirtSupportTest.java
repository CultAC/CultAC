package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.packet.RegistryTags;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client decides plant support with its own rules (VegetationBlock#mayPlaceOn: #dirt or farmland;
 * SugarCaneBlock#canSurvive: #dirt or #sand below; AzaleaBlock#mayPlaceOn: clay or the former) on the #dirt it
 * received. A 26.x server's #dirt holds no grass, so such a client places no plant on grass and sends no swing, while
 * a 26.x client reads #supports_vegetation and places it.
 */
class OlderClientDirtSupportTest {
    private static final BlockPos GROUND = new BlockPos(0, 63, 2);
    private static final BlockPos SAND = new BlockPos(-1, 63, 2);
    private static final BlockPos DIRT = new BlockPos(1, 63, 2);
    /** The #dirt of a 26.x server, which a 1.21.11 client on it receives unchanged. */
    private static final List<String> NEW_DIRT =
            List.of("minecraft:dirt", "minecraft:coarse_dirt", "minecraft:rooted_dirt");
    /** The #dirt of a 1.21.11 server. */
    private static final List<String> OLD_DIRT = List.of(
            "minecraft:dirt",
            "minecraft:grass_block",
            "minecraft:podzol",
            "minecraft:coarse_dirt",
            "minecraft:mycelium",
            "minecraft:rooted_dirt",
            "minecraft:moss_block",
            "minecraft:pale_moss_block",
            "minecraft:mud",
            "minecraft:muddy_mangrove_roots");

    @Test
    void anOlderClientWithTheNewDirtPlacesNoTallFlowerOnGrassAndPicksTheGroundAfter() throws Exception {
        try (var s = new Setup(ClientVersion.V_1_21_11, NEW_DIRT, "minecraft:sunflower")) {
            assertTrue(s.place(GROUND, 1));
            s.tick();
            assertEquals("minecraft:air", s.key(GROUND.above()));
            assertEquals("minecraft:air", s.key(GROUND.above().above()));
            assertEquals(10, s.player.getInventory().getHeldItem().getCount());
            // Its next picks go through the empty cell to the ground.
            assertTrue(s.place(GROUND, 2));
            s.tick();
            assertTrue(s.dig(GROUND, 3));
            s.tick();
            assertEquals(0, s.placing.violations);
            assertEquals(0, s.breaking.violations);
        }
    }

    @Test
    void anOlderClientWithTheNewDirtPlacesNoFlowerOrSaplingOnGrassButOnDirt() throws Exception {
        for (String item : List.of("minecraft:poppy", "minecraft:oak_sapling")) {
            try (var s = new Setup(ClientVersion.V_1_21_11, NEW_DIRT, item)) {
                assertTrue(s.place(GROUND, 1));
                s.tick();
                assertEquals("minecraft:air", s.key(GROUND.above()), item);
                assertTrue(s.place(DIRT, 2));
                s.tick();
                assertEquals(item, s.key(DIRT.above()));
                assertEquals(0, s.placing.violations, item);
            }
        }
    }

    @Test
    void anOlderClientWithTheNewDirtPlacesSugarCaneAndAzaleaOnlyOnTheirOtherSupports() throws Exception {
        try (var s = new Setup(ClientVersion.V_1_21_11, NEW_DIRT, "minecraft:sugar_cane")) {
            assertTrue(s.place(GROUND, 1));
            s.tick();
            assertEquals("minecraft:air", s.key(GROUND.above()));
            assertTrue(s.place(SAND, 2));
            s.tick();
            assertEquals("minecraft:sugar_cane", s.key(SAND.above()));
        }
        try (var s = new Setup(ClientVersion.V_1_21_11, NEW_DIRT, "minecraft:azalea")) {
            s.set(DIRT, "minecraft:clay");
            assertTrue(s.place(GROUND, 1));
            s.tick();
            assertEquals("minecraft:air", s.key(GROUND.above()));
            assertTrue(s.place(DIRT, 2));
            s.tick();
            assertEquals("minecraft:azalea", s.key(DIRT.above()));
        }
    }

    @Test
    void anOlderClientWithTheNewDirtPlacesNoWitherRoseOrFungusOnGrassButOnTheirOwnSupport() throws Exception {
        var supports = Map.of(
                "minecraft:wither_rose", "minecraft:soul_soil",
                "minecraft:crimson_fungus", "minecraft:crimson_nylium");
        for (var entry : supports.entrySet()) {
            String item = entry.getKey();
            try (var s = new Setup(ClientVersion.V_1_21_11, NEW_DIRT, item)) {
                s.set(DIRT, entry.getValue());
                assertTrue(s.place(GROUND, 1));
                s.tick();
                assertEquals("minecraft:air", s.key(GROUND.above()), item);
                assertTrue(s.place(DIRT, 2));
                s.tick();
                assertEquals(item, s.key(DIRT.above()));
                assertEquals(0, s.placing.violations, item);
            }
        }
    }

    @Test
    void anOlderClientJudgesSupportByTheDirtOfItsLatestUpdateTags() throws Exception {
        try (var s = new Setup(ClientVersion.V_1_21_11, NEW_DIRT, "minecraft:sunflower")) {
            assertTrue(s.place(GROUND, 1));
            s.tick();
            assertEquals("minecraft:air", s.key(GROUND.above()));
            s.tags(OLD_DIRT);
            assertTrue(s.place(GROUND, 2));
            s.tick();
            assertEquals("minecraft:sunflower", s.key(GROUND.above()));
            assertEquals("minecraft:sunflower", s.key(GROUND.above().above()));
            assertFalse(s.place(GROUND, 3));
            assertEquals(1, s.placing.violations);
        }
        try (var s = new Setup(ClientVersion.V_1_21_11, OLD_DIRT, "minecraft:poppy")) {
            assertTrue(s.place(DIRT, 1));
            s.tick();
            assertEquals("minecraft:poppy", s.key(DIRT.above()));
            s.tags(NEW_DIRT);
            assertTrue(s.place(GROUND, 2));
            s.tick();
            assertEquals("minecraft:air", s.key(GROUND.above()));
            assertEquals(0, s.placing.violations);
        }
    }

    @Test
    void anOlderClientWhoseDirtHoldsGrassPlacesOnGrassAndAPickThroughTheFlowerFlags() throws Exception {
        try (var s = new Setup(ClientVersion.V_1_21_11, OLD_DIRT, "minecraft:sunflower")) {
            placedFlowerBlocksThePick(s);
        }
        try (var s = new Setup(ClientVersion.V_1_21_11, OLD_DIRT, "minecraft:sugar_cane")) {
            assertTrue(s.place(GROUND, 1));
            s.tick();
            assertEquals("minecraft:sugar_cane", s.key(GROUND.above()));
        }
    }

    @Test
    void aNewerClientPlacesOnGrassAndAPickThroughTheFlowerFlags() throws Exception {
        try (var s = new Setup(ClientVersion.V_26_3, NEW_DIRT, "minecraft:sunflower")) {
            placedFlowerBlocksThePick(s);
        }
        for (String item : List.of(
                "minecraft:sugar_cane",
                "minecraft:azalea",
                "minecraft:poppy",
                "minecraft:wither_rose",
                "minecraft:crimson_fungus")) {
            try (var s = new Setup(ClientVersion.V_26_3, NEW_DIRT, item)) {
                assertTrue(s.place(GROUND, 1));
                s.tick();
                assertEquals(item, s.key(GROUND.above()));
            }
        }
    }

    private static void placedFlowerBlocksThePick(Setup s) {
        assertTrue(s.place(GROUND, 1));
        s.tick();
        assertEquals("minecraft:sunflower", s.key(GROUND.above()));
        assertEquals("minecraft:sunflower", s.key(GROUND.above().above()));
        // A client holding the flower cannot pick the ground under it.
        assertFalse(s.place(GROUND, 2));
        assertEquals(1, s.placing.violations);
    }

    private static int state(String key) {
        return DataTables.defaults().registry().block(key).defaultState();
    }

    /** Every 26.3 block tag, with {@code dirt} as #dirt, as a server's update_tags carries them. */
    private static RegistryTags blockTags(List<String> dirt) {
        var registry = DataTables.defaults().registry();
        var entries = new LinkedHashMap<String, List<Integer>>();
        DataTables.defaults().tags().forEach((key, members) -> {
            if (!key.startsWith("block:")) return;
            String name = key.substring("block:".length());
            entries.put(
                    name,
                    (name.equals("minecraft:dirt") ? dirt : List.copyOf(members))
                            .stream()
                                    .map(member -> registry.blockIndex(state(member)))
                                    .toList());
        });
        return new RegistryTags(Map.of("minecraft:block", new RegistryTags.Payload(entries)));
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture = new RecordReceiveFixture(ProtocolVersion.MODEL, false);
        final CultPlayer player;
        final BreakVisibility breaking;
        final PlaceVisibility placing;

        Setup(ClientVersion client, List<String> dirt, String item) throws Exception {
            services.useNetwork(fixture.manager);
            CultAPI.INSTANCE.getPlayerDataManager().addUser(fixture.user);
            player = fixture.user.getCultPlayer();
            assertNotNull(player);
            Field version = CultPlayer.class.getDeclaredField("resolvedClientVersion");
            version.setAccessible(true);
            version.set(player, client);
            player.platformPlayer = mock(PlatformPlayer.class);
            var platformWorld = mock(PlatformWorld.class);
            when(player.platformPlayer.getWorld()).thenReturn(platformWorld);
            when(platformWorld.getName()).thenReturn("world");
            fixture.user.bind(player.platformPlayer);
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            breaking = player.checkManager.getCheck(BreakVisibility.class);
            placing = player.checkManager.getCheck(PlaceVisibility.class);
            breaking.setEnabled(true);
            placing.setEnabled(true);
            player.gamemode = GameMode.SURVIVAL;
            double x = .68, y = 64, z = -.11;
            player.x = x;
            player.y = y;
            player.z = z;
            player.packetStateData.clientSidePosition = new Vec3(x, y, z);
            player.boundingBox = new SimpleCollisionBox(x - .3, y, z - .3, x + .3, y + 1.8, z + .3);
            player.registryState = new ClientComponentRegistries();
            player.registryState.appendTags(blockTags(dirt));
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.ensureValidationChunkLoaded(0, 0);
            world.ensureValidationChunkLoaded(-1, 0);
            world.ensureValidationChunkLoaded(0, -1);
            world.ensureValidationChunkLoaded(-1, -1);
            set(GROUND, "minecraft:grass_block");
            set(SAND, "minecraft:sand");
            set(DIRT, "minecraft:dirt");
            // Water beside the grass and the sand, for SugarCaneBlock#canSurvive.
            set(new BlockPos(GROUND.x(), GROUND.y(), GROUND.z() + 1), "minecraft:water");
            set(new BlockPos(SAND.x(), SAND.y(), SAND.z() + 1), "minecraft:water");
            player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack(item, 10));
            fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
                checks.registerForwardingSendPackets(routes, PacketListenerPriority.LOW);
                routes.registerListener(PacketListenerPriority.LOWEST, new PacketPingListener());
                routes.registerSendListener(PacketListenerPriority.HIGH, new BasePacketWorldReader());
            });
        }

        /** A later update_tags with {@code dirt} as #dirt. */
        void tags(List<String> dirt) {
            player.registryState.appendTags(blockTags(dirt));
        }

        void set(BlockPos pos, String key) {
            player.compensatedWorld.applyBlockChangeRawDANGER(pos.x(), pos.y(), pos.z(), state(key));
        }

        String key(BlockPos pos) {
            return DataTables.defaults()
                    .registry()
                    .block(player.compensatedWorld.getBlockStateIdAt(pos))
                    .key();
        }

        /** A START_DESTROY_BLOCK on the top face; whether it was forwarded. */
        boolean dig(BlockPos pos, int sequence) {
            var frame = fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
            Wire.writeVarInt(frame, PlayerAction.START_DESTROY_BLOCK.ordinal());
            Wire.writeBlockPos(frame, pos);
            frame.writeByte(Direction.UP.ordinal());
            Wire.writeVarInt(frame, sequence);
            return forwarded(frame);
        }

        /** A main-hand use_item_on on the top face; whether it was forwarded. */
        boolean place(BlockPos pos, int sequence) {
            var frame = fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
            Wire.writeBlockPos(frame, pos);
            Wire.writeVarInt(frame, Direction.UP.ordinal());
            frame.writeFloat(.23F);
            frame.writeFloat(1F);
            frame.writeFloat(.38F);
            frame.writeBoolean(false).writeBoolean(false);
            Wire.writeVarInt(frame, sequence);
            return forwarded(frame);
        }

        private boolean forwarded(ByteBuf frame) {
            if (!fixture.channel.writeInbound(frame)) return false;
            ByteBuf read = fixture.channel.readInbound();
            read.release();
            return true;
        }

        void tick() {
            fixture.forward(fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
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
