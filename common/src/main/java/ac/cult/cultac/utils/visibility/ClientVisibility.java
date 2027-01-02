package ac.cult.cultac.utils.visibility;

import ac.cult.blocksim.data.ItemComponents;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHurtingProjectile;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jetbrains.annotations.Nullable;

/** Selection geometry shared by block use, digging, entity attacks and entity interactions. */
public final class ClientVisibility {
    private static final double CLIP_EPSILON = 1.0E-7;
    // ServerboundUseItemOnPacket writes the hit relative to its block as floats.
    private static final double CURSOR_ROUNDING = CLIP_EPSILON + Math.ulp(1.0F);
    private final CultPlayer player;

    private record Selection(String heldItem, ItemComponents.AttackRange attackRange) {}

    private final List<Selection> selections = new ArrayList<>();
    private Selection activeSelection;

    public void beginSelection() {
        player.compensatedWorld.beginSelectionSnapshot();
        if (selections.isEmpty()) {
            var held = player.getInventory().getClientSelectedHeldItem();
            selections.add(new Selection(
                    held == null || held.isEmpty() ? "minecraft:air" : held.itemKey(), currentAttackRange()));
        }
    }

    public void onSlotChange(int slot) {
        beginSelection();
        if (slot < 0 || slot > 8) return;
        var held = player.getInventory().inventory.getInventoryStorage().getItem(36 + slot);
        var attack = player.isClientUsingItem()
                ? selections.getFirst().attackRange()
                : held == null || held.isEmpty() ? null : ItemComponents.attackRange(held.components());
        var candidate = new Selection(held == null || held.isEmpty() ? "minecraft:air" : held.itemKey(), attack);
        // Keyboard hotbar selection happens after pick; MouseHandler.onScroll can
        // change it before pick. The selected-slot packet does not identify which.
        if (!selections.contains(candidate)) selections.add(candidate);
    }

    /**
     * An item AttackRange LocalPlayer#raycastHitResult may have picked with, for one camera: ProjectileUtil#getHitEntitiesAlong's
     * ray runs from {@code rayStart} looks to {@code rayEnd} looks plus the positive part of one of the camera's possible
     * known {@code movements} (x, y and z in turn) along the look. {@code rayScale} bounds every pick's ray length.
     */
    public record ItemPick(float hitboxMargin, double rayStart, double rayEnd, double rayScale, double[] movements) {}

    /** The item picks Minecraft#pick may have made before this tick's attack. */
    public List<ItemPick> attackItemPicks() {
        beginSelection();
        List<ItemPick> picks = new ArrayList<>();
        double[] selfMovements = null;
        for (Selection selection : selections) {
            var attack = selection.attackRange();
            if (attack == null) continue;
            double rayScale = nativeItemRayScale(attack);
            for (PacketEntity camera : player.cameraEntity.getPossibilities()) {
                if (camera == player.compensatedEntities.getSelf()) {
                    if (selfMovements == null) selfMovements = knownMovements();
                    boolean creative = player.gamemode == GameMode.CREATIVE;
                    float min = creative ? attack.minCreativeReach() : attack.minReach();
                    float max = creative ? attack.maxCreativeReach() : attack.maxReach();
                    picks.add(new ItemPick(attack.hitboxMargin(), min, max, rayScale, selfMovements));
                    continue;
                }
                Vec3 movement = camera.deltaMovement;
                double[] movements = {movement.x, movement.y, movement.z};
                if (camera.type == EntityTypeIds.PLAYER) {
                    // AttackRange#effectiveMinRange/#effectiveMaxRange read the camera player's own game mode.
                    picks.add(new ItemPick(
                            attack.hitboxMargin(), attack.minReach(), attack.maxReach(), rayScale, movements));
                    picks.add(new ItemPick(
                            attack.hitboxMargin(),
                            attack.minCreativeReach(),
                            attack.maxCreativeReach(),
                            rayScale,
                            movements));
                } else {
                    picks.add(new ItemPick(
                            attack.hitboxMargin(),
                            attack.minReach() * attack.mobFactor(),
                            attack.maxReach() * attack.mobFactor(),
                            rayScale,
                            movements));
                }
            }
        }
        return picks;
    }

    // Entity#getKnownMovement at the pick, x, y and z in turn: what the last tick left, then in wire order each motion
    // handled since (Entity#lerpMotion replaces it) and explosion (Entity#push adds to it), or not yet when unanswered.
    private double[] knownMovements() {
        int tickEnd = player.packetStateData.lastClientTickEndTransaction;
        var knockback = player.checkManager.getKnockbackHandler();
        var explosion = player.checkManager.getExplosionHandler();
        TransactionVel motion = knockback.secondBread;
        TransactionVel push = explosion.secondBread;
        List<Vec3> left = new ArrayList<>();
        // Tick ends are ordered by receipt ping; a motion and an explosion proven by one shared ping are ordered by
        // their outbound sequence.
        boolean motionSinceTickEnd = motion != null && motion.getTransaction() > tickEnd;
        if (motionSinceTickEnd) {
            left.add(motion.getVel());
        } else {
            left.addAll(player.checkManager.getSimulationProcessor().getLastDerivedNextTickVelocities());
            if (left.isEmpty()) left.add(Vec3.ZERO);
            // Handled before the last tick end, by a tick no prediction committed.
            if (motion != null) left.add(motion.getVel());
            if (push != null && push.getTransaction() <= tickEnd) {
                for (int i = 0, size = left.size(); i < size; i++)
                    left.add(left.get(i).add(push.getVel()));
            }
        }
        // An explosion's velocity sums the explosions since the tick end or the last motion.
        boolean pushSinceReplacement = push != null
                && (motionSinceTickEnd
                        ? push.getOutboundSequence() > motion.getOutboundSequence()
                        : push.getTransaction() > tickEnd);
        Vec3 pushed = pushSinceReplacement ? push.getVel() : Vec3.ZERO;
        TransactionVel pendingMotion = knockback.firstBread;
        TransactionVel pendingPush = explosion.firstBread;
        int count = left.size() * (pendingPush == null ? 1 : 2) + (pendingMotion == null ? 0 : 1);
        double[] movements = new double[3 * count];
        int index = 0;
        for (Vec3 velocity : left) {
            index = putMovement(movements, index, velocity.add(pushed));
            if (pendingPush != null) index = putMovement(movements, index, velocity.add(pendingPush.getVel()));
        }
        if (pendingMotion != null) {
            Vec3 velocity = pendingMotion.getVel();
            if (pendingPush != null && pendingPush.getOutboundSequence() > pendingMotion.getOutboundSequence())
                velocity = velocity.add(pendingPush.getVel());
            putMovement(movements, index, velocity);
        }
        return movements;
    }

