package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.latency.CompensatedCooldown;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/**
 * ClientPacketListener#handleRespawn builds a new LocalPlayer. With KEEP_ENTITY_DATA it copies the old player's
 * synchronized data, pose and shared and living flags included; everything held on the player object itself, like
 * ItemCooldowns and autoSpinAttackTicks, starts fresh.
 */
class JavaRespawnKeptStateTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, -4.5);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    /** The recorded set_entity_motion. */
    private static final Vec3 KNOCKBACK = new Vec3(0.025941524751266654, 0.36080083012879194, -0.46755783434047493);
    private static final int KEEP_ALL =
            ClientboundRespawn.KEEP_ATTRIBUTE_MODIFIERS | ClientboundRespawn.KEEP_ENTITY_DATA;
    // LivingEntity#updateFallFlyingMovement at yaw and pitch zero. The floor clips the descent from rest.
    private static final Vec3 TOUCHDOWN = START.add(0, 0, 0.08 * 0.25 * 0.1 * 0.9 * 0.99F);
    // aiStep discards that sub-.003 horizontal carry before jumpFromGround adds the sprint push.
    private static final Vec3 GLIDE_JUMP = new Vec3(0, (0.42F - 0.08 * 0.25) * 0.98F, 0.2 * 0.99F);

    @ParameterizedTest
    @ValueSource(ints = {0, KEEP_ALL})
    void onlyTheRespawnProofClearsTheOldPlayersGround(int keep) throws Exception {
        try (var f = landedPlayer()) {
            var oldSelf = f.player.compensatedEntities.getSelf();
            DeadPlayerSetbackTest.respawn(
                    f, keep, f.player.compensatedWorld.getLastClientboundDimension().dimension());
            int trailing = f.player.lastTransactionSent.get();
            f.pongThrough(trailing - 1);
            assertSame(oldSelf, f.player.compensatedEntities.getSelf());
            assertTrue(f.player.onGround);
            f.pongThrough(trailing);
            assertNotSame(oldSelf, f.player.compensatedEntities.getSelf());
            assertFalse(f.player.onGround);
        }
    }

    @Test
    void anOrdinaryTeleportLeavesTheGroundedGlideStartIllegal() throws Exception {
        try (var f = landedPlayer()) {
            f.playerPosition(START, Vec3.ZERO, Set.of());
            equipGlider(f);
            assertTrue(f.player.onGround);
            assertTrue(glideCancelled(f));
            assertFalse(f.player.isGliding);
        }
    }

    @Test
    void aGroundedGlideBeforeTheRespawnProofIsRejected() throws Exception {
        try (var f = landedPlayer()) {
            equipGlider(f);
            DeadPlayerSetbackTest.respawn(
                    f, KEEP_ALL, f.player.compensatedWorld.getLastClientboundDimension().dimension());
            assertTrue(glideCancelled(f));
            assertFalse(f.player.isGliding);
        }
    }

    @Test
    void aFreshPlayerStillNeedsAGlider() throws Exception {
        try (var f = landedPlayer()) {
            loadFromGround(f, 0);
            assertFalse(f.player.onGround);
            assertTrue(glideCancelled(f));
            assertFalse(f.player.isGliding);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, KEEP_ALL})
    void aGlideStartedBeforeFirstTravelTransformsTheNextJump(int keep) throws Exception {
        try (var f = landedPlayer()) {
            glideOntoFloor(f, keep);
            queueSharedFlags(f, (byte) 8);
            assertTrue(f.player.isGliding);
            PredictionResult jump = f.tick(TOUCHDOWN.add(GLIDE_JUMP), false);
            assertTrue(exact(jump), describe(jump));

            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.isGliding);
            f.input(NONE);
            f.command(PlayerCommandAction.STOP_SPRINTING);
            PredictionResult carry = f.tick(TOUCHDOWN.add(GLIDE_JUMP).add(GLIDE_JUMP), false);
            assertTrue(exact(carry), describe(carry));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.0011, 0.0011})
    void aRiseOutsideTheGlideJumpBoundsIsRejected(double excess) throws Exception {
        try (var f = landedPlayer()) {
            glideOntoFloor(f, KEEP_ALL);
            JavaTickFixture.assertRejected(f.tick(TOUCHDOWN.add(GLIDE_JUMP).add(0, excess, 0), false), "Elytra");
        }
    }

    private static JavaTickFixture landedPlayer() throws Exception {
        var f = fixture(new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11));
        f.input(NONE);
        f.place(START.add(0, 0.05, 0), GROUNDED);
        PredictionResult landed = f.tick(START, true);
        assertTrue(exact(landed), describe(landed));
        assertTrue(f.player.onGround);
        return f;
    }

    private static void loadFromGround(JavaTickFixture f, int keep) {
        respawn(f, keep);
        f.playerPosition(START, Vec3.ZERO, Set.of());
        f.tickEnd();
        var packet = ServerboundPackets.PLAYER_LOADED.opaqueValue();
        f.listener.onPlayerLoaded(f.event(ServerboundPackets.PLAYER_LOADED, packet), f.player, packet);
    }

    private static void equipGlider(JavaTickFixture f) {
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.SLOT_CHESTPLATE, OfflineCultTestBootstrap.item("minecraft:elytra"));
    }

    private static boolean glideCancelled(JavaTickFixture f) {
        var packet = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_FLYING_WITH_ELYTRA, 0);
        var event = f.event(ServerboundPackets.PLAYER_COMMAND, packet);
        new PacketEntityAction().onPlayerCommand(event, f.player, packet);
        return event.isCancelled();
    }

    private static void glideOntoFloor(JavaTickFixture f, int keep) {
        loadFromGround(f, keep);
        equipGlider(f);
        assertFalse(glideCancelled(f));
        assertTrue(f.player.isGliding);
        f.input(new ServerboundPlayerInput(true, false, false, false, true, false, true));
        f.command(PlayerCommandAction.START_SPRINTING);
        PredictionResult first = f.tick(TOUCHDOWN, true);
        assertTrue(exact(first), describe(first));
        assertTrue(f.player.onGround);
    }

    /**
     * A player gliding into a portal keeps the FALL_FLYING pose. Once the server clears fall flying,
     * LivingEntity#isVisuallySwimming makes LocalPlayer#isMovingSlowly crawl until Player#updatePlayerPose
     * stands it up at the end of the first tick.
     */
    @Test
    void aKeptGlidingPoseWithoutFallFlyingCrawlsTheFirstTick() throws Exception {
        try (var f = fixture()) {
            f.player.isGliding = true;
            f.player.refreshPlayerPose();
            assertEquals(Pose.FALL_FLYING, f.player.pose);

            respawn(f, KEEP_ALL);
            assertEquals(Pose.FALL_FLYING, f.player.pose);
            queueSharedFlags(f, (byte) 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(f.player.isGliding);
            load(f);

            double input = ClientMoveInput.of(f, FORWARD, 0.3F, 0.02F, 0.0F).z;
            PredictionResult result = f.tick(START.add(0, 0, input), true);
            assertTrue(exact(result), describe(result));
            assertEquals(Pose.STANDING, f.player.pose);
        }
    }

    @Test
    void aRespawnWithoutKeptDataStartsStanding() throws Exception {
        try (var f = fixture()) {
            f.player.isGliding = true;
            f.player.refreshPlayerPose();

            respawn(f, 0);
            assertFalse(f.player.isGliding);
            assertEquals(Pose.STANDING, f.player.pose);
        }
    }

    /** A player killed mid-riptide gets no living-flags update: the server's new player already has default flags. */
    @Test
    void aDeathRespawnDropsTheRiptidePoseAndSpin() throws Exception {
        try (var f = fixture()) {
            spin(f);
            respawn(f, 0);
            assertFalse(f.player.isRiptidePose);
            assertEquals(0, f.player.riptideSpinAttackTicks);
            assertFalse(f.player.riptideSpinCertain);
            assertEquals(Pose.STANDING, f.player.pose);
        }
    }

    @Test
    void aKeptDataRespawnKeepsTheRiptideFlagButNotTheSpin() throws Exception {
        try (var f = fixture()) {
            spin(f);
            respawn(f, KEEP_ALL);
            assertTrue(f.player.isRiptidePose);
            assertEquals(0, f.player.riptideSpinAttackTicks);
            assertFalse(f.player.riptideSpinCertain);
            assertEquals(Pose.SPIN_ATTACK, f.player.pose);
        }
    }

    /** LivingEntity only checks the bed on the server; the copied sleeping position keeps the client asleep. */
    @Test
    void sleepingSurvivesOnlyARespawnKeepingEntityData() throws Exception {
        try (var kept = fixture();
                var reset = fixture()) {
            kept.player.isInBed = true;
            respawn(kept, KEEP_ALL);
            assertTrue(kept.player.isInBed);

            reset.player.isInBed = true;
            respawn(reset, 0);
            assertFalse(reset.player.isInBed);
        }
    }

    @Test
    void aRespawnClearsItemCooldowns() throws Exception {
        try (var f = fixture()) {
            var pearl = OfflineCultTestBootstrap.item("minecraft:ender_pearl", 1);
            CompensatedCooldown cooldowns = f.player.checkManager.getCompensatedCooldown();
            cooldowns.addCooldown(CompensatedCooldown.group(pearl), 20, f.player.lastTransactionReceived.get());
            cooldowns.addPossibleCooldown("minecraft:chorus_fruit", 20);
            assertTrue(cooldowns.hasItem(pearl));

            respawn(f, KEEP_ALL);
            assertFalse(cooldowns.hasItem(pearl));
            assertFalse(cooldowns.possiblyHasItem(OfflineCultTestBootstrap.item("minecraft:chorus_fruit", 1)));
        }
    }

    /**
     * A recorded change of dimension: the knockback of a hit is handled together with the respawn behind it, before the
     * old LocalPlayer ticks again. LocalPlayer#tick waits for the level to load, so the first move is that velocity.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aVelocityHandledBeforeAKeptDataRespawnMovesTheFirstLoadedTick(ClientVersion client) throws Exception {
        try (var f = fixture(client)) {
            f.velocity(KNOCKBACK);
            loadAfterRespawn(f, KEEP_ALL);

            PredictionResult first = f.tick(START.add(KNOCKBACK), false);
            assertTrue(exact(first), describe(first));
            PredictionResult second = f.tick(START.add(KNOCKBACK).add(afterAirTick(KNOCKBACK)), false);
            assertTrue(exact(second), describe(second));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().getViolations());
        }
    }

    /** ClientPacketListener#handleExplosion adds its knockback to the delta movement the respawn copies. */
    @Test
    void anExplosionHandledBeforeAKeptDataRespawnMovesTheFirstLoadedTick() throws Exception {
        try (var f = fixture()) {
            f.input(NONE);
            f.explode(KNOCKBACK);
            loadAfterRespawn(f, KEEP_ALL);

            PredictionResult first = f.tick(START.add(GROUNDED).add(KNOCKBACK), false);
            assertTrue(exact(first), describe(first));
        }
    }

    @Test
    void ignoringAVelocityHandledBeforeAKeptDataRespawnFlags() throws Exception {
        try (var f = fixture()) {
            f.input(NONE);
            f.velocity(KNOCKBACK);
            loadAfterRespawn(f, KEEP_ALL);

            f.tick(START, true);
            assertTrue(f.player.checkManager.getKnockbackHandler().getViolations() > 0.0);
        }
    }

    /** Without KEEP_ENTITY_DATA the new LocalPlayer starts at rest. */
    @Test
    void aRespawnWithoutKeptDataDropsAVelocity() throws Exception {
        try (var f = fixture()) {
            f.input(NONE);
            f.velocity(KNOCKBACK);
            loadAfterRespawn(f, 0);

            PredictionResult moved = f.tick(START.add(KNOCKBACK), false);
            assertFalse(exact(moved), describe(moved));
        }
    }

    /**
     * The new LocalPlayer takes over lastSentInput with KEEP_ENTITY_DATA, so a jump key held through the respawn is not
     * reported again and still jumps.
     */
    @Test
    void aJumpKeyHeldThroughAKeptDataRespawnJumps() throws Exception {
        try (var f = fixture()) {
            f.input(JUMP);
            loadAfterRespawn(f, KEEP_ALL);

            PredictionResult landed = f.tick(START, true);
            assertTrue(exact(landed), describe(landed));
            PredictionResult jumped = f.tick(START.add(0.0, 0.42F, 0.0), false);
            assertTrue(exact(jumped), describe(jumped));
        }
    }

    /** Without KEEP_ENTITY_DATA lastSentInput starts empty: a held key is reported again before it jumps. */
    @Test
    void aJumpNotReportedAfterARespawnWithoutKeptDataFlags() throws Exception {
        try (var f = fixture()) {
            f.input(JUMP);
            loadAfterRespawn(f, 0);

            PredictionResult landed = f.tick(START, true);
            assertTrue(exact(landed), describe(landed));
            PredictionResult jumped = f.tick(START.add(0.0, 0.42F, 0.0), false);
            assertFalse(exact(jumped), describe(jumped));
        }
    }

    /** A respawn sent right behind the last packets, and the ticks LocalPlayer#tick skips until the level has loaded. */
    private static void loadAfterRespawn(JavaTickFixture f, int dataToKeep) {
        respawn(f, dataToKeep);
        f.playerPosition(START, Vec3.ZERO, Set.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z));
        for (int tick = 0; tick < 3; tick++) f.tickEnd();
        f.player.packetStateData.playerLoadedIntoLevel = true;
    }

    private static Vec3 afterAirTick(Vec3 move) {
        return new Vec3(move.x * 0.91F, (move.y - 0.08) * 0.98F, move.z * 0.91F);
    }

    private static JavaTickFixture fixture() throws Exception {
        return fixture(new JavaTickFixture());
    }

    private static JavaTickFixture fixture(ClientVersion client) throws Exception {
        JavaTickFixture f = fixture(new JavaTickFixture(ProtocolVersion.of(client.getProtocolVersion()), client));
        f.input(NONE);
        return f;
    }

    private static JavaTickFixture fixture(JavaTickFixture f) {
        f.player.entityID = 7;
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(START, GROUNDED);
        f.input(FORWARD);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static void spin(JavaTickFixture f) {
        f.player.isRiptidePose = true;
        f.player.riptideSpinAttackTicks = 15;
        f.player.riptideSpinCertain = true;
        f.player.refreshPlayerPose();
        assertEquals(Pose.SPIN_ATTACK, f.player.pose);
    }

    /** A respawn into the same dimension, answered by the client. */
    private static void respawn(JavaTickFixture f, int dataToKeep) {
        DeadPlayerSetbackTest.respawn(
                f, dataToKeep, f.player.compensatedWorld.getLastClientboundDimension().dimension());
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** The server places the respawned player, keeping its velocity, and the client finishes loading. */
    private static void load(JavaTickFixture f) {
        f.playerPosition(START, Vec3.ZERO, Set.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z));
        f.player.packetStateData.playerLoadedIntoLevel = true;
    }

    private static void queueSharedFlags(JavaTickFixture f, byte flags) {
        CultPlayer player = f.player;
        var packet = new EntityMetadata(
                player.entityID,
                List.of(new EntityMetadata.Entry(
                        WatchableIndexUtil.ENTITY_SHARED_FLAGS, flags, ByteBuffer.allocate(0))));
        var event = new PacketSendEvent<>(player.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        new PacketSelfMetadataListener().onSetEntityData(event, player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }
}
