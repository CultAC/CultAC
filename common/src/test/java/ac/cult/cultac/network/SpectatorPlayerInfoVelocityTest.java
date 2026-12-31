package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.PacketPlayerAbilities;
import ac.cult.cultac.events.packets.listeners.PlayerInfoListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerAbilities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerInfoUpdate;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.math.Vec3;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * ClientPacketListener#applyPlayerInfoUpdate calls LocalPlayer#onGameModeChanged when the local player's own PlayerInfo
 * changes mode, and a change to spectator zeroes deltaMovement.Y. A game_event sets the mode without it.
 */
class SpectatorPlayerInfoVelocityTest {
    /** The killing hit's set_entity_motion, sent just before the player is made a spectator. */
    private static final Vec3 KNOCKBACK = new Vec3(0.1746932796191174, 0.36080083012879194, -0.3547579808337912);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final int BOAT = 979;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void theMoveAfterTheOwnPlayerInfoSpectatorUpdateKeepsOnlyTheHorizontalKnockback() throws Exception {
        try (var f = standing()) {
            f.velocity(KNOCKBACK);
            abilities(f);
            ownMode(f, GameMode.SPECTATOR);
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult result = f.tick(START.add(KNOCKBACK.x, 0, KNOCKBACK.z), false);
            assertTrue(result.getOffset() < 1.0E-5, describe(result));
            assertEquals(0.0, antiKb(f), describe(result));
        }
    }

    @Test
    void aKnockbackSentAfterTheSpectatorUpdateKeepsItsVerticalPart() throws Exception {
        try (var f = standing()) {
            abilities(f);
            ownMode(f, GameMode.SPECTATOR);
            f.velocity(KNOCKBACK);
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult result = f.tick(START.add(KNOCKBACK.x, 0, KNOCKBACK.z), false);
            assertTrue(antiKb(f) > 0, describe(result));
        }
    }

    @Test
    void withoutTheOwnPlayerInfoUpdateTheKnockbackKeepsItsVerticalPart() throws Exception {
        try (var f = standing()) {
            f.velocity(KNOCKBACK);
            abilities(f);
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult result = f.tick(START.add(KNOCKBACK.x, 0, KNOCKBACK.z), false);
            assertTrue(antiKb(f) > 0, describe(result));
        }
    }

    @Test
    void anotherPlayersSpectatorUpdateKeepsTheVerticalKnockback() throws Exception {
        try (var f = standing()) {
            f.addRemotePlayer(100, START.add(3, 0, 0), GameMode.SURVIVAL);
            f.velocity(KNOCKBACK);
            abilities(f);
            remoteMode(f, f.player.compensatedEntities.getEntity(100), GameMode.SPECTATOR);
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult result = f.tick(START.add(KNOCKBACK.x, 0, KNOCKBACK.z), false);
            assertTrue(antiKb(f) > 0, describe(result));
        }
    }

    /** The update can reach the client before the confirm of a knockback the server sent ahead of it. */
    @Test
    void aKnockbackConfirmedAfterTheResetStillLosesItsVerticalPart() throws Exception {
        try (var f = standing()) {
            abilities(f);
            f.velocity(KNOCKBACK);
            long update = f.player.nextImpulseSequence();
            f.player.checkManager.getSimulationProcessor().applyPlayerInfoSpectatorReset(update);
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult result = f.tick(START.add(KNOCKBACK.x, 0, KNOCKBACK.z), false);
            assertTrue(result.getOffset() < 1.0E-5, describe(result));
            assertEquals(0.0, antiKb(f), describe(result));
        }
    }

    @Test
    void aKnockbackSentAfterTheUpdateAndConfirmedAfterTheResetKeepsItsVerticalPart() throws Exception {
        try (var f = standing()) {
            abilities(f);
            long update = f.player.nextImpulseSequence();
            f.velocity(KNOCKBACK);
            f.player.checkManager.getSimulationProcessor().applyPlayerInfoSpectatorReset(update);
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult result = f.tick(START.add(KNOCKBACK.x, 0, KNOCKBACK.z), false);
            assertTrue(antiKb(f) > 0, describe(result));
        }
    }

    /** Only the newest impulse holds a handler slot when the update is written; an older one confirms later. */
    @Test
    void anOlderKnockbackConfirmedAfterTheResetLosesItsVerticalPart() throws Exception {
        try (var f = standing()) {
            var handler = f.player.checkManager.getKnockbackHandler();
            f.velocity(KNOCKBACK);
            var older = handler.oldestUnproven();
            f.velocity(new Vec3(0.02, 0.1, -0.03));
            handler.resetVerticalBefore(f.player.nextImpulseSequence());
            f.pongThrough(f.player.lastTransactionSent.get());

            assertEquals(0.0, older.getVel().y);
        }
    }

