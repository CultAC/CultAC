package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A piston and a shulker that opens move a player in the same client tick. Shulker#onPeekAmountChange lifts it among
 * the entity ticks, before or after the player's own, and PistonMovingBlockEntity#moveCollidedEntities shoves it among
 * the block entities: after LocalPlayer#sendPosition, or from 26.3 before it. Neither changes Entity#deltaMovement.
 */
class JavaPistonShulkerTickTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final double FALL = 0.08 * (double) 0.98F;
    private static final double SHOVE = 0.51;
    private static final int SHULKER = 100;
    private static final double LID = FLOOR_Y + 1;
    // The box starts at the west side of the lid, where the pushed block's face is.
    private static final double X = (double) (0.6F / 2.0F);

    /** An east piston pushes a block over the lid the player stands on. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11,0", "V_1_21_11,1", "V_26_1,0", "V_26_1,1", "V_26_2,0", "V_26_2,1", "V_26_3,0"})
    void aPistonShovesAPlayerAnOpeningLidLifts(ClientVersion version, int later) throws Exception {
        try (var f = onTheLid(version)) {
            if (version == ClientVersion.V_26_3) {
                accept(f, new Vec3(X + SHOVE, LID + lift(version, 1), 0.5), true);
                accept(f, new Vec3(X + 2 * SHOVE - 0.01, LID + lift(version, 2), 0.5), true);
            } else {
                accept(f, new Vec3(X, LID + lift(version, 1 - later), 0.5), true);
                accept(f, new Vec3(X + SHOVE, LID + lift(version, 2 - later), 0.5), true);
                accept(f, new Vec3(X + 2 * SHOVE - 0.01, LID + lift(version, 2) - FALL, 0.5), false);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,0.2,0", "V_1_21_11,0,0.4", "V_1_21_11,0,0.5", "V_1_21_11,0,0.65",
        "V_26_2,0.2,0", "V_26_2,0,0.4", "V_26_2,0,0.5", "V_26_2,0,0.65"
    })
    void aMoveLongerThanBothFlags(ClientVersion version, double east, double up) throws Exception {
        try (var f = onTheLid(version)) {
            accept(f, new Vec3(X, LID + lift(version, 1), 0.5), true);
            PredictionResult longer = f.tick(new Vec3(X + SHOVE + east, LID + lift(version, 2) + up, 0.5), true);
            assertFalse(longer.getFlags().isEmpty(), describe(longer));
        }
    }

    /** An up piston lifts the block beside the shulker, and the player stands on both. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11,0", "V_1_21_11,1", "V_26_1,0", "V_26_1,1", "V_26_2,0", "V_26_2,1"})
    void aPistonLiftsAPlayerHigherThanTheLid(ClientVersion version, int later) throws Exception {
        try (var f = fixture(version)) {
            fire(f, new BlockPos(1, FLOOR_Y - 1, 0), Direction.UP, new Vec3(1, LID, 0.5));
            accept(f, new Vec3(1, LID + lift(version, 1 - later), 0.5), true);
            accept(f, new Vec3(1, LID + 0.5, 0.5), true);
            accept(f, new Vec3(1, LID + 1, 0.5), true);
        }
    }

    private static JavaTickFixture onTheLid(ClientVersion version) throws Exception {
        var f = fixture(version);
        fire(f, new BlockPos(-2, FLOOR_Y + 1, 0), Direction.EAST, new Vec3(X, LID, 0.5));
        return f;
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.compensatedEntities.addEntity(SHULKER, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
        return f;
    }

    /** The client standing at {@code at} when it handles the piston's block event and the shulker's DATA_PEEK_ID. */
    private static void fire(JavaTickFixture f, BlockPos base, Direction facing, Vec3 at) throws Exception {
        var registry = DataTables.defaults().registry();
        int piston = registry.with(
                registry.block("minecraft:piston").defaultState(),
                "facing",
                facing == Direction.UP ? "up" : "east");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(base.relative(facing), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(at, new Vec3(0, -FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.input(NONE);
        accept(f, at, true);
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, facing.get3DDataValue(), piston);
        int proof = f.player.lastTransactionSent.get() + 1;
        f.player.compensatedEntities.updateEntityMetadata(
                SHULKER,
                List.of(new EntityMetadata.Entry(
                        WatchableIndexUtil.SHULKER_PEEK, (byte) 100, ByteBuffer.allocate(0))),
                proof);
        assertEquals(proof, f.player.sendTrailingTransaction());
        f.pongThrough(proof);
    }

    /** Shulker#getPhysicalPeek after {@code steps} of Shulker#updatePeekAmount from closed. */
    private static double lift(ClientVersion version, int steps) {
        float peek = 0.0F;
        for (int step = 0; step < steps; step++) peek += 0.05F;
        return 0.5F - VanillaMath.sin(version, (0.5F + peek) * (float) Math.PI) * 0.5F;
    }

    private static void accept(JavaTickFixture f, Vec3 at, boolean onGround) throws Exception {
        PredictionResult result = f.tick(at, onGround);
        assertTrue(exact(result), at + " " + describe(result));
    }
}
