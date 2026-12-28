package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.engine.SimWorldView;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.aim.AimModulo360;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerLookAt;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.blockplace.ClientEntityQueries;
import ac.cult.cultac.utils.data.DisplayTracker;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.UntrackedDisplays;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Which displays CompensatedEntities#entityMap holds with {@code track-display-entities} on and off, and which flags a
 * player riding one takes.
 */
class DisplayTrackingTest {
    private static final int DISPLAY = 100;
    private static final int UPPER = 101;
    private static final int STAND = 102;
    private static final int OTHER = 103;
    private static final int SHULKER = 104;
    private static final Vec3 AT = new Vec3(4.5, FLOOR_Y + 1.0, 4.5);
    private static final Vec3 HOME = new Vec3(0.5, FLOOR_Y, 0.5);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aDisplayNothingRidesStaysOffTheMapAndItsMovesTakeNoPing(boolean on) throws Exception {
        try (var f = start(on)) {
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            answer(f);
            int sent = f.player.lastTransactionSent.get();
            move(f, DISPLAY, 1.0);
            sync(f, DISPLAY, AT.add(2.0, 0, 0));
            f.entityMotion(DISPLAY, new Vec3(0, 0.1, 0));
            assertEquals(sent, f.player.lastTransactionSent.get());
            assertNull(entity(f, DISPLAY));
            assertNotNull(f.player.compensatedEntities.displays.untracked(DISPLAY));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aMountPutsTheDisplayWhereItsMovesLeftItAndAtItsPlaceInTheTickOrder(boolean on) throws Exception {
        try (var f = start(on)) {
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.addEntity(STAND, "minecraft:armor_stand", AT);
            answer(f);
            sync(f, DISPLAY, AT.add(2.0, 0, 0));
            move(f, DISPLAY, 0.5);
            f.setPassengers(DISPLAY, List.of(STAND));
            assertNull(entity(f, DISPLAY), "the client has not answered the mount");
            answer(f);
            PacketEntity display = entity(f, DISPLAY);
            assertEquals(AT.x + 2.5, display.clientPhysicalPosition.x, 1.0E-9);
            assertEquals(AT.y, display.clientPhysicalPosition.y, 1.0E-9);
            assertSame(display, entity(f, STAND).getRiding());
            assertTrue(display.getClientTickOrder() < entity(f, STAND).getClientTickOrder());

            move(f, DISPLAY, 1.0);
            answer(f);
            assertEquals(AT.x + 3.5, display.clientPhysicalPosition.x, 1.0E-9, "a followed display takes its moves");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aMountAnsweredTogetherWithTheSpawnHolds(boolean on) throws Exception {
        try (var f = start(on)) {
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.setPassengers(DISPLAY, List.of(f.player.entityID));
            move(f, DISPLAY, 1.0);
            answer(f);
            assertSame(
                    entity(f, DISPLAY), f.player.compensatedEntities.getSelf().getRiding());
            assertEquals(AT.x + 1.0, entity(f, DISPLAY).clientPhysicalPosition.x, 1.0E-9);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNameTagOnAnotherPlayerIsFollowedOnlyWithTheOptionOn(boolean on) throws Exception {
        try (var f = start(on)) {
            other(f);
            f.addEntity(DISPLAY, "minecraft:text_display", AT);
            answer(f);
            int sent = f.player.lastTransactionSent.get();
            f.setPassengers(OTHER, List.of(DISPLAY));
            answer(f);
            if (on) {
                assertSame(entity(f, OTHER), entity(f, DISPLAY).getRiding());
            } else {
                assertNull(entity(f, DISPLAY));
                assertEquals(sent, f.player.lastTransactionSent.get(), "nothing to prove");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNameTagOnThePlayerIsFollowed(boolean on) throws Exception {
        try (var f = start(on)) {
            f.addEntity(DISPLAY, "minecraft:text_display", AT);
            f.setPassengers(f.player.entityID, List.of(DISPLAY));
            answer(f);
            assertSame(
                    f.player.compensatedEntities.getSelf(), entity(f, DISPLAY).getRiding());
            assertFalse(immune(f), "the player rides nothing");
        }
    }

    /** A stack of displays rides another player before a shulker rides the top one. */
    @Test
    void aRiderOnASkippedStackSeatsTheWholeStack() throws Exception {
        try (var f = start(false)) {
            other(f);
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.addEntity(UPPER, "minecraft:item_display", AT);
            f.addEntity(SHULKER, "minecraft:shulker", AT);
            f.setPassengers(OTHER, List.of(DISPLAY));
            f.setPassengers(DISPLAY, List.of(UPPER));
            answer(f);
            assertNull(entity(f, DISPLAY));
            assertNull(entity(f, UPPER));
            f.setPassengers(UPPER, List.of(SHULKER));
            answer(f);
            assertSame(entity(f, UPPER), entity(f, SHULKER).getRiding());
            assertSame(entity(f, DISPLAY), entity(f, UPPER).getRiding());
            assertSame(entity(f, OTHER), entity(f, DISPLAY).getRiding());
        }
    }

    @Test
    void anotherPlayerOnAStandOnADisplayIsWhereItIsWithTheOptionOn() throws Exception {
        double[] x = new double[2];
        for (int i = 0; i < 2; i++) {
            try (var f = start(i == 1)) {
                other(f);
                f.addEntity(DISPLAY, "minecraft:item_display", AT);
                f.addEntity(STAND, "minecraft:armor_stand", AT);
                f.setPassengers(DISPLAY, List.of(STAND));
                f.setPassengers(STAND, List.of(OTHER));
                answer(f);
                for (int tick = 0; tick < 5; tick++) {
                    move(f, DISPLAY, 1.0);
                    answer(f);
                    f.tick(HOME, true);
                }
                x[i] = entity(f, OTHER).getPossibleMovementCollisionBoxes().minX;
                assertEquals(AT.x + 5.0, entity(f, DISPLAY).clientPhysicalPosition.x, 1.0E-9);
                assertSame(entity(f, STAND), entity(f, OTHER).getRiding());
            }
        }
        assertEquals(x[1], x[0], 0.0);
    }

    /** An interaction of no size that a shulker rides moves the shulker to each position it is sent. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_9", "V_1_21_11", "V_26_2", "V_26_3"})
    void aShulkerOnAnInteractionOfNoSizeIsWhereEachMovePutsIt(ClientVersion version) throws Exception {
        try (var f = start(false)) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.addEntity(DISPLAY, "minecraft:interaction", AT);
            data(f, 8, 0.0F);
            data(f, 9, 0.0F);
            f.addEntity(SHULKER, "minecraft:shulker", AT);
            f.setPassengers(DISPLAY, List.of(SHULKER));
            answer(f);
            for (int tick = 1; tick <= 4; tick++) {
                sync(f, DISPLAY, AT.add(0.25 * tick, 0.1 * tick, 0));
                answer(f);
                f.tick(HOME, true);
                var box = entity(f, SHULKER).getPossibleMovementCollisionBoxes();
                assertEquals(AT.x + 0.25 * tick - 0.5, box.minX, 1.0E-6);
                assertEquals(AT.y + 0.1 * tick, box.minY, 1.0E-6);
            }
        }
    }

    @Test
    void turningTheOptionOnFollowsTheNextRide() throws Exception {
        try (var f = start(false)) {
            other(f);
            f.addEntity(DISPLAY, "minecraft:text_display", AT);
            f.setPassengers(OTHER, List.of(DISPLAY));
            answer(f);
            assertNull(entity(f, DISPLAY));
            f.trackDisplays(true);
            f.setPassengers(OTHER, List.of(DISPLAY));
            answer(f);
            assertSame(entity(f, OTHER), entity(f, DISPLAY).getRiding());
        }
    }

    /** Only stepping a display along its teleport_duration places it for a later rider. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aGlidingDisplayIsFollowedFromItsMove(boolean on) throws Exception {
        try (var f = start(on)) {
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.addEntity(STAND, "minecraft:armor_stand", AT);
            answer(f);
            duration(f, 4);
            assertNull(entity(f, DISPLAY));
            sync(f, DISPLAY, AT.add(4.0, 0, 0));
            answer(f);
            PacketEntity display = entity(f, DISPLAY);
            assertEquals(AT.x, display.clientPhysicalPosition.x, 1.0E-9);
            f.tick(HOME, true);
            assertEquals(AT.x + 1.0, display.clientPhysicalPosition.x, 1.0E-9);
            f.setPassengers(DISPLAY, List.of(STAND));
            answer(f);
            f.tick(HOME, true);
            assertEquals(AT.x + 2.0, display.clientPhysicalPosition.x, 1.0E-9);
        }
    }

    /** The server mounts the player on the new level's display before the client answers the respawn. */
    @Test
    void aMountSentBeforeTheRespawnIsAnsweredLasts() throws Exception {
        try (var f = start(false)) {
            respawn(f);
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.setPassengers(DISPLAY, List.of(f.player.entityID));
            answer(f);
            assertSame(
                    entity(f, DISPLAY), f.player.compensatedEntities.getSelf().getRiding());
            f.addEntity(STAND, "minecraft:armor_stand", AT);
            remove(f, STAND);
            JavaTickFixture.setField(
                    UntrackedDisplays.class,
                    f.player.compensatedEntities.displays,
                    "rideEndSentAt",
                    System.nanoTime() - 1_100_000_000L);
            assertTrue(immune(f));
            f.setPassengers(DISPLAY, List.of());
            answer(f);
            assertFalse(immune(f));
        }
    }

    @Test
    void aCrystalPlaceIsUndecidedOverEveryPlaceAnUnansweredMoveLeaves() throws Exception {
        try (var f = start(true)) {
            var queries = new ClientEntityQueries(f.player);
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            answer(f);
            Box middle = new Box(6, FLOOR_Y + 0.5, 4, 7, FLOOR_Y + 3, 5);
            sync(f, DISPLAY, AT.add(2.0, 0, 0));
            int first = f.player.sendTrailingTransaction();
            sync(f, DISPLAY, AT.add(4.0, 0, 0));
            int second = f.player.sendTrailingTransaction();
            sync(f, DISPLAY, AT.add(6.0, 0, 0));
            int third = f.player.sendTrailingTransaction();
            assertThrows(SimWorldView.UndecidedQueryException.class, () -> queries.hasEntityIn(middle));
            f.pongThrough(first);
            assertThrows(SimWorldView.UndecidedQueryException.class, () -> queries.hasEntityIn(middle));
            f.pongThrough(second);
            sync(f, DISPLAY, AT.add(8.0, 0, 0));
            f.pongThrough(third);
            assertFalse(queries.hasEntityIn(middle));
            Box last = new Box(10, FLOOR_Y + 0.5, 4, 13, FLOOR_Y + 3, 5);
            f.setPassengers(DISPLAY, List.of(f.player.entityID));
            assertTrue(queries.hasEntityIn(last), "a mount the client has not answered hides nothing");
            answer(f);

            f.addEntity(UPPER, "minecraft:text_display", AT);
            answer(f);
            Box here = new Box(4, FLOOR_Y + 0.5, 4, 5, FLOOR_Y + 3, 5);
            assertTrue(queries.hasEntityIn(here));
            f.setPassengers(f.player.entityID, List.of(UPPER));
            assertThrows(SimWorldView.UndecidedQueryException.class, () -> queries.hasEntityIn(here));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCameraAndALookAtFollowTheDisplay(boolean on) throws Exception {
        try (var f = start(on)) {
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.addEntity(UPPER, "minecraft:item_display", AT);
            answer(f);
            f.player.cameraEntity.onSetCamera(DISPLAY);
            answer(f);
            assertTrue(f.player.cameraEntity.getPossibilities().contains(entity(f, DISPLAY)));

            var look = new ClientboundPlayerLookAt(false, AT.x, AT.y, AT.z, true, UPPER, false);
            var event = event(f, ClientboundPackets.PLAYER_LOOK_AT, look);
            new PacketServerTeleport().onPlayerLookAt(event, f.player, look);
            finish(f, event);
            answer(f);
            assertNotNull(entity(f, UPPER));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aReusedIdIsTheNewEntity(boolean on) throws Exception {
        try (var f = start(on)) {
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.addEntity(STAND, "minecraft:armor_stand", AT);
            f.setPassengers(DISPLAY, List.of(STAND));
            remove(f, DISPLAY);
            f.addEntity(DISPLAY, "minecraft:item_display", AT.add(3.0, 0, 0));
            answer(f);
            assertNull(entity(f, DISPLAY));
            assertNull(entity(f, STAND).getRiding());
            f.setPassengers(DISPLAY, List.of(STAND));
            answer(f);
            assertEquals(AT.x + 3.0, entity(f, DISPLAY).clientPhysicalPosition.x, 1.0E-9);

            f.addEntity(DISPLAY, "minecraft:cow", AT);
            answer(f);
            assertEquals(
                    EntityTypeIds.COW,
                    f.player.compensatedEntities.getTrackedEntity(DISPLAY).getEntityType());
            assertFalse(entity(f, DISPLAY).isDisplay());
        }
    }

    @Test
    void aBedrockClientsDisplaysAreOrdinaryEntities() throws Exception {
        for (boolean on : new boolean[] {false, true}) {
            try (var f = start(on)) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "movementPlatform", MovementPlatform.BEDROCK);
                var entities = f.player.compensatedEntities;
                var sent = entities.displays.spawnSent(AT, 0, 0, EntityTypeIds.ITEM_DISPLAY, 0);
                assertFalse(sent instanceof DisplayTracker);
                entities.serverPositionsMap.put(DISPLAY, sent);
                entities.addEntity(DISPLAY, EntityTypeIds.ITEM_DISPLAY, AT, 0, 0, 0);
                assertNotNull(entities.displays.passengersSent(DISPLAY, new int[] {f.player.entityID}));
                entities.getSelf().mount(entity(f, DISPLAY));
                assertEquals(!on, immune(f));
                assertNotNull(entities.displays.passengersSent(DISPLAY, new int[0]));
                entities.getSelf().eject();
                assertFalse(immune(f));
            }
        }
    }

    @Test
    void onlyTheMovementChecksOfAPlayerOnAnUntrackedDisplayAreHeldBack() throws Exception {
        for (boolean on : new boolean[] {false, true}) {
            try (var f = start(on)) {
                f.addEntity(DISPLAY, "minecraft:item_display", AT);
                answer(f);
                assertTrue(flags(f, OffsetHandler.class));
                f.setPassengers(DISPLAY, List.of(f.player.entityID));
                assertTrue(flags(f, OffsetHandler.class), "the client has not answered the mount");
                answer(f);
                assertEquals(on, flags(f, OffsetHandler.class));
                assertTrue(flags(f, PlayerHitboxes.class));
                assertTrue(flags(f, ReachCheck.owner(f.player, EntityTypeIds.PLAYER)));
                assertTrue(flags(f, AimModulo360.class));
                f.setPassengers(DISPLAY, List.of());
                assertEquals(on, flags(f, OffsetHandler.class), "the client may still ride");
                answer(f);
                assertTrue(flags(f, OffsetHandler.class));
                assertTrue(flags(f, PlayerHitboxes.class));
            }
        }
    }

    @Test
    void aRiderOfAnEntityOnADisplayIsHeldBackAndARiderOfAnOrdinaryEntityIsNot() throws Exception {
        try (var f = start(false)) {
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.addEntity(STAND, "minecraft:armor_stand", AT);
            f.setPassengers(STAND, List.of(f.player.entityID));
            answer(f);
            assertFalse(immune(f));
            f.setPassengers(DISPLAY, List.of(STAND));
            answer(f);
            assertTrue(immune(f));
            f.setPassengers(DISPLAY, List.of());
            answer(f);
            assertFalse(immune(f));
        }
    }

    /** LocalPlayer#tick sends MoveVehicle for the root of the ride alone, which is the display. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aBoatOnAnUntrackedDisplayTakesNoMoveFromItsDriver(boolean answered) throws Exception {
        try (var f = start(false)) {
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            f.addEntity(OTHER, "minecraft:oak_boat", AT);
            f.setPassengers(DISPLAY, List.of(OTHER));
            f.setPassengers(OTHER, List.of(f.player.entityID));
            answer(f);
            for (int tick = 0; tick < 10; tick++) f.rideTick();
            assertTrue(immune(f));
            if (!answered) f.setPassengers(DISPLAY, List.of());
            Vec3 before = entity(f, OTHER).clientPhysicalPosition;
            var rot = new ServerboundMovePlayer(
                    0, 0, 0, f.player.xRot, f.player.yRot, f.player.onGround, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            assertTrue(f.moveVehicle(before.add(3.0, 0, 0), 0, 0, true).isCancelled());
            assertEquals(before, entity(f, OTHER).clientPhysicalPosition);
        }
    }

    @Test
    void holdingBackTheAnswerToADismountKeepsNothingOff() throws Exception {
        for (int end = 0; end < 3; end++) {
            try (var f = start(false)) {
                f.addEntity(DISPLAY, "minecraft:item_display", AT);
                f.setPassengers(DISPLAY, List.of(f.player.entityID));
                answer(f);
                assertTrue(immune(f));
                switch (end) {
                    case 0 -> f.setPassengers(DISPLAY, List.of());
                    case 1 -> remove(f, DISPLAY);
                    default -> respawn(f);
                }
                assertTrue(immune(f), "the client may still ride");
                JavaTickFixture.setField(
                        UntrackedDisplays.class,
                        f.player.compensatedEntities.displays,
                        "rideEndSentAt",
                        System.nanoTime() - 1_100_000_000L);
                assertFalse(immune(f), "end " + end);
                answer(f);
                assertFalse(immune(f));
            }
        }
    }

    @Test
    void theAnswerToARemovalOrRespawnEndsIt() throws Exception {
        for (boolean respawn : new boolean[] {false, true}) {
            try (var f = start(false)) {
                f.addEntity(DISPLAY, "minecraft:item_display", AT);
                f.setPassengers(DISPLAY, List.of(f.player.entityID));
                answer(f);
                if (respawn) respawn(f);
                else remove(f, DISPLAY);
                answer(f);
                assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
                assertFalse(immune(f));
            }
        }
    }

    /** ClientLevel#hasEntities counts a display as the point it stands on. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCrystalPlaceStillMeetsAnUntrackedDisplay(boolean on) throws Exception {
        try (var f = start(on)) {
            var queries = new ClientEntityQueries(f.player);
            Box here = new Box(4, FLOOR_Y + 0.5, 4, 5, FLOOR_Y + 3, 5);
            Box there = new Box(6, FLOOR_Y + 0.5, 4, 7, FLOOR_Y + 3, 5);
            f.addEntity(DISPLAY, "minecraft:item_display", AT);
            assertFalse(queries.hasEntityIn(here), "the client has not answered the spawn");
            answer(f);
            assertTrue(queries.hasEntityIn(here));
            assertFalse(queries.hasEntityIn(there));
            sync(f, DISPLAY, AT.add(2.0, 0, 0));
            assertThrows(SimWorldView.UndecidedQueryException.class, () -> queries.hasEntityIn(here));
            f.pongThrough(f.player.sendTrailingTransaction());
            assertFalse(queries.hasEntityIn(here));
            assertTrue(queries.hasEntityIn(there));
            remove(f, DISPLAY);
            answer(f);
            assertFalse(queries.hasEntityIn(there));
        }
    }

    private static JavaTickFixture start(boolean on) throws Exception {
        var f = new JavaTickFixture();
        f.trackDisplays(on);
        f.place(HOME, Vec3.ZERO);
        return f;
    }

    private static void other(JavaTickFixture f) {
        f.addEntity(OTHER, "minecraft:player", AT);
        answer(f);
    }

    private static PacketEntity entity(JavaTickFixture f, int id) {
        return f.player.compensatedEntities.getEntity(id);
    }

    private static boolean immune(JavaTickFixture f) {
        return f.player.compensatedEntities.displays.carrySelfUntracked();
    }

    private static boolean flags(JavaTickFixture f, Class<? extends Check> type) {
        Check check = f.player.checkManager.getCheck(type);
        double before = check.violations;
        check.flag();
        return check.violations > before;
    }

    private static void answer(JavaTickFixture f) {
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void move(JavaTickFixture f, int id, double dx) {
        var packet = new ClientboundMoveEntity(
                id,
                new EntityDelta.Linear((short) Math.round(dx * 4096), (short) 0, (short) 0),
                0,
                0,
                true,
                true,
                false);
        var event = event(f, ClientboundPackets.MOVE_ENTITY, packet);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        finish(f, event);
    }

    private static void sync(JavaTickFixture f, int id, Vec3 to) {
        var packet = new ClientboundEntityPositionSync(
                id, new PositionPath.Linear(JavaTickFixture.vec3d(to)), 0F, 0F, false);
        var event = event(f, ClientboundPackets.ENTITY_POSITION_SYNC, packet);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        finish(f, event);
    }

    private static void duration(JavaTickFixture f, int ticks) {
        data(f, WatchableIndexUtil.DISPLAY_POS_ROT_INTERPOLATION_DURATION, ticks);
    }

    @SuppressWarnings("unchecked")
    private static void data(JavaTickFixture f, int index, Object value) {
        var type = (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(candidate -> candidate.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
        var packet =
                new EntityMetadata(DISPLAY, List.of(new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0))));
        var event = event(f, type, packet);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        finish(f, event);
    }

    private static void remove(JavaTickFixture f, int id) {
        var packet = new ClientboundRemoveEntities(List.of(id));
        var event = event(f, ClientboundPackets.REMOVE_ENTITIES, packet);
        f.player.packetEntityReplication.onRemoveEntities(event, f.player, packet);
        finish(f, event);
    }

    private static void respawn(JavaTickFixture f) {
        var spawn = new PlayerSpawnInfo(
                ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:the_end"),
                f.player.compensatedWorld.getLastClientboundDimension().dimension(),
                GameMode.SURVIVAL);
        var packet = new ClientboundRespawn(spawn, (byte) 0);
        var event = event(f, ClientboundPackets.RESPAWN, packet);
        new PacketPlayerRespawn().onRespawn(event, f.player, packet);
        finish(f, event);
    }

    private static <T extends ClientboundPacket> PacketSendEvent<T> event(
            JavaTickFixture f, PacketType<T> type, T packet) {
        return new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
    }

    private static void finish(JavaTickFixture f, PacketSendEvent<?> event) {
        event.tasksAfter().forEach(Runnable::run);
    }
}
