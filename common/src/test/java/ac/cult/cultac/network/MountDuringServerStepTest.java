package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * The server seats a rider on a saddled mule whose last stepped move reached the client just before the mount, as in a
 * 26.3 capture shifted onto the fixture floor. The client handles the step before it handles the set_passengers, so
 * the mule still follows that step when the rider takes control: ServerboundMoveVehiclePacket#fromEntity sends
 * Entity#getClientPositionAndRotation, the step's end, while the mule travels on the rider's input from its
 * interpolated position.
 */
class MountDuringServerStepTest {
    private static final int MULE = 100;
    private static final double OX = 10986;
    private static final double OZ = 11994;
    private static final float YAW = 25.3125F;
    private static final double SPEED = 0.175;
    /** The mule's last stepped move before the mount, in 1/4096 blocks over three ticks. */
    private static final int STEP_X = -176;

    private static final int STEP_Z = 366;
    /** The step's end: the interpolation target the mule's moves report. */
    private static final Vec3 TARGET = new Vec3(10986.864990234375 - OX, FLOOR_Y, 11994.197021484375 - OZ);
    /** The player_position seating the rider, sent with the set_passengers. */
    private static final Vec3 SEAT =
            new Vec3(10986.850800833241 - OX, FLOOR_Y + 0.61249997615814, 11994.226944402768 - OZ);

    private static final Vec3 STANDING = new Vec3(TARGET.x - 1.5, FLOOR_Y, TARGET.z - 3.0);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @Test
    void theMountTickReportsTheStepItIsStillFollowing() throws Exception {
        try (var f = new JavaTickFixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            PredictionResult result = mountAndReport(f, TARGET);

            assertEquals(0, offset.violations, describe(result));
            assertEquals(0, simulation.violations, describe(result));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * The next tick's Entity#commonTick takes the mule's last step, carrying the mount tick's travel into it, and ends
     * the interpolation, so ServerboundMoveVehiclePacket#fromEntity reports where the mule then travels to. The mount
     * tick's level move left the mule off the ground, so it travels on the ridden flying speed.
     */
    @Test
    void theTickAfterTheMountTravelsFromTheStepsEnd() throws Exception {
        try (var f = new JavaTickFixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            mountAndReport(f, TARGET);
            Vec3 mounted = walked((float) SPEED);
            double friction = 0.6F * 0.91F;
            Vec3 travel = mounted.multiply(friction, friction, friction).add(moveRelative((float) SPEED * 0.1F));
            Vec3 report = TARGET.add(mounted).add(travel);
            PredictionResult result = f.rideTick(report, true);

            assertTrue(result.getOffset() < 1.0E-5, describe(result));
            assertFalse(result.hasFlag(VehicleOffset.class), describe(result));
            assertEquals(0, offset.violations, describe(result));
            assertEquals(0, simulation.violations, describe(result));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** The mule is off the ground after the mount tick, so travel at the ridden ground speed flags. */
    @Test
    void aGroundSpeedTickAfterTheMountFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            enabled(f, VehicleOffset.class);
            mountAndReport(f, TARGET);
            Vec3 mounted = walked((float) SPEED);
            double friction = 0.6F * 0.91F;
            Vec3 report = TARGET.add(mounted).add(mounted.multiply(friction, friction, friction).add(mounted));
            PredictionResult result = f.rideTick(report, true);

            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** A report off the target by 0.05 across the path is neither the target nor the mule's position: it flags. */
    @Test
    void aReportBesideTheTargetFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            double across = Math.hypot(STEP_X, STEP_Z);
            Vec3 beside = TARGET.add(-STEP_Z / across * 0.05, 0, STEP_X / across * 0.05);
            PredictionResult result = mountAndReport(f, beside);

            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
            assertEquals(1, offset.violations, describe(result));
        }
    }

    /** A report at the mule's interpolated position is not what fromEntity sends while it follows the step. */
    @Test
    void aReportAtTheInterpolatedPositionFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            Check offset = enabled(f, VehicleOffset.class);
            Vec3 interpolated = TARGET.subtract(STEP_X / 4096.0 / 3, 0, STEP_Z / 4096.0 / 3);
            PredictionResult result = mountAndReport(f, interpolated);

            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
            assertEquals(1, offset.violations, describe(result));
        }
    }

