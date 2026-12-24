package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerInfoUpdate;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.Vec3;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A remote player of a capture, moved 12043 blocks west, 35 down and 12001 north: it runs 55 blocks from the player, a
 * respawn's position sync snaps it beside the player and its running interpolation carries it on by what it had left
 * to cover. The player stands still sending no position, so only its ServerboundClientTickEndPacket counts the client
 * ticks; the carried remote player pushes it, keyless, until a move takes it back.
 */
class JavaSnappedPathPushTest {
    private static final int ID = 12003;
    /** The player's last sent position, seq 4292. */
    private static final Vec3 STANDING = new Vec3(0.745876270197, FLOOR_Y, 0.488918364123);
    /** seq 4289 entity_position_sync. */
    private static final Vec3 RUNNING = new Vec3(54.263033785992, 2.39998779222365, 22.999394203953);
    /** seqs 4290 to 4296 move_entity_pos_rot: delta in 1/4096 blocks, then yaw and pitch in 1/256 turns. */
    private static final int[][] RUN = {
        {228, 1285, 1535, 114, 4}, {134, 937, 1429, 111, 2}, {48, 598, 1335, 109, 1}, {-27, 265, 1251, 108, 4},
        {-96, -62, 1174, 109, 5}, {-186, -381, 1025, 112, 4}, {-265, -696, 887, 114, 4}
    };
    /** seq 4297 entity_position_sync: the respawn point, 85 blocks from where the client shows the remote player. */
    private static final Vec3 RESPAWN = new Vec3(0.5, FLOOR_Y + 1.0, -0.5);
    /** seqs 4298 to 4301 move_entity_rot. */
    private static final int[][] TURN = {{125, 5}, {126, 5}, {126, 3}, {126, 2}};
    /**
     * Where vanilla 1.21.11 moves the player at seqs 4301 to 4303: Entity#push from the remote player's
     * LivingEntity#pushEntities after the player ticks, then the ground friction of the next tick.
     */
    private static final Vec3[] PUSHED = {
        new Vec3(0.765832437665996, FLOOR_Y, 0.526538734817452),
        new Vec3(0.797975886032508, FLOOR_Y, 0.585132943599783),
        new Vec3(0.815526210879140, FLOOR_Y, 0.617125385310941)
    };

    @Test
    void theSnappedRemotePlayerPushesTheKeylessPlayer() throws Exception {
        try (var f = scenario()) {
            for (int i = 0; i < PUSHED.length; i++) {
                if (i == 0) rotate(f, TURN[3][0], TURN[3][1]);
                if (i == 1) move(f, 75, 0, -75, -64, 0);
                PredictionResult pushed = f.tick(PUSHED[i], true);
                assertTrue(exact(pushed), (4301 + i) + " " + describe(pushed));
            }
        }
    }

    @Test
    void theCarriedPathPutsTheRemotePlayerAgainstThePlayer() throws Exception {
        try (var f = scenario()) {
            Vec3 at = f.player.compensatedEntities.getEntity(ID).clientPhysicalPosition;
            // InterpolationHandler#interpolate shifted the path by the snap, so the remote player stands past RESPAWN.
            assertEquals(0.445572912017069, at.x, 1.0E-12);
            assertEquals(-0.077198535480588, at.z, 1.0E-12);
            assertTrue(exact(f.tick(PUSHED[0], true)));
        }
    }

    @Test
    void aWalkTheReportedKeysDoNotAllowStillFlagsBesideTheSnappedRemotePlayer() throws Exception {
        try (var f = scenario()) {
            // KeyboardInput#tick gives no forward impulse without the forward key; 0.098 is one walking tick's.
            Vec3 walked = new Vec3(PUSHED[0].x, FLOOR_Y, PUSHED[0].z + 0.098);
            assertRejected(f.tick(walked, true), "Speed");
        }
    }

    @Test
    void thePlayerStandsStillWhileTheSnappedRemotePlayerHasNotReachedIt() throws Exception {
        try (var f = scenario(4298)) {
            assertTrue(exact(f.tick(STANDING, true)));
        }
    }

    /** The scenario up to and including client tick 4300, the remote player's packets handled before each tick. */
    private static JavaTickFixture scenario() throws Exception {
        return scenario(4300);
    }

    private static JavaTickFixture scenario(int lastTick) throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        var world = f.player.compensatedWorld;
        for (int x = 2; x <= 4; x++) {
            for (int z = 0; z <= 2; z++) world.ensureValidationChunkLoaded(x, z);
        }
        f.place(STANDING, Vec3.ZERO);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        addRemotePlayer(f, RUNNING);
        assertTrue(exact(f.tick(STANDING, true)));
        for (int tick = 4290; tick <= lastTick; tick++) {
            if (tick <= 4296) {
                int[] run = RUN[tick - 4290];
                move(f, run[0], run[1], run[2], run[3], run[4]);
            } else if (tick == 4297) {
                sync(f, RESPAWN, -90.0F, 0.0F);
            } else {
                int[] turn = TURN[tick - 4298];
                rotate(f, turn[0], turn[1]);
            }
            // LocalPlayer#sendPosition sends nothing for a tick that left the player where it was.
            f.tickEnd();
        }
        return f;
    }

    private static void addRemotePlayer(JavaTickFixture f, Vec3 at) {
        f.player.packetEntityReplication.addEntity(ID, EntityTypeIds.PLAYER, at, 0, 0, 0, -1);
        f.pongThrough(f.player.lastTransactionSent.get());
        UUID profile = UUID.randomUUID();
        var info = new ClientboundPlayerInfoUpdate(
                EnumSet.of(
                        ClientboundPlayerInfoUpdate.Action.ADD_PLAYER,
                        ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE),
                List.of(new ClientboundPlayerInfoUpdate.Entry(profile, GameMode.SURVIVAL, Map.of())));
        CompensatedEntities entities = f.player.compensatedEntities;
        entities.clientPlayerModes.update(info, Set.of(profile), entities.entityMap.values());
        ((PacketEntityPlayer) entities.getEntity(ID)).profile = profile;
    }

    private static void sync(JavaTickFixture f, Vec3 at, float yaw, float pitch) {
        var sync = new ClientboundEntityPositionSync(
                ID, new PositionPath.Linear(new Vec3d(at.x, at.y, at.z)), yaw, pitch, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        handled(f, event);
    }

    /** A move_entity_pos_rot, its angles in the wire's 1/256 turns. */
    private static void move(JavaTickFixture f, int dx, int dy, int dz, int yaw, int pitch) {
        send(
                f,
                new ClientboundMoveEntity(
                        ID,
                        new EntityDelta.Linear((short) dx, (short) dy, (short) dz),
                        yaw * 360.0F / 256.0F,
                        pitch * 360.0F / 256.0F,
                        false,
                        true,
                        true));
    }

    /** A move_entity_rot, its angles in the wire's 1/256 turns. */
    private static void rotate(JavaTickFixture f, int yaw, int pitch) {
        send(
                f,
                new ClientboundMoveEntity(
                        ID, EntityDelta.ZERO, yaw * 360.0F / 256.0F, pitch * 360.0F / 256.0F, false, false, true));
    }

    private static void send(JavaTickFixture f, ClientboundMoveEntity move) {
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, move, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, move);
        handled(f, event);
    }

    private static void handled(JavaTickFixture f, PacketSendEvent<?> event) {
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
