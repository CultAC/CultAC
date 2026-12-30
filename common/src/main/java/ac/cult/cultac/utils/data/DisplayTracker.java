package ac.cult.cultac.utils.data;

import ac.cult.blocksim.data.Box;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.jetbrains.annotations.Nullable;

/**
 * What the server has sent of a display. Until it is {@link #isFollowed() followed}, no PacketEntity stands for it and
 * this is all that is known of it.
 */
@Getter
@Setter
public final class DisplayTracker extends TrackerData {
    /** Whether a sent packet made the client's copy matter, whose proof puts it into CompensatedEntities#entityMap. */
    private boolean followed;

    /** Its place in ClientLevel#tickEntities; 0 until the client has handled the spawn. */
    private long clientTickOrder;

    /** The last teleport_duration sent. */
    private int teleportDuration;

    /** The delta movement the last packet that sets one left. */
    private Vec3 deltaMovement = Vec3.ZERO;

    /** Whether the client may hold it off the sent position by the margin PacketEntity#markPositionInexact stands for. */
    private boolean inexact;

    /** Whether the sent position is where the client has it: a rider leaves its vehicle at a seat nothing followed. */
    private boolean placeKnown = true;

    /** The answer by which the client has handled the set_passengers that made the place unknown. */
    private int seatedAt;

    // The bounds of the places before each unanswered move, the later ones from the move answered at earlierUntil on.
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private final double[] earlier = new double[6];

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private final double[] later = new double[6];

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private int earlierUntil = Integer.MIN_VALUE;

    private int movedAt = Integer.MIN_VALUE;

    public DisplayTracker(
            double x, double y, double z, float xRot, float yRot, int entityType, int lastTransactionHung) {
        super(x, y, z, xRot, yRot, entityType, lastTransactionHung);
    }

    public Vec3 position() {
        return new Vec3(getX(), getY(), getZ());
    }

    /** Entity data sent while nothing follows the display: only teleport_duration bears on where the client shows it. */
    public void onData(List<EntityMetadata.Entry> entries) {
        if (WatchableIndexUtil.value(entries, WatchableIndexUtil.DISPLAY_POS_ROT_INTERPOLATION_DURATION)
                instanceof Integer duration) teleportDuration = duration;
    }

    /** Whether {@code box} holds the point the client shows it at; null while it may show it in and out of the box. */
    @Nullable
    public Boolean isIn(Box box, int received) {
        double[] places = new double[6];
        point(places);
        if (received < movedAt) {
            join(places, later);
            if (received < earlierUntil) join(places, earlier);
        }
        if (!(places[0] < box.maxX()
                && places[3] > box.minX()
                && places[1] < box.maxY()
                && places[4] > box.minY()
                && places[2] < box.maxZ()
                && places[5] > box.minZ())) return false;
        boolean inside = places[0] > box.minX()
                && places[3] < box.maxX()
                && places[1] > box.minY()
                && places[4] < box.maxY()
                && places[2] > box.minZ()
                && places[5] < box.maxZ();
        return inside ? true : null;
    }

    /** Before a position is sent, which the client has handled once it answers {@code handledAt}. */
    public void beforeMove(int received, int handledAt) {
        if (received >= movedAt) {
            earlierUntil = Integer.MIN_VALUE;
            point(later);
        } else if (received >= earlierUntil) {
            System.arraycopy(later, 0, earlier, 0, later.length);
            join(earlier);
            earlierUntil = movedAt;
            point(later);
        } else {
            join(later);
        }
        movedAt = handledAt;
    }

    private void point(double[] places) {
        places[0] = places[3] = getX();
        places[1] = places[4] = getY();
        places[2] = places[5] = getZ();
    }

    private void join(double[] places) {
        double[] here = new double[6];
        point(here);
        join(places, here);
    }

    private static void join(double[] places, double[] more) {
        for (int i = 0; i < 3; i++) {
            places[i] = Math.min(places[i], more[i]);
            places[i + 3] = Math.max(places[i + 3], more[i + 3]);
        }
    }
}
