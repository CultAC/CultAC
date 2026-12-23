package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A client paddles a boat over water, holds shift and the server dismounts it onto the boat's top. The client's boat
 * stays where its last ServerboundMoveVehiclePacket put it, which can be a rounding error above the position the
 * server placed the player from. Player#canPlayerFitWithinBlocksAndEntitiesWhen deflates the crouching box by 1.0E-7,
 * and EntityGetter#getEntityCollisions inflates it by the same 1.0E-7 before AABB#intersects, so any overlap with the
 * boat leaves the crouching pose unfit: LocalPlayer#aiStep does not crouch, the move is unslowed and the sprint may
 * start. Positions come from a 1.21.11 client's capture, moved next to the fixture's origin with the height kept.
 */
class JavaSneakDismountOntoBoatTest {
    private static final int BOAT = 100;
    private static final int WATER_Y = 62;
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput FORWARD_SHIFT_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final ServerboundPlayerInput SNEAK_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, true, false);
    private static final Vec3 BOAT_ON_FLOOR = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final double BOAT_HEIGHT = 0.5625;
    private static final double GROUNDED_Y = -0.0784000015258789;
    // LivingEntity#travel's horizontal friction on a 0.6 block.
    private static final double FRICTION = 0.6F * 0.91F;
    private static final float FAST = 0.2F;
    private static final float YAW = 35.476932525634766F;
    private static final float PITCH = 26.255720138549805F;
    private static final Vec3[] RIDE = {
        new Vec3(2.838495240926818, 62.52326431276243, 3.0357787142513644),
        new Vec3(2.592291762092941, 62.52326431276969, 3.3497303664815945),
        new Vec3(2.3442522511614925, 62.52326431277304, 3.6622878399856518)
    };
    // The server places the player on the boat's top, 0.5625 over the boat position of the client's middle move.
    private static final Vec3 SETBACK = RIDE[1];
    private static final Vec3 DISMOUNT = new Vec3(2.592291762092941, 63.08576431276969, 3.3497303664815945);
    private static final Vec3 FIRST_MOVE = new Vec3(2.57750455740927, 63.08576431276969, 3.3704805204223476);

    @Test
    void sneakingOffABoatWhoseTopOverlapsTheDismountIsNotSlowed() throws Exception {
        PredictionResult result = dismount(RIDE[2]);
        assertTrue(result.getFlags().stream().noneMatch(flag -> flag.getCheck().getCheckName().equals("NoSneakSlow")),
                describe(result));
        assertTrue(result.getOffset() < 1.0E-5, describe(result));
    }

    @Test
    void sneakingOffABoatWhoseTopMeetsTheDismountIsSlowed() throws Exception {
        assertRejected(dismount(new Vec3(RIDE[2].x, RIDE[1].y, RIDE[2].z)), "NoSneakSlow");
    }

    @Test
    void sneakingAtWalkingSpeedOnABoatsTopIsRejected() throws Exception {
        assertRejected(walkOnBoat(0.0), "NoSneakSlow");
    }

    /**
     * A start no walking tick produced, as a teleport's, with the feet under the boat's top: the crouching box overlaps
     * the boat and LocalPlayer#aiStep does not crouch it.
     */
    @Test
    void walkingFromJustUnderABoatsTopIsNotSlowed() throws Exception {
        PredictionResult result = walkOnBoat(1.0E-9);
        assertTrue(exact(result), describe(result));
    }

    /**
     * Entity#collide on a walking tick lands the player on the top of a boat its feet end under by up to 1.0E-7
     * (VoxelShape#collideX), so a client that stays under a still boat's top crouches on the next tick.
     */
    @Test
    void keepingFeetJustUnderAStillBoatsTopIsRejected() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_ON_FLOOR, 0, 0, 0);
            Vec3 start = BOAT_ON_FLOOR.add(0.0, BOAT_HEIGHT - 1.0E-9, 0.0);
            standOnBoat(f, start);
            fast(f);
            Vec3 input = ClientMoveInput.of(f, SNEAK_FORWARD, 1.0F, FAST, 0.0F);
            Vec3 first = start.add(input.x, 0.0, input.z);
            assertTrue(exact(f.tick(first, true)));
            f.input(SNEAK_LEFT);
            Vec3 left = ClientMoveInput.of(f, SNEAK_LEFT, 1.0F, FAST, 0.0F);
            assertRejected(f.tick(first.add(left.x, 0.0, input.z * FRICTION), true), "NoSneakSlow");
        }
    }

    /**
     * A boat synced sideways each tick keeps its top where Entity#collide landed the player, so feet held under that
     * top still leave the crouching pose fitting.
     */
    @Test
    void keepingFeetJustUnderTheTopOfABoatSyncedSidewaysIsRejected() throws Exception {
        assertEachLaterTickRejected(new Vec3(0.1, 0.0, 0.0), true);
        assertEachLaterTickRejected(new Vec3(0.1, 0.0, 0.0), false);
    }

    /** A boat synced down each tick lowers its top away from the player, so the crouching pose still fits. */
    @Test
    void keepingFeetJustUnderTheTopOfABoatSyncedDownIsRejected() throws Exception {
        assertEachLaterTickRejected(new Vec3(0.0, -1.0E-10, 0.0), true);
        assertEachLaterTickRejected(new Vec3(0.0, -1.0E-10, 0.0), false);
    }

    /**
     * The player ticks before a boat that interpolates up after a position sync, so its crouching box overlaps the
     * boat's new box on the tick after the boat moved and LocalPlayer#aiStep does not crouch it.
     */
    @Test
    void walkingOnABoatThatRoseIsNotSlowed() throws Exception {
        PredictionResult result = walkWhileBoatRises(3.0E-8);
        assertTrue(exact(result), describe(result));
    }

    @Test
    void walkingOnABoatThatStayedIsSlowed() throws Exception {
        assertRejected(walkWhileBoatRises(0.0), "NoSneakSlow");
    }

    /**
     * A boat beside the player, its top a rounding error over the floor, slides under the player after the player's
     * tick. Entity#collide did not meet that top, so the crouching box overlaps the boat and LocalPlayer#aiStep does
     * not crouch it; that tick lands the player on the top and the next one crouches.
     */
    @Test
    void walkingWhereABoatSlidUnderThePlayerIsNotSlowedForOneTick() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 start = BOAT_ON_FLOOR;
            Vec3 beside = start.add(1.0875, 1.0E-9 - BOAT_HEIGHT, 0.0);
            f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, beside, 0, 0, 0);
            standOnBoat(f, start);
            fast(f);
            Vec3 slowed = ClientMoveInput.of(f, SNEAK_FORWARD, 0.3F, FAST, 0.0F);
            Vec3 first = start.add(slowed.x, 0.0, slowed.z);
            assertTrue(exact(f.tick(first, true)));
            f.pongThrough(positionSyncAfterPing(f, new Vec3(start.x, beside.y, beside.z)));
            double vz = slowed.z * FRICTION + slowed.z;
            Vec3 second = first.add(0.0, 0.0, vz);
            assertTrue(exact(f.tick(second, true)));
            f.input(SNEAK_LEFT);
            Vec3 left = ClientMoveInput.of(f, SNEAK_LEFT, 1.0F, FAST, 0.0F);
            vz *= FRICTION;
            Vec3 third = new Vec3(second.x + left.x, beside.y + BOAT_HEIGHT, second.z + vz);
            PredictionResult unslowed = f.tick(third, true);
            assertTrue(exact(unslowed), describe(unslowed));
            Vec3 fourth = third.add(left.x * FRICTION + left.x, 0.0, vz * FRICTION);
            assertRejected(f.tick(fourth, true), "NoSneakSlow");
        }
    }

    /**
     * Entity#collectCandidateStepUpHeights rounds a step's height to float, so a step onto a boat whose top lies
     * between two floats ends the player inside the boat: the crouching pose is unfit on the next tick, whose collision
     * then lands the player on the top.
     */
    @Test
    void walkingAfterAStepThatEndsUnderABoatsTopIsNotSlowed() throws Exception {
        PredictionResult result = walkAfterSteppingOnto(0.08576431272879D);
        assertTrue(exact(result), describe(result));
    }

    @Test
    void walkingAfterAStepThatEndsOnABoatsTopIsSlowed() throws Exception {
        assertRejected(walkAfterSteppingOnto(0.125D), "NoSneakSlow");
    }

    /** A sneaking step from the floor onto a boat whose top is {@code height} above it, then an unslowed tick. */
    private static PredictionResult walkAfterSteppingOnto(double height) throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 start = BOAT_ON_FLOOR;
            double top = start.y + height;
            f.player.compensatedEntities.addEntity(
                    BOAT, EntityTypeIds.OAK_BOAT, new Vec3(start.x, top - BOAT_HEIGHT, start.z + 0.9975), 0, 0, 0);
            standOnBoat(f, start);
            fast(f);
            Vec3 slowed = ClientMoveInput.of(f, SNEAK_FORWARD, 0.3F, FAST, 0.0F);
            Vec3 stepped = start.add(slowed.x, (float) (top - start.y), slowed.z);
            PredictionResult step = f.tick(stepped, true);
            assertTrue(exact(step), describe(step));
            Vec3 input = ClientMoveInput.of(f, SNEAK_FORWARD, 1.0F, FAST, 0.0F);
            return f.tick(new Vec3(stepped.x + input.x, top, stepped.z + slowed.z * FRICTION + input.z), true);
        }
    }

    @Test
    void walkingWithFeetInsideABoatIsRejected() throws Exception {
        assertRejected(walkOnBoat(2.0E-6), "VerticalOffset");
    }

    /**
     * Two sneaking ticks forward on a boat's top, a position sync {@code rise} higher between them, and a third tick
     * sideways unslowed. The boat lerps a third of the way after each player tick (LinearInterpolationHandler).
     */
    private static PredictionResult walkWhileBoatRises(double rise) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_ON_FLOOR, 0, 0, 0);
            Vec3 start = BOAT_ON_FLOOR.add(0.0, BOAT_HEIGHT, 0.0);
            standOnBoat(f, start);
            fast(f);
            Vec3 slowed = ClientMoveInput.of(f, SNEAK_FORWARD, 0.3F, FAST, 0.0F);
            Vec3 first = start.add(slowed.x, 0.0, slowed.z);
            assertTrue(exact(f.tick(first, true)));
            double boatY = BOAT_ON_FLOOR.y;
            double target = boatY + rise;
            if (rise != 0.0) positionSync(f, target);
            f.input(SNEAK_FORWARD);
            double vx = slowed.x * FRICTION + slowed.x;
            double vz = slowed.z * FRICTION + slowed.z;
            Vec3 second = first.add(vx, 0.0, vz);
            assertTrue(exact(f.tick(second, true)));
            boatY = boatY + (target - boatY) * (1.0 / 3);
            f.input(SNEAK_LEFT);
            Vec3 unslowed = ClientMoveInput.of(f, SNEAK_LEFT, 1.0F, FAST, 0.0F);
            double y = second.y + (boatY + BOAT_HEIGHT - second.y);
            return f.tick(new Vec3(second.x + unslowed.x, y, second.z + vz * FRICTION), true);
        }
    }

    /**
     * Feet held 1.0E-9 under a boat's top with shift held and moves unslowed; before each tick after the first the
     * server syncs the boat {@code step} further. The client's move arrives after the ping trailing that sync when
     * {@code answered}, else between the sync's leading and trailing pings.
     */
    private static void assertEachLaterTickRejected(Vec3 step, boolean answered) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_ON_FLOOR, 0, 0, 0);
            Vec3 start = BOAT_ON_FLOOR.add(0.0, BOAT_HEIGHT - 1.0E-9, 0.0);
            standOnBoat(f, start);
            fast(f);
            Vec3 input = ClientMoveInput.of(f, SNEAK_FORWARD, 1.0F, FAST, 0.0F);
            Vec3 position = start.add(input.x, 0.0, input.z);
            assertTrue(exact(f.tick(position, true)));
            f.input(SNEAK_LEFT);
            Vec3 left = ClientMoveInput.of(f, SNEAK_LEFT, 1.0F, FAST, 0.0F);
            Vec3 boat = BOAT_ON_FLOOR;
            double vx = 0.0;
            double vz = input.z;
            for (int tick = 0; tick < 2; tick++) {
                boat = boat.add(step);
                int trailing = positionSyncAfterPing(f, boat);
                if (answered) f.pongThrough(trailing);
                vx = vx * FRICTION + left.x;
                vz = vz * FRICTION;
                position = position.add(vx, 0.0, vz);
                assertRejected(f.tick(position, true), "NoSneakSlow");
                f.pongThrough(trailing);
            }
        }
    }

    /** A position sync of the boat to {@code at} whose leading ping is answered; returns the ping trailing it. */
    private static int positionSyncAfterPing(JavaTickFixture f, Vec3 at) {
        int leading = f.player.sendTrailingTransaction();
        sendPositionSync(f, at);
        int trailing = f.player.sendTrailingTransaction();
        f.pongThrough(leading);
        return trailing;
    }

    /** One tick of walking-speed forward input with shift held, standing {@code into} under a grounded boat's top. */
    private static PredictionResult walkOnBoat(double into) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_ON_FLOOR, 0, 0, 0);
            Vec3 start = BOAT_ON_FLOOR.add(0.0, BOAT_HEIGHT - into, 0.0);
            standOnBoat(f, start);
            // Player#getSpeed on a 0.6 friction block: LivingEntity#getFrictionInfluencedSpeed keeps the 0.1F speed.
            Vec3 input = ClientMoveInput.of(f, SNEAK_FORWARD, 1.0F, 0.1F, 0.0F);
            return f.tick(start.add(input.x, 0.0, input.z), true);
        }
    }

    private static void standOnBoat(JavaTickFixture f, Vec3 start) throws Exception {
        f.place(start, new Vec3(0.0, GROUNDED_Y, 0.0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.player.xRot = f.player.lastTickXRot = 0.0F;
        f.player.isSneaking = true;
        setField(SimulationProcessor.class, f.player.checkManager.getSimulationProcessor(), "lastSneaking", true);
        f.input(SNEAK_FORWARD);
    }

    /**
     * A movement_speed past the push a boat may give the player on it (AbstractBoat#push), so the residual of an
     * unslowed move outgrows the sneaking input.
     */
    private static void fast(JavaTickFixture f) {
        f.player.compensatedEntities.updateAttributes(
                f.player.entityID, List.of(new AttributeSnapshot("minecraft:movement_speed", FAST, List.of())));
    }

    private static void positionSync(JavaTickFixture f, double y) {
        sendPositionSync(f, new Vec3(BOAT_ON_FLOOR.x, y, BOAT_ON_FLOOR.z));
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void sendPositionSync(JavaTickFixture f, Vec3 at) {
        var sync = new ClientboundEntityPositionSync(
                BOAT, new PositionPath.Linear(new Vec3d(at.x, at.y, at.z)), 0.0F, 0.0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static PredictionResult dismount(Vec3 lastBoatMove) throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observeOnly()) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            for (int x = -8; x <= 8; x++) {
                for (int z = -8; z <= 8; z++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, JavaTickFixture.FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, WATER_Y - 1, z), BlockIds.STONE.defaultState());
                }
            }
            f.water(new BlockPos(-8, WATER_Y, -8), new BlockPos(8, WATER_Y, 8));
            f.player.xRot = YAW;
            f.player.yRot = PITCH;
            f.place(RIDE[0], Vec3.ZERO);
            f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, RIDE[0], 0, 0, 0);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(FORWARD_SPRINT);
            f.rideTick(RIDE[0], false);
            f.input(FORWARD_SHIFT_SPRINT);
            f.rideTick(RIDE[1], false);
            f.setPassengers(BOAT, List.of());
            f.rideTick(lastBoatMove, false);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.playerPosition(SETBACK, Vec3.ZERO, Set.of());
            f.playerPosition(
                    DISMOUNT,
                    Vec3.ZERO,
                    Set.of(
                            Relative.Y_ROT,
                            Relative.X_ROT,
                            Relative.DELTA_X,
                            Relative.DELTA_Y,
                            Relative.DELTA_Z,
                            Relative.ROTATE_DELTA));
            f.player.xRot = YAW;
            f.player.yRot = PITCH;
            f.input(FORWARD_SPRINT);
            f.command(PlayerCommandAction.START_SPRINTING);
            return f.tick(FIRST_MOVE, false);
        }
    }
}
