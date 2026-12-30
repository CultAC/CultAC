package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A shulker's lid lifts the client that stands on it and presses it against a ceiling. Shulker#onPeekAmountChange pushes
 * with Entity#move, which zeroes the y of deltaMovement where the ceiling cuts it, so the client's travel has no fall,
 * meets no floor and leaves it off the ground at the same height until the lid is open.
 */
class JavaShulkerLidCeilingTest {
    private static final int SHULKER = 100;
    private static final int STEPS = 20;
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, true", "V_1_21_11, false", "V_26_1, true", "V_26_1, false", "V_26_2, true", "V_26_2, false",
        "V_26_3, true", "V_26_3, false"
    })
    void theClientHangsBetweenTheLidAndTheCeiling(ClientVersion version, boolean lidTicksAfter) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 3, 0), BlockIds.STONE.defaultState());
            ride(f, new Client(FLOOR_Y + 3.0, Pose.STANDING), lidTicksAfter, STEPS + 1, false);
        }
    }

    /** Player#updatePlayerPose changes no pose while not even the swimming box fits, as inside the lid. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, true", "V_1_21_11, false", "V_26_1, true", "V_26_1, false", "V_26_2, true", "V_26_2, false",
        "V_26_3, true", "V_26_3, false"
    })
    void theShiftKeyLeavesAClientInsideTheLidStanding(ClientVersion version, boolean lidTicksAfter) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 3, 0), BlockIds.STONE.defaultState());
            ride(f, new Client(FLOOR_Y + 3.0, Pose.STANDING), lidTicksAfter, STEPS + 1, true);
        }
    }

    /**
     * A crouching client whose head touches the ceiling never moves while the lid opens, and sends no packet. The lid's
     * last push ends the fall of the tick after it, and only then the client falls.
     */
    @ParameterizedTest
    @CsvSource({"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aClientThatSendsNothingHangsUntilTheLidStops(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int slab = REGISTRY.with(REGISTRY.block("minecraft:stone_slab").defaultState(), "type", "top");
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 2, 0), slab);
            f.input(SHIFT);
            ride(f, new Client(FLOOR_Y + 2.5, Pose.CROUCHING), true, STEPS + 2, false);
        }
    }

    /** The client on a closed shulker, whose lid opens for {@code ticks}; {@code shift} presses the key on the way. */
    private static void ride(JavaTickFixture f, Client client, boolean lidTicksAfter, int ticks, boolean shift)
            throws Exception {
        ClientVersion version = f.player.getClientVersion();
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.compensatedEntities.addEntity(
                SHULKER, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
        f.player.compensatedEntities.getEntity(SHULKER).refreshDimensions(f.player);
        if (!lidTicksAfter) f.player.compensatedEntities.appendSelfToClientTickOrder();
        metadata(f, WatchableIndexUtil.SHULKER_ATTACH_FACE, Direction.DOWN);
        f.place(new Vec3(0.5, client.y, 0.5), new Vec3(0, client.fall, 0));
        f.player.onGround = f.player.lastOnGround = true;
        assertExact(0, f.tick(new Vec3(0.5, client.y, 0.5), true));
        metadata(f, WatchableIndexUtil.SHULKER_PEEK, (byte) 100);
        boolean reportsLast = version.isNewerThanOrEquals(ClientVersion.V_26_3);
        boolean silent = client.height == Pose.CROUCHING.height;
        double sentY = client.y;
        boolean sentGround = true;
        float peek = 0.0F;
        for (int tick = 1; tick <= ticks; tick++) {
            float next = tick <= STEPS ? Math.min(1.0F, peek + 0.05F) : peek;
            float from = open(version, peek);
            float to = open(version, next);
            peek = next;
            if (shift && tick == STEPS / 2) f.input(SHIFT);
            if (!lidTicksAfter) client.push(from, to);
            client.travel();
            double y = client.y;
            boolean onGround = client.onGround;
            if (lidTicksAfter) client.push(from, to);
            if (reportsLast) {
                y = client.y;
                onGround = client.onGround;
            }
            // LocalPlayer#sendPosition, which sends a position on every twentieth tick at the latest.
            if (!silent || y != sentY || tick % 20 == 0) f.tick(new Vec3(0.5, y, 0.5), onGround);
            else if (onGround != sentGround) f.statusTick(onGround, false);
            else f.tickEnd();
            sentY = y;
            sentGround = onGround;
            assertExact(tick, f.player.checkManager.getSimulationProcessor().getLastPrediction());
        }
    }

    /** The client's height, fall and ground, as Entity#move and LivingEntity#travel leave them. */
    private static final class Client {
        final double highest;
        final float height;
        double y = FLOOR_Y + 1.0;
        double lid = y;
        double fall = -0.08 * (double) 0.98F;
        boolean onGround = true;

        Client(double ceiling, Pose pose) {
            height = pose.height;
            highest = ceiling - (double) height;
        }

        void travel() {
            // Shapes#collide stops nothing that overlaps the lid already.
            boolean lands = fall < 0.0 && y >= lid - 1.0E-7 && y + fall < lid;
            y = lands ? lid : y + fall;
            onGround = lands;
            fall = ((lands ? 0.0 : fall) - 0.08) * (double) 0.98F;
        }

        void push(float from, float to) {
            float growth = to - from;
            lid = FLOOR_Y + 1.0 + (double) to;
            if (growth <= 0.0F) return;
            double pushed = Math.min(growth, highest - y);
            if (pushed != growth) fall = 0.0;
            y += pushed;
            onGround = false;
        }
    }

    /** Shulker#getPhysicalPeek. */
    private static float open(ClientVersion version, float peek) {
        return 0.5F - VanillaMath.sin(version, (0.5F + peek) * (float) Math.PI) * 0.5F;
    }

    private static void metadata(JavaTickFixture f, int index, Object value) throws Exception {
        int proof = f.player.lastTransactionSent.get() + 1;
        var entry = new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0));
        f.player.compensatedEntities.updateEntityMetadata(SHULKER, List.of(entry), proof);
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    private static void assertExact(int tick, PredictionResult result) {
        assertTrue(exact(result), "tick " + tick + " " + describe(result));
    }
}