    /**
     * Walks the rider toward the mule on held forward, sends the mule's step and then the mount, and plays the mount
     * tick: the 26.3 acceptance, the root's answer to the mount's MoveVehicle, the Rot and the ticked root move at
     * {@code report}. The client answers the step's ping only after the mount is sent, and walks one tick with the step
     * before it handles the mount.
     */
    private static PredictionResult mountAndReport(JavaTickFixture f, Vec3 report) {
        f.player.platformPlayer = inWorld();
        f.playerPosition(STANDING, Vec3.ZERO, Set.of());
        f.player.xRot = YAW;
        f.player.yRot = 0F;
        f.place(STANDING, new Vec3(0, -0.0784000015258789, 0));
        Vec3 start = TARGET.subtract(STEP_X / 4096.0, 0, STEP_Z / 4096.0);
        send(f, ClientboundPackets.ADD_ENTITY, new ClientboundAddEntity(MULE, "minecraft:mule", vec3d(start), YAW, 0F, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        var speed = new ClientboundUpdateAttributes(
                MULE, List.of(new AttributeSnapshot("minecraft:movement_speed", SPEED, List.of())));
        var speedEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, speed, false);
        f.player.packetEntityReplication.onUpdateAttributes(speedEvent, f.player, speed);
        speedEvent.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        PacketEntityHorse mule = (PacketEntityHorse) f.player.compensatedEntities.getEntity(MULE);
        mule.hasSaddle = true;
        mule.isTame = true;
        mule.onGround = true;
        f.input(FORWARD);
        Vec3 walk = walked(0.1F);
        Vec3 walking = STANDING.add(walk);
        f.tick(walking, true);

        send(
                f,
                ClientboundPackets.MOVE_ENTITY,
                new ClientboundMoveEntity(
                        MULE,
                        new EntityDelta.Stepped(
                                List.of(new EntityDelta.Step((short) STEP_X, (short) 0, (short) STEP_Z, 3))),
                        YAW,
                        0F,
                        true,
                        true,
                        false));
        int step = f.player.lastTransactionSent.get();
        double friction = 0.6F * 0.91F;
        Vec3 walked = walking.add(walk.multiply(1 + friction, 1 + friction, 1 + friction));

        var seat = new ClientboundPlayerPosition(
                7, vec3d(SEAT), new Vec3d(0, 0, 0), 0, 0, Set.of(Relative.Y_ROT, Relative.X_ROT));
        var seatEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, seat, false);
        new PacketServerTeleport().onPlayerPosition(seatEvent, f.player, seat);
        int seated = f.player.lastTransactionSent.get();
        seatEvent.getTasksAfterSend().forEach(Runnable::run);
        f.setPassengers(MULE, List.of(f.player.entityID));
        f.entityMotion(MULE, Vec3.ZERO);
        f.pongThrough(step);
        f.tick(walked, true);
        f.pongThrough(seated);
        var accept = new ServerboundAcceptTeleportation(7, vec3d(SEAT), YAW, 0F);
        new PacketServerTeleport()
                .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, accept), f.player, accept);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.moveVehicle(TARGET, YAW, 0F, true);
        var rot = new ServerboundMovePlayer(0, 0, 0, YAW, 0F, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(report, YAW, 0F, false);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    /** LivingEntity#moveRelative of the forward impulse 0.98F on 0.6-friction ground at {@code speed}, through Mth's sine table. */
    private static Vec3 walked(float speed) {
        return moveRelative(speed * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    }

    /** Entity#moveRelative of the forward impulse 0.98F by {@code amount}, through Mth's sine table. */
    private static Vec3 moveRelative(float amount) {
        double forward = 0.98F * (double) amount;
        double radians = YAW * (float) (Math.PI / 180.0);
        double sin = (float) Math.sin((int) ((long) (radians * 10430.378350470453) & 65535L) / 10430.378350470453);
        double cos =
                (float) Math.sin((int) ((long) (radians * 10430.378350470453 + 16384.0) & 65535L) / 10430.378350470453);
        return new Vec3(-forward * sin, 0, forward * cos);
    }

    private static PlatformPlayer inWorld() {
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
