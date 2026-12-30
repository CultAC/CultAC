package ac.cult.cultac.events.packets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.CultMath;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** WorldBorder#isInsideCloseToBorder answers as the two-distance evaluation for every border the client can hold. */
class WorldBorderCloseParityTest {
    private static final double[] CENTERS = {0.0D, -0.0D, 0.5D, -1234.25D, 29_999_000.0D};
    private static final double[] POSITIONS = {
        -60.0D, -5.5D, -4.0D, -0.0D, 0.0D, 3.0D, 4.9D, 5.0D, 5.1D, 7.0D, 1239.0D, 29_999_983.0D, 30_000_000.0D,
        Double.NaN
    };
    private static final double[][] REACHES = {{1.0D, 1.0D}, {1.6D, 3.2D}, {0.0D, 0.0D}, {2.0D, 1.0D}};

    private CultPlayer player;
    private EmbeddedChannel channel;

    @BeforeEach
    void setUp() {
        OfflineCultTestBootstrap.installConfig();
        channel = new EmbeddedChannel();
        player = new CultPlayer(TestUsers.create(new User.Profile(UUID.randomUUID(), "Border_Parity"), channel));
    }

    @AfterEach
    void close() {
        player.onRemove();
        channel.runPendingTasks();
        channel.finishAndReleaseAll();
    }

    @Test
    void staticAndTickLerpedBordersAnswerAsTheTwoDistanceEvaluation() {
        PacketWorldBorder border = new PacketWorldBorder(player);
        double[][] statics = {
            {59_999_968.0D, 59_999_968.0D}, {10.0D, 10.0D}, {0.0D, 0.0D}, {-0.0D, 0.0D}, {Double.NaN, Double.NaN}
        };
        for (double[] sizes : statics) {
            border.tickBasedLerp = false;
            border.oldDiameter = sizes[0];
            border.newDiameter = sizes[1];
            sweep(border, "static " + sizes[0] + "/" + sizes[1]);
        }
        long[][] lerps = {{20L, 0L}, {20L, 1L}, {20L, 5L}, {20L, 20L}, {20L, 25L}, {0L, 0L}, {1L, 1L}};
        for (long[] lerp : lerps) {
            border.tickBasedLerp = true;
            border.oldDiameter = 100.0D;
            border.newDiameter = 10.0D;
            border.lerpDurationTicks = lerp[0];
            border.lerpElapsedTicks = lerp[1];
            sweep(border, "tick lerp " + lerp[0] + "/" + lerp[1]);
        }
    }

    private static void sweep(PacketWorldBorder border, String state) {
        for (double absoluteMaxSize : new double[] {29_999_984.0D, 5.0D}) {
            border.absoluteMaxSize = absoluteMaxSize;
            for (double centerX : CENTERS) {
                for (double centerZ : CENTERS) {
                    border.centerX = centerX;
                    border.centerZ = centerZ;
                    for (double x : POSITIONS) {
                        for (double z : POSITIONS) {
                            for (double[] reach : REACHES) {
                                assertEquals(
                                        twoDistance(border, x, z, reach[0], reach[1]),
                                        border.isInsideCloseToBorder(x, z, reach[0], reach[1]),
                                        () -> state + " max " + absoluteMaxSize + " center " + centerX + "," + centerZ
                                                + " at " + x + "," + z + " reach " + reach[0] + "/" + reach[1]);
                            }
                        }
                    }
                }
            }
        }
    }

    private static DesyncStatus twoDistance(PacketWorldBorder b, double x, double z, double bbMaxLow, double bbMaxHigh) {
        double minDiameter;
        double maxDiameter;
        if (b.tickBasedLerp) {
            double updated = lerpDiameter(b, b.lerpElapsedTicks);
            double before = lerpDiameter(b, Math.max(0L, b.lerpElapsedTicks - 1L));
            minDiameter = Math.min(updated, before);
            maxDiameter = Math.max(updated, before);
        } else {
            minDiameter = Math.min(b.oldDiameter, b.newDiameter);
            maxDiameter = Math.max(b.oldDiameter, b.newDiameter);
        }
        if (distanceToBorder(b, x, z, maxDiameter) < bbMaxLow * 2.0D
                && isWithinBounds(b, x, z, minDiameter, bbMaxLow)) {
            return DesyncStatus.TRUE;
        }
        if (distanceToBorder(b, x, z, minDiameter) >= bbMaxHigh * 2.0D
                || !isWithinBounds(b, x, z, maxDiameter, bbMaxHigh)) {
            return DesyncStatus.FALSE;
        }
        return DesyncStatus.UNKNOWN;
    }

    private static double lerpDiameter(PacketWorldBorder b, long updates) {
        if (b.lerpDurationTicks <= 0L) return b.newDiameter;
        double progress = (double) updates / (double) b.lerpDurationTicks;
        return progress < 1.0D ? CultMath.lerp(progress, b.oldDiameter, b.newDiameter) : b.newDiameter;
    }

    private static double distanceToBorder(PacketWorldBorder b, double x, double z, double diameter) {
        double fromWest = x - edge(b, b.centerX - diameter / 2.0D);
        double fromEast = edge(b, b.centerX + diameter / 2.0D) - x;
        double fromNorth = z - edge(b, b.centerZ - diameter / 2.0D);
        double fromSouth = edge(b, b.centerZ + diameter / 2.0D) - z;
        return Math.min(Math.min(Math.min(fromWest, fromEast), fromNorth), fromSouth);
    }

    private static boolean isWithinBounds(PacketWorldBorder b, double x, double z, double diameter, double margin) {
        return x >= edge(b, b.centerX - diameter / 2.0D) - margin
                && x < edge(b, b.centerX + diameter / 2.0D) + margin
                && z >= edge(b, b.centerZ - diameter / 2.0D) - margin
                && z < edge(b, b.centerZ + diameter / 2.0D) + margin;
    }

    private static double edge(PacketWorldBorder b, double coordinate) {
        return CultMath.clamp(coordinate, -b.absoluteMaxSize, b.absoluteMaxSize);
    }
}
