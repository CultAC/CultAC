package ac.cult.cultac.events.packets;

import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderCenter;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderLerpSize;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderSize;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.nmsutil.Collisions;

public class PacketWorldBorder extends CultProcessor implements CheckListener, ClientTickEndListener {
    /** Minecraft#runTick runs at most this many client ticks a frame. */
    private static final long FRAME_TICKS = 10L;
    /**
     * The most ticks DeltaTracker.Timer gives per millisecond of Util#getMillis: one per
     * Minecraft#getTickTargetMillis, at least 50 ms, and under 2^-23 more from the rounding of its float sums.
     */
    private static final double TICKS_PER_MILLI = 1.0D / 50.0D + 0x1p-23;

    double centerX;
    double centerZ;
    // WorldBorder's initial client state before an initialize-border packet.
    double oldDiameter = 59_999_968;
    double newDiameter = 59_999_968;
    double absoluteMaxSize = 29_999_984;
    long startTime = 1;
    long endTime = 1;
    long lerpDurationTicks;
    long lerpElapsedTicks;
    boolean tickBasedLerp;
    int clockDependentReads;
    // Until the ping after the last border packet is answered, the client holds either the border before it or after.
    private int settledTransaction;
    private double pendingMinDiameter;
    private double pendingMaxDiameter;
    private boolean pendingPlacement;
    /** Whether the client holds one of the two pending diameters, neither from a lerp, and no size between them. */
    private boolean pendingTwoSizes;
    // World ticks the client's border has run, and the sizes of a tick lerp the client may have started later.
    private long worldTicks;
    private int extentChanges;
    private double unprovenFromDiameter;
    private double unprovenToDiameter;
    private long unprovenLerpTicks;
    private long unprovenStartWorldTick;
    // Client ticks between the pings around the last tick lerp.
    private long unprovenLag;
    private long unprovenUntilWorldTick;
    private double clientMinDiameter;
    private double clientMaxDiameter;
    // The transaction the client answers only after handling the clock lerp, and the client ticks ended since.
    private int clockLerpProof;
    private long clockLerpTicks;
    /** The gather a prediction simulates where the border the client holds leaves it open. */
    private boolean uncertainGather;
    /** Whether a collision read {@link #uncertainGather} since {@link #watchUncertainGather}. */
    private boolean uncertainGatherRead;

    public PacketWorldBorder(CultPlayer playerData) {
        super(playerData);
    }

    public double getCenterX() {
        return centerX;
    }

    public double getCenterZ() {
        return centerZ;
    }

    public double getCurrentDiameter() {
        if (tickBasedLerp) {
            if (lerpDurationTicks <= 0L) {
                return newDiameter;
            }
            // MovingBorderExtent#getCollisionShape uses getMin/Max(0.0F): the previous world-tick size, until
            // the extent becomes static. Minecraft#tick moves entities before ClientLevel#tick updates the border.
            long collisionTicks = player.isBedrockMovement() ? lerpElapsedTicks : Math.max(0L, lerpElapsedTicks - 1L);
            double progress = Math.min(1.0D, (double) collisionTicks / (double) lerpDurationTicks);
            return CultMath.lerp(progress, oldDiameter, newDiameter);
        }
        double d0 = (double) (System.currentTimeMillis() - this.startTime) / ((double) this.endTime - this.startTime);
        double diameter = d0 < 1.0D ? CultMath.lerp(d0, oldDiameter, newDiameter) : newDiameter;
        if (diameter != newDiameter) clockDependentReads++;
        return diameter;
    }

    /**
     * Counts clock reads of {@link #getCurrentDiameter} that return anything but {@code newDiameter}; a cache of a
     * diameter-dependent result stores it only when this count is the same before and after computing it.
     */
    public int clockDependentReads() {
        return clockDependentReads;
    }

    /** True when {@link #getCurrentDiameter} ignores the clock, unless it steps back before {@code startTime}. */
    public boolean hasClockIndependentDiameter() {
        return tickBasedLerp || oldDiameter == newDiameter && newDiameter != 0.0D;
    }

