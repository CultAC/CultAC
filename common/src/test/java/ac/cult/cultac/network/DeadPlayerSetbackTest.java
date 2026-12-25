package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHealth;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySelf;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A dead client travels without input until LocalPlayer#tickDeath removes it, then sends no movement, and a respawn
 * places a new player.
 */
class DeadPlayerSetbackTest {
    private static final Vec3 FALLING = new Vec3(.5, JavaTickFixture.FLOOR_Y + 3, .5);
    private static final Vec3 FALL_VELOCITY = new Vec3(0, -.5, 0);
    private static final Vec3 SPAWN = new Vec3(4.5, JavaTickFixture.FLOOR_Y, 4.5);
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    // LivingEntity#travelInAir's gravity on a grounded player, which the floor stops on the next move.
    private static final double GROUNDED_Y = -0.08 * 0.98F;

    /**
     * LivingEntity#aiStep clears a dead player's input, but LocalPlayer still travels and sends that movement, which
     * Paper never receives. LocalPlayer#tickDeath removes the player on its 20th dead tick, before aiStep; from then
     * on it neither travels nor sends, until a respawn replaces it.
     */
    @Test
    void aDyingPlayerSlidesWithoutInputUntilLocalPlayerTickDeathRemovesIt() throws Exception {
        double motion = .2;
        try (var f = groundedPlayer(new Vec3(motion, GROUNDED_Y, 0))) {
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            die(f);

            SimulationProcessor simulation = f.player.checkManager.getSimulationProcessor();
            Vec3 position = STANDING;
            for (int tick = 1; tick < 20; tick++) {
                // LivingEntity#aiStep zeroes a player's horizontal motion below 9.0E-6 squared.
                if (motion * motion < 9.0E-6) motion = 0;
                PredictionResult before = simulation.getLastPrediction();
                if (motion != 0) {
                    position = position.add(motion, 0, 0);
                    assertTrue(f.move(position, true).isCancelled(), "Paper never receives a dead player's move");
                }
                f.tickEnd();
                PredictionResult travel = simulation.getLastPrediction();
                assertTrue(travel != before, "dead tick " + tick + " committed no travel");
                assertExact(travel);
                motion *= 0.6F * 0.91F;
            }

            PredictionResult last = simulation.getLastPrediction();
            for (int tick = 20; tick < 25; tick++) {
                f.tickEnd();
                assertTrue(simulation.getLastPrediction() == last, "removed by dead tick 20, travelled on " + tick);
            }
            assertFalse(CheckManagerListener.localPlayerTicked(f.player));
            assertTrue(f.move(position.add(0, -1, 0), false).isCancelled());
            f.tickEnd();
            assertTrue(simulation.getLastPrediction() == last, "a removed player has no client tick to predict");

            respawn(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.compensatedEntities.getSelf().isRemovedFromLevel(), "the respawn's new LocalPlayer");
        }
    }

