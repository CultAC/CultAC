package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.Arrays;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * An ender dragon with its {@code EnderDragonPart}s, which {@code EnderDragon#aiStep} places from its position, its yaw
 * and its {@code DragonFlightHistory} each client tick. A part is unknown while any of those it is placed from is.
 */
public final class PacketEntityEnderDragon extends PacketEntity {
    /** {@code EnderDragon#subEntities}: head, neck, body, the three tail segments and the two wings. */
    public static final int PARTS = 8;

    private static final int HEAD = 0;
    private static final int NECK = 1;
    private static final int BODY = 2;
    private static final int TAIL = 3;
    private static final int WING_1 = 6;
    private static final int WING_2 = 7;
    private static final float[] WIDTHS = {1.0F, 3.0F, 5.0F, 2.0F, 2.0F, 2.0F, 4.0F, 4.0F};
    private static final float[] HEIGHTS = {1.0F, 3.0F, 3.0F, 2.0F, 2.0F, 2.0F, 2.0F, 2.0F};
    private static final float DEGREES_TO_RADIANS = (float) (Math.PI / 180.0);
    // The oldest sample aiStep reads is DragonFlightHistory#get(16).
    private static final int HISTORY = 17;
    private static final double SIZE_EPSILON = 1.0E-7;
    // InterpolationHandler's steps to a target.
    private static final int LERPS = 3;

    private final CultPlayer player;
    // DragonFlightHistory's samples, NaN where unknown.
    private final double[] historyY = new double[HISTORY];
    private final float[] historyYaw = new float[HISTORY];
    private int historyHead = -1;
    // The parts' positions after and before the latest client tick, NaN where unknown.
    private double[] parts = unknownParts();
    private double[] partsBeforeTick = unknownParts();
    // DragonPhaseInstance#isSitting of the client's phase, which is HOVERING until DATA_PHASE names another.
    private boolean sitting = true;
    // The lerps a client may still owe since a tick its dragon did not interpolate in.
    private int owedLerps;
    private boolean singlePosition = true;

    public PacketEntityEnderDragon(CultPlayer player, int entityId, Vec3 position) {
        super(player, entityId, EntityTypeIds.ENDER_DRAGON, position.x, position.y, position.z);
        this.player = player;
    }

    /** EnderDragon#sanitizeScale ignores the scale on Java. Geyser sends Bedrock the scale as it is. */
    @Override
    protected float sanitizeScale(float scale) {
        return player.isBedrockMovement() ? scale : 1.0F;
    }

    private static double[] unknownParts() {
        double[] positions = new double[PARTS * 3];
        Arrays.fill(positions, Double.NaN);
        return positions;
    }

    public void updateMetadata(List<EntityMetadata.Entry> metadata) {
        if (WatchableIndexUtil.value(metadata, WatchableIndexUtil.MOB_FLAGS) instanceof Byte value)
            noAI = (value & 1) != 0;
        // SITTING_FLAMING, SITTING_SCANNING, SITTING_ATTACKING and, by DragonHoverPhase#isSitting, HOVERING.
        if (WatchableIndexUtil.value(metadata, WatchableIndexUtil.ENDER_DRAGON_PHASE) instanceof Integer value)
            sitting = value >= 5 && value <= 7 || value == 10;
    }

    /** The box of the {@code part}th part after its latest client tick, or before it; null while unknown. */
    public @Nullable SimpleCollisionBox part(int part, boolean beforeTick) {
        if (getRiding() != null) return null;
        double[] positions = beforeTick ? partsBeforeTick : parts;
        double x = positions[part * 3], y = positions[part * 3 + 1], z = positions[part * 3 + 2];
        if (Double.isNaN(x) || Double.isNaN(y) || Double.isNaN(z)) return null;
        float half = WIDTHS[part] / 2.0F;
        return new SimpleCollisionBox(x - half, y, z - half, x + half, y + HEIGHTS[part], z + half);
    }

    /**
     * {@code EnderDragon#aiStep}: a dragon without AI leaves its parts where they are, and up to 26.2 does not
     * interpolate either. The parts of a dead one rise with it ({@code tickDeath}) and are unknown. The flight history
     * takes the state before {@code InterpolationHandler#interpolate}, which aiStep runs up to 26.2, and the state after
     * it from 26.3, where {@code Entity#commonTick} runs it.
     */
    @Override
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        boolean interpolatesFirst = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
        boolean dead = isDead || !actionAlive;
        boolean ticks = ticksOnClient(player);
        boolean places = !dead && !noAI && !player.isBedrockMovement() && ticks;
        System.arraycopy(parts, 0, partsBeforeTick, 0, parts.length);
        if (places && !interpolatesFirst) recordFlight();
        int stepsLeft = newPacketLocation.remainingPathTicks();
        super.onMovement(player, tickingReliably);
        if (dead || !ticks || noAI && !interpolatesFirst) owedLerps = LERPS;
        else if (stepsLeft == 0 && owedLerps > 0) owedLerps--;
        singlePosition = hasSinglePosition(player);
        if (places && interpolatesFirst) recordFlight();
        if (places) placeParts(player);
        else if (dead) Arrays.fill(parts, Double.NaN);
    }

    private boolean hasSinglePosition(CultPlayer player) {
        SimpleCollisionBox box = getPossibleMovementCollisionBoxes();
        double width = BoundingBoxSize.getWidth(player, this) + SIZE_EPSILON;
        return oldPacketLocation == null
                && box.maxX - box.minX <= width
                && box.maxZ - box.minZ <= width
                && box.maxY - box.minY <= BoundingBoxSize.getHeight(player, this) + SIZE_EPSILON;
    }

    private boolean knowsTransform() {
        return clientPhysicalPosition != null
                && clientPhysicalPositionExact
                && clientPhysicalYawCurrent
                && singlePosition
                && owedLerps == 0;
    }

    /** {@code DragonFlightHistory#record}, whose first sample fills the history. */
    private void recordFlight() {
        boolean known = knowsTransform();
        double y = known ? clientPhysicalPosition.y : Double.NaN;
        float yaw = known ? CultMath.wrapDegrees(clientPhysicalYaw) : Float.NaN;
        if (historyHead < 0) {
            Arrays.fill(historyY, y);
            Arrays.fill(historyYaw, yaw);
        }
        historyHead = (historyHead + 1) % HISTORY;
        historyY[historyHead] = y;
        historyYaw[historyHead] = yaw;
    }

    private int sample(int delay) {
        return Math.floorMod(historyHead - delay, HISTORY);
    }

    private void placeParts(CultPlayer player) {
        if (!knowsTransform()) {
            Arrays.fill(parts, Double.NaN);
            return;
        }
        ClientVersion version = player.getClientVersion();
        double y0 = historyY[sample(0)], y5 = historyY[sample(5)], y10 = historyY[sample(10)];
        float tilt = (float) (y5 - y10) * 10.0F * DEGREES_TO_RADIANS;
        float tiltCos = Float.isNaN(tilt) ? Float.NaN : VanillaMath.cos(version, tilt);
        float tiltSin = Float.isNaN(tilt) ? Float.NaN : VanillaMath.sin(version, tilt);
        float yaw = CultMath.wrapDegrees(clientPhysicalYaw) * DEGREES_TO_RADIANS;
        float sin = VanillaMath.sin(version, yaw);
        float cos = VanillaMath.cos(version, yaw);
        place(BODY, sin * 0.5F, 0.0, -cos * 0.5F);
        place(WING_1, cos * 4.5F, 2.0, sin * 4.5F);
        place(WING_2, cos * -4.5F, 2.0, sin * -4.5F);
        // EnderDragon#yRotA, which only the server's flight changes, is zero on a client.
        float headOffset = sitting ? -1.0F : (float) (y5 - y0);
        place(HEAD, sin * 6.5F * tiltCos, headOffset + tiltSin * 6.5F, -cos * 6.5F * tiltCos);
        place(NECK, sin * 5.5F * tiltCos, headOffset + tiltSin * 5.5F, -cos * 5.5F * tiltCos);
        for (int segment = 0; segment < 3; segment++) {
            int sample = sample(12 + segment * 2);
            float turn = yaw + CultMath.wrapDegrees(historyYaw[sample] - historyYaw[sample(5)]) * DEGREES_TO_RADIANS;
            boolean known = !Float.isNaN(turn);
            float turnSin = known ? VanillaMath.sin(version, turn) : Float.NaN;
            float turnCos = known ? VanillaMath.cos(version, turn) : Float.NaN;
            float distance = (segment + 1) * 2.0F;
            place(
                    TAIL + segment,
                    -(sin * 1.5F + turnSin * distance) * tiltCos,
                    historyY[sample] - y5 - (distance + 1.5F) * tiltSin + 1.5,
                    (cos * 1.5F + turnCos * distance) * tiltCos);
        }
    }

    /** {@code EnderDragon#tickPart}. */
    private void place(int part, double x, double y, double z) {
        parts[part * 3] = clientPhysicalPosition.x + x;
        parts[part * 3 + 1] = clientPhysicalPosition.y + y;
        parts[part * 3 + 2] = clientPhysicalPosition.z + z;
    }
}