    /**
     * True when {@link #getCurrentDiameter} gives the same value at this instant as at any other instant this returns
     * true, whatever the clock reads; a cache of a diameter-dependent result checks it both when storing and reusing.
     */
    public boolean hasClockIndependentDiameterNow() {
        if (tickBasedLerp) return true;
        if (oldDiameter != newDiameter || newDiameter == 0.0D || !Double.isFinite(newDiameter)) return false;
        // A zero lerp span gives newDiameter only while the clock is not behind startTime.
        return (double) this.endTime - this.startTime != 0.0D || System.currentTimeMillis() >= this.startTime;
    }

    /** 26.3 WorldBorder.isWithinBounds calls getMin/Max(0.0F), using the previous world-tick size. */
    public double getBlockInteractionDiameter() {
        if (!tickBasedLerp) return getCurrentDiameter();
        if (lerpDurationTicks <= 0L) return newDiameter;
        double progress = Math.min(1.0D, (double) Math.max(0L, lerpElapsedTicks - 1L) / (double) lerpDurationTicks);
        return CultMath.lerp(progress, oldDiameter, newDiameter);
    }

    /** Whether the client may still run a MovingBorderExtent on its clock, as clients before 1.21.11 do. */
    public boolean holdsClockLerp() {
        return !tickBasedLerp && oldDiameter != newDiameter;
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        if (player.isBedrockMovement()) return;
        if (holdsClockLerp() && !event.isSynthetic() && player.lastTransactionReceived.get() >= clockLerpProof) {
            clockLerpTicks++;
            if (clockLerpEnded()) oldDiameter = newDiameter;
        }
        // ClientLevel#tick advances the border only while world ticks run.
        if (player.packetStateData.serverTicksFrozen && player.packetStateData.serverFrozenTickStepsRemaining == 0)
            return;
        worldTicks++;
        if (tickBasedLerp && lerpElapsedTicks < lerpDurationTicks) {
            lerpElapsedTicks++;
            if (lerpElapsedTicks >= lerpDurationTicks) {
                oldDiameter = newDiameter;
                tickBasedLerp = false;
            }
        }
    }

    /**
     * Whether the client's MovingBorderExtent has reached its target by the client's next tick. The client sets
     * lerpBegin in one frame, before it answers {@link #clockLerpProof}. Apart from the ticks of that frame and the
     * next, the ticks ended since, with the next one, follow Util#getMillis time after lerpBegin and less than one
     * tick of residual that DeltaTracker.Timer carries in. {@link #getCurrentDiameter} must have reached it as well.
     */
    private boolean clockLerpEnded() {
        return clockLerpTicks - 2L * FRAME_TICKS >= (endTime - startTime) * TICKS_PER_MILLI
                && System.currentTimeMillis() >= endTime;
    }

    @CultPacketHandler
    public void onInitializeBorder(
            PacketSendEvent<ClientboundInitializeBorder> event, CultPlayer player, ClientboundInitializeBorder packet) {
        player.sendTransaction();
        change(() -> {
            setCenter(packet.centerX(), packet.centerZ());
            setLerp(packet.oldSize(), packet.newSize(), packet.lerpTime());
            setAbsoluteMaxSize(packet.absoluteMaxSize());
        });
    }

    @CultPacketHandler
    public void onSetBorderCenter(
            PacketSendEvent<ClientboundSetBorderCenter> event, CultPlayer player, ClientboundSetBorderCenter packet) {
        player.sendTransaction();
        change(() -> setCenter(packet.centerX(), packet.centerZ()));
    }

    @CultPacketHandler
    public void onSetBorderSize(
            PacketSendEvent<ClientboundSetBorderSize> event, CultPlayer player, ClientboundSetBorderSize packet) {
        player.sendTransaction();
        change(() -> setSize(packet.size()));
    }

    @CultPacketHandler
    public void onSetBorderLerpSize(
            PacketSendEvent<ClientboundSetBorderLerpSize> event,
            CultPlayer player,
            ClientboundSetBorderLerpSize packet) {
        player.sendTransaction();
        change(() -> setLerp(packet.oldSize(), packet.newSize(), packet.lerpTime()));
    }

