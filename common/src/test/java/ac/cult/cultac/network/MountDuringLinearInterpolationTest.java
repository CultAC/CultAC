package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/**
 * The server seats a 1.21.11 rider on a saddled horse in the same frame as the horse's next move, as in a capture
 * shifted onto the fixture floor. LivingEntity#aiStep takes one InterpolationHandler#interpolate step of the horse
 * before travel, also on the mount tick, and ServerboundMoveVehiclePacket#fromEntity reports the interpolation target
 * while the step runs.
 */
class MountDuringLinearInterpolationTest {
    private static final int HORSE = 100;
    private static final float YAW = 14.0625F;
    /** The rider's yaw, which AbstractHorse#tickRidden turns the horse to before it travels. */
    private static final float RIDER_YAW = 14.538058F;
    private static final double SPEED = 0.225;
    /** The horse's moves before the mount, in 1/4096 blocks, three ticks apart. */
    private static final int STEP_X = -196;

    private static final int STEP_Z = 716;
    /** The end of the move sent with the mount: the interpolation target the horse's moves report. */
    private static final Vec3 TARGET = new Vec3(0.326171875, FLOOR_Y, 0.807373046875);
    /** The player_position seating the rider, sent with the set_passengers. */
    private static final Vec3 SEAT = new Vec3(0.32621927921772, FLOOR_Y + 0.84375002384186, 0.80735801809594);