    private static int putMovement(double[] movements, int index, Vec3 velocity) {
        return putMovement(movements, index, velocity.x, velocity.y, velocity.z);
    }

    private static int putMovement(double[] movements, int index, double x, double y, double z) {
        movements[index] = x;
        movements[index + 1] = y;
        movements[index + 2] = z;
        return index + 3;
    }

    private boolean hiddenForEverySelection(Supplier<Boolean> query) {
        if (selections.isEmpty()) return query.get();
        Selection previous = activeSelection;
        try {
            for (Selection selection : selections) {
                activeSelection = selection;
                if (!player.compensatedWorld.withSelectionHeldItemKey(selection.heldItem(), query)) return false;
            }
            return true;
        } finally {
            activeSelection = previous;
        }
    }

    public void endSelection() {
        selections.clear();
        activeSelection = null;
        player.compensatedWorld.endSelectionSnapshot();
    }

    public ClientVisibility(CultPlayer player) {
        this.player = player;
    }

    public enum BlockVisibility {
        OUT_OF_RANGE,
        VISIBLE,
        OCCLUDED
    }

    /** Current-world diagnostic query with its own radius, without a claimed face or selection snapshot. */
    public BlockVisibility blockVisibility(BlockPos position, double range) {
        List<SimpleCollisionBox> targets = selectionBoxes(position);
        boolean inRange = false;
        for (Vec3 eye : eyes(0, targets, position, range)) {
            if (targets.isEmpty()) {
                inRange |= withinRange(eye, new SimpleCollisionBox(position), range);
            }
            for (SimpleCollisionBox target : targets) {
                SimpleCollisionBox envelope = target.copy();
                if (!withinRange(eye, envelope, range)) continue;
                inRange = true;
                if (OcclusionGeometry.hasVisiblePoint(
                        eye, envelope, null, blockers(eye, envelope, position, range), null, range))
                    return BlockVisibility.VISIBLE;
            }
        }
        return inRange ? BlockVisibility.OCCLUDED : BlockVisibility.OUT_OF_RANGE;
    }

    boolean placeHidden(ServerboundUseItemOn packet, double positionError) {
        return hiddenForEverySelection(() -> blockFaceHiddenForSelection(
                        packet.blockPosition(), packet.blockFace(), packet.cursor(), positionError)
                && !picksBorder(packet));
    }

    private boolean picksBorder(ServerboundUseItemOn packet) {
        if (!packet.worldBorderHit() || packet.insideBlock() || !player.cameraEntity.isSelf() || player.inVehicle())
            return false;
        var attack = selectionAttackRange();
        if (attack == null) return false;
        double reach = player.gamemode == GameMode.CREATIVE ? attack.maxCreativeReach() : attack.maxReach();
        return new BorderPick(player, packet, reach, knownMovements()).matches();
    }

    public boolean blockFaceHidden(BlockPos position, Direction face, double positionError) {
        return hiddenForEverySelection(() -> blockFaceHiddenForSelection(position, face, null, positionError));
    }

    /**
     * Whether an eye sees the strip AABB#clip accepts past an edge of the hidden {@code face}: only a look right at that
     * edge selects the face. An eye height the player is not known to have does not count.
     */
    boolean edgeVisible(BlockPos position, Direction face, double positionError) {
        return !hiddenForEverySelection(() -> {
            List<SimpleCollisionBox> targets = selectionBoxes(position);
            double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
            for (Vec3 eye : eyes(
                    positionError, targets, position, range, player.cameraEntity.getPossibilities(), true)) {
                for (SimpleCollisionBox target : targets) {
                    if (!withinRange(eye, target, range) || !frontFacing(face, eye, target, CLIP_EPSILON)) continue;
                    List<SimpleCollisionBox> blockers = blockers(eye, target.copy(), position, range);
                    for (SimpleCollisionBox rim : rims(faceEnvelope(target, face)))
                        if (OcclusionGeometry.hasVisiblePoint(eye, rim, null, blockers, null, range)) return false;
                }
            }
            return true;
        });
    }

    private static List<SimpleCollisionBox> interactionBoxes(CultPlayer player, int state, BlockPos position) {
        List<SimpleCollisionBox> interactions = new ArrayList<>();
        for (var box :
                player.compensatedWorld.geometry().interaction(state, position).boxes()) {
            interactions.add(new SimpleCollisionBox(
                    box.minX() + position.x(),
                    box.minY() + position.y(),
                    box.minZ() + position.z(),
                    box.maxX() + position.x(),
                    box.maxY() + position.y(),
                    box.maxZ() + position.z()));
        }
        return interactions;
    }