    /**
     * Applies a border packet once the ping before it is answered. The client applies the packet before it answers the
     * next ping, so until then it holds the border before {@code apply} or the one after it.
     */
    private void change(Runnable apply) {
        int settled = player.lastTransactionSent.get() + 1;
        player.latencyUtils.addRealTimeTaskNow(() -> {
            boolean oneSize = player.lastTransactionReceived.get() >= settledTransaction
                    && !tickBasedLerp
                    && worldTicks >= unprovenUntilWorldTick;
            boolean placed = placeClientBorder(true);
            double minDiameter = clientMinDiameter;
            double maxDiameter = clientMaxDiameter;
            if (tickBasedLerp) {
                // A client that has not handled the packet keeps updating the lerp it runs.
                minDiameter = Math.min(minDiameter, Math.min(oldDiameter, newDiameter));
                maxDiameter = Math.max(maxDiameter, Math.max(oldDiameter, newDiameter));
            }
            double x = centerX;
            double z = centerZ;
            double max = absoluteMaxSize;
            int extent = extentChanges;
            apply.run();
            placeClientBorder(false);
            pendingMinDiameter = Math.min(minDiameter, clientMinDiameter);
            pendingMaxDiameter = Math.max(maxDiameter, clientMaxDiameter);
            pendingPlacement = !placed || x != centerX || z != centerZ || max != absoluteMaxSize;
            pendingTwoSizes = oneSize && !tickBasedLerp;
            settledTransaction = settled;
            if (extent != extentChanges && !tickBasedLerp) {
                clockLerpProof = settled;
                clockLerpTicks = 0L;
            }
            if (extent != extentChanges && tickBasedLerp) {
                int lerp = extentChanges;
                long start = worldTicks;
                long end = start + lerpDurationTicks;
                // A lerp the client applied on the tick the engine started it advances on the same ticks.
                player.latencyUtils.addRealTimeTask(settled, () -> {
                    if (lerp != extentChanges) return;
                    long lag = worldTicks - start;
                    unprovenLag = lag;
                    unprovenUntilWorldTick = lag == 0L ? 0L : end + lag;
                });
            }
        });
    }

    /**
     * Sets the smallest and largest diameter the client's border can have on this tick, the pending packets included
     * when {@code pending}; false when the client's center or absolute size is not known.
     */
    private boolean placeClientBorder(boolean pending) {
        boolean unsettled = pending && player.lastTransactionReceived.get() < settledTransaction;
        double min;
        double max;
        if (tickBasedLerp) {
            // MovingBorderExtent#getMinX(0.0F) reads the size before the last update, one of these two update counts.
            min = lerpDiameter(lerpElapsedTicks);
            max = lerpDiameter(Math.max(0L, lerpElapsedTicks - 1L));
        } else {
            min = oldDiameter;
            max = newDiameter;
        }
        if (worldTicks < unprovenUntilWorldTick) {
            // MovingBorderExtent#getMinX(0.0F) at each update count the client's receipt tick allows.
            long elapsed = worldTicks - unprovenStartWorldTick;
            long lag = unprovenLag < 0L ? elapsed : unprovenLag;
            double latest = unprovenDiameter(elapsed);
            double earliest = unprovenDiameter(Math.max(0L, elapsed - lag - 1L));
            min = Math.min(min, Math.min(latest, earliest));
            max = Math.max(max, Math.max(latest, earliest));
        }
        clientMinDiameter = Math.min(min, max);
        clientMaxDiameter = Math.max(min, max);
        if (unsettled) {
            clientMinDiameter = Math.min(clientMinDiameter, pendingMinDiameter);
            clientMaxDiameter = Math.max(clientMaxDiameter, pendingMaxDiameter);
        }
        return !unsettled || !pendingPlacement;
    }

    /** MovingBorderExtent#calculateSize of the last tick lerp after {@code updates} updates. */
    private double unprovenDiameter(long updates) {
        if (unprovenLerpTicks <= 0L) return unprovenToDiameter;
        double progress = (double) updates / (double) unprovenLerpTicks;
        return progress < 1.0D ? CultMath.lerp(progress, unprovenFromDiameter, unprovenToDiameter) : unprovenToDiameter;
    }

    /** MovingBorderExtent#calculateSize after {@code updates} updates. */
    private double lerpDiameter(long updates) {
        if (lerpDurationTicks <= 0L) return newDiameter;
        double progress = (double) updates / (double) lerpDurationTicks;
        return progress < 1.0D ? CultMath.lerp(progress, oldDiameter, newDiameter) : newDiameter;
    }

