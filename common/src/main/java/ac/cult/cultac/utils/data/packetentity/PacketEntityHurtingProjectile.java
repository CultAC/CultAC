package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.interaction.BlockHit;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * An {@code AbstractHurtingProjectile} (fireballs, wind charges), which the client moves along its delta movement every
 * tick between server positions.
 */
public final class PacketEntityHurtingProjectile extends PacketEntity {
    private static final int WIND_CHARGE_NO_DEFLECT_TICKS = 5;

    private double accelerationPower;
    private final float inertia;
    private final float liquidInertia;
    // Entity#isInWater: wasTouchingWater, which baseTick refreshes after each move.
    private boolean inWater;
    // Projectile#recreateFromPacket sets the owner only to an entity the client has when the spawn arrives.
    private final boolean ownerResolved;
    private final int ownerId;
    // Projectile#leftOwner, which checkLeftOwner sets after a move once no box of the owner's tree is near.
    private boolean leftOwner;
    // Set once the owner's riding tree held an entity leftOwner is not modelled for: any passenger before 1.21.11, any
    // but displays from it.
    private boolean leftOwnerUnknown;
    // Entity#tickCount, which commonTick raises before each tick.
    private int tickCount;
    // A local attack this client tick, which deflects before the projectile's tick in ClientLevel#tickEntities.
    private boolean aimDeflectPending;
    // A wind charge that no server motion or power and at most its first server position has reached.
    private boolean fresh;
    private int serverPositions;
    // The possible movement boxes before the latest client tick of a fresh wind charge.
    private @Nullable SimpleCollisionBox previousTickBox;
    // The state the spawn or the latest client tick left; any other value since then came from the server.
    private ReachInterpolationData tickedLocation;
    private @Nullable Vec3 tickedDelta;
    private Vec3 tickedPhysicalPosition;

    public PacketEntityHurtingProjectile(CultPlayer player, int id, int type, Vec3 position, int ownerId) {
        super(player, id, type, position.x, position.y, position.z);
        boolean windCharge = isWindCharge(type);
        // AbstractWindCharge's constructors, getInertia and getLiquidInertia; AbstractHurtingProjectile's otherwise.
        accelerationPower = windCharge ? 0.0D : 0.1D;
        inertia = windCharge ? 1.0F : 0.95F;
        liquidInertia = windCharge ? inertia : 0.8F;
        this.ownerId = ownerId;
        ownerResolved = player.compensatedEntities.getEntity(ownerId) != null;
        fresh = type == EntityTypeIds.WIND_CHARGE && picksBeforeTicking(player.getClientVersion());
        tickedLocation = newPacketLocation;
        tickedPhysicalPosition = clientPhysicalPosition;
    }