    /** BlockGetter#clipWithInteractionOverride can take the face of an inside hit before the outline. */
    public static boolean insideInteractionHit(
            CultPlayer player, BlockBreak dig, List<SimpleCollisionBox> outline, Vec3 eye, double sample) {
        var interactions = interactionBoxes(player, dig.block, dig.position);
        var cone = insideSampleCone(eye, dig.face, interactions, outline, sample, Math.nextUp(sample) + CLIP_EPSILON);
        if (cone == null) return false;
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        for (var box : outline) {
            if (OcclusionGeometry.hasVisiblePoint(eye, box, null, List.of(), cone, range)) return true;
        }
        return false;
    }

    /** {@code cursor} is where a use-on hit the block, or null for a dig, which does not say. */
    private boolean blockFaceHiddenForSelection(
            BlockPos position, Direction face, @Nullable Vec3d cursor, double positionError) {
        List<SimpleCollisionBox> targets = selectionBoxes(position);
        int state = player.compensatedWorld.getBlockStateIdAt(position);
        List<SimpleCollisionBox> interactions = interactionBoxes(player, state, position);
        double error = CLIP_EPSILON;
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        double sample = .001 * nativePickRange();
        double clearance = Math.nextUp(sample) + error;
        for (Vec3 eye : eyes(positionError, targets, position, range)) {
            List<SimpleCollisionBox> overrides = new ArrayList<>();
            for (SimpleCollisionBox interaction : interactions) {
                if (frontFacing(face, eye, interaction, error)) overrides.add(faceEnvelope(interaction, face));
            }
            List<SimpleCollisionBox> insideSampleCone =
                    insideSampleCone(eye, face, interactions, targets, sample, clearance);
            for (SimpleCollisionBox target : targets) {
                SimpleCollisionBox envelope = target.copy();
                if (!withinRange(eye, envelope, range)) continue;
                if (insideSampleCone != null
                        && OcclusionGeometry.hasVisiblePoint(eye, envelope, null, List.of(), insideSampleCone, range))
                    return false;
                List<SimpleCollisionBox> blockers = blockers(eye, envelope, position, range);
                if (NativeInsideSelection.possible(
                                eye,
                                target,
                                face,
                                error,
                                Math.nextDown(.001 * Math.sqrt(CLIP_EPSILON)),
                                Math.nextUp(sample),
                                range)
                        && !OcclusionGeometry.fullyOccluded(eye, envelope, blockers)) return false;
                if (contains(target, eye, 0)) continue;
                for (SimpleCollisionBox other : targets)
                    if (other != target) {
                        SimpleCollisionBox interior = other.copy();
                        if (!interior.isEmpty() && !contains(interior, eye, 0)) blockers.add(interior);
                    }
                if (frontFacing(face, eye, target, error)) {
                    SimpleCollisionBox front = faceEnvelope(target, face);
                    if (OcclusionGeometry.hasVisiblePoint(eye, front, null, blockers, null, range)) return false;
                    if (cursor != null)
                        for (SimpleCollisionBox rim : clickedRims(front, position, cursor))
                            if (OcclusionGeometry.hasVisiblePoint(eye, rim, null, blockers, null, range)) return false;
                }
                // BlockGetter.clipWithInteractionOverride retains the outline hit
                // location but can report the earlier interaction shape's face.
                if (!overrides.isEmpty()
                        && OcclusionGeometry.hasVisiblePoint(eye, envelope, null, blockers, overrides, range))
                    return false;
            }
        }
        return true;
    }

    /**
     * The strips AABB#clip accepts past the edges of {@code front} that the click lies on, two at a corner and none for
     * a click inside the face: a ray within 1.0E-7 of the edge meets the face without entering the block that covers it.
     */
    private static List<SimpleCollisionBox> clickedRims(SimpleCollisionBox front, BlockPos position, Vec3d cursor) {
        Vec3 hit = new Vec3(position.x() + cursor.x(), position.y() + cursor.y(), position.z() + cursor.z());
        List<SimpleCollisionBox> rims = rims(front);
        rims.removeIf(rim -> !rim.copy().expand(CURSOR_ROUNDING).contains(hit));
        return rims;
    }

    /** The strips of 1.0E-7 along the four edges of {@code front}, a box without depth. */
    static List<SimpleCollisionBox> rims(SimpleCollisionBox front) {
        List<SimpleCollisionBox> rims = new ArrayList<>(4);
        for (int axis = 0; axis < 3; axis++) {
            double min = axis == 0 ? front.minX : axis == 1 ? front.minY : front.minZ;
            double max = axis == 0 ? front.maxX : axis == 1 ? front.maxY : front.maxZ;
            if (min == max) continue;
            rims.add(strip(front, axis, min - CLIP_EPSILON, min));
            rims.add(strip(front, axis, max, max + CLIP_EPSILON));
        }
        return rims;
    }

    private static SimpleCollisionBox strip(SimpleCollisionBox front, int axis, double from, double to) {
        SimpleCollisionBox strip = front.copy();
        switch (axis) {
            case 0 -> {
                strip.minX = from;
                strip.maxX = to;
            }
            case 1 -> {
                strip.minY = from;
                strip.maxY = to;
            }
            default -> {
                strip.minZ = from;
                strip.maxZ = to;
            }
        }
        return strip;
    }

