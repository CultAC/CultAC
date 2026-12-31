package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Entity#baseTick pushes a living mount by the water's current on a client that does not steer it. LivingEntity#aiStep
 * scales that delta movement by 0.98 only on a tick without interpolation, nothing travels by it, and the first
 * steered LivingEntity#travel moves the mount by all of it.
 */
class UnsteeredMountWaterCurrentTest {
    private static final int MOUNT = 100;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y + 12, 0.5);
    /** Entity#updateFluidInteraction's push along the current of water that falls beside a wall, straight down. */
    private static final double PUSH = 0.014;

    private static final int SYNCS = 12;
    private static final int TICKS_AFTER = 4;
    private static final int REJECTED_TICKS = 3;

    @ParameterizedTest
    @EnumSource(Mount.class)
    void theFirstSteeredTravelMovesTheMountByTheCurrentItKept(Mount mount) throws Exception {
        PredictionResult first = firstSteeredMove(mount, true, mount.keptFall() - PUSH);
        assertTrue(exact(first), describe(first));
    }

    /** The client ran the ticks whose ends the timer rejects: the current and the damping both went on. */
    @ParameterizedTest
    @EnumSource(Mount.class)
    void aRejectedTickDampsTheCurrentItAdds(Mount mount) throws Exception {
        double accepted = keptAfterTicks(mount, false);
        assertTrue(accepted < -PUSH);
        assertEquals(accepted, keptAfterTicks(mount, true), 1.0E-12);
    }

    /** The mount's fall speed after a ride whose last ticks end with an accepted or a rejected tick end. */
    private static double keptAfterTicks(Mount mount, boolean rejected) throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = new JavaTickFixture(mount.protocol, mount.version)) {
            hold(f, mount, true);
            ride(f);
            for (int tick = 0; tick < REJECTED_TICKS; tick++) {
                if (rejected) f.rejectedTickEnd(f::rideTick);
                else f.rideTick();
            }
            double kept = f.player.compensatedEntities.getEntity(MOUNT).deltaMovement.y;
            mount.release(f);
            PredictionResult first = f.rideTick(AT.add(0.0, kept - PUSH, 0.0), false);
            assertTrue(exact(first), describe(first));
            return kept;
        }
    }

    /** TickRateManager#isEntityFrozen: a frozen level ticks only players and what carries them. */
    @ParameterizedTest
    @EnumSource(Mount.class)
    void aFrozenRiderlessMountTakesNoCurrent(Mount mount) throws Exception {
        try (var f = new JavaTickFixture(mount.protocol, mount.version)) {
            hold(f, mount, true);
            f.player.packetStateData.serverTicksFrozen = true;
            for (int tick = 0; tick < 10; tick++) f.tickEnd();
            assertEquals(Vec3.ZERO, f.player.compensatedEntities.getEntity(MOUNT).deltaMovement);
            f.player.packetStateData.serverTicksFrozen = false;
            f.tickEnd();
            assertEquals(-PUSH * 0.98, f.player.compensatedEntities.getEntity(MOUNT).deltaMovement.y, 1.0E-12);
        }
    }

    @ParameterizedTest
    @EnumSource(Mount.class)
    void aFallFasterThanTheCurrentGaveIsRejected(Mount mount) throws Exception {
        PredictionResult first = firstSteeredMove(mount, true, (mount.keptFall() - PUSH) * 1.2);
        assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
    }

    @ParameterizedTest
    @EnumSource(Mount.class)
    void aMoveAgainstTheCurrentIsRejected(Mount mount) throws Exception {
        PredictionResult first = firstSteeredMove(mount, true, PUSH - mount.keptFall());
        assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
    }

    @ParameterizedTest
    @EnumSource(Mount.class)
    void aMountThatNeverStoodInWaterKeepsNoCurrent(Mount mount) throws Exception {
        PredictionResult first = firstSteeredMove(mount, false, mount.keptFall() - PUSH);
        assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
    }

    /** A tick whose box the engine does not know exactly adds no current. */
    @ParameterizedTest
    @EnumSource(Mount.class)
    void aMountAtAnUnknownPlaceTakesNoCurrent(Mount mount) throws Exception {
        try (var f = new JavaTickFixture(mount.protocol, mount.version)) {
            fallingWater(f, mount.wall);
            f.addEntity(MOUNT, mount.type, AT);
            f.pongThrough(f.player.lastTransactionSent.get());
            PacketEntity entity = f.player.compensatedEntities.getEntity(MOUNT);
            entity.clientPhysicalPositionExact = false;
            f.player.compensatedEntities.vehicles.pushUnsteeredMountByCurrents(entity, null);
            assertEquals(Vec3.ZERO, entity.deltaMovement);
            entity.clientPhysicalPositionExact = true;
            f.player.compensatedEntities.vehicles.pushUnsteeredMountByCurrents(entity, AT);
            assertEquals(-PUSH, entity.deltaMovement.y, 1.0E-12);
        }
    }

    /** AbstractNautilus#isPushedByFluid is false. */
    @Test
    void aNautilusTakesNoCurrent() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            fallingWater(f, -2);
            f.place(AT.add(0, 1, 0), Vec3.ZERO);
            f.addEntity(MOUNT, "minecraft:nautilus", AT);
            f.pongThrough(f.player.lastTransactionSent.get());
            ride(f);
            assertEquals(Vec3.ZERO, f.player.compensatedEntities.getEntity(MOUNT).deltaMovement);
        }
    }

    private static PredictionResult firstSteeredMove(Mount mount, boolean water, double y) throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = new JavaTickFixture(mount.protocol, mount.version)) {
            hold(f, mount, water);
            ride(f);
            mount.release(f);
            return f.rideTick(AT.add(0.0, y, 0.0), false);
        }
    }

    private static void hold(JavaTickFixture f, Mount mount, boolean water) {
        f.player.checkManager.getCheck(VehicleOffset.class).setEnabled(true);
        f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
        if (water) fallingWater(f, mount.wall);
        f.place(AT.add(0, 1, 0), Vec3.ZERO);
        f.addEntity(MOUNT, mount.type, AT);
        f.pongThrough(f.player.lastTransactionSent.get());
        mount.hold(f);
    }

    private enum Mount {
        /** SteppedInterpolationHandler ends the steps of a sync in its third tick, before aiStep. */
        GHAST(ProtocolVersion.V26_3, ClientVersion.V_26_3, "minecraft:happy_ghast", -3, 2) {
            @Override
            void hold(JavaTickFixture f) {
                ((PacketEntityHappyGhast) f.player.compensatedEntities.getEntity(MOUNT)).hasBodyArmor = true;
                stayStill(f, true);
            }

            @Override
            void release(JavaTickFixture f) {
                stayStill(f, false);
            }
        },
        /** InterpolationHandler's three steps cover the three ticks to the next sync. */
        HORSE(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11, "minecraft:horse", -2, 3) {
            @Override
            void hold(JavaTickFixture f) {
                horse(f).isTame = true;
            }

            @Override
            void release(JavaTickFixture f) {
                horse(f).hasSaddle = true;
            }
        };

        final ProtocolVersion protocol;
        final ClientVersion version;
        final String type;
        final int wall;
        private final int interpolatingTicks;

        Mount(ProtocolVersion protocol, ClientVersion version, String type, int wall, int interpolatingTicks) {
            this.protocol = protocol;
            this.version = version;
            this.type = type;
            this.wall = wall;
            this.interpolatingTicks = interpolatingTicks;
        }

        abstract void hold(JavaTickFixture f);

        abstract void release(JavaTickFixture f);

        double keptFall() {
            double kept = 0.0;
            for (int tick = 0; tick < SYNCS * 3 + TICKS_AFTER; tick++) {
                boolean interpolating = tick < SYNCS * 3 && tick % 3 < interpolatingTicks;
                kept = (kept - PUSH) * (interpolating ? 1.0 : 0.98);
            }
            return kept;
        }
    }

    /** Seats the player and lets the server repeat the mount's place every three ticks. */
    private static void ride(JavaTickFixture f) {
        f.setPassengers(MOUNT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        for (int sync = 0; sync < SYNCS; sync++) {
            positionSync(f);
            for (int tick = 0; tick < 3; tick++) f.rideTick();
        }
        for (int tick = 0; tick < TICKS_AFTER; tick++) f.rideTick();
    }

    private static void fallingWater(JavaTickFixture f, int wall) {
        var registry = DataTables.defaults().registry();
        int falling = registry.with(BlockIds.WATER.defaultState(), "level", "8");
        for (int y = FLOOR_Y + 4; y <= FLOOR_Y + 24; y++) {
            for (int z = -5; z <= 5; z++) {
                for (int x = wall; x <= 3; x++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, y, z), x == wall ? BlockIds.STONE.defaultState() : falling);
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static PacketEntityHorse horse(JavaTickFixture f) {
        return (PacketEntityHorse) f.player.compensatedEntities.getEntity(MOUNT);
    }

    /** HappyGhast#STAYS_STILL in the 26.3 metadata layout. */
    private static void stayStill(JavaTickFixture f, boolean still) {
        f.player.compensatedEntities.updateEntityMetadata(
                MOUNT, List.of(new EntityMetadata.Entry(19, still, ByteBuffer.allocate(0))));
    }

    private static void positionSync(JavaTickFixture f) {
        var packet = new ClientboundEntityPositionSync(
                MOUNT, new PositionPath.Linear(new Vec3d(AT.x, AT.y, AT.z)), 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
