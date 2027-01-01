package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * A crouched jump beside a pointed dripstone tip. On the way down, three successive moves would put the
 * player's feet in the gap between two tips. Player#maybeBackOffFromEdge holds Z until the first ground
 * input takes the player across. LivingEntity#travelInAir applies drag to the whole delta each tick.
 */
class JavaSneakGapDescentTest {
    private static final int X = 38;

    private static final int Z = -43;

    private static final double TOP = FLOOR_Y + 11.0 / 16.0;

    private static final float YAW = -144.0F;

    private static final double FRICTION = 0.6F * 0.91F;

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);

    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, true, false);

    @Test
    void carriesEachHeldMoveUntilThePlayerCanCross() throws Exception {
        jumpAcross(0.0);
    }

    @Test
    void extraTravelWhileTheGapHoldsStillFlags() throws Exception {
        jumpAcross(0.005);
    }

    private static void jumpAcross(double excess) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            tips(f);
            f.player.xRot = YAW;
            Vec3 air = ClientMoveInput.of(f, FORWARD, 0.3F, 0.02F, YAW);
            Vec3 ground = ClientMoveInput.of(f, FORWARD, 0.3F, 0.1F, YAW);

            // Choose the takeoff point to arrive 0.08 short of Z after the first seven travels.
            double jumpZ = -0.051;
            double startZ = Z - 0.08;
            double dz = jumpZ;
            for (int tick = 0; tick < 7; tick++) {
                startZ -= dz;
                dz = dz * (tick == 0 ? FRICTION : 0.91F) + air.z;
            }
            // The near tip is offset by +1/8 X. Its side stops X on the jump tick.
            Vec3 pos = new Vec3(X + 7.0 / 16.0 - 0.3F, FLOOR_Y, startZ);
            double before = (jumpZ - ground.z) / 0.91F;
            f.place(pos.add(0, 0.3, -before), new Vec3(0, -0.35, before));
            f.input(SneakEdgeClient.SNEAK);
            var landing = f.tick(pos, true);
            assertTrue(exact(landing), describe(landing));

            f.input(JUMP);
            Vec3 delta = new Vec3(0, 0.42F, jumpZ);
            for (int tick = 0; tick <= 10; tick++) {
                if (tick == 9) f.input(FORWARD);
                if (tick > 0) {
                    double drag = tick == 1 ? FRICTION : 0.91F;
                    delta = delta.add(0, -0.08, 0).multiply(drag, 0.98F, drag).add(tick == 10 ? ground : air);
                }
                // The tips' Z offsets are -1/8 and -7/60. Each extends 3/16 from its centre.
                double z = pos.z + delta.z - Z;
                boolean gap = z > -0.5 - 7.0 / 60.0 + 3.0 / 16.0 + 0.3F
                        && z < 0.5 - 0.125 - 3.0 / 16.0 - 0.3F;
                assertTrue(gap == (tick >= 7 && tick <= 9));
                double dy = tick >= 9 ? Math.max(TOP - pos.y, delta.y) : delta.y;
                pos = pos.add(delta.x + (tick == 8 ? excess : 0), dy, gap ? 0 : delta.z);
                var result = f.tick(pos, tick >= 9);
                if (tick == 8 && excess > 0) {
                    assertFalse(result.getFlags().isEmpty());
                    return;
                }
                assertTrue(exact(result), tick + " " + describe(result));
                if (tick == 9) delta = new Vec3(delta.x, 0, delta.z);
            }
        }
    }

    private static void tips(JavaTickFixture f) {
        var world = f.player.compensatedWorld;
        var registry = DataTables.defaults().registry();
        int tip = registry.with(registry.block("minecraft:pointed_dripstone").defaultState(), "thickness", "tip");
        tip = registry.with(tip, "vertical_direction", "up");
        world.ensureValidationChunkLoaded(X >> 4, Z >> 4);
        for (int x = X - 1; x <= X; x++) {
            for (int z = Z - 1; z <= Z; z++) {
                world.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
                world.updateBlock(new BlockPos(x, FLOOR_Y, z), tip);
            }
        }
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
    }
}