    /**
     * The directions whose VoxelShape#clip first sample lies inside the interaction shape while every outline entry
     * lies beyond it, so BlockGetter#clipWithInteractionOverride reports {@code face} for any outline hit: the
     * Direction#getApproximateNearest cone of {@code face}'s opposite.
     */
    private static List<SimpleCollisionBox> insideSampleCone(
            Vec3 eye,
            Direction face,
            List<SimpleCollisionBox> interactions,
            List<SimpleCollisionBox> targets,
            double sample,
            double clearance) {
        boolean inside = false;
        for (SimpleCollisionBox interaction : interactions)
            if (contains(interaction, eye, -clearance)) {
                inside = true;
                break;
            }
        if (!inside) return null;
        for (SimpleCollisionBox target : targets) if (withinRange(eye, target, clearance)) return null;
        return List.of(viewCone(eye, face.getOpposite(), Math.nextDown(sample / Math.sqrt(3))));
    }

    private static SimpleCollisionBox viewCone(Vec3 eye, Direction toward, double depth) {
        double x = eye.x + depth * toward.getStepX(),
                y = eye.y + depth * toward.getStepY(),
                z = eye.z + depth * toward.getStepZ();
        double extentX = depth - depth * Math.abs(toward.getStepX()),
                extentY = depth - depth * Math.abs(toward.getStepY()),
                extentZ = depth - depth * Math.abs(toward.getStepZ());
        return new SimpleCollisionBox(x - extentX, y - extentY, z - extentZ, x + extentX, y + extentY, z + extentZ);
    }

    static SimpleCollisionBox faceEnvelope(SimpleCollisionBox target, Direction face) {
        SimpleCollisionBox envelope = target.copy();
        double coordinate = switch (face) {
            case WEST -> target.minX;
            case EAST -> target.maxX;
            case DOWN -> target.minY;
            case UP -> target.maxY;
            case NORTH -> target.minZ;
            case SOUTH -> target.maxZ;
        };
        switch (face) {
            case WEST, EAST -> {
                envelope.minX = coordinate;
                envelope.maxX = coordinate;
            }
            case DOWN, UP -> {
                envelope.minY = coordinate;
                envelope.maxY = coordinate;
            }
            case NORTH, SOUTH -> {
                envelope.minZ = coordinate;
                envelope.maxZ = coordinate;
            }
        }
        return envelope;
    }

    /**
     * How LocalPlayer#pick may see an entity: some eye selects it, some eye within a pick range sees only blocks before
     * it, or every eye is beyond every pick range, where filterHitResult alone drops the hit.
     */
    public enum Sight {
        VISIBLE,
        BLOCKED,
        OUT_OF_RANGE
    }

    public boolean entityHidden(PacketEntity entity, double positionError) {
        return entitySight(entity, positionError) != Sight.VISIBLE;
    }

    /**
     * The entity's sight under every selection this tick: any selection that selects it makes it visible. Attacks and
     * uses take the target of the one LocalPlayer#raycastHitResult, so a fresh wind charge may be where it stood one
     * client tick earlier here as well.
     */
    public Sight entitySight(PacketEntity entity, double positionError) {
        Sight sight = entitySight(entity, pickedBox(entity), positionError);
        SimpleCollisionBox previous = sight == Sight.VISIBLE ? null : previousTickBox(entity);
        return previous != null && entitySight(entity, previous, positionError) == Sight.VISIBLE
                ? Sight.VISIBLE
                : sight;
    }

    private Sight entitySight(PacketEntity entity, SimpleCollisionBox picked, double positionError) {
        // ProjectileUtil#getEntityHitResult clips the physical bounding box,
        // inflated only by the native pick radius/item margin. Reach's separate
        // 0.03125 expansion can invent an exposed point across a solid corner.
        boolean[] inRange = {false};
        if (!hiddenForEverySelection(() -> entityHidden(picked, positionError, pickRadius(entity), inRange)))
            return Sight.VISIBLE;
        return inRange[0] ? Sight.BLOCKED : Sight.OUT_OF_RANGE;
    }

    /**
     * The bounding box LocalPlayer#pick clips, which Minecraft#tick picks before it ticks the level: a shulker's is
     * the one its last client tick gave it.
     */
    private SimpleCollisionBox pickedBox(PacketEntity entity) {
        var box = entity.toBoundingBox(player, entity.getPossibleMovementCollisionBoxes());
        return entity instanceof PacketEntityShulker shulker && !player.isBedrockMovement()
                ? shulker.tickedBoundingBox(box)
                : box;
    }

    /** Whether no selection selects any part of {@code box}, a box the entity's picked box may lie in. */
    public boolean entityHidden(PacketEntity entity, SimpleCollisionBox box, double positionError) {
        return hiddenForEverySelection(() -> entityHidden(box, positionError, pickRadius(entity), null));
    }

    private static double pickRadius(PacketEntity entity) {
        return EntityTypeUtil.modelType(entity.type).has(EntityTypes.PROJECTILE) ? 1.0F : 0;
    }

    public boolean entityHidden(SimpleCollisionBox target, double positionError) {
        return hiddenForEverySelection(() -> entityHidden(target, positionError, 0, null));
    }

    /**
     * Whether no selection makes Minecraft#startUseItem interact with {@code entity}. A fresh wind charge may also be
     * where it stood one client tick earlier.
     */
    public boolean entityInteractionHidden(PacketEntity entity, double positionError) {
        double pickRadius = EntityTypeUtil.modelType(entity.type).has(EntityTypes.PROJECTILE) ? 1.0F : 0;
        if (!entityInteractionHidden(pickedBox(entity), positionError, pickRadius)) return false;
        SimpleCollisionBox previous = previousTickBox(entity);
        return previous == null || entityInteractionHidden(previous, positionError, pickRadius);
    }

    /** The box of a fresh wind charge one client tick earlier; null for any other entity. */
    private @Nullable SimpleCollisionBox previousTickBox(PacketEntity entity) {
        SimpleCollisionBox previous =
                entity instanceof PacketEntityHurtingProjectile projectile ? projectile.previousTickBox() : null;
        return previous == null ? null : entity.toBoundingBox(player, previous);
    }

