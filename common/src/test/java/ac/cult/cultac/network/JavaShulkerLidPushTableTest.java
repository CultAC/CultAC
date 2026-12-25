package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Shulker#onPeekAmountChange moves an entity by the growth of Shulker#getPhysicalPeek, which reads Mth#sin: a client
 * with OptiFine's fast math, whose table has 4096 entries, is moved up to 0.0008 a tick further or less far.
 */
class JavaShulkerLidPushTableTest {
    private static final int SHULKER = 100;
    private static final int VEHICLE = 101;
    private static final double FALL = -0.0784000015258789;
    /** Between the closed shell and the pushed entity's box. */
    private static final double GAP = 0.0001;

    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final float[] FAST = new float[4096];

    static {
        for (int i = 0; i < FAST.length; i++)
            FAST[i] = (float) ((double) Math.round(Math.sin((double) i * Math.PI * 2.0D / 4096.0D) * 1.0E8D) / 1.0E8D);
    }

    /**
     * {@code fast}: the client's own table; {@code expected}: the one the engine tries first; {@code after}: the
     * shulker ticks after the player in ClientLevel#tickEntities.
     */
    static List<Arguments> clients() {
        var rows = new ArrayList<Arguments>();
        for (var version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3))
            for (boolean fast : new boolean[] {false, true})
                for (boolean expected : new boolean[] {false, true})
                    for (boolean after : new boolean[] {false, true})
                        rows.add(Arguments.of(version, fast, expected, after));
        return rows;
    }

    @ParameterizedTest
    @MethodSource("clients")
    void anOpeningLidLiftsTheClientOfEitherTable(ClientVersion version, boolean fast, boolean expected, boolean after)
            throws Exception {
        try (var f = opening(version, after, Direction.DOWN, new Vec3(0.5, FLOOR_Y + 1, 0.5))) {
            f.player.trigHandler.preferVanillaMath(!expected);
            f.pongThrough(peek(f, (byte) 100));
            double y = FLOOR_Y + 1, velocity = FALL;
            float peek = 0.0F;
            for (int tick = 0; tick < 26; tick++) {
                float opened = Math.min(1.0F, peek + 0.05F);
                float push = physical(version, fast, opened) - physical(version, fast, peek);
                double lid = FLOOR_Y + 1 + (double) physical(version, fast, after ? peek : opened);
                if (!after) y += push;
                boolean onGround = y + velocity <= lid;
                y = onGround ? lid : y + velocity;
                velocity = ((onGround ? 0.0 : velocity) - 0.08) * 0.98F;
                // From 26.3 the client reports after every entity ticked; a lifting Entity#move leaves the ground.
                boolean reported = after && version.isNewerThanOrEquals(ClientVersion.V_26_3);
                if (reported) {
                    y += push;
                    onGround &= push <= 0;
                }
                PredictionResult result = f.tick(new Vec3(0.5, y, 0.5), onGround);
                assertTrue(exact(result), "tick " + tick + " ground " + onGround + ": " + describe(result));
                if (after && !reported) y += push;
                peek = opened;
            }
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aLidThatOpensSidewaysPushesTheClientOfEitherTable(
            ClientVersion version, boolean fast, boolean expected, boolean after) throws Exception {
        pushed(version, fast, expected, after, -1, 0.0);
    }

    /** Beside the push of its own table no client ends, on either side and in no tick. */
    @ParameterizedTest
    @MethodSource("clients")
    void aClientBesideThePushFlags(ClientVersion version, boolean fast, boolean expected, boolean after)
            throws Exception {
        for (int tick = 1; tick < 19; tick += 3) {
            pushed(version, fast, expected, after, tick, 0.0015);
            pushed(version, fast, expected, after, tick, -0.0015);
        }
    }

    /** Reports {@code beside} the pushed place in tick {@code off}, which has to flag. */
    private static void pushed(
            ClientVersion version, boolean fast, boolean expected, boolean after, int off, double beside)
            throws Exception {
        double x = 1.0 + (double) (0.6F / 2.0F) + GAP;
        try (var f = opening(version, after, Direction.WEST, new Vec3(x, FLOOR_Y, 0.5))) {
            f.player.trigHandler.preferVanillaMath(!expected);
            f.pongThrough(peek(f, (byte) 100));
            float peek = 0.0F;
            boolean late = after && version.isOlderThan(ClientVersion.V_26_3);
            double pending = 0;
            for (int tick = 0; tick < 24; tick++) {
                float opened = Math.min(1.0F, peek + 0.05F);
                double push = physical(version, fast, opened) - physical(version, fast, peek);
                x += late ? pending : push;
                pending = push;
                // Entity#move by the lid's sideways push finds no floor: the ground is the travel's where it follows.
                boolean onGround = !after || late || push <= 0;
                if (tick == off) {
                    PredictionResult moved = f.tick(new Vec3(x + beside, FLOOR_Y, 0.5), onGround);
                    assertFalse(moved.getFlags().isEmpty(), "tick " + tick + " beside " + beside);
                    return;
                }
                PredictionResult result = f.tick(new Vec3(x, FLOOR_Y, 0.5), onGround);
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
                peek = opened;
            }
        }
    }

    /** The lid pushes a horse or a boat the client controls, and MoveVehicle reports it. */
    @ParameterizedTest
    @MethodSource("clients")
    void aLidPushesTheVehicleOfEitherTable(ClientVersion version, boolean fast, boolean expected, boolean after)
            throws Exception {
        for (boolean boat : new boolean[] {false, true}) {
            double x = 1.0 + GAP + (boat ? 1.375F : 1.3964844F) / 2.0;
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                f.place(new Vec3(x, FLOOR_Y, 0.5), Vec3.ZERO);
                f.input(NONE);
                f.player.xRot = f.player.yRot = 0.0F;
                f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
                if (!after) shulker(f, Direction.WEST);
                f.player.compensatedEntities.addEntity(
                        VEHICLE, boat ? EntityTypeIds.OAK_BOAT : EntityTypeIds.HORSE, new Vec3(x, FLOOR_Y, 0.5), 0, 0, 0);
                if (after) shulker(f, Direction.WEST);
                if (f.player.compensatedEntities.getEntity(VEHICLE) instanceof PacketEntityHorse horse)
                    horse.hasSaddle = true;
                f.setPassengers(VEHICLE, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                // Past the vehicle-switch window.
                for (int tick = 0; tick < 6; tick++) vehicle(f, x, true, "still " + tick);
                f.player.trigHandler.preferVanillaMath(!expected);
                f.pongThrough(peek(f, (byte) 100));
                float peek = 0.0F;
                double pending = 0;
                boolean late = after && version.isOlderThan(ClientVersion.V_26_3);
                for (int tick = 0; tick < 24; tick++) {
                    float opened = Math.min(1.0F, peek + 0.05F);
                    double push = physical(version, fast, opened) - physical(version, fast, peek);
                    x += late ? pending : push;
                    pending = push;
                    vehicle(f, x, !after || late || push <= 0, (boat ? "boat " : "horse ") + tick);
                    peek = opened;
                }
            }
        }
    }

    static List<Arguments> pathClients() {
        var rows = new ArrayList<Arguments>();
        for (var version : List.of(
                ClientVersion.V_1_21_4, ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3))
            for (boolean fast : new boolean[] {false, true})
                for (boolean expected : new boolean[] {false, true})
                    for (boolean after : new boolean[] {false, true})
                        for (int type : new int[] {EntityTypeIds.HORSE, EntityTypeIds.OAK_BOAT, EntityTypeIds.PIG})
                            // Through 1.21.4 AbstractBoat#tickLerp drops the path of a boat the client drives.
                            if (type != EntityTypeIds.OAK_BOAT || version != ClientVersion.V_1_21_4)
                                rows.add(Arguments.of(version, fast, expected, after, type));
        return rows;
    }

    /** The vehicle still follows the server's path from before the mount while the lid pushes it across. */
    @ParameterizedTest
    @MethodSource("pathClients")
    void aLidPushesAVehicleOnItsPath(ClientVersion version, boolean fast, boolean expected, boolean after, int type)
            throws Exception {
        boolean pig = type == EntityTypeIds.PIG;
        double x = 1.0 + GAP + (pig ? 0.9F : type == EntityTypeIds.HORSE ? 1.3964844F : 1.375F) / 2.0;
        for (double path : new double[] {0.3, -0.3}) {
            for (int opens = 1; opens < 3; opens++) {
                try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                    f.place(new Vec3(x, FLOOR_Y, 0.5), Vec3.ZERO);
                    f.input(NONE);
                    f.player.xRot = f.player.yRot = 0.0F;
                    f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
                    if (!after) shulker(f, Direction.WEST);
                    f.player.compensatedEntities.addEntity(VEHICLE, type, new Vec3(x, FLOOR_Y, 0.5), 0, 0, 0);
                    if (after) shulker(f, Direction.WEST);
                    var root = f.player.compensatedEntities.getEntity(VEHICLE);
                    if (root instanceof PacketEntityHorse horse) horse.hasSaddle = true;
                    if (root instanceof PacketEntityRideable mount) mount.hasSaddle = true;
                    f.player.getInventory()
                            .inventory
                            .getInventoryStorage()
                            .setItem(
                                    Inventory.HOTBAR_OFFSET,
                                    ItemUtil.modelItems().stack("minecraft:carrot_on_a_stick", 1));
                    f.selectHotbarSlot(0);
                    f.player.trigHandler.preferVanillaMath(!expected);
                    sync(f, new Vec3(x, FLOOR_Y, 0.5 + path));
                    f.pongThrough(f.player.lastTransactionSent.get());
                    root.deltaMovement = new Vec3(0, FALL, 0);
                    f.setPassengers(VEHICLE, List.of(f.player.entityID));
                    f.pongThrough(f.player.lastTransactionSent.get());
                    var ride = new PathRide(f, version, fast, after, pig, x, 0.5 + path);
                    for (int tick = 0; tick < 7; tick++) {
                        if (tick == opens) {
                            f.pongThrough(peek(f, (byte) 100));
                            ride.opening = true;
                        }
                        ride.tick("path " + path + " opens " + opens + " tick " + tick);
                    }
                    PredictionResult behind = f.rideTick(new Vec3(ride.x, FLOOR_Y, ride.z - 0.1), true);
                    assertFalse(behind.getFlags().isEmpty(), "a step behind the path");
                }
            }
        }
    }

    /** A driven vehicle on a server path beside the lid. */
    private static final class PathRide {
        final JavaTickFixture f;
        final ClientVersion version;
        final boolean fast, after, pig, late;
        double x, z = 0.5, targetX, targetZ, steppedX, steppedZ, velocity, pending;
        int steps = 3;
        boolean opening;
        float peek;

        PathRide(JavaTickFixture f, ClientVersion version, boolean fast, boolean after, boolean pig, double x, double to) {
            this.f = f;
            this.version = version;
            this.fast = fast;
            this.after = after;
            this.pig = pig;
            this.late = after && version.isOlderThan(ClientVersion.V_26_3);
            this.x = steppedX = targetX = x;
            steppedZ = z;
            targetZ = to;
        }

        void tick(String name) throws Exception {
            float opened = opening ? Math.min(1.0F, peek + 0.05F) : peek;
            double push = physical(version, fast, opened) - physical(version, fast, peek);
            if (late) x += pending;
            else if (!after) x += push;
            boolean legacy = version.isOlderThan(ClientVersion.V_1_21_5);
            // Through 1.21.4 LivingEntity#isEffectiveAi is false for a mob, whoever steers it.
            if (legacy && steps == 0) velocity *= 0.98;
            if (Math.abs(velocity) < 0.003) velocity = 0;
            if (steps > 0) {
                if (version.isNewerThanOrEquals(ClientVersion.V_1_21_5)) carry();
                x += (targetX - x) / steps;
                z += (targetZ - z) / steps--;
                steppedX = x;
                steppedZ = z;
            }
            if (pig) {
                // The lid's sideways push finds no floor: the travel behind it is one in the air.
                boolean grounded = (after ? pending : push) <= 0;
                float speed = (float) (0.25 * 0.225);
                velocity += grounded ? speed * (0.21600002F / (0.6F * 0.6F * 0.6F)) : speed * 0.1F;
                z += velocity;
                velocity *= grounded ? 0.6F * 0.91F : 0.91F;
            }
            if (after && !late) x += push;
            // From 26.3 the target takes a pushing Entity#move at once.
            Vec3 at = new Vec3(x, FLOOR_Y, z);
            if (steps > 0) at = new Vec3(targetX + (after && !late ? push : 0), FLOOR_Y, targetZ);
            PredictionResult result = f.rideTick(at, !after || late || push <= 0);
            assertTrue(result.getOffset() < 1.0E-5, name + ": " + describe(result));
            pending = push;
            peek = opened;
        }

        private void carry() {
            targetX += x - steppedX;
            targetZ += z - steppedZ;
        }
    }

    private static void sync(JavaTickFixture f, Vec3 to) {
        var packet = new ClientboundEntityPositionSync(
                VEHICLE, new PositionPath.Linear(new Vec3d(to.x, to.y, to.z)), 0, 0, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void vehicle(JavaTickFixture f, double x, boolean onGround, String name) throws Exception {
        PredictionResult result = f.rideTick(new Vec3(x, FLOOR_Y, 0.5), onGround);
        assertFalse(result.isExempt(), name + ": " + describe(result));
        assertTrue(result.getOffset() < 1.0E-5, name + ": " + describe(result));
    }

    private static JavaTickFixture opening(ClientVersion version, boolean after, Direction attached, Vec3 at)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.place(new Vec3(5.5, FLOOR_Y, 5.5), new Vec3(0, FALL, 0));
        f.input(NONE);
        shulker(f, attached);
        if (!after) f.player.compensatedEntities.appendSelfToClientTickOrder();
        for (int tick = 0; tick < 3; tick++) f.tick(new Vec3(5.5, FLOOR_Y, 5.5), true);
        f.player.xRot = f.player.yRot = 0.0F;
        f.place(at, new Vec3(0, FALL, 0));
        PredictionResult standing = f.tick(at, true);
        assertTrue(exact(standing), describe(standing));
        return f;
    }

    private static void shulker(JavaTickFixture f, Direction attached) {
        f.player.compensatedEntities.addEntity(
                SHULKER, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
        f.player.compensatedEntities.getEntity(SHULKER).refreshDimensions(f.player);
        f.pongThrough(metadata(
                f,
                new EntityMetadata.Entry(WatchableIndexUtil.SHULKER_ATTACH_FACE, attached, ByteBuffer.wrap(new byte[] {
                    (byte) WatchableIndexUtil.SHULKER_ATTACH_FACE, 11, (byte) attached.ordinal()
                }))));
    }

    private static float physical(ClientVersion version, boolean fast, float peek) {
        float angle = (0.5F + peek) * (float) Math.PI;
        return 0.5F - (fast ? FAST[(int) (angle * 651.8986F) & 4095] : VanillaMath.sin(version, angle)) * 0.5F;
    }

    /** The shulker's DATA_PEEK_ID; its proof transaction. */
    private static int peek(JavaTickFixture f, byte peek) {
        return metadata(f, EntityMetadata.Entry.byteValue(WatchableIndexUtil.SHULKER_PEEK, peek));
    }

    private static int metadata(JavaTickFixture f, EntityMetadata.Entry entry) {
        var packet = new EntityMetadata(SHULKER, List.of(entry));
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
