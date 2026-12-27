package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A piston shoves a client on the floor into the block beside it. The client's next tick finds the fluid and the
 * climbable where the shove left it: Entity#baseTick and LivingEntity#travel read its position after the last tick's
 * Level#tickBlockEntities.
 */
class JavaPistonShoveIntoFluidTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockPos PISTON = new BlockPos(-2, FLOOR_Y + 1, 0);
    private static final double HALF = 0.6F / 2.0F;
    private static final double FALL = -0.08 * (double) 0.98F;

    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    private static ServerboundPlayerInput forward(boolean shift) {
        return new ServerboundPlayerInput(true, false, false, false, false, shift, false);
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientShovedIntoAFluidTravelsInIt(ClientVersion version) throws Exception {
        for (String fluid : new String[] {"minecraft:lava", "minecraft:water"}) {
            for (float yaw : new float[] {20.0F, 110.0F, -70.0F, 200.0F, -20.0F, 160.0F}) {
                for (double start : new double[] {0.35, 0.45, 0.55, 0.65}) walk(version, fluid, yaw, start, false);
            }
        }
    }

    /**
     * LivingEntity#handleOnClimbable limits the travel's deltaMovement to 0.15 and not the shove. With shift it also
     * zeroes the fall, so Entity#move collides with nothing below and the client is off the ground.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientShovedIntoAVineClimbsInIt(ClientVersion version) throws Exception {
        for (boolean shift : new boolean[] {false, true}) {
            for (float yaw : new float[] {20.0F, 110.0F, -70.0F, 200.0F, -20.0F, 160.0F}) {
                for (double start : new double[] {0.65, 0.77, 0.9, 1.0}) {
                    walk(version, "minecraft:vine", yaw, start, shift);
                }
            }
        }
    }

    /** A client walks as the piston extends, until it reports the last shove; {@code shift} is pressed in that tick. */
    private static void walk(ClientVersion version, String beside, float yaw, double start, boolean shift)
            throws Exception {
        try (var f = standing(version, beside, start)) {
            f.player.xRot = yaw;
            boolean vine = beside.equals("minecraft:vine");
            double kept = beside.equals("minecraft:lava") ? 0.5 : 0.8F;
            double x = start;
            double z = 0.5;
            double speedX = 0.0;
            double speedZ = 0.0;
            double face = 0.0;
            boolean ground = true;
            f.input(forward(false));
            for (int tick = 0; tick < 4; tick++) {
                boolean pressed = shift && tick == 3;
                if (tick == 1) extend(f);
                if (tick == 3) settle(f);
                if (pressed) f.input(forward(true));
                boolean fluid = !vine && x + HALF - 0.001 > 1.0;
                boolean climbs = vine && x >= 1.0;
                Vec3 input = ClientMoveInput.of(f, forward(pressed), 1.0F, ground && !fluid ? 0.1F : 0.02F, yaw);
                speedX += input.x;
                speedZ += input.z;
                if (climbs) {
                    speedX = Math.clamp(speedX, -0.15F, 0.15F);
                    speedZ = Math.clamp(speedZ, -0.15F, 0.15F);
                }
                double friction = fluid ? kept : ground ? GROUND_FRICTION : 0.91F;
                boolean cut = x + speedX < face + HALF;
                x = cut ? face + HALF : x + speedX;
                z += speedZ;
                ground = !(climbs && pressed);
                PredictionResult result = f.tick(new Vec3(x, FLOOR_Y, z), ground);
                assertTrue(
                        exact(result),
                        version + " " + beside + " yaw " + yaw + " start " + start + " shift " + shift + " tick " + tick
                                + " " + describe(result));
                speedX = cut ? 0.0 : speedX * friction;
                speedZ *= friction;
                if (tick == 1 || tick == 2) {
                    face += 0.5;
                    if (x - HALF < face && z - HALF < 1.0 && z + HALF > 0.0) {
                        x += Math.min(face - (x - HALF), 0.5) + 0.01;
                        ground = false;
                    }
                }
            }
        }
    }

    /** A client at {@code start} on the floor in front of the piston, with {@code beside} from x 1 on. */
    private static JavaTickFixture standing(ClientVersion version, String beside, double start) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "east");
        block(f, PISTON, piston);
        block(f, PISTON.relative(Direction.EAST), REGISTRY.block("minecraft:stone").defaultState());
        for (int x = 1; x <= 4; x++) {
            for (int z = -3; z <= 3; z++) {
                block(f, new BlockPos(x, FLOOR_Y, z), REGISTRY.block(beside).defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        Vec3 at = new Vec3(start, FLOOR_Y, 0.5);
        f.place(at, new Vec3(0, FALL, 0));
        for (int tick = 0; tick < 3; tick++) {
            PredictionResult still = f.tick(at, true);
            assertTrue(exact(still), describe(still));
        }
        return f;
    }

    private static void extend(JavaTickFixture f) {
        int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "east");
        JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, Direction.EAST.get3DDataValue(), piston);
    }

    /** The blocks the server sends once the piston has extended. */
    private static void settle(JavaTickFixture f) {
        BlockPos head = PISTON.relative(Direction.EAST);
        block(f, head, REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", "east"));
        block(f, head.relative(Direction.EAST), REGISTRY.block("minecraft:stone").defaultState());
    }

    private static void block(JavaTickFixture f, BlockPos pos, int state) {
        f.player.compensatedWorld.updateBlock(pos, state);
    }
}
