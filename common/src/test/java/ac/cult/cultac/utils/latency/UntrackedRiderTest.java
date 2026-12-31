package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.combat.EntityHitboxes;
import ac.cult.cultac.checks.impl.combat.EntityReach;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPositionWorlds;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.UnknownCollisionProvider;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.blockplace.ClientEntityQueries;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.data.packetentity.PacketEntityTrackXRot;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * Remote rider positions are derived from their compensated root at the reader's client-tick position. Their state
 * ticks with the root; reach, placement and collision read the seat, and dismount resumes ordinary interpolation there.
 */
class UntrackedRiderTest {
    private static final int SELF = 7;

    private static final int VEHICLE = 2000;

    private static final int MOUNTED = 2001;

    private static final int OWN_VEHICLE = 2100;

    private static final int CO_RIDER = 2101;

    private static final int BOAT_VEHICLE = 2200;

    private static final int RIDING_BOAT = 2201;

    private static final int MINECART = 2300;

    private static final int CART_SHULKER = 2301;

    private static final int SHULKER_MOUNT = 2400;

    private static final int OPEN_SHULKER = 2401;

    private static final int FAR_VEHICLE = 2500;

    private static final int CRYSTAL_VEHICLE = 2600;

    private static final int CRYSTAL = 2601;

    enum Client {
        LEGACY(ClientVersion.V_1_21_11),
        STEPPED(ClientVersion.V_26_3);

        final ClientVersion version;