    private static final Vec3 STANDING = new Vec3(TARGET.x + 1.5, FLOOR_Y, TARGET.z + 1.0);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    @Test
    void theMountTickReportsTheTargetOfTheMoveItIsFollowing() throws Exception {
        try (var f = fixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            PredictionResult result = mountAndReport(f, false, TARGET);

            assertEquals(0, offset.violations, describe(result));
            assertEquals(0, simulation.violations, describe(result));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * The next interpolate carries the mount tick's travel into the target and leaves one step, so fromEntity reports
     * the carried target; the last step lands on it, and the report after it is where the horse travels to.
     */
    @Test
    void theTicksAfterTheMountFollowTheCarriedTarget() throws Exception {
        try (var f = fixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            mountAndReport(f, true, TARGET);
            Vec3 mounted = walked((float) SPEED);
            Vec3 second = mounted.multiply(GROUND_FRICTION, GROUND_FRICTION, GROUND_FRICTION)
                    .add(moveRelative((float) SPEED * 0.1F));
            PredictionResult carried = f.rideTick(TARGET.add(mounted), true);

            assertFalse(carried.hasFlag(VehicleOffset.class), describe(carried));
            assertFalse(carried.hasFlag(OffsetHandler.class), describe(carried));

            double air = 0.91F;
            Vec3 third = second.multiply(air, air, air).add(walked((float) SPEED));
            PredictionResult ended = f.rideTick(TARGET.add(mounted).add(second).add(third), true);

            assertTrue(ended.getOffset() < 1.0E-5, describe(ended));
            assertFalse(ended.hasFlag(VehicleOffset.class), describe(ended));
            assertEquals(0, offset.violations, describe(ended));
            assertEquals(0, simulation.violations, describe(ended));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** A report off the target by 0.05 across the move is neither the target nor the horse's position: it flags. */
    @Test
    void aReportBesideTheTargetFlags() throws Exception {
        try (var f = fixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            double across = Math.hypot(STEP_X, STEP_Z);
            Vec3 beside = TARGET.add(-STEP_Z / across * 0.05, 0, STEP_X / across * 0.05);
            PredictionResult result = mountAndReport(f, true, beside);

            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
            assertEquals(1, offset.violations, describe(result));
        }
    }

    /** The carried target holds the mount tick's ground travel once; a second tick of it is not the report. */
    @Test
    void aGroundSpeedTickAfterTheMountFlags() throws Exception {
        try (var f = fixture()) {
            enabled(f, VehicleOffset.class);
            mountAndReport(f, true, TARGET);
            Vec3 mounted = walked((float) SPEED);
            PredictionResult result = f.rideTick(TARGET.add(mounted).add(mounted), true);

            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /**
     * A recorded mount of a horse the server moves up a block: the horse holds no delta movement, so its first travel
     * leaves it where the step put it inside the block, though its move reports the target a third or two thirds of a
     * block higher. It then falls until a step ends on the block. {@code stepsBefore}: the steps it took before the
     * client handled the mount.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void aHorseSteppedUpABlockTravelsFromItsOwnPosition(int stepsBefore) throws Exception {
        try (var f = fixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            Check ground = enabled(f, VehicleGround.class);
            Vec3 onBlock = mountMovedUp(f, stepsBefore);
            PredictionResult result = null;
            for (int tick = stepsBefore; tick < 2; tick++) {
                result = f.rideTick(onBlock, false);
                assertFalse(result.hasFlag(VehicleOffset.class), "step " + tick + " " + describe(result));
                assertEquals(0, ground.violations, "step " + tick);
            }
            for (int tick = 0; tick < 2; tick++) {
                result = f.rideTick(onBlock, true);
                assertTrue(result.getOffset() < 1.0E-5, "landed " + tick + " " + describe(result));
            }
            assertEquals(0, ground.violations);
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
        }
    }

    /** On the block and out of steps, the horse stands: a report a third of a block higher is not where it is. */
    @Test
    void aHorseAboveTheBlockAfterItsStepsFlags() throws Exception {
        try (var f = fixture()) {
            enabled(f, VehicleOffset.class);
            Vec3 onBlock = mountMovedUp(f, 1);
            f.rideTick(onBlock, false);
            PredictionResult result = f.rideTick(onBlock.add(0, 1.0 / 3, 0), false);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** Seats the rider, no key held, on a horse whose move onto the block ahead has run {@code stepsBefore} steps. */
    private static Vec3 mountMovedUp(JavaTickFixture f, int stepsBefore) {
        f.player.platformPlayer = inWorld();
        for (int x = -3; x <= 3; x++) {
            for (int z = 1; z <= 3; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.STONE.defaultState());
            }
        }
        Vec3 beside = new Vec3(-2.5, FLOOR_Y, -1.5);
        // The move ends with a hundredth of the horse over the block, which no step before the last reaches.
        Vec3 onBlock = new Vec3(TARGET.x, FLOOR_Y + 1, Math.round((1.01 - 1.3964844F / 2) * 4096) / 4096.0);
        Vec3 step = new Vec3(26 / 4096.0, 1, 427 / 4096.0);
        f.playerPosition(beside, Vec3.ZERO, Set.of());
        f.place(beside, new Vec3(0, -0.0784000015258789, 0));
        f.player.xRot = YAW;
        send(
                f,
                ClientboundPackets.ADD_ENTITY,
                new ClientboundAddEntity(HORSE, "minecraft:horse", vec3d(onBlock.subtract(step)), YAW, 0F, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.hasSaddle = true;
        horse.isTame = true;
        horse.onGround = true;
        f.tick(beside, true);
        // The mount leaves before the move's proof, so its resync holds no nudge and the client's horse steps on.
        moveHorse(f, 26, 4096, 427);
        f.player.sendTransaction();
        int moved = f.player.lastTransactionSent.get();
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(moved);
        for (int tick = 0; tick < stepsBefore; tick++) f.tick(beside, true);

        f.entityMotion(HORSE, Vec3.ZERO);
        f.pongThrough(f.player.lastTransactionSent.get());
        return onBlock;
    }

    private static JavaTickFixture fixture() throws Exception {
        return new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    /**
     * Holds forward while the horse takes one move, then sends the horse's next move, the seat teleport, the
     * set_passengers and the horse's zero motion in one frame, and plays the mount tick: the acceptance and its PosRot,
     * the root's answer to the mount's MoveVehicle, the Rot and the ticked root move at {@code report}.
     */
    private static PredictionResult mountAndReport(JavaTickFixture f, boolean airborne, Vec3 report) {
        f.player.platformPlayer = inWorld();
        Vec3 from = airborne ? STANDING.add(0, 1.5, 0) : STANDING;
        f.playerPosition(from, Vec3.ZERO, Set.of());
        f.player.xRot = RIDER_YAW;
        f.player.yRot = 0F;
        f.place(from, airborne ? Vec3.ZERO : new Vec3(0, -0.0784000015258789, 0));
        Vec3 step = new Vec3(STEP_X / 4096.0, 0, STEP_Z / 4096.0);
        Vec3 start = TARGET.subtract(step).subtract(step);
        send(f, ClientboundPackets.ADD_ENTITY, new ClientboundAddEntity(HORSE, "minecraft:horse", vec3d(start), YAW, 0F, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        var speed = new ClientboundUpdateAttributes(
                HORSE, List.of(new AttributeSnapshot("minecraft:movement_speed", SPEED, List.of())));
        var speedEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, speed, false);
        f.player.packetEntityReplication.onUpdateAttributes(speedEvent, f.player, speed);
        speedEvent.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.hasSaddle = true;
        horse.isTame = true;
        horse.onGround = true;
        f.input(FORWARD);

        moveHorse(f);
        f.pongThrough(f.player.lastTransactionSent.get());
        Vec3 at = from;
        Vec3 velocity = Vec3.ZERO;
        double fallSpeed = 0;
        for (int tick = 0; tick < 3; tick++) {
            if (airborne) {
                velocity = velocity.add(moveRelative(0.02F));
                at = at.add(velocity.x, fallSpeed, velocity.z);
                velocity = velocity.multiply(0.91F, 0, 0.91F);
                fallSpeed = (fallSpeed - 0.08) * 0.98F;
            } else {
                velocity = velocity.add(walked(0.1F));
                at = at.add(velocity);
                velocity = velocity.multiply(GROUND_FRICTION, 0, GROUND_FRICTION);
            }
            f.tick(at, !airborne);
        }

        moveHorse(f);
        var seat = new ClientboundPlayerPosition(
                7, vec3d(SEAT), new Vec3d(0, 0, 0), 0, 0, Set.of(Relative.Y_ROT, Relative.X_ROT));
        var seatEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, seat, false);
        new PacketServerTeleport().onPlayerPosition(seatEvent, f.player, seat);
        seatEvent.getTasksAfterSend().forEach(Runnable::run);
        int seated = f.player.lastTransactionSent.get();
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.entityMotion(HORSE, Vec3.ZERO);
        f.pongThrough(seated - 1);
        f.acceptTeleport(7);
        var posRot = new ServerboundMovePlayer(SEAT.x, SEAT.y, SEAT.z, RIDER_YAW, 0F, false, false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, posRot), f.player, posRot);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.moveVehicle(TARGET, YAW, 0F, true);
        var rot = new ServerboundMovePlayer(0, 0, 0, RIDER_YAW, 0F, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(report, YAW, 0F, false);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static void moveHorse(JavaTickFixture f) {
        moveHorse(f, STEP_X, 0, STEP_Z);
    }

    private static void moveHorse(JavaTickFixture f, int x, int y, int z) {
        send(
                f,
                ClientboundPackets.MOVE_ENTITY,
                new ClientboundMoveEntity(
                        HORSE,
                        new EntityDelta.Linear((short) x, (short) y, (short) z),
                        YAW,
                        0F,
                        true,
                        true,
                        false));
    }

    /** LivingEntity#moveRelative of the forward impulse 0.98F on 0.6-friction ground at {@code speed}. */
    private static Vec3 walked(float speed) {
        return moveRelative(speed * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    }

    /** Entity#moveRelative of the forward impulse 0.98F by {@code amount}, through Mth's sine table. */
    private static Vec3 moveRelative(float amount) {
        double forward = 0.98F * (double) amount;
        double radians = RIDER_YAW * (float) (Math.PI / 180.0);
        double sin = (float) Math.sin((int) ((long) (radians * 10430.378350470453) & 65535L) / 10430.378350470453);
        double cos =
                (float) Math.sin((int) ((long) (radians * 10430.378350470453 + 16384.0) & 65535L) / 10430.378350470453);
        return new Vec3(-forward * sin, 0, forward * cos);
    }

    static PlatformPlayer inWorld() {
        PlatformWorld world = Mockito.mock(PlatformWorld.class);
        Mockito.when(world.getName()).thenReturn("world");
        PlatformPlayer player = Mockito.mock(PlatformPlayer.class);
        Mockito.when(player.getWorld()).thenReturn(world);
        return player;
    }

    private static <T extends Check> T enabled(JavaTickFixture f, Class<T> type) {
        f.player.setExperimentalChecks(true);
        T check = f.player.checkManager.getCheck(type);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        return check;
    }

    @SuppressWarnings("unchecked")
    private static <T> void send(JavaTickFixture f, PacketType<T> type, T packet) {
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        var replication = f.player.packetEntityReplication;
        Object raw = packet;
        if (raw instanceof ClientboundAddEntity add) {
            replication.onAddEntity((PacketSendEvent<ClientboundAddEntity>) (PacketSendEvent<?>) event, f.player, add);
        } else if (raw instanceof ClientboundMoveEntity move) {
            replication.onMoveEntity(
                    (PacketSendEvent<ClientboundMoveEntity>) (PacketSendEvent<?>) event, f.player, move);
        }
        event.tasksAfter().forEach(Runnable::run);
    }
}
