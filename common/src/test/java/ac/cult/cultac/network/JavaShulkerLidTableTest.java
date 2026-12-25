package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Shulker#getPhysicalPeek reads Mth#sin, which OptiFine's fast math replaces with a table of 4096 entries. A closing
 * lid sinks by up to 0.0782 a tick, 0.0002 less than a client falls from rest, and the tables place it up to 0.0007
 * apart: on the other table's lid the client stands where this one's lets it fall.
 */
class JavaShulkerLidTableTest {
    private static final int SHULKER = 100;
    private static final double FALL = -0.0784000015258789;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final float[] FAST = new float[4096];

    static {
        for (int i = 0; i < FAST.length; i++)
            FAST[i] = (float) ((double) Math.round(Math.sin((double) i * Math.PI * 2.0D / 4096.0D) * 1.0E8D) / 1.0E8D);
    }

    /**
     * A look along the axes gives both tables the same input, so nothing before the lid tells the client's.
     * {@code fast}: the client's own table; {@code expected}: the one the engine tries first.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,false,false", "V_1_21_11,false,true", "V_1_21_11,true,false", "V_1_21_11,true,true",
        "V_26_2,false,false", "V_26_2,false,true", "V_26_2,true,false", "V_26_2,true,true",
        "V_26_3,false,false", "V_26_3,false,true", "V_26_3,true,false", "V_26_3,true,true"
    })
    void aClosingLidCarriesTheClientOfEitherTable(ClientVersion version, boolean fast, boolean expected)
            throws Exception {
        try (var f = onOpenLid(version)) {
            f.player.trigHandler.preferVanillaMath(!expected);
            f.pongThrough(peek(f, (byte) 0));
            var client = new Client(version, fast);
            for (int tick = 0; tick < 24; tick++) {
                client.tick();
                PredictionResult result = f.tick(new Vec3(0.5, client.y, 0.5), client.onGround);
                assertTrue(exact(result), "tick " + tick + " ground " + client.onGround + ": " + describe(result));
            }
        }
    }

    /** A client that claims the ground over both tables' lids, or beside them, flags on every such tick. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,false,false,over", "V_1_21_11,false,true,over", "V_1_21_11,true,false,over",
        "V_1_21_11,true,true,over", "V_1_21_11,false,false,beside", "V_1_21_11,false,true,beside",
        "V_1_21_11,true,false,beside", "V_1_21_11,true,true,beside", "V_26_3,false,false,over",
        "V_26_3,true,true,over", "V_26_3,false,false,beside", "V_26_3,true,true,beside"
    })
    void aGroundClaimOffBothLidsFlags(ClientVersion version, boolean fast, boolean expected, String where)
            throws Exception {
        // The shulker's box ends at x 1, a player's half width further than its centre.
        double x = where.equals("beside") ? 1.0 + (double) 0.3F + 1.0E-4 : 0.5;
        double over = where.equals("over") ? 0.0015 : 0.0;
        for (int claimed = 6; claimed < 20; claimed++) {
            try (var f = onOpenLid(version)) {
                f.player.trigHandler.preferVanillaMath(!expected);
                f.pongThrough(peek(f, (byte) 0));
                var client = new Client(version, fast);
                for (int tick = 0; tick < claimed; tick++) {
                    client.tick();
                    PredictionResult stood = f.tick(new Vec3(0.5, client.y, 0.5), client.onGround);
                    assertTrue(stood.getFlags().isEmpty(), "tick " + tick + ": " + describe(stood));
                }
                // Entity#collide stops the fall before the walk, so a step off the lid still stands on it.
                if (x != 0.5) f.place(new Vec3(x, client.y, 0.5), new Vec3(0, client.velocity, 0));
                double lid = FLOOR_Y
                        + 1
                        + (double) Math.max(
                                physical(version, false, client.peek), physical(version, true, client.peek));
                PredictionResult claim = f.tick(new Vec3(x, lid + over, 0.5), true);
                JavaTickFixture.assertRejected(claim, "GroundSpoof");
            }
        }
    }

    /** A client without input on the lid of a shulker that ticks after it and closes from fully open. */
    private static final class Client {
        private final ClientVersion version;
        private final boolean fast;
        float peek = 1.0F;
        double y = FLOOR_Y + 2;
        double velocity = FALL;
        boolean onGround;

        Client(ClientVersion version, boolean fast) {
            this.version = version;
            this.fast = fast;
        }

        void tick() {
            double lid = FLOOR_Y + 1 + (double) physical(version, fast, peek);
            onGround = y + velocity <= lid;
            y = onGround ? lid : y + velocity;
            velocity = ((onGround ? 0.0 : velocity) - 0.08) * 0.98F;
            peek = Math.max(0.0F, peek - 0.05F);
        }
    }

    private static JavaTickFixture onOpenLid(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.place(new Vec3(5.5, FLOOR_Y, 5.5), new Vec3(0, FALL, 0));
        f.input(NONE);
        f.player.compensatedEntities.addEntity(SHULKER, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
        f.player.compensatedEntities.getEntity(SHULKER).refreshDimensions(f.player);
        f.pongThrough(peek(f, (byte) 100));
        for (int tick = 0; tick < 22; tick++) f.tick(new Vec3(5.5, FLOOR_Y, 5.5), true);
        f.player.xRot = f.player.yRot = 0.0F;
        f.place(new Vec3(0.5, FLOOR_Y + 2, 0.5), new Vec3(0, FALL, 0));
        PredictionResult standing = f.tick(new Vec3(0.5, FLOOR_Y + 2, 0.5), true);
        assertTrue(exact(standing), describe(standing));
        return f;
    }

    private static float physical(ClientVersion version, boolean fast, float peek) {
        float angle = (0.5F + peek) * (float) Math.PI;
        return 0.5F - (fast ? FAST[(int) (angle * 651.8986F) & 4095] : VanillaMath.sin(version, angle)) * 0.5F;
    }

    /** The shulker's DATA_PEEK_ID; its proof transaction. */
    private static int peek(JavaTickFixture f, byte peek) {
        var packet = new EntityMetadata(
                SHULKER, List.of(EntityMetadata.Entry.byteValue(WatchableIndexUtil.SHULKER_PEEK, peek)));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }
}
