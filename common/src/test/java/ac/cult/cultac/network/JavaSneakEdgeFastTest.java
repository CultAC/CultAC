package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client that lands from a fast glide with shift held and slides more than a block a tick.
 * Player#maybeBackOffFromEdge shortens the move at the floor's end at any speed, and Entity#deltaMovement keeps the
 * whole velocity. The floor ends at x = 0 south of z = -1 and goes on north of it.
 */
class JavaSneakEdgeFastTest {
    private static final double GROUNDED = -0.0784000015258789;
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double SLIDE = 1.75;
    private static final ServerboundPlayerInput LEFT_SHIFT =
            new ServerboundPlayerInput(false, false, true, false, false, true, true);

    /** A client tick's look and whether it glides. */
    private record Tick(float yaw, float pitch, boolean glides) {}

    /**
     * A glide that lands and ends, the slide the edge shortens by 0.3, a new glide the edge holds on x, and the glide
     * that carries the whole velocity over the floor beside the edge.
     */
    private static final List<Tick> LANDING = List.of(
            new Tick(250.0F, 15.0F, true),
            new Tick(240.0F, 15.0F, true),
            new Tick(230.0F, 10.0F, false),
            new Tick(220.0F, 10.0F, true),
            new Tick(210.0F, 10.0F, true));

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aGlideThatLandsAcrossTheEdgeStaysExact(ClientVersion version) throws Exception {
        try (var f = floor(version)) {
            glide(f, true);
            Vec3 at = new Vec3(-4.73, FLOOR_Y + 0.15, 1.25);
            Vec3 velocity = new Vec3(1.8, -0.25, -0.6);
            f.place(at, velocity);
            f.input(LEFT_SHIFT);
            boolean onGround = false;
            for (Tick tick : LANDING) {
                glide(f, tick.glides());
                f.player.xRot = tick.yaw();
                f.player.yRot = tick.pitch();
                velocity = tick.glides()
                        ? glided(f, velocity, tick)
                        : velocity.add(ClientMoveInput.of(f, LEFT_SHIFT, 0.3F, 0.1F, tick.yaw()));
                Vec3 moved = velocity;
                if (onGround) moved = ClientEdgeBackOff.of(JavaSneakEdgeFastTest::floorHolds, at, velocity);
                boolean lands = at.y + moved.y < FLOOR_Y;
                at = new Vec3(at.x + moved.x, lands ? FLOOR_Y : at.y + moved.y, at.z + moved.z);
                PredictionResult result = f.tick(at, lands);
                assertTrue(exact(result), tick + " " + describe(result));
                onGround = lands;
                if (lands) velocity = new Vec3(velocity.x, 0.0, velocity.z);
                if (!tick.glides()) {
                    velocity = new Vec3(velocity.x * FRICTION, (velocity.y - 0.08) * 0.98F, velocity.z * FRICTION);
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theVelocityTheEdgeHidesMovesTheNextTick(ClientVersion version) throws Exception {
        PredictionResult result = slide(version, 0.0);
        assertTrue(exact(result), describe(result));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aMovePastTheHiddenVelocityFlags(ClientVersion version) throws Exception {
        PredictionResult result = slide(version, 0.06);
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }

    private static PredictionResult slide(ClientVersion version, double past) throws Exception {
        try (var f = floor(version)) {
            f.player.xRot = 0;
            Vec3 at = new Vec3(-0.5, FLOOR_Y, -0.2);
            f.place(at, new Vec3(SLIDE, GROUNDED, -0.6));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));

            // The box leaves the floor at x = 0.3.
            double moved = SLIDE;
            while (at.x - 0.3F + 1.0E-7 + moved >= 0) moved -= 0.05;
            at = at.add(moved, 0, -0.6);
            PredictionResult cut = f.tick(at, true);
            assertTrue(exact(cut), "cut " + describe(cut));
            return f.tick(at.add(SLIDE * FRICTION + past, 0, -0.6 * FRICTION), true);
        }
    }

    /** LivingEntity#updateFallFlyingMovement of a client looking down. */
    private static Vec3 glided(JavaTickFixture f, Vec3 velocity, Tick tick) {
        float yaw = tick.yaw() * ((float) Math.PI / 180F);
        float pitch = tick.pitch() * ((float) Math.PI / 180F);
        double lookX = -f.player.trigHandler.sin(yaw);
        double lookZ = f.player.trigHandler.cos(yaw);
        double speed = Math.hypot(velocity.x, velocity.z);
        double lift = Math.cos(pitch) * Math.cos(pitch);
        Vec3 glided = velocity.add(0.0, 0.08 * (-1.0 + lift * 0.75), 0.0);
        if (glided.y < 0.0) {
            double fall = glided.y * -0.1 * lift;
            glided = glided.add(lookX * fall, fall, lookZ * fall);
        }
        glided = glided.add((lookX * speed - glided.x) * 0.1, 0.0, (lookZ * speed - glided.z) * 0.1);
        return new Vec3(glided.x * 0.99F, glided.y * 0.98F, glided.z * 0.99F);
    }

    /** Whether {@link #floor} is under a box beside its corner. */
    private static boolean floorHolds(double minX, double minZ, double maxX, double maxZ) {
        return minX < 0.0 || minZ < -1.0;
    }

    private static JavaTickFixture floor(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int x = 0; x <= 8; x++) {
            for (int z = -1; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }

    private static void glide(JavaTickFixture f, boolean gliding) {
        f.player.isGliding = gliding;
        f.player.refreshPlayerPose();
    }
}
