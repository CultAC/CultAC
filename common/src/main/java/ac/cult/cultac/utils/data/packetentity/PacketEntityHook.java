package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBoxPool;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * A {@code FishingHook}. While it flies, the client moves it every tick on its own delta movement, and its
 * interpolation handler carries the lerp target along with that move where the moved target is free; a hooked entity
 * stops it, and the tick after sets it on that entity. {@code FishingHook#pullEntity} pulls from wherever the client
 * has the hook.
 */
public class PacketEntityHook extends PacketEntity {
    // FishingHook#tick subtracts the double 0.03 through 26.2; from 26.3 getDefaultGravity returns 0.03F.
    private static final double GRAVITY = 0.03D;
    private static final double GRAVITY_FLOAT = 0.03F;
    private static final double INERTIA = 0.92D;
    // Entity#checkBelowWorld discards an entity this far below the level's minimum y.
    private static final int BELOW_WORLD = 64;

    public int owner;
    public int attached = -1;
    // FishingHook#currentState is FLYING until a hooked entity or water ends it.
    private boolean flying = true;
    // A HOOKED_IN_ENTITY tick has set the hook on the hooked entity.
    private boolean onAttached;
    // The client's flight since the spawn: block contact, fluid, a ground flag and riding leave it unknown.
    private boolean flightKnown;

    public PacketEntityHook(CultPlayer player, int entityId, int type, double x, double y, double z, int owner) {
        super(player, entityId, type, x, y, z);
        this.owner = owner;
        this.flightKnown = modelsFlight(player);
    }

    /** Entity#rideTick zeroes a passenger's delta and positionRider sets it on its seat, which this does not model. */
    @Override
    public void mount(PacketEntity vehicle) {
        super.mount(vehicle);
        flightKnown = false;
    }

    /**
     * The clients whose {@code FishingHook#tick} and 3-step position interpolation this models: the
     * {@code InterpolationHandler} of 1.21.11, 26.1 and 26.2, and the {@code LinearInterpolationHandler} of 26.3 and
     * 26.4.
     */
    public static boolean modelsFlight(CultPlayer player) {
        if (player.isBedrockMovement()) return false;
        ClientVersion version = player.getClientVersion();
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11) && version.isOlderThan(ClientVersion.V_26_4_1);
    }

    /**
     * {@code FishingHook#tick} on the client after the interpolation step: a flying hook with a hooked entity stops
     * and turns HOOKED_IN_ENTITY; otherwise {@code checkCollision} clips its delta movement, it falls by its gravity,
     * moves and keeps 0.92 of the delta. {@code InterpolationHandler#interpolate} through 26.2 and
     * {@code AbstractInterpolationHandler#applyPredictedMovement} from 26.3 add the move to the lerp target when the
     * target's box moved by it is free.
     */
    @Override
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        super.onMovement(player, tickingReliably);
        // A position packet's onGround skips the gravity of FishingHook#tick.
        if (onGround) flightKnown = false;
        if (!flying) {
            if (attached >= 0) onAttached = true;
            return;
        }
        if (attached >= 0) {
            deltaMovement = Vec3.ZERO;
            flying = false;
            return;
        }
        if (!flightKnown) return;
        Vec3 from = clientPhysicalPosition;
        ReachInterpolationData interpolation = newPacketLocation;
        if (!clientPhysicalPositionExact || oldPacketLocation != null) {
            flightKnown = false;
            return;
        }
        if (from.y < player.compensatedWorld.getMinY() - BELOW_WORLD) {
            flightKnown = false;
            return;
        }
        // Fluid the hook's box touches pushes it in Entity#baseTick, and water at its block turns it BOBBING.
        if (touchesFluid(player, box(player, from))) {
            flightKnown = false;
            return;
        }
        // A block on the ray of checkCollision rescales the delta in onHitBlock; one in the move shortens it.
        if (clipsBlock(player, from, deltaMovement)) {
            flightKnown = false;
            return;
        }
        Vec3 delta = deltaMovement.add(0.0D, -gravity(player), 0.0D);
        if (!collide(player, from, delta).equals(delta)) {
            flightKnown = false;
            return;
        }
        Vec3 to = from.add(delta);
        if (interpolation.hasActiveInterpolationTarget()) {
            interpolation.shiftRootVehicleTargetIfCollisionFree(player, this, delta);
            if (interpolation.getExactInterpolationStep() < 0) {
                flightKnown = false;
                return;
            }
            interpolation.setExactMovementLocation(box(player, to));
        } else {
            interpolation.offset(ignored -> delta);
        }
        clientPhysicalPosition = to;
        deltaMovement = delta.scale(INERTIA);
    }

    /**
     * The positions {@code FishingHook#pullEntity} can pull from: this hook's possible positions while the client
     * holds it where its flight and interpolation left it, or null once a HOOKED_IN_ENTITY tick has set it on the
     * hooked entity, or when the flight is unknown.
     */
    public @Nullable SimpleCollisionBox pullPositions(CultPlayer player) {
        if (onAttached || !flightKnown) return null;
        SimpleCollisionBox box = player.compensatedEntities.currentMovementBox(this);
        double half = BoundingBoxSize.getWidth(player, this) / 2.0D;
        double height = BoundingBoxSize.getHeight(player, this);
        double minX = box.minX + half;
        double minZ = box.minZ + half;
        return new SimpleCollisionBox(
                minX,
                box.minY,
                minZ,
                Math.max(minX, box.maxX - half),
                Math.max(box.minY, box.maxY - height),
                Math.max(minZ, box.maxZ - half));
    }

    private static double gravity(CultPlayer player) {
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3) ? GRAVITY_FLOAT : GRAVITY;
    }

    /** Water or lava in a block of {@code box} deflated by 0.001, as Entity#updateFluidHeightAndDoFluidPushing scans. */
    private static boolean touchesFluid(CultPlayer player, SimpleCollisionBox box) {
        int minX = (int) Math.floor(box.minX + 0.001D);
        int minY = (int) Math.floor(box.minY + 0.001D);
        int minZ = (int) Math.floor(box.minZ + 0.001D);
        int maxX = (int) Math.ceil(box.maxX - 0.001D) - 1;
        int maxY = (int) Math.ceil(box.maxY - 0.001D) - 1;
        int maxZ = (int) Math.ceil(box.maxZ - 0.001D) - 1;
        if (!player.compensatedWorld.mayHaveFluid(minX, minY, minZ, maxX, maxY, maxZ)) return false;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (player.compensatedWorld.getFluidLevelAt(x, y, z) > 0.0D) return true;
                }
            }
        }
        return false;
    }

    private SimpleCollisionBox box(CultPlayer player, Vec3 at) {
        return toBoundingBox(player, GetBoundingBox.getPacketEntityBoundingBox(player, at.x, at.y, at.z, this));
    }

    /** {@code ProjectileUtil#getHitResultOnMoveVector}'s block clip: ClipContext.Block.COLLIDER along the delta. */
    private static boolean clipsBlock(CultPlayer player, Vec3 from, Vec3 delta) {
        EntityCollisionContext context = EntityCollisionContext.position(from.y);
        return player.compensatedWorld
                        .geometry()
                        .clipBlocks(
                                from,
                                from.add(delta),
                                (state, pos) -> NativeBlockCollisionHelper.getCollisionShape(
                                        player, state, pos, from.y, null, context))
                != null;
    }

    /** {@code Entity#collide} without a step height: {@code collideBoundingBox} against blocks. */
    private Vec3 collide(CultPlayer player, Vec3 from, Vec3 delta) {
        SimpleCollisionBox box = box(player, from);
        CollisionBoxPool pool = CollisionBoxPool.current();
        int mark = pool.mark();
        try {
            List<SimpleCollisionBox> colliders = new ArrayList<>();
            Collisions.getCollisionBoxes(
                    player,
                    box.copy().expandToCoordinate(delta.x, delta.y, delta.z),
                    colliders,
                    false,
                    from.y,
                    JavaCollisionState.of(player, this, 0.0D),
                    pool,
                    from.x,
                    from.z);
            return Collisions.collideBoundingBoxLegacy(delta, box, colliders, Collisions.getAxisStepOrder(delta));
        } finally {
            pool.release(mark);
        }
    }
}