    private boolean entityInteractionHidden(SimpleCollisionBox picked, double positionError, double pickRadius) {
        return hiddenForEverySelection(() -> {
            var target = picked.copy();
            var self = player.compensatedEntities.getSelf();
            double range = self.getEntityInteractionRange();
            if (!(range > 0)) return true;
            // Minecraft#startUseItem checks Player#isWithinEntityInteractionRange:
            // the uninflated entity box, measured from the player's own eye even
            // with another camera. Weapon reach cannot extend this range.
            for (Vec3 eye : eyes(positionError, List.of(target), null, range, List.of(self), false)) {
                if (!withinRange(eye, target, range)) continue;
                // LocalPlayer#raycastHitResult supplies the same item-dependent
                // selection for attacks and uses, including native pick margins.
                return entityHidden(target, positionError, pickRadius, null);
            }
            return true;
        });
    }

    /**
     * Whether Player#isWithinEntityInteractionRange holds for {@code entity} at every position the client may hold it
     * and every eye the player may have: Minecraft#startUseItem then sends MultiPlayerGameMode#interact for it.
     */
    public boolean entityWithinInteractionRange(PacketEntity entity, double positionError) {
        double range = player.compensatedEntities.getSelf().getEntityInteractionRange();
        if (!(range > 0)) return false;
        double error = EyePositionTolerance.BUFFER + positionError;
        var envelope = entity.toBoundingBox(
                player, entity.getPossibleCollisionBoxes().union(entity.getPossibleMovementCollisionBoxes()));
        // Minecraft#startUseItem precedes ClientLevel#tickEntities; each shell after that tick contains its smallest.
        PacketEntityShulker shulker =
                entity instanceof PacketEntityShulker shell && !player.isBedrockMovement() ? shell : null;
        if (shulker != null) envelope = shulker.tickedSmallestBoundingBox(envelope);
        double width = Double.MAX_VALUE, height = Double.MAX_VALUE, depth = Double.MAX_VALUE;
        for (SimpleCollisionBox candidate : entity.getPossibleMovementCollisionBoxCandidates()) {
            if (shulker != null) candidate = shulker.tickedSmallestBoundingBox(candidate.copy());
            width = Math.min(width, candidate.maxX - candidate.minX);
            height = Math.min(height, candidate.maxY - candidate.minY);
            depth = Math.min(depth, candidate.maxZ - candidate.minZ);
        }
        List<Vec3> eyes = new ArrayList<>();
        addSelfEyes(eyes, new ArrayList<>());
        for (Vec3 eye : eyes) {
            double x = farthestGap(eye.x, error, envelope.minX, envelope.maxX, width);
            double y = farthestGap(eye.y, error, envelope.minY, envelope.maxY, height);
            double z = farthestGap(eye.z, error, envelope.minZ, envelope.maxZ, depth);
            if (x * x + y * y + z * z >= range * range) return false;
        }
        return true;
    }

    /** The largest gap along one axis from an eye within {@code error} to a box of {@code size} inside [min, max]. */
    private static double farthestGap(double eye, double error, double min, double max, double size) {
        double length = Math.min(size, max - min);
        return Math.max(0, Math.max((max - length) - (eye - error), (eye + error) - (min + length)));
    }

    /** Whether no eye selects the target under the active selection; sets {@code inRange[0]} for an eye within range. */
    private boolean entityHidden(
            SimpleCollisionBox target, double positionError, double pickRadius, boolean[] inRange) {
        double defaultRange = player.compensatedEntities.getSelf().getEntityInteractionRange();
        ItemComponents.AttackRange attack = selectionAttackRange();
        double itemRange = attack == null ? 0 : Math.sqrt(3) * nativeItemRayScale(attack);
        double margin = attack == null ? pickRadius : Math.max(pickRadius, attack.hitboxMargin());
        for (Vec3 eye :
                eyes(positionError, List.of(target.copy().expand(margin)), null, Math.max(defaultRange, itemRange))) {
            if (selectable(eye, target, pickRadius, defaultRange)) return false;
            if (attack != null && selectable(eye, target, attack.hitboxMargin(), itemRange)) return false;
            if (inRange != null
                    && (inRange(eye, target, pickRadius, defaultRange)
                            || attack != null && inRange(eye, target, attack.hitboxMargin(), itemRange)))
                inRange[0] = true;
        }
        return true;
    }

    private static boolean inRange(Vec3 eye, SimpleCollisionBox target, double margin, double range) {
        return range > 0 && withinRange(eye, target.copy().expand(margin), range);
    }

    private boolean selectable(Vec3 eye, SimpleCollisionBox target, double margin, double range) {
        SimpleCollisionBox envelope = target.copy().expand(margin);
        if (!(range > 0) || !withinRange(eye, envelope, range)) return false;
        if (contains(envelope, eye, 0)) return true;
        return OcclusionGeometry.hasEntityVisiblePoint(eye, envelope, blockers(eye, envelope, null, range), range);
    }

    private ItemComponents.AttackRange selectionAttackRange() {
        return activeSelection == null ? currentAttackRange() : activeSelection.attackRange();
    }