    /**
     * WorldBorder#isInsideCloseToBorder for an entity at {@code x}, {@code z} whose bounding box, expanded towards its
     * movement, gives a bbMax between {@code bbMaxLow} and {@code bbMaxHigh}, for every border the client can hold.
     * While the client lerps the border on its clock, the answer follows {@link Collisions#addWorldBorder} for the query
     * from the player's last position: UNKNOWN where it adds the border's planes, FALSE elsewhere.
     */
    public DesyncStatus isInsideCloseToBorder(double x, double z, double bbMaxLow, double bbMaxHigh) {
        if (!placeClientBorder(true)) return DesyncStatus.UNKNOWN;
        if (holdsClockLerp()) {
            return Collisions.gathersBorderWithinSixteen(this, getCurrentDiameter(), player.lastX, player.lastZ)
                    ? DesyncStatus.UNKNOWN
                    : DesyncStatus.FALSE;
        }
        // The distance to the border and the bounds both grow with the diameter.
        double maxDistance = distanceToBorder(x, z, clientMaxDiameter);
        if (maxDistance < bbMaxLow * 2.0D && isWithinBounds(x, z, clientMinDiameter, bbMaxLow)) {
            return DesyncStatus.TRUE;
        }
        double minDistance = clientMinDiameter == clientMaxDiameter
                ? maxDistance
                : distanceToBorder(x, z, clientMinDiameter);
        if (minDistance >= bbMaxHigh * 2.0D || !isWithinBounds(x, z, clientMaxDiameter, bbMaxHigh)) {
            return DesyncStatus.FALSE;
        }
        return DesyncStatus.UNKNOWN;
    }

