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
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractPlayerVisibility;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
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
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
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
    void aPredictedWallRemovalDoesNotExposeTheEntityUntilTheNextPick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.entity(42, EntityTypeIds.COW, 1.5);
            setup.wall("stone");
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            var world = setup.player.compensatedWorld;
            world.startPredicting();
            world.updateBlock(0, 64, 0, 0);
            world.updateBlock(0, 65, 0, 0);
            world.stopPredicting(1);
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.tickEnd();
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void theFirstRightClickCapturesSelectionBeforeLaterLocalPredictions(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.entity(42, EntityTypeIds.COW, 1.5);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            var world = setup.player.compensatedWorld;
            world.startPredicting();
            world.updateBlock(0, 64, 0, state("stone"));
            world.updateBlock(0, 65, 0, state("stone"));
            world.stopPredicting(1);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.tickEnd();
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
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
    void aWindChargeIsInRangeByItsBoxBelowItsPosition(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // The charge's position is 3.048 above the eye, its box 2.898.
            setup.player.compensatedEntities.addEntity(
                    42, EntityTypeIds.WIND_CHARGE, new Vec3(.5594, 68.6679, -1.5126), 0, 0, 0);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.player.compensatedEntities.addEntity(
                    43, EntityTypeIds.WIND_CHARGE, new Vec3(.5594, 68.6679 + .1511, -1.5126), 0, 0, 0);
            assertTrue(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aWindChargeMovesAlongItsSpawnVelocityEachClientTick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // The charge is 9.19 from the eye at its server position, 2.43 after four client ticks.
            setup.spawn(
                    42,
                    "minecraft:wind_charge",
                    new Vec3d(1.8798, 65.5354, 7.768),
                    new Vec3d(-.10510895, -.0076909, -1.70396142));
            for (int tick = 0; tick < 4; tick++) {
                assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
                setup.clientTick();
            }
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aFreshWindChargeMayStillBeWhereItStoodOneClientTickEarlier(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // The charge's box is 1.84 from the eye at its spawn, 3.36 after one client tick and 4.86 after two.
            // ServerEntity#sendChanges sends its first position with the spawn.
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.12, .5), new Vec3d(0, 0, 1.5));
            setup.sync(42, new Vec3d(.5, 65.12, .5));
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.clientTick();
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.clientTick();
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            // The first position may also arrive after the charge's first client tick.
            setup.spawn(43, "minecraft:wind_charge", new Vec3d(.5, 65.12, -1), new Vec3d(0, 0, 1.5));
            setup.clientTick();
            setup.sync(43, new Vec3d(.5, 65.12, .5));
            setup.clientTick();
            assertFalse(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
            setup.clientTick();
            assertTrue(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
            // A motion equal to the charge's own leaves it as it was.
            setup.spawn(44, "minecraft:wind_charge", new Vec3d(.5, 65.12, -1), new Vec3d(0, 0, 1.5));
            setup.clientTick();
            setup.motion(44, new Vec3d(0, 0, 1.5));
            setup.clientTick();
            assertFalse(setup.route(44, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aWindChargeTheServerMovedIsOnlyWhereItsLatestClientTickLeftIt(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.12, -1), new Vec3d(0, 0, 1.5));
            setup.clientTick();
            setup.motion(42, new Vec3d(0, 0, 1.6));
            setup.clientTick();
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.spawn(43, "minecraft:wind_charge", new Vec3d(.5, 65.12, -2.5), new Vec3d(0, 0, 1.5));
            setup.sync(43, new Vec3d(.5, 65.12, -2.5));
            setup.clientTick();
            setup.sync(43, new Vec3d(.5, 65.12, .5));
            setup.clientTick();
            assertTrue(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
            setup.spawn(44, "minecraft:wind_charge", new Vec3d(.5, 65.12, .5), new Vec3d(0, 0, 1.5));
            setup.clientTick();
            setup.motion(44, new Vec3d(0, 0, 1.6));
            assertTrue(setup.route(44, InteractAction.INTERACT_AT).isCancelled());
            setup.spawn(45, "minecraft:wind_charge", new Vec3d(.5, 65.12, -1), new Vec3d(0, 0, 1.5));
            setup.motion(45, new Vec3d(0, 0, 1.6));
            setup.clientTick();
            setup.clientTick();
            assertTrue(setup.route(45, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @Test
    void aFreshWindChargeOnA26Point1Or26Point2ClientMayStillBeOneClientTickBehind() throws Exception {
        for (ClientVersion client : List.of(ClientVersion.V_26_1, ClientVersion.V_26_2)) {
            try (var setup = new Setup(ProtocolVersion.MODEL)) {
                JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", client);
                setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.12, .5), new Vec3d(0, 0, 1.5));
                setup.sync(42, new Vec3d(.5, 65.12, .5));
                setup.clientTick();
                assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled(), client.toString());
                setup.clientTick();
                assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled(), client.toString());
            }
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
    void aFireballIsOnlyWhereItsLatestClientTickLeftIt(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.spawn(42, "minecraft:fireball", new Vec3d(.5, 64.5, .5), new Vec3d(0, 0, 1.5));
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
    void aWindChargeThatLeftItsOwnerStopsWhereItsMoveEntersTheOwner(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // A falling player's own throw, 4023 and 6028 nearer the origin. The sync after the second tick snaps the
            // charge back onto the owner's path once it has left the owner; the next three moves end in the owner's
            // box grown by computeMargin, 1.15 along the 3-block delta.
            setup.place(.769029067589, 73.47945019551581, .639208005881);
            setup.spawn(
                    42,
                    "minecraft:wind_charge",
                    new Vec3d(.536538433285, 74.30861356578568, .226783865373),
                    new Vec3d(.8442898126106329, -1.6825978148080327, .8412378685222488),
                    setup.player.entityID);
            setup.place(1.0264314333185, 73.00022534780268, 1.029074800606);
            setup.clientTick();
            setup.place(1.306210589451, 72.47256061408373, 1.398628477895);
            setup.clientTick();
            setup.sync(42, new Vec3d(1.380783054266, 72.62601698825542, 1.068009889761));
            setup.place(1.6063442042137, 71.89872304976458, 1.75066325222);
            setup.clientTick();
            setup.place(1.925253273235, 71.28062517432653, 2.08747581659);
            setup.clientTick();
            setup.place(2.265739552059, 70.62237925303279, 2.403236524121);
            setup.clientTick();
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(70.85543526, setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.y, 1.0E-6);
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

    @Test
    void aDisplayRidingTheOwnerBefore1_21_11LeavesItsChargeOnItsFreePath() throws Exception {
        double[] y = new double[2];
        String[] passengers = {"minecraft:text_display", "minecraft:cow"};
        for (int i = 0; i < passengers.length; i++) {
            try (var setup = new Setup(ProtocolVersion.MODEL)) {
                JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_9);
                fallingOntoGlidingOwner(setup, passengers[i]);
                y[i] = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.y;
            }
        }
        assertEquals(y[1], y[0], 1.0E-9);
        assertTrue(y[0] < 108.8810791015625 - 0.5);
    }

    /** Spawns each passenger riding the one before it, the first riding the player. */
    private static void fallingOntoGlidingOwner(Setup setup, String... passengers) {
        var entities = setup.player.compensatedEntities;
        setup.player.pose = Pose.FALL_FLYING;
        setup.place(.6141510009766, 91.27040100097656, -.008255004883);
        PacketEntity vehicle = entities.getSelf();
        for (int i = 0; i < passengers.length; i++) {
            int id = 43 + i * 10;
            setup.spawn(id, passengers[i], new Vec3d(.6141510009766, 91.27040100097656, -.008255004883), new Vec3d(0, 0, 0));
            Runnable followed = entities.displays.follow(id);
            if (followed != null) followed.run();
            entities.getEntity(id).mount(vehicle);
            vehicle = entities.getEntity(id);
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
    void aLaunchedFallingBlockFallsAlongItsDeltaMovementEachClientTick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // A block thrown up by the server, 3016 and 6000 nearer the origin. Three client ticks of gravity and drag
            // carry it from 3.43 to 2.47 horizontally from the eye, inside the 3-block interaction range.
            setup.spawn(
                    42,
                    "minecraft:falling_block",
                    new Vec3d(3, 61, 10),
                    new Vec3d(.29439052676554955, .48940975401330644, .08331807361289134),
                    14845);
            setup.sync(42, new Vec3d(3.2943832764895, 61.44939502826654, 10.083329802203));
            setup.motion(42, new Vec3d(.288469755234084, .4403955319538546, .08167002380516397));
            for (int tick = 0; tick < 3; tick++) setup.clientTick();
            setup.place(7.1006406708807, 62, 9.399957336587);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            var block = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
            assertEquals(4.142599761066, block.x, 1.0E-6);
            assertEquals(62.507518072266, block.y, 1.0E-6);
            assertEquals(10.323472344810, block.z, 1.0E-6);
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
            // A block spawned in a two-high cobweb, 3992 and 13020 nearer the origin. Stuck from its first move on, it
            // falls 0.002 a tick between the server's positions, so the eye of the player in the same cobweb stays
            // inside its box; dropped at full gravity it lands on the stone, behind the cobweb's outline.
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
    void aFallingBlockThatHitsAWallLosesThatAxisOfItsDeltaMovementExceptOn26_2() throws Exception {
        // Stopped by the wall on the second tick, the block rises past the wall's top on the fourth. 1.21.11's
        // Entity#move and 26.3's restituteMovementAfterCollisions zero the collided axis; 26.2 keeps it and moves on.
        for (ClientVersion client : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)) {
            try (var setup = new Setup(ProtocolVersion.MODEL)) {
                JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", client);
                setup.player.compensatedWorld.applyBlockChangeRawDANGER(2, 64, 0, state("stone"));
                setup.spawn(42, "minecraft:falling_block", new Vec3d(.5, 63.6, .5), new Vec3d(.6, .5, 0), 14845);
                for (int tick = 0; tick < 4; tick++) setup.clientTick();
                var block = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
                assertEquals(
                        client == ClientVersion.V_26_2 ? 2.074715223435975 : 1.5099999904632568,
                        block.x,
                        1.0E-9,
                        client.name());
                assertEquals(65.1487163682283, block.y, 1.0E-9, client.name());
            }
        }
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

    @ParameterizedTest
    @MethodSource("clients")
    void aFireballAcceleratesByATenthAndKeepsNinetyFivePercentEachClientTick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // Launched at 1 block per tick, a fireball covers 3.261 in three client ticks: 42 is in range from 3.2
            // on, 43 up to 3.35.
            setup.spawn(42, "minecraft:fireball", new Vec3d(.5, 65.12, 5.2), new Vec3d(0, 0, -1));
            setup.spawn(43, "minecraft:fireball", new Vec3d(.5, 65.12, -1.35), new Vec3d(0, 0, 1));
            for (int tick = 0; tick < 3; tick++) {
                assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
                setup.clientTick();
            }
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertFalse(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aFireballInWaterKeepsEightyPercentEachClientTick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            for (int z = 0; z < 6; z++)
                setup.player.compensatedWorld.applyBlockChangeRawDANGER(0, 65, z, state("water"));
            setup.spawn(42, "minecraft:fireball", new Vec3d(.5, 65.12, 5.2), new Vec3d(0, 0, -1));
            var fireball = setup.player.compensatedEntities.getEntity(42);
            // wasTouchingWater starts false, so the first tick keeps 95%; then 80%: 2.774 in three ticks, 3.504 in
            // four, against 3.261 in three out of water.
            for (int tick = 0; tick < 4; tick++) {
                assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
                setup.clientTick();
                if (tick == 1) assertEquals(3.239, fireball.clientPhysicalPosition.z, 1.0E-6);
            }
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void setEntityMotionSetsTheVelocityAProjectileTicksAlong(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.12, 5), Vec3d.ZERO);
            setup.motion(42, new Vec3d(0, 0, -1.5));
            for (int tick = 0; tick < 3; tick++) {
                assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
                setup.clientTick();
            }
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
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

    @Test
    void aWindChargeTheClientAttacksInItsFirstFiveTicksKeepsItsCourseOn1_21_11() throws Exception {
        for (int age = 0; age <= 5; age++) {
            try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
                JavaTickFixture.setField(
                        CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
                setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.5, 1), new Vec3d(0, .1, 0));
                for (int tick = 0; tick < age; tick++) setup.clientTick();
                setup.look(0, 0);
                setup.attack(42);
                setup.clientTick();
                var charge = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
                assertEquals(age < 5 ? 1 : 2, charge.z, 1.0E-9, "age " + age);
            }
        }
    }

    @Test
    void aSecondHitOnAWindChargeInItsFirstFiveTicksIsJudgedOnItsCourse() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
            var check = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
            check.setEnabled(true);
            // Rising 1 a tick beside the player: a deflection along the look (+z) would carry it 3 away by the
            // second hit, past the reach of its grown box.
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 64.5, 1.5), new Vec3d(0, 1, 0));
            setup.look(0, 0);
            setup.attack(42);
            assertEquals(0, check.violations);
            for (int tick = 0; tick < 3; tick++) setup.clientTick();
            setup.look(0, -39);
            setup.attack(42);
            assertEquals(0, check.violations);
            var charge = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
            assertEquals(1.5, charge.z, 1.0E-9);
            assertEquals(67.5, charge.y, 1.0E-9);
        }
    }

    @Test
    void aSecondHitOnAFreshWindChargeBeyondItsCourseStillFlags() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
            var check = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
            check.setEnabled(true);
            // Flying away along +z at 1.5 a tick: the first hit leaves it on that course, 6 ahead by the second.
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.5, 1.5), new Vec3d(0, 0, 1.5));
            setup.look(0, 0);
            setup.attack(42);
            assertEquals(0, check.violations);
            for (int tick = 0; tick < 3; tick++) setup.clientTick();
            setup.attack(42);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void anAttackedFireballTicksOnAlongTheAttackersLook(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            var check = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
            check.setEnabled(true);
            boolean deflects = deflectsLocally(setup.player.getClientVersion());
            // The player looks along +z. Undeflected, 42 runs on along +x to 3.49 beyond the eye's reach of its
            // grown box; deflected by the first hit, it moves 1.045 then 1.088 along +z and stays within reach.
            setup.spawn(42, "minecraft:fireball", new Vec3d(1.5, 65.5, -1.5), new Vec3d(2, 0, 0));
            setup.attack(42);
            assertEquals(0, check.violations);
            setup.clientTick();
            setup.clientTick();
            setup.attack(42);
            assertEquals(deflects ? 0 : 1, check.violations);
            var fireball = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
            if (deflects) {
                assertEquals(1.5, fireball.x, 1.0E-6);
                assertEquals(.63275, fireball.z, 1.0E-6);
            } else {
                assertEquals(-1.5, fireball.z, 1.0E-6);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aFireballTheClientNeverHitKeepsItsCourse(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            var check = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
            check.setEnabled(true);
            setup.spawn(42, "minecraft:fireball", new Vec3d(1.5, 65.5, -1.5), new Vec3d(2, 0, 0));
            setup.clientTick();
            setup.clientTick();
            setup.attack(42);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aHitBeyondReachDeflectsAFireballOnlyFromWhereItIs(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            var check = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
            check.setEnabled(true);
            // 6 blocks ahead on the look: the deflection carries it further away.
            setup.spawn(42, "minecraft:fireball", new Vec3d(.5, 65.5, 4.5), new Vec3d(0, 0, -.1));
            setup.attack(42);
            assertEquals(1, check.violations);
            setup.clientTick();
            setup.attack(42);
            assertEquals(2, check.violations);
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

    @Test
    void anAttackOnAWindChargeOutOfRangeStillFlagsWhereverItsDeflectionTakesIt() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
            var attacks = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
            attacks.setEnabled(true);
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.5, 6), Vec3d.ZERO);
            for (int tick = 0; tick < 5; tick++) setup.clientTick();
            // Facing away, so the deflection brings the charge back toward the player.
            setup.look(180, 0);
            assertTrue(setup.attack(42).isCancelled());
            assertTrue(attacks.violations > 0);
            for (int tick = 0; tick < 5; tick++) setup.clientTick();
            assertEquals(1, setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition.z, 1.0E-6);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aDeflectedWindChargeAcceleratesByItsProjectilePowerEachClientTick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // Another player's wind charge, 990 and 8985 nearer the origin, struck twice on its way up. Each strike
            // bundles its motion with a projectile power of 0.1: five accelerating client ticks after the second carry
            // it 2.07 from the eye, inside the 3-block interaction range; at constant speed it would be 3.55 away.
            setup.place(10.9036712646484, 86.96427917480469, -1.644973754883);
            setup.spawn(
                    42,
                    "minecraft:wind_charge",
                    new Vec3d(1.18798828125, 81.6201171875, 7.623779296875),
                    new Vec3d(.05737654886162469, 1.4999694805591162, -.02673503021424639),
                    7175);
            setup.sync(42, new Vec3d(1.245361328125, 83.1201171875, 7.59716796875));
            for (int tick = 0; tick < 8; tick++) setup.clientTick();
            setup.motion(42, new Vec3d(.7078068729780871, -.40755661356283956, -.7368003418177379));
            setup.power(42, .1);
            setup.sync(42, new Vec3d(2.355224609375, 93.21240234375, 6.6728515625));
            for (int tick = 0; tick < 2; tick++) setup.clientTick();
            setup.motion(42, new Vec3d(.8365378746261369, -.4816578160288103, -.870719648416041));
            setup.power(42, .1);
            setup.sync(42, new Vec3d(3.9638671875, 92.2861328125, 4.998291015625));
            for (int tick = 0; tick < 4; tick++) setup.clientTick();
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.clientTick();
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            var charge = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
            assertEquals(9.111808969660002, charge.x, 1.0E-9);
            assertEquals(89.3220752712359, charge.y, 1.0E-9);
            assertEquals(-.3600008138177153, charge.z, 1.0E-9);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aProjectilePowerTheClientHasNotAnsweredLeavesTheChargeAtItsSpeed(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.place(10.9036712646484, 86.96427917480469, -1.644973754883);
            setup.spawn(
                    42,
                    "minecraft:wind_charge",
                    new Vec3d(3.9638671875, 92.2861328125, 4.998291015625),
                    new Vec3d(.8365378746261369, -.4816578160288103, -.870719648416041),
                    7175);
            setup.sendPower(42, .1).tasksAfter().forEach(Runnable::run);
            for (int tick = 0; tick < 5; tick++) setup.clientTick();
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            var charge = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
            assertEquals(8.146556560630684, charge.x, 1.0E-9);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aShulkerBulletMovesAlongItsDeltaMovementEachClientTick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // A shulker's bullet, 70 and -92 nearer the origin. Two client ticks after its last server position, 3.88
            // from the eye, it is 2.98 away, inside the 3-block interaction range.
            setup.spawn(
                    42,
                    "minecraft:shulker_bullet",
                    new Vec3d(6.84148167780026, 66.37319998528957, 2.93993505667456),
                    Vec3d.ZERO);
            setup.sync(42, new Vec3d(6.37244946544493, 66.24321946089833, 2.825419350101));
            setup.motion(42, new Vec3d(-.4690227675028994, -.1299517792834035, -.11450894219617902));
            for (int tick = 0; tick < 3; tick++) setup.clientTick();
            setup.sync(42, new Vec3d(4.96533203125, 65.853271484375, 2.48193359375));
            for (int tick = 0; tick < 3; tick++) setup.clientTick();
            setup.sync(42, new Vec3d(3.558349609375, 65.46337890625, 2.138427734375));
            setup.place(.08387304225465, 64, -.03149350039108);
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            for (int tick = 0; tick < 2; tick++) setup.clientTick();
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            var bullet = setup.player.compensatedEntities.getEntity(42).clientPhysicalPosition;
            assertEquals(3.558349609375 - 2 * .4690227675028994, bullet.x, 1.0E-9);
            assertEquals(65.46337890625 - 2 * .1299517792834035, bullet.y, 1.0E-9);
            assertEquals(2.138427734375 - 2 * .11450894219617902, bullet.z, 1.0E-9);
        }
    }

    @Test
    void clientsBefore1_21_11And26_1ClientsKeepAShulkerBulletAtItsServerPosition() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            setup.spawn(42, "minecraft:shulker_bullet", new Vec3d(.5, 65.5, 1), new Vec3d(0, 0, .5));
            var bullet = setup.player.compensatedEntities.getEntity(42);
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_5);
            for (int tick = 0; tick < 2; tick++) setup.clientTick();
            assertEquals(1, bullet.clientPhysicalPosition.z, 1.0E-9);
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
            for (int tick = 0; tick < 2; tick++) setup.clientTick();
            assertEquals(2, bullet.clientPhysicalPosition.z, 1.0E-9);
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_26_1);
            for (int tick = 0; tick < 2; tick++) setup.clientTick();
            assertEquals(2, bullet.clientPhysicalPosition.z, 1.0E-9);
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_26_2);
            for (int tick = 0; tick < 2; tick++) setup.clientTick();
            assertEquals(3, bullet.clientPhysicalPosition.z, 1.0E-9);
        }
    }

    @Test
    void clientsBefore1_21_2KeepAProjectileAtItsServerPosition() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.12, 4.5), new Vec3d(0, 0, -1.5));
            var charge = setup.player.compensatedEntities.getEntity(42);
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21);
            for (int tick = 0; tick < 4; tick++) setup.clientTick();
            assertEquals(4.5, charge.clientPhysicalPosition.z, 1.0E-9);
            JavaTickFixture.setField(CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_2);
            for (int tick = 0; tick < 4; tick++) setup.clientTick();
            assertEquals(-1.5, charge.clientPhysicalPosition.z, 1.0E-9);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void anInteractionRidingAnAreaEffectCloudOutsideTheOwnTreeIsPickedAtItsSeat(ProtocolVersion version)
            throws Exception {
        try (var setup = new Setup(version)) {
            // The cloud stands before the wall and the interaction behind it.
            setup.entity(
                    41,
                    EntityTypes.defaults().byKey("minecraft:area_effect_cloud").id(),
                    -.6);
            setup.entity(
                    42, EntityTypes.defaults().byKey("minecraft:interaction").id(), 1.5);
            setup.wall("stone");
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            // Entity#startRiding leaves the passenger where it is; Entity#rideTick seats it at the vehicle's
            // positionRider on its next tick.
            setup.player.compensatedEntities.vehicles.applyVehiclePassengers(41, new int[] {42});
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.clientTick();
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void anInteractionIsPickedByItsReceivedWidthAndHeight(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // A 2.5 by 5 interaction: its box is 2.69 from the eye, its position 4.79.
            setup.player.compensatedEntities.addEntity(
                    42,
                    EntityTypes.defaults().byKey("minecraft:interaction").id(),
                    new Vec3(.5 - .83046, 64 - 1.04918, -1.5 + 3.89156),
                    0,
                    0,
                    0);
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.player.compensatedEntities.updateEntityMetadata(
                    42,
                    List.of(
                            new EntityMetadata.Entry(8, 2.5F, ByteBuffer.allocate(0)),
                            new EntityMetadata.Entry(9, 5.0F, ByteBuffer.allocate(0))));
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void anInteractionWithANegativeWidthAndHeightSpansBelowItsPosition(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // The box spans y 65..70 and z .25..2.75, 1.75 from the eye; above the position it would be out of range.
            setup.player.compensatedEntities.addEntity(
                    42, EntityTypes.defaults().byKey("minecraft:interaction").id(), new Vec3(.5, 70, 1.5), 0, 0, 0);
            setup.player.compensatedEntities.updateEntityMetadata(
                    42,
                    List.of(
                            new EntityMetadata.Entry(8, -2.5F, ByteBuffer.allocate(0)),
                            new EntityMetadata.Entry(9, -5.0F, ByteBuffer.allocate(0))));
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @Test
    void aMagmaCubeIsPickedByItsSizeFromSpawnAndAfterEachSizeUpdate() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            // A magma cube 3.6 from the player: in range at size 4, out of range at size 1, its spawn size.
            setup.spawn(42, "minecraft:magma_cube", new Vec3d(.5, 64, -1.5 + 3.6), new Vec3d(0, 0, 0));
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.size(42, 18, 4);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.size(42, 18, 1);
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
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
    void aPhantomIsScaledByOnePlusFifteenHundredthsOfItsSize() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            // 42 is in range from size 6 on, 43 from size 1; 0 is the spawn size.
            setup.spawn(42, "minecraft:phantom", new Vec3d(.5, 65.2, 2.3), Vec3d.ZERO);
            setup.spawn(43, "minecraft:phantom", new Vec3d(.5, 65.2, 1.98), Vec3d.ZERO);
            assertTrue(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
            setup.size(43, WatchableIndexUtil.PHANTOM_SIZE, 1);
            assertFalse(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
            setup.size(43, WatchableIndexUtil.PHANTOM_SIZE, 0);
            assertTrue(setup.route(43, InteractAction.INTERACT_AT).isCancelled());
            setup.size(42, WatchableIndexUtil.PHANTOM_SIZE, 4);
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            setup.size(42, WatchableIndexUtil.PHANTOM_SIZE, 6);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void anInteractionWithoutSizeDataIsOneByOne(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // The 1 by 1 box is 2.9 from the eye, the position 3.44.
            setup.player.compensatedEntities.addEntity(
                    42, EntityTypes.defaults().byKey("minecraft:interaction").id(), new Vec3(.5, 65.12, 1.9), 0, 0, 0);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
        }
    }

    @Test
    void aPre263BundledSyncSetsAnEntityWithoutInterpolationOntoItsPosition() throws Exception {
        for (int type : new int[] {EntityTypeIds.FIREBALL, EntityTypeIds.ZOMBIE}) {
            try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
                JavaTickFixture.setField(
                        CultPlayer.class, setup.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
                afterBundledSync(setup, type);
                assertEquals(
                        type == EntityTypeIds.ZOMBIE,
                        setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            }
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

    @Test
    void rangeToleranceRemainsOneMillimetreAtThePlayersEye() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            var visibility = new ClientVisibility(setup.player);
            setup.entity(42, EntityTypeIds.PLAYER, 1.8005);
            assertFalse(visibility.entityInteractionHidden(setup.player.compensatedEntities.getEntity(42), 0));
            setup.entity(43, EntityTypeIds.PLAYER, 1.8011);
            assertTrue(visibility.entityInteractionHidden(setup.player.compensatedEntities.getEntity(43), 0));
        }
    }

    /** Minecraft picks before ClientLevel#tickEntities, including after a same-level player replacement. */
    @ParameterizedTest
    @MethodSource("clients")
    void aRetainedClosingShulkerKeepsItsCommittedInteractionBoxAfterRespawn(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            var player = setup.player;
            var entities = player.compensatedEntities;
            setup.place(.5, 64, -1.48);
            entities.addEntity(42, EntityTypeIds.SHULKER, new Vec3(.5, 65, 2.5), 0, 0, 0);
            var shulker = (PacketEntityShulker) entities.getEntity(42);
            shulker.onShapeData(Direction.SOUTH, (byte) 50);
            for (int tick = 0; tick < 10; tick++) {
                shulker.onMovement(player);
                player.packetStateData.acceptedClientTick++;
            }
            shulker.onShapeData(null, (byte) 0);
            double committedFace = shulker.getExactMovementCollisionBox().minZ;
            assertEquals(1.5, committedFace, 1.0E-5);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());

            var spawnInfo = new PlayerSpawnInfo(
                    ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:overworld"),
                    "minecraft:overworld",
                    GameMode.SURVIVAL);
            var packet = new ClientboundRespawn(spawnInfo, (byte) 0);
            var event = new PacketSendEvent<>(
                    setup.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.RESPAWN, packet, false);
            new PacketPlayerRespawn().onRespawn(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            for (int id = player.lastTransactionReceived.get() + 1; id <= player.lastTransactionSent.get() + 1; id++) {
                player.lastTransactionReceived.set(id);
                player.latencyUtils.handleNettySyncTransaction(id);
            }
            assertSame(shulker, entities.getEntity(42));
            assertTrue(entities.clientTickOrder(shulker) < entities.clientTickOrder(entities.getSelf()));
            assertFalse(entities.readingMovementPositions());

            // The committed shell is 2.98 blocks away; one closing tick would put it about 3.058 away.
            var visibility = new ClientVisibility(player);
            assertFalse(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(ClientVisibility.Sight.VISIBLE, visibility.entitySight(shulker, 0));
            assertEquals(committedFace, shulker.getExactMovementCollisionBox().minZ);
            assertEquals(0, setup.check.violations);

            shulker.onMovement(player);
            player.packetStateData.acceptedClientTick++;
            setup.tickEnd();
            assertTrue(shulker.getExactMovementCollisionBox().minZ > committedFace + .07);
            assertEquals(ClientVisibility.Sight.OUT_OF_RANGE, visibility.entitySight(shulker, 0));
            assertTrue(setup.route(42, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(1, setup.check.violations);
        }
    }

    @Test
    void attacksAndMissingTargetsAreOwnedByOtherChecks() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            setup.entity(42, EntityTypeIds.COW, 1.5);
            setup.wall("stone");
            assertFalse(setup.route(42, InteractAction.ATTACK).isCancelled());
            assertFalse(setup.route(999, InteractAction.INTERACT).isCancelled());
            assertFalse(setup.route(999, InteractAction.INTERACT_AT).isCancelled());
            assertEquals(0, setup.check.violations);
            assertEquals("InteractEntityVisibility", setup.check.getConfigName());
            assertEquals("cult.interact.entity.visibility", setup.check.getStableKey());
        }
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aPassengerListClosingARidingCycleIsRefused() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            // Entity#startRiding refuses a vehicle that rides the passenger, so boat 41 stays the root.
            setup.entity(41, EntityTypeIds.OAK_BOAT, 3.7);
            setup.entity(43, EntityTypeIds.OAK_BOAT, 3.7);
            var entities = setup.player.compensatedEntities;
            assertTrue(entities.vehicles.applyVehiclePassengers(41, new int[] {43}));
            assertTrue(entities.vehicles.applyVehiclePassengers(43, new int[] {41}));
            assertSame(entities.getEntity(41), entities.getEntity(43).getRiding());
            assertNull(entities.getEntity(41).getRiding());
            assertTrue(entities.getEntity(43).passengers.isEmpty());
        }
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aRidingCycleAboveTheLocalPlayerEndsTheIndirectRidingWalk() throws Exception {
        try (var setup = new Setup(ProtocolVersion.MODEL)) {
            setup.entity(41, EntityTypeIds.OAK_BOAT, 3.7);
            setup.entity(43, EntityTypeIds.OAK_BOAT, 3.7);
            setup.entity(44, EntityTypeIds.OAK_BOAT, 3.7);
            var entities = setup.player.compensatedEntities;
            entities.getSelf().mount(entities.getEntity(41));
            entities.getEntity(43).mount(entities.getEntity(41));
            entities.getEntity(41).mount(entities.getEntity(43));
            assertTrue(entities.ridesIndirectly(entities.getSelf(), entities.getEntity(43)));
            assertFalse(entities.ridesIndirectly(entities.getSelf(), entities.getEntity(44)));
        }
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

    @ParameterizedTest
    @MethodSource("clients")
    void anAttackPicksAFreshWindChargeWhereAUseDoes(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            var attacks = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
            attacks.setEnabled(true);
            // Projectile#getPickRadius grows the picked box by 1: it is 0.84 from the eye at the spawn, 2.36 after one
            // client tick, 3.86 after two and 5.36 after three.
            setup.spawn(42, "minecraft:wind_charge", new Vec3d(.5, 65.12, .5), new Vec3d(0, 0, 1.5));
            setup.sync(42, new Vec3d(.5, 65.12, .5));
            for (int tick = 0; tick <= 2; tick++) {
                assertFalse(setup.route(42, InteractAction.ATTACK).isCancelled());
                setup.clientTick();
            }
            assertEquals(0, attacks.violations);
            assertTrue(setup.route(42, InteractAction.ATTACK).isCancelled());
            assertEquals(1, attacks.violations);
            // A motion of the server that changes its course leaves it only where its latest client tick put it.
            setup.spawn(43, "minecraft:wind_charge", new Vec3d(.5, 65.12, .5), new Vec3d(0, 0, 1.5));
            setup.clientTick();
            setup.clientTick();
            setup.motion(43, new Vec3d(0, 0, 1.6));
            assertTrue(setup.route(43, InteractAction.ATTACK).isCancelled());
            assertEquals(2, attacks.violations);
        }
    }
}
