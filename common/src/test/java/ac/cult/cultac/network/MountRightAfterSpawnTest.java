package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client on a saddled camel the server spawned where the player stood and seated it on in the same tick.
 * Entity#recreateFromPacket sets the spawned place with snapTo and starts no InterpolationHandler path, and
 * ClientPacketListener#handleEntityPositionSync only moves the packet codec of an entity the client moves, so each
 * travel starts where the last one ended. The moves are a capture's, shifted by (-9, 0, -15966).
 */
class MountRightAfterSpawnTest {
    private static final int CAMEL = 100;
    private static final int DASH = 19;
    private static final int LAST_POSE_CHANGE_TICK = 20;
    private static final long GAME_TIME = 289680L;
    private static final Vec3 SPAWN = new Vec3(0.286581187220978, FLOOR_Y, 0.563376085896);
    private static final double[][] MOVES = {
        {0.282708994858275, 0.602384372412, 5.674339771270752},
        {0.27319183909136, 0.686513986853, 7.031178951263428},
        {0.204363500985643, 1.249363889667, 7.055848598480225},
        {0.166783224014873, 1.556679972298, 5.304295539855957}
    };
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput SPRINT_KEY =
            new ServerboundPlayerInput(false, false, false, false, false, false, true);

    @Test
    void eachTravelStartsWhereTheLastOneEnded() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            mountSpawned(f);
            for (int tick = 0; tick < MOVES.length; tick++) {
                if (tick == 2) f.input(SPRINT_KEY);
                PredictionResult result = ride(f, tick, 0);
                assertVehicleExact(result, tick);
            }
        }
    }

    @Test
    void aSecondTravelFromTheSpawnedPlaceFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            mountSpawned(f);
            ride(f, 0, 0);
            PredictionResult result = ride(f, 1, SPAWN.z - MOVES[0][1]);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    private static PredictionResult ride(JavaTickFixture f, int tick, double shiftZ) {
        f.player.xRot = (float) MOVES[tick][2];
        return f.rideTick(new Vec3(MOVES[tick][0], FLOOR_Y, MOVES[tick][1] + shiftZ), tick > 0);
    }

    private static void mountSpawned(JavaTickFixture f) {
        f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
        f.player.setExperimentalChecks(true);
        Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
        offset.setEnabled(true);
        offset.reload();
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(GAME_TIME, Map.of()));
        // The camel spawns a little inside this block, so InterpolationHandler#interpolate could not shift a target.
        f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(SPAWN, Vec3.ZERO);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(FORWARD_SPRINT);
        var start = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
        new PacketEntityAction().onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, start), f.player, start);
        f.tick(SPAWN, true);

        f.addEntity(CAMEL, "minecraft:camel", SPAWN);
        f.pongThrough(f.player.lastTransactionSent.get());
        PacketEntityCamel camel = (PacketEntityCamel) f.player.compensatedEntities.getEntity(CAMEL);
        camel.hasSaddle = true;
        camel.movementSpeedAttribute = 0.4F;
        f.player.compensatedEntities.updateEntityMetadata(
                CAMEL,
                List.of(
                        new EntityMetadata.Entry(DASH, false, ByteBuffer.allocate(0)),
                        new EntityMetadata.Entry(LAST_POSE_CHANGE_TICK, GAME_TIME - 53L, ByteBuffer.allocate(0))));
        f.setPassengers(CAMEL, List.of(f.player.entityID));
        noSprintFlag(f);
        sync(f);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void sync(JavaTickFixture f) {
        var packet = new ClientboundEntityPositionSync(CAMEL, new PositionPath.Linear(vec3d(SPAWN)), 0F, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** The server's shared flags without the sprint bit: LocalPlayer#aiStep sprints again after the first travel. */
    private static void noSprintFlag(JavaTickFixture f) {
        var packet = new EntityMetadata(
                f.player.entityID,
                List.of(new EntityMetadata.Entry(
                        WatchableIndexUtil.ENTITY_SHARED_FLAGS, (byte) 0, ByteBuffer.allocate(0))));
        var event = new PacketSendEvent<>(f.player.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        new PacketSelfMetadataListener().onSetEntityData(event, f.player, packet);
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
