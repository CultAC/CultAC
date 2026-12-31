package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHook;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * FishingHook#pullEntity adds 0.1 of the owner's position less the hook's to the hooked player's delta movement. A
 * flying hook moves by its own delta movement every client tick (0.03 gravity first, 0.92 inertia after); one that
 * gains a hooked entity stops, and only its next tick sets it on that entity's Entity#getY(0.8).
 */
class JavaFishingHookPullTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final int OWNER = 100;
    private static final int HOOK = 101;
    private static final byte PULL = 31;
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    private static final Vec3 OWNER_AT = new Vec3(3.5, FLOOR_Y, 0.5);
    private static final Vec3 HOOK_AT = new Vec3(0.5, FLOOR_Y + 2.0, -1.5);
    private static final Vec3 HOOK_VELOCITY = new Vec3(0.1, 0.03, 0.2);
    // Two flight ticks: (0.1, 0, 0.2), then (0.092, -0.03, 0.184); 0.1 of OWNER_AT less that hook, horizontally.
    private static final Vec3 PULL_FROM_THE_FLOWN_HOOK =
            new Vec3(0.1 * (3.5 - (0.5 + 0.1 + 0.092)), 0.0, 0.1 * (0.5 - (-1.5 + 0.2 + 0.184)));
    // Its box reaches the block at z -1 from its first tick; its own block stays z -2.
    private static final Vec3 EDGE_AT = new Vec3(0.5, FLOOR_Y + 2.0, -1.1);
    // Z then X: the axis-wise move passes the corner of the block at (1, -2), which the diagonal ray crosses.
    private static final Vec3 CORNER_AT = new Vec3(0.8, FLOOR_Y + 2.0, -1.4);
    private static final Vec3 CORNER_VELOCITY = new Vec3(0.5, 0.03, 0.6);
    // 0.1 of OWNER_AT less the player's Entity#getY(0.8) point, horizontally: the pull of a hook set on the player.
    private static final Vec3 PULL_FROM_THE_PLAYER = new Vec3(0.1 * (3.5 - 0.5), 0.0, 0.0);

    enum Client {
        V_1_21_11(ProtocolVersion.V26_3, ClientVersion.V_1_21_11),
        V_26_1(ProtocolVersion.V26_3, ClientVersion.V_26_1),
        V_26_2(ProtocolVersion.V26_3, ClientVersion.V_26_2),
        V_26_3(ProtocolVersion.V26_3, ClientVersion.V_26_3),
        V_26_4(ProtocolVersion.V26_3, ClientVersion.V_26_4);

        final ProtocolVersion protocol;
        final ClientVersion client;

        Client(ProtocolVersion protocol, ClientVersion client) {
            this.protocol = protocol;
            this.client = client;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPullHandledWithTheHookingPullsFromWhereTheHookFlew(Client client) throws Exception {
        try (var f = flown(client)) {
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aMoveBeyondThePullFromTheFlownHookFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK).add(0.0, 0.0, 0.1), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPullAfterTheHookReachedThePlayerPullsFromThePlayer(Client client) throws Exception {
        try (var f = flown(client)) {
            hook(f, f.player.entityID);
            for (int tick = 0; tick < 2; tick++) assertTrue(exact(f.tick(STANDING, true)));
            pull(f);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPullOfAHookOnAnotherEntityFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            hook(f, OWNER);
            pull(f);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookingWithoutThePullFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            hook(f, f.player.entityID);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void onePullMovesTheClientOnce(Client client) throws Exception {
        try (var f = flown(client)) {
            hook(f, f.player.entityID);
            pull(f);
            Vec3 pulled = STANDING.add(PULL_FROM_THE_FLOWN_HOOK);
            assertTrue(exact(f.tick(pulled, true)));
            assertFlags(f.tick(pulled.add(PULL_FROM_THE_FLOWN_HOOK), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPositionUpdateInFlightCarriesTheFlightIntoItsTarget(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 target = hook.position.add(0.3, 0.3, 0.1);
            positionSync(f, target);
            hook.interpolateTo(target);
            for (int tick = 0; tick < 4; tick++) {
                assertTrue(exact(f.tick(STANDING, true)));
                hook.tick();
                assertHookAt(f, hook);
            }
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(hook.pull()), true);
            assertTrue(exact(r), describe(r));
        }
    }

    /** Around the top of its flight the hook moves by less than 0.0032 blocks, and its target still moves with it. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookAtTheTopOfItsFlightCarriesItsSmallMoveIntoItsTarget(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 motion = new Vec3(0.001, 0.031, 0.001);
            f.entityMotion(HOOK, motion);
            f.pongThrough(f.player.lastTransactionSent.get());
            hook.delta = motion;
            Vec3 target = hook.position.add(0.3, 0.3, 0.1);
            positionSync(f, target);
            hook.interpolateTo(target);
            for (int tick = 0; tick < 4; tick++) {
                assertTrue(exact(f.tick(STANDING, true)));
                hook.tick();
                assertHookAt(f, hook);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aTargetTheFlightWouldPushIntoTheFloorStaysWhereItWasSent(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 target = new Vec3(hook.position.x + 0.2, FLOOR_Y + 0.02, hook.position.z + 0.2);
            positionSync(f, target);
            hook.interpolateTo(target);
            for (int tick = 0; tick < 2; tick++) {
                assertTrue(exact(f.tick(STANDING, true)));
                hook.tick();
                assertHookAt(f, hook);
            }
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(hook.pull()), true);
            assertTrue(exact(r), describe(r));
        }
    }

    /** The third step lands the hook on the target, whose move toward the floor checkCollision clips. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookTheLerpLandsOnAClippedTargetPullsFromThePlayer(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 target = new Vec3(hook.position.x + 0.2, FLOOR_Y + 0.02, hook.position.z + 0.2);
            positionSync(f, target);
            for (int tick = 0; tick < 3; tick++) assertTrue(exact(f.tick(STANDING, true)));
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aClippedHookPulledFromWhereItWouldHaveFlownFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 target = new Vec3(hook.position.x + 0.2, FLOOR_Y + 0.02, hook.position.z + 0.2);
            positionSync(f, target);
            hook.interpolateTo(target);
            for (int tick = 0; tick < 3; tick++) {
                assertTrue(exact(f.tick(STANDING, true)));
                hook.tick();
            }
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(hook.pull()), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aMotionUpdateInFlightTurnsTheFlight(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 motion = new Vec3(-0.15, 0.1, 0.05);
            f.entityMotion(HOOK, motion);
            f.pongThrough(f.player.lastTransactionSent.get());
            hook.delta = motion;
            for (int tick = 0; tick < 2; tick++) {
                assertTrue(exact(f.tick(STANDING, true)));
                hook.tick();
            }
            assertHookAt(f, hook);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(hook.pull()), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookThatMeetsABlockPullsFromThePlayer(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            stone(f, new BlockPos(0, FLOOR_Y + 2, -1));
            flown(f);
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookInWaterPullsFromThePlayer(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            f.water(new BlockPos(0, FLOOR_Y + 2, -2), new BlockPos(1, FLOOR_Y + 2, -1));
            flown(f);
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aFlownHookPullAfterABlockFlags(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            stone(f, new BlockPos(0, FLOOR_Y + 2, -1));
            flown(f);
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookingAndPullHeldPastTicksPullFromTheHookFlownMeanwhile(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            int held = heldHookingAndPull(f, hook);
            f.pongThrough(held);
            PredictionResult r = f.tick(STANDING.add(hook.pull()), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aMoveBeyondAHeldPullFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            int held = heldHookingAndPull(f, hook);
            f.pongThrough(held);
            assertFlags(f.tick(STANDING.add(hook.pull()).add(0.0, 0.0, 0.1), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHeldPullUsedBeforeItsPongFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            hookUnanswered(f, f.player.entityID);
            pullUnanswered(f);
            assertFlags(f.tick(STANDING.add(hook.afterTick().pull()), true));
        }
    }

    /** The axis-wise move passes the block's corner; only the ray along the delta before gravity meets it. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookWhoseRayMeetsABlockPullsFromThePlayer(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            stone(f, new BlockPos(1, FLOOR_Y + 2, -2));
            flown(f, CORNER_AT, CORNER_VELOCITY);
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aRayBlockedPullFromWhereTheHookWouldHaveFlownFlags(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            stone(f, new BlockPos(1, FLOOR_Y + 2, -2));
            flown(f, CORNER_AT, CORNER_VELOCITY);
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(ClientHook.flown(client, CORNER_AT, CORNER_VELOCITY).pull()), true));
        }
    }

    /** Entity#baseTick pushes a hook whose box reaches water in the next block, though its own block is dry. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookBrushingWaterPullsFromThePlayer(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            f.water(new BlockPos(0, FLOOR_Y + 2, -1), new BlockPos(0, FLOOR_Y + 2, -1));
            flown(f, EDGE_AT, HOOK_VELOCITY);
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookBrushingWaterPulledFromItsDryFlightFlags(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            f.water(new BlockPos(0, FLOOR_Y + 2, -1), new BlockPos(0, FLOOR_Y + 2, -1));
            flown(f, EDGE_AT, HOOK_VELOCITY);
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(ClientHook.flown(client, EDGE_AT, HOOK_VELOCITY).pull()), true));
        }
    }

    /** ClientPacketListener sets the hook's onGround from the packet; FishingHook#tick then skips its gravity. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aPositionOnGroundInFlightPullsFromThePlayer(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            positionSync(f, hook.position.add(0.3, 0.3, 0.1), true);
            assertTrue(exact(f.tick(STANDING, true)));
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPositionOnGroundPulledFromTheGravityFlightFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 target = hook.position.add(0.3, 0.3, 0.1);
            positionSync(f, target, true);
            hook.interpolateTo(target);
            assertTrue(exact(f.tick(STANDING, true)));
            hook.tick();
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(hook.pull()), true));
        }
    }

    /** A tick the engine cannot count leaves the lerp's step, and so where the target was carried, unknown. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aLerpStepNotCountedPullsFromThePlayer(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            positionSync(f, hook.position.add(0.3, 0.3, 0.1));
            hookEntity(f).onMovement(f.player, false);
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aLerpStepNotCountedPulledFromAFlownHookFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 target = hook.position.add(0.3, 0.3, 0.1);
            positionSync(f, target);
            hook.interpolateTo(target);
            hookEntity(f).onMovement(f.player, false);
            hook.tick();
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(hook.pull()), true));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aRidingHookPullsFromThePlayer(Client client) throws Exception {
        try (var f = flown(client)) {
            f.setPassengers(OWNER, List.of(HOOK));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(exact(f.tick(STANDING, true)));
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aRidingHookPulledFromItsFlightFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            f.setPassengers(OWNER, List.of(HOOK));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(exact(f.tick(STANDING, true)));
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(ClientHook.flown(client).afterTick().pull()), true));
        }
    }

    /** Entity#checkBelowWorld discards the client's hook; the pull it handles finds no hook. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookBelowTheWorldPullsFromThePlayer(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            flown(f, belowWorld(f), HOOK_VELOCITY);
            assertFlightUnknown(f);
            hook(f, f.player.entityID);
            pull(f);
            PredictionResult r = f.tick(STANDING.add(PULL_FROM_THE_PLAYER), true);
            assertTrue(exact(r), describe(r));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookBelowTheWorldPulledFromItsFlightFlags(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            flown(f, belowWorld(f), HOOK_VELOCITY);
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK), true));
        }
    }

    private static Vec3 belowWorld(JavaTickFixture f) {
        return new Vec3(HOOK_AT.x, f.player.compensatedWorld.getMinY() - 65.0, HOOK_AT.z);
    }

    private static void stone(JavaTickFixture f, BlockPos at) {
        f.player.compensatedWorld.updateBlock(at, BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static PacketEntityHook hookEntity(JavaTickFixture f) {
        return (PacketEntityHook) f.player.compensatedEntities.getEntity(HOOK);
    }

    private static void assertFlightUnknown(JavaTickFixture f) {
        assertNull(hookEntity(f).pullPositions(f.player));
    }

    /**
     * Judged and flagged. With no input held, InputKeys owns a move that only other keys explain; Simulation reports
     * the offset left with the keys that explain it best.
     */
    private static void assertFlags(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertTrue(
                result.getFlags().stream()
                        .anyMatch(flag -> flag.getCheck().getCheckName().equals("InputKeys")),
                describe(result));
    }

    /**
     * The hooking and the pull sent and left unanswered while the client ticks on, as a stalled downlink delivers
     * them; returns the ping that answers both.
     */
    private static int heldHookingAndPull(JavaTickFixture f, ClientHook hook) {
        hookUnanswered(f, f.player.entityID);
        pullUnanswered(f);
        for (int tick = 0; tick < 5; tick++) {
            assertTrue(exact(f.tick(STANDING, true)));
            hook.tick();
        }
        assertHookAt(f, hook);
        return f.player.lastTransactionSent.get();
    }

    /** The positions the engine pulls from are the one position the client holds its hook at. */
    private static void assertHookAt(JavaTickFixture f, ClientHook hook) {
        var entity = hookEntity(f);
        SimpleCollisionBox at = entity.pullPositions(f.player);
        assertNotNull(at);
        String message = at + " " + hook.position;
        assertEquals(hook.position.x, at.minX, 1.0E-9, message);
        assertEquals(hook.position.x, at.maxX, 1.0E-9, message);
        assertEquals(hook.position.y, at.minY, 1.0E-9, message);
        assertEquals(hook.position.y, at.maxY, 1.0E-9, message);
        assertEquals(hook.position.z, at.minZ, 1.0E-9, message);
        assertEquals(hook.position.z, at.maxZ, 1.0E-9, message);
    }

    private static void positionSync(JavaTickFixture f, Vec3 to) {
        positionSync(f, to, false);
    }

    private static void positionSync(JavaTickFixture f, Vec3 to, boolean onGround) {
        var packet = new ClientboundEntityPositionSync(HOOK, new PositionPath.Linear(vec3d(to)), 0F, 0F, onGround);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** A standing client, the hook's owner, and the owner's hook two client ticks into its flight. */
    private static JavaTickFixture flown(Client client) throws Exception {
        return flown(new JavaTickFixture(client.protocol, client.client));
    }

    private static JavaTickFixture flown(JavaTickFixture f) {
        return flown(f, HOOK_AT, HOOK_VELOCITY);
    }

    private static JavaTickFixture flown(JavaTickFixture f, Vec3 at, Vec3 velocity) {
        f.place(STANDING, GROUNDED);
        f.input(NONE);
        assertTrue(exact(f.tick(STANDING, true)));
        f.addRemotePlayer(OWNER, OWNER_AT, GameMode.SURVIVAL);
        var add = new ClientboundAddEntity(
                HOOK, "minecraft:fishing_bobber", vec3d(at), 0, 0, OWNER, new UUID(0, 1), vec3d(velocity));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
        f.player.packetEntityReplication.onAddEntity(event, f.player, add);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 2; tick++) assertTrue(exact(f.tick(STANDING, true)));
        return f;
    }

    /** FishingHook#setHookedEntity's DATA_HOOKED_ENTITY, the hooked entity's id plus 1, answered through its ping. */
    private static void hook(JavaTickFixture f, int entity) {
        hookUnanswered(f, entity);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void hookUnanswered(JavaTickFixture f, int entity) {
        var packet = new EntityMetadata(
                HOOK,
                List.of(EntityMetadata.Entry.of(WatchableIndexUtil.FISHING_HOOKED_ENTITY, entity + 1, new byte[0], 0, 0)));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** FishingHook#retrieve's broadcast event 31, answered through its trailing ping before the client's next tick. */
    private static void pull(JavaTickFixture f) {
        pullUnanswered(f);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void pullUnanswered(JavaTickFixture f) {
        var packet = new ClientboundEntityEvent(HOOK, PULL);
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_EVENT, packet, false);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }

    /**
     * The client's flying FishingHook: InterpolationHandler#interpolate lerps it 1/steps of the way to its target,
     * then FishingHook#tick moves it by its delta movement less gravity, and the move joins the target where the
     * moved target's box stays above the floor. The flights here meet no block.
     */
    private static final class ClientHook {
        final double gravity;
        Vec3 position;
        Vec3 delta;
        Vec3 target;
        int steps;

        ClientHook(Client client, Vec3 at, Vec3 velocity) {
            gravity = client.client.isNewerThanOrEquals(ClientVersion.V_26_3) ? 0.03F : 0.03D;
            position = at;
            delta = velocity;
        }

        static ClientHook flown(Client client) {
            return flown(client, HOOK_AT, HOOK_VELOCITY);
        }

        /** Two ticks of a flight that meets nothing. */
        static ClientHook flown(Client client, Vec3 at, Vec3 velocity) {
            ClientHook hook = new ClientHook(client, at, velocity);
            hook.tick();
            hook.tick();
            return hook;
        }

        void interpolateTo(Vec3 to) {
            target = to;
            steps = 3;
        }

        ClientHook afterTick() {
            tick();
            return this;
        }

        void tick() {
            if (steps > 0) {
                double alpha = 1.0 / steps;
                position = new Vec3(
                        position.x + alpha * (target.x - position.x),
                        position.y + alpha * (target.y - position.y),
                        position.z + alpha * (target.z - position.z));
                steps--;
            }
            Vec3 move = delta.add(0.0, -gravity, 0.0);
            position = position.add(move);
            if (steps > 0 && target.y + move.y >= FLOOR_Y) target = target.add(move);
            delta = move.scale(0.92);
        }

        /** 0.1 of OWNER_AT less this hook, horizontally: the floor stops its downward part. */
        Vec3 pull() {
            return new Vec3(0.1 * (OWNER_AT.x - position.x), 0.0, 0.1 * (OWNER_AT.z - position.z));
        }
    }
}