    /**
     * Whether every movement space between {@code least} and {@code most} of an entity whose box is {@code box} leaves
     * the border's floored and ceiled box while the entity's box lies inside it, a subset of the moves
     * WorldBorder#isInsideCloseToBorder gathers the border for.
     * Of the sizes the client's border may have, one that every movement leaves is the size the client held when the
     * entity ends its move at {@code moved}, still inside it: no other size stops it there.
     * For a client before 1.21.11, or one that lerps the border on its clock, TRUE: vanilla's gather stands.
     */
    public DesyncStatus leavesRoundedBox(
            SimpleCollisionBox box, SimpleCollisionBox least, SimpleCollisionBox most, SimpleCollisionBox moved) {
        if (holdsClockLerp() || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11))
            return DesyncStatus.TRUE;
        // Every size the client can hold lies between these two.
        if (!placeClientBorder(true)) return DesyncStatus.UNKNOWN;
        DesyncStatus smallest = leavesRoundedBox(box, least, most, clientMinDiameter);
        if (clientMinDiameter == clientMaxDiameter) return smallest;
        DesyncStatus largest = leavesRoundedBox(box, least, most, clientMaxDiameter);
        if (smallest == DesyncStatus.TRUE && largest == DesyncStatus.TRUE) return DesyncStatus.TRUE;
        boolean stopped = smallest == DesyncStatus.TRUE && isWithinFlooredBorder(moved, clientMinDiameter)
                || largest == DesyncStatus.TRUE && isWithinFlooredBorder(moved, clientMaxDiameter);
        return stopped ? DesyncStatus.TRUE : DesyncStatus.UNKNOWN;
    }

    private DesyncStatus leavesRoundedBox(
            SimpleCollisionBox box, SimpleCollisionBox least, SimpleCollisionBox most, double diameter) {
        if (!isWithinFlooredBorder(box, diameter) || isWithinFlooredBorder(most, diameter)) {
            return DesyncStatus.FALSE;
        }
        return isWithinFlooredBorder(least, diameter) ? DesyncStatus.UNKNOWN : DesyncStatus.TRUE;
    }

    /** Whether {@code box} lies inside the floored and ceiled box of a border of {@code diameter}. */
    private boolean isWithinFlooredBorder(SimpleCollisionBox box, double diameter) {
        double minX = Math.floor(borderMin(centerX, diameter));
        double minZ = Math.floor(borderMin(centerZ, diameter));
        double maxX = Math.ceil(borderMax(centerX, diameter));
        double maxZ = Math.ceil(borderMax(centerZ, diameter));
        return box.minX >= minX
                && box.minX <= maxX
                && box.minZ >= minZ
                && box.minZ <= maxZ
                && box.maxX >= minX
                && box.maxX <= maxX
                && box.maxZ >= minZ
                && box.maxZ <= maxZ;
    }

    /**
     * Whether Entity#collectCollidersIgnoringWorldBorder and CollisionGetter#borderCollision add the border's shape
     * for an entity at {@code x}, {@code z} querying a box whose larger horizontal size is {@code size}. Where the
     * border the client holds leaves WorldBorder#isInsideCloseToBorder open, the gather the prediction simulates.
     */
    public boolean gathers(double x, double z, double size) {
        double bbMax = Math.max(size, 1.0D);
        DesyncStatus close = isInsideCloseToBorder(x, z, bbMax, bbMax);
        if (close != DesyncStatus.UNKNOWN) return close == DesyncStatus.TRUE;
        uncertainGatherRead = true;
        return uncertainGather;
    }

    /** The gather {@link #gathers} gives where the client's border leaves it open. */
    public boolean getUncertainGather() {
        return uncertainGather;
    }

    public void setUncertainGather(boolean gather) {
        uncertainGather = gather;
    }

    /** Starts watching for a collision whose gather the client's border leaves open. */
    public void watchUncertainGather() {
        uncertainGatherRead = false;
    }

    /** Whether {@link #gathers} gave the simulated gather since {@link #watchUncertainGather}. */
    public boolean readUncertainGather() {
        return uncertainGatherRead;
    }

    /**
     * CollisionGetter#noBorderCollision failing for {@code box} queried by an entity at {@code x}, {@code z}: where
     * WorldBorder#isInsideCloseToBorder admits the entity, up to bbMax past the edge, the border's shape fills
     * everything outside its floored and ceiled box. True only where every border the client can hold collides.
     */
    public boolean collides(double x, double z, SimpleCollisionBox box) {
        double bbMax = reach(box);
        // The widest border the client can hold has the smallest outside shape.
        return isInsideCloseToBorder(x, z, bbMax, bbMax) == DesyncStatus.TRUE && isOutside(box, clientMaxDiameter);
    }

    /**
     * {@link #collides} for some border the client can hold. A narrower border fills more of {@code box} and admits
     * fewer entities, so the narrowest that still admits this one decides. False where the client's center is unknown.
     */
    public boolean mayCollide(double x, double z, SimpleCollisionBox box) {
        double bbMax = reach(box);
        if (isInsideCloseToBorder(x, z, bbMax, bbMax) == DesyncStatus.FALSE || !placeClientBorder(true)) return false;
        if (player.lastTransactionReceived.get() < settledTransaction && pendingTwoSizes) {
            return collides(x, z, box, bbMax, clientMinDiameter) || collides(x, z, box, bbMax, clientMaxDiameter);
        }
        double outside = Math.max(Math.abs(x - centerX), Math.abs(z - centerZ)) - bbMax;
        double diameter = Math.max(clientMinDiameter, outside * 2.0D);
        return diameter <= clientMaxDiameter
                && distanceToBorder(x, z, diameter) < bbMax * 2.0D
                && isOutside(box, diameter);
    }

    private boolean collides(double x, double z, SimpleCollisionBox box, double bbMax, double diameter) {
        return distanceToBorder(x, z, diameter) < bbMax * 2.0D
                && isWithinBounds(x, z, diameter, bbMax)
                && isOutside(box, diameter);
    }

    /** WorldBorder#isInsideCloseToBorder's bbMax for a query of {@code box}. */
    private static double reach(SimpleCollisionBox box) {
        return Math.max(Math.max(box.maxX - box.minX, box.maxZ - box.minZ), 1.0D);
    }

    /** Whether {@code box} reaches the shape outside a border of {@code diameter}. */
    private boolean isOutside(SimpleCollisionBox box, double diameter) {
        return box.minX < Math.floor(borderMin(centerX, diameter))
                || box.maxX > Math.ceil(borderMax(centerX, diameter))
                || box.minZ < Math.floor(borderMin(centerZ, diameter))
                || box.maxZ > Math.ceil(borderMax(centerZ, diameter));
    }

    /** WorldBorder#getDistanceToBorder against a border of {@code diameter}. */
    private double distanceToBorder(double x, double z, double diameter) {
        double fromWest = x - borderMin(centerX, diameter);
        double fromEast = borderMax(centerX, diameter) - x;
        double fromNorth = z - borderMin(centerZ, diameter);
        double fromSouth = borderMax(centerZ, diameter) - z;
        return Math.min(Math.min(Math.min(fromWest, fromEast), fromNorth), fromSouth);
    }

    /** WorldBorder#isWithinBounds(x, z, margin) against a border of {@code diameter}. */
    private boolean isWithinBounds(double x, double z, double diameter, double margin) {
        return x >= borderMin(centerX, diameter) - margin
                && x < borderMax(centerX, diameter) + margin
                && z >= borderMin(centerZ, diameter) - margin
                && z < borderMax(centerZ, diameter) + margin;
    }

    private double borderMin(double center, double diameter) {
        return CultMath.clamp(center - diameter / 2.0D, -absoluteMaxSize, absoluteMaxSize);
    }

    private double borderMax(double center, double diameter) {
        return CultMath.clamp(center + diameter / 2.0D, -absoluteMaxSize, absoluteMaxSize);
    }

    private void setCenter(double x, double z) {
        centerX = x;
        centerZ = z;
    }

    private void setSize(double size) {
        oldDiameter = size;
        newDiameter = size;
        tickBasedLerp = false;
        lerpDurationTicks = 0L;
        lerpElapsedTicks = 0L;
        extentChanges++;
        unprovenUntilWorldTick = 0L;
        uncertainGather = false;
    }

    private void setLerp(double oldDiameter, double newDiameter, long length) {
        long clientLength = clientLerpDuration(
                ClientVersion.fromProtocolVersion(player.getObservedProtocol().protocol()),
                player.getClientVersion(),
                length);
        // A MovingBorderExtent of no length has its target size from the start.
        this.oldDiameter = (player.isBedrockMovement() ? length : clientLength) > 0L ? oldDiameter : newDiameter;
        this.newDiameter = newDiameter;
        this.tickBasedLerp = usesTickBasedLerp(player.getClientVersion(), oldDiameter, newDiameter, clientLength);
        if (this.tickBasedLerp) {
            this.lerpDurationTicks = clientLength;
            this.lerpElapsedTicks = 0L;
        } else {
            this.startTime = System.currentTimeMillis();
            this.endTime = this.startTime
                    + (player.isBedrockMovement() ? Math.max(0L, length) * 50L : Math.max(0L, clientLength));
        }
        extentChanges++;
        unprovenFromDiameter = this.oldDiameter;
        unprovenToDiameter = newDiameter;
        unprovenLerpTicks = lerpDurationTicks;
        unprovenStartWorldTick = worldTicks;
        unprovenLag = -1L;
        unprovenUntilWorldTick = this.tickBasedLerp ? Long.MAX_VALUE : 0L;
        uncertainGather = false;
    }

    static long clientLerpDuration(ClientVersion observedVersion, ClientVersion clientVersion, long length) {
        // The pure packet record retains the observed duration units. Via may
        // still convert them on the path from this boundary to the actual client.
        boolean serverTicks = observedVersion.isNewerThanOrEquals(ClientVersion.V_1_21_11);
        boolean clientTicks = clientVersion.isNewerThanOrEquals(ClientVersion.V_1_21_11);
        if (serverTicks == clientTicks) return length;
        return serverTicks ? length * 50L : length / 50L;
    }

    static boolean usesTickBasedLerp(ClientVersion version, double oldDiameter, double newDiameter, long length) {
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11) && length > 0L && oldDiameter != newDiameter;
    }

    private void setAbsoluteMaxSize(double absoluteMaxSize) {
        this.absoluteMaxSize = absoluteMaxSize;
    }

    public double getAbsoluteMaxSize() {
        return absoluteMaxSize;
    }

    /** The diameter the border lerps towards, or holds when it does not move. */
    public double getTargetDiameter() {
        return newDiameter;
    }

    /** Client ticks the tick-based lerp has left, or -1 when the lerp runs on the clock. */
    public long getRemainingLerpTicks() {
        return tickBasedLerp ? Math.max(0L, lerpDurationTicks - lerpElapsedTicks) : -1L;
    }

    /** Milliseconds the clock-based lerp has left, or 0 when it has ended or runs on ticks. */
    public long getRemainingLerpMillis() {
        return tickBasedLerp ? 0L : Math.max(0L, endTime - System.currentTimeMillis());
    }
}
