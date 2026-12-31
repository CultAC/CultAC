package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/**
 * Recorded clients frozen by a server (movement_speed and jump_strength multiplied to nothing) that walk into a half
 * block riser they stand flush against. The walk steps onto the riser and the server teleports the player back to
 * where it stood. The next client tick repeats the step on the stale onGround (Entity#collide), ends within 2.0E-4 of
 * the step's position, which xLast still holds, and so sends no position (LocalPlayer#sendPosition); the tick after
 * that lands on the riser it overlaps.
 */
class JavaTeleportStepTest {
    private static final int STONE_SLAB =
            DataTables.defaults().registry().block("minecraft:stone_slab").defaultState();
    private static final double GROUNDED_Y = -0.0784000015258789;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final AttributeModifier FREEZE_SPEED =
            new AttributeModifier("test:freeze_speed", -0.9999D, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
    private static final AttributeModifier FREEZE_JUMP =
            new AttributeModifier("test:freeze_jump", -1.0D, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRepeatedAirStepAtTheLastSentLookNeedsNoMovementPacket(boolean withPosition) throws Exception {
        PredictionResult result = repeatedAirStep(withPosition, -15);
        assertTrue(exact(result), describe(result));
        assertEquals(-15F, result.getSimulationContext().getXRot());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSilentStepThatOnlyFitsTheStatedLookStillTakesIt(boolean withPosition) throws Exception {
        PredictionResult result = repeatedAirStep(withPosition, 0);
        assertTrue(exact(result), describe(result));
        assertEquals(0F, result.getSimulationContext().getXRot());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSilentStepThatFitsNeitherLookStillFlags(boolean withPosition) throws Exception {
        JavaTickFixture.assertRejected(repeatedAirStep(withPosition, 15), "Angle");
    }

    private static PredictionResult repeatedAirStep(boolean withPosition, int secondYaw) throws Exception {
        Vec3 start = new Vec3(0.5, JavaTickFixture.FLOOR_Y + 5, 0.5);
        double speed = 0.02F * 0.98F;
        double dx = speed * Math.sin(Math.PI / 12);
        double dz = speed * Math.cos(Math.PI / 12);
        Vec3 end = start.add(dx, 0, dz);
        try (var f = withPosition
                ? new JavaTickFixture()
                : new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.place(start, Vec3.ZERO);
            answer(f, send(f, 1, start, 0, 0), withPosition);
            if (!withPosition) echo(f, start, 0, 0);
            f.input(FORWARD);
            PredictionResult first = move(f, end, -15F, 0, false);
            assertExact("first step", f, first);

            // Keep the same endpoint. At -15 degrees the second teleport exactly repeats the first.
            double radians = Math.toRadians(secondYaw);
            Vec3 second = secondYaw == -15 ? start : end.add(speed * Math.sin(radians), 0, -speed * Math.cos(radians));
            answer(f, send(f, 2, second, 0, 0), withPosition);
            if (!withPosition) echo(f, second, 0, 0);
            f.tickEnd();
            PredictionResult repeated = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(first != repeated);
            return repeated;
        }
    }

    /** A 26.2 client echoes the teleport with PosRot, then sends StatusOnly; its walk is shorter than 1.0E-5. */
    @Test
    void aFrozenWalkUnder1e5RepeatsASlabStepAfterAnEchoedTeleport() throws Exception {
        Vec3 stood = new Vec3(-10.338904473747842, 74.0, -16.69999998807907);
        float yaw = 160.80030822753906F;
        float pitch = 3.7500076293945312F;
        try (var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            slabRiser(f, -11, -10);
            standFrozen(f, stood, 162.75029F, 4.8000083F);
            assertExact("turn", f, rot(f, 161.55029296875F, 4.0500078201293945F, true));
            assertExact("turn", f, rot(f, 160.95030212402344F, 3.7500076293945312F, true));
            assertExact("settle", f, move(f, stood, yaw, pitch, true));

            f.input(FORWARD);
            assertExact("step", f, move(f, new Vec3(-10.338907697303496, 74.5, -16.700009242736513), yaw, pitch, true));

            answer(f, send(f, 3, stood, yaw, pitch), false);
            echo(f, stood, yaw, pitch);
            assertExact("repeated step", f, status(f, false));
            assertStep(f);

            assertExact("land", f, move(f, new Vec3(-10.345354808629207, 74.5, -16.718518557673082), yaw, pitch, true));
        }
    }

    /**
     * A Rot tick after a teleport, which LocalPlayer#sendPosition sends only within 2.0E-4 of the pre-teleport
     * position, while no travel reaches it: the prediction rejects the tick, and Phase keeps the teleport box.
     */
    @Test
    void aRotTickFarFromTheTeleportIntoABlockIsRejectedAndHoldsTheSetback() throws Exception {
        try (var f = new JavaTickFixture()) {
            Phase phase = rotIntoABlockAfterATeleport(f);
            assertEquals(0, phase.violations);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertTeleportHistory(phase);
        }
    }

    @Test
    void aRotTickFarFromTheTeleportIntoABlockIsRejectedWithoutSetbacks() throws Exception {
        try (var f = new JavaTickFixture();
                var observing = JavaTickFixture.observeOnly()) {
            Phase phase = rotIntoABlockAfterATeleport(f);
            assertEquals(0, phase.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertTeleportHistory(phase);
        }
    }

    private static void assertTeleportHistory(Phase phase) throws Exception {
        SimpleCollisionBox history = phaseHistory(phase);
        assertEquals(3.5, (history.minX + history.maxX) / 2.0, 1.0E-9);
    }

    private static Phase rotIntoABlockAfterATeleport(JavaTickFixture f) throws Exception {
        Vec3 sent = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
        Vec3 teleport = new Vec3(3.5, JavaTickFixture.FLOOR_Y, 0.5);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(sent, new Vec3(0.0, JavaTickFixture.RESTING_Y, 0.0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.fromBoolean(true));
        assertExact("stand", f, f.tick(sent, true));

        answer(f, send(f, 3, teleport, 0, 0), true);
        f.player.compensatedWorld.updateBlock(
                new BlockPos(0, JavaTickFixture.FLOOR_Y, 0), BlockIds.STONE.defaultState());
        settleBlocks(f);
        JavaTickFixture.assertRejected(rot(f, 0, 0, true), "Speed");
        Phase phase = f.player.checkManager.getCheck(Phase.class);
        return phase;
    }

    private static SimpleCollisionBox phaseHistory(Phase phase) throws Exception {
        Field field = Phase.class.getDeclaredField("oldBox");
        field.setAccessible(true);
        return (SimpleCollisionBox) field.get(phase);
    }

    private record Pending(int id, int leading, Vec3 target, float yaw, float pitch) {}

    /** A riser whose top is 0.5 above a full block floor: slabs at z -18 beside stone at y 73. */
    private static void slabRiser(JavaTickFixture f, int... xs) {
        loadAround(f);
        for (int x : xs) {
            f.player.compensatedWorld.updateBlock(new BlockPos(x, 74, -18), STONE_SLAB);
            f.player.compensatedWorld.updateBlock(new BlockPos(x, 73, -18), BlockIds.STONE.defaultState());
            f.player.compensatedWorld.updateBlock(new BlockPos(x, 73, -17), BlockIds.STONE.defaultState());
        }
        settleBlocks(f);
    }

    private static void loadAround(JavaTickFixture f) {
        for (int z = -2; z <= -1; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(-1, z);
    }

    private static void settleBlocks(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void standFrozen(JavaTickFixture f, Vec3 at, float yaw, float pitch) throws Exception {
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        attributes(
                f,
                new AttributeSnapshot("minecraft:movement_speed", 0.10000000149011612D, List.of(FREEZE_SPEED)),
                new AttributeSnapshot("minecraft:jump_strength", 0.41999998688697815D, List.of(FREEZE_JUMP)));
        f.place(at, new Vec3(0.0, GROUNDED_Y, 0.0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.fromBoolean(true));
        f.player.xRot = f.player.lastTickXRot = yaw;
        f.player.yRot = pitch;
        setField(SimulationProcessor.class, f.player.checkManager.getSimulationProcessor(), "lastSneaking", false);
    }

    private static void attributes(JavaTickFixture f, AttributeSnapshot... snapshots) {
        f.player.compensatedEntities.updateAttributes(f.player.entityID, List.of(snapshots));
    }

    /** A player_position at an absolute target and rotation, not yet answered. */
    private static Pending send(JavaTickFixture f, int id, Vec3 target, float yaw, float pitch) {
        var packet = new ClientboundPlayerPosition(
                id, new Vec3d(target.x, target.y, target.z), new Vec3d(0, 0, 0), yaw, pitch, Set.of());
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, packet, false);
        new PacketServerTeleport().onPlayerPosition(event, f.player, packet);
        int leading = f.player.lastTransactionSent.get();
        event.getTasksAfterSend().forEach(Runnable::run);
        return new Pending(id, leading, target, yaw, pitch);
    }

    /** The acceptance: with the position from 26.3 on, ID-only before. */
    private static void answer(JavaTickFixture f, Pending teleport, boolean withPosition) {
        f.pongThrough(teleport.leading());
        Vec3d at = withPosition ? new Vec3d(teleport.target().x, teleport.target().y, teleport.target().z) : null;
        var packet = new ServerboundAcceptTeleportation(teleport.id(), at, teleport.yaw(), teleport.pitch());
        var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
        new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
        assertFalse(event.isCancelled(), "the teleport acceptance was rejected");
    }

    /** The PosRot a 26.2 client's ClientPacketListener#handleMovePlayer sends with the acceptance. */
    private static void echo(JavaTickFixture f, Vec3 at, float yaw, float pitch) {
        var packet = new ServerboundMovePlayer(at.x, at.y, at.z, yaw, pitch, false, false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, float yaw, float pitch, boolean onGround) {
        return tick(f, new ServerboundMovePlayer(to.x, to.y, to.z, yaw, pitch, onGround, false, true, true));
    }

    private static PredictionResult rot(JavaTickFixture f, float yaw, float pitch, boolean onGround) {
        return tick(f, new ServerboundMovePlayer(0, 0, 0, yaw, pitch, onGround, false, false, true));
    }

    private static PredictionResult status(JavaTickFixture f, boolean onGround) {
        return tick(f, new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, onGround, false, false, false));
    }

    private static PredictionResult tick(JavaTickFixture f, ServerboundMovePlayer packet) {
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static void assertExact(String tick, JavaTickFixture f, PredictionResult result) {
        assertTrue(exact(result), tick + " " + describe(result));
    }

    /** The repeated step is the collision step of the walk, not a jump: the frozen jump_strength cannot jump. */
    private static void assertStep(JavaTickFixture f) {
        Vec3 accepted = f.player.checkManager.getSimulationProcessor().getLastPrediction().getAcceptedClosestToTarget();
        assertTrue(accepted instanceof PredVector step && step.hasReason("step") && !step.isJump(), "repeated step " + accepted);
    }
}
