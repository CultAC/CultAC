package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A 1.21.11 or 26.1 client at rest on slime lands every second tick: SlimeBlock#bounceUp and gravity leave a y under
 * LivingEntity#aiStep's 0.003 threshold, so it moves without a fall in the tick between. SlimeBlock#stepOn slows only
 * the landing ticks. A step onto carpet keeps that cycle, since Entity#move never puts its rise into deltaMovement.
 */
class JavaSlimeCarpetStepTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double CARPET = 0.0625;
    private static final double CARPET_START = 2.0;
    private static final double CARPET_END = 4.0;
    private static final double HALF_WIDTH = 0.3F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void walkingOverCarpetOnSlimeIsExact(ClientVersion version) throws Exception {
        for (float yaw : new float[] {0.0F, -35.0F, -20.0F, 15.0F, 40.0F}) {
            for (double z = 0.5; z < 0.75; z += 0.05) walkOverCarpet(version, yaw, z);
        }
    }

    private static void walkOverCarpet(ClientVersion version, float yaw, double z) throws Exception {
        try (var client = new Client(version, yaw, z)) {
            boolean stepped = false;
            boolean left = false;
            for (int tick = 0; tick < 120 && client.position.z < 6.0; tick++) {
                double from = client.position.y;
                PredictionResult result = client.move(0.0, 1.0);
                assertTrue(exact(result), "yaw " + yaw + " from " + z + " tick " + tick + ": " + describe(result));
                stepped |= client.position.y > from;
                left |= client.position.y < from;
            }
            assertTrue(stepped && left, "never crossed the carpet: " + client.position);
        }
    }

    /** LivingEntity#aiStep drops the bounce of a landing at rest, so no tick on the carpet rises. */
    @Test
    void aRiseWithoutAFallFlags() throws Exception {
        for (int ticks : new int[] {0, 1}) {
            try (var client = new Client(ClientVersion.V_1_21_11, 0.0F, 0.5)) {
                onTheCarpet(client, ticks);
                assertFalse(exact(client.move(0.0359, 1.0)), "a rise " + ticks + " ticks on");
            }
        }
    }

    /** SlimeBlock#stepOn slows the tick after each landing. */
    @Test
    void aWalkWithoutTheSlimesSlowFlags() throws Exception {
        try (var client = new Client(ClientVersion.V_1_21_11, 0.0F, 0.5)) {
            onTheCarpet(client, 0);
            while (!client.onGround) client.move(0.0, 1.0);
            assertFalse(exact(client.move(0.0, 1.0 / client.stepOn)));
        }
    }

    private static void onTheCarpet(Client client, int ticks) throws Exception {
        while (client.position.y == FLOOR_Y) client.move(0.0, 1.0);
        for (int tick = 0; tick < 4 + ticks; tick++) client.move(0.0, 1.0);
    }

    /** Vanilla's LivingEntity#aiStep of a walker on slime under a strip of carpet. */
    private static final class Client implements AutoCloseable {
        private final JavaTickFixture f;
        private final float yaw;
        private Vec3 position;
        private Vec3 velocity = new Vec3(0.0, (0.0 - 0.08) * (double) 0.98F, 0.0);
        private boolean onGround = true;
        private double stepOn = 1.0;

        Client(ClientVersion version, float yaw, double z) throws Exception {
            this.yaw = yaw;
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            int carpet = DataTables.defaults()
                    .registry()
                    .block("minecraft:lime_carpet")
                    .defaultState();
            for (int x = -8; x <= 8; x++) {
                for (int blockZ = -2; blockZ <= 8; blockZ++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y - 1, blockZ), BlockIds.SLIME_BLOCK.defaultState());
                    if (blockZ >= CARPET_START && blockZ < CARPET_END)
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, blockZ), carpet);
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            position = new Vec3(0.5, FLOOR_Y, z);
            f.place(position, velocity);
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            f.input(FORWARD);
        }

        /** One client tick, its sent move raised by {@code lift} and its carried velocity scaled by {@code carry}. */
        PredictionResult move(double lift, double carry) throws Exception {
            double y = Math.abs(velocity.y) < 0.003 ? 0.0 : velocity.y;
            boolean still = velocity.x * velocity.x + velocity.z * velocity.z < 9.0E-6;
            float friction = onGround ? 0.8F : 1.0F;
            float speed = onGround ? 0.1F * (0.21600002F / (0.8F * 0.8F * 0.8F)) : 0.02F;
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, speed, yaw);
            double x = still ? input.x : velocity.x * carry + input.x;
            double z = still ? input.z : velocity.z * carry + input.z;

            double floor = overCarpet(position.z) ? FLOOR_Y + CARPET : FLOOR_Y;
            double moved = Math.max(y, floor - position.y);
            boolean below = y < 0.0 && moved != y;
            if ((below || onGround) && floor == FLOOR_Y && overCarpet(position.z + z)) {
                moved = FLOOR_Y + CARPET - position.y;
            }
            position = position.add(x, moved, z);
            PredictionResult result = f.tick(position.add(0.0, lift, 0.0), below && lift == 0.0);
            onGround = below;
            double bounced = below ? -y : y;
            double drag = (double) (friction * 0.91F);
            velocity = new Vec3(x * drag, (bounced - 0.08) * (double) 0.98F, z * drag);
            stepOn = below ? 0.4 + Math.abs(velocity.y) * 0.2 : 1.0;
            velocity = velocity.multiply(stepOn, 1.0, stepOn);
            return result;
        }

        private static boolean overCarpet(double z) {
            return z + HALF_WIDTH > CARPET_START && z - HALF_WIDTH < CARPET_END;
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
