package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.interaction.BlockHit;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBoxPool;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;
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
    // Entity#move leaves an entity where it is when blocks take more than this off its move and leave less than this.
    private static final double MIN_MOVE_SQR = 1.0E-7D;
    // How far a BOBBING hook's height can be from the one half of FishingHook#tick's random share gives, per
    // water block above the one that turned it BOBBING and per tick.
    private static final double MAX_BOB = 1.55D;
    private static final double MAX_BOB_PER_BLOCK_BELOW = 0.65D;
    private static final int MAX_BLOCKS_BELOW = 5;
    private static final double BOB_PER_TICK = 0.3D;

    public int owner;
    public int attached = -1;
    // FishingHook#currentState is FLYING until a hooked entity or water ends it.
    private boolean flying = true;
    // The ticks since water at its block turned the hook BOBBING, or -1. A BOBBING hook never moves to its entity.
    private int bobbingTicks = -1;
    // The water blocks above the one that turned the hook BOBBING, up to MAX_BLOCKS_BELOW.
    private int blocksBelowSurface;
    // A HOOKED_IN_ENTITY tick has set the hook on the hooked entity.
    private boolean onAttached;
    // Where the local player's own tick left the player before that tick, on which a teleport handled since has no
    // part.
    private @Nullable Vec3 attachedFeet;
    // Entity#tickCount.
    private int ticks;
    // Whether the client's whole flight since the spawn is followed.
    private boolean flightKnown;
    // Entity#stuckSpeedMultiplier.
    private @Nullable Vec3 stuckSpeed;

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
     * and turns HOOKED_IN_ENTITY; otherwise {@code checkCollision} clips its delta movement, it falls by its gravity
     * unless it is on the ground, moves, stops on the ground or against a wall and keeps 0.92 of the delta. Water at
     * its block turns it BOBBING, which a random share draws to the surface.
     * {@code InterpolationHandler#interpolate} through 26.2 and
     * {@code AbstractInterpolationHandler#applyPredictedMovement} from 26.3 add the move to the lerp target when the
     * target's box moved by it is free.
     */
    @Override
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        super.onMovement(player, tickingReliably);
        ticks++;
        if (!flying) {
            if (attached >= 0) onAttached = true;
            if (attached == player.entityID) attachedFeet = new Vec3(player.x, player.y, player.z);
            return;
        }
        if (attached >= 0 && bobbingTicks < 0) {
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
        // Fluid the hook's box touches pushes it in Entity#baseTick.
        Vec3 delta = touchesFluid(player, box(player, from))
                ? WaterCurrent.withNonPlayerCurrents(player, box(player, from), deltaMovement)
                : deltaMovement;
        int blockY = CultMath.floor(from.y);
        double water =
                player.compensatedWorld.getWaterFluidLevelAt(CultMath.floor(from.x), blockY, CultMath.floor(from.z));
        if (bobbingTicks < 0 && water > 0.0D) {
            deltaMovement = delta.multiply(0.3D, 0.2D, 0.3D);
            bobbingTicks = 0;
            blocksBelowSurface = waterBlocksAbove(player, from);
            return;
        }
        if (bobbingTicks >= 0) {
            bobbingTicks++;
            double above = from.y + delta.y - blockY - water;
            if (Math.abs(above) < 0.01D) above += Math.signum(above) * 0.1D;
            delta = new Vec3(delta.x * 0.9D, delta.y - above * 0.1D, delta.z * 0.9D);
        } else {
            // A hook at rest takes no gravity, and a delta of zero keeps it on the ground.
            if (onGround && delta.lengthSqr() == 0.0D) return;
            BlockHit hit = clipBlock(player, from, delta);
            if (hit != null) {
                Vec3 met = new Vec3(
                        hit.location().x(), hit.location().y(), hit.location().z());
                // FishingHook#onHitBlock scales to HitResult#distanceTo, which is the distance squared.
                if (!meetsEntity(player, from, met)) delta = delta.normalize().scale(from.distanceToSqr(met));
            }
        }
        if (water <= 0.0D && !onGround && attached < 0) delta = delta.add(0.0D, -gravity(player), 0.0D);
        boolean stuck = stuckSpeed != null;
        if (stuck) {
            delta = delta.multiply(stuckSpeed.x, stuckSpeed.y, stuckSpeed.z);
            stuckSpeed = null;
        }
        Vec3 collided = collide(player, from, delta);
        boolean againstWall = !CultMath.equal(delta.x, collided.x) || !CultMath.equal(delta.z, collided.z);
        boolean clippedVertically = delta.y != collided.y;
        // Entity#move leaves onGround of an entity without authority alone while its delta has no y.
        if (delta.y != 0.0D) onGround = clippedVertically && delta.y < 0.0D;
        Vec3 moved = collided.lengthSqr() > MIN_MOVE_SQR || delta.lengthSqr() - collided.lengthSqr() < MIN_MOVE_SQR
                ? collided
                : Vec3.ZERO;
        Vec3 to = from.add(moved);
        if (interpolation.hasActiveInterpolationTarget()) {
            interpolation.shiftRootVehicleTargetIfCollisionFree(player, this, moved);
            if (interpolation.getExactInterpolationStep() < 0) {
                flightKnown = false;
                return;
            }
            interpolation.setExactMovementLocation(box(player, to));
        } else {
            interpolation.offset(ignored -> moved);
        }
        clientPhysicalPosition = to;
        stuckSpeed = Collisions.checkNonLivingStuckSpeedAlongMovement(
                player, box(player, from), box(player, to), moved == collided ? delta : null);
        if (stuck || bobbingTicks < 0 && (onGround || againstWall)) {
            deltaMovement = Vec3.ZERO;
            return;
        }
        // Entity#restituteMovementAfterCollisions of 26.2 leaves an entity without authority its delta at a wall.
        if (againstWall && !player.getClientVersion().equals(ClientVersion.V_26_2)) {
            delta = new Vec3(
                    CultMath.equal(delta.x, collided.x) ? delta.x : 0.0D,
                    delta.y,
                    CultMath.equal(delta.z, collided.z) ? delta.z : 0.0D);
        }
        // Projectile#getMoveSimulationType lets the client restitute a hook's vertical collision from 26.3.
        if (clippedVertically && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            delta = new Vec3(delta.x, 0.0D, delta.z);
        }
        float speedFactor =
                BlockProperties.getEntityBlockSpeedFactor(player, new MainSupportingBlockData(null, onGround), to);
        deltaMovement = delta.multiply(speedFactor, 1.0D, speedFactor).scale(INERTIA);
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

    /** How far above or below {@link #pullPositions} the client's random share may have brought a BOBBING hook. */
    public double pullHeightReach() {
        if (bobbingTicks < 0) return 0.0D;
        return Math.min(MAX_BOB + MAX_BOB_PER_BLOCK_BELOW * blocksBelowSurface, BOB_PER_TICK * bobbingTicks);
    }

    private static int waterBlocksAbove(CultPlayer player, Vec3 at) {
        int x = CultMath.floor(at.x);
        int y = CultMath.floor(at.y);
        int z = CultMath.floor(at.z);
        int blocks = 0;
        while (blocks < MAX_BLOCKS_BELOW && player.compensatedWorld.getWaterFluidLevelAt(x, y + blocks + 1, z) > 0.0D)
            blocks++;
        return blocks;
    }

    /** The feet of the local player whose {@code Entity#getY(0.8)} the last tick set this hook on. */
    public @Nullable Vec3 attachedFeet() {
        return onAttached ? attachedFeet : null;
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
    private static @Nullable BlockHit clipBlock(CultPlayer player, Vec3 from, Vec3 delta) {
        if (delta.lengthSqr() == 0.0D) return null;
        EntityCollisionContext context = EntityCollisionContext.position(from.y);
        return player.compensatedWorld
                .geometry()
                .clipBlocks(
                        from,
                        from.add(delta),
                        (state, pos) -> NativeBlockCollisionHelper.getCollisionShape(
                                player, state, pos, from.y, null, context));
    }

    /**
     * {@code ProjectileUtil#getHitResult} prefers an entity in front of the block, which leaves the delta alone. A ray
     * that starts inside an entity meets it nowhere.
     */
    private boolean meetsEntity(CultPlayer player, Vec3 from, Vec3 to) {
        double margin = Math.max(0.0F, Math.min(0.3F, (ticks - 2) / 20.0F));
        for (PacketEntity entity : player.compensatedEntities.entityMap.values()) {
            if (!canHit(player, entity)) continue;
            SimpleCollisionBox reach = entity == player.compensatedEntities.playerEntity
                    ? player.boundingBox
                    : player.compensatedEntities.currentMovementBox(entity);
            if (reach.copy().expand(margin).clip(from, to).isPresent()) return true;
        }
        return false;
    }

    /** {@code FishingHook#canHitEntity}: {@code Entity#canBeHitByProjectile}, or an item. */
    private static boolean canHit(CultPlayer player, PacketEntity entity) {
        if (!entity.actionAlive) return false;
        if (entity == player.compensatedEntities.playerEntity) return player.gamemode != GameMode.SPECTATOR;
        if (entity instanceof PacketEntityArmorStand stand) return !stand.actionMarker();
        if (entity instanceof PacketEntityPlayer remote) {
            return remote.profile == null || !remote.actionSpectator(player.compensatedEntities.clientPlayerModes);
        }
        return entity.type == EntityTypeIds.ITEM
                || entity.type != EntityTypeIds.INTERACTION && EntityTypeUtil.isPickable(entity.type);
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