        Client(ClientVersion version) {
            this.version = version;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void ridersOutsideTheOwnTreeAreUntrackedAndOwnTreeRidersAreNot(Client client) {
        CultPlayer player = world(client.version);
        try {
            CompensatedEntities entities = player.compensatedEntities;
            assertTrue(entities.isUntrackedRider(entity(player, MOUNTED)));
            assertFalse(entities.isUntrackedRider(entity(player, VEHICLE)), "a root is never a rider");
            mount(player, OWN_VEHICLE, CO_RIDER);
            assertTrue(entities.isUntrackedRider(entity(player, CO_RIDER)), "no own tree while the player walks");
            assertNull(entities.selfRidingRoot());

            mount(player, OWN_VEHICLE, CO_RIDER, SELF);
            assertSame(entity(player, OWN_VEHICLE), entities.selfRidingRoot());
            assertFalse(entities.isUntrackedRider(entity(player, CO_RIDER)));
            assertFalse(entities.isUntrackedRider(entities.playerEntity));
            assertTrue(entities.isUntrackedRider(entity(player, MOUNTED)));
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void remoteRidersExposeTheirSeatAndTickWithTheirRoot(Client client) {
        CultPlayer player = world(client.version);
        try {
            PacketEntity mounted = entity(player, MOUNTED);
            Vec3 before = mounted.clientPhysicalPosition;
            for (int tick = 1; tick <= 3; tick++) step(player, tick, VEHICLE);
            assertSame(before, mounted.clientPhysicalPosition, "a lazy rider allocated committed position vectors");
            SimpleCollisionBox seat = seatBox(player, VEHICLE, MOUNTED);
            assertBoxEquals(seat, mounted.getPossibleCollisionBoxes());
            assertBoxEquals(seat, mounted.getPossibleMovementCollisionBoxes());

            List<PacketEntity> ticked = new ArrayList<>();
            player.compensatedEntities.forEachTrackedEntity(ticked::add);
            player.compensatedEntities.tickClientEntities(ticked::add);
            assertTrue(ticked.contains(mounted), "a remote rider never ran its state tick");
            assertTrue(ticked.contains(entity(player, VEHICLE)));
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void mountedTargetsAreMeasuredForReachAtTheirSeat(Client client) {
        CultPlayer player = world(client.version);
        try {
            // Control: the same far attack on an unmounted target flags.
            attack(player, CO_RIDER);
            double flagged = reachViolations(player);
            assertTrue(flagged > 0, "the harness cannot flag reach");

            attack(player, MOUNTED);
            assertTrue(reachViolations(player) > flagged, "a remote rider bypassed reach");

            // Moving the root moves the picked rider box too; its stale spawn remains twelve blocks away.
            PacketEntity root = entity(player, VEHICLE);
            root.setPositionRaw(GetBoundingBox.getPacketEntityBoundingBox(player, 2.0, 62.2, 0.0, root));
            player.packetStateData.acceptedClientTick++;
            player.packetEntityReplication.onPlayerTickEnd(null);
            player.xRot = -90.0F;
            player.yRot = 30.0F;
            double beforeNear = reachViolations(player);
            attack(player, MOUNTED);
            assertEquals(beforeNear, reachViolations(player), "a legal attack used the rider's stale spawn box");
        } finally {
            close(player);
        }
    }

    /**
     * ServerEntity#sendChanges sends a passenger no position, so a mounted end crystal's last packet stays where it
     * spawned while Entity#positionRider seats it. The client picks its 2 by 2 box at that seat.
     */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aMountedEndCrystalIsMeasuredForReachAtItsSeat(Client client) {
        CultPlayer player = world(client.version);
        try {
            add(player, CRYSTAL_VEHICLE, EntityTypeIds.ZOMBIE, 12, 0);
            add(player, CRYSTAL, EntityTypeIds.END_CRYSTAL, 12, 0);
            mount(player, CRYSTAL_VEHICLE, CRYSTAL);
            // Control: twelve blocks away the attack flags.
            attack(player, CRYSTAL);
            double flagged = reachViolations(player);
            assertTrue(flagged > 0, "the harness cannot flag reach");

            PacketEntity root = entity(player, CRYSTAL_VEHICLE);
            root.setPositionRaw(GetBoundingBox.getPacketEntityBoundingBox(player, 2.0, 62.2, 0.0, root));
            player.packetStateData.acceptedClientTick++;
            player.packetEntityReplication.onPlayerTickEnd(null);
            assertBoxEquals(
                    seatBox(player, CRYSTAL_VEHICLE, CRYSTAL), entity(player, CRYSTAL).getPossibleCollisionBoxes());
            player.xRot = -90.0F;
            player.yRot = 0.0F;
            attack(player, CRYSTAL);
            assertEquals(flagged, reachViolations(player), "a legal attack used the crystal's stale spawn box");
        } finally {
            close(player);
        }
    }

    /**
     * Entity#startRiding first calls stopRiding, which moves nothing on the client: a rider sent straight onto another
     * vehicle keeps its last seat until Entity#positionRider seats it there. A new vehicle in a chunk that does not
     * tick never runs that positionRider, so a legal attack on the kept seat stays legal.
     */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aRiderSentStraightOntoANonTickingVehicleKeepsItsLastSeat(Client client) {
        CultPlayer player = world(client.version);
        try {
            add(player, FAR_VEHICLE, EntityTypeIds.ZOMBIE, 40, 0);
            PacketEntity root = entity(player, VEHICLE);
            root.setPositionRaw(GetBoundingBox.getPacketEntityBoundingBox(player, 2.0, 62.2, 0.0, root));
            player.packetStateData.acceptedClientTick++;
            player.packetEntityReplication.onPlayerTickEnd(null);
            PacketEntity mounted = entity(player, MOUNTED);
            SimpleCollisionBox seat = seatBox(player, VEHICLE, MOUNTED);
            assertBoxEquals(seat, mounted.getPossibleCollisionBoxes());

            mount(player, FAR_VEHICLE, MOUNTED);
            assertSame(entity(player, FAR_VEHICLE), mounted.getRiding());
            assertFalse(player.compensatedEntities.isTicking(entity(player, FAR_VEHICLE)));
            assertTrue(mounted.getPossibleCollisionBoxes().isIntersected(seat), "the rider lost its last seat");
            player.packetStateData.acceptedClientTick++;
            player.packetEntityReplication.onPlayerTickEnd(null);
            assertTrue(mounted.getPossibleCollisionBoxes().isIntersected(seat), "a non-ticking vehicle seated it");

            player.xRot = -90.0F;
            player.yRot = 30.0F;
            double before = reachViolations(player);
            attack(player, MOUNTED);
            assertEquals(before, reachViolations(player), "a legal attack used the rider's stale spawn box");
        } finally {
            close(player);
        }
    }

    /**
     * ClientLevel#tickPassenger interpolates a living rider before LivingEntity#aiStep pushes and Entity#positionRider
     * reseats it. Through 1.21.4 a rotation-only packet calls LivingEntity#lerpTo(lerpTargetX(), ...): the seat the
     * rider holds when it arrives, which aiStep lerps toward while its vehicle moves on. From 1.21.9
     * InterpolationHandler#interpolate carries that target along each reseat, so the rider pushes from its seat.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_3"})
    void aRotationOnlyPacketLerpsALegacyRiderTowardItsOldSeatBeforeItPushes(ClientVersion version) {
        CultPlayer player = world(version);
        try {
            PacketEntity root = entity(player, VEHICLE);
            PacketEntity mounted = entity(player, MOUNTED);
            SimpleCollisionBox near = new SimpleCollisionBox(-64, 0, -64, 64, 128, 64);
            List<Double> seats = new ArrayList<>(), pushes = new ArrayList<>();
            root.setPositionRaw(GetBoundingBox.getPacketEntityBoundingBox(player, 2.0, 64, 0.0, root));
            player.packetStateData.acceptedClientTick++;
            player.packetEntityReplication.onPlayerTickEnd(null);
            seats.add(centerX(mounted.getPossibleCollisionBoxes()));
            rotate(player, MOUNTED, 90.0F);
            for (int tick = 1; tick <= 3; tick++) {
                root.setPositionRaw(GetBoundingBox.getPacketEntityBoundingBox(player, 2.0 + tick * 0.5, 64, 0.0, root));
                player.packetStateData.acceptedClientTick++;
                var boxes = player.compensatedEntities.untrackedRiderPushBoxes(
                        mounted, near, new SimpleCollisionBox(), new SimpleCollisionBox());
                assertEquals(1, boxes.size());
                pushes.add(centerX(boxes.getFirst()));
                player.packetEntityReplication.onPlayerTickEnd(null);
                seats.add(centerX(mounted.getPossibleCollisionBoxes()));
            }
            assertEquals(List.of(2.0, 2.5, 3.0, 3.5), seats);
            List<Double> expected = version.isOlderThan(ClientVersion.V_1_21_5)
                    ? List.of(2.0, 2.5 + (2.0 - 2.5) / 2, 2.0)
                    : List.of(2.0, 2.5, 3.0);
            assertEquals(expected, pushes);
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void untrackedRidersCollideAtTheirSeat(Client client) {
        CultPlayer player = world(client.version);
        try {
            player.packetEntityReplication.onPlayerTickEnd(null);
            PacketEntity vehicle = entity(player, BOAT_VEHICLE);
            PacketEntity boat = entity(player, RIDING_BOAT);
            assertTrue(player.compensatedEntities.isUntrackedRider(boat));
            Vec3 at = boat.clientPhysicalPosition;
            Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(vehicle, boat, player);
            SimpleCollisionBox seatBox =
                    GetBoundingBox.getPacketEntityBoundingBox(player, seat.x, seat.y, seat.z, boat);
            List<SimpleCollisionBox> unknown = unknownCollisions(player, at);
            assertEquals(2, unknown.size(), "Entity#canCollideWith admits a riding boat like any other: " + unknown);
            assertContainsBox(vehicle.getPossibleMovementCollisionBoxes(), unknown);
            assertContainsBox(seatBox, unknown);

            // It dismounts from the seat it collided at.
            mount(player, BOAT_VEHICLE);
            assertFalse(player.compensatedEntities.isUntrackedRider(boat));
            unknown = unknownCollisions(player, at);
            assertEquals(2, unknown.size());
            assertContainsBox(seatBox, unknown);
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void closedShulkerRidingAMinecartCollidesAtItsSeat(Client client) {
        CultPlayer player = world(client.version);
        try {
            int minecart = EntityTypes.defaults().byKey("minecraft:minecart").id();
            add(player, MINECART, minecart, -20.5, 8.5);
            add(player, CART_SHULKER, EntityTypeIds.SHULKER, -20.5, 8.5);
            mount(player, MINECART, CART_SHULKER);
            player.packetStateData.acceptedClientTick++;
            player.packetEntityReplication.onPlayerTickEnd(null);
            assertTrue(player.compensatedEntities.isUntrackedRider(entity(player, CART_SHULKER)));

            // EntityTypes#MINECART seats a rider 0.1875 above the cart, and a closed shell is the unit box over it, so
            // a player on the block beside the cart's floor steps 0.1875 up onto it.
            SimpleCollisionBox shell = new SimpleCollisionBox(-21.0, 64.1875, 8.0, -20.0, 65.1875, 9.0);
            List<SimpleCollisionBox> unknown = unknownCollisions(player, new Vec3(-20.5, 65.0, 8.5));
            assertEquals(1, unknown.size(), "the minecart itself never collides with a player: " + unknown);
            assertContainsBox(shell, unknown);
            Vec3 beside = new Vec3(-21.5, 65.0, 8.5);
            assertTrue(UnknownCollisionProvider.hasEntityCollision(
                    player, beside, new SimpleCollisionBox(-21.2, 65.0, 8.2, -20.6, 65.1, 8.8)));
            assertFalse(UnknownCollisionProvider.hasEntityCollision(
                    player, beside, new SimpleCollisionBox(-21.2, 65.19, 8.2, -20.6, 66.0, 8.8)));
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void untrackedShulkerRiderPeeksAtItsSeat(Client client) {
        CultPlayer player = world(client.version);
        try {
            CompensatedEntities entities = player.compensatedEntities;
            // ClientLevel#tickPassenger ticks the rider only in a chunk that ticks entities.
            var column = new CompensatedWorld.CachedChunk(new CompensatedWorld.CachedSection[24], 0);
            player.compensatedWorld.addToCache(column, 1, 0);
            add(player, SHULKER_MOUNT, EntityTypeIds.PLAYER, 20.5, 0.5);
            add(player, OPEN_SHULKER, EntityTypeIds.SHULKER, 20.5, 0.5);
            mount(player, SHULKER_MOUNT, OPEN_SHULKER);
            player.packetEntityReplication.onPlayerTickEnd(null);
            var shulker = (PacketEntityShulker) entity(player, OPEN_SHULKER);
            assertTrue(entities.isUntrackedRider(shulker));
            assertShell(
                    1.0, seatBox(player, SHULKER_MOUNT, OPEN_SHULKER), entities.untrackedRiderCollisionBox(shulker));

            // Shulker#onPeekAmountChange opens it upward from its seat, moving what the opened part meets.
            player.packetStateData.acceptedClientTick++;
            shulker.onShapeData(null, (byte) 100);
            List<ClientBlockEntityPass.ShulkerPeek> opening = new ArrayList<>(entities.shulkerPeekMoves(true));
            opening.addAll(entities.shulkerPeekMoves(false));
            assertEquals(1, opening.size(), "an opening rider moved nothing");
            assertEquals(
                    seatBox(player, SHULKER_MOUNT, OPEN_SHULKER).maxY,
                    opening.getFirst().vanilla().area().minY,
                    1.0E-6);
            assertTrue(opening.getFirst().vanilla().movement().y > 0.0D);
            for (int tick = 1; tick <= 25; tick++) step(player, tick, VEHICLE);
            assertShell(
                    2.0, seatBox(player, SHULKER_MOUNT, OPEN_SHULKER), entities.untrackedRiderCollisionBox(shulker));

            // Shulker#setPos clears DATA_PEEK_ID on the client once positionRider moves it into another block.
            for (int tick = 26; tick <= 28; tick++) step(player, tick, SHULKER_MOUNT);
            for (int tick = 29; tick <= 55; tick++) step(player, tick, VEHICLE);
            assertShell(
                    1.0, seatBox(player, SHULKER_MOUNT, OPEN_SHULKER), entities.untrackedRiderCollisionBox(shulker));
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void seatChangesAtTheRiderTickAndMovementReadsUseTheCorrectSide(Client client) {
        CultPlayer player = world(client.version);
        try {
            CompensatedEntities entities = player.compensatedEntities;
            PacketEntity rider = entity(player, MOUNTED);
            PacketEntity root = entity(player, VEHICLE);
            SimpleCollisionBox spawn = rider.getPossibleMovementCollisionBoxes();
            assertEquals(64.0, spawn.minY, 0.0, "set_passengers must not run positionRider");
            player.packetEntityReplication.onPlayerTickEnd(null);
            SimpleCollisionBox seated = rider.getPossibleMovementCollisionBoxes();
            // Avatar's passenger point is height 1.8F; its rider's VEHICLE attachment is 0.6 above its feet.
            assertEquals(64.0 + (double) 1.8F - 0.6D, seated.minY, 0.0);

            player.packetStateData.acceptedClientTick++;
            root.setPositionRaw(GetBoundingBox.getPacketEntityBoundingBox(player, 25.0, 64.0, 0.0, root));
            assertBoxEquals(seated, rider.getPossibleMovementCollisionBoxes());
            entities.beginMovementPositionReads();
            try {
                long order = entities.clientTickOrder(root);
                entities.setPassTickedThroughOrder(order - 1);
                assertBoxEquals(seated, rider.getPossibleMovementCollisionBoxes());
                entities.setPassTickedThroughOrder(order);
                SimpleCollisionBox next = rider.getPossibleMovementCollisionBoxes();
                assertEquals(25.0, (next.minX + next.maxX) / 2, 0.0);
                assertEquals(seated.minY, next.minY, 0.0);
            } finally {
                entities.setPassTickedThroughOrder(Long.MIN_VALUE);
                entities.endMovementPositionReads();
            }
            assertBoxEquals(seated, rider.getPossibleMovementCollisionBoxes());
            player.packetEntityReplication.onPlayerTickEnd(null);
            SimpleCollisionBox committed = rider.getPossibleMovementCollisionBoxes();
            assertEquals(25.0, (committed.minX + committed.maxX) / 2, 0.0);

            // A deferred reader can still replay the side before the already committed rider tick.
            entities.beginMovementPositionReads();
            try {
                entities.setPassTickedThroughOrder(entities.clientTickOrder(root) - 1);
                assertBoxEquals(seated, rider.getPossibleMovementCollisionBoxes());
            } finally {
                entities.setPassTickedThroughOrder(Long.MIN_VALUE);
                entities.endMovementPositionReads();
            }
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void placementSeesARemoteRiderAboveItsVehicle(Client client) {
        CultPlayer player = world(client.version);
        try {
            player.packetEntityReplication.onPlayerTickEnd(null);
            for (PacketEntity entity : player.compensatedEntities.entityMap.values()) {
                if (entity instanceof PacketEntityPlayer remote)
                    remote.profile = new UUID(0, entity.getEntityId());
            }
            var queries = new ClientEntityQueries(player);
            var occupied = new Box(11.9, 66.0, -0.1, 12.1, 66.5, 0.1);
            assertTrue(queries.hasEntityIn(occupied));
            assertFalse(queries.isUnobstructed(Shapes.create(occupied)));
            var empty = new Box(11.9, 68.0, -0.1, 12.1, 68.5, 0.1);
            assertFalse(queries.hasEntityIn(empty));
            assertTrue(queries.isUnobstructed(Shapes.create(empty)));
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void frozenRiderKeepsItsSeatAndIndependentShoveUntilItTicksAgain(Client client) {
        CultPlayer player = world(client.version);
        try {
            CompensatedEntities entities = player.compensatedEntities;
            mount(player, OWN_VEHICLE, CO_RIDER);
            player.packetEntityReplication.onPlayerTickEnd(null);
            PacketEntity root = entity(player, OWN_VEHICLE), rider = entity(player, CO_RIDER);
            SimpleCollisionBox seat = rider.getPossibleMovementCollisionBoxes();
            player.packetStateData.acceptedClientTick++;
            player.packetStateData.serverTicksFrozen = true;
            root.setPositionRaw(GetBoundingBox.getPacketEntityBoundingBox(player, 14.0, 64.0, 4.0, root));
            player.packetEntityReplication.onPlayerTickEnd(null);
            assertBoxEquals(seat, rider.getPossibleMovementCollisionBoxes());

            SimpleCollisionBox shoved = seat.copy().offset(0.51, 0, 0);
            rider.recordRiderPushBox(entities.beginRiderPushPass(), shoved);
            entities.beginRiderPushPass(); // an empty later pass cannot put a frozen rider back on its seat
            assertBoxEquals(shoved, rider.getPossibleMovementCollisionBoxes());
            // A later setPos from a packet replaces the shove before the next rideTick, even while frozen.
            SimpleCollisionBox synced = shoved.copy().offset(0.25, 0, 0);
            rider.setPositionRaw(synced);
            assertBoxEquals(synced, rider.getPossibleMovementCollisionBoxes());
            player.packetStateData.acceptedClientTick++;
            player.packetStateData.serverTicksFrozen = false;
            player.packetEntityReplication.onPlayerTickEnd(null);
            assertEquals(
                    14.0,
                    (rider.getPossibleMovementCollisionBoxes().minX + rider.getPossibleMovementCollisionBoxes().maxX)
                            / 2,
                    0.0);
            assertBoxEquals(seatBox(player, OWN_VEHICLE, CO_RIDER), rider.getPossibleMovementCollisionBoxes());
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aRotatingBoatSeatPreviewMatchesItsCommittedRiderTick(Client client) {
        CultPlayer player = world(client.version);
        try {
            add(player, 2500, EntityTypeIds.PIG, -12, 0);
            mount(player, BOAT_VEHICLE, 2500, RIDING_BOAT);
            player.packetEntityReplication.onPlayerTickEnd(null);
            var root = (PacketEntityTrackXRot) entity(player, BOAT_VEHICLE);
            PacketEntity rider = entity(player, RIDING_BOAT);
            SimpleCollisionBox before = rider.getPossibleMovementCollisionBoxes();
            root.packetYaw = 90;
            root.steps = 3;
            player.packetStateData.acceptedClientTick++;
            SimpleCollisionBox preview;
            player.compensatedEntities.beginMovementPositionReads();
            try {
                player.compensatedEntities.setPassTickedThroughOrder(player.compensatedEntities.clientTickOrder(root));
                preview = rider.getPossibleMovementCollisionBoxes();
            } finally {
                player.compensatedEntities.setPassTickedThroughOrder(Long.MIN_VALUE);
                player.compensatedEntities.endMovementPositionReads();
            }
            assertTrue(Math.abs(preview.minX - before.minX) > 0.1, "the next yaw never rotated the rear seat");
            player.packetEntityReplication.onPlayerTickEnd(null);
            assertBoxEquals(preview, rider.getPossibleMovementCollisionBoxes());
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aRearingHorseSeatPreviewMatchesItsCommittedRiderTick(Client client) {
        CultPlayer player = world(client.version);
        try {
            add(player, 2500, EntityTypeIds.HORSE, 12, 0);
            add(player, 2501, EntityTypeIds.ZOMBIE, 12, 0);
            mount(player, 2500, 2501);
            var root = (PacketEntityHorse) entity(player, 2500);
            root.isRearing = true;
            player.packetEntityReplication.onPlayerTickEnd(null);
            PacketEntity rider = entity(player, 2501);
            SimpleCollisionBox before = rider.getPossibleMovementCollisionBoxes();
            player.packetStateData.acceptedClientTick++;
            SimpleCollisionBox preview;
            player.compensatedEntities.beginMovementPositionReads();
            try {
                player.compensatedEntities.setPassTickedThroughOrder(player.compensatedEntities.clientTickOrder(root));
                preview = rider.getPossibleMovementCollisionBoxes();
            } finally {
                player.compensatedEntities.setPassTickedThroughOrder(Long.MIN_VALUE);
                player.compensatedEntities.endMovementPositionReads();
            }
            assertTrue(preview.minY > before.minY, "the next horse animation never raised the rider");
            player.packetEntityReplication.onPlayerTickEnd(null);
            assertBoxEquals(preview, rider.getPossibleMovementCollisionBoxes());
        } finally {
            close(player);
        }
    }

    private static void assertContainsBox(SimpleCollisionBox expected, List<SimpleCollisionBox> boxes) {
        for (SimpleCollisionBox box : boxes) {
            if (Math.abs(box.minX - expected.minX) < 1.0E-9
                    && Math.abs(box.minY - expected.minY) < 1.0E-9
                    && Math.abs(box.minZ - expected.minZ) < 1.0E-9
                    && Math.abs(box.maxX - expected.maxX) < 1.0E-9
                    && Math.abs(box.maxY - expected.maxY) < 1.0E-9
                    && Math.abs(box.maxZ - expected.maxZ) < 1.0E-9) return;
        }
        throw new AssertionError("no " + expected + " in " + boxes);
    }

    // The position box positionRider gives rider on vehicle, a root that holds one place.
    private static SimpleCollisionBox seatBox(CultPlayer player, int vehicle, int rider) {
        PacketEntity mounted = entity(player, rider);
        Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(entity(player, vehicle), mounted, player);
        return GetBoundingBox.getPacketEntityBoundingBox(player, seat.x, seat.y, seat.z, mounted);
    }

    // A shulker shell rising height blocks above seat, attached to the floor.
    private static void assertShell(double height, SimpleCollisionBox seat, SimpleCollisionBox shell) {
        assertNotNull(shell);
        assertEquals(seat.minX, shell.minX, 1.0E-9);
        assertEquals(seat.minY, shell.minY, 1.0E-9);
        assertEquals(seat.minZ, shell.minZ, 1.0E-9);
        assertEquals(seat.maxX, shell.maxX, 1.0E-9);
        assertEquals(seat.minY + height, shell.maxY, 1.0E-6);
        assertEquals(seat.maxZ, shell.maxZ, 1.0E-9);
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void dismountResumesTrackingFromTheCurrentSeat(Client client) {
        CultPlayer player = world(client.version);
        try {
            PacketEntity vehicle = entity(player, VEHICLE);
            PacketEntity mounted = entity(player, MOUNTED);
            Vec3 frozen = mounted.clientPhysicalPosition;
            for (int tick = 1; tick <= 4; tick++) step(player, tick, VEHICLE);
            Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(vehicle, mounted, player);
            assertNotEquals(frozen.x, seat.x, 1.0E-9, "the vehicle never moved away from the frozen position");

            mount(player, VEHICLE);
            assertNull(mounted.getRiding());
            assertFalse(player.compensatedEntities.isUntrackedRider(mounted));
            SimpleCollisionBox seatBox =
                    GetBoundingBox.getPacketEntityBoundingBox(player, seat.x, seat.y, seat.z, mounted);
            assertEquals(seat, mounted.clientPhysicalPosition);
            assertBoxEquals(seatBox, mounted.getPossibleCollisionBoxes());
            assertBoxEquals(seatBox, mounted.getPossibleMovementCollisionBoxes());
            assertNull(mounted.oldPacketLocation);

            // Its own movements take over through the normal interpolation path, starting from the seat.
            step(player, 5, MOUNTED);
            SimpleCollisionBox first = mounted.getPossibleCollisionBoxes();
            assertTrue(first.minX > frozen.x, "tracking resumed from the frozen position: " + first);
            for (int tick = 6; tick <= 12; tick++) step(player, tick, MOUNTED);
            SimpleCollisionBox last = mounted.getPossibleCollisionBoxes();
            assertTrue(last.minX > first.minX + 1.0, "the dismounted rider stopped following its moves: " + last);
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void removingTheVehicleSettlesItsUntrackedRiders(Client client) {
        CultPlayer player = world(client.version);
        try {
            PacketEntity vehicle = entity(player, VEHICLE);
            PacketEntity mounted = entity(player, MOUNTED);
            for (int tick = 1; tick <= 3; tick++) step(player, tick, VEHICLE);
            Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(vehicle, mounted, player);
            player.compensatedEntities.removeEntity(VEHICLE);
            assertNull(mounted.getRiding());
            assertEquals(seat, mounted.clientPhysicalPosition);
        } finally {
            close(player);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void ownTreeCoRidersKeepTheirSeatWhenTheyDismount(Client client) {
        CultPlayer player = world(client.version);
        try {
            mount(player, OWN_VEHICLE, CO_RIDER, SELF);
            for (int tick = 1; tick <= 3; tick++) step(player, tick, OWN_VEHICLE);
            PacketEntity coRider = entity(player, CO_RIDER);
            SimpleCollisionBox seat = coRider.getPossibleMovementCollisionBoxes();
            Vec3 desync = coRider.desyncClientPos;
            mount(player, OWN_VEHICLE, SELF);
            assertNull(coRider.getRiding());
            SimpleCollisionBox left = coRider.getPossibleMovementCollisionBoxes();
            assertEquals((seat.minX + seat.maxX) / 2, (left.minX + left.maxX) / 2, 1.0E-9, "left its seat: " + left);
            assertEquals((seat.minZ + seat.maxZ) / 2, (left.minZ + left.maxZ) / 2, 1.0E-9, "left its seat: " + left);
            assertEquals(seat.minY, left.minY, 0.04, "left its seat: " + left);
            assertSame(desync, coRider.desyncClientPos);
        } finally {
            close(player);
        }
    }

    private static void assertBoxEquals(SimpleCollisionBox expected, SimpleCollisionBox actual) {
        assertEquals(expected.minX, actual.minX, 0.0);
        assertEquals(expected.minY, actual.minY, 0.0);
        assertEquals(expected.minZ, actual.minZ, 0.0);
        assertEquals(expected.maxX, actual.maxX, 0.0);
        assertEquals(expected.maxY, actual.maxY, 0.0);
        assertEquals(expected.maxZ, actual.maxZ, 0.0);
    }

    private static CultPlayer world(ClientVersion version) {
        CultPlayer player = trackingPlayer(version);
        player.entityID = SELF;
        player.x = 0;
        player.y = 64;
        player.z = 0;
        // The world also ticks non-player riders, including the boat and shulker cases.
        var column = new CompensatedWorld.CachedChunk(new CompensatedWorld.CachedSection[24], 0);
        for (int x = -2; x <= 1; x++) {
            player.compensatedWorld.addToCache(column, x, -1);
            player.compensatedWorld.addToCache(column, x, 0);
        }
        add(player, VEHICLE, EntityTypeIds.PLAYER, 12, 0);
        add(player, MOUNTED, EntityTypeIds.PLAYER, 12, 0);
        add(player, OWN_VEHICLE, EntityTypeIds.ZOMBIE, 10, 4);
        add(player, CO_RIDER, EntityTypeIds.ZOMBIE, 10, 4);
        add(player, BOAT_VEHICLE, EntityTypeIds.OAK_BOAT, -12, 0);
        add(player, RIDING_BOAT, EntityTypeIds.OAK_BOAT, -12, 0);
        mount(player, VEHICLE, MOUNTED);
        mount(player, BOAT_VEHICLE, RIDING_BOAT);
        return player;
    }

    private static final List<Class<? extends ReachCheck>> REACH = List.of(PlayerReach.class, EntityReach.class);

    private static final List<Class<? extends Check>> REACH_FLAGS =
            List.of(PlayerReach.class, EntityReach.class, PlayerHitboxes.class, EntityHitboxes.class);

    private static double reachViolations(CultPlayer player) {
        double violations = 0;
        for (Class<? extends Check> check : REACH_FLAGS) violations += player.checkManager.getCheck(check).violations;
        return violations;
    }

    private static void attack(CultPlayer player, int target) {
        var packet = new ServerboundInteract(target, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
        for (Class<? extends ReachCheck> check : REACH)
            player.checkManager.getCheck(check).onInteract(event, player, packet);
        for (Class<? extends ReachCheck> check : REACH)
            player.checkManager.getCheck(check).onPlayerTickEnd(null);
    }

    // The entity colliders around at, outside any vehicle.
    private static List<SimpleCollisionBox> unknownCollisions(CultPlayer player, Vec3 at) {
        SimpleCollisionBox query = new SimpleCollisionBox(at.x - 4, at.y - 4, at.z - 4, at.x + 4, at.y + 4, at.z + 4);
        return EntityPositionWorlds.colliders(player, player.compensatedEntities.getSelf(), at, query);
    }

    private static void step(CultPlayer player, int tick, int mover) {
        var replication = player.packetEntityReplication;
        PacketSendEvent<?> event = move(player, mover, 4096, 0);
        event.getTasksAfterSend().forEach(Runnable::run);
        ((EmbeddedChannel) player.user.getChannel()).runPendingTasks();
        player.onEndOfTickEvent(tick);
        acknowledgeThrough(player, player.lastTransactionSent.get());
        replication.onPlayerTickEnd(null);
    }

    private static void add(CultPlayer player, int id, int type, double x, double z) {
        player.packetEntityReplication.addEntity(id, type, new Vec3(x, 64, z), 0, 0, 0, -1);
    }

    private static void mount(CultPlayer player, int vehicle, int... passengers) {
        player.compensatedEntities.vehicles.applyVehiclePassengers(vehicle, passengers);
    }

    private static PacketEntity entity(CultPlayer player, int id) {
        PacketEntity entity = player.compensatedEntities.getEntity(id);
        assertNotNull(entity, "entity " + id);
        return entity;
    }

    private static PacketSendEvent<?> move(CultPlayer player, int id, int dx, int dz) {
        var move = new ClientboundMoveEntity(
                id, new EntityDelta.Linear((short) dx, (short) 0, (short) dz), 0, 0, true, true, false);
        var event =
                new PacketSendEvent<>(player.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, move, false);
        player.packetEntityReplication.onMoveEntity(event, player, move);
        return event;
    }

    private static double centerX(SimpleCollisionBox box) {
        return (box.minX + box.maxX) / 2;
    }

    /** A rotation-only move_entity, which ServerEntity#sendChanges sends a passenger, handled and answered. */
    private static void rotate(CultPlayer player, int id, float yaw) {
        var rot = new ClientboundMoveEntity(
                id, new EntityDelta.Linear((short) 0, (short) 0, (short) 0), yaw, 0, true, false, true);
        var event =
                new PacketSendEvent<>(player.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, rot, false);
        player.packetEntityReplication.onMoveEntity(event, player, rot);
        event.getTasksAfterSend().forEach(Runnable::run);
        ((EmbeddedChannel) player.user.getChannel()).runPendingTasks();
        acknowledgeThrough(player, player.lastTransactionSent.get());
    }

    private static void acknowledgeThrough(CultPlayer player, int transaction) {
        for (int id = player.lastTransactionReceived.get() + 1; id <= transaction; id++) {
            player.lastTransactionReceived.set(id);
            player.latencyUtils.handleNettySyncTransaction(id);
        }
    }

    private static CultPlayer trackingPlayer(ClientVersion version) {
        OfflineCultTestBootstrap.installConfig();
        User user = TestUsers.create(
                new User.Profile(UUID.randomUUID(), ".Rider_Untracked"),
                new EmbeddedChannel(),
                OfflineCultTestBootstrap.platformConnection());
        CultPlayer player = new CultPlayer(user);
        user.bind(Mockito.mock(PlatformPlayer.class));
        try {
            Field resolved = CultPlayer.class.getDeclaredField("resolvedClientVersion");
            resolved.setAccessible(true);
            resolved.set(player, version);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return player;
    }

    private static void close(CultPlayer player) {
        Object channel = player.user.getChannel();
        player.onRemove();
        if (channel instanceof EmbeddedChannel embedded) {
            embedded.runPendingTasks();
            embedded.finishAndReleaseAll();
        }
    }
}
