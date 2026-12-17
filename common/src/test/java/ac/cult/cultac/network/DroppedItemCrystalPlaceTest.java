package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.PacketEntityReplication;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.latency.ClientItemPositions;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * EndCrystalItem#useOn fails while Level#getEntities finds any entity, a dropped item included, in the two blocks above
 * its support. The client moves an ItemEntity itself, so a place near one, or with one that may still be moving, is left
 * to the server's stack.
 */
class DroppedItemCrystalPlaceTest {
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos SUPPORT = new BlockPos(0, FLOOR_Y - 1, 2);
    private static final int ITEM = 9001;
    private static final int BOAT = 9002;
    private static final Vec3 NEAR = new Vec3(0.5, FLOOR_Y, 2.5);
    private static final Vec3 FAR = new Vec3(0.5 + 1 + ClientItemPositions.DRIFT, FLOOR_Y, 2.5);

    @Test
    void aCrystalPlaceOverADroppedItemKeepsTheStack() throws Exception {
        assertEquals(1, crystalsAfterPlace(f -> rest(f, NEAR)));
    }

    @Test
    void aCrystalPlaceWithTheItemAtRestBeyondItsDriftUsesTheCrystal() throws Exception {
        assertEquals(0, crystalsAfterPlace(f -> rest(f, FAR)));
    }

    @Test
    void aCrystalPlaceWithNoItemUsesTheCrystal() throws Exception {
        assertEquals(0, crystalsAfterPlace(f -> {}));
    }

    @Test
    void aCrystalPlaceWithAFarItemNotYetShownAtRestKeepsTheStack() throws Exception {
        assertEquals(1, crystalsAfterPlace(f -> {
            f.addEntity(ITEM, "minecraft:item", FAR);
            proveAll(f);
        }));
    }

    @Test
    void aCrystalPlaceWithAFarItemSetMovingKeepsTheStack() throws Exception {
        assertEquals(1, crystalsAfterPlace(f -> {
            rest(f, FAR);
            f.entityMotion(ITEM, new Vec3(-0.3, 0.2, 0));
            proveAll(f);
        }));
    }

    @Test
    void aCrystalPlaceWithAFarItemRidingKeepsTheStackUntilAMoveShowsItAtRest() throws Exception {
        assertEquals(1, crystalsAfterPlace(f -> {
            rest(f, FAR);
            f.addEntity(BOAT, "minecraft:oak_boat", FAR.add(0, 0, 3));
            f.setPassengers(BOAT, List.of(ITEM));
            proveAll(f);
        }));
        assertEquals(1, crystalsAfterPlace(f -> {
            rest(f, FAR);
            f.addEntity(BOAT, "minecraft:oak_boat", FAR.add(0, 0, 3));
            f.setPassengers(BOAT, List.of(ITEM));
            f.setPassengers(BOAT, List.of());
            proveAll(f);
        }));
        assertEquals(0, crystalsAfterPlace(f -> {
            rest(f, FAR);
            f.addEntity(BOAT, "minecraft:oak_boat", FAR.add(0, 0, 3));
            f.setPassengers(BOAT, List.of(ITEM));
            f.setPassengers(BOAT, List.of());
            stillOnGround(f);
            proveAll(f);
        }));
    }

