package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Entity#collide on a ridden vehicle's box: collideBoundingBox clips the move on each axis at the first shape in its
 * way, and a grounded vehicle whose horizontal move collides steps up to the lowest candidate height within its step
 * height that lets it move further.
 */
class VehicleWallCollisionTest {
    private static final int VEHICLE = 100;
    private static final double HORSE_HALF_WIDTH = 1.3964844F / 2.0;
    private static final double CAMEL_HALF_WIDTH = 1.7F / 2.0;
    private static final double BOAT_HALF_WIDTH = 1.375F / 2.0;
    /** LivingEntity#moveRelative: the ridden 0.98F input times getFrictionInfluencedSpeed on 0.6-friction ground. */
    private static final double HORSE_INPUT = (double) 0.98F * (0.225F * (0.21600002F / (0.6F * 0.6F * 0.6F)));

    private static final double CAMEL_INPUT = (double) 0.98F * (0.09F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    /** The gap a vehicle's box leaves to the wall in the stopping cases. */
    private static final double GAP = 0.001;

    private static final Vec3 CAPTURE_HAPPY_GHAST = new Vec3(0.31166499081405, FLOOR_Y, 0.60483034020788);
    private static final double HAPPY_GHAST_MAX_Z = CAPTURE_HAPPY_GHAST.z + 2.0;
    private static final Vec3 CAPTURE_SEAT = new Vec3(-2.35900561273564, FLOOR_Y, 3.34896297377384);
    /** HappyGhast's STAYS_STILL in the 26.3 metadata layout. */
    private static final int HAPPY_GHAST_STAYS_STILL = 19;

    private static final ByteBuffer NO_BYTES = ByteBuffer.allocate(0);
    private static final double GHAST_GAP = 0.005;
    /**
     * A ridden happy ghast's first move from rest: HappyGhast#getRiddenInput's forward 1 scaled by 3.9F times its 0.05
     * flying speed, through moveRelative at HappyGhast#travel's flying speed times 5F / 3F.
     */
    private static final double GHAST_FLIGHT = 3.9F * 0.05 * (double) (0.05F * 5.0F / 3.0F);

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void aHorseWalkingIntoAWallStopsAtIt() throws Exception {
        assertStopsAtTwoHighWall(EntityTypeIds.HORSE, HORSE_HALF_WIDTH, HORSE_INPUT);
    }

    /** A standing camel's 2.375-tall box reaches the top slabs on the next layer, so they stop it as a wall does. */
    @Test
    void aStandingCamelStopsAtTopSlabsAhead() throws Exception {
        int topSlab = slab("top");
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 2.0 - GAP - CAMEL_HALF_WIDTH);
        try (var f = ridden(EntityTypeIds.CAMEL, seat)) {
            fill(f, 65, 65, 2, 6, topSlab);
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            assertExact(f.rideTick(new Vec3(seat.x, seat.y, seat.z + GAP), true));
        }
        try (var f = ridden(EntityTypeIds.CAMEL, seat)) {
            fill(f, 65, 65, 2, 6, topSlab);
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            assertRejected(f.rideTick(new Vec3(seat.x, seat.y, seat.z + CAMEL_INPUT), true), "VehicleOffset");
        }
    }