    private ItemComponents.AttackRange currentAttackRange() {
        if (player.gamemode == GameMode.SPECTATOR) return null;
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11)) return null;
        var hand = player.isClientUsingItem() ? player.getClientItemUseHand() : Hand.MAIN_HAND;
        var item = hand == Hand.MAIN_HAND
                ? player.getInventory().getClientSelectedHeldItem()
                : player.getInventory().getOffHand();
        if (hand == Hand.MAIN_HAND && player.isClientUsingItem() && !player.usesModernJavaItemUse())
            item = player.getInventory()
                    .inventory
                    .getInventoryStorage()
                    .getItem(36 + player.packetStateData.getSlowedByUsingItemSlot());
        return item == null || item.isEmpty() ? null : ItemComponents.attackRange(item.components());
    }

    private Iterable<Vec3> eyes(
            double positionError, List<SimpleCollisionBox> targets, BlockPos excluded, double range) {
        return eyes(positionError, targets, excluded, range, player.cameraEntity.getPossibilities(), false);
    }

    private Iterable<Vec3> eyes(
            double positionError,
            List<SimpleCollisionBox> targets,
            BlockPos excluded,
            double range,
            Iterable<? extends PacketEntity> cameras,
            boolean trackedPoses) {
        List<Vec3> eyes = new ArrayList<>();
        List<Vec3> trackedEyes = new ArrayList<>();
        var self = player.compensatedEntities.getSelf();
        for (var camera : cameras) {
            if (camera == self) {
                addSelfEyes(eyes, trackedEyes);
            } else {
                for (SimpleCollisionBox box : camera.getPossibleMovementCollisionBoxCandidates()) {
                    var eye = CameraEyeHeight.eye(camera, player.getClientVersion(), box);
                    eyes.add(eye);
                    trackedEyes.add(eye);
                }
            }
        }
        List<Vec3> origins = trackedPoses ? trackedEyes : eyes;
        // Ordinary visible picks need no local shape queries or buffered origins.
        return () -> {
            double radius = EyePositionTolerance.BUFFER + positionError;
            var shapes = new HashMap<Vec3, List<SimpleCollisionBox>>();
            Predicate<Vec3> valid = eye -> trackedEyes.contains(eye)
                    || EyePositionTolerance.outside(eye, shapes.computeIfAbsent(eye, e -> nearbyEyeShapes(e, radius)));
            return Stream.concat(
                            origins.stream().filter(valid),
                            origins.stream().filter(valid).flatMap(eye -> {
                                if (hiddenAcrossBuffer(eye, radius, targets, excluded, range)) return Stream.empty();
                                var bounds = EyePositionTolerance.bounds(
                                        eye,
                                        positionError,
                                        shapes.computeIfAbsent(eye, e -> nearbyEyeShapes(e, radius)));
                                return EyePositionTolerance.candidates(eye, bounds).stream();
                            }))
                    .iterator();
        };
    }

    private boolean hiddenAcrossBuffer(
            Vec3 eye, double radius, List<SimpleCollisionBox> targets, BlockPos excluded, double range) {
        for (SimpleCollisionBox target : targets) {
            var envelope = target.copy().expand(radius + CLIP_EPSILON);
            List<SimpleCollisionBox> interiors = new ArrayList<>();
            for (SimpleCollisionBox blocker :
                    OccluderBoxes.coalesce(blockers(eye, envelope, excluded, range + radius))) {
                var interior = blocker.copy().expand(-radius);
                if (!interior.isEmpty()) interiors.add(interior);
            }
            // A rejection-only proof for the entire continuous eye cube: translate
            // each candidate back to this eye. The expanded target contains every
            // translated target and these interiors lie in every translated blocker.
            // Visibility here NEVER accepts an interaction; it only triggers actual
            // fixed-world candidate queries below, avoiding eroded-wall bypasses.
            if (!OcclusionGeometry.fullyOccluded(eye, envelope, interiors)) return false;
        }
        return true;
    }

    private void addSelfEyes(List<Vec3> eyes, List<Vec3> trackedEyes) {
        var self = player.compensatedEntities.getSelf();
        if (self.getRiding() == null) {
            addPlayerEyes(eyes, trackedEyes, player.pickPosition());
            return;
        }
        // A passenger list can give the rider another seat, which it takes only at its next Entity#rideTick.
        List<Vec3> seats = player.compensatedEntities.seatsRidersAtRideTick()
                ? player.compensatedEntities.pickSeats()
                : List.of();
        if (seats.isEmpty()) seats = player.compensatedEntities.seatCandidates(self.getRiding());
        for (Vec3 seat : seats) addPlayerEyes(eyes, trackedEyes, seat);
    }

    private void addPlayerEyes(List<Vec3> eyes, List<Vec3> trackedEyes, Vec3 origin) {
        Vec3 tracked = origin.add(0, player.getEyeHeight(), 0);
        eyes.add(tracked);
        trackedEyes.add(tracked);
        Pose outOfSwim = player.swimState.poseOutOfSwim();
        if (outOfSwim != null && outOfSwim != player.pose) {
            Vec3 eye = origin.add(0, outOfSwim.eyeHeight * player.dimensionScale, 0);
            eyes.add(eye);
            trackedEyes.add(eye);
        }
        // Entity#getEyePosition uses the pose's discrete EntityDimensions eye
        // height. Avatar.POSES (26.3) has 1.62F, 1.27F and .4F; scale is a float
        // product. Include the tracked height separately for sleeping/forced poses.
        List<Pose> poses = List.of(Pose.STANDING, Pose.CROUCHING, Pose.SWIMMING);
        for (Pose pose : poses) {
            Vec3 eye = origin.add(0, pose.eyeHeight * player.getScale(), 0);
            if (!eyes.contains(eye)) eyes.add(eye);
        }
    }

    private List<SimpleCollisionBox> nearbyEyeShapes(Vec3 eye, double radius) {
        List<SimpleCollisionBox> result = new ArrayList<>();
        // Neighbouring owners also cover outlines/collisions protruding from
        // their voxel (e.g. fences). No movement epsilon is used for these bounds.
        for (int x = (int) Math.floor(eye.x - radius) - 1; x <= (int) Math.floor(eye.x + radius) + 1; x++)
            for (int y = (int) Math.floor(eye.y - radius) - 1; y <= (int) Math.floor(eye.y + radius) + 1; y++)
                for (int z = (int) Math.floor(eye.z - radius) - 1; z <= (int) Math.floor(eye.z + radius) + 1; z++) {
                    if (!player.compensatedWorld.isChunkLoaded(x >> 4, z >> 4)) continue;
                    var position = new BlockPos(x, y, z);
                    result.addAll(selectionBoxes(position));
                    int state = player.compensatedWorld.getBlockStateIdAt(position);
                    ClientBlockShapes.movement(player, state, x, y, z).downCast(result);
                }
        return result;
    }

    /** {@link #pickedOutline}, or the whole cell for a block without an outline. */
    public List<SimpleCollisionBox> outlineBoxes(BlockPos position) {
        List<SimpleCollisionBox> boxes = pickedOutline(position);
        if (boxes.isEmpty()) boxes.add(new SimpleCollisionBox(position));
        return boxes;
    }

    /** The outline this tick's selections clipped at {@code position}; none for a block without one. */
    public List<SimpleCollisionBox> pickedOutline(BlockPos position) {
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        if (selections.isEmpty()) boxes.addAll(selectionBoxes(position));
        for (Selection selection : selections)
            boxes.addAll(player.compensatedWorld.withSelectionHeldItemKey(
                    selection.heldItem(), () -> selectionBoxes(position)));
        return boxes;
    }

    private List<SimpleCollisionBox> selectionBoxes(BlockPos position) {
        int state = player.compensatedWorld.getBlockStateIdAt(position);
        List<SimpleCollisionBox> result = new ArrayList<>();
        ClientBlockShapes.visual(player, state, position.getX(), position.getY(), position.getZ())
                .downCast(result);
        return result;
    }

    private static boolean contains(SimpleCollisionBox box, Vec3 eye, double error) {
        return eye.x >= box.minX - error
                && eye.x <= box.maxX + error
                && eye.y >= box.minY - error
                && eye.y <= box.maxY + error
                && eye.z >= box.minZ - error
                && eye.z <= box.maxZ + error;
    }

    private static boolean frontFacing(Direction face, Vec3 eye, SimpleCollisionBox box, double error) {
        return switch (face) {
            case WEST -> eye.x <= box.minX + error;
            case EAST -> eye.x >= box.maxX - error;
            case DOWN -> eye.y <= box.minY + error;
            case UP -> eye.y >= box.maxY - error;
            case NORTH -> eye.z <= box.minZ + error;
            case SOUTH -> eye.z >= box.maxZ - error;
        };
    }

    private static boolean withinRange(Vec3 eye, SimpleCollisionBox box, double range) {
        double x = Math.max(box.minX, Math.min(box.maxX, eye.x)) - eye.x;
        double y = Math.max(box.minY, Math.min(box.maxY, eye.y)) - eye.y;
        double z = Math.max(box.minZ, Math.min(box.maxZ, eye.z)) - eye.z;
        return x * x + y * y + z * z <= range * range;
    }

    private double nativeItemRayScale(ItemComponents.AttackRange attack) {
        double range = player.gamemode == GameMode.CREATIVE ? attack.maxCreativeReach() : attack.maxReach();
        double speed = 0;
        for (Vec3 velocity : player.checkManager.getSimulationProcessor().getLastDerivedNextTickVelocities())
            speed = Math.max(speed, velocity.length());
        var knockback = player.checkManager.getKnockbackHandler();
        if (knockback.firstBread != null)
            speed = Math.max(speed, knockback.firstBread.getVel().length());
        if (knockback.secondBread != null)
            speed = Math.max(speed, knockback.secondBread.getVel().length());
        var explosion = player.checkManager.getExplosionHandler();
        double extra = 0;
        if (explosion.firstBread != null)
            extra = Math.max(extra, explosion.firstBread.getVel().length());
        if (explosion.secondBread != null)
            extra = Math.max(extra, explosion.secondBread.getVel().length());
        speed += extra;
        for (var camera : player.cameraEntity.getPossibilities())
            if (camera != player.compensatedEntities.getSelf()) {
                speed = Math.max(speed, camera.deltaMovement.length());
                if (camera.type != EntityTypeIds.PLAYER)
                    range = Math.max(range, attack.maxReach() * attack.mobFactor());
            }
        // Mth's sin/cos lookup and float products bound each view component by
        // one. This also covers large float angles where the table pair is not
        // exactly unit length: |look| <= sqrt(3), vel.dot(look) <= sqrt(3)*|vel|.
        return range + Math.sqrt(3) * speed;
    }

    /** The longest Minecraft#pick ray any of this tick's selections may have cast. */
    public double maxPickRange() {
        if (selections.isEmpty()) return nativePickRange();
        Selection previous = activeSelection;
        try {
            double range = 0;
            for (Selection selection : selections) {
                activeSelection = selection;
                range = Math.max(range, nativePickRange());
            }
            return range;
        } finally {
            activeSelection = previous;
        }
    }

    private double nativePickRange() {
        double pickRange = Math.max(
                player.compensatedEntities.getSelf().getBlockInteractionRange(),
                player.compensatedEntities.getSelf().getEntityInteractionRange());
        var attack = selectionAttackRange();
        if (attack != null) pickRange = Math.max(pickRange, nativeItemRayScale(attack));
        return pickRange;
    }

    private void addNativeShadows(List<SimpleCollisionBox> result, Vec3 eye, SimpleCollisionBox box) {
        double pickRange = nativePickRange();
        double sample = Math.nextUp(.001 * pickRange);
        if (box.minX >= eye.x + sample
                || box.maxX <= eye.x - sample
                || box.minY >= eye.y + sample
                || box.maxY <= eye.y - sample
                || box.minZ >= eye.z + sample
                || box.maxZ <= eye.z - sample) {
            result.add(box);
            return;
        }
        // Every view-vector component is bounded by one. A ray reaching any of
        // these six interior slabs before its target has its 0.001 sample inside
        // the original convex box. This also handles eye-on-face rays entering it.
        for (int axis = 0; axis < 3; axis++)
            for (boolean positive : new boolean[] {false, true}) {
                SimpleCollisionBox part = box.copy();
                switch (axis) {
                    case 0 -> {
                        if (positive) part.minX = Math.max(part.minX, eye.x + sample);
                        else part.maxX = Math.min(part.maxX, eye.x - sample);
                    }
                    case 1 -> {
                        if (positive) part.minY = Math.max(part.minY, eye.y + sample);
                        else part.maxY = Math.min(part.maxY, eye.y - sample);
                    }
                    case 2 -> {
                        if (positive) part.minZ = Math.max(part.minZ, eye.z + sample);
                        else part.maxZ = Math.min(part.maxZ, eye.z - sample);
                    }
                }
                if (part.minX < part.maxX && part.minY < part.maxY && part.minZ < part.maxZ) result.add(part);
            }
    }

    private List<SimpleCollisionBox> blockers(Vec3 eye, SimpleCollisionBox target, BlockPos excluded, double range) {
        List<SimpleCollisionBox> result = new ArrayList<>();
        int minY = player.compensatedWorld.getMinHeight();
        int maxY = minY + player.compensatedWorld.getLastClientboundSectionCount() * 16;
        // These are the same global owning-voxel bounds used by VisibilityVoxels.
        // Skip distant received chunks before allocating or projecting a cone.
        int minChunkX = (int) Math.floor(Math.min(eye.x, Math.max(target.minX, eye.x - range))) >> 4;
        int maxChunkX = (int) Math.floor(Math.max(eye.x, Math.min(target.maxX, eye.x + range))) >> 4;
        int minChunkZ = (int) Math.floor(Math.min(eye.z, Math.max(target.minZ, eye.z - range))) >> 4;
        int maxChunkZ = (int) Math.floor(Math.max(eye.z, Math.min(target.maxZ, eye.z + range))) >> 4;
        // Iterate received chunks, so plugin-authored large velocities or entity
        // boxes cannot turn this into a scan through millions of unloaded cells.
        for (long key : player.compensatedWorld.chunkPositions()) {
            int chunkX = (int) (key >> 32), chunkZ = (int) key;
            if (chunkX < minChunkX || chunkX > maxChunkX || chunkZ < minChunkZ || chunkZ > maxChunkZ) continue;
            SimpleCollisionBox query =
                    new SimpleCollisionBox(chunkX * 16, minY, chunkZ * 16, chunkX * 16 + 16, maxY, chunkZ * 16 + 16);
            VisibilityVoxels.visit(eye, target, range, query, position -> {
                if (position.equals(excluded)) return;
                int x = position.x(), y = position.y(), z = position.z();
                if (player.compensatedWorld.getChunk(x >> 4, z >> 4) == null) return;
                for (SimpleCollisionBox shape : selectionBoxes(new BlockPos(x, y, z))) {
                    // BlockGetter.traverseBlocks visits the owning voxel, not every
                    // collision box intersecting the ray. Restrict proofs to that voxel.
                    double x0 = Math.max(x, shape.minX);
                    double y0 = Math.max(y, shape.minY);
                    double z0 = Math.max(z, shape.minZ);
                    double x1 = Math.min(x + 1, shape.maxX);
                    double y1 = Math.min(y + 1, shape.maxY);
                    double z1 = Math.min(z + 1, shape.maxZ);
                    if (x0 >= x1 || y0 >= y1 || z0 >= z1) continue;
                    SimpleCollisionBox interior = new SimpleCollisionBox(x0, y0, z0, x1, y1, z1);
                    if (excluded == null) result.add(interior);
                    else addBeforeTargetVoxel(result, eye, interior, excluded);
                }
            });
        }
        List<SimpleCollisionBox> shadows = new ArrayList<>();
        for (SimpleCollisionBox box : OccluderBoxes.coalesce(result)) addNativeShadows(shadows, eye, box);
        return shadows;
    }

    private void addBeforeTargetVoxel(
            List<SimpleCollisionBox> result, Vec3 eye, SimpleCollisionBox box, BlockPos target) {
        // BlockGetter.traverseBlocks stops at the first owning voxel whose full
        // outline ray test hits. Piston-head outlines can extend outside their
        // voxel: a geometrically nearer hit in a later voxel cannot disprove a
        // claimed block. These slabs prove a hit before entering its owning voxel.
        double[] origin = {eye.x, eye.y, eye.z};
        int[] position = {target.x(), target.y(), target.z()};
        for (int axis = 0; axis < 3; axis++) {
            double low = position[axis], high = position[axis] + 1;
            boolean before = origin[axis] < low, after = origin[axis] > high;
            if (!before && !after) continue;
            SimpleCollisionBox part = box.copy();
            switch (axis) {
                case 0 -> {
                    if (before) part.maxX = Math.min(part.maxX, low);
                    else part.minX = Math.max(part.minX, high);
                }
                case 1 -> {
                    if (before) part.maxY = Math.min(part.maxY, low);
                    else part.minY = Math.max(part.minY, high);
                }
                case 2 -> {
                    if (before) part.maxZ = Math.min(part.maxZ, low);
                    else part.minZ = Math.max(part.minZ, high);
                }
            }
            if (part.minX < part.maxX && part.minY < part.maxY && part.minZ < part.maxZ) result.add(part);
        }
    }
}
