package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ClientLevel#tickEntities ticks only entities in tickingEntities, which a ClientLevel#unload of their chunk removes.
 * A root vehicle outside it is not ticked, and neither are its passengers: no LivingEntity#aiStep scales its delta
 * movement and LocalPlayer#tick sends nothing, so those tick ends say nothing about who controls it. When the chunk
 * returns, the root resumes from the delta movement it stopped with.
 */
class JavaUnloadedVehicleTickTest {
    private static final int PIG = 9400;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** A saddled pig's carried ground velocity: 0.1 forward and the gravity its next move collides away. */
    private static final Vec3 CARRIED = new Vec3(0.1, -0.0784000015258789, 0);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_11", "V_26_3"})
    void aControlledPigResumesWithTheVelocityItStoppedWith(ClientVersion version) throws Exception {
        Vec3 resumed;
        try (var reference = mounted(version, true)) {
            reference.player.compensatedEntities.vehicles.applyClientboundVehicleVelocity(pig(reference), CARRIED);
            var predicted = reference.rideTick(START, true);
            resumed = START.add(predicted.getAcceptedClosestToTarget());
        }
        assertTrue(resumed.x > START.x + 0.09, "the reference pig must carry its velocity forward: " + resumed);
        for (int skipped : new int[] {1, 20}) {
            try (var f = mounted(version, true)) {
                PacketEntity pig = pig(f);
                f.player.compensatedEntities.vehicles.applyClientboundVehicleVelocity(pig, CARRIED);
                skipTicks(f, skipped);
                assertEquals(CARRIED, pig.deltaMovement, skipped + " skipped ticks");
                assertEquals(
                        List.of(CARRIED),
                        List.copyOf(
                                f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels()),
                        skipped + " skipped ticks");
                assertVehicleExact(f.rideTick(resumed, true), skipped);
            }
        }
    }

    /** From 26.3 a passive living root's aiStep scales its delta movement, but only on a tick that ticks it. */
    @ParameterizedTest
    @ValueSource(ints = {1, 20})
    void aPassivePigKeepsItsVelocityWhileItsChunkDoesNotTick(int skipped) throws Exception {
        try (var f = mounted(ClientVersion.V_26_3, false)) {
            PacketEntity pig = pig(f);
            assertFalse(f.player.compensatedEntities.vehicles.canClientAuthoritativelyMoveVisibleRoot(pig));
            pig.deltaMovement = CARRIED;
            skipTicks(f, skipped);
            assertEquals(CARRIED, pig.deltaMovement);
        }
    }

