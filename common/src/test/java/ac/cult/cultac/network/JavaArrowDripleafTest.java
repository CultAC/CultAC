package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.events.packets.patch.ResyncWorldUtil;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class JavaArrowDripleafTest {
    private static final BlockPos LEAF = new BlockPos(0, 66, 0);
    private static final Vec3 FEET = new Vec3(0.5, 66 + 15.0 / 16, 0.5);
    private static final int FLAT = DataTables.defaults().registry().block("minecraft:big_dripleaf").defaultState();
    private static final int FULL = DataTables.defaults().registry().with(FLAT, "tilt", "full");

    @Test
    void aMatchingServerTiltReplacesTheRetainedStateEvenWithoutACollisionChange() throws Exception {
        try (var f = standing()) {
            shoot(f, 0.5);
            f.tickEnd();
            var world = f.player.compensatedWorld;
            assertEquals(FULL, world.getBlockStateIdAt(LEAF));
            assertEquals(FLAT, world.getServerSentBlockStateIdAt(LEAF));
            int proof = f.player.sendTrailingTransaction();
            world.queueServerBlockUpdate(LEAF.x(), LEAF.y(), LEAF.z(), FULL, proof);
            f.pongThrough(proof);
            assertEquals(FULL, world.getBlockStateIdAt(LEAF));
            assertEquals(FULL, world.getServerSentBlockStateIdAt(LEAF));
        }
    }

    @Test
    void aWorldResyncSendsTheFlatServerLeafAndRestoresItOnProof() throws Exception {
        try (var f = standing()) {
            shoot(f, 0.5);
            f.tickEnd();
            var world = f.player.compensatedWorld;
            assertEquals(FULL, world.getBlockStateIdAt(LEAF));
            assertEquals(FLAT, world.getServerSentBlockStateIdAt(LEAF));
            double y = FEET.y;
            double dy = RESTING_Y;
            for (int tick = 0; tick < 3; tick++) {
                y += dy;
                var result = f.tick(new Vec3(FEET.x, y, FEET.z), false);
                assertTrue(exact(result), describe(result));
                if (tick == 0) {
                    int before = f.player.lastTransactionSent.get();
                    assertEquals(1, ResyncWorldUtil.sendServerStates(f.player, List.of(LEAF), -1));
                    assertTrue(f.player.lastTransactionSent.get() > before);
                }
                assertEquals(FULL, world.getBlockStateIdAt(LEAF));
                dy = (dy - 0.08) * (double) 0.98F;
            }
            f.playerPosition(FEET, Vec3.ZERO, Set.of());
            assertEquals(FLAT, world.getBlockStateIdAt(LEAF));
            f.tick(FEET, false);
            f.statusTick(true, false);
            var grounded = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(exact(grounded), describe(grounded));
        }
    }

    @Test
    void aTeleportWithoutABlockUpdateDoesNotCreateAFloor() throws Exception {
        try (var f = standing()) {
            shoot(f, 0.5);
            f.tickEnd();
            f.tick(FEET.add(0, RESTING_Y, 0), false);
            f.playerPosition(FEET, Vec3.ZERO, Set.of());
            f.tick(FEET, false);
            assertEquals(FULL, f.player.compensatedWorld.getBlockStateIdAt(LEAF));
            assertRejected(f.tick(FEET, true), "GroundSpoof");
        }
    }

    @Test
    void theTiltDoesNotRemoveTheStoneBelowIt() throws Exception {
        try (var f = standing()) {
            var world = f.player.compensatedWorld;
            world.updateBlock(LEAF.below(), BlockIds.STONE.defaultState());
            shoot(f, 0.5);
            f.tickEnd();
            double y = FEET.y;
            double dy = RESTING_Y;
            while (y + dy > LEAF.y()) {
                y += dy;
                var result = f.tick(new Vec3(FEET.x, y, FEET.z), false);
                assertTrue(exact(result), describe(result));
                dy = (dy - 0.08) * (double) 0.98F;
            }
            assertRejected(f.tick(new Vec3(FEET.x, y + dy, FEET.z), false), "VerticalOffset");
        }
    }

    @Test
    void arrowTicksAfterItsShooterAndTheNextTravelFalls() throws Exception {
        try (var f = standing()) {
            shoot(f, 0.5);
            assertEquals(FLAT, f.player.compensatedWorld.getBlockStateIdAt(LEAF));
            f.tickEnd();
            assertEquals(FULL, f.player.compensatedWorld.getBlockStateIdAt(LEAF));
            var result = f.tick(FEET.add(0, RESTING_Y, 0), false);
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void oldServerLeavesDoNotSurviveAWorldChange() throws Exception {
        try (var f = standing()) {
            shoot(f, 0.5);
            f.tickEnd();
            var world = f.player.compensatedWorld;
            assertEquals(FULL, world.getBlockStateIdAt(LEAF));
            world.clearChunks();
            world.ensureValidationChunkLoaded(0, 0);
            world.updateBlock(LEAF, BlockIds.STONE.defaultState());
            assertEquals(BlockIds.STONE.defaultState(), world.getServerSentBlockStateIdAt(LEAF));
        }
    }

    @Test
    void missingTheLeafDoesNotAllowFallingThroughIt() throws Exception {
        try (var f = standing()) {
            shoot(f, 1.25);
            f.tickEnd();
            assertEquals(FLAT, f.player.compensatedWorld.getBlockStateIdAt(LEAF));
            assertRejected(f.tick(FEET.add(0, RESTING_Y, 0), false), "VerticalOffset");
        }
    }

    @Test
    void firstColliderStopsTheArrow() throws Exception {
        try (var f = standing()) {
            f.player.compensatedWorld.updateBlock(new BlockPos(1, 66, 0), FLAT);
            f.player.compensatedWorld.updateBlock(new BlockPos(1, 67, 0), BlockIds.STONE.defaultState());
            shoot(f, 1.5);
            f.tickEnd();
            assertEquals(FLAT, f.player.compensatedWorld.getBlockStateIdAt(1, 66, 0));
        }
    }

    @Test
    void interveningEntityPreventsTheHit() throws Exception {
        try (var f = standing()) {
            f.player.compensatedWorld.updateBlock(new BlockPos(2, 66, 0), FLAT);
            f.addEntity(51, "minecraft:chicken", new Vec3(2.5, 67, 0.5));
            shoot(f, 2.5);
            f.tickEnd();
            assertNotNull(f.player.compensatedEntities.getEntity(51));
            assertEquals(FLAT, f.player.compensatedWorld.getBlockStateIdAt(2, 66, 0));
        }
    }

    @Test
    void theTiltDoesNotSupportAHover() throws Exception {
        try (var f = standing()) {
            shoot(f, 0.5);
            f.tickEnd();
            assertEquals(FULL, f.player.compensatedWorld.getBlockStateIdAt(LEAF));
            assertRejected(f.tick(FEET, true), "GroundSpoof");
        }
    }

    @Test
    void theShotDoesNotAllowAStepIntoAir() throws Exception {
        try (var f = standing()) {
            shoot(f, 0.5);
            f.tickEnd();
            assertEquals(FULL, f.player.compensatedWorld.getBlockStateIdAt(LEAF));
            assertRejected(f.tick(FEET.add(0, 1, 0), false), "VerticalOffset");
        }
    }

    @Test
    void arrowsWithoutAFlightSegmentDoNotChangeTheLeaf() throws Exception {
        for (var entry : List.of(new EntityMetadata.Entry(8, (byte) 2, ByteBuffer.allocate(0)),
                new EntityMetadata.Entry(10, true, ByteBuffer.allocate(0)))) {
            try (var f = standing()) {
                shoot(f, 0.5);
                f.player.compensatedEntities.updateEntityMetadata(50, List.of(entry));
                f.tickEnd();
                assertEquals(FLAT, f.player.compensatedWorld.getBlockStateIdAt(LEAF));
            }
        }
    }

    private static JavaTickFixture standing() throws Exception {
        var f = new JavaTickFixture();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.compensatedWorld.updateBlock(LEAF, FLAT);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(FEET, new Vec3(0, RESTING_Y, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.fromBoolean(true));
        f.tick(FEET, true);
        return f;
    }

    private static void shoot(JavaTickFixture f, double x) {
        var packet = new ClientboundAddEntity(
                50, "minecraft:arrow", new Vec3d(x, FEET.y + 1.5, 0.5), 0, 90, f.player.entityID,
                new UUID(0, 50), new Vec3d(0, -3, 0));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, packet, false);
        f.player.packetEntityReplication.onAddEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertNotNull(f.player.compensatedEntities.getEntity(50));
    }
}