    /**
     * {@code Minecraft#tick} runs {@code handleKeybinds} before {@code ClientLevel#tickEntities}, and
     * {@code AbstractHurtingProjectile#tick} applies inertia, then moves one delta: the 1.21.11, 26.1, 26.2, 26.3 and 26.4 clients.
     */
    private static boolean picksBeforeTicking(ClientVersion version) {
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    /** {@code Entity#recreateFromPacket}: the spawn's delta movement, which no server motion has replaced yet. */
    public void recreatedFromPacket() {
        tickedDelta = deltaMovement;
    }

    /** {@code ClientPacketListener#handleProjectilePowerPacket}. */
    public void setAccelerationPower(double accelerationPower) {
        this.accelerationPower = accelerationPower;
        fresh = false;
        previousTickBox = null;
    }

    /**
     * The possible movement boxes of a fresh wind charge one client tick behind its latest tick, while nothing from the
     * server has reached it since that tick; null otherwise. {@code ServerEntity#sendChanges} sends a tracked entity's
     * first position on the tracker's first tick, and the next one {@code updateInterval} (10) ticks later.
     */
    public @Nullable SimpleCollisionBox previousTickBox() {
        return previousTickBox != null && fresh && oldPacketLocation == null && !movedByServer() && !pushedByServer()
                ? previousTickBox.copy()
                : null;
    }

    private boolean movedByServer() {
        return newPacketLocation != tickedLocation || clientPhysicalPosition != tickedPhysicalPosition;
    }

    private boolean pushedByServer() {
        return tickedDelta != null && !deltaMovement.equals(tickedDelta);
    }

    public static boolean isHurtingProjectile(int type) {
        return isWindCharge(type)
                || type == EntityTypeIds.FIREBALL
                || type == EntityTypeIds.SMALL_FIREBALL
                || type == EntityTypeIds.DRAGON_FIREBALL;
    }

    /**
     * {@code MultiPlayerGameMode#attack} outside spectator runs {@code Player#attack}, whose {@code deflectProjectile}
     * applies {@code ProjectileDeflection.AIM_DEFLECT} to a {@code redirectable_projectile} on 1.21.2 to 1.21.11
     * clients as well ({@code Projectile#deflect} gates only the owner change on the server side); from 26.1 the
     * client skips the deflection. On 1.21.11, {@code WindCharge#deflect} refuses while its {@code noDeflectTicks}
     * (5, one fewer after each {@code WindCharge#tick}) is above zero.
     */
    public void onLocalAttack(CultPlayer player) {
        if (player.gamemode == GameMode.SPECTATOR) return;
        if (!isWindCharge(type) && type != EntityTypeIds.FIREBALL) return;
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)
                || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1)) return;
        if (type == EntityTypeIds.WIND_CHARGE
                && tickCount < WIND_CHARGE_NO_DEFLECT_TICKS
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) return;
        aimDeflectPending = true;
    }

    private static boolean isWindCharge(int type) {
        return type == EntityTypeIds.WIND_CHARGE || type == EntityTypeIds.BREEZE_WIND_CHARGE;
    }

    @Override
    public boolean movesItself() {
        return true;
    }

    /**
     * {@code AbstractHurtingProjectile#tick} on 1.21.2+ clients: {@code applyInertia}, then {@code setPos} to the first
     * hit of {@code ProjectileUtil#getHitResultOnMoveVector} or one delta movement on, then
     * {@code Projectile#checkLeftOwner}. Each possible location moves from its own position. Of the entities the move
     * can hit, the local player and the parts of ender dragons are modelled.
     */
    @Override
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        if (pushedByServer() || movedByServer() && ++serverPositions > 1) fresh = false;
        previousTickBox = null;
        super.onMovement(player, tickingReliably);
        tickCount++;
        if (aimDeflectPending) {
            aimDeflectPending = false;
            fresh = false;
            // Entity#getLookAngle of the attacker, whose rotation the tick's move carries.
            Vector3dm look = ReachUtils.getLook(player, player.xRot, player.yRot);
            deltaMovement = new Vec3(look.getX(), look.getY(), look.getZ());
        }
        // Bedrock clients see Geyser's per-tick absolute moves, which the Geyser bridge already applies.
        if (getRiding() != null || player.isBedrockMovement()) {
            fresh = false;
            return;
        }
        // 1.21.1 tests the hit on the old delta, moves, then applies inertia; this models the 1.21.2+ order only.
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)) {
            fresh = false;
            return;
        }
        if (fresh && oldPacketLocation == null) previousTickBox = getPossibleMovementCollisionBoxes();
        Vec3 movement = deltaMovement;
        deltaMovement =
                movement.add(movement.normalize().scale(accelerationPower)).scale(inWater ? liquidInertia : inertia);
        SimpleCollisionBox self = selfBoxAtTick(player);
        SimpleCollisionBox target = self != null && canHitSelf(player) ? self : null;
        if (deltaMovement.lengthSqr() != 0.0D) {
            newPacketLocation.offset(from -> step(player, from, target));
            if (oldPacketLocation != null) oldPacketLocation.offset(from -> step(player, from, target));
            if (clientPhysicalPosition != null)
                clientPhysicalPosition = clientPhysicalPosition.add(step(player, clientPhysicalPosition, target));
        }
        inWater = clientPhysicalPosition != null && touchesWater(player, clientPhysicalPosition);
        if (ownerId == player.entityID && !leftOwner && clientPhysicalPosition != null) checkLeftOwner(player, self);
        tickedLocation = newPacketLocation;
        tickedDelta = deltaMovement;
        tickedPhysicalPosition = clientPhysicalPosition;
    }

    /** The local player's box when this projectile ticks: the box after the player's move if it ticks first. */
    private @Nullable SimpleCollisionBox selfBoxAtTick(CultPlayer player) {
        CompensatedEntities entities = player.compensatedEntities;
        return getClientTickOrder() > entities.clientTickOrder(entities.getSelf()) ? player.boundingBox : null;
    }

    /**
     * {@code AbstractHurtingProjectile#canHitEntity} for the local player: alive, not a spectator, and either no owner,
     * an owner outside the player's riding tree, or a left owner.
     */
    private boolean canHitSelf(CultPlayer player) {
        PacketEntitySelf self = player.compensatedEntities.getSelf();
        if (self.isDead || player.gamemode == GameMode.SPECTATOR) return false;
        if (!ownerResolved) return true;
        if (ownerId == player.entityID) return leftOwner;
        PacketEntity owner = player.compensatedEntities.getEntity(ownerId);
        return owner == null || !player.compensatedEntities.sharesRootVehicleWithSelf(owner, player.compensatedEntities.rootOfSelf());
    }

    /**
     * {@code Projectile#isOutsideOwnerCollisionRange} for an owner riding nothing and carrying nothing, or from 1.21.11
     * carrying only displays.
     */
    private void checkLeftOwner(CultPlayer player, @Nullable SimpleCollisionBox self) {
        PacketEntitySelf owner = player.compensatedEntities.getSelf();
        if (leftOwnerUnknown
                || self == null
                || owner.getRiding() != null
                || (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                        ? carriesNonDisplay(owner)
                        : !owner.passengers.isEmpty())) {
            leftOwnerUnknown = true;
            return;
        }
        if (player.gamemode == GameMode.SPECTATOR) {
            leftOwner = true;
            return;
        }
        leftOwner = !intersects(
                expandTowards(box(player, clientPhysicalPosition), deltaMovement)
                        .inflate(1, 1, 1),
                self);
    }

    /**
     * Whether {@code Entity#getSelfAndPassengers} below {@code vehicle} holds an entity other than a {@code Display}.
     * {@code Projectile#isOutsideOwnerCollisionRange} tests the {@code EntitySelector.CAN_BE_PICKED} members before 26.4,
     * which a display never is. A 26.4 client tests every member, and a riding display's box is the point on top of its
     * vehicle's box, so it meets no box that the vehicle's own misses.
     */
    private static boolean carriesNonDisplay(PacketEntity vehicle) {
        for (PacketEntity passenger : vehicle.passengers) {
            if (!passenger.isDisplay() || carriesNonDisplay(passenger)) return true;
        }
        return false;
    }

    private SimpleCollisionBox box(CultPlayer player, Vec3 position) {
        return toBoundingBox(
                player, GetBoundingBox.getPacketEntityBoundingBox(player, position.x, position.y, position.z, this));
    }

    /** {@code AABB#expandTowards}. */
    private static SimpleCollisionBox expandTowards(SimpleCollisionBox box, Vec3 delta) {
        return new SimpleCollisionBox(
                delta.x < 0 ? box.minX + delta.x : box.minX,
                delta.y < 0 ? box.minY + delta.y : box.minY,
                delta.z < 0 ? box.minZ + delta.z : box.minZ,
                delta.x > 0 ? box.maxX + delta.x : box.maxX,
                delta.y > 0 ? box.maxY + delta.y : box.maxY,
                delta.z > 0 ? box.maxZ + delta.z : box.maxZ);
    }

    /** {@code AABB#intersects}. */
    private static boolean intersects(SimpleCollisionBox a, SimpleCollisionBox b) {
        return a.minX < b.maxX
                && a.maxX > b.minX
                && a.minY < b.maxY
                && a.maxY > b.minY
                && a.minZ < b.maxZ
                && a.maxZ > b.minZ;
    }

    /** {@code EntityFluidInteraction#update}: water whose top reaches the bottom of the box deflated by 0.001. */
    private boolean touchesWater(CultPlayer player, Vec3 position) {
        SimpleCollisionBox box = toBoundingBox(
                        player,
                        GetBoundingBox.getPacketEntityBoundingBox(player, position.x, position.y, position.z, this))
                .expand(-0.001D);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = (int) Math.floor(box.minX); x < Math.ceil(box.maxX); x++) {
            for (int y = (int) Math.floor(box.minY); y < Math.ceil(box.maxY); y++) {
                for (int z = (int) Math.floor(box.minZ); z < Math.ceil(box.maxZ); z++) {
                    pos.set(x, y, z);
                    ClientFluidQueries.Sample fluid =
                            ClientFluidQueries.sample(player, player.compensatedWorld.getBlockStateIdAt(pos), pos);
                    if (fluid.water() && y + fluid.height() >= box.minY) return true;
                }
            }
        }
        return false;
    }

    /**
     * {@code ProjectileUtil#getHitResult}: the block clip ends the move, then {@code getEntityHitResult} ends it where it
     * first enters {@code target} or a dragon's part grown by {@code computeMargin}, of those that meet the box swept
     * along the delta and grown by 1.
     */
    private Vec3 step(CultPlayer player, Vec3 from, @Nullable SimpleCollisionBox target) {
        // ClipContext.Block.COLLIDER with CollisionContext.of(this projectile).
        EntityCollisionContext context = EntityCollisionContext.position(from.y);
        BlockHit hit = player.compensatedWorld
                .geometry()
                .clipBlocks(
                        from,
                        from.add(deltaMovement),
                        (state, pos) -> NativeBlockCollisionHelper.getCollisionShape(
                                player, state, pos, from.y, null, context));
        Vec3 to = hit == null
                ? from.add(deltaMovement)
                : new Vec3(
                        hit.location().x(), hit.location().y(), hit.location().z());
        List<PacketEntityEnderDragon> dragons =
                stopsAtDragonParts(player.getClientVersion()) ? player.compensatedEntities.enderDragons() : List.of();
        if (target != null || !dragons.isEmpty()) {
            SimpleCollisionBox search =
                    expandTowards(box(player, from), deltaMovement).inflate(1, 1, 1);
            Vec3 nearest = target == null ? null : clipTarget(target, search, from, to);
            for (PacketEntityEnderDragon dragon : dragons) {
                boolean beforeTick = ticksBefore(player, dragon);
                for (int part = 0; part < PacketEntityEnderDragon.PARTS; part++) {
                    SimpleCollisionBox box = dragon.part(part, beforeTick);
                    Vec3 entityHit = box == null ? null : clipTarget(box, search, from, to);
                    if (entityHit != null
                            && (nearest == null || from.distanceToSqr(entityHit) < from.distanceToSqr(nearest)))
                        nearest = entityHit;
                }
            }
            if (nearest != null) return nearest.subtract(from);
        }
        return hit == null ? deltaMovement : to.subtract(from);
    }

    private @Nullable Vec3 clipTarget(SimpleCollisionBox target, SimpleCollisionBox search, Vec3 from, Vec3 to) {
        if (!intersects(target, search)) return null;
        float margin = Math.max(0.0F, Math.min(0.3F, (tickCount - 2) / 20.0F));
        return target.inflate(margin, margin, margin).clip(from, to).orElse(null);
    }

    /**
     * {@code Level#getEntities} adds every {@code ClientLevel#dragonParts} entry that meets the box, and
     * {@code Projectile#canHitEntity} admits it whoever the owner is, since a part rides nothing: the 1.21.11, 26.2
     * and 26.3 clients.
     */
    private static boolean stopsAtDragonParts(ClientVersion version) {
        return version == ClientVersion.V_1_21_11 || version == ClientVersion.V_26_2 || version == ClientVersion.V_26_3;
    }

    /**
     * Whether {@code dragon}'s latest tick here comes after this projectile's in {@code ClientLevel#tickEntities}. From
     * 26.3 the entities tick here in that order, which leaves such a dragon its tick yet to come.
     */
    private boolean ticksBefore(CultPlayer player, PacketEntityEnderDragon dragon) {
        return player.getClientVersion().isOlderThan(ClientVersion.V_26_3)
                && getClientTickOrder() < player.compensatedEntities.clientTickOrder(dragon);
    }
}
