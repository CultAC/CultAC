package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Before 26.3 LocalPlayer#sendPosition runs before a later shulker's tick. Shulker#onPeekAmountChange then lifts a client
 * that landed on the shell, which clears Entity#onGround, and a player_position the client handles next leaves that
 * alone, so the travel from the new position starts off the ground.
 */
class JavaShulkerLidTeleportGroundTest {
    private static final int SHULKER = 100;
    private static final float WEST = 90.0F;
    private static final double FALL = -0.08 * (double) 0.98F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Vec3 LID = new Vec3(0.5, FLOOR_Y + 1, 0.5);
    private static final Vec3 TARGET = new Vec3(0.5, FLOOR_Y + 3, 0.5);

    /** {@code proven}: the client answers the shulker's DATA_PEEK_ID before the landing, or only with the teleport. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, true", "V_1_21_11, false", "V_26_1, true", "V_26_1, false", "V_26_2, true", "V_26_2, false"
    })
    void theTravelAfterTheTeleportStartsOffTheGround(ClientVersion version, boolean proven) throws Exception {
        PredictionResult step = step(version, true, true, proven, LID, false);
        assertTrue(exact(step), describe(step));
    }

    @ParameterizedTest
    @CsvSource({"V_1_21_11", "V_26_1", "V_26_2"})
    void withoutALidThatLiftsTheClientTheGroundStays(ClientVersion version) throws Exception {
        for (PredictionResult step : List.of(
                // The shulker stays shut.
                step(version, false, true, true, LID, true),
                // The shulker ticks before the client, whose travel then lands on the lid.
                step(version, true, false, true, LID.add(0, 0.006155819, 0), true),
                // The lid does not reach the client.
                step(version, true, true, true, new Vec3(2.5, FLOOR_Y, 0.5), true))) {
            assertTrue(exact(step), describe(step));
        }
    }

    /** The first step from {@link #TARGET}, with the input of the ground or of the air, after a tick at {@code at}. */
    private static PredictionResult step(
            ClientVersion version, boolean opens, boolean after, boolean proven, Vec3 at, boolean ground)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedEntities.addEntity(
                    SHULKER, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
            f.player.compensatedEntities.getEntity(SHULKER).refreshDimensions(f.player);
            if (!after) f.player.compensatedEntities.appendSelfToClientTickOrder();
            metadata(f, WatchableIndexUtil.SHULKER_ATTACH_FACE, Direction.DOWN, true);
            f.player.xRot = WEST;
            f.player.yRot = 0.0F;
            Vec3 start = new Vec3(at.x, at.y >= LID.y ? LID.y : at.y, at.z);
            f.place(start, new Vec3(0, FALL, 0));
            f.player.onGround = f.player.lastOnGround = true;
            PredictionResult still = f.tick(start, true);
            assertTrue(exact(still), "still " + describe(still));
            if (opens) metadata(f, WatchableIndexUtil.SHULKER_PEEK, (byte) 100, proven);
            PredictionResult landed = f.tick(at, true);
            assertFalse(!landed.getFlags().isEmpty(), "landed " + describe(landed));
            f.input(FORWARD);
            JavaShulkerLidPushTest.serverTeleport(f, TARGET, new RelativeFlag(0), TARGET);
            f.player.xRot = WEST;
            f.player.yRot = 0.0F;
            double x = ClientMoveInput.of(f, FORWARD, 1.0F, ground ? 0.1F : 0.02F, WEST).x;
            return f.tick(TARGET.add(x, 0, 0), false);
        }
    }

    private static void metadata(JavaTickFixture f, int index, Object value, boolean proven) throws Exception {
        int proof = f.player.lastTransactionSent.get() + 1;
        var entry = new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0));
        f.player.compensatedEntities.updateEntityMetadata(SHULKER, List.of(entry), proof);
        int sent = f.player.sendTrailingTransaction();
        if (proven) f.pongThrough(sent);
    }
}
