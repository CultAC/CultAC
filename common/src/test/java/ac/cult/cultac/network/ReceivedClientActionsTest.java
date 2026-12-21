package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.PacketWorldBorder;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelBlockStates;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerInfoUpdate;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.blockplace.BlockSimulatorWorldView;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReceivedClientActionsTest {
    @Test
    void placementAndResolvedBreakingApplyWorldWritesAndConsumptionThroughTheExistingBoundary() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        try (var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = fixture.player;
            player.gamemode = GameMode.SURVIVAL;
            player.x = .5;
            player.y = 64;
            player.z = -2;
            player.boundingBox = new SimpleCollisionBox(.2, 64, -2.3, .8, 65.8, -1.7, false);
            var support = new BlockPos(1, 63, 1);
            player.compensatedWorld.ensureValidationChunkLoaded(0, 0);
            player.compensatedWorld.updateBlock(
                    support,
                    DataTables.defaults().registry().block("minecraft:dirt").defaultState());
            var held = OfflineCultTestBootstrap.item("minecraft:snow_block", 3);
            // Count changes must preserve the captured typed patch.
            held.setComponent("minecraft:can_break", new NbtValue.Sequence(List.of()));
            held.setComponent(
                    "minecraft:tool",
                    CanonicalSnbt.parse(
                            "{rules:[],default_mining_speed:-0.0f,damage_per_block:1,can_destroy_blocks_in_creative:1b}"));
            var ownedHeld = held.copy();
            player.getInventory().inventory.setHeldItem(ownedHeld);
            player.packetStateData.clientSidePosition = new Vec3(.5, 64, -2);
            player.compensatedWorld.advanceClientPredictionSequence(1);
            PlaceHandler.handleQueuedUseItemOn(
                    player,
                    new ServerboundUseItemOn(
                            Hand.MAIN_HAND, support, Direction.UP, new Vec3d(.5, 1, .5), false, false, 1));
            assertEquals(
                    DataTables.defaults().registry().block("minecraft:snow_block"),
                    DataTables.defaults().registry().block(player.compensatedWorld.getBlockStateIdAt(support.above())));
            assertEquals(2, player.getInventory().getHeldItem().getCount());
            assertEquals(3, held.getCount(), "Prediction preserves the received stack");
            assertEquals(ownedHeld.patch(), player.getInventory().getHeldItem().patch());
            player.compensatedWorld.advanceClientPredictionSequence(2);
            player.compensatedWorld.startPredicting();
            try {
                assertTrue(ClientBlockActions.breakBlock(player, support.above()));
            } finally {
                player.compensatedWorld.stopPredicting(2);
            }
            assertTrue(DataTables.defaults()
                    .registry()
                    .facts(player.compensatedWorld.getBlockStateIdAt(support.above()))
                    .has(StateFacts.AIR));
            assertFalse(ClientBlockActions.breakBlock(player, support.above()));
            assertEquals(2, player.getInventory().getHeldItem().getCount());

            var edge = new BlockPos(1, 63, 0);
            player.compensatedWorld.updateBlock(
                    edge,
                    DataTables.defaults().registry().block("minecraft:dirt").defaultState());
            var missingPlace = new BlockPlace(
                    player,
                    Hand.MAIN_HAND,
                    edge,
                    Direction.NORTH,
                    player.getInventory().getHeldItem(),
                    null);
            missingPlace.setCursor(new Vec3(.5, .5, 0));
            ClientBlockActions.useOn(player, missingPlace);
            assertEquals(
                    2,
                    player.getInventory().getHeldItem().getCount(),
                    "An empty client chunk rejects placement without consumption");
            assertFalse(player.compensatedWorld.isChunkLoaded(0, -1));
            assertTrue(
                    ClientBlockActions.breakBlock(player, edge),
                    "Missing neighbors do not discard a loaded block's destruction");

            player.getInventory().inventory.selected = 4;
            player.getInventory().inventory.setHeldItem(ownedHeld);
            player.gamemode = GameMode.CREATIVE;
            player.canInstabuild = true;
            var sword = OfflineCultTestBootstrap.item("minecraft:diamond_sword");
            player.getInventory().inventory.setHeldItem(sword);
            player.compensatedWorld.updateBlock(
                    edge,
                    DataTables.defaults().registry().block("minecraft:stone").defaultState());
            assertFalse(
                    ClientBlockActions.breakBlock(player, edge),
                    "Creative destruction uses the selected hand's tool rules");
            assertSame(sword, player.getInventory().getHeldItem());
            assertEquals(
                    2,
                    player.getInventory()
                            .inventory
                            .getInventoryStorage()
                            .getItem(Inventory.HOTBAR_OFFSET)
                            .getCount());
        }
    }

    @Test
    void buildingObstructionUsesMarkerFlagsAndCachedReceivedSpectatorModes() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        try (var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = fixture.player;
            player.gamemode = GameMode.SURVIVAL;
            var view = new BlockSimulatorWorldView(
                    player.compensatedWorld,
                    player.checkManager.getListener(PacketWorldBorder.class),
                    ModelBlockStates.project(ProtocolVersion.MODEL, ProtocolVersion.MODEL));
            var shape = Shapes.create(1, 64, 1, 2, 65, 2);
            var entities = player.compensatedEntities;
            var pos = new Vec3(1.5, 64, 1.5);
            entities.addEntity(42, EntityTypeIds.ARMOR_STAND, pos, 0, 0, 0);
            assertFalse(view.isUnobstructed(shape));
            entities.updateEntityMetadata(
                    42, List.of(new EntityMetadata.Entry(15, (byte) 16, ByteBuffer.wrap(new byte[] {15, 0, 16}))));
            assertTrue(view.isUnobstructed(shape));
            entities.updateEntityMetadata(
                    42, List.of(new EntityMetadata.Entry(15, (byte) 1, ByteBuffer.wrap(new byte[] {15, 0, 1}))));
            assertTrue(view.isUnobstructed(Shapes.create(1, 65.2, 1, 2, 65.8, 2)));
            entities.removeEntity(42);

            var profile = UUID.randomUUID();
            var actions = EnumSet.of(
                    ClientboundPlayerInfoUpdate.Action.ADD_PLAYER, ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE);
            var spectator = new ClientboundPlayerInfoUpdate(
                    actions, List.of(new ClientboundPlayerInfoUpdate.Entry(profile, GameMode.SPECTATOR, Map.of())));
            entities.clientPlayerModes.update(spectator, Set.of(profile), entities.entityMap.values());
            entities.addEntity(43, EntityTypeIds.PLAYER, pos, 0, 0, 0);
            var remote = (PacketEntityPlayer) entities.getEntity(43);
            remote.profile = profile;
            assertTrue(view.isUnobstructed(shape));
            entities.clientPlayerModes.remove(List.of(profile));
            assertTrue(view.isUnobstructed(shape), "The client remote player keeps its cached PlayerInfo");
            var replacement = new ClientboundPlayerInfoUpdate(
                    actions, List.of(new ClientboundPlayerInfoUpdate.Entry(profile, GameMode.SURVIVAL, Map.of())));
            entities.clientPlayerModes.update(replacement, Set.of(profile), entities.entityMap.values());
            assertTrue(
                    view.isUnobstructed(shape),
                    "A new profile entry does not replace the old entity's cached identity");
            entities.addEntity(44, EntityTypeIds.PLAYER, pos, 0, 0, 0);
            ((PacketEntityPlayer) entities.getEntity(44)).profile = profile;
            assertFalse(view.isUnobstructed(shape));
        }
    }

    @Test
    void equipmentSwapPreservesComponentsAndAppliesItsCooldownBeforeTheNextUse() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        try (var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = fixture.player;
            player.gamemode = GameMode.SURVIVAL;
            var storage = player.getInventory().inventory.getInventoryStorage();
            player.packetStateData.clientSidePosition = new Vec3(player.x, player.y, player.z);
            var helmet = OfflineCultTestBootstrap.item("minecraft:diamond_helmet");
            helmet.setComponent("minecraft:custom_data", CanonicalSnbt.parse("{received_marker:123}"));
            var group = "test:equipment";
            helmet.setComponent(
                    "minecraft:use_cooldown", CanonicalSnbt.parse("{seconds:2.0f,cooldown_group:'test:equipment'}"));
            storage.setItem(Inventory.HOTBAR_OFFSET, helmet.copy());
            storage.setItem(Inventory.SLOT_HELMET, OfflineCultTestBootstrap.item("minecraft:iron_helmet"));
            queuedUse(player, Hand.MAIN_HAND, 1);
            assertSame(
                    ItemUtil.modelItems().item("minecraft:iron_helmet"),
                    storage.getItem(Inventory.HOTBAR_OFFSET).getItem());
            var worn = storage.getItem(Inventory.SLOT_HELMET);
            assertSame(ItemUtil.modelItems().item("minecraft:diamond_helmet"), worn.getItem());
            assertEquals(
                    123,
                    ((NbtValue.Numeric) ItemComponents.customData(worn.components())
                                    .values()
                                    .get("received_marker"))
                            .value()
                            .intValue());
            assertEquals(
                    group.toString(),
                    ItemComponents.useCooldown(worn.components()).group());
            assertTrue(player.checkManager.getCompensatedCooldown().hasItem(worn));
            assertFalse(player.isClientUsingItem());

            // A newly received held stack shares the active cooldown group.
            storage.setItem(Inventory.HOTBAR_OFFSET, helmet.copy());
            storage.setItem(Inventory.SLOT_HELMET, OfflineCultTestBootstrap.item("minecraft:iron_helmet"));
            queuedUse(player, Hand.MAIN_HAND, 2);
            assertSame(
                    ItemUtil.modelItems().item("minecraft:diamond_helmet"),
                    storage.getItem(Inventory.HOTBAR_OFFSET).getItem());
            assertSame(
                    ItemUtil.modelItems().item("minecraft:iron_helmet"),
                    storage.getItem(Inventory.SLOT_HELMET).getItem());

            // Player.canEat reads the received invulnerability ability even in survival.
            player.food = 20;
            storage.setItem(Inventory.SLOT_OFFHAND, OfflineCultTestBootstrap.item("minecraft:apple", 2));
            queuedUse(player, Hand.OFF_HAND, 3);
            assertFalse(player.isClientUsingItem());
            player.isInvulnerable = true;
            queuedUse(player, Hand.OFF_HAND, 4);
            assertTrue(player.isClientUsingItem());
            assertEquals(Hand.OFF_HAND, player.getClientItemUseHand());
            assertEquals(2, storage.getItem(Inventory.SLOT_OFFHAND).getCount());
        }
    }

    @Test
    void riptideTridentUseStartsOnlyInWaterOrRain() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        try (var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            var player = fixture.player;
            player.gamemode = GameMode.SURVIVAL;
            fixture.registrar.register(routes ->
                    routes.registerReceiveListener(PacketListenerPriority.NORMAL, new CheckManagerListener()));
            var trident = OfflineCultTestBootstrap.item("minecraft:trident");
            trident.setComponent("minecraft:enchantments", CanonicalSnbt.parse("{'minecraft:riptide':3}"));
            player.getInventory().inventory.setHeldItem(trident);
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.clientBiomeZoomSeed(55);
            world.ensureValidationChunkLoaded(0, 0);
            var names = ModelRegistryNamesState.defaults();
            int[][] palettes = new int[world.getLastClientboundSectionCount()][64];
            for (var palette : palettes) Arrays.fill(palette, names.id("minecraft:worldgen/biome", "minecraft:forest"));
            world.applyClientBiomes("minecraft:overworld", 0, 0, palettes);
            player.x = 8.5D;
            player.y = 64.0D;
            player.z = 8.5D;
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z);

            // TridentItem#use returns FAIL for a riptide trident while !Player#isInWaterOrRain.
            forwardUse(fixture, 1);
            assertFalse(player.isClientUsingItem());

            // Entity#isInRain: Level#isRainingAt needs rain, an open sky and a biome that rains there.
            world.applyClientWeather(GameEventType.RAIN_LEVEL_CHANGE, 1.0F);
            forwardUse(fixture, 2);
            assertTrue(player.isClientUsingItem());
            assertTrue(player.clientItemUse.hasObligation());
            player.clientItemUse.release();

            int stone = DataTables.defaults().registry().block("minecraft:stone").defaultState();
            world.applyBlockChangeRawDANGER(8, 67, 8, stone);
            forwardUse(fixture, 3);
            assertFalse(player.isClientUsingItem());
            assertFalse(player.clientItemUse.hasObligation());
            world.applyBlockChangeRawDANGER(8, 67, 8, 0);

            for (var palette : palettes) Arrays.fill(palette, names.id("minecraft:worldgen/biome", "minecraft:desert"));
            world.applyClientBiomes("minecraft:overworld", 0, 0, palettes);
            forwardUse(fixture, 4);
            assertFalse(player.isClientUsingItem());
            assertFalse(player.clientItemUse.hasObligation());

            world.updateBlock(8, 64, 8, DataTables.defaults().registry().block("minecraft:water").defaultState());
            forwardUse(fixture, 5);
            assertTrue(player.isClientUsingItem());
        }
    }

    private static void queuedUse(CultPlayer player, Hand hand, int sequence) {
        player.compensatedWorld.advanceClientPredictionSequence(sequence);
        PlaceHandler.handleQueuedUseItem(player, new ServerboundUseItem(hand, sequence, player.xRot, player.yRot));
    }

    private static void forwardUse(RecordReceiveFixture fixture, int sequence) {
        var frame = fixture.id(ServerboundPackets.USE_ITEM, "use_item");
        Wire.writeVarInt(frame, 0);
        Wire.writeVarInt(frame, sequence);
        frame.writeFloat(0).writeFloat(0);
        fixture.forward(frame);
    }
}