    /**
     * Through 26.2 LocalPlayer#tick runs sendPosition even on the tick whose LivingEntity#baseTick tickDeath removes
     * the player, after LivingEntity#tick skipped its aiStep: a death camera's turn sends a Rot before that tick ends.
     * The falling player did not travel on that tick, so the Rot is dropped and nothing is predicted or set back.
     */
    @Test
    void theRotationSentOnTheRemovalTickPredictsNoTravel() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            f.player.nettyScheduler.removeScheduler();
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            Vec3 position = new Vec3(.5, JavaTickFixture.FLOOR_Y + 40, .5);
            double motion = FALL_VELOCITY.y;
            f.place(position, FALL_VELOCITY);
            SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(position, FALL_VELOCITY));
            f.player.packetStateData.playerLoadedIntoLevel = true;
            die(f);

            SimulationProcessor simulation = f.player.checkManager.getSimulationProcessor();
            for (int tick = 1; tick < 20; tick++) {
                position = position.add(0, motion, 0);
                assertExact(f.tick(position, false));
                motion = (motion - 0.08) * 0.98F;
            }

            PredictionResult last = simulation.getLastPrediction();
            var rot = new ServerboundMovePlayer(0, 0, 0, 75, 0, false, false, false, true);
            var event = f.event(ServerboundPackets.MOVE_PLAYER, rot);
            f.listener.onMovePlayer(event, f.player, rot);
            PredictionResult rotation = simulation.getLastPrediction();
            assertTrue(
                    rotation == last,
                    "the removal tick skipped aiStep, yet predicted " + JavaTickFixture.describe(rotation));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertTrue(f.player.compensatedEntities.getSelf().isRemovedFromLevel(), "removed before sendPosition");
            assertTrue(event.isCancelled(), "a removed player's move reaches neither prediction nor Paper");
            f.tickEnd();
            assertTrue(simulation.getLastPrediction() == last, "a removed player has no client tick to predict");
        }
    }

    /**
     * ClientLevel#tickEntities skips a root whose chunk stopped ticking, and ClientLevel#tickPassenger with it every
     * rider: the mounted LocalPlayer runs no LivingEntity#baseTick and so no LocalPlayer#tickDeath, however many
     * client ticks end. Healed, it is still in the level and ticks again with its root.
     */
    @Test
    void aDeadRiderOfAnUntickedRootStaysInTheLevel() throws Exception {
        try (var f = groundedPlayer(new Vec3(0, GROUNDED_Y, 0))) {
            var vehicle = mountArmorStand(f);
            f.rideTick();
            // ClientLevel#unload stops ticking the forgotten chunk's entities.
            f.player.compensatedWorld.removeChunkLater(0, 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.compensatedEntities.ticksInClientTick(vehicle), "the root still ticks");
            die(f);
            for (int tick = 0; tick < 25; tick++) f.tickEnd();
            heal(f);
            assertFalse(f.player.compensatedEntities.getSelf().isRemovedFromLevel(), "removed without a tickDeath");
            assertTrue(CheckManagerListener.localPlayerTicked(f.player));
        }
    }

    /** A dead rider whose root ticks runs LocalPlayer#tickDeath in each ride tick and is removed by its 20th. */
    @Test
    void aDeadRiderOfATickingRootIsRemovedOnItsTwentiethRideTick() throws Exception {
        try (var f = groundedPlayer(new Vec3(0, GROUNDED_Y, 0))) {
            var vehicle = mountArmorStand(f);
            assertTrue(f.player.compensatedEntities.ticksInClientTick(vehicle));
            die(f);
            for (int tick = 1; tick < 20; tick++) f.rideTick();
            assertFalse(f.player.compensatedEntities.getSelf().isRemovedFromLevel(), "removed before tick 20");
            f.rideTick();
            assertTrue(f.player.compensatedEntities.getSelf().isRemovedFromLevel(), "kept past tick 20");
        }
    }

    private static final int VEHICLE = 100;

    private static PacketEntity mountArmorStand(JavaTickFixture f) {
        f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.ARMOR_STAND, STANDING, 0, 0, 0);
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        return f.player.compensatedEntities.getEntity(VEHICLE);
    }

    /** A later SET_HEALTH above 0, which ClientPacketListener#handleSetHealth writes before the next tick. */
    private static void heal(JavaTickFixture f) {
        var packet = new ClientboundSetHealth(20.0F, 20, 5.0F);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_HEALTH, packet, false);
        new PacketPlayerRespawn().onSetHealth(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().actionAlive);
    }

    /** LivingEntity#aiStep clears jumping while LivingEntity#isImmobile, which a dead player is. */
    @ParameterizedTest(name = "dead {0}")
    @CsvSource({"false", "true"})
    void onlyALivingPlayerJumps(boolean dead) throws Exception {
        try (var f = groundedPlayer(new Vec3(0, GROUNDED_Y, 0))) {
            if (dead) die(f);
            f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));

            PredictionResult jump = f.tick(STANDING.add(0, 0.42F, 0), false);
            if (dead) JavaTickFixture.assertRejected(jump, "VerticalOffset");
            else assertExact(jump);
        }
    }

    @Test
    void aDeadPlayerPastTheFreezeTimeGetsNoSetback() throws Exception {
        try (var f = fallingPlayer()) {
            SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
            f.player.compensatedEntities.getSelf().isDead = true;

            teleports.policy().checkIfMustMove();
            assertNull(teleports.getRequiredSetBack(), "a dead client has no movement to wait for");
            assertFalse(teleports.executeTooHighLatencySetback("kb 1200ms"));
            assertNull(teleports.getRequiredSetBack());

            f.player.compensatedEntities.getSelf().isDead = false;
            teleports.policy().checkIfMustMove();
            assertTrue(teleports.isPendingSetback(), "a living client that stops moving is still set back");
        }
    }

    @Test
    void aLegalMoveAfterRespawningFromABlockingSetbackIsNotBlocked() throws Exception {
        try (var f = fallingPlayer()) {
            CultPlayer player = f.player;
            SetbackTeleportUtil teleports = player.getSetbackTeleportUtil();
            teleports.executeForceResync("phase");
            assertTrue(teleports.isBlockingOffsets());
            player.compensatedEntities.getSelf().isDead = true;

            respawn(f);
            assertFalse(teleports.isBlockingOffsets(), "the respawned player is not the one the setback corrected");
            int placement = placeAt(f, SPAWN);
            // The latency watchdog keeps running while the placement is in flight.
            teleports.policy().checkIfMustMove();
            assertEquals(
                    placement, teleports.getRequiredSetBack().getTeleportData().getTeleportId());

            acceptInOrder(f);
            player.packetStateData.playerLoadedIntoLevel = true;

            assertFalse(f.move(SPAWN, true).isCancelled(), teleports.getDebugStrings());
            assertFalse(teleports.isBlockingOffsets());
            assertTrue(teleports.getRequiredSetBack().isComplete());
        }
    }

    @Test
    void anUndeliveredLatencySetbackAfterTheRespawnPlacementDoesNotBlockMovement() throws Exception {
        try (var f = fallingPlayer()) {
            CultPlayer player = f.player;
            SetbackTeleportUtil teleports = player.getSetbackTeleportUtil();
            f.teleport(FALLING, new RelativeFlag(0));
            respawn(f);
            placeAt(f, SPAWN);
            acceptInOrder(f);
            assertTrue(teleports.getRequiredSetBack().isComplete());
            player.packetStateData.playerLoadedIntoLevel = true;

            // A latency setback from a chunk the client has not proven forces a full resync, but it is dropped:
            // CultAC-authored play packets have no level to reach.
            player.x = player.z = 40.5;
            player.user.getCultConnection().placedClientbound(ClientboundPackets.LOGIN_FINISHED);
            assertTrue(teleports.insideUnloadedChunk());
            teleports.executeTooHighLatencySetback("move, 6000ms");

            assertFalse(teleports.isBlockingOffsets(), "no tracked teleport can release it");
            assertTrue(teleports.getRequiredSetBack().isComplete());
            player.x = player.z = SPAWN.x;
            assertFalse(teleports.shouldBlockMovement());
        }
    }

    @Test
    void aPlayerThatRespawnsAfterTheFreezeTimeGetsNoLatencySetbackBeforeItMoves() throws Exception {
        try (var f = fallingPlayer()) {
            SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
            f.teleport(FALLING, new RelativeFlag(0));
            f.player.compensatedEntities.getSelf().isDead = true;
            respawn(f);
            f.player.compensatedEntities.getSelf().isDead = false;
            placeAt(f, SPAWN);
            acceptInOrder(f);
            f.player.packetStateData.playerLoadedIntoLevel = true;
            assertTrue(teleports.getRequiredSetBack().isComplete());

            assertTrue(
                    f.player
                            .checkManager
                            .getSimulationProcessor()
                            .getLastMovementTime()
                            .isEmpty(),
                    "the latency clock starts at the placed player's first move, not the last one before it died");
            teleports.policy().checkIfMustMove();
            assertTrue(teleports.getRequiredSetBack().isComplete());
            assertFalse(f.move(SPAWN, true).isCancelled(), teleports.getDebugStrings());
        }
    }

    /**
     * ClientPacketListener#handleRespawn hands the old LocalPlayer's motion to the new one only with KEEP_ENTITY_DATA,
     * and only a placement keeping the delta keeps it for the first move after the level loads.
     */
    @ParameterizedTest(name = "keep entity data {0}, dimension change {1}, relative delta {2}")
    @CsvSource({
        "true, false, true",
        "true, true, true",
        "false, false, true",
        "true, false, false"
    })
    void onlyAKeptPlayerCarriesMovesSentBeforeTheRespawnIsReadIntoARelativeDeltaPlacement(
            boolean keep, boolean dimensionChange, boolean relativeDelta) throws Exception {
        try (var f = fallingPlayer()) {
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.getSetbackTeleportUtil().insideUnloadedChunk());
            String dimension = dimensionChange
                    ? "minecraft:the_end"
                    : f.player.compensatedWorld.getLastClientboundDimension().dimension();
            respawn(f, keep ? ClientboundRespawn.KEEP_ENTITY_DATA : 0, dimension);
            int respawnRead = f.player.lastTransactionSent.get();

            // The old LocalPlayer ticks on until the client reads the respawn.
            double motion = FALL_VELOCITY.y;
            Vec3 position = FALLING;
            for (int tick = 0; tick < 2; tick++) {
                position = position.add(0, motion, 0);
                assertExact(f.tick(position, false));
                motion = (motion - 0.08) * 0.98F;
            }

            f.pongThrough(respawnRead);
            Vec3 placed = new Vec3(SPAWN.x, SPAWN.y + 10, SPAWN.z);
            placeAt(f, placed, relativeDelta ? Set.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z) : Set.of());
            acceptInOrder(f);
            f.player.packetStateData.playerLoadedIntoLevel = true;

            assertExact(f.tick(placed.add(0, keep && relativeDelta ? motion : 0, 0), false));
        }
    }

    /**
     * In every supported release ClientPacketListener#handleRespawn gives a KEEP_ENTITY_DATA LocalPlayer the old
     * one's non-default synched data, a dead player's zero health included. The new player is still dying: aiStep
     * ignores its keys, and LocalPlayer#tickDeath removes it on its own 20th dead tick, however far the old one got.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_26_2", "V_26_3"})
    void aDeadPlayerRespawnedWithItsEntityDataIsStillDying(ClientVersion version) throws Exception {
        try (var f = groundedPlayer(version, new Vec3(0, GROUNDED_Y, 0))) {
            die(f);
            for (int tick = 1; tick <= 10; tick++) f.tickEnd();
            PacketEntitySelf old = f.player.compensatedEntities.getSelf();
            respawn(
                    f,
                    ClientboundRespawn.KEEP_ENTITY_DATA,
                    f.player.compensatedWorld.getLastClientboundDimension().dimension());
            f.pongThrough(f.player.lastTransactionSent.get());

            PacketEntitySelf self = f.player.compensatedEntities.getSelf();
            assertNotSame(old, self, "handleRespawn creates a new LocalPlayer");
            assertEquals(0, self.getHealth());
            assertFalse(self.actionAlive);
            assertTrue(self.isDead);
            assertFalse(self.isRemovedFromLevel());

            // Placed half a block up, it falls with its forward key ignored, lands and lies still.
            Vec3 position = STANDING.add(0, .5, 0);
            placeAt(f, position);
            acceptInOrder(f);
            f.player.packetStateData.playerLoadedIntoLevel = true;
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            double motion = 0;
            for (int tick = 1; tick < 20; tick++) {
                if (position.y > JavaTickFixture.FLOOR_Y) {
                    position = new Vec3(position.x, Math.max(JavaTickFixture.FLOOR_Y, position.y + motion), position.z);
                    assertExact(f.tick(position, position.y == JavaTickFixture.FLOOR_Y));
                    motion = (motion - 0.08) * 0.98F;
                } else {
                    f.tickEnd();
                }
                assertFalse(self.isRemovedFromLevel(), "removed on the new player's dead tick " + tick);
            }
            f.tickEnd();
            assertTrue(self.isRemovedFromLevel(), "LocalPlayer#tickDeath removes it on its 20th dead tick");
        }
    }

    /**
     * ClientPacketListener#handleSetHealth writes the LocalPlayer the client has when it reads the packet, so health
     * sent after a respawn reaches the respawned player even while the respawn is unread.
     */
    @ParameterizedTest(name = "keep entity data {0}")
    @CsvSource({"true", "false"})
    void healthSentAfterAnUnreadRespawnReachesTheRespawnedPlayer(boolean keep) throws Exception {
        try (var f = groundedPlayer(ClientVersion.V_26_3, new Vec3(0, GROUNDED_Y, 0))) {
            // A kept dead player comes back to life; a new living one dies.
            if (keep) die(f);
            respawn(
                    f,
                    keep ? ClientboundRespawn.KEEP_ENTITY_DATA : 0,
                    f.player.compensatedWorld.getLastClientboundDimension().dimension());
            ItemUseTestSupport.health(f.player, keep ? 20F : 0F, 20);
            f.pongThrough(f.player.lastTransactionSent.get());

            PacketEntitySelf self = f.player.compensatedEntities.getSelf();
            assertEquals(keep, self.actionAlive);
            assertEquals(!keep, self.isDead);
        }
    }

    /**
     * ClientPacketListener#handleLogin replaces the LocalPlayer with one at full health, so lethal health sent before
     * the LOGIN dies with the old player even when the client answers it after the LOGIN was sent.
     */
    @Test
    void healthSentBeforeALoginDiesWithTheOldPlayer() throws Exception {
        try (var f = groundedPlayer(ClientVersion.V_26_3, new Vec3(0, GROUNDED_Y, 0))) {
            ItemUseTestSupport.health(f.player, 0F, 20);
            f.pongThrough(ItemUseTestSupport.login(f.player, GameMode.SURVIVAL));

            PacketEntitySelf self = f.player.compensatedEntities.getSelf();
            assertTrue(self.actionAlive);
            assertFalse(self.isDead);
        }
    }

    /** The old LocalPlayer sends its ticks until it reads the respawn; the new one sends none while its level loads. */
    @ParameterizedTest(name = "riding {0}")
    @CsvSource({"true", "false"})
    void ticksSentBeforeTheRespawnIsReadStartNoLatencyLimit(boolean riding) throws Exception {
        try (var f = groundedPlayer(Vec3.ZERO)) {
            if (riding) {
                f.player.compensatedEntities.addEntity(100, EntityTypeIds.MINECART, STANDING, 0, 0, 0);
                f.setPassengers(100, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
            }
            respawn(f);
            if (riding) f.rideTick();
            else f.tick(STANDING, true);
            var movements = f.player.checkManager.getSimulationProcessor().getLastMovementTime();
            assertFalse(movements.isEmpty());

            placeAt(f, SPAWN);
            acceptInOrder(f);
            assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
            assertTrue(movements.isEmpty());

            f.tick(SPAWN, true);
            assertFalse(movements.isEmpty());
        }
    }

    @Test
    void aMoveAfterTheRespawnIsReadWaitsForThePlacement() throws Exception {
        try (var f = fallingPlayer()) {
            respawn(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            placeAt(f, SPAWN);

            assertFalse(f.player.getSetbackTeleportUtil().insideUnloadedChunk());
            assertTrue(f.move(FALLING.add(FALL_VELOCITY), false).isCancelled());
        }
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
    }

    /** A client falling past its freeze time: it last moved six seconds ago and must still be moving. */
    private static JavaTickFixture fallingPlayer() throws Exception {
        var f = new JavaTickFixture();
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(FALLING, FALL_VELOCITY);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(FALLING, FALL_VELOCITY));
        f.player.checkManager.getSimulationProcessor().getLastMovementTime().add(System.nanoTime() - 6_000_000_000L);
        return f;
    }

    /** A loaded client standing on the floor at {@link #STANDING}, its next travel starting from {@code velocity}. */
    private static JavaTickFixture groundedPlayer(Vec3 velocity) throws Exception {
        return groundedPlayer(ClientVersion.V_26_3, velocity);
    }

    private static JavaTickFixture groundedPlayer(ClientVersion version, Vec3 velocity) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(STANDING, velocity);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(STANDING, velocity));
        f.player.packetStateData.playerLoadedIntoLevel = true;
        return f;
    }

    /** The server's SET_HEALTH of 0, which the client handles before its next tick. */
    static void die(JavaTickFixture f) {
        var packet = new ClientboundSetHealth(0.0F, 20, 5.0F);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_HEALTH, packet, false);
        new PacketPlayerRespawn().onSetHealth(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().isDead);
        assertFalse(f.player.compensatedEntities.getSelf().actionAlive);
    }

    /** The server's respawn, not yet answered by the client. */
    private static void respawn(JavaTickFixture f) {
        respawn(f, 0, f.player.compensatedWorld.getLastClientboundDimension().dimension());
    }

    static void respawn(JavaTickFixture f, int dataToKeep, String dimension) {
        var spawnInfo = new PlayerSpawnInfo(
                ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:the_end"),
                dimension,
                GameMode.SURVIVAL);
        var packet = new ClientboundRespawn(spawnInfo, (byte) dataToKeep);
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.RESPAWN, packet, false);
        new PacketPlayerRespawn().onRespawn(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    /** The server's teleport placing the respawned player, not yet answered; its id. */
    private static int placeAt(JavaTickFixture f, Vec3 target) {
        return placeAt(f, target, Set.of());
    }

    private static int placeAt(JavaTickFixture f, Vec3 target, Set<Relative> relatives) {
        int id = 1000;
        var packet = new ClientboundPlayerPosition(
                id, new Vec3d(target.x, target.y, target.z), new Vec3d(0, 0, 0), 0, 0, relatives);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, packet, false);
        new PacketServerTeleport().onPlayerPosition(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        return id;
    }

    /** The vanilla client handles every sent packet in order, accepting each teleport where it puts it. */
    private static void acceptInOrder(JavaTickFixture f) {
        SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
        TeleportData pending;
        while ((pending = teleports.pendingTeleports.peek()) != null) {
            f.pongThrough(pending.getTransaction());
            Vec3 target = pending.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    pending.getTeleportId(), new Vec3d(target.x, target.y, target.z), 0, 0);
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
            assertTrue(teleports.pendingTeleports.peek() != pending, "not accepted: " + target);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