    /**
     * A horse facing 45 degrees off a wall it touches: the wall clips the move's z at the gap and leaves its x, and the
     * step to the top of the first layer is still blocked by the second.
     */
    @Test
    void aHorseWalkingDiagonallyIntoAWallSlidesAlongIt() throws Exception {
        float yaw = -45.0F;
        float radians = yaw * (float) (Math.PI / 180.0);
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 2.0 - GAP - HORSE_HALF_WIDTH);
        try (var f = new JavaTickFixture()) {
            f.player.xRot = yaw;
            f.player.yRot = yaw;
            mountRidden(f, EntityTypeIds.HORSE, seat);
            fill(f, 64, 65, 2, 4, BlockIds.STONE.defaultState());
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            double x = seat.x - HORSE_INPUT * VanillaMath.sin(radians);
            assertExact(f.rideTick(new Vec3(x, seat.y, seat.z + GAP), true));
        }
    }

    /**
     * A horse facing 30 degrees off +z towards a two-high column ahead of its corner. Direction#axisStepOrder moves z,
     * the larger axis, before x: z passes beside the column and x stops at its face.
     */
    @Test
    void aHorsePassingAColumnCornerMovesItsLargerAxisFirst() throws Exception {
        float yaw = -30.0F;
        float radians = yaw * (float) (Math.PI / 180.0);
        Vec3 seat = new Vec3(2.0 - 0.05 - HORSE_HALF_WIDTH, FLOOR_Y, 2.0 - 0.1 - HORSE_HALF_WIDTH);
        try (var f = new JavaTickFixture()) {
            f.player.xRot = yaw;
            f.player.yRot = yaw;
            mountRidden(f, EntityTypeIds.HORSE, seat);
            column(f, 2, 2);
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            double z = seat.z + HORSE_INPUT * VanillaMath.cos(radians);
            assertExact(f.rideTick(new Vec3(2.0 - HORSE_HALF_WIDTH, seat.y, z), true));
        }
    }

    /** A horse 0.001 from a two-high wall with a boat beside it: the wall stops the horse at the gap. */
    @Test
    void aHorseBesideABoatStopsAtAWall() throws Exception {
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 2.0 - GAP - HORSE_HALF_WIDTH);
        for (boolean clipped : new boolean[] {true, false}) {
            try (var f = ridden(EntityTypeIds.HORSE, seat)) {
                f.player.compensatedEntities.addEntity(
                        VEHICLE + 1, EntityTypeIds.OAK_BOAT, new Vec3(3.0, FLOOR_Y, seat.z), 0, 0, 0);
                fill(f, 64, 65, 2, 4, BlockIds.STONE.defaultState());
                f.pongThrough(f.player.lastTransactionSent.get());
                f.input(FORWARD);
                assertExact(f.rideTick(seat, true));
                PredictionResult result =
                        f.rideTick(new Vec3(seat.x, seat.y, seat.z + (clipped ? GAP : HORSE_INPUT)), true);
                if (clipped) assertExact(result);
                else assertRejected(result, "VehicleOffset");
            }
        }
    }

    /**
     * A horse walking into a grounded boat 0.05 ahead: AbstractBoat#canBeCollidedWith admits it, so Entity#collide
     * steps the horse onto the boat's 0.5625 top within its step height, and the horse cannot pass through the boat.
     */
    @Test
    void aHorseStepsUpOntoABoat() throws Exception {
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 3.0 - 0.05 - BOAT_HALF_WIDTH - HORSE_HALF_WIDTH);
        for (boolean stepped : new boolean[] {true, false}) {
            try (var f = ridden(EntityTypeIds.HORSE, seat)) {
                f.player.compensatedEntities.addEntity(
                        VEHICLE + 1, EntityTypeIds.OAK_BOAT, new Vec3(0.5, FLOOR_Y, 3.0), 0, 0, 0);
                f.pongThrough(f.player.lastTransactionSent.get());
                f.input(FORWARD);
                assertExact(f.rideTick(seat, true));
                PredictionResult result =
                        f.rideTick(new Vec3(seat.x, FLOOR_Y + (stepped ? 0.5625 : 0.0), seat.z + HORSE_INPUT), true);
                if (stepped) assertExact(result);
                else assertRejected(result, "VehicleOffset");
            }
        }
    }

    /**
     * A horse walking into a closed shulker 0.05 ahead with stone over the shulker, so the step cannot clear it.
     * Shulker#canBeCollidedWith admits every entity while the shulker lives: the horse stops flat at its face.
     */
    @Test
    void aHorseStopsAtAShulkerUnderACeiling() throws Exception {
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 3.0 - 0.05 - HORSE_HALF_WIDTH);
        for (boolean clipped : new boolean[] {true, false}) {
            try (var f = ridden(EntityTypeIds.HORSE, seat)) {
                f.player.compensatedEntities.addEntity(
                        VEHICLE + 1, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 3.5), 0, 0, 0);
                fill(f, 66, 66, 3, 3, BlockIds.STONE.defaultState());
                f.pongThrough(f.player.lastTransactionSent.get());
                f.input(FORWARD);
                assertExact(f.rideTick(seat, true));
                PredictionResult result =
                        f.rideTick(new Vec3(seat.x, seat.y, seat.z + (clipped ? 0.05 : HORSE_INPUT)), true);
                if (clipped) assertExact(result);
                else assertRejected(result, "VehicleOffset");
            }
        }
    }

    /**
     * HappyGhast#canBeCollidedWith admits any entity while the client's STAYS_STILL is set, as it is while a player
     * stands on the ghast: a horse walking into it stops at its box. The geometry is a 26.3 capture shifted by (-164,
     * -190): the horse's box 0.04589 from the side of a grounded ghast, overlapping it by 0.027 along x.
     */
    @Test
    void aHorseStopsAtAHappyGhastStayingStill() throws Exception {
        assertExact(rideIntoHappyGhast(true, HAPPY_GHAST_MAX_Z + HORSE_HALF_WIDTH));
        assertRejected(rideIntoHappyGhast(true, CAPTURE_SEAT.z - HORSE_INPUT), "VehicleOffset");
    }

    /** Without STAYS_STILL the happy ghast admits no horse, so the horse walks through its box. */
    @Test
    void aHorseWalksThroughAHappyGhastNotStayingStill() throws Exception {
        assertExact(rideIntoHappyGhast(false, CAPTURE_SEAT.z - HORSE_INPUT));
        assertRejected(rideIntoHappyGhast(false, HAPPY_GHAST_MAX_Z + HORSE_HALF_WIDTH), "VehicleOffset");
    }

    /**
     * A ridden happy ghast flying forward 0.005 from another happy ghast: HappyGhast#canBeCollidedWith admits a happy
     * ghast against one that carries a passenger, so it stops at the gap, and passes one that carries none.
     */
    @Test
    void aRiddenHappyGhastStopsAtAnotherRiddenOne() throws Exception {
        assertExact(flyIntoHappyGhast(true, GHAST_GAP));
        assertRejected(flyIntoHappyGhast(true, GHAST_FLIGHT), "VehicleOffset");
        assertExact(flyIntoHappyGhast(false, GHAST_FLIGHT));
    }

    /**
     * ClientLevel#tickEntities steps the entities in the order the level added them: a ridden happy ghast meets one
     * added before it where this tick's interpolation leaves it, and one added after it where the last tick did.
     */
    @Test
    void aRiddenHappyGhastMeetsAnotherWhereItsPlaceInTheTickOrderPutsIt() throws Exception {
        assertExact(flyAtApproachingHappyGhast(true, GHAST_GAP));
        assertRejected(flyAtApproachingHappyGhast(true, GHAST_FLIGHT), "VehicleOffset");
        assertExact(flyAtApproachingHappyGhast(false, GHAST_FLIGHT));
        assertRejected(flyAtApproachingHappyGhast(false, GHAST_GAP), "VehicleOffset");
    }

    /** A horse facing -z towards a grounded happy ghast, ridden forward; its move after the input ends at {@code z}. */
    private static PredictionResult rideIntoHappyGhast(boolean staysStill, double z) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.xRot = 180.0F;
            mountRidden(f, EntityTypeIds.HORSE, CAPTURE_SEAT);
            f.player.compensatedEntities.addEntity(
                    VEHICLE + 1, EntityTypeIds.HAPPY_GHAST, CAPTURE_HAPPY_GHAST, 0, 0, 0);
            f.player.compensatedEntities.updateEntityMetadata(
                    VEHICLE + 1, List.of(new EntityMetadata.Entry(HAPPY_GHAST_STAYS_STILL, staysStill, NO_BYTES)));
            f.pongThrough(f.player.lastTransactionSent.get());
            PacketEntityHappyGhast ghast = (PacketEntityHappyGhast) f.player.compensatedEntities.getEntity(VEHICLE + 1);
            assertTrue(ghast.staysStill == staysStill
                    && ghast.getPossibleMovementCollisionBoxes().maxZ == HAPPY_GHAST_MAX_Z);
            f.input(FORWARD);
            assertExact(f.rideTick(CAPTURE_SEAT, true));
            return f.rideTick(new Vec3(CAPTURE_SEAT.x, CAPTURE_SEAT.y, z), true);
        }
    }

    /**
     * A happy ghast in body armor ridden forward along +z towards another happy ghast {@link #GHAST_GAP} ahead, which
     * carries a remote player when {@code otherRidden}; the move after the input moves the ghast by {@code dz}.
     */
    private static PredictionResult flyIntoHappyGhast(boolean otherRidden, double dz) throws Exception {
        return flyIntoHappyGhast(otherRidden, 0.0, false, dz);
    }

    /** The same flight towards a ridden happy ghast that steps up to {@link #GHAST_GAP} in the tick of the move. */
    private static PredictionResult flyAtApproachingHappyGhast(boolean otherTicksFirst, double dz) throws Exception {
        return flyIntoHappyGhast(true, 1.0, otherTicksFirst, dz);
    }

    private static PredictionResult flyIntoHappyGhast(
            boolean otherRidden, double approach, boolean otherTicksFirst, double dz) throws Exception {
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 0.0);
        try (var f = new JavaTickFixture()) {
            f.place(seat, Vec3.ZERO);
            f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
            f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.HAPPY_GHAST, seat, 0, 0, 0);
            ((PacketEntityHappyGhast) f.player.compensatedEntities.getEntity(VEHICLE)).hasBodyArmor = true;
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            Vec3 other = new Vec3(seat.x, FLOOR_Y, seat.z + 4.0 + GHAST_GAP);
            f.player.packetEntityReplication.addEntity(
                    VEHICLE + 1, EntityTypeIds.HAPPY_GHAST, other.add(0, 0, approach), 0, 0, 0, -1);
            f.pongThrough(f.player.lastTransactionSent.get());
            if (otherTicksFirst) f.player.compensatedEntities.getEntity(VEHICLE + 1).setClientTickOrder(-1L);
            if (otherRidden) {
                f.addRemotePlayer(VEHICLE + 2, other.add(0, 4, 0), GameMode.SURVIVAL);
                f.setPassengers(VEHICLE + 1, List.of(VEHICLE + 2));
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            // The move follows the client ticks CompensatedVehicleState tracks after a vehicle switch.
            for (int tick = 0; tick < 5; tick++) assertExact(f.rideTick(seat, true));
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            if (approach > 0.0) stepTo(f, VEHICLE + 1, other);
            return f.rideTick(new Vec3(seat.x, seat.y, seat.z + dz), true);
        }
    }

    /** An entity_position_sync whose path the entity's next interpolation step ends. */
    private static void stepTo(JavaTickFixture f, int entity, Vec3 to) {
        var path = new PositionPath.Stepped(List.of(new PositionPath.Step(new Vec3d(to.x, to.y, to.z), 1)));
        var packet = new ClientboundEntityPositionSync(entity, path, 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /**
     * LivingEntity#maxUpStep: a vehicle with a player controlling it steps at least 1.0, whatever its STEP_HEIGHT. An
     * explicit 0.6 still lets the ridden horse step onto a block, and 1.5 clears a block topped by a bottom slab.
     */
    @Test
    void aRiddenHorseStepsAtLeastAFullBlockWhateverItsStepHeight() throws Exception {
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 2.0 - 0.05 - HORSE_HALF_WIDTH);
        try (var f = ridden(EntityTypeIds.HORSE, seat)) {
            fill(f, 64, 64, 2, 4, BlockIds.STONE.defaultState());
            stepHeight(f, 0.6);
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            assertExact(f.rideTick(new Vec3(seat.x, FLOOR_Y + 1.0, seat.z + HORSE_INPUT), true));
        }
        try (var f = ridden(EntityTypeIds.HORSE, seat)) {
            fill(f, 64, 64, 2, 4, BlockIds.STONE.defaultState());
            fill(f, 65, 65, 2, 4, slab("bottom"));
            stepHeight(f, 1.5);
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            assertExact(f.rideTick(new Vec3(seat.x, FLOOR_Y + 1.5, seat.z + HORSE_INPUT), true));
        }
    }

    /**
     * A camel walking into a block topped by a bottom slab: the 1.0 candidate height still meets the slab, and the 1.5
     * one clears it.
     */
    @Test
    void aCamelStepsUpABlockAndASlab() throws Exception {
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 2.0 - 0.05 - CAMEL_HALF_WIDTH);
        try (var f = ridden(EntityTypeIds.CAMEL, seat)) {
            fill(f, 64, 64, 2, 4, BlockIds.STONE.defaultState());
            fill(f, 65, 65, 2, 4, slab("bottom"));
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            assertExact(f.rideTick(new Vec3(seat.x, FLOOR_Y + 1.5, seat.z + CAMEL_INPUT), true));
        }
    }

    /** A boat sliding on ice into a wall stops at it, and the collision zeroes its velocity there. */
    @Test
    void aBoatSlidingOnIceStopsAtAWall() throws Exception {
        double gap = 0.05;
        Vec3 start = new Vec3(0.5, FLOOR_Y, 2.0 - gap - BOAT_HALF_WIDTH);
        try (var f = new JavaTickFixture()) {
            iceFloor(f);
            fill(f, 64, 65, 2, 4, BlockIds.STONE.defaultState());
            mountBoat(f, start, new Vec3(0, 0, 0.4));

            Vec3 atWall = new Vec3(start.x, start.y, start.z + gap);
            assertExact(f.rideTick(atWall, true));
            assertExact(f.rideTick(atWall, true));
        }
    }

    /**
     * A vehicle 0.001 from a two-high wall, ridden forward: the input reaches the move one tick after it is sent, and
     * the move into the wall is clipped at the gap.
     */
    private static void assertStopsAtTwoHighWall(int type, double halfWidth, double input) throws Exception {
        Vec3 seat = new Vec3(0.5, FLOOR_Y, 2.0 - GAP - halfWidth);
        try (var f = ridden(type, seat)) {
            fill(f, 64, 65, 2, 4, BlockIds.STONE.defaultState());
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            assertExact(f.rideTick(new Vec3(seat.x, seat.y, seat.z + GAP), true));
        }
        try (var f = ridden(type, seat)) {
            fill(f, 64, 65, 2, 4, BlockIds.STONE.defaultState());
            f.input(FORWARD);
            assertExact(f.rideTick(seat, true));
            PredictionResult result = f.rideTick(new Vec3(seat.x, seat.y, seat.z + input), true);
            assertRejected(result, "VehicleOffset");
        }
    }

    private static JavaTickFixture ridden(int type, Vec3 seat) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        mountRidden(f, type, seat);
        return f;
    }

    /** A saddled {@code type} at {@code seat} with the player riding it, its pose settled. */
    private static void mountRidden(JavaTickFixture f, int type, Vec3 seat) {
        f.place(seat, Vec3.ZERO);
        f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
        f.player.compensatedEntities.addEntity(VEHICLE, type, seat, 0, 0, 0);
        ((PacketEntityHorse) f.player.compensatedEntities.getEntity(VEHICLE)).hasSaddle = true;
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertExact(f.rideTick(seat, true));
    }

    /** The server's UpdateAttributes setting the vehicle's step_height base to {@code value}. */
    private static void stepHeight(JavaTickFixture f, double value) {
        f.player.compensatedEntities.updateAttributes(
                VEHICLE, List.of(new AttributeSnapshot("minecraft:step_height", value, List.of())));
    }

    /** A boat at {@code start} on the ground carrying {@code velocity}, ridden with no keys held. */
    private static void mountBoat(JavaTickFixture f, Vec3 start, Vec3 velocity) {
        f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.OAK_BOAT, start, 0, 0, 0);
        PacketEntity boat = f.player.compensatedEntities.getEntity(VEHICLE);
        boat.onGround = true;
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(NO_KEYS);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(velocity);
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
    }

    /** {@code state} over x -3..3 on layers {@code y0..y1} and rows {@code z0..z1}. */
    private static void fill(JavaTickFixture f, int y0, int y1, int z0, int z1, int state) {
        PredictionScenarios.fill(f, -3, y0, z0, 3, y1, z1, state);
        settle(f);
    }

    /** A two-high stone column on the floor at {@code x, z}. */
    private static void column(JavaTickFixture f, int x, int z) {
        PredictionScenarios.fill(f, x, 64, z, x, 65, z, BlockIds.STONE.defaultState());
        settle(f);
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** Ice in place of the stone floor under x -3..3, z -3..1. */
    private static void iceFloor(JavaTickFixture f) {
        fill(f, FLOOR_Y - 1, FLOOR_Y - 1, -3, 1, block("minecraft:ice"));
    }

    private static int slab(String type) {
        var registry = DataTables.defaults().registry();
        return registry.with(block("minecraft:oak_slab"), "type", type);
    }

    private static int block(String id) {
        return DataTables.defaults().registry().block(id).defaultState();
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
