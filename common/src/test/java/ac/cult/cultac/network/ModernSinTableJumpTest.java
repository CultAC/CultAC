package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Riptide;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.TrigHandler;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Mth#sin and Mth#cos as a client indexes them: by {@code (int) (x * 10430.378F)} into a table of
 * {@code sin(i * PI * 2 / 65536)} before 1.21.11, and by {@code (long) (x * 10430.378350470453)} into a table of
 * {@code sin(i / 10430.378350470453)} from 1.21.11. At {@link ModernSinTableRideTest#YAW} and {@link #PITCH} the two
 * indexes land one entry apart.
 */
class ModernSinTableJumpTest {
    static final float PITCH = 45.1593F;
    private static final float YAW = ModernSinTableRideTest.YAW;
    private static final float[] LEGACY_SIN = new float[65536];

    static {
        for (int i = 0; i < LEGACY_SIN.length; i++) LEGACY_SIN[i] = (float) Math.sin(i * Math.PI * 2.0D / 65536.0D);
    }

    private static final ServerboundPlayerInput SPRINT_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, true);
    private static final float SPRINT_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    private static final Vec3 REST = new Vec3(0.5, FLOOR_Y, 0.5);

    static float sin(ClientVersion version, float radians) {
        return version.isOlderThan(ClientVersion.V_1_21_11)
                ? LEGACY_SIN[(int) (radians * 10430.378F) & 65535]
                : ModernSinTableRideTest.sin(radians);
    }

    static float cos(ClientVersion version, float radians) {
        return version.isOlderThan(ClientVersion.V_1_21_11)
                ? LEGACY_SIN[(int) (radians * 10430.378F + 16384.0F) & 65535]
                : ModernSinTableRideTest.cos(radians);
    }

    private static float radians(float degrees) {
        return ModernSinTableRideTest.radians(degrees);
    }

    @Test
    void thePitchIndexesTheTablesApart() {
        float radians = radians(PITCH);
        assertTrue((int) (radians * 10430.378F) != (int) (long) (radians * 10430.378350470453D));
    }

    /**
     * LivingEntity#jumpFromGround adds a sprinting jump's boost of the client's Mth#sin and Mth#cos times the double
     * 0.2, then LivingEntity#travel adds the input rotated by Entity#getInputVector.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSprintJumpBoostsAlongTheClientsTable(boolean modern) throws Exception {
        ClientVersion version = modern ? ClientVersion.V_1_21_11 : ClientVersion.V_1_21_9;
        try (var f = new JavaTickFixture(modern ? ProtocolVersion.V1_21_11 : ProtocolVersion.V1_21_9, version)) {
            f.player.xRot = YAW;
            f.player.yRot = 0.0F;
            f.place(REST, Vec3.ZERO);
            assertTrue(JavaTickFixture.exact(f.tick(REST, true)));
            var sprint = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
            new PacketEntityAction().onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, sprint), f.player, sprint);
            f.input(SPRINT_JUMP);

            float radians = radians(YAW);
            float sin = sin(version, radians);
            float cos = cos(version, radians);
            Vec3 boost = new Vec3(-sin * 0.2D, 0.0D, cos * 0.2D);
            Vec3 modified = VelocityTransformer.getExactControllerModifiedInputStatic(new Vec3(0.0D, 0.0D, 1.0D), 1.0F);
            Vec3 movement = (modified.lengthSqr() > 1.0D ? modified.normalize() : modified).scale(SPRINT_SPEED);
            Vec3 input = new Vec3(
                    movement.x * cos - movement.z * sin, movement.y, movement.z * cos + movement.x * sin);
            Vec3 delta = Vec3.ZERO.add(boost).add(input);
            PredictionResult result = f.tick(REST.add(delta.x, 0.41999998688697815, delta.z), false);
            assertEquals(0.0D, result.getOffset(), 1.0E-12, describe(result));
            assertTrue(result.getFlags().isEmpty(), describe(result));
            List<Vec3> jumps = new ArrayList<>();
            for (PredictionResult reality : result.getRealities()) {
                jumps.add(reality.getInitialStartingVel().additionOfReason(VelocityTransformer.SPRINT_JUMP_REASON));
            }
            assertTrue(
                    jumps.stream()
                            .anyMatch(jump -> Math.abs(jump.x - boost.x) <= 1.0E-12
                                    && Math.abs(jump.z - boost.z) <= 1.0E-12),
                    boost + " not in " + jumps);
        }
    }

    /** AbstractHorse#executeRidersJump adds -0.4F * Mth.sin(yaw) and 0.4F * Mth.cos(yaw) of the float jump scale. */
    @Test
    void aHorseJumpsAlongTheClientsTable() throws Exception {
        try (var f = modern()) {
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.HORSE, REST, YAW, 0, 0);
            PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(100);
            float scale = 0.4F + 0.4F * 82 / 90.0F;
            horse.horseJump = scale;
            SimulationContext context = context(f, horse, YAW, 0.0F);
            Method jump = VelocityTransformer.class.getDeclaredMethod("applyHorseJump", PredVector.class, double.class);
            jump.setAccessible(true);
            Vec3 jumped = (Vec3) jump.invoke(new VelocityTransformer(context), new PredVector(Vec3.ZERO), 1.0D);

            float radians = radians(YAW);
            ClientVersion version = ClientVersion.V_1_21_11;
            assertEquals(-0.4F * sin(version, radians) * scale, jumped.x, 0.0D);
            assertEquals(0.4F * cos(version, radians) * scale, jumped.z, 0.0D);
        }
    }

    /** Camel#executeRidersJump dashes along Entity#getLookAngle of the camel, flattened and normalized. */
    @Test
    void aCamelDashesAlongTheClientsLookAngle() throws Exception {
        try (var f = modern()) {
            f.player.compensatedEntities.addEntity(100, EntityTypeIds.CAMEL, REST, YAW, 0, 0);
            PacketEntityHorse camel = (PacketEntityHorse) f.player.compensatedEntities.getEntity(100);
            camel.horseJump = 1.0D;
            float pitch = PITCH * 0.5F;
            SimulationContext context = context(f, camel, YAW, pitch);
            Method dash = VelocityTransformer.class.getDeclaredMethod(
                    "applyCamelDash", CultPlayer.class, PredVector.class, double.class);
            dash.setAccessible(true);
            Vec3 dashed =
                    (Vec3) dash.invoke(new VelocityTransformer(context), f.player, new PredVector(Vec3.ZERO), 1.0D);

            ClientVersion version = ClientVersion.V_1_21_11;
            float yawRadians = -YAW * (float) (Math.PI / 180.0);
            float pitchCos = cos(version, radians(pitch));
            Vec3 look = new Vec3(sin(version, yawRadians) * pitchCos, 0.0D, cos(version, yawRadians) * pitchCos)
                    .normalize();
            double length = Math.hypot(dashed.x, dashed.z);
            assertEquals(look.x, dashed.x / length, 1.0E-12);
            assertEquals(look.z, dashed.z / length, 1.0E-12);
        }
    }

    /** TridentItem#releaseUsing pushes a riptide along the client's Mth#sin and Mth#cos of its rotation. */
    @Test
    void aRiptidePushesAlongTheClientsTable() throws Exception {
        try (var f = modern()) {
            Method push = Riptide.class.getDeclaredMethod(
                    "push", TrigHandler.class, float.class, float.class, float.class);
            push.setAccessible(true);
            float strength = 3.0F;
            Vec3 pushed = (Vec3) push.invoke(null, f.player.trigHandler, YAW, PITCH, strength);

            ClientVersion version = ClientVersion.V_1_21_11;
            float yaw = radians(YAW), pitch = radians(PITCH);
            float xd = -sin(version, yaw) * cos(version, pitch);
            float yd = -sin(version, pitch);
            float zd = cos(version, yaw) * cos(version, pitch);
            float dist = (float) Math.sqrt(xd * xd + yd * yd + zd * zd);
            assertEquals(xd * (strength / dist), pushed.x, 0.0D);
            assertEquals(yd * (strength / dist), pushed.y, 0.0D);
            assertEquals(zd * (strength / dist), pushed.z, 0.0D);
        }
    }

    /** LivingEntity#updateFallFlyingMovement speeds a glide looking up by -Mth.sin(pitch) of its speed. */
    @Test
    void aGlideLookingUpClimbsByTheClientsTable() throws Exception {
        try (var f = modern()) {
            float pitch = -PITCH;
            Vec3 velocity = new Vec3(0.6D, -0.2D, 0.3D);
            Vector3dm look = ReachUtils.getLook(f.player, YAW, pitch);
            Vec3 glided = ElytraTransform.getElytraMovement(f.player, velocity, look, pitch, 0.08D);

            float radians = pitch * (float) (Math.PI / 180.0);
            double lookLength = Math.sqrt(look.getX() * look.getX() + look.getZ() * look.getZ());
            double speed = Math.sqrt(velocity.x * velocity.x + velocity.z * velocity.z);
            double vertical = Math.cos(radians) * Math.cos(radians);
            Vec3 v = velocity.add(0.0D, 0.08D * (-1.0D + vertical * 0.75D), 0.0D);
            if (v.y < 0.0D) {
                double fall = v.y * -0.1D * vertical;
                v = v.add(look.getX() * fall / lookLength, fall, look.getZ() * fall / lookLength);
            }
            double climb = speed * -sin(ClientVersion.V_1_21_11, radians) * 0.04D;
            v = v.add(-look.getX() * climb / lookLength, climb * 3.2D, -look.getZ() * climb / lookLength);
            v = v.add((look.getX() / lookLength * speed - v.x) * 0.1D, 0.0D, (look.getZ() / lookLength * speed - v.z) * 0.1D);
            v = v.multiply(0.99F, 0.98F, 0.99F);
            assertEquals(v.x, glided.x, 1.0E-12);
            assertEquals(v.y, glided.y, 1.0E-12);
            assertEquals(v.z, glided.z, 1.0E-12);
        }
    }

    /** HappyGhast#getRiddenInput moves forward by Mth.cos and up by -Mth.sin of the rider's pitch, from 1.21.6. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRiddenHappyGhastClimbsByTheClientsTable(boolean modern) throws Exception {
        ClientVersion version = modern ? ClientVersion.V_1_21_11 : ClientVersion.V_1_21_6;
        try (var f = new JavaTickFixture(modern ? ProtocolVersion.V1_21_11 : ProtocolVersion.V1_21_6, version)) {
            var ghast = new PacketEntityHappyGhast(f.player, 100, EntityTypeIds.HAPPY_GHAST, 0, 0, 0, YAW);
            Vec3 input = ghast.getRiddenInput(f.player, new Vec3(0.0D, 0.0D, 1.0D), false, PITCH);

            float radians = radians(PITCH);
            float scale = 3.9F * ghast.flyingSpeedAttribute;
            assertEquals((double) -sin(version, radians) * scale, input.y, 0.0D);
            assertEquals((double) cos(version, radians) * scale, input.z, 0.0D);
        }
    }

    private static SimulationContext context(JavaTickFixture f, PacketEntityHorse vehicle, float yaw, float pitch) {
        SimulationContext context = mock(SimulationContext.class);
        when(context.getVehicle()).thenReturn(vehicle);
        when(context.getLastOnGround()).thenReturn(DesyncStatus.TRUE);
        when(context.getXRot()).thenReturn(yaw);
        when(context.getYRot()).thenReturn(pitch);
        when(context.getTrig()).thenReturn(f.player.trigHandler);
        when(context.getHorseInputs()).thenReturn(new Vec3(0.0D, 0.0D, 1.0D));
        when(context.getStart()).thenReturn(REST);
        when(context.getLastTickMainSupportingBlockData()).thenReturn(new MainSupportingBlockData(null, true));
        return context;
    }

    private static JavaTickFixture modern() throws Exception {
        return new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }
}