    @Test
    void anUnbundledMoveShowsTheItemAtRestOnlyAtTheSecondPong() throws Exception {
        assertEquals(1, crystalsAfterPlace(f -> {
            f.addEntity(ITEM, "minecraft:item", FAR);
            proveAll(f);
            withoutBundleDelimiter(f);
            stillOnGround(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.sendTransaction();
        }));
        assertEquals(0, crystalsAfterPlace(f -> {
            f.addEntity(ITEM, "minecraft:item", FAR);
            proveAll(f);
            withoutBundleDelimiter(f);
            stillOnGround(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
        }));
    }

    @Test
    void anAbsoluteTeleportWithNoDeltaOnTheGroundShowsTheItemAtRest() throws Exception {
        assertEquals(0, crystalsAfterPlace(f -> {
            f.addEntity(ITEM, "minecraft:item", FAR);
            proveAll(f);
            teleport(f, FAR, Vec3.ZERO, Set.of());
            proveAll(f);
        }));
    }

    @Test
    void aTeleportWithADeltaKeepsTheItemMoving() throws Exception {
        assertEquals(1, crystalsAfterPlace(f -> {
            rest(f, FAR);
            teleport(f, FAR, new Vec3(0.2, 0, 0), Set.of());
            proveAll(f);
        }));
    }

    @Test
    void aRelativeTeleportNeverShowsTheItemAtRest() throws Exception {
        assertEquals(1, crystalsAfterPlace(f -> {
            rest(f, FAR);
            teleport(f, Vec3.ZERO, Vec3.ZERO, Set.of(Relative.X, Relative.Y, Relative.Z));
            proveAll(f);
        }));
    }

    @Test
    void anImpulseSetsTheItemMoving() throws Exception {
        assertEquals(1, crystalsAfterPlace(f -> {
            rest(f, FAR);
            var packet = new ClientboundAddEntityMotion(ITEM, new Vec3d(0, 0.4, 0));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY_MOTION, packet, false);
            f.player.packetEntityReplication.onAddEntityMotion(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            proveAll(f);
        }));
    }

    @Test
    void aPredictedBreakUnderTheItemKeepsItMovingUntilARestSentAfterIt() throws Exception {
        // The item at x 9 overhangs the last stone of the fixture's floor, at x 8.
        BlockPos under = new BlockPos(8, FLOOR_Y - 1, (int) Math.floor(FAR.z));
        assertEquals(1, crystalsAfterPlace(f -> {
            rest(f, FAR);
            predictBreak(f, under);
        }));
        assertEquals(1, crystalsAfterPlace(f -> {
            rest(f, FAR);
            predictBreak(f, under);
            // The server rejects the break and puts the block back.
            f.player.compensatedWorld.updateBlock(under.x(), under.y(), under.z(), BlockIds.STONE.defaultState());
            proveAll(f);
        }));
        assertEquals(0, crystalsAfterPlace(f -> {
            rest(f, FAR);
            predictBreak(f, under);
            stillOnGround(f);
            proveAll(f);
        }));
    }

    private static void predictBreak(JavaTickFixture f, BlockPos at) {
        var world = f.player.compensatedWorld;
        world.startPredicting();
        world.updateBlock(at.x(), at.y(), at.z(), BlockIds.AIR.defaultState());
        world.stopPredicting(world.clientPredictionSequence());
    }

    private static void teleport(JavaTickFixture f, Vec3 to, Vec3 delta, Set<Relative> relatives) {
        var packet = new ClientboundTeleportEntity(
                ITEM, new Vec3d(to.x, to.y, to.z), new Vec3d(delta.x, delta.y, delta.z), 0, 0, relatives, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private interface Setup {
        void accept(JavaTickFixture f) throws Exception;
    }

    private static int crystalsAfterPlace(Setup setup) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:end_crystal"));
            f.place(STAND, Vec3.ZERO);
            f.player.compensatedWorld.updateBlock(SUPPORT, BlockIds.OBSIDIAN.defaultState());
            f.pongThrough(f.player.lastTransactionSent.get());
            setup.accept(f);
            f.tickEnd();
            f.useItemOn(SUPPORT, Direction.UP);
            return f.player.getInventory().getHandItem(Hand.MAIN_HAND).count();
        }
    }

    /** An item spawned at {@code at}, then ServerEntity#sendChanges' forced send every 60 ticks repeating it. */
    private static void rest(JavaTickFixture f, Vec3 at) {
        f.addEntity(ITEM, "minecraft:item", at);
        stillOnGround(f);
        proveAll(f);
    }

    private static void stillOnGround(JavaTickFixture f) {
        var packet = new ClientboundMoveEntity(ITEM, new EntityDelta.Linear((short) 0, (short) 0, (short) 0), 0, 0, true,
                true, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void proveAll(JavaTickFixture f) {
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void withoutBundleDelimiter(JavaTickFixture f) throws ReflectiveOperationException {
        Field delimiter = PacketEntityReplication.class.getDeclaredField("useReachBundleDelimiter");
        delimiter.setAccessible(true);
        delimiter.setBoolean(f.player.packetEntityReplication, false);
    }
}
