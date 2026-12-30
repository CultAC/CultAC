package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A fall beside and into powder snow. PowderSnowBlock#getCollisionShape is solid for an entity that has fallen far enough, and
 * Entity#collide reads the distance before Entity#move adds the travel to it: the travel that passes that distance
 * inside the block enters it, and the next one starts inside.
 */
class PowderSnowFallPhaseTest {
    private static final int SNOW_Y = FLOOR_Y + 1;
    // The body reaches 0.05 into the powder snow block at x 1. The feet stay in the air block at x 0, so
    // PowderSnowBlock#entityInside leaves the fall distance alone.
    private static final double IN_SNOW_X = 0.75;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3", "V_26_4"})
    void theTravelThatPassesTheDistanceInsideTheSnowIsNoPhase(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            PredictionResult entered = fall(f, SNOW_Y + 3.15, 8);
            assertTrue(f.player.y < SNOW_Y + 0.9F, "in the snow at " + f.player.y);
            assertTrue(exact(entered), describe(entered));
            assertEquals(0, phases(f));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3", "V_26_4"})
    void aMoveIntoSnowThatWasSolidAtItsStartFlags(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            PredictionResult before = fall(f, SNOW_Y + 3.75, 8);
            assertTrue(exact(before), describe(before));
            // A Phase check of its own judges the move into the snow, which no other check's setback silences.
            var phase = new RecordingPhase(f.player);
            phase.move(new Vec3(f.player.x, f.player.y, f.player.z));
            PredictionResult landed = f.tick(new Vec3(IN_SNOW_X, SNOW_Y + (double) 0.9F, 0.5), true);
            assertTrue(exact(landed), describe(landed));
            phase.onPredictionComplete(new PredictionComplete(landed, null, null));
            phase.move(new Vec3(IN_SNOW_X, SNOW_Y + 0.4, 0.5));
            assertEquals(1, phase.flags);
        }
    }

    private static double phases(JavaTickFixture f) {
        return f.player.checkManager.getCheck(Phase.class).violations;
    }

    /** A fall of {@code ticks} travels from rest at {@code y}; the last one's prediction. */
    private static PredictionResult fall(JavaTickFixture f, double y, int ticks) throws Exception {
        f.player.compensatedWorld.updateBlock(new BlockPos(1, SNOW_Y, 0), BlockIds.POWDER_SNOW.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 at = new Vec3(IN_SNOW_X, y, 0.5);
        f.place(at, Vec3.ZERO);
        PredictionResult last = f.tick(at, false);
        double velocity = 0.0;
        for (int tick = 0; tick < ticks; tick++) {
            assertTrue(exact(last), "tick " + tick + " " + describe(last));
            assertEquals(0, phases(f));
            velocity = (velocity - 0.08) * (double) 0.98F;
            at = at.add(0, velocity, 0);
            last = f.tick(at, false);
        }
        return last;
    }

    private static final class RecordingPhase extends Phase {
        private int flags;

        private RecordingPhase(CultPlayer player) {
            super(player);
        }

        private void move(Vec3 to) {
            var move = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, false, false, true, false);
            onMovePlayer(
                    new PacketReceiveEvent<>(null, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, move),
                    player,
                    move);
        }

        @Override
        public boolean flag(String verbose) {
            flags++;
            return false;
        }
    }
}