    @Test
    void anExplosionConfirmedAfterTheResetLosesItsVerticalPart() throws Exception {
        try (var f = standing()) {
            var handler = f.player.checkManager.getExplosionHandler();
            f.explode(new Vec3(0.2, 0.3, -0.1));
            var explosion = handler.oldestUnproven();
            assertNotNull(explosion, "the explosion awaits its proof");
            handler.resetVerticalBefore(f.player.nextImpulseSequence());
            f.pongThrough(f.player.lastTransactionSent.get());

            assertEquals(new Vec3(0.2, 0.0, -0.1), explosion.getVel());
        }
    }

    @Test
    void anExplosionSentAfterTheUpdateKeepsItsVerticalPart() throws Exception {
        try (var f = standing()) {
            var handler = f.player.checkManager.getExplosionHandler();
            long update = f.player.nextImpulseSequence();
            f.explode(new Vec3(0.2, 0.3, -0.1));
            var explosion = handler.oldestUnproven();
            handler.resetVerticalBefore(update);
            f.pongThrough(f.player.lastTransactionSent.get());

            assertEquals(new Vec3(0.2, 0.3, -0.1), explosion.getVel());
        }
    }

    /** The update writes the passenger's deltaMovement; the vehicle's motion keeps its Y. */
    @Test
    void aRidingPlayerKeepsItsVehiclesVerticalVelocity() throws Exception {
        try (var f = standing()) {
            Vec3 vehicleVelocity = new Vec3(0.12, -0.04, 0.08);
            f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, START, 0, 0, 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            var self = f.player.compensatedEntities.getSelf();
            assertNotNull(self.getRiding(), "the player rides the boat");
            self.getRiding().deltaMovement = vehicleVelocity;
            self.deltaMovement = KNOCKBACK;
            f.player.checkManager.getSimulationProcessor().seedVehicleStartingVelocity(vehicleVelocity);

            ownMode(f, GameMode.SPECTATOR);
            f.pongThrough(f.player.lastTransactionSent.get());

            assertEquals(
                    Set.of(vehicleVelocity),
                    Set.copyOf(f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels()));
            assertEquals(vehicleVelocity, self.getRiding().deltaMovement);
            assertEquals(0.0, self.deltaMovement.y);
        }
    }

    @Test
    void aClientOlderThan1_21_11KeepsTheVerticalKnockback() throws Exception {
        try (var f = standing(new JavaTickFixture(ProtocolVersion.V1_21_4, ClientVersion.V_1_21_4))) {
            f.velocity(KNOCKBACK);
            abilities(f);
            ownMode(f, GameMode.SPECTATOR);
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult result = f.tick(START.add(KNOCKBACK.x, 0, KNOCKBACK.z), false);
            assertTrue(antiKb(f) > 0, describe(result));
        }
    }

    @Test
    void anUpdateWithoutALocalPlayerKeepsTheVerticalKnockback() throws Exception {
        try (var f = standing()) {
            f.velocity(KNOCKBACK);
            abilities(f);
            f.player.packetStateData.javaLocalPlayerPresent = false;
            ownMode(f, GameMode.SPECTATOR);
            f.player.packetStateData.javaLocalPlayerPresent = true;
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult result = f.tick(START.add(KNOCKBACK.x, 0, KNOCKBACK.z), false);
            assertTrue(antiKb(f) > 0, describe(result));
        }
    }

    /** A 26.3 survival player resting on the floor, listed in its own PlayerInfo. */
    private static JavaTickFixture standing() throws Exception {
        return standing(new JavaTickFixture());
    }

    private static JavaTickFixture standing(JavaTickFixture f) {
        f.player.packetStateData.javaLocalPlayerPresent = true;
        f.place(START, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        ownMode(f, GameMode.SURVIVAL);
        f.input(NONE);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static void ownMode(JavaTickFixture f, GameMode mode) {
        var actions = mode == GameMode.SURVIVAL
                ? EnumSet.of(
                        ClientboundPlayerInfoUpdate.Action.ADD_PLAYER,
                        ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE)
                : EnumSet.of(ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE);
        send(f, new ClientboundPlayerInfoUpdate(
                actions, List.of(new ClientboundPlayerInfoUpdate.Entry(f.player.playerUUID, mode, Map.of()))));
    }

    private static void remoteMode(JavaTickFixture f, PacketEntity remote, GameMode mode) {
        var profile = ((PacketEntityPlayer) remote).profile;
        send(f, new ClientboundPlayerInfoUpdate(
                EnumSet.of(ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE),
                List.of(new ClientboundPlayerInfoUpdate.Entry(profile, mode, Map.of()))));
    }

    private static void send(JavaTickFixture f, ClientboundPlayerInfoUpdate packet) {
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_INFO_UPDATE, packet, false);
        new PlayerInfoListener().onPlayerInfoUpdate(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    /** The death burst's player_abilities flags 7: invulnerable, flying and allowed to fly. */
    private static void abilities(JavaTickFixture f) {
        var packet = new ClientboundPlayerAbilities(true, true, true, false, 0.05F, 0.1F);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_ABILITIES, packet, false);
        f.player.checkManager.getListener(PacketPlayerAbilities.class).onPlayerAbilities(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    private static double antiKb(JavaTickFixture f) {
        return f.player.checkManager.getKnockbackHandler().violations;
    }
}
