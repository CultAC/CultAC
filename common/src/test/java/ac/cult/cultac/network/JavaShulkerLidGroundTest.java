package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * From 26.3 Minecraft#tick sends the position after ClientLevel#tickEntities. A shulker that ticks after the player
 * pushes it with Shulker#onPeekAmountChange between its travel and that packet, and an Entity#move without a downward
 * move clears Entity#onGround.
 */
class JavaShulkerLidGroundTest {
    private static final int SHULKER = 100;
    private static final double FALL = -0.08 * (double) 0.98F;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    /** The client ticks between closed and open. */
    private static final int STEPS = 20;

    private static final Vec3 ON_THE_LID = new Vec3(0.5, FLOOR_Y + 1, 0.5);
    /** The client touches the side of the shell that opens towards it. */
    private static final Vec3 BESIDE_THE_LID = new Vec3(1.0 + (double) (0.6F / 2.0F), FLOOR_Y, 0.5);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aLidThatTicksAfterTheClientLiftsItOffTheGround(ClientVersion version) throws Exception {
        try (var f = opening(version, true, Direction.DOWN, ON_THE_LID)) {
            for (int step = 1; step <= STEPS; step++) {
                assertExact(step, f.tick(ON_THE_LID.add(0, open(version, step), 0), false));
            }
            assertExact(STEPS + 1, f.tick(ON_THE_LID.add(0, 1, 0), true));
        }
    }

    @ParameterizedTest
    @CsvSource({"V_26_3,false", "V_26_4,false", "V_26_3,true", "V_26_4,true"})
    void aLidThatTicksAfterTheClientPushesItOffTheGround(ClientVersion version, boolean walks) throws Exception {
        try (var f = opening(version, true, Direction.WEST, BESIDE_THE_LID)) {
            double z = 0.0, velocity = 0.0;
            if (walks) f.input(FORWARD);
            for (int step = 1; step <= STEPS + 2; step++) {
                boolean ground = step == 1 || step > STEPS + 1;
                if (walks) {
                    velocity += ClientMoveInput.of(f, FORWARD, 1.0F, ground ? 0.1F : 0.02F, 0.0F).z;
                    z += velocity;
                    velocity *= ground ? 0.6F * 0.91F : 0.91F;
                }
                Vec3 at = BESIDE_THE_LID.add(open(version, Math.min(step, STEPS)), 0, z);
                boolean pushed = step <= STEPS && z < 0.5 + (double) (0.6F / 2.0F);
                if (!pushed) break;
                assertExact(step, f.tick(at, false));
            }
        }
    }

    /** A client off the ground without a push from the lid claims what Entity#move did not leave. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aClientTheLidDoesNotPushOffTheGroundFlags(ClientVersion version) throws Exception {
        // The lid is open, and pushed the client in the tick before.
        try (var f = opening(version, true, Direction.DOWN, ON_THE_LID)) {
            for (int step = 1; step <= STEPS; step++) f.tick(ON_THE_LID.add(0, open(version, step), 0), false);
            assertGroundSpoof(f.tick(ON_THE_LID.add(0, 1, 0), false));
        }
        // The lid pushes first, and the travel lands on it.
        try (var f = opening(version, false, Direction.DOWN, ON_THE_LID)) {
            assertGroundSpoof(f.tick(ON_THE_LID.add(0, open(version, 1), 0), false));
        }
        // The lid opens away from the client.
        try (var f = opening(version, true, Direction.EAST, BESIDE_THE_LID)) {
            assertGroundSpoof(f.tick(BESIDE_THE_LID, false));
        }
        // The lid does not reach the client.
        try (var f = opening(version, true, Direction.WEST, BESIDE_THE_LID.add(0.1, 0, 0))) {
            assertGroundSpoof(f.tick(BESIDE_THE_LID.add(0.1, 0, 0), false));
        }
    }

    /** The client standing at {@code at} when it handles DATA_PEEK_ID of a shulker attached to {@code attached}. */
    private static JavaTickFixture opening(ClientVersion version, boolean after, Direction attached, Vec3 at)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.compensatedEntities.addEntity(
                SHULKER, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
        f.player.compensatedEntities.getEntity(SHULKER).refreshDimensions(f.player);
        if (!after) f.player.compensatedEntities.appendSelfToClientTickOrder();
        metadata(
                f,
                new EntityMetadata.Entry(WatchableIndexUtil.SHULKER_ATTACH_FACE, attached, ByteBuffer.allocate(0)));
        f.input(NONE);
        f.place(at, new Vec3(0, FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.xRot = f.player.yRot = 0.0F;
        assertExact(0, f.tick(at, true));
        metadata(f, new EntityMetadata.Entry(WatchableIndexUtil.SHULKER_PEEK, (byte) 100, ByteBuffer.allocate(0)));
        return f;
    }

    private static void metadata(JavaTickFixture f, EntityMetadata.Entry entry) throws Exception {
        int proof = f.player.lastTransactionSent.get() + 1;
        f.player.compensatedEntities.updateEntityMetadata(SHULKER, List.of(entry), proof);
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    /** Shulker#getPhysicalPeek after {@code steps} of Shulker#updatePeekAmount from closed. */
    private static double open(ClientVersion version, int steps) {
        float peek = 0.0F;
        for (int step = 0; step < steps; step++) peek = Math.min(1.0F, peek + 0.05F);
        return 0.5F - VanillaMath.sin(version, (0.5F + peek) * (float) Math.PI) * 0.5F;
    }

    private static void assertExact(int step, PredictionResult result) {
        assertTrue(exact(result), "step " + step + " " + describe(result));
    }

    private static void assertGroundSpoof(PredictionResult result) {
        assertTrue(result.hasFlag(NoFallPseudo.class), describe(result));
    }
}
