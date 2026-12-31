package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.data.Components;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.BlockEntityData;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.blocksim.entity.PaintingSize;
import ac.cult.blocksim.interaction.BlockHit;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.integration.BedrockNextTickStates;
import ac.cult.cultac.bedrock.prediction.integration.BedrockProfileState;
import ac.cult.cultac.bedrock.prediction.model.BedrockCollisionFlags;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockMobJumpComponentState;
import ac.cult.cultac.bedrock.prediction.state.BedrockCameraWaterState;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.bedrock.protocol.BedrockMoveFrame;
import ac.cult.cultac.bedrock.protocol.BedrockProtocolVersion;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsH;
import ac.cult.cultac.checks.impl.combat.BedrockEntityHitboxes;
import ac.cult.cultac.checks.impl.combat.BedrockEntityReach;
import ac.cult.cultac.checks.impl.combat.BedrockPlayerReach;
import ac.cult.cultac.checks.impl.combat.EntityReach;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.AttackPlayerVisibility;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.ClientVersionFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPolarBear;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import ac.cult.cultac.utils.visibility.ClientVisibility;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import ac.grim.grimac.api.config.ConfigManager;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

class InteractionVisibilityTest {
    private static final BlockPos TARGET = new BlockPos(0, 64, 2);

    @Test
    void attacksOnlyFlagTheirTargetCategory() throws Exception {
        for (int type : new int[] {EntityTypeIds.PLAYER, EntityTypeIds.COW, EntityTypeIds.ARMOR_STAND}) {
            try (var setup = new Setup()) {
                setup.wall("stone");
                var players = setup.check(AttackPlayerVisibility.class);
                var mobs = setup.check(AttackEntityVisibility.class);
                var placing = setup.check(PlaceVisibility.class);
                var breaking = setup.check(BreakVisibility.class);
                setup.fixture.player.compensatedEntities.addEntity(42, type, new Vec3(.5, 64, 1.5), 0, 0, 0);
                assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
                assertEquals(type == EntityTypeIds.PLAYER ? 1 : 0, players.violations);
                assertEquals(type == EntityTypeIds.PLAYER ? 0 : 1, mobs.violations);
                assertEquals(0, placing.violations);
                assertEquals(0, breaking.violations);
                assertEquals("AttackPlayerVisibility", players.getConfigName());
                assertEquals("AttackMobVisibility", mobs.getConfigName());
                assertNotEquals(players.getStableKey(), mobs.getStableKey());
            }
        }
    }