    /**
     * Before 26.3 a passenger's Rot comes from the tick of its mount: the mount takes that one tick and no other, whether
     * the engine holds the chunk under it or not. A 26.3 Rot leaves a mount in an unloaded chunk where it is.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_5", "V_1_21_11", "V_26_2", "V_26_3"})
    void aRotTicksAnUnsteeredMountOnceWithAndWithoutItsChunk(ClientVersion version) throws Exception {
        List<String> loaded = turningTicks(version, true, true);
        assertTrue(new HashSet<>(loaded).size() > 2, "the mount took no steps: " + loaded);
        List<String> unknown = turningTicks(version, false, true);
        List<String> silent = turningTicks(version, false, false);
        assertEquals(1, new HashSet<>(silent).size(), "ticks without a Rot: " + silent);
        assertEquals(version == ClientVersion.V_26_3 ? silent : loaded, unknown);
    }

    /**
     * A boat on another vehicle floats and falls by the blocks around it, which an unknown chunk does not show. Its
     * vehicle still seats it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_11", "V_26_2"})
    void aDrivenBoatOnAVehicleInAnUnknownChunkKeepsItsState(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.nettyScheduler.removeScheduler();
            f.place(START, Vec3.ZERO);
            f.water(new BlockPos(-2, (int) FLOOR_Y, -3), new BlockPos(8, (int) FLOOR_Y + 3, 3));
            f.player.compensatedEntities.addEntity(PIG, EntityTypeIds.PIG, START, 0, 0, 0);
            f.player.compensatedEntities.addEntity(PIG + 1, EntityTypeIds.OAK_BOAT, START, 0, 0, 0);
            f.setPassengers(PIG, List.of(PIG + 1));
            f.setPassengers(PIG + 1, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            PacketEntity boat = f.player.compensatedEntities.getEntity(PIG + 1);
            assertTrue(f.player.compensatedEntities.vehicles.isRiddenDrivenBoat(boat));
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            double seat = boat.clientPhysicalPosition.x - pig(f).clientPhysicalPosition.x;
            sync(f);
            var world = f.player.compensatedWorld;
            // The boat reaches over the border of its chunk.
            for (int x = -1; x <= 0; x++) {
                for (int z = -1; z <= 0; z++) world.removeChunkLater(x, z, f.player.lastTransactionSent.get());
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            var status = f.player.boatData.status;
            assertTrue(status != null && status != BoatEntityStatus.IN_AIR, "the boat is in no water: " + status);
            var state = boat.blockEntityState;
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            assertEquals(status, f.player.boatData.status);
            assertEquals(state.withPosition(boat.clientPhysicalPosition), boat.blockEntityState);
            assertEquals(START.x + 0.9, pig(f).clientPhysicalPosition.x, 1.0E-6);
            assertEquals(seat, boat.clientPhysicalPosition.x - pig(f).clientPhysicalPosition.x, 1.0E-6);
        }
    }

    /** The second seat of the boat below is in another chunk than that boat. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_11", "V_26_2"})
    void aDrivenBoatInAnUnknownChunkOnAVehicleInAKnownOneKeepsItsState(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.nettyScheduler.removeScheduler();
            f.place(START, Vec3.ZERO);
            f.water(new BlockPos(-2, (int) FLOOR_Y, -3), new BlockPos(8, (int) FLOOR_Y + 3, -1));
            Vec3 at = new Vec3(4.5, FLOOR_Y, 0.2);
            f.player.compensatedEntities.addEntity(PIG, EntityTypeIds.OAK_BOAT, at, 0, 0, 0);
            f.player.compensatedEntities.addEntity(PIG + 1, EntityTypeIds.OAK_BOAT, at, 0, 0, 0);
            f.player.compensatedEntities.addEntity(PIG + 2, EntityTypeIds.COW, at, 0, 0, 0);
            f.setPassengers(PIG, List.of(PIG + 2, PIG + 1));
            f.setPassengers(PIG + 1, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            PacketEntity boat = f.player.compensatedEntities.getEntity(PIG + 1);
            assertTrue(f.player.compensatedEntities.vehicles.isRiddenDrivenBoat(boat));
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            assertTrue(boat.clientPhysicalPosition.z < 0, "both boats are in one chunk");
            f.player.compensatedWorld.removeChunkLater(0, -1, f.player.lastTransactionSent.get());
            f.pongThrough(f.player.lastTransactionSent.get());
            var status = f.player.boatData.status;
            assertTrue(status != null && status != BoatEntityStatus.IN_AIR, "the boat is in no water: " + status);
            Object state = boat.blockEntityState;
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            assertEquals(status, f.player.boatData.status);
            assertEquals(state, boat.blockEntityState);
        }
    }

    /** A player carries the boat in any chunk, known or not. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_11", "V_26_2"})
    void aDrivenBoatOnAPlayerInAnUnknownChunkKeepsItsState(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.nettyScheduler.removeScheduler();
            f.place(START, Vec3.ZERO);
            f.water(new BlockPos(-2, (int) FLOOR_Y, -3), new BlockPos(8, (int) FLOOR_Y + 3, 3));
            f.addRemotePlayer(PIG, START, GameMode.SURVIVAL);
            f.player.compensatedEntities.addEntity(PIG + 1, EntityTypeIds.OAK_BOAT, START, 0, 0, 0);
            f.setPassengers(PIG, List.of(PIG + 1));
            f.setPassengers(PIG + 1, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            PacketEntity boat = f.player.compensatedEntities.getEntity(PIG + 1);
            assertTrue(f.player.compensatedEntities.vehicles.isRiddenDrivenBoat(boat));
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            // The boat reaches over the border of its chunk.
            var world = f.player.compensatedWorld;
            for (int x = -1; x <= 0; x++) {
                for (int z = -1; z <= 0; z++) world.removeChunkLater(x, z, f.player.lastTransactionSent.get());
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            var status = f.player.boatData.status;
            assertTrue(status != null && status != BoatEntityStatus.IN_AIR, "the boat is in no water: " + status);
            Object state = boat.blockEntityState;
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            assertEquals(status, f.player.boatData.status);
            assertEquals(state, boat.blockEntityState);
        }
    }

    /** The pig after each of six ticks in which its rider, holding no stick, turns; a sync starts its path. */
    private static List<String> turningTicks(ClientVersion version, boolean chunkHeld, boolean rot) throws Exception {
        try (var f = mounted(version, false)) {
            PacketEntity pig = pig(f);
            for (int tick = 0; tick < 2; tick++) f.rideTick();
            var world = f.player.compensatedWorld;
            sync(f);
            if (!chunkHeld) {
                world.removeChunkLater(0, 0, f.player.lastTransactionSent.get());
                f.pongThrough(f.player.lastTransactionSent.get());
                assertFalse(world.isClientEntityTickingChunk(0, 0));
            }
            List<String> states = new ArrayList<>();
            for (int tick = 0; tick < 6; tick++) {
                f.player.xRot += 15.0F;
                if (rot) f.rideTick();
                else f.tickEnd();
                states.add(pig.clientPhysicalPosition + " " + pig.deltaMovement + " "
                        + pig.newPacketLocation.hasActiveInterpolationTarget());
            }
            return states;
        }
    }

    /** The client forgets the root's chunk, ends {@code ticks} client ticks without ticking it, then reloads it. */
    private static void skipTicks(JavaTickFixture f, int ticks) {
        var world = f.player.compensatedWorld;
        var chunk = world.getChunk(0, 0);
        world.removeChunkLater(0, 0, f.player.lastTransactionSent.get());
        f.pongThrough(f.player.lastTransactionSent.get());
        assertFalse(world.isClientEntityTickingChunk(0, 0));
        for (int tick = 0; tick < ticks; tick++) f.tickEnd();
        world.putChunk(0, 0, chunk);
        assertTrue(world.isClientEntityTickingChunk(0, 0));
    }

    /** The server moves the pig by 0.9, which its client reaches in three ticks. */
    private static void sync(JavaTickFixture f) {
        var packet = new ClientboundEntityPositionSync(
                PIG, new PositionPath.Linear(new Vec3d(START.x + 0.9, START.y, START.z)), 0F, 0F, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static PacketEntity pig(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(PIG);
    }

    private static JavaTickFixture mounted(ClientVersion version, boolean controlled) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.nettyScheduler.removeScheduler();
        f.place(START, Vec3.ZERO);
        f.teleport(START, new RelativeFlag(0));
        f.player.compensatedEntities.addEntity(PIG, EntityTypeIds.PIG, START, 0, 0, 0);
        ((PacketEntityRideable) f.player.compensatedEntities.getEntity(PIG)).hasSaddle = true;
        if (controlled) {
            f.player
                    .getInventory()
                    .inventory
                    .setHeldItem(ItemUtil.modelItems().stack("minecraft:carrot_on_a_stick", 1));
        }
        f.setPassengers(PIG, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
