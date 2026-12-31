package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JavaClientTickTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final RelativeFlag KEEP_DELTA = new RelativeFlag(
            RelativeFlag.DELTA_X.getMask() | RelativeFlag.DELTA_Y.getMask() | RelativeFlag.DELTA_Z.getMask());
    private static final Set<Relative> ALL_DELTAS = Set.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z);
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);

    @Test
    void aTickWithoutPositionAfterAFarTeleportIsTestedInPlace() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.input(NONE);
            f.tick(STANDING, true);

            Vec3 far = new Vec3(1_000_000.5, FLOOR_Y, 1_000_000.5);
            f.teleport(far, new RelativeFlag(0));
            assertTimeout(Duration.ofSeconds(60), f::tickEnd);

            assertEquals(far.z, f.player.z, 1.0E-9);
            assertEquals(0, f.player.checkManager.getCheck(OffsetHandler.class).violations);
        }
    }

    private static PacketReceiveEvent<Opaque> tickEnd(JavaTickFixture f, boolean synthetic) {
        var event = new PacketReceiveEvent<>(
                f.fixture.user,
                ConnectionPhase.PLAY,
                ServerboundPackets.CLIENT_TICK_END,
                ServerboundPackets.CLIENT_TICK_END.opaqueValue(),
                synthetic);
        CheckManagerListener.processClientTickEndReceive(event, f.player);
        return event;
    }

    @Test
    void aVelocityKeptThroughARelativeDeltaTeleportMovesTheNextTick() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.input(NONE);
            f.tick(STANDING, true);

            f.pongThrough(f.velocity(new Vec3(0, 0.5, 0)));
            f.teleport(new Vec3(0.5, FLOOR_Y + 2, 0.5), KEEP_DELTA);

            assertExact(f.tick(new Vec3(0.5, FLOOR_Y + 2.5, 0.5), false));
            assertEquals(0, f.player.checkManager.getKnockbackHandler().violations);
        }
    }

    @Test
    void aVelocityKeptThroughATeleportAddingDeltaMovesByTheirSum() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.teleport(STANDING, new RelativeFlag(0));
            f.input(NONE);
            f.tick(STANDING, true);

            f.pongThrough(f.velocity(new Vec3(0, 0.5, 0)));
            // PositionMoveRotation#calculateAbsolute adds the packet delta to the motion the client already holds.
            f.playerPosition(new Vec3(0.5, FLOOR_Y + 2, 0.5), new Vec3(0, 0.2, 0), ALL_DELTAS);

            assertExact(f.tick(new Vec3(0.5, FLOOR_Y + 2.7, 0.5), false));
            assertEquals(0, f.player.checkManager.getKnockbackHandler().violations);
        }
    }

    @Test
    void anExplosionKeptThroughATeleportAddingDeltaGetsTheDeltaOnce() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(STANDING, Vec3.ZERO);
            f.teleport(STANDING, new RelativeFlag(0));
            f.input(NONE);
            f.tick(STANDING, true);

            f.explosion(new Vec3(0, 0.5, 0));
            f.playerPosition(new Vec3(0.5, FLOOR_Y + 2, 0.5), new Vec3(0, 0.2, 0), ALL_DELTAS);

            // The knockback adds to the standing tick's gravity, -0.08 * 0.98F.
            double rise = -0.08 * 0.98F + 0.5 + 0.2;
            assertExact(f.tick(new Vec3(0.5, FLOOR_Y + 2 + rise, 0.5), false));
            assertEquals(0, f.player.checkManager.getExplosionHandler().violations);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_1"})
    void aBlockAckAfterATeleportLeavesA26_1ClientWhereItIs(ClientVersion version) throws Exception {
        assertEquals(3.5, xAfterABlockAckFollowingATeleport(version), 0);
    }

    @Test
    void aBlockAckAfterATeleportSnapsBackA1_21_11Client() throws Exception {
        assertEquals(STANDING.x, xAfterABlockAckFollowingATeleport(ClientVersion.V_1_21_11), 0);
    }

    private static double xAfterABlockAckFollowingATeleport(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.place(STANDING, Vec3.ZERO);
            f.input(NONE);
            f.tick(STANDING, true);
            CompensatedWorld world = f.player.compensatedWorld;
            BlockPos broken = new BlockPos(3, FLOOR_Y, 0);
            world.updateBlock(broken, BlockIds.STONE.defaultState());

            world.advanceClientPredictionSequence(1);
            world.startPredicting();
            world.updateBlock(broken, BlockIds.AIR.defaultState());
            world.stopPredicting(1);
            // BlockStatePredictionHandler#onTeleport records the sequence; the ack for it restores no position.
            Vec3 inside = new Vec3(3.5, FLOOR_Y, 0.5);
            f.teleport(inside, new RelativeFlag(0));
            world.handlePredictionConfirmation(1);
            f.pongThrough(f.player.lastTransactionSent.get());

            assertEquals(BlockIds.STONE.defaultState(), world.getBlockStateIdAt(broken));
            return f.player.x;
        }
    }

    @Test
    void aDeathEventForThePlayerLeavesItAlive() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, STANDING.add(3, 0, 0), 0, 0, 0);

            entityEvent(f, f.player.entityID, 3);
            entityEvent(f, 100, 3);
            f.pongThrough(f.player.lastTransactionSent.get());

            assertFalse(f.player.compensatedEntities.getSelf().isDead);
            assertTrue(f.player.compensatedEntities.getEntity(100).isDead);
        }
    }

    private static void entityEvent(JavaTickFixture f, int entityId, int status) {
        var packet = new ClientboundEntityEvent(entityId, (byte) status);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_EVENT, packet, false);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