    @Test
    void attackChecksIgnoreRightClicksAndMissingEntities() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            var players = setup.check(AttackPlayerVisibility.class);
            var mobs = setup.check(AttackEntityVisibility.class);
            setup.fixture.player.compensatedEntities.addEntity(42, EntityTypeIds.COW, new Vec3(.5, 64, 1.5), 0, 0, 0);
            var interaction =
                    new ServerboundInteract(42, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false);
            assertFalse(setup.route(ServerboundPackets.INTERACT, interaction).isCancelled());
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(999)).isCancelled());
            assertEquals(0, players.violations);
            assertEquals(0, mobs.violations);
        }
    }

    @Test
    void placeAndBreakPacketModificationCanBeDisabledIndependently() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            var placing = setup.check(PlaceVisibility.class);
            var breaking = setup.check(BreakVisibility.class);
            placing.setEnabled(false);
            assertFalse(setup.route(ServerboundPackets.USE_ITEM_ON, use()).isCancelled());
            assertTrue(setup.route(ServerboundPackets.PLAYER_ACTION, dig()).isCancelled());
            placing.setEnabled(true);
            breaking.setEnabled(false);
            assertTrue(setup.route(ServerboundPackets.USE_ITEM_ON, use()).isCancelled());
            assertFalse(setup.route(ServerboundPackets.PLAYER_ACTION, dig()).isCancelled());
            assertEquals("PlaceVisibility", placing.getConfigName());
            assertEquals("BreakVisibility", breaking.getConfigName());
            assertNotEquals(placing.getStableKey(), breaking.getStableKey());
        }
    }

    @Test
    void playerAndMobPacketModificationCanBeDisabledIndependently() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            var players = setup.check(AttackPlayerVisibility.class);
            var mobs = setup.check(AttackEntityVisibility.class);
            var entities = setup.fixture.player.compensatedEntities;
            entities.addEntity(42, EntityTypeIds.PLAYER, new Vec3(.5, 64, 1.5), 0, 0, 0);
            entities.addEntity(43, EntityTypeIds.COW, new Vec3(.5, 64, 1.5), 0, 0, 0);
            players.setEnabled(false);
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(43)).isCancelled());
            players.setEnabled(true);
            mobs.setEnabled(false);
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(43)).isCancelled());
        }
    }

    @Test
    void allFourChecksShareTheSelectionWorldUntilTheTickEnds() throws Exception {
        try (var setup = new Setup()) {
            setup.check(PlaceVisibility.class);
            setup.check(BreakVisibility.class);
            setup.check(AttackPlayerVisibility.class);
            setup.check(AttackEntityVisibility.class);
            var player = setup.fixture.player;
            player.compensatedEntities.addEntity(42, EntityTypeIds.PLAYER, new Vec3(.5, 64, 1.5), 0, 0, 0);
            player.compensatedEntities.addEntity(43, EntityTypeIds.COW, new Vec3(.5, 64, 1.5), 0, 0, 0);
            setup.route(ServerboundPackets.USE_ITEM, new ServerboundUseItem(Hand.MAIN_HAND, 0, 0, 0));
            var world = player.compensatedWorld;
            world.startPredicting();
            world.updateBlock(0, 64, 0, state("stone"));
            world.updateBlock(0, 65, 0, state("stone"));
            world.stopPredicting(1);
            assertFalse(setup.route(ServerboundPackets.USE_ITEM_ON, use()).isCancelled());
            assertFalse(setup.route(ServerboundPackets.PLAYER_ACTION, dig()).isCancelled());
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(43)).isCancelled());
            player.checkManager.getListener(ClientVisibilityProcessor.class).onPlayerTickEnd(null);
            assertTrue(setup.route(ServerboundPackets.USE_ITEM_ON, use()).isCancelled());
            assertTrue(setup.route(ServerboundPackets.PLAYER_ACTION, dig()).isCancelled());
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(43)).isCancelled());
        }
    }

    @Test
    void aFailingAlertNeitherStopsTheCancelNorTheNextAlert() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            var player = setup.fixture.player;
            ConfigManager config = mock(ConfigManager.class);
            when(config.getBooleanElse(anyString(), anyBoolean())).thenAnswer(invocation -> invocation.getArgument(1));
            when(config.getStringElse(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
            when(config.getBooleanElse("test-mode", false)).thenReturn(true);
            when(config.getStringElse(eq("alerts-format"), anyString())).thenReturn("alert");
            when(config.getStringListElse(eq("Punishments"), any())).thenReturn((List)
                    List.of(new LinkedHashMap<>(Map.of(
                            "checks",
                            List.of("AttackPlayerVisibility"),
                            "commands",
                            List.of("1:0 [alert]", "1:0 [alert]")))));
            player.punishmentManager.reload(config);
            var visibility = player.checkManager.getCheck(AttackPlayerVisibility.class);
            PlatformPlayer platform = mock(PlatformPlayer.class);
            doThrow(new IllegalStateException("alert"))
                    .doNothing()
                    .when(platform)
                    .sendMessage(any(Component.class));
            player.platformPlayer = platform;
            player.compensatedEntities.addEntity(42, EntityTypeIds.PLAYER, new Vec3(.5, 64, 1.5), 0, 0, 0);

            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertEquals(1, visibility.violations);
            verify(platform, times(2)).sendMessage(any(Component.class));
        }
    }

    /** CultAC#172: a pointer painting summoned on a wall, hit and clicked from in front of it and from behind. */
    @Test
    void aPaintingIsSelectedThroughItsVariantBox() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            for (int x = 5; x <= 8; x++) for (int y = 64; y <= 67; y++) setup.block(x, y, 5, "stone");
            var mobs = setup.check(AttackEntityVisibility.class);
            var interact = setup.check(InteractEntityVisibility.class);
            var painting = EntityTypes.defaults().byKey("minecraft:painting").id();
            // Painting#getAddEntityPacket sends the block position with SOUTH's 3D data value.
            player.compensatedEntities.addEntity(42, painting, new Vec3(6, 65, 6), 0, 0, 3);
            player.compensatedEntities.updateEntityMetadata(
                    42, List.of(new EntityMetadata.Entry(9, new PaintingSize(4, 4), ByteBuffer.allocate(0))));
            player.x = 8.9;
            player.y = 64;
            player.z = 8.5;
            player.yRot = 180;
            var click = new ServerboundInteract(
                    42,
                    InteractAction.INTERACT_AT,
                    Hand.MAIN_HAND,
                    Optional.of(new Vec3d(1.9030702557529144, -0.3800280778856131, 0.03125190746505524)),
                    false);
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertFalse(setup.route(ServerboundPackets.INTERACT, click).isCancelled());
            assertEquals(0, mobs.violations);
            assertEquals(0, interact.violations);
            player.x = 7.5;
            player.z = 3.5;
            player.yRot = 0;
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertTrue(setup.route(ServerboundPackets.INTERACT, click).isCancelled());
            assertEquals(1, mobs.violations);
            assertEquals(1, interact.violations);
        }
    }

    @Test
    void aPeekingShulkerIsSelectedAboveTheWallItHidesBehind() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            for (int x = -1; x <= 1; x++) {
                setup.block(x, 64, 0, "stone");
                setup.block(x, 65, 0, "smooth_stone_slab");
            }
            var mobs = setup.check(AttackEntityVisibility.class);
            var interact = setup.check(InteractEntityVisibility.class);
            player.compensatedEntities.addEntity(42, EntityTypeIds.SHULKER, new Vec3(.5, 64, -.5), 0, 0, 0);
            player.x = .5;
            player.y = 64;
            player.z = 1.5;
            player.yRot = 180;
            var click = new ServerboundInteract(
                    42,
                    InteractAction.INTERACT_AT,
                    Hand.MAIN_HAND,
                    Optional.of(new Vec3d(0, 1.6199719221143867, 0.5000305194408838)),
                    false);
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertTrue(setup.route(ServerboundPackets.INTERACT, click).isCancelled());
            peek(player, 100);
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            for (int tick = 0; tick < 20; tick++) tickEntities(player);
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertFalse(setup.route(ServerboundPackets.INTERACT, click).isCancelled());
            assertEquals(2, mobs.violations);
            assertEquals(1, interact.violations);
            peek(player, 0);
            for (int tick = 0; tick < 20; tick++) tickEntities(player);
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertEquals(3, mobs.violations);
        }
    }

    @Test
    void aStandingPolarBearIsSelectedAboveTheWallOnceItsBoxGrows() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            for (int x = 1; x <= 3; x++) {
                setup.block(x, 64, 0, "stone");
                setup.block(x, 65, 0, "stone");
            }
            setup.block(2, 64, 1, "smooth_stone_slab");
            var mobs = setup.check(AttackEntityVisibility.class);
            var interact = setup.check(InteractEntityVisibility.class);
            var type = EntityTypes.defaults().byKey("minecraft:polar_bear").id();
            player.compensatedEntities.addEntity(42, type, new Vec3(2.5, 64, -.7), 0, 0, 0);
            var bear = player.compensatedEntities.getEntity(42);
            player.x = 2.5;
            player.y = 64.5;
            player.z = 1.5;
            player.yRot = 180;
            var click = new ServerboundInteract(
                    42,
                    InteractAction.INTERACT_AT,
                    Hand.MAIN_HAND,
                    Optional.of(new Vec3d(-0.1486907159860833, 2.1199414026735033, 0.700054934993591)),
                    false);
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            data(player, 18, true);
            for (int tick = 0; tick < 3; tick++) tickEntities(player);
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertTrue(setup.route(ServerboundPackets.INTERACT, click).isCancelled());
            tickEntities(player);
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertFalse(setup.route(ServerboundPackets.INTERACT, click).isCancelled());
            assertEquals(2, mobs.violations);
            assertEquals(1, interact.violations);
            data(player, 18, false);
            for (int tick = 0; tick < 2; tick++) tickEntities(player);
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            tickEntities(player);
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertEquals(3, mobs.violations);
        }
    }

    @Test
    void aFrozenPolarBearKeepsItsStandingBox() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            var type = EntityTypes.defaults().byKey("minecraft:polar_bear").id();
            player.compensatedEntities.addEntity(42, type, new Vec3(2.5, 64, -.7), 0, 0, 0);
            var bear = (PacketEntityPolarBear) player.compensatedEntities.getEntity(42);
            data(player, 18, true);
            for (int tick = 0; tick < 2; tick++) tickEntities(player);
            assertEquals(1, bear.standAnimation());
            player.packetStateData.serverTicksFrozen = true;
            for (int tick = 0; tick < 10; tick++) tickEntities(player);
            assertEquals(1, bear.standAnimation());
            player.packetStateData.serverTicksFrozen = false;
            tickEntities(player);
            assertEquals(2, bear.standAnimation());
        }
    }

    private static void tickEntities(CultPlayer player) {
        player.packetStateData.acceptedClientTick++;
        player.compensatedEntities.tickClientEntities(entity -> entity.onMovement(player));
    }

    private static void peek(CultPlayer player, int peek) {
        data(player, WatchableIndexUtil.SHULKER_PEEK, (byte) peek);
    }

    private static void data(CultPlayer player, int index, Object value) {
        int proof = player.lastTransactionSent.get() + 1;
        player.compensatedEntities.updateEntityMetadata(
                42, List.of(new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0))), proof);
        player.sendTrailingTransaction();
        player.lastTransactionReceived.set(proof);
        player.latencyUtils.handleNettySyncTransaction(proof);
    }

    private static ServerboundInteract attack(int entityId) {
        return new ServerboundInteract(entityId, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
    }

    /**
     * A plugin's ClientboundSetCameraPacket puts the camera on a shulker attached to the wall west of it and open
     * towards the east. Minecraft#pick rays from the camera's Entity#getEyePosition, its position plus its eye height,
     * however far Shulker#makeBoundingBox opens the shell: the target's near corner is 4.30 from it, inside the block
     * interaction range, although 4.61 from the open shell's centre. A block beyond the range stays rejected.
     */
    @Test
    void aShulkerCameraPicksFromItsPositionNotItsOpenShell() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            var placing = setup.check(PlaceVisibility.class);
            setup.block(0, 64, 2, "air");
            setup.block(2, 64, 0, "stone");
            setup.block(0, 64, 4, "stone");
            setup.block(0, 64, 6, "stone");
            player.compensatedEntities.addEntity(42, EntityTypeIds.SHULKER, new Vec3(3.5, 64, .5), 0, 0, 0);
            var shulker = (PacketEntityShulker) player.compensatedEntities.getEntity(42);
            shulker.onShapeData(Direction.WEST, (byte) 100);
            for (int tick = 0; tick < 20; tick++) {
                shulker.onMovement(player);
                player.packetStateData.acceptedClientTick++;
            }
            assertEquals(5.0, shulker.getPossibleMovementCollisionBoxes().maxX);
            player.cameraEntity.onSetCamera(42);
            for (int id = player.lastTransactionReceived.get() + 1; id <= player.lastTransactionSent.get() + 1; id++) {
                player.lastTransactionReceived.set(id);
                player.latencyUtils.handleNettySyncTransaction(id);
            }
            assertFalse(player.cameraEntity.isSelf());

            var near = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, new BlockPos(0, 64, 4), Direction.NORTH, new Vec3d(.9, .5, 0), false, false, 1);
            assertFalse(setup.route(ServerboundPackets.USE_ITEM_ON, near).isCancelled());
            assertEquals(0, placing.violations);
            var far = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, new BlockPos(0, 64, 6), Direction.NORTH, new Vec3d(.9, .5, 0), false, false, 2);
            assertTrue(setup.route(ServerboundPackets.USE_ITEM_ON, far).isCancelled());
            assertEquals(1, placing.violations);
        }
    }

    private static ServerboundUseItemOn use() {
        return new ServerboundUseItemOn(Hand.MAIN_HAND, TARGET, Direction.NORTH, new Vec3d(.5, .5, 0), false, false, 1);
    }

    private static ServerboundPlayerAction dig() {
        return new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, TARGET, Direction.NORTH, 2);
    }

    @Test
    void emptyHandUseAndDigBothRejectAWallWithoutReadingRotation() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            var place = setup.check(PlaceVisibility.class);
            var breaking = setup.check(BreakVisibility.class);
            for (float angle : new float[] {-180, -90, 0, 90, 180}) {
                setup.fixture.player.xRot = angle;
                setup.fixture.player.yRot = angle / 2;
                var use = new ServerboundUseItemOn(
                        Hand.MAIN_HAND, TARGET, Direction.NORTH, new Vec3d(.5, .5, 0), false, false, 1);
                double before = place.violations;
                place.onUseItemOn(
                        new PacketReceiveEvent<>(
                                setup.fixture.user, ConnectionPhase.PLAY, ServerboundPackets.USE_ITEM_ON, use),
                        setup.fixture.player,
                        use);
                assertEquals(before + 1, place.violations);
                var dig = new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, TARGET, Direction.NORTH, 2);
                before = breaking.violations;
                breaking.onDig(
                        new PacketReceiveEvent<>(
                                setup.fixture.user, ConnectionPhase.PLAY, ServerboundPackets.PLAYER_ACTION, dig),
                        setup.fixture.player,
                        dig);
                assertEquals(before + 1, breaking.violations);
            }
        }
    }

    @Test
    void clearFrontFaceIsPossibleAndBackFaceIsImpossible() throws Exception {
        try (var setup = new Setup()) {
            assertFalse(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0));
            assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.SOUTH, 0));
            assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.SOUTH, .0002));
        }
    }

    @Test
    void glassBlocksPickingWhileAnOpenSlabRegionRemainsVisible() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("glass");
            assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0));
            setup.wall("air");
            setup.block(0, 64, 0, "oak_slab[type=bottom,waterlogged=false]");
            assertFalse(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0));
        }
    }

    @Test
    void entitySilhouetteMustBeCompletelyCovered() throws Exception {
        try (var setup = new Setup()) {
            var entity = new SimpleCollisionBox(.2, 64, 1.2, .8, 65.8, 1.8);
            assertFalse(setup.visibility.entityHidden(entity, 0));
            setup.wall("stone");
            assertTrue(setup.visibility.entityHidden(entity, 0));
            setup.block(0, 65, 0, "air");
            assertFalse(setup.visibility.entityHidden(entity, 0));
        }
    }

    @Test
    void entityReachUsesTheReceivedInteractionAttribute() throws Exception {
        try (var setup = new Setup()) {
            var target = new SimpleCollisionBox(.2, 64, 2, .8, 65.8, 2.5);
            assertTrue(setup.visibility.entityHidden(target, 0));
            setup.fixture
                    .player
                    .compensatedEntities
                    .getSelf()
                    .entityInteractionRange
                    .replace(4, List.of());
            assertFalse(setup.visibility.entityHidden(target, 0));
            setup.wall("stone");
            assertTrue(setup.visibility.entityHidden(target, 0));
        }
    }

    @Test
    void eyeBufferPermitsOneMillimetreWithoutExpandingTheTarget() throws Exception {
        try (var setup = new Setup()) {
            assertFalse(setup.visibility.entityHidden(new SimpleCollisionBox(.2, 64, 1.5005, .8, 65.8, 1.8), 0));
            assertTrue(setup.visibility.entityHidden(new SimpleCollisionBox(.2, 64, 1.5011, .8, 65.8, 1.8), 0));
            setup.wall("stone");
            assertTrue(setup.visibility.entityHidden(new SimpleCollisionBox(.2, 64, 1.5005, .8, 65.8, 1.8), 0));
        }
    }

    @Test
    void anEntityReachEnforcesIsLeftToReachBeyondEveryPickRange() throws Exception {
        for (int type : new int[] {EntityTypeIds.PLAYER, EntityTypeIds.COW, EntityTypeIds.OAK_BOAT}) {
            try (var setup = new Setup()) {
                var players = setup.check(AttackPlayerVisibility.class);
                var mobs = setup.check(AttackEntityVisibility.class);
                setup.check(PlayerReach.class);
                setup.check(EntityReach.class);
                setup.block(0, 64, 2, "air");
                // 3.7 blocks from the eye to the hitbox: out of reach, in plain sight.
                setup.fixture.player.compensatedEntities.addEntity(42, type, new Vec3(.5, 64, 2.5), 0, 0, 0);
                assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
                assertEquals(0, players.violations + mobs.violations);
            }
        }
    }

    @Test
    void targetsReachDoesNotEnforceStayHiddenBeyondRange() throws Exception {
        for (int type : new int[] {EntityTypeIds.SHULKER, EntityTypeIds.ARMOR_STAND}) {
            try (var setup = new Setup()) {
                var mobs = setup.check(AttackEntityVisibility.class);
                setup.check(EntityReach.class);
                setup.block(0, 64, 2, "air");
                setup.fixture.player.compensatedEntities.addEntity(42, type, new Vec3(.5, 64, 2.5), 0, 0, 0);
                assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled(), "type=" + type);
                assertEquals(1, mobs.violations, "type=" + type);
            }
        }
        try (var setup = new Setup()) {
            var reach = setup.check(EntityReach.class);
            setup.block(0, 64, 2, "air");
            setup.fixture.player.compensatedEntities.addEntity(
                    42, EntityTypeIds.OAK_BOAT, new Vec3(.5, 64, 2.5), 0, 0, 0);
            var boat = setup.fixture.player.compensatedEntities.getEntity(42);
            assertTrue(reach.enforcesReach(boat), "A Java client's boat is left to reach");
            assertTrue(reach.measuresBeyondReach(boat));
            setup.fixture.player.movementPlatform = MovementPlatform.BEDROCK;
            assertFalse(
                    setup.check(BedrockEntityReach.class).enforcesReach(boat),
                    "Reach does not enforce a Bedrock client's boat");
        }
    }

    @Test
    void aBedrockClientsTargetsAreJudgedOnTheBoxGrownByItsPickMargin() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var players = setup.check(BedrockPlayerReach.class);
            var java = setup.check(EntityReach.class);
            var player = setup.fixture.player;
            player.movementPlatform = MovementPlatform.BEDROCK;
            player.bedrockState = new BedrockPlayerState(player.playerUUID);
            player.compensatedEntities.addEntity(42, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, 2.5), 0, 0, 0);
            player.compensatedEntities.addEntity(43, EntityTypeIds.PLAYER, new Vec3(2.5, 64, 2.5), 0, 0, 0);
            var zombie = player.compensatedEntities.getEntity(42);
            var remote = player.compensatedEntities.getEntity(43);

            bedrockProtocol(player, 2193);
            assertTrue(players.enforcesReach(remote), "every version lerps remote players");
            bedrockProtocol(player, BedrockProtocolVersion.V1_26_60.protocol());
            assertTrue(entities.enforcesReach(zombie), "1.26.60 lerps mobs");
            assertFalse(java.enforcesReach(zombie), "a Bedrock client's attacks flag BedrockEntityReach");

            SimpleCollisionBox shown = zombie.getPossibleMovementCollisionBoxes();
            SimpleCollisionBox picked = entities.getReachBox(zombie);
            assertEquals(shown.minX - 0.1, picked.minX, 1.0E-9);
            assertEquals(shown.minY - 0.1, picked.minY, 1.0E-9);
            assertEquals(shown.minZ - 0.1, picked.minZ, 1.0E-9);
            assertEquals(shown.maxX + 0.1, picked.maxX, 1.0E-9);
            assertEquals(shown.maxY + 0.1, picked.maxY, 1.0E-9);
            assertEquals(shown.maxZ + 0.1, picked.maxZ, 1.0E-9);
        }
    }

    @Test
    void aBedrockClientsActorIsSizedByTheDataItReceived() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var player = setup.fixture.player;
            player.movementPlatform = MovementPlatform.BEDROCK;
            player.bedrockState = new BedrockPlayerState(player.playerUUID);
            bedrockProtocol(player, BedrockProtocolVersion.V1_26_60.protocol());
            player.compensatedEntities.addEntity(42, EntityTypeIds.OAK_BOAT, new Vec3(.5, 64, 2.5), 0, 0, 0);
            var boat = player.compensatedEntities.getEntity(42);

            boat.setBedrockSize(1.6F, 0.6F, 1.0F);
            boat.refreshDimensions(player);
            SimpleCollisionBox picked = entities.getReachBox(boat);
            assertEquals(1.6F + 0.2, picked.maxX - picked.minX, 1.0E-6);
            assertEquals(1.6F + 0.2, picked.maxZ - picked.minZ, 1.0E-6);
            assertEquals(0.6F + 0.2, picked.maxY - picked.minY, 1.0E-6);

            boat.setBedrockSize(null, null, 2.0F);
            boat.refreshDimensions(player);
            picked = entities.getReachBox(boat);
            assertEquals(3.2F + 0.2, picked.maxX - picked.minX, 1.0E-6);
            assertEquals(1.2F + 0.2, picked.maxY - picked.minY, 1.0E-6);
        }
    }

    @Test
    void aBedrockClientPicksFromInsideABoxWhateverItsView() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            var player = bedrockAttacker(setup);
            // A zombie's box holds the client's eye, where its pick reports the hit.
            player.compensatedEntities.addEntity(
                    42, EntityTypeIds.ZOMBIE, new Vec3(player.x + 0.2, player.y, player.z), 0, 0, 0);
            Vec3 eye = new Vec3(player.x, player.y + 1.62001, player.z);

            bedrockTick(player, 120);
            bedrockTick(player, 120);
            entities.onBedrockAttack(42, eye, 1.0E-5);
            bedrockTick(player, 120);
            assertEquals(0, hitboxes.violations);
            assertEquals(0, entities.violations);
        }
    }

    @Test
    void aBedrockClientPicksARavagerOnItsFixedSubBox() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var player = bedrockAttacker(setup);
            player.compensatedEntities.addEntity(42, EntityTypeIds.RAVAGER, new Vec3(.5, 64, 2.5), 0, 0, 0);
            var ravager = player.compensatedEntities.getEntity(42);

            for (float scale : new float[] {1.0F, 1.5F, 0.6F}) {
                ravager.setBedrockSize(1.2F, 1.9F, scale);
                ravager.refreshDimensions(player);
                SimpleCollisionBox picked = entities.getReachBox(ravager);
                assertEquals(1.95 + 0.2, picked.maxX - picked.minX, 1.0E-6, "scale " + scale);
                assertEquals(1.95 + 0.2, picked.maxZ - picked.minZ, 1.0E-6, "scale " + scale);
                assertEquals(64 - 0.1, picked.minY, 1.0E-6, "scale " + scale);
                assertEquals(64 + 2.2 + 0.1, picked.maxY, 1.0E-6, "scale " + scale);
            }
        }
    }

    @Test
    void aBedrockClientsAttackRangeIsItsPickRange() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            var player = bedrockAttacker(setup);
            // Each zombie's box grown by the pick margin starts 2.85 and 2.95 blocks in front of the eye.
            player.compensatedEntities.addEntity(
                    42, EntityTypeIds.ZOMBIE, new Vec3(player.x, player.y, player.z + 3.25), 0, 0, 0);
            player.compensatedEntities.addEntity(
                    43, EntityTypeIds.ZOMBIE, new Vec3(player.x, player.y, player.z + 3.35), 0, 0, 0);
            double eye = player.y + 1.62;

            entities.onBedrockAttack(42, new Vec3(player.x, eye, player.z + 2.85), 1.0E-5);
            bedrockTick(player, 0);
            assertEquals(0, entities.violations);
            entities.onBedrockAttack(43, new Vec3(player.x, eye, player.z + 2.95), 1.0E-5);
            bedrockTick(player, 0);
            assertEquals(1, entities.violations);
            player.gamemode = GameMode.CREATIVE;
            entities.onBedrockAttack(43, new Vec3(player.x, eye, player.z + 2.95), 1.0E-5);
            bedrockTick(player, 0);
            assertEquals(1, entities.violations);
            assertEquals(0, hitboxes.violations);
        }
    }

    @Test
    void aBedrockClientsHitLiesOnTheTargetAlongAViewItTurnedTo() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            var player = bedrockAttacker(setup);
            player.compensatedEntities.addEntity(
                    42, EntityTypeIds.ZOMBIE, new Vec3(player.x, player.y, player.z + 2.5), 0, 0, 0);
            // Where a view along +z from the eye enters the zombie's box grown by the pick margin.
            Vec3 front = new Vec3(player.x, player.y + 1.62, player.z + 2.1);

            entities.onBedrockAttack(42, front, 1.0E-5);
            bedrockTick(player, 0);
            assertEquals(0, hitboxes.violations, "the view met the hit");

            entities.onBedrockAttack(42, new Vec3(front.x + 0.5, front.y, front.z), 1.0E-5);
            bedrockTick(player, 0);
            assertEquals(1, hitboxes.violations, "the hit lies off the box");

            bedrockTick(player, 60);
            bedrockTick(player, 60);
            entities.onBedrockAttack(42, front, 1.0E-5);
            bedrockTick(player, 60);
            assertEquals(2, hitboxes.violations, "every view the client had looked away");

            entities.onBedrockAttack(42, front, 1.0E-5);
            bedrockTick(player, -60);
            assertEquals(2, hitboxes.violations, "the view turned across the hit that tick");
            assertEquals(0, entities.violations);
        }
    }

    @Test
    void anExperimentalBedrockReachCheckDropsAnImpossibleHitOnlyWithExperimentalChecksOn() throws Exception {
        try (var setup = new Setup()) {
            var players = setup.check(BedrockPlayerReach.class);
            var player = bedrockAttacker(setup);
            player.compensatedEntities.addEntity(
                    43, EntityTypeIds.PLAYER, new Vec3(player.x, player.y, player.z + 2.5), 0, 0, 0);
            // Where a view along +z from the eye enters the player's box grown by the pick margin, and a hit off it.
            Vec3 front = new Vec3(player.x, player.y + 1.62, player.z + 2.1);
            Vec3 offBox = new Vec3(front.x + 0.5, front.y, front.z);
            assertTrue(players.isExperimental());

            player.setExperimentalChecks(true);
            assertFalse(players.onBedrockAttack(43, front, 1.0E-5), "the hit lies on the box");
            bedrockTick(player, 0);
            assertTrue(players.onBedrockAttack(43, offBox, 1.0E-5), "the hit lies off the box");
            bedrockTick(player, 0);

            player.setExperimentalChecks(false);
            assertFalse(players.onBedrockAttack(43, offBox, 1.0E-5), "experimental checks are off");
            bedrockTick(player, 0);
        }
    }

    @Test
    void aBedrockTouchClientPicksAnywhereAroundIt() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            var player = bedrockAttacker(setup);
            bedrockTick(player, 0, TOUCH);
            double eye = player.y + 1.62;
            // One zombie 60 degrees to the side of the view and one behind it, each 2.3 blocks from the eye.
            double side = Math.toRadians(60);
            Vec3 aside = new Vec3(player.x - Math.sin(side) * 2.3, player.y, player.z + Math.cos(side) * 2.3);
            Vec3 behind = new Vec3(player.x, player.y, player.z - 2.3);
            player.compensatedEntities.addEntity(42, EntityTypeIds.ZOMBIE, aside, 0, 0, 0);
            player.compensatedEntities.addEntity(43, EntityTypeIds.ZOMBIE, behind, 0, 0, 0);

            entities.onBedrockAttack(42, new Vec3(aside.x, eye, aside.z), 1.0E-5);
            bedrockTick(player, 0, TOUCH);
            assertEquals(0, hitboxes.violations, "a touch picks at a screen point off the view");

            entities.onBedrockAttack(43, new Vec3(behind.x, eye, behind.z), 1.0E-5);
            bedrockTick(player, 0, TOUCH);
            assertEquals(0, hitboxes.violations, "a touch picks behind the look");

            bedrockTick(player, 0, MOUSE);
            entities.onBedrockAttack(42, new Vec3(aside.x, eye, aside.z), 1.0E-5);
            bedrockTick(player, 0, MOUSE);
            assertEquals(1, hitboxes.violations, "a mouse picks along the view");
            assertEquals(0, entities.violations);
        }
    }

    @Test
    void aBedrockClientKeepsAHitInThePickMarginWhateverBlocksLieAlongItsRay() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            setup.fixture.player.x = .5;
            setup.fixture.player.y = 64;
            setup.fixture.player.z = -1.5;
            var player = bedrockAttacker(setup);
            player.compensatedEntities.addEntity(
                    42, EntityTypeIds.ZOMBIE, new Vec3(player.x, player.y, player.z + 2.5), 0, 0, 0);
            // Where views 0.35 to the side of the zombie's centre enter its box grown by the pick margin, 0.15 above
            // its feet and at eye height; neither crosses its box without the margin.
            Vec3 low = new Vec3(player.x + 0.35, player.y + 0.15, player.z + 2.1);
            Vec3 level = new Vec3(player.x + 0.35, player.y + 1.62, player.z + 2.1);

            // A floor every view toward the low hit meets, from any eye height, and a wall 3.5 blocks ahead.
            for (int x = -1; x <= 2; x++) {
                for (int z = -2; z <= 4; z++) setup.block(x, 63, z, "stone");
            }
            wall(setup, 2);

            bedrockAttackAt(player, entities, low);
            assertEquals(0, hitboxes.violations, "a mouse keeps the hit past the floor");
            bedrockAttackAt(player, entities, level);
            assertEquals(0, hitboxes.violations, "a mouse keeps the hit past the wall");
            touchAttackAt(player, entities, level);
            assertEquals(0, hitboxes.violations, "a touch screen keeps the hit past the wall");
            assertEquals(0, entities.violations);
        }
    }

    private static void wall(Setup setup, int z) {
        for (int x = 0; x <= 3; x++) {
            for (int y = 63; y <= 69; y++) setup.block(x, y, z, "stone");
        }
    }

    // Two touch ticks, an attack reporting hit, and the tick that ends it, all with a level view along +z.
    private static void touchAttackAt(CultPlayer player, BedrockEntityReach entities, Vec3 hit) {
        bedrockTick(player, 0, TOUCH);
        bedrockTick(player, 0, TOUCH);
        entities.onBedrockAttack(42, hit, 1.0E-5);
        bedrockTick(player, 0, TOUCH);
    }

    @Test
    void aBedrockClientPicksFromTheEyeItsCameraEasedTo() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            var player = bedrockAttacker(setup);
            // The zombie's box grown by the pick margin starts 2.85 blocks in front of the client.
            player.compensatedEntities.addEntity(
                    42, EntityTypeIds.ZOMBIE, new Vec3(player.x, player.y, player.z + 3.25), 0, 0, 0);
            double standing = 1.62001;
            double sneaking = standing - 0.35;

            carryCamera(player, 0.35F, 0.35F);
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + sneaking, player.z + 2.85), sneaking);
            assertEquals(0, hitboxes.violations, "a sneaking client picks from its lowered eye");
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + standing, player.z + 2.85), standing);
            assertEquals(1, hitboxes.violations, "a level view from the lowered eye does not meet the standing hit");

            // Halfway through easing down from standing, the eye lies between the two heights.
            carryCamera(player, 0.175F, 0.0F);
            double easing = standing - 0.1;
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + easing, player.z + 2.85), easing);
            assertEquals(1, hitboxes.violations, "the eye passed this height as its camera eased");
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + sneaking, player.z + 2.85), sneaking);
            assertEquals(2, hitboxes.violations, "the eye had not yet eased down to sneaking height");
            assertEquals(0, entities.violations);

            // A standing client measures its reach from its standing eye only.
            carryCamera(player, 0.0F, 0.0F);
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + 0.4, player.z + 2.85), standing);
            assertEquals(1, entities.violations, "the low hit lies beyond range from the standing eye");
        }
    }

    // The movement engine's carried state for the client's next tick, with its camera offset now and a tick before.
    private static void carryCamera(CultPlayer player, float current, float previous) throws Exception {
        var state = BedrockMovementState.fromPhysicalFeet(
                        new ac.cult.cultac.bedrock.prediction.geometry.Vec3d(player.x, player.y, player.z),
                        ac.cult.cultac.bedrock.prediction.geometry.Vec3d.ZERO,
                        BedrockInputFrame.idle(11L),
                        BedrockCollisionFlags.ON_GROUND)
                .withCameraWater(new BedrockCameraWaterState(current, previous, false, false));
        Field carry = SimulationProcessor.class.getDeclaredField("profileCarry");
        carry.setAccessible(true);
        carry.set(
                player.checkManager.getSimulationProcessor(),
                new BedrockNextTickStates(
                        List.of(new BedrockProfileState.Entry(state, BedrockMobJumpComponentState.DEFAULT))));
    }

    // A tick turned toward hit from the standing eye, then an attack reporting it and the tick that ends with that
    // view.
    private static void bedrockAttackAt(CultPlayer player, BedrockEntityReach entities, Vec3 hit) {
        bedrockAttackAt(player, entities, hit, 1.62);
    }

    // The same from an eye this high above the feet.
    private static void bedrockAttackAt(CultPlayer player, BedrockEntityReach entities, Vec3 hit, double eye) {
        double x = hit.x - player.x;
        double y = hit.y - (player.y + eye);
        double z = hit.z - player.z;
        float yaw = (float) Math.toDegrees(Math.atan2(-x, z));
        float pitch = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
        bedrockTick(player, yaw, pitch, MOUSE);
        bedrockTick(player, yaw, pitch, MOUSE);
        entities.onBedrockAttack(42, hit, 1.0E-5);
        bedrockTick(player, yaw, pitch, MOUSE);
    }

    // A survival Bedrock client on 1.26.60 standing at the setup's position, looking along +z.
    private static CultPlayer bedrockAttacker(Setup setup) {
        CultPlayer player = setup.fixture.player;
        player.movementPlatform = MovementPlatform.BEDROCK;
        player.bedrockState = new BedrockPlayerState(player.playerUUID);
        player.lastX = player.x;
        player.lastY = player.y;
        player.lastZ = player.z;
        bedrockTick(player, 0);
        bedrockTick(player, 0);
        return player;
    }

    // PlayerAuthInput input modes.
    private static final int MOUSE = 1;

    private static final int TOUCH = 2;

    // A Bedrock client tick that ends with the client turned to yaw, level.
    private static void bedrockTick(CultPlayer player, float yaw) {
        bedrockTick(player, yaw, MOUSE);
    }

    private static void bedrockTick(CultPlayer player, float yaw, int inputMode) {
        bedrockTick(player, yaw, 0, inputMode);
    }

    private static void bedrockTick(CultPlayer player, float yaw, float pitch, int inputMode) {
        player.bedrockState.offerAuthInputFrame(BedrockAuthInputFrame.builder(player.playerUUID)
                .protocolVersion(BedrockProtocolVersion.V1_26_60.protocol())
                .inputMode(inputMode)
                .rotation(yaw, pitch, yaw)
                .build());
        player.checkManager.endBedrockClientTick();
    }

    private static void bedrockProtocol(CultPlayer player, int protocol) {
        player.bedrockState.setLastMoveFrame(new BedrockMoveFrame(
                player.playerUUID, new BedrockProtocolVersion(protocol), 0, new Vec3(.5, 64, -1.5), 0, 0, 0));
    }

    @Test
    void anOccludedEyeInRangeIsNotRescuedByAnotherEyeBeyondRange() throws Exception {
        try (var setup = new Setup()) {
            var mobs = setup.check(AttackEntityVisibility.class);
            // Standing and crouching eyes are within 2.95 blocks; the crawling eye is 3.08 blocks away.
            setup.fixture.player.compensatedEntities.addEntity(
                    42, EntityTypeIds.SILVERFISH, new Vec3(.5, 65.3, 1.65), 0, 0, 0);
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            setup.fixture
                    .player
                    .checkManager
                    .getListener(ClientVisibilityProcessor.class)
                    .onPlayerTickEnd(null);
            // Blocks every ray from the two eyes in range; the crawling eye still sees under it.
            setup.block(0, 65, -1, "stone");
            setup.withoutTickEnd();
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertEquals(1, mobs.violations);
            setup.fixture
                    .player
                    .checkManager
                    .getListener(ClientVisibilityProcessor.class)
                    .onPlayerTickEnd(null);
            setup.fixture
                    .player
                    .compensatedEntities
                    .getSelf()
                    .entityInteractionRange
                    .replace(3.2, List.of());
            assertFalse(
                    setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled(),
                    "Within range the crawling eye sees it");
        }
    }

    @Test
    void aStandingAttackerIsNotShownATargetOnlyTheCrawlingEyeSees() throws Exception {
        try (var setup = new Setup()) {
            var mobs = setup.check(AttackEntityVisibility.class);
            setup.fixture.player.compensatedEntities.addEntity(
                    42, EntityTypeIds.SILVERFISH, new Vec3(.5, 65.3, 1.65), 0, 0, 0);
            setup.fixture
                    .player
                    .compensatedEntities
                    .getSelf()
                    .entityInteractionRange
                    .replace(3.2, List.of());
            setup.block(0, 65, -1, "stone");
            setup.fixture.player.refreshPlayerPose();
            assertEquals(Pose.STANDING, setup.fixture.player.pose);
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertEquals(1, mobs.violations);
        }
    }

    @Test
    void aCrawlingAttackerSeesATargetFromTheCrawlingEye() throws Exception {
        try (var setup = new Setup()) {
            var mobs = setup.check(AttackEntityVisibility.class);
            setup.fixture.player.compensatedEntities.addEntity(
                    42, EntityTypeIds.SILVERFISH, new Vec3(.5, 65.3, 1.65), 0, 0, 0);
            setup.fixture
                    .player
                    .compensatedEntities
                    .getSelf()
                    .entityInteractionRange
                    .replace(3.2, List.of());
            setup.block(0, 65, -1, "stone");
            setup.block(0, 65, -2, "stone");
            setup.fixture.player.refreshPlayerPose();
            assertEquals(Pose.SWIMMING, setup.fixture.player.pose);
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertEquals(0, mobs.violations);
        }
    }

    @Test
    void everyPossiblePoseHeightCanSupplyARealVisibleRay() throws Exception {
        // The blocker is close to the eye so the other two discrete heights
        // cannot slope into the opening before hitting it.
        try (var setup = new Setup()) {
            setup.block(0, 64, -1, "stone");
            setup.block(0, 65, -1, "oak_slab[type=top]");
            setup.withoutTickEnd();
            assertFalse(
                    setup.visibility.entityHidden(new SimpleCollisionBox(.2, 65.25, 1.2, .8, 65.3, 1.8), 0),
                    "Only the crouching eye can see this opening");
        }
        try (var setup = new Setup()) {
            setup.block(0, 65, -1, "stone");
            setup.withoutTickEnd();
            assertFalse(
                    setup.visibility.entityHidden(new SimpleCollisionBox(.2, 64.25, 1.2, .8, 64.45, 1.8), 0),
                    "Only the crawling/swimming/flying/spin eye can see this opening");
        }
        try (var setup = new Setup()) {
            setup.fixture.player.pose = Pose.SWIMMING;
            setup.block(0, 64, -1, "stone");
            setup.block(0, 65, -1, "oak_slab[type=bottom]");
            setup.withoutTickEnd();
            assertFalse(
                    setup.visibility.entityHidden(new SimpleCollisionBox(.2, 65.62, 1.2, .8, 65.65, 1.8), 0),
                    "The standing eye remains possible when the tracked pose is swimming");
        }
    }

    @Test
    void heightsBetweenPosesAreNotInvented() throws Exception {
        try (var setup = new Setup()) {
            setup.block(0, 64, -1, "oak_slab[type=bottom]");
            setup.block(0, 65, -1, "stone");
            assertTrue(setup.visibility.entityHidden(new SimpleCollisionBox(.2, 64.85, 1.2, .8, 64.9, 1.8), 0));
        }
    }

    @Test
    void touchingBlockSeamsDoNotBecomeVisibleWithEyeOrPacketPositionError() throws Exception {
        try (var setup = new Setup()) {
            setup.fixture.player.x = 1;
            for (int x = 0; x <= 1; x++) {
                setup.block(x, 64, 0, "stone");
                setup.block(x, 65, 0, "stone");
            }
            var entity = new SimpleCollisionBox(.99995, 64.25, 1.2, 1.00005, 65.75, 1.8);
            for (double error : new double[] {0, .0002, .03}) {
                assertTrue(setup.visibility.entityHidden(entity, error), "position error=" + error);
                assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, error));
            }
            assertEquals(ClientVisibility.BlockVisibility.OCCLUDED, setup.visibility.blockVisibility(TARGET, 10));
        }
    }

    @Test
    void anEyeNextToAWallCannotUseTheBufferToEnterIt() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            setup.fixture.player.z = -.0005;
            assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0));
            assertTrue(setup.visibility.entityHidden(new SimpleCollisionBox(.2, 64, 1.2, .8, 65.8, 1.8), 0));
            assertEquals(ClientVisibility.BlockVisibility.OCCLUDED, setup.visibility.blockVisibility(TARGET, 10));
        }
    }

    @Test
    void anAlternativePoseCannotPutTheEyeInsideTheCeiling() throws Exception {
        try (var setup = new Setup()) {
            setup.fixture.player.pose = Pose.SWIMMING;
            setup.block(0, 65, -2, "stone");
            // This entity contains the standing eye, which is inside the ceiling.
            // The actual crawling eye still has to ray through the ceiling to it.
            assertTrue(setup.visibility.entityHidden(new SimpleCollisionBox(.2, 65.5, -1.8, .8, 65.9, -1.2), 0));
        }
    }

    @Test
    void aRayCannotPassThroughTheContactPointOfADiagonalSolidCorner() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            player.x = -.5;
            player.z = -.5;
            player.compensatedWorld.ensureValidationChunkLoaded(-1, -1);
            player.compensatedWorld.ensureValidationChunkLoaded(-1, 0);
            var target = new BlockPos(0, 64, 0);
            setup.block(0, 64, 0, "stone");
            for (int y : new int[] {64, 65}) {
                setup.block(0, y, -1, "stone");
                setup.block(-1, y, 0, "stone");
            }
            assertTrue(setup.visibility.blockFaceHidden(target, Direction.NORTH, 0));
            assertTrue(setup.visibility.blockFaceHidden(target, Direction.WEST, 0));
            assertEquals(ClientVisibility.BlockVisibility.OCCLUDED, setup.visibility.blockVisibility(target, 10));
        }
    }

    @Test
    void entitySelectionDoesNotExposeAReachExpandedHitboxThroughATouchingCorner() throws Exception {
        for (int type : new int[] {EntityTypeIds.PLAYER, EntityTypeIds.COW, EntityTypeIds.ARMOR_STAND}) {
            try (var setup = new Setup()) {
                var player = setup.fixture.player;
                player.x = -.5;
                player.z = -.5;
                player.compensatedWorld.ensureValidationChunkLoaded(-1, -1);
                player.compensatedWorld.ensureValidationChunkLoaded(-1, 0);
                for (int y : new int[] {64, 65}) {
                    setup.block(0, y, -1, "stone");
                    setup.block(-1, y, 0, "stone");
                }
                double halfWidth = type == EntityTypeIds.COW ? .45F : type == EntityTypeIds.ARMOR_STAND ? .25F : .3F;
                player.compensatedEntities.addEntity(42, type, new Vec3(halfWidth + .01, 64, halfWidth + .01), 0, 0, 0);
                var entity = player.compensatedEntities.getEntity(42);
                assertTrue(setup.visibility.entityHidden(entity.getPossibleMovementCollisionBoxes(), 0));
                assertTrue(
                        setup.visibility.entityHidden(entity.getPossibleCollisionBoxes(), 0),
                        "A Java client's reach box is its physical hitbox");
                for (double error : new double[] {0, .0002, .03}) {
                    assertTrue(
                            setup.visibility.entityHidden(entity, error), "Native selection uses the physical hitbox");
                    assertTrue(setup.visibility.entityInteractionHidden(entity, error));
                }
                Check check = type == EntityTypeIds.PLAYER
                        ? setup.check(AttackPlayerVisibility.class)
                        : setup.check(AttackEntityVisibility.class);
                assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
                assertEquals(1, check.violations);
            }
        }
    }

    @Test
    void hotbarPacketRetainsExactlyTheOldAndNewSelectionCandidates() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            var sword = ItemUtil.modelItems().stack("minecraft:iron_sword", 1);
            var components =
                    new Components(Map.of("minecraft:attack_range", JsonParser.parseString("{\"max_reach\":4}")));
            var ranged = new SimItemStack(sword.definition(), 1, components);
            var storage = player.getInventory().inventory.getInventoryStorage();
            storage.setItem(36, ranged);
            var target = new SimpleCollisionBox(.2, 64, 2, .8, 65.8, 2.5);
            player.packetStateData.lastSlotSelected = 0;
            setup.visibility.onSlotChange(1);
            player.packetStateData.lastSlotSelected = 1;
            assertFalse(setup.visibility.entityHidden(target, 0), "Keyboard selection follows this tick's pick");
            setup.visibility.endSelection();
            assertTrue(setup.visibility.entityHidden(target, 0), "An unselected ranged weapon cannot supply reach");
            setup.visibility.onSlotChange(0);
            assertFalse(setup.visibility.entityHidden(target, 0), "Mouse scrolling can precede this tick's pick");
        }
    }

    @Test
    void selectionKeepsTheWorldFromBeforeThisTicksLocalPredictions() throws Exception {
        try (var setup = new Setup()) {
            var world = setup.fixture.player.compensatedWorld;
            world.beginSelectionSnapshot();
            world.startPredicting();
            world.updateBlock(0, 64, 0, state("stone"));
            world.updateBlock(0, 65, 0, state("stone"));
            world.stopPredicting(1);
            assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0));
            assertFalse(
                    world.withSelectionSnapshot(() -> setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0)));
            world.endSelectionSnapshot();
            assertTrue(world.withSelectionSnapshot(() -> setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0)));
        }
    }

    @Test
    void abortDoesNotRequireVisibilityOfTheOldTarget() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            var check = setup.check(BreakVisibility.class);
            var abort = new ServerboundPlayerAction(PlayerAction.ABORT_DESTROY_BLOCK, TARGET, Direction.DOWN, 0);
            check.onDig(
                    new PacketReceiveEvent<>(
                            setup.fixture.user, ConnectionPhase.PLAY, ServerboundPackets.PLAYER_ACTION, abort),
                    setup.fixture.player,
                    abort);
            assertEquals(0, check.violations);
        }
    }

    @Test
    void shulkerVisibilityUsesTheOpenLidWithoutChangingItsAnimation() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            var world = player.compensatedWorld;
            player.pose = Pose.SWIMMING;
            player.z = 1.45;
            setup.block(0, 64, 2, "shulker_box[facing=north]");
            var data = new BlockEntityData(
                    "minecraft:shulker_box",
                    new Components(Map.of(
                            "animation_status", new JsonPrimitive("OPENED"),
                            "progress", new JsonPrimitive(1.0F))),
                    new NbtValue.Compound(Map.of()));
            world.applyPredictedBlockEntityData(TARGET, data);

            assertEquals(ClientVisibility.BlockVisibility.VISIBLE, setup.visibility.blockVisibility(TARGET, .1));
            assertEquals(
                    1.0F,
                    world.getClientBlockEntityData(TARGET)
                            .data()
                            .get("progress")
                            .getAsFloat());
            var movement = new ArrayList<SimpleCollisionBox>();
            ClientBlockShapes.movement(player, world.getBlockStateIdAt(TARGET), 0, 64, 2)
                    .downCast(movement);
            assertEquals(1.5, movement.getFirst().minZ, "Movement still models the real open lid");
        }
    }

    /**
     * ShulkerBoxBlock#getShape is ShulkerBoxBlockEntity#getBoundingBox at the lid's progress, which
     * ShulkerBoxBlockEntity#updateAnimation steps by 0.1F each client tick from the block event, and Minecraft#tick
     * picks before ClientLevel#tickBlockEntities. Eight opening ticks and one closing tick leave the side of the lid
     * above the stone and carpet in front of the box.
     */
    @Test
    void theSideOfAClosingShulkerLidAboveTheBlockInFrontIsSelectable() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            var world = player.compensatedWorld;
            var box = new BlockPos(-126, 72, 435);
            world.ensureValidationChunkLoaded(-8, 27);
            setup.block(-126, 72, 435, "shulker_box[facing=up]");
            setup.block(-126, 72, 436, "stone");
            setup.block(-126, 73, 436, "white_carpet");
            player.x = -125.50587410529556;
            player.y = 72;
            player.z = 437.30000001192093;
            var place = setup.check(PlaceVisibility.class);
            var breaking = setup.check(BreakVisibility.class);
            var sequence = setup.check(BadPacketsH.class);
            var top = new Vec3d(0.4860837459564209, 1.0, 0.5524590611457825);
            int blockId = DataTables.defaults().registry().blockIndex(state("shulker_box[facing=up]"));
            assertFalse(setup.route(
                            ServerboundPackets.USE_ITEM_ON,
                            new ServerboundUseItemOn(Hand.MAIN_HAND, box, Direction.UP, top, false, false, 1))
                    .isCancelled());

            float progress = 0;
            world.applyClientBlockEvent("minecraft:overworld", new ClientboundBlockEvent(box, 1, 1, blockId));
            for (int tick = 0; tick < 8; tick++) {
                world.onClientTickEnd();
                progress += 0.1F;
            }
            world.applyClientBlockEvent("minecraft:overworld", new ClientboundBlockEvent(box, 1, 0, blockId));
            world.onClientTickEnd();
            progress -= 0.1F;
            assertEquals(
                    progress,
                    world.getClientBlockEntityData(box).data().get("progress").getAsFloat());

            var side = new Vec3d(0.48814332485198975, 1.1587804555892944, 1.0);
            assertFalse(setup.route(
                            ServerboundPackets.USE_ITEM_ON,
                            new ServerboundUseItemOn(Hand.MAIN_HAND, box, Direction.SOUTH, side, false, false, 2))
                    .isCancelled());
            assertFalse(setup.route(
                            ServerboundPackets.USE_ITEM_ON,
                            new ServerboundUseItemOn(Hand.MAIN_HAND, box, Direction.UP, top, false, false, 3))
                    .isCancelled());
            assertFalse(setup.route(
                            ServerboundPackets.PLAYER_ACTION,
                            new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, box, Direction.SOUTH, 4))
                    .isCancelled());
            assertEquals(0, place.violations);
            assertEquals(0, breaking.violations);
            assertEquals(0, sequence.violations);
        }
    }

    @Test
    void aLocallyBrokenShulkerStillHasAClosedSelectionInTheSameTick() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            var world = player.compensatedWorld;
            setup.block(0, 64, 2, "shulker_box[facing=north]");
            world.beginSelectionSnapshot();
            world.startPredicting();
            world.updateBlock(TARGET, state("air"));
            world.stopPredicting(1);

            assertFalse(
                    world.withSelectionSnapshot(() -> setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0)));
            assertNull(world.getClientBlockEntityData(TARGET));
            assertEquals(state("air"), world.getBlockStateIdAt(TARGET));
        }
    }

    @Test
    void aLocallyBrokenOpenShulkerKeepsItsLidInTheSameTicksSelection() throws Exception {
        try (var setup = new Setup()) {
            var world = setup.fixture.player.compensatedWorld;
            setup.block(0, 64, 2, "shulker_box[facing=north]");
            world.applyPredictedBlockEntityData(
                    TARGET,
                    new BlockEntityData(
                            "minecraft:shulker_box",
                            new Components(Map.of(
                                    "animation_status", new JsonPrimitive("OPENED"),
                                    "progress", new JsonPrimitive(1.0F))),
                            new NbtValue.Compound(Map.of())));
            world.beginSelectionSnapshot();
            world.startPredicting();
            world.updateBlock(TARGET, state("air"));
            world.stopPredicting(1);

            var selected = world.withSelectionSnapshot(() -> world.getClientBlockEntityData(TARGET));
            assertEquals(1.0F, selected.data().get("progress").getAsFloat());
            assertNull(world.getClientBlockEntityData(TARGET));
            world.endSelectionSnapshot();
            assertNull(world.getClientBlockEntityData(TARGET));
        }
    }

    @Test
    void insideAndBoundaryOriginsStillDetectAnInterveningBlock() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            for (double z : new double[] {0, .5}) {
                setup.fixture.player.z = z;
                assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0), "eye z=" + z);
            }
            setup.fixture.player.z = .999;
            var eye = new Vec3(.5, 64 + setup.fixture.player.getEyeHeight(), .999);
            var end = eye.add(new Vec3(0, 64.5 - eye.y, 2 - eye.z).normalize().scale(4.5));
            var pick = setup.fixture
                    .player
                    .compensatedWorld
                    .geometry()
                    .clipOutline(eye, end, setup.fixture.player, state -> false);
            assertNotNull(pick);
            assertEquals(2, pick.pos().z(), "VoxelShape.clip's initial sample has left the near block");
            assertFalse(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0));
            setup.block(0, 64, -2, "stone");
            setup.fixture.player.z = 0;
            assertFalse(setup.visibility.blockFaceHidden(new BlockPos(0, 64, -2), Direction.SOUTH, 0));
        }
    }

    @Test
    void nativeOutlinePicksAreNeverRejectedAcrossComplexShapes() throws Exception {
        try (var setup = new Setup()) {
            int hits = 0;
            for (String block : new String[] {
                "stone",
                "oak_slab",
                "oak_stairs",
                "oak_fence",
                "glass_pane",
                "hopper",
                "cauldron",
                "lectern",
                "anvil",
                "oak_trapdoor",
                "end_portal_frame",
                "snow"
            }) {
                setup.block(0, 64, 2, block);
                boolean[] hidden = new boolean[Direction.values().length];
                for (Direction face : Direction.values())
                    hidden[face.ordinal()] = setup.visibility.blockFaceHidden(TARGET, face, 0);
                var player = setup.fixture.player;
                var eye = new Vec3(player.x, player.y + player.getEyeHeight(), player.z);
                for (int u = -16; u <= 16; u++)
                    for (int v = -16; v <= 8; v++) {
                        var delta = new Vec3(u / 32.0, v / 32.0, 1).normalize().scale(4.5);
                        var pick = player.compensatedWorld
                                .geometry()
                                .clipOutline(eye, eye.add(delta), player, state -> false);
                        if (pick != null
                                && pick.pos().x() == 0
                                && pick.pos().y() == 64
                                && pick.pos().z() == 2) {
                            hits++;
                            assertFalse(hidden[pick.face().ordinal()], block + " face=" + pick.face());
                        }
                    }
            }
            assertTrue(hits > 100, "Native oracle must actually select target shapes");
        }
    }

    @Test
    void initialSampleCanReportADifferentFaceFromGeometricEntry() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            player.x = -.001;
            player.y = 63;
            player.z = 2.5;
            var eye = new Vec3(player.x, player.y + player.getEyeHeight(), player.z);
            var end = eye.add(new Vec3(.5, -1, 0).normalize().scale(4.5));
            var pick = player.compensatedWorld.geometry().clipOutline(eye, end, player, state -> false);
            assertNotNull(pick);
            assertEquals(ac.cult.blocksim.engine.Direction.UP, pick.face());
            assertTrue(pick.inside());
            assertFalse(setup.visibility.blockFaceHidden(TARGET, Direction.UP, 0));
        }
    }

    @Test
    void anEyeInsideScaffoldingTakesTheInteractionShapesInsideFace() throws Exception {
        try (var setup = new Setup()) {
            for (int y = 64; y <= 66; y++) setup.block(4, y, 4, "scaffolding[distance=0,bottom=false]");
            var eyeBlock = new BlockPos(4, 65, 4);
            var player = setup.fixture.player;
            player.x = 4.5;
            player.y = 64;
            player.z = 4.5;
            // Issue #192: yaw -129.2, pitch 42.5 aims at the south face of this block's north-east pole, but the
            // full-block interaction shape's inside sample makes the client report the face opposite DOWN.
            double yaw = Math.toRadians(-129.2), pitch = Math.toRadians(42.5);
            var look = new Vec3(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
            var eye = new Vec3(player.x, player.y + player.getEyeHeight(), player.z);
            var pick =
                    player.compensatedWorld.geometry().clipOutline(eye, eye.add(look.scale(4.5)), player, s -> false);
            assertNotNull(pick);
            assertEquals(
                    List.of(4, 65, 4),
                    List.of(pick.pos().x(), pick.pos().y(), pick.pos().z()));
            assertEquals(ac.cult.blocksim.engine.Direction.UP, pick.face());
            assertFalse(setup.visibility.blockFaceHidden(eyeBlock, Direction.UP, 0));
            // Below the poles' reach, a downward ray leaves this block first: its own UP face stays impossible.
            player.y = 63.75;
            assertTrue(setup.visibility.blockFaceHidden(eyeBlock, Direction.UP, 0));
        }
    }

    @Test
    void aFaceNoViewFromInsideScaffoldingReportsStaysHidden() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            for (int y = 64; y <= 68; y++) setup.block(0, y, 0, "scaffolding");
            player.x = .5;
            player.y = 65.1 - player.getEyeHeight();
            player.z = .5;
            assertTrue(setup.visibility.blockFaceHidden(new BlockPos(0, 65, 0), Direction.UP, 0));
        }
    }

    @Test
    void everyFaceVanillaReportsFromInsideScaffoldingIsVisible() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            for (int y = 64; y <= 68; y++) setup.block(0, y, 0, "scaffolding");
            var scaffolding = new BlockPos(0, 65, 0);
            for (Vec3 eye : List.of(
                    new Vec3(.5, 65.5, .5),
                    new Vec3(.14, 65.5, .14),
                    new Vec3(.5, 65.86, .5),
                    new Vec3(.02, 65.62, .14))) {
                player.x = eye.x;
                player.y = eye.y - player.getEyeHeight();
                player.z = eye.z;
                Set<Direction> faces = EnumSet.noneOf(Direction.class);
                for (double pitch = -90; pitch <= 90; pitch += 1.5)
                    for (double yaw = -180; yaw < 180; yaw += 1.5) {
                        double cos = Math.cos(Math.toRadians(pitch));
                        var look = new Vec3(
                                -Math.sin(Math.toRadians(yaw)) * cos,
                                -Math.sin(Math.toRadians(pitch)),
                                Math.cos(Math.toRadians(yaw)) * cos);
                        var pick = pick(setup, eye, look);
                        if (pick != null && pick.pos().equals(new ac.cult.blocksim.engine.BlockPos(0, 65, 0)))
                            faces.add(Direction.valueOf(pick.face().name()));
                    }
                assertFalse(faces.isEmpty(), eye::toString);
                for (Direction face : faces)
                    assertFalse(setup.visibility.blockFaceHidden(scaffolding, face, 0), () -> eye + " " + face);
            }
        }
    }

    private static BlockHit pick(Setup setup, Vec3 eye, Vec3 look) {
        var player = setup.fixture.player;
        return player.compensatedWorld
                .geometry()
                .clipBlocks(
                        eye,
                        eye.add(look.scale(4.5)),
                        (state, pos) ->
                                NativeBlockCollisionHelper.getSelectionShape(player, state, pos.x(), pos.y(), pos.z()));
    }

    /** A recorded pit around (8973, 63, 58), shifted by (-8968, 0, -56), without its two obsidian blocks. */
    private static final String[] SEALED_PIT = {
        "4 62 1 brown_concrete_powder",
        "5 62 1 brown_concrete_powder",
        "6 62 1 coarse_dirt",
        "4 62 2 stone",
        "5 62 2 moss_block",
        "6 62 2 moss_block",
        "4 62 3 stone",
        "5 62 3 stone",
        "6 62 3 tuff",
        "4 63 1 oak_planks",
        "5 63 1 oak_planks",
        "4 63 2 stone",
        "6 63 2 oak_planks",
        "4 63 3 stone",
        "5 63 3 stone",
        "6 63 3 stone",
        "4 64 2 stone",
        "4 64 3 stone",
        "5 64 3 stone",
        "6 64 3 stone",
        "4 65 1 oak_planks",
        "5 65 1 oak_planks",
        "6 65 1 oak_planks",
        "4 65 2 stone",
        "6 65 2 oak_planks",
        "4 65 3 stone",
        "5 65 3 stone",
        "6 65 3 stone",
        "4 66 1 oak_planks",
        "4 66 2 stone",
        "5 66 2 oak_planks",
        "4 66 3 stone",
        "5 66 3 stone"
    };

    private static final BlockPos SEALED = new BlockPos(5, 63, 2);

    private static Setup sealedPit() throws Exception {
        var setup = new Setup();
        setup.block(0, 64, 2, "air");
        for (String row : SEALED_PIT) {
            String[] cell = row.split(" ");
            setup.block(Integer.parseInt(cell[0]), Integer.parseInt(cell[1]), Integer.parseInt(cell[2]), cell[3]);
        }
        var player = setup.fixture.player;
        player.x = 5.33506848904;
        player.y = 63;
        player.z = 2.30000001192093;
        return setup;
    }

    private static double digSealedSouthFace(Setup setup) {
        var breaking = setup.check(BreakVisibility.class);
        var dig = new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, SEALED, Direction.SOUTH, 162);
        breaking.onDig(
                new PacketReceiveEvent<>(setup.fixture.user, ConnectionPhase.PLAY, ServerboundPackets.PLAYER_ACTION, dig),
                setup.fixture.player,
                dig);
        return breaking.violations;
    }

    @Test
    void aCrawlerSealedInsideABlockDigsItFromTheCrawlingEye() throws Exception {
        try (var setup = sealedPit()) {
            var player = setup.fixture.player;
            setup.block(5, 64, 2, "obsidian");
            player.refreshPlayerPose();
            assertEquals(Pose.SWIMMING, player.pose);
            setup.block(5, 63, 2, "obsidian");
            player.refreshPlayerPose();
            assertEquals(0, digSealedSouthFace(setup));
            assertEquals(Pose.SWIMMING, player.pose, "Player#updatePlayerPose keeps the pose the swimming box cannot fit");
        }
    }

    @Test
    void aStanderSealedInsideABlockCannotDigItFromTheCrawlingEye() throws Exception {
        try (var setup = sealedPit()) {
            var player = setup.fixture.player;
            player.refreshPlayerPose();
            assertEquals(Pose.STANDING, player.pose);
            setup.block(5, 64, 2, "obsidian");
            setup.block(5, 63, 2, "obsidian");
            player.refreshPlayerPose();
            assertEquals(Pose.STANDING, player.pose);
            assertEquals(1, digSealedSouthFace(setup));
        }
    }

    /** A recorded dig, shifted by (-8936, 0, -6012): a sneaking stander inside obsidian under a cobweb. */
    @Test
    void aStanderInsideABlockKeepsStandingWhenItSneaks() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            player.x = 4.394485835717;
            player.y = 64.41712560508334;
            player.z = 3.348848973558;
            player.refreshPlayerPose();
            assertEquals(Pose.STANDING, player.pose);
            setup.block(4, 65, 3, "obsidian");
            setup.block(4, 66, 3, "cobweb");
            player.isSneaking = true;
            player.refreshPlayerPose();
            assertEquals(Pose.STANDING, player.pose, "Player#updatePlayerPose keeps the pose the swimming box cannot fit");
            assertTrue(player.boundingBox.maxY > 66, "the standing box reaches the cobweb the client was stuck in");
        }
    }

    /**
     * A recorded attack on a player suffocating in obsidian, its box's north face flush with the block's; mirrored, the
     * south face.
     */
    @Test
    void aTargetFlushWithTheFaceOfTheBlockItIsInsideStaysSelectable() throws Exception {
        for (boolean mirrored : new boolean[] {false, true})
            for (String front : new String[] {"chest[facing=west]", "obsidian"}) {
                try (var setup = new Setup()) {
                    var player = setup.fixture.player;
                    player.compensatedWorld.ensureValidationChunkLoaded(-31, -28);
                    player.x = -494.2453847931799;
                    player.y = 79.1212968405392;
                    player.z = mirrored ? -870 - -435.10505506408117 : -435.10505506408117;
                    player.isSneaking = true;
                    player.refreshPlayerPose();
                    assertEquals(Pose.CROUCHING, player.pose);
                    IntUnaryOperator z = cell -> mirrored ? -871 - cell : cell;
                    setup.block(-493, 78, z.applyAsInt(-436), front);
                    setup.block(-493, 77, z.applyAsInt(-436), "obsidian");
                    setup.block(-493, 79, z.applyAsInt(-436), "dark_oak_log");
                    setup.block(-494, 78, z.applyAsInt(-435), "dark_oak_planks");
                    setup.block(-493, 79, z.applyAsInt(-435), "oak_planks");
                    setup.block(-493, 78, z.applyAsInt(-435), "obsidian");
                    setup.block(-493, 77, z.applyAsInt(-435), "stone");
                    setup.block(-492, 78, z.applyAsInt(-435), "dark_oak_log");
                    setup.block(-492, 77, z.applyAsInt(-435), "dark_oak_log");
                    setup.block(-493, 78, z.applyAsInt(-434), "water");
                    setup.block(-493, 77, z.applyAsInt(-434), "dirt");
                    double targetZ = mirrored ? -870 - -434.69999998807907 : -434.69999998807907;
                    player.compensatedEntities.addEntity(
                            42, EntityTypeIds.PLAYER, new Vec3(-492.64504406217816, 77, targetZ), 0, 0, 0);
                    var box = player.compensatedEntities.getEntity(42).getPossibleCollisionBoxes();
                    assertEquals(-435, mirrored ? box.maxZ : box.minZ);
                    var check = setup.check(AttackPlayerVisibility.class);
                    boolean open = front.startsWith("chest");
                    String label = front + (mirrored ? " mirrored" : "");
                    assertEquals(!open, setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled(), label);
                    assertEquals(open ? 0 : 1, check.violations, label);
                }
            }
    }

    private static int state(String key) {
        var registry = DataTables.defaults().registry();
        int bracket = key.indexOf('[');
        int result = registry.block("minecraft:" + (bracket < 0 ? key : key.substring(0, bracket)))
                .defaultState();
        if (bracket >= 0)
            for (String property : key.substring(bracket + 1, key.length() - 1).split(",")) {
                String[] entry = property.split("=", 2);
                result = registry.with(result, entry[0], entry[1]);
            }
        return result;
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture = new RecordReceiveFixture(ProtocolVersion.MODEL);
        final ClientVisibility visibility = new ClientVisibility(fixture.player);

        Setup() throws Exception {
            var player = fixture.player;
            player.gamemode = GameMode.SURVIVAL;
            player.x = .5;
            player.y = 64;
            player.z = -1.5;
            player.registryState = new ClientComponentRegistries();
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.ensureValidationChunkLoaded(0, 0);
            world.ensureValidationChunkLoaded(0, -1);
            block(0, 64, 2, "stone");
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
        }

        // A client older than 1.21.2 sends no CLIENT_TICK_END, so the pose it acts from is any of the three.
        void withoutTickEnd() {
            ClientVersionFixtures.setClientVersion(fixture.player, ClientVersion.V_1_21);
        }

        <T extends Check> T check(Class<T> type) {
            var check = fixture.player.checkManager.getCheck(type);
            check.setEnabled(true);
            return check;
        }

        <T extends ServerboundPacket> PacketReceiveEvent<T> route(PacketType<T> type, T packet) {
            var event = new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, type, packet);
            fixture.player.checkManager.dispatchEarlyReceive(event);
            return event;
        }

        void wall(String block) {
            block(0, 64, 0, block);
            block(0, 65, 0, block);
        }

        void block(int x, int y, int z, String block) {
            fixture.player.compensatedWorld.applyBlockChangeRawDANGER(x, y, z, state(block));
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

    @Test
    void aTargetBehindTheFaceOfTheBlockItIsInsideStaysHidden() throws Exception {
        attackThePlayerInsideObsidian("chest[facing=west]", 1.0E-7, false);
        attackThePlayerInsideObsidian("chest[facing=west]", 0.01, false);
    }

    private static void attackThePlayerInsideObsidian(String front, double depth, boolean open) throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            player.compensatedWorld.ensureValidationChunkLoaded(-1, -2);
            player.x = -14.24538479317988;
            player.y = 79.1212968405392;
            player.z = -19.10505506408117;
            player.isSneaking = true;
            player.refreshPlayerPose();
            assertEquals(Pose.CROUCHING, player.pose);
            setup.block(-13, 78, -20, front);
            setup.block(-13, 77, -20, "obsidian");
            setup.block(-13, 79, -20, "dark_oak_log");
            setup.block(-14, 78, -19, "dark_oak_planks");
            setup.block(-13, 79, -19, "oak_planks");
            setup.block(-13, 78, -19, "obsidian");
            setup.block(-13, 77, -19, "stone");
            setup.block(-12, 78, -19, "dark_oak_log");
            setup.block(-12, 77, -19, "dark_oak_log");
            setup.block(-13, 78, -18, "water");
            setup.block(-13, 77, -18, "dirt");
            var target = new Vec3(-12.645044062178158, 77, -18.69999998807907 + depth);
            player.compensatedEntities.addEntity(42, EntityTypeIds.PLAYER, target, 0, 0, 0);
            assertEquals(depth == 0, -19 == player.compensatedEntities.getEntity(42).getPossibleCollisionBoxes().minZ);
            var check = setup.check(AttackPlayerVisibility.class);
            assertEquals(!open, setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled(), front);
            assertEquals(open ? 0 : 1, check.violations, front);
        }
    }
}
