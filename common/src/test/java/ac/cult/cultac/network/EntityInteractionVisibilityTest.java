package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.Components;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.visibility.InteractEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractPlayerVisibility;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundProjectilePower;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import ac.cult.cultac.utils.visibility.ClientVisibility;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import com.google.gson.JsonParser;
import io.netty.buffer.ByteBuf;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;

class EntityInteractionVisibilityTest {
    static Stream<ProtocolVersion> clients() {
        return Stream.of(ProtocolVersion.V1_21_11, ProtocolVersion.V26_3, ProtocolVersion.MODEL);
    }

    static Stream<Arguments> targets() {
        return clients()
                .flatMap(version -> Stream.of(
                                EntityTypeIds.PLAYER,
                                EntityTypeIds.COW,
                                EntityTypeIds.ARMOR_STAND,
                                EntityTypeIds.OAK_BOAT,
                                EntityTypes.defaults()
                                        .byKey("minecraft:minecart")
                                        .id())
                        .map(type -> Arguments.of(version, type)));
    }

    @ParameterizedTest
    @MethodSource("targets")
    void blockedRightClicksAreCancelledBeforeForwardingAndClearClicksPass(ProtocolVersion version, int type)
            throws Exception {
        try (var setup = new Setup(version)) {
            setup.entity(42, type, 1.5);
            var actions = version.atLeast(ProtocolVersion.V26_1)
                    ? List.of(InteractAction.INTERACT_AT)
                    : List.of(InteractAction.INTERACT, InteractAction.INTERACT_AT);
            for (String wall : new String[] {"stone", "glass"}) {
                setup.wall(wall);
                for (var action : actions) {
                    for (var hand : Hand.values()) {
                        double before = setup.owner(type).violations;
                        assertFalse(setup.fixture.channel.writeInbound(setup.encode(42, action, hand)));
                        assertNull(setup.fixture.channel.readInbound());
                        assertEquals(before + 1, setup.owner(type).violations);
                    }
                }
            }
            setup.tickEnd();
            setup.wall("air");
            double before = setup.check.violations + setup.players.violations;
            for (var action : actions) {
                for (var hand : Hand.values()) setup.fixture.forward(setup.encode(42, action, hand));
            }
            assertEquals(before, setup.check.violations + setup.players.violations);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void weaponReachAndHitboxMarginCannotExtendRightClickReach(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.entity(42, EntityTypeIds.COW, 2.5);
            var sword = ItemUtil.modelItems().stack("minecraft:iron_sword", 1);
            var components = new Components(
                    Map.of("minecraft:attack_range", JsonParser.parseString("{\"max_reach\":10,\"hitbox_margin\":2}")));
            setup.player.getInventory().inventory.setHeldItem(new SimItemStack(sword.definition(), 1, components));
            var visibility = new ClientVisibility(setup.player);
            assertFalse(visibility.entityHidden(setup.player.compensatedEntities.getEntity(42), 0));
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.player.compensatedEntities.getSelf().entityInteractionRange.replace(4.5, List.of());
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.player.compensatedEntities.getSelf().entityInteractionRange.replace(0, List.of());
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void primedTntRisesOutOfThePredictedBlockBeforeTheNextPick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            var world = setup.player.compensatedWorld;
            world.applyBlockChangeRawDANGER(0, 64, 0, state("tnt"));
            world.applyBlockChangeRawDANGER(1, 64, 0, state("stone"));
            setup.spawn(42, "minecraft:tnt", new Vec3d(.5, 64, .5), new Vec3d(.02, .2, 0));
            var tnt = setup.player.compensatedEntities.getEntity(42);
            double rise = tnt.deltaMovement.y - .04;
            // Before PrimedTnt#tick the entire .98-wide entity lies inside the predicted block.
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.clientTick();
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(64 + rise, tnt.clientPhysicalPosition.y, 1e-9);
            assertEquals(1 - .98F / 2, tnt.clientPhysicalPosition.x, 1e-9);
            // A second block covers the exposed top too.
            world.applyBlockChangeRawDANGER(0, 65, 0, state("stone"));
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @Test
    void aWindChargeOnAnUnmodelledClientIsOnlyWhereItsLatestClientTickLeftIt() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_9);
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.12, .5), new Vec3d(0, 0, 1.5));
            setup.sync(42, new Vec3d(.5, 65.12, .5));
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.clientTick();
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aProjectileStopsAtTheFirstBlockOnItsPath(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.player.compensatedWorld.applyBlockChangeRawDANGER(0, 64, 2, state("stone"));
            // The block spans z 2..3 on 42's path: 42 stops at z 3, out of range; 43 passes it and ends in range.
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 64.5, 6), new Vec3d(0, 0, -1.5));
            setup.spawn(43, "minecraft:wind_charge", new Vec3d(2.5, 64.5, 6), new Vec3d(0, 0, -1.5));
            for (int tick = 0; tick < 4; tick++) setup.clientTick();
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertFalse(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void displaysRidingTheOwnerLeaveItsChargeLandingOnTheOwner(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // A gliding player's own charge struck down onto them, with a text display riding the player and an item
            // display riding that. From the second strike each move enters the player's box grown by computeMargin, so
            // the charge rests 0.9 above the player's feet, around the 0.4 eye.
            fallingOntoGlidingOwner(setup, "minecraft:text_display", "minecraft:item_display");
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(108.8810791015625, setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.y, 1.0E-6);
            setup.place(4.6903686523438, 107.9810791015625, .453659057617);
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aPickablePassengerOfTheOwnerLeavesItsChargeOnItsFreePath(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            fallingOntoGlidingOwner(setup, "minecraft:cow");
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(104.578955093, setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.y, 1.0E-6);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aPickableRidingADisplayOnTheOwnerLeavesItsChargeOnItsFreePath(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            fallingOntoGlidingOwner(setup, "minecraft:text_display", "minecraft:cow");
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(104.578955093, setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.y, 1.0E-6);
        }
    }

    /** Spawns each passenger riding the one before it, the first riding the player. */
    private static void fallingOntoGlidingOwner(Setup setup, String... passengers) {
        var entities = setup.player.compensatedEntities;
        setup.player.pose = Pose.FALL_FLYING;
        setup.place(.6141510009766, 91.27040100097656, -.008255004883);
        int vehicle = setup.player.entityID;
        for (int i = 0; i < passengers.length; i++) {
            int id = 43 + i * 10;
            setup.spawn(id, passengers[i], new Vec3d(.6141510009766, 91.27040100097656, -.008255004883), new Vec3d(0, 0, 0));
            setup.ride(vehicle, id);
            assertNotNull(entities.getEntity(id).getRiding());
            vehicle = id;
        }
        setup.spawn(
                42,
                "minecraft:wind_charge",
                new Vec3d(.29150390625, 120.674072265625, .857421875),
                new Vec3d(0, 1.2009390534424824, 0),
                setup.player.entityID);
        setup.clientTick();
        setup.motion(42, new Vec3d(0, -1.1000427272172373, 0));
        setup.power(42, .1);
        setup.sync(42, new Vec3d(.29150390625, 125.57861328125, .857421875));
        // Each row: the position the tick sends.
        double[][] beforeSecondStrike = {
            {.3648376464844, 124.75331115722656, .75685119629},
            {.4259033203125, 123.64302062988281, .678787231445},
            {.4769744873047, 122.47653198242188, .61846923828},
            {.5197906494141, 121.25497436523438, .572067260742},
            {.5556640625, 119.97944641113281, .536544799805}
        };
        double[][] afterSecondStrike = {
            {.5855255126953, 118.65115356445312, .509521484375},
            {.6104583740234, 117.27113342285156, .489135742188},
            {.6313323974609, 115.84042358398438, .47393798828},
            {.64892578125, 114.36033630371094, .4630279541},
            {.6633911132812, 112.83277893066406, .455978393555},
            {.6749267578125, 111.25941467285156, .45230102539},
            {.6838684082031, 109.64164733886719, .451583862305},
            {.6903686523438, 107.9810791015625, .453659057617}
        };
        for (double[] at : beforeSecondStrike) {
            setup.place(at[0], at[1], at[2]);
            setup.clientTick();
        }
        setup.motion(42, new Vec3d(0, -1.4999694805591162, 0));
        setup.power(42, .1);
        setup.sync(42, new Vec3d(.29150390625, 120.1787109375, .857421875));
        for (double[] at : afterSecondStrike) {
            setup.place(at[0], at[1], at[2]);
            setup.clientTick();
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aFallingBlockLandsOnTheBlockBelowIt(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.player.compensatedWorld.applyBlockChangeRawDANGER(0, 63, 5, state("stone"));
            setup.spawn(42, "minecraft:falling_block", new Vec3d(.5, 66, 5.5), Vec3d.ZERO, 14845);
            for (int tick = 0; tick < 12; tick++) setup.clientTick();
            assertEquals(64, setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.y, 1.0E-9);
            setup.place(.5, 64, 2.2);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aFallingBlockInACobwebFallsAtTheCobwebsStuckSpeed(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // Stuck from its first move on, the block falls 0.002 a tick between the server's positions, so the eye of
            // the player in the same cobweb stays inside its box; dropped at full gravity it lands on the stone, behind
            // the cobweb's outline.
            stuckInCobweb(setup);
            setup.place(.388561503484, 62.064619825150615, .762475956988);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(
                    62.762752727413970 - 6 * .0020000000298023224,
                    setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.y,
                    1.0E-9);
        }
    }

    private static void stuckInCobweb(Setup setup) throws Exception {
        var world = setup.player.compensatedWorld;
        world.applyBlockChangeRawDANGER(0, 61, 0, state("stone"));
        world.applyBlockChangeRawDANGER(0, 62, 0, state("cobweb"));
        world.applyBlockChangeRawDANGER(0, 63, 0, state("cobweb"));
        setup.spawn(
                42,
                "minecraft:falling_block",
                new Vec3d(.6953687475166, 62.88453983678897, .66041931685),
                Vec3d.ZERO,
                14845);
        setup.sync(42, new Vec3d(.6953687475166, 62.84453983678897, .66041931685));
        for (int tick = 0; tick < 20; tick++) setup.clientTick();
        setup.sync(42, new Vec3d(.6953687475166, 62.80254764928897, .66041931685));
        for (int tick = 0; tick < 21; tick++) setup.clientTick();
        setup.sync(42, new Vec3d(.6953687475166, 62.76275272741397, .66041931685));
        for (int tick = 0; tick < 6; tick++) setup.clientTick();
    }

    @Test
    void aFallingBlockBouncesOffSlimeOnlyFrom26_3() throws Exception {
        // 26.3 restitutes client-side at 0.8 of slime's 1.0; earlier clients never bounce a client-side falling block.
        for (ClientVersion client : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)) {
            try (var setup = new Setup(ProtocolVersion.MODEL)) {
                JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", client);
                setup.player.compensatedWorld.applyBlockChangeRawDANGER(0, 63, 5, state("slime_block"));
                setup.spawn(42, "minecraft:falling_block", new Vec3d(.5, 66, 5.5), Vec3d.ZERO, 14845);
                for (int tick = 0; tick < 14; tick++) setup.clientTick();
                assertEquals(
                        client == ClientVersion.V_26_3 ? 64.7992958047657 : 64,
                        setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.y,
                        1.0E-9,
                        client.name());
            }
        }
    }

    @Test
    void aWindChargeTheClientAttacksFliesAlongItsLookFrom1_21_2To1_21_11() throws Exception {
        for (var client : List.of(
                ClientVersion.V_1_21, ClientVersion.V_1_21_2, ClientVersion.V_1_21_9, ClientVersion.V_1_21_11,
                ClientVersion.V_26_1)) {
            try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
                JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", client);
                setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.5, 1), Vec3d.ZERO);
                for (int tick = 0; tick < 5; tick++) setup.clientTick();
                setup.look(0, 0);
                setup.attack(42);
                setup.clientTick();
                var charge = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
                boolean deflects = deflectsLocally(client);
                assertEquals(deflects ? 2 : 1, charge.z, 1.0E-9, client.toString());
                assertEquals(65.5, charge.y, 1.0E-9);
                assertEquals(deflects, setup.route(42, InteractAction.INTERACT_AT).isCancelled(), client.toString());
            }
        }
    }

    private static boolean deflectsLocally(ClientVersion client) {
        return client.isNewerThanOrEquals(ClientVersion.V_1_21_2) && client.isOlderThan(ClientVersion.V_26_1);
    }

    @Test
    void aSpectatorsAttackLeavesAWindChargeOnItsPath() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.5, 1), Vec3d.ZERO);
            setup.player.gamemode = GameMode.SPECTATOR;
            setup.look(0, 0);
            setup.attack(42);
            setup.clientTick();
            assertEquals(1, setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.z, 1.0E-9);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void anInteractionRidingAnAreaEffectCloudOutsideTheOwnTreeIsNeverHidden(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.entity(
                    41,
                    EntityTypes.defaults().byKey("minecraft:area_effect_cloud").id(),
                    1.5);
            setup.entity(
                    42, EntityTypes.defaults().byKey("minecraft:interaction").id(), 1.5);
            setup.wall("stone");
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.player.compensatedEntities.vehicles.applyVehiclePassengers(41, new int[] {42});
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @Test
    void bedrockSizesAPhantomAsBefore() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            setup.player.movementPlatform = MovementPlatform.BEDROCK;
            setup.spawn(43, "minecraft:phantom", new Vec3d(.5, 65, 3), Vec3d.ZERO);
            var phantom = setup.player.compensatedEntities.getEntity(43);
            // Without size data, size 4; 0.9 + 0.2 * size wide and the type's 0.5 tall.
            assertEquals(0.9F + 4 * 0.2F, BoundingBoxSize.getWidth(setup.player, phantom));
            assertEquals(0.5F, BoundingBoxSize.getHeight(setup.player, phantom));
            setup.size(43, WatchableIndexUtil.PHANTOM_SIZE, 0);
            assertEquals(0.9F + 0.2F, BoundingBoxSize.getWidth(setup.player, phantom));
            assertEquals(0.5F, BoundingBoxSize.getHeight(setup.player, phantom));
        }
    }

    @Test
    void aSlimeOfNegativeSizeSpansBelowItsPosition() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            // Size -4 is 2.08 by 2.08 below the position, 2.13 from the eye; above it, the box would be 3.32 away.
            setup.spawn(42, "minecraft:slime", new Vec3d(.5, 68.22, 1.6), Vec3d.ZERO);
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.size(42, 18, -4);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @Test
    void bundledSyncsOn263AndBedrockStartTheInterpolationAtThePreviousPosition() throws Exception {
        for (var platform : MovementPlatform.values()) {
            for (var host : List.of(ProtocolVersion.V1_21_11, ProtocolVersion.V26_3, ProtocolVersion.MODEL)) {
                var client = host == ProtocolVersion.V1_21_11 ? ClientVersion.V_1_21_11 : ClientVersion.V_26_3;
                try (var setup = new Setup(host)) {
                    JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", client);
                    setup.player.movementPlatform = platform;
                    var fireball = afterBundledSync(setup, EntityTypeIds.FIREBALL);
                    double top = fireball.newPacketLocation.getPossibleLocationCombined(new SimpleCollisionBox()).maxY;
                    boolean placed = platform == MovementPlatform.JAVA && client == ClientVersion.V_1_21_11;
                    assertEquals(!placed, top > SYNC_FROM.y, platform + " " + client + " on " + host);
                }
            }
        }
    }

    // The sync moves a fireball 19.3 from the eye to a box 2.83 from it.
    private static final Vec3 SYNC_FROM = new Vec3(.5 + 8.0858, 64 + 9.5144, -1.5 + 15.5905);
    private static final Vec3 SYNC_TO = new Vec3(.5 + .9772, 64 + 1.7351, -1.5 + 3.2842);

    private static PacketEntity afterBundledSync(Setup setup, int type) {
        setup.player.compensatedEntities.addEntity(42, type, SYNC_FROM, 0, 0, 0);
        var entity = setup.player.compensatedEntities.getEntity(42);
        entity.onBundleTransaction(false, true, SYNC_TO.x, SYNC_TO.y, SYNC_TO.z, setup.player);
        return entity;
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture;
        final CultPlayer player;
        final ProtocolVersion version;
        final InteractEntityVisibility check;
        final InteractPlayerVisibility players;

        Setup(ProtocolVersion version) throws Exception {
            this.version = version;
            fixture = version == ProtocolVersion.MODEL
                    ? new RecordReceiveFixture(version, false)
                    : RecordReceiveFixture.olderHost(version, false);
            services.useNetwork(fixture.manager);
            CultAPI.INSTANCE.getPlayerDataManager().addUser(fixture.user);
            player = fixture.user.getCultPlayer();
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            check = player.checkManager.getCheck(InteractEntityVisibility.class);
            check.setEnabled(true);
            players = player.checkManager.getCheck(InteractPlayerVisibility.class);
            players.setEnabled(true);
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
            fixture.registrar.register(routes -> new CheckManagerListener()
                    .registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW));
        }

        /** The check a right-click on an entity of {@code type} belongs to. */
        Check owner(int type) {
            return type == EntityTypeIds.PLAYER ? players : check;
        }

        void entity(int id, int type, double z) {
            player.compensatedEntities.addEntity(id, type, new Vec3(.5, 64, z), 0, 0, 0);
        }

        void spawn(int id, String type, Vec3d position, Vec3d velocity) {
            spawn(id, type, position, velocity, 0);
        }

        void spawn(int id, String type, Vec3d position, Vec3d velocity, int data) {
            if (fixture.user.getPlayer() == null) fixture.user.bind(Mockito.mock(PlatformPlayer.class));
            var packet = new ClientboundAddEntity(id, type, position, 0, 0, data, new UUID(0, id), velocity);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, packet, false);
            player.packetEntityReplication.onAddEntity(event, player, packet);
            acknowledge(event);
        }

        void ride(int vehicle, int rider) {
            var packet = new ClientboundSetPassengers(vehicle, List.of(rider));
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
            player.packetEntityReplication.onSetPassengers(event, player, packet);
            acknowledge(event);
        }

        void motion(int id, Vec3d velocity) {
            var packet = new ClientboundEntityMotion(id, velocity);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, packet, false);
            player.packetEntityReplication.onSetEntityMotion(event, player, packet);
            acknowledge(event);
        }

        void power(int id, double accelerationPower) {
            acknowledge(sendPower(id, accelerationPower));
        }

        PacketSendEvent<ClientboundProjectilePower> sendPower(int id, double accelerationPower) {
            var packet = new ClientboundProjectilePower(id, accelerationPower);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PROJECTILE_POWER, packet, false);
            player.packetEntityReplication.onProjectilePower(event, player, packet);
            return event;
        }

        void sync(int id, Vec3d position) {
            var packet = new ClientboundEntityPositionSync(id, new PositionPath.Linear(position), 0, 0, false);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            player.packetEntityReplication.onEntityPositionSync(event, player, packet);
            acknowledge(event);
        }

        void look(float yaw, float pitch) {
            player.xRot = yaw;
            player.yRot = pitch;
        }

        PacketReceiveEvent<ServerboundInteract> attack(int id) {
            var event = route(id, InteractAction.ATTACK);
            new PacketPlayerAttack().onInteract(event, player, event.getPacket());
            return event;
        }

        void place(double x, double y, double z) {
            player.x = x;
            player.y = y;
            player.z = z;
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, x, y, z);
        }

        void size(int id, int index, int size) {
            player.compensatedEntities.updateEntityMetadata(
                    id, List.of(new EntityMetadata.Entry(index, size, ByteBuffer.allocate(0))));
        }

        private void acknowledge(PacketSendEvent<?> event) {
            event.tasksAfter().forEach(Runnable::run);
            for (var write : event.writesAfter()) {
                if (write.packet() instanceof ClientboundPing ping)
                    assertTrue(player.addTransactionResponse(ping.id()));
            }
        }

        void clientTick() {
            player.packetEntityReplication.onPlayerTickEnd(null);
            tickEnd();
        }

        void wall(String name) {
            player.compensatedWorld.applyBlockChangeRawDANGER(0, 64, 0, state(name));
            player.compensatedWorld.applyBlockChangeRawDANGER(0, 65, 0, state(name));
        }

        PacketReceiveEvent<ServerboundInteract> route(int id, InteractAction action) {
            var packet = new ServerboundInteract(
                    id,
                    action,
                    Hand.MAIN_HAND,
                    action == InteractAction.INTERACT_AT ? Optional.of(new Vec3d(0, .5, -.3)) : Optional.empty(),
                    false);
            var event =
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
            player.checkManager.dispatchEarlyReceive(event);
            return event;
        }

        ByteBuf encode(int id, InteractAction action, Hand hand) {
            var frame = fixture.id(ServerboundPackets.INTERACT, "interact");
            Wire.writeVarInt(frame, id);
            if (version.atLeast(ProtocolVersion.V26_1)) {
                Wire.writeVarInt(frame, hand.ordinal());
                Wire.writeLpVec3(frame, new Vec3d(0, .5, -.3));
            } else {
                Wire.writeVarInt(frame, action.ordinal());
                if (action == InteractAction.INTERACT_AT)
                    frame.writeFloat(0).writeFloat(.5F).writeFloat(-.3F);
                Wire.writeVarInt(frame, hand.ordinal());
            }
            return frame.writeBoolean(false);
        }

        void tickEnd() {
            player.checkManager.getListener(ClientVisibilityProcessor.class).onPlayerTickEnd(null);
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
