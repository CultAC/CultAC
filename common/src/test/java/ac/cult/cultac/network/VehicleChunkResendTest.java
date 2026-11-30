package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/** ClientChunkCache#replaceWithPacketData keeps a re-sent column loaded, so the entities in it keep ticking. */
class VehicleChunkResendTest {
    private static final int BOAT = 100;
    private static final Vec3 BOAT_AT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 LAST_TELEPORT = new Vec3(12.5, FLOOR_Y, 12.5);
    private static final Vec3 THRUST = new Vec3(0, 0, 0.04F);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @Test
    void aBoatKeepsTravellingThroughAResendOfItsOwnColumn() throws Exception {
        assertTravelsThroughResendOf(0, 0);
    }

    @Test
    void aBoatKeepsTravellingThroughAResendOfAnotherColumn() throws Exception {
        assertTravelsThroughResendOf(1, 0);
    }

    @Test
    void aResentColumnIsLoadedFromThePongThatAppliesIt() throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = JavaTickFixture.observeOnly()) {
            mount(f);
            SetbackTeleportUtil setbacks = f.player.getSetbackTeleportUtil();
            CompensatedWorld world = f.player.compensatedWorld;
            var old = world.getChunk(0, 0);
            int transaction = send(f, 0, 0);
            assertSame(old, world.getChunk(0, 0));
            assertFalse(setbacks.insideUnloadedChunk(), "the column in place before the resend was unloaded");
            f.pongThrough(transaction);
            assertNotSame(old, world.getChunk(0, 0), "the resend was not applied");
            assertFalse(setbacks.insideUnloadedChunk(), "the applied column was unloaded");
            assertFalse(setbacks.shouldBlockVehicleMovement());
        }
    }

    @Test
    void aForgottenColumnStillBlocksVehicleMovementFarFromTheLastTeleport() throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = JavaTickFixture.observeOnly()) {
            mount(f);
            SetbackTeleportUtil setbacks = f.player.getSetbackTeleportUtil();
            CompensatedWorld world = f.player.compensatedWorld;
            int transaction = f.player.sendTransactionAndGetId();
            world.removeChunkLater(world.getVisibleDimension(), 0, 0, transaction);
            assertFalse(setbacks.insideUnloadedChunk(), "the column was unloaded before the client forgot it");
            f.pongThrough(transaction);
            assertFalse(world.isChunkLoaded(0, 0));
            assertTrue(setbacks.insideUnloadedChunk());
            assertTrue(setbacks.tooFarFromUnloadedChunk());
            assertTrue(setbacks.shouldBlockVehicleMovement());
        }
    }

    @Test
    void aColumnLoadedAgainAfterAForgetIsUnloadedAtThePongThatAppliesIt() throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = JavaTickFixture.observeOnly()) {
            mount(f);
            SetbackTeleportUtil setbacks = f.player.getSetbackTeleportUtil();
            CompensatedWorld world = f.player.compensatedWorld;
            int forget = f.player.sendTransactionAndGetId();
            world.removeChunkLater(world.getVisibleDimension(), 0, 0, forget);
            int load = send(f, 0, 0);
            f.pongThrough(load);
            assertTrue(world.isChunkLoaded(0, 0));
            assertTrue(setbacks.insideUnloadedChunk(), "the column counted as held through its forget");
            assertTrue(setbacks.shouldBlockVehicleMovement());
        }
    }

    private static void assertTravelsThroughResendOf(int chunkX, int chunkZ) throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = JavaTickFixture.observeOnly()) {
            mount(f);
            float friction = 0;
            for (int block = 0; block < 9; block++) friction += 0.6F;
            friction /= 9;
            Vec3 at = BOAT_AT;
            Vec3 velocity = Vec3.ZERO;
            assertExact(f.rideTick(at, true));
            velocity = THRUST;
            at = at.add(velocity);
            assertExact(f.rideTick(at, true));
            for (int tick = 0; tick < 4; tick++) {
                if (tick == 1) {
                    var old = f.player.compensatedWorld.getChunk(chunkX, chunkZ);
                    f.pongThrough(send(f, chunkX, chunkZ));
                    assertNotSame(
                            old, f.player.compensatedWorld.getChunk(chunkX, chunkZ), "the resend was not applied");
                }
                velocity = new Vec3(velocity.x * friction, 0, velocity.z * friction).add(THRUST);
                at = at.add(velocity);
                assertExact(f.rideTick(at, true));
            }
        }
    }

    /** A boat on stone at {@link #BOAT_AT} with the player in it, after a server teleport elsewhere in the column. */
    private static void mount(JavaTickFixture f) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_1_21_11);
        f.teleport(LAST_TELEPORT, new RelativeFlag(0));
        f.place(BOAT_AT, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_AT, 0, 0, 0);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(FORWARD);
    }

    /** The column at the chunk position re-sent with a stone floor, stamped and applied by its trailing ping. */
    private static int send(JavaTickFixture f, int chunkX, int chunkZ) {
        CompensatedWorld world = f.player.compensatedWorld;
        int sections = world.getChunk(chunkX, chunkZ).sectionCount();
        int transaction = f.player.sendTransactionAndGetId();
        world.addToCache(
                new CompensatedWorld.CachedChunk(new CompensatedWorld.CachedSection[sections], transaction),
                world.getVisibleDimension(),
                transaction,
                chunkX,
                chunkZ);
        f.player.latencyUtils.addRealTimeTask(transaction, () -> {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++)
                    world.updateBlock(
                            new BlockPos((chunkX << 4) + x, FLOOR_Y - 1, (chunkZ << 4) + z),
                            BlockIds.STONE.defaultState());
            }
        });
        return transaction;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
