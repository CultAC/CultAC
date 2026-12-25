package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** A client rides a boosted strider off stone onto a lava pool two blocks deep; the pool starts at x = 0. */
class JavaStriderOntoLavaTest {
    private static final int STRIDER = 100;

    private record Move(double x, double y, boolean onGround) {}

    private record Ride(int boost, int elapsed, double x, double speedX, List<Move> moves) {}

    private static final Ride V_1_21_11 = new Ride(
            725,
            44,
            -0.038591591124,
            0.107917400814,
            List.of(
                    new Move(0.069760237758, 1, true),
                    new Move(0.178550322034, 1, true),
                    new Move(0.287776202847, 1, true),
                    new Move(0.397436362572, 1, true),
                    new Move(0.507529797495, 1, true),
                    new Move(0.618055769602, 0.92159999847412, false),
                    new Move(0.690454169982, 0.76636799395752, false),
                    new Move(0.768434498683, 0.53584062504456, true),
                    new Move(0.960839670317, 0.5, true)));
    private static final Ride V_26_2 = new Ride(
            177,
            36,
            -0.118897244882,
            0.148312046475,
            List.of(
                    new Move(0.030885599684, 1, true),
                    new Move(0.182120095492, 1, true),
                    new Move(0.334790081219, 1, true),
                    new Move(0.488873917781, 1, true),
                    new Move(0.644350253497, 0.92159999847412, false),
                    new Move(0.746373049597, 0.76636799395752, true)));

    @ParameterizedTest(name = "{0}")
    @MethodSource("rides")
    void everyMoveOntoTheLavaIsAccepted(String release, ClientVersion version, Ride ride) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            VehicleGround ground = f.player.checkManager.getCheck(VehicleGround.class);
            ground.setEnabled(true);
            for (int x = -4; x <= 4; x++) {
                for (int z = -2; z <= 2; z++) {
                    int block = (x < 0 ? BlockIds.STONE : BlockIds.LAVA).defaultState();
                    for (int y = FLOOR_Y; y <= FLOOR_Y + 1; y++)
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), block);
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 start = new Vec3(ride.x, FLOOR_Y + 2, 0.5);
            f.place(start, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(STRIDER, EntityTypeIds.STRIDER, start, 0, 0, 0);
            var strider = (PacketEntityStrider) f.player.compensatedEntities.getEntity(STRIDER);
            strider.hasSaddle = true;
            strider.boost.onSynced(ride.boost, false);
            for (int tick = 1; tick <= ride.elapsed; tick++) strider.boost.tick(-tick);
            f.player
                    .getInventory()
                    .inventory
                    .setHeldItem(ItemUtil.modelItems().stack("minecraft:warped_fungus_on_a_stick", 1));
            f.setPassengers(STRIDER, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            strider.onGround = true;
            f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
            f.player
                    .checkManager
                    .getSimulationProcessor()
                    .seedStartingVelocity(new Vec3(ride.speedX * (0.6F * 0.91F), JavaTickFixture.RESTING_Y, 0));
            f.player.xRot = -90.0F;

            StringBuilder report = new StringBuilder();
            boolean clean = true;
            for (Move move : ride.moves) {
                PredictionResult result = f.rideTick(new Vec3(move.x, FLOOR_Y + 1 + move.y, 0.5), move.onGround);
                clean &= result.getFlags().isEmpty() && !result.isExempt() && ground.violations == 0;
                report.append(move)
                        .append(' ')
                        .append(describe(result))
                        .append(" VehicleGround ")
                        .append(ground.violations)
                        .append("; ");
            }
            assertTrue(clean, release + ": " + report);
            assertEquals(ride.moves.getLast().onGround, strider.onGround, release);
        }
    }

    static Stream<Arguments> rides() {
        return Stream.of(
                Arguments.of("1.21.11", ClientVersion.V_1_21_11, V_1_21_11),
                Arguments.of("26.2", ClientVersion.V_26_2, V_26_2),
                Arguments.of("26.3", ClientVersion.V_26_3, V_26_2));
    }
}
