package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySelf;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

/** A dead client sends no movement, and a respawn places a new player. */
class DeadPlayerSetbackTest {
    private static final Vec3 FALLING = new Vec3(.5, JavaTickFixture.FLOOR_Y + 3, .5);
    private static final Vec3 FALL_VELOCITY = new Vec3(0, -.5, 0);
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final Vec3 SPAWN = new Vec3(4.5, JavaTickFixture.FLOOR_Y, 4.5);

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

    /**
     * ClientPacketListener#handleLogin replaces the LocalPlayer with one at full health, so lethal health sent before
     * the LOGIN dies with the old player even when the client answers it after the LOGIN was sent.
     */
    @Test
    void healthSentBeforeALoginDiesWithTheOldPlayer() throws Exception {
        try (var f = fallingPlayer()) {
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
        try (var f = groundedPlayer()) {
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

    private static JavaTickFixture groundedPlayer() throws Exception {
        var f = new JavaTickFixture();
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(STANDING, Vec3.ZERO);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(STANDING, Vec3.ZERO));
        f.player.packetStateData.playerLoadedIntoLevel = true;
        return f;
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
