package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.runner.PredictionScratch;
import ac.cult.cultac.network.PlatformConnection;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Random;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

/** Collisions#checkStuckSpeedAlongMovement on its scratch boxes against a frozen copy of the copying version. */
class StuckSpeedAlongMovementDifferentialTest {
    private static final String[] BLOCKS = {
        "minecraft:air",
        "minecraft:air",
        "minecraft:air",
        "minecraft:cobweb",
        "minecraft:sweet_berry_bush",
        "minecraft:powder_snow",
        "minecraft:stone"
    };

    @Test
    void axisStepsMatchTheFrozenCopyingVersion() {
        CultPlayer player = player();
        try {
            assertNotNull(PredictionScratch.of(player), "the scratch path is what this compares");
            BlockRegistry registry = DataTables.defaults().registry();
            for (int cx = -1; cx <= 1; cx++)
                for (int cz = -1; cz <= 1; cz++) {
                    player.compensatedWorld.ensureValidationChunkLoaded(cx, cz);
                }
            var random = new Random(0x57c4);
            int found = 0;
            for (int world = 0; world < 40; world++) {
                for (int x = -3; x <= 3; x++)
                    for (int y = 62; y <= 68; y++)
                        for (int z = -3; z <= 3; z++) {
                            String block = BLOCKS[random.nextInt(BLOCKS.length)];
                            int state = registry.block(block).defaultState();
                            if (block.equals("minecraft:sweet_berry_bush")) {
                                state = registry.with(state, "age", Integer.toString(random.nextInt(4)));
                            }
                            player.compensatedWorld.updateBlock(x, y, z, state);
                        }
                for (int trial = 0; trial < 400; trial++) {
                    double width = random.nextBoolean() ? 0.6 : 0.1 + random.nextDouble();
                    double height = random.nextBoolean() ? 1.8 : 0.1 + random.nextDouble() * 2;
                    double minX = random.nextDouble() * 4 - 2, minY = 63 + random.nextDouble() * 3;
                    double minZ = random.nextDouble() * 4 - 2;
                    var from = new SimpleCollisionBox(
                            minX, minY, minZ, minX + width, minY + height, minZ + width, random.nextInt(4) == 0);
                    double dx = move(random), dy = move(random), dz = move(random);
                    var to = new SimpleCollisionBox(
                            minX + dx, minY + dy, minZ + dz, minX + width + dx, minY + height + dy, minZ + width + dz);
                    var order = random.nextInt(4) == 0
                            ? new Vec3(move(random), move(random), move(random))
                            : new Vec3(dx, dy, dz);
                    boolean powderSnow = random.nextBoolean();
                    var fromBefore = from.copy();
                    var toBefore = to.copy();
                    Vec3 expected = frozen(player, from, to, order, powderSnow);
                    Vec3 actual = Collisions.checkStuckSpeedAlongMovement(player, from, to, order, powderSnow);
                    assertEquals(
                            bits(expected),
                            bits(actual),
                            "from=" + from + " to=" + to + " order=" + order + " powderSnow=" + powderSnow);
                    assertEquals(describe(fromBefore), describe(from));
                    assertEquals(describe(toBefore), describe(to));
                    if (expected != null) found++;
                }
            }
            assertTrue(found > 100, "too few stuck results: " + found);
        } finally {
            close(player);
        }
    }

    private static double move(Random random) {
        return switch (random.nextInt(5)) {
            case 0 -> 0.0;
            case 1 -> -0.0;
            case 2 -> (random.nextDouble() - 0.5) * 0.2;
            default -> (random.nextDouble() - 0.5) * 2.4;
        };
    }

    private static String describe(SimpleCollisionBox box) {
        return box.minX + "," + box.minY + "," + box.minZ + "," + box.maxX + "," + box.maxY + "," + box.maxZ + ","
                + box.isFullBlock();
    }

    private static String bits(Vec3 speed) {
        return speed == null
                ? "null"
                : Long.toHexString(Double.doubleToRawLongBits(speed.x)) + ","
                        + Long.toHexString(Double.doubleToRawLongBits(speed.y)) + ","
                        + Long.toHexString(Double.doubleToRawLongBits(speed.z));
    }

    /** Reference axis-step replay that allocates a box per step. */
    private static Vec3 frozen(
            CultPlayer player,
            SimpleCollisionBox fromAabb,
            SimpleCollisionBox toAabb,
            Vec3 axisOrderMovement,
            boolean powderSnowCanApply) {
        double movementX = (toAabb.minX + toAabb.maxX) * 0.5D - (fromAabb.minX + fromAabb.maxX) * 0.5D;
        double movementY = (toAabb.minY + toAabb.maxY) * 0.5D - (fromAabb.minY + fromAabb.maxY) * 0.5D;
        double movementZ = (toAabb.minZ + toAabb.maxZ) * 0.5D - (fromAabb.minZ + fromAabb.maxZ) * 0.5D;
        if (movementX * movementX + movementY * movementY + movementZ * movementZ == 0.0D) {
            return Collisions.checkStuckSpeedAlongMovement(player, fromAabb, toAabb, powderSnowCanApply);
        }
        Vec3 stuckSpeed = null;
        SimpleCollisionBox stepFrom = fromAabb;
        SimpleCollisionBox spare = null;
        for (Collisions.Axis axis : Collisions.getAxisStepOrder(axisOrderMovement)) {
            double movementOnAxis = switch (axis) {
                case X -> movementX;
                case Y -> movementY;
                case Z -> movementZ;
            };
            if (movementOnAxis == 0.0D) continue;
            SimpleCollisionBox stepTo = spare != null && spare.getClass() == SimpleCollisionBox.class
                    ? spare.set(stepFrom)
                    : stepFrom.copy();
            switch (axis) {
                case X -> stepTo.offset(movementOnAxis, 0.0D, 0.0D);
                case Y -> stepTo.offset(0.0D, movementOnAxis, 0.0D);
                case Z -> stepTo.offset(0.0D, 0.0D, movementOnAxis);
            }
            Vec3 stepStuckSpeed = Collisions.checkStuckSpeedAlongMovement(player, stepFrom, stepTo, powderSnowCanApply);
            if (stepStuckSpeed != null) stuckSpeed = stepStuckSpeed;
            spare = stepFrom == fromAabb ? null : stepFrom;
            stepFrom = stepTo;
        }
        return stuckSpeed;
    }

    private static CultPlayer player() {
        OfflineCultTestBootstrap.installConfig();
        PlatformConnection platform = new PlatformConnection() {
            @Override
            public User.Profile authenticatedProfile() {
                return null;
            }

            @Override
            public PlayerBinding playerBinding() {
                return null;
            }

            @Override
            public ProtocolVersion getObservedProtocol() {
                return ProtocolVersion.V1_21_11;
            }

            @Override
            public ProtocolVersion getClientProtocol() {
                return ProtocolVersion.V1_21_11;
            }

            @Override
            public void disconnect(Component reason) {}

            @Override
            public void sendMessage(Component message) {}
        };
        User user =
                TestUsers.create(new User.Profile(UUID.randomUUID(), "Stuck_Diff"), new EmbeddedChannel(), platform);
        CultPlayer player = new CultPlayer(user);
        user.bind(mock(PlatformPlayer.class));
        return player;
    }

    private static void close(CultPlayer player) {
        Object channel = player.user.getChannel();
        player.onRemove();
        if (channel instanceof EmbeddedChannel embedded) {
            embedded.runPendingTasks();
            embedded.runScheduledPendingTasks();
            embedded.finishAndReleaseAll();
        }
    }
}
