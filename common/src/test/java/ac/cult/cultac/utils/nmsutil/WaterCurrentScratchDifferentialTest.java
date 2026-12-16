package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.runner.PredictionScratch;
import ac.cult.cultac.network.PlatformConnection;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.ClientVersion;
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

/** WaterCurrent on the player's scratch FluidCurrent against a frozen copy that builds a fresh one per call. */
class WaterCurrentScratchDifferentialTest {
    @Test
    void interleavedCurrentsMatchFreshFluidCurrents() {
        CultPlayer legacy = player(ProtocolVersion.V1_21_11);
        CultPlayer modern = player(ProtocolVersion.MODEL);
        try {
            CultPlayer[] players = {legacy, modern};
            BlockRegistry registry = DataTables.defaults().registry();
            int[] states = fluidStates(registry);
            for (CultPlayer player : players) {
                assertNotNull(PredictionScratch.of(player), "the scratch path is what this compares");
                for (int cx = -1; cx <= 1; cx++)
                    for (int cz = -1; cz <= 1; cz++) {
                        player.compensatedWorld.ensureValidationChunkLoaded(cx, cz);
                    }
            }
            var random = new Random(0xf1c);
            int currents = 0;
            for (int world = 0; world < 30; world++) {
                for (CultPlayer player : players) {
                    for (int x = -3; x <= 3; x++)
                        for (int y = 62; y <= 67; y++)
                            for (int z = -3; z <= 3; z++) {
                                player.compensatedWorld.updateBlock(x, y, z, states[random.nextInt(states.length)]);
                            }
                }
                for (int trial = 0; trial < 300; trial++) {
                    CultPlayer player = players[random.nextInt(players.length)];
                    double width = random.nextBoolean() ? 0.6 : 0.05 + random.nextDouble() * 1.5;
                    double height = random.nextBoolean() ? 1.8 : 0.05 + random.nextDouble() * 2;
                    double minX = random.nextDouble() * 4 - 2, minY = 62 + random.nextDouble() * 4;
                    double minZ = random.nextDouble() * 4 - 2;
                    var box = new SimpleCollisionBox(minX, minY, minZ, minX + width, minY + height, minZ + width);
                    var velocity = new Vec3(velocity(random), velocity(random), velocity(random));
                    boolean playerEntity = random.nextBoolean();
                    String expected, actual;
                    switch (random.nextInt(4)) {
                        case 0 -> {
                            expected = bits(frozen(player, box, false, velocity, FluidTags.WATER, 0.014D));
                            actual = bits(WaterCurrent.calculateNonPlayerWaterCurrent(player, box, velocity));
                        }
                        case 1 -> {
                            expected = bits(frozen(player, box, false, velocity, FluidTags.LAVA, lavaScale(player)));
                            actual = bits(WaterCurrent.calculateNonPlayerLavaCurrent(player, box, velocity));
                        }
                        case 2 -> {
                            expected = bits(frozenImpulse(player, box, playerEntity));
                            actual = bits(WaterCurrent.calculateImpulse(player, box, playerEntity));
                        }
                        default -> {
                            expected = bits(frozenNonPlayerCurrents(player, box, velocity));
                            actual = bits(WaterCurrent.withNonPlayerCurrents(player, box, velocity));
                        }
                    }
                    assertEquals(expected, actual, "box=" + box + " velocity=" + velocity);
                    if (!expected.equals("null")) currents++;
                }
            }
            assertTrue(currents > 1000, "too few currents: " + currents);
        } finally {
            close(legacy);
            close(modern);
        }
    }

    private static int[] fluidStates(BlockRegistry registry) {
        int water = registry.block("minecraft:water").defaultState();
        int lava = registry.block("minecraft:lava").defaultState();
        int air = registry.block("minecraft:air").defaultState();
        int stone = registry.block("minecraft:stone").defaultState();
        int slab = registry.with(registry.block("minecraft:oak_slab").defaultState(), "waterlogged", "true");
        return new int[] {
            air,
            air,
            stone,
            water,
            slab,
            registry.with(water, "level", "1"),
            registry.with(water, "level", "3"),
            registry.with(water, "level", "7"),
            registry.with(water, "level", "8"),
            lava,
            registry.with(lava, "level", "2"),
            registry.with(lava, "level", "6")
        };
    }

    private static double velocity(Random random) {
        return switch (random.nextInt(4)) {
            case 0 -> 0.0;
            case 1 -> (random.nextDouble() - 0.5) * 0.006;
            default -> (random.nextDouble() - 0.5) * 0.4;
        };
    }

    private static String bits(Vec3 vector) {
        return vector == null
                ? "null"
                : Long.toHexString(Double.doubleToRawLongBits(vector.x)) + ","
                        + Long.toHexString(Double.doubleToRawLongBits(vector.y)) + ","
                        + Long.toHexString(Double.doubleToRawLongBits(vector.z));
    }

    private static double lavaScale(CultPlayer player) {
        return player.compensatedWorld.hasFastLava() ? 0.007D : 0.0023333333333333335D;
    }

    private static Vec3 frozen(
            CultPlayer player,
            SimpleCollisionBox entityBox,
            boolean playerEntity,
            Vec3 velocityBeforeCurrent,
            FluidTags fluidTag,
            double scale) {
        if (!FluidCurrent.mayTouchFluid(player, entityBox)) return null;
        FluidCurrent current = new FluidCurrent();
        return current.compute(
                        player,
                        entityBox,
                        playerEntity,
                        velocityBeforeCurrent.x,
                        velocityBeforeCurrent.z,
                        fluidTag,
                        scale)
                ? new Vec3(current.x, current.y, current.z)
                : null;
    }

    private static Vec3 frozenImpulse(CultPlayer player, SimpleCollisionBox entityBox, boolean playerEntity) {
        if (!FluidCurrent.mayTouchFluid(player, entityBox)) return null;
        FluidCurrent current = new FluidCurrent();
        Vec3 impulse = null;
        if (current.computeImpulse(player, entityBox, playerEntity, FluidTags.WATER, 0.014D))
            impulse = new Vec3(current.x, current.y, current.z);
        if (current.computeImpulse(player, entityBox, playerEntity, FluidTags.LAVA, lavaScale(player)))
            impulse = impulse == null
                    ? new Vec3(current.x, current.y, current.z)
                    : impulse.add(current.x, current.y, current.z);
        return impulse;
    }

    private static Vec3 frozenNonPlayerCurrents(CultPlayer player, SimpleCollisionBox entityBox, Vec3 velocity) {
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4)) {
            Vec3 impulse = frozenImpulse(player, entityBox, false);
            return impulse == null
                    ? velocity
                    : velocity.add(FluidCurrent.pushedImpulse(velocity.x, velocity.z, impulse));
        }
        Vec3 water = frozen(player, entityBox, false, velocity, FluidTags.WATER, 0.014D);
        if (water != null) velocity = velocity.add(water);
        Vec3 lava = frozen(player, entityBox, false, velocity, FluidTags.LAVA, lavaScale(player));
        return lava == null ? velocity : velocity.add(lava);
    }

    private static CultPlayer player(ProtocolVersion version) {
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
                return version;
            }

            @Override
            public ProtocolVersion getClientProtocol() {
                return version;
            }

            @Override
            public void disconnect(Component reason) {}

            @Override
            public void sendMessage(Component message) {}
        };
        User user =
                TestUsers.create(new User.Profile(UUID.randomUUID(), "Current_Diff"), new EmbeddedChannel(), platform);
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
