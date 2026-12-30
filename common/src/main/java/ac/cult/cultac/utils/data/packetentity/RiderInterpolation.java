package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * The client's InterpolationHandler of an entity that rides a vehicle. The handler moves the rider before its
 * LivingEntity#pushEntities, and Entity#positionRider seats it only after that.
 */
public abstract class RiderInterpolation {
    // Whether ClientLevel ticks the root of the vehicle chain in this client tick.
    private boolean rideTicks = true;

    /** Before the client tick steps any vehicle: whether it ticks the root of the rider's vehicle chain. */
    public final void setRideTicks(boolean rideTicks) {
        this.rideTicks = rideTicks;
    }

    public final boolean rideTicks() {
        return rideTicks;
    }

    /** InterpolationHandler#interpolateTo from a ClientboundMoveEntityPacket; {@code path} is null for a Rot. */
    public abstract void onMove(@Nullable EntityPositionPath path, boolean hasRotation, float yaw, float pitch);

    /**
     * ClientPacketListener#handleEntityPositionSync: Entity#snapTo, which leaves the handler running, over 64 blocks
     * from the rider, else InterpolationHandler#interpolateTo.
     */
    public abstract void onPositionSync(EntityPositionPath path, float yaw, float pitch);

    /** Whether the handler has steps left to move the rider along. */
    public abstract boolean running();

    /** Whether the handler moves the rider to a known place before its push in the next ride tick. */
    public abstract boolean knowsPushPlace();

    /** Whether {@link #pushBox} can lie horizontally within {@code near}. */
    public abstract boolean mayReach(CultPlayer player, PacketEntity rider, SimpleCollisionBox near);

    /** The box the rider pushes from in the next ride tick, or null when {@link #knowsPushPlace} is false. */
    @Nullable
    public abstract SimpleCollisionBox pushBox(CultPlayer player, PacketEntity rider);

    /** The ride tick: InterpolationHandler#interpolate, then Entity#positionRider at {@code seat}, null when unknown. */
    public abstract void tick(CultPlayer player, PacketEntity rider, @Nullable Vec3 seat);

    /**
     * Entity#stopRiding leaves the handler alone: gives {@code rider}, just settled at {@code seat}, the running path,
     * which its next tick goes on from the seat. Call only when {@link #knowsPushPlace} is true.
     */
    public abstract void leave(CultPlayer player, PacketEntity rider, SimpleCollisionBox seat);

    /** A ride tick or packet whose place is not known: nothing about the handler is known after it. */
    public abstract void lose();
}
