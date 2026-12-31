package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPush;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRavager;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySelf;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.ClientEntityTeams;
import ac.cult.cultac.utils.latency.ClientRavagerRoars;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** Velocity writes by other ticking entities, on their actual side of LocalPlayer#tick and in that tick's order. */
public final class JavaEntityVelocityTicks {
    private JavaEntityVelocityTicks() {}

    public static List<PredVector> beforeTravel(
            CultPlayer player, SimulationContext context, List<PredVector> velocities) {
        var branches = branches(player, context, context.getStart(), true);
        if (branches.size() == 1 && branches.getFirst().isEmpty()) return velocities;
        var candidates = new ArrayList<PredVector>();
        for (List<Tick> ticks : branches) {
            if (ticks.isEmpty()) {
                candidates.addAll(velocities);
                continue;
            }
            double scale = rangeScale(ticks);
            for (PredVector velocity : velocities) {
                Vec3 transformed = JavaMovementMath.calculate(
                        player,
                        velocity,
                        () -> apply(ticks, velocity, ReachUtils.getLook(player, context.getXRot(), context.getYRot())));
                candidates.add(withScaledRange(new Ticked(velocity, transformed, scale), scale));
            }
        }
        return candidates;
    }

    /** How much of the velocity {@code start} carried into its tick the entities ticking before its travel kept. */
    static double keptBeforeTravel(PredVector start) {
        Ticked ticked = start.firstInLineage(Ticked.class);
        return ticked == null ? 1.0D : ticked.kept;
    }

    private static final class Ticked extends PredVector {
        private final double kept;

        private Ticked(PredVector before, Vec3 after, double kept) {
            super(after, before, "entities before player");
            this.kept = kept;
        }
    }

    public static List<Vec3> afterTravel(
            CultPlayer player, SimulationContext context, PredVector candidate, Vec3 end, Vec3 velocity) {
        if (!JavaBlockEntityPass.reportsAfterPass(context.getVersion())) return List.of(velocity);
        return afterPlayerTick(player, context, candidate, end, velocity);
    }

    /**
     * Whether a rocket ticking after LocalPlayer boosts this travel's stored velocity along Entity#getLookAngle: its
     * trig table shows only in the next travel, never in this report.
     */
    public static boolean readsLookAfterTravel(CultPlayer player, SimulationContext context) {
        if (player.isBedrockMovement()
                || context.getVehicle() != null
                || !context.isGliding()
                || context.stopsFallFlyingAfterTravel()) return false;
        var entities = context.getEntities();
        long localOrder = entities.clientTickOrder(entities.getSelf());
        boolean[] late = {false};
        player.compensatedFireworks.forEachTickingRocket(
                rocket -> late[0] |= rocket.tickingOrder(player) >= localOrder);
        return late[0];
    }

    /** Before 26.3, late entity ticks follow the report and are committed by CLIENT_TICK_END. */
    public static List<Vec3> afterPlayerTick(
            CultPlayer player, SimulationContext context, PredVector candidate, Vec3 end, Vec3 velocity) {
        var branches = lateBranches(player, context, candidate, end);
        if (branches.size() == 1) return afterPlayerTick(player, context, candidate, branches.getFirst(), velocity);
        var moved = new ArrayList<Vec3>();
        for (List<Tick> ticks : branches) moved.addAll(afterPlayerTick(player, context, candidate, ticks, velocity));
        return moved;
    }

    /**
     * {@link #afterPlayerTick} for each of {@code velocities}, in order. The late ticks depend only on {@code end}, so
     * they are read once for all of them.
     */
    public static List<List<Vec3>> afterPlayerTick(
            CultPlayer player, SimulationContext context, PredVector candidate, Vec3 end, List<Vec3> velocities) {
        if (velocities.isEmpty()) return List.of();
        var branches = lateBranches(player, context, candidate, end);
        var moved = new ArrayList<List<Vec3>>(velocities.size());
        for (Vec3 velocity : velocities) {
            if (branches.size() == 1) {
                moved.add(afterPlayerTick(player, context, candidate, branches.getFirst(), velocity));
                continue;
            }
            var outcomes = new ArrayList<Vec3>();
            for (List<Tick> ticks : branches)
                outcomes.addAll(afterPlayerTick(player, context, candidate, ticks, velocity));
            moved.add(outcomes);
        }
        return moved;
    }

    private static List<Vec3> afterPlayerTick(
            CultPlayer player, SimulationContext context, PredVector candidate, List<Tick> ticks, Vec3 velocity) {
        if (ticks.isEmpty()) return List.of(velocity);
        Vec3 moved = JavaMovementMath.calculate(
                player,
                candidate,
                () -> apply(ticks, velocity, ReachUtils.getLook(player, context.getXRot(), context.getYRot())));
        if (!(velocity instanceof PredVector ranged) || ranged.getVelocityRange() == null) return List.of(moved);
        // A carried velocity range moves with the velocity.
        return List.of(withScaledRange(ranged.with(moved, "entities after player"), rangeScale(ticks)));
    }

    /**
     * How the late ticks scale a velocity range: LivingEntity#push adds one impulse to every velocity in it, and
     * FireworkRocketEntity's boost keeps half of each.
     */
    private static double rangeScale(List<Tick> ticks) {
        double scale = 1;
        for (Tick tick : ticks) if (tick.impulse == null) scale *= 0.5D;
        return scale;
    }

    private static PredVector withScaledRange(PredVector vector, double scale) {
        return scale == 1 ? vector : JavaVelocityRange.scaled(vector, new Vec3(scale, scale, scale));
    }

    /**
     * The ticks for each Entity#push outcome the client may have: pushed, and also unpushed while an unanswered
     * change to its passengers may have made the player a vehicle or left it one.
     */
    private static List<List<Tick>> branches(
            CultPlayer player, SimulationContext context, Vec3 position, boolean before) {
        var pushed = ticks(player, context, position, before, null, true);
        var entities = context.getEntities();
        if (entities.selfCertainlyCarriesPassenger() || !entities.selfPossiblyCarriesPassenger()) return List.of(pushed);
        var unpushed = ticks(player, context, position, before, null, false);
        return unpushed.size() == pushed.size() ? List.of(pushed) : List.of(pushed, unpushed);
    }

    /** A Shulker pushes from the lid that {@code candidate}'s trig table opens. */
    private static List<List<Tick>> lateBranches(
            CultPlayer player, SimulationContext context, PredVector candidate, Vec3 end) {
        return JavaMovementMath.calculate(player, candidate, () -> branches(player, context, end, false));
    }

    static List<Tick> passengerTicks(CultPlayer player, SimulationContext context, Vec3 position, Pose pose) {
        return ticks(player, context, position, false, pose, true);
    }

    private static List<Tick> ticks(
            CultPlayer player,
            SimulationContext context,
            Vec3 position,
            boolean before,
            Pose passengerPose,
            boolean pushes) {
        if (player.isBedrockMovement()) return List.of();
        var entities = context.getEntities();
        long localOrder = entities.clientTickOrder(entities.getSelf());
        var ticks = new ArrayList<Tick>();
        boolean gliding = before && player.packetStateData.glidingBeforeClientAction != null
                ? player.packetStateData.glidingBeforeClientAction
                : context.isGliding() && (before || !context.stopsFallFlyingAfterTravel());
        if (gliding && context.getVehicle() == null)
            player.compensatedFireworks.forEachTickingRocket(rocket -> {
                long order = rocket.tickingOrder(player);
                if ((order < localOrder) == before) ticks.add(new Tick(order, null));
            });
        if (pushes
                && context.getVehicle() == null
                && !entities.pushOrCollideCandidates().isEmpty()
                && JavaLivingEntityPushes.playerPushable(player, context, position, gliding, before)) {
            var pose = passengerPose != null ? passengerPose : before
                    ? context.getPose()
                    : poseAfterTravel(player, context, position);
            float scale = targetScale(player, context, before, passengerPose);
            SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                    position.x, position.y, position.z, pose.width * scale, pose.height * scale);
            SimpleCollisionBox rootBox = new SimpleCollisionBox(), scratch = new SimpleCollisionBox();
            SimpleCollisionBox candidateBox = new SimpleCollisionBox(), physicalBox = new SimpleCollisionBox();
            boolean pushedByLiving = JavaLivingEntityPushes.pushedByLiving(player);
            var localTeam = entities.teamCollision.teamOf(player.getName());
            entities.beginMovementPositionReads();
            long phase = entities.passTickedThroughOrder();
            try {
                for (var entity : entities.pushOrCollideCandidates()) {
                    boolean boat = entity.isBoat();
                    if (!boat && (!pushedByLiving || !JavaLivingEntityPushes.ticksPush(entity))) continue;
                    long order = entity.tickingOrder(player);
                    if ((order < localOrder) != before
                            // A dying LivingEntity still runs aiStep/pushEntities until removal. Only the
                            // queried player's isPushable is tested by that entity's pushable-entity query.
                            || boat && entity.isDead
                            || JavaLivingEntityPushes.noPhysics(player, entity)
                            || entities.sharesRootVehicleWithSelf(entity, entities.rootOfSelf())) continue;
                    boolean rider = entities.isUntrackedRider(entity);
                    List<SimpleCollisionBox> boxes;
                    if (rider) {
                        // ClientLevel#tickPassenger runs the rider's rideTick only below a ticked vehicle chain and
                        // while the rider is in tickingEntities itself; its own chunk may have stopped ticking.
                        if (entities.rootOf(entity) == null || !entities.ticksInClientTick(entity)) continue;
                        // The rider pushes before positionRider reseats it: from its last seat, or where the last
                        // block-entity pass left it. Neither depends on this read's place in the tick.
                        boxes = entities.untrackedRiderPushBoxes(entity, box, rootBox, scratch);
                        if (boxes.isEmpty()) continue;
                        entities.setPassTickedThroughOrder(order);
                    } else {
                        if (!entities.ticksInClientTick(entity)) continue;
                        entities.setPassTickedThroughOrder(order);
                        // Most entities are out of reach: with no candidate touching the player, every impulse is
                        // zero and the tick adds nothing, so skip building the candidate lists. Boats and shulkers
                        // push by their own rules.
                        if (!boat
                                && !(entity instanceof PacketEntityShulker)
                                && !(entity instanceof PacketEntitySelf)
                                && !JavaLivingEntityPushes.anyCandidateIntersects(
                                        player, entity, box, candidateBox, physicalBox)) continue;
                        boxes = entity.getPossibleMovementCollisionBoxCandidates();
                        if (boxes.isEmpty()) continue;
                    }
                    // EntitySelector#pushableBy reads both Entity#getTeam answers; a tame animal's may need its owner.
                    if (!entities.teamCollision.allows(ClientEntityTeams.teamOf(player, entity), localTeam)) continue;
                    // The entity pushes from one box: its newest candidate, the box collision readers meet. A bundled
                    // move's proof leaves a tracked entity a single candidate.
                    SimpleCollisionBox from = boxes.getLast();
                    Vec3 impulse;
                    if (entity instanceof PacketEntityShulker shulker) {
                        // A rider's push uses the position before positionRider, including its independent
                        // block-entity shove. Its shell is shaped at that position, before this tick's peek.
                        impulse = shulker.livingPushImpulse(rider ? from : null, box, position);
                    } else {
                        var physical = boat
                                ? JavaLivingEntityPushes.physicalBox(player, entity, from)
                                : JavaLivingEntityPushes.pushingBox(player, entity, from);
                        // AbstractBoat#tick pushes from its box inflated by 0.2, -0.01, 0.2; boatPush tests that.
                        if (rider && !boat && !JavaLivingEntityPushes.intersects(physical, box)) continue;
                        impulse = boat
                                ? EntityPush.boatPush(physical, box, position)
                                : JavaLivingEntityPushes.push(physical, box, position);
                    }
                    if (!impulse.equals(Vec3.ZERO)) ticks.add(new Tick(order, impulse));
                }
            } finally {
                entities.setPassTickedThroughOrder(phase);
                entities.endMovementPositionReads();
            }
        }
        addRoars(player, context, position, before, localOrder, ticks, passengerPose);
        ticks.sort(Comparator.comparingLong(Tick::order));
        return ticks;
    }

    /** Player#updatePlayerPose in the player's own tick: an entity ticking later still stands where it did before. */
    private static Pose poseAfterTravel(CultPlayer player, SimulationContext context, Vec3 position) {
        var entities = context.getEntities();
        entities.beginMovementPositionReads();
        try {
            return player.updatedPose(
                    context.getWorldData().isSwimming(),
                    context.isGliding() && !context.stopsFallFlyingAfterTravel(),
                    position.x,
                    position.y,
                    position.z);
        } finally {
            entities.endMovementPositionReads();
        }
    }

    private static void addRoars(
            CultPlayer player,
            SimulationContext context,
            Vec3 position,
            boolean before,
            long localOrder,
            List<Tick> ticks,
            Pose passengerPose) {
        if (!PacketEntityRavager.usesRoarCountdown(player.getClientVersion())) return;
        var entities = context.getEntities();
        List<PacketEntityRavager> ravagers = entities.ravagers();
        // Only a ravager whose countdown roars this client tick writes a velocity.
        if (!anyRoarsThisTick(player, ravagers)) return;
        var actor = context.getVehicle() == null ? entities.getSelf() : context.getVehicle();
        if (!actor.isLivingEntity() || !actor.actionAlive || actor.isDead || actor instanceof PacketEntityRavager)
            return;
        var pose = passengerPose != null ? passengerPose : before
                ? context.getPose()
                : poseAfterTravel(player, context, position);
        float scale = targetScale(player, context, before, passengerPose);
        SimpleCollisionBox target = GetBoundingBox.getBoundingBoxFromPosAndSize(
                position.x,
                position.y,
                position.z,
                context.getVehicle() == null ? pose.width * scale : context.getMaxWidth(),
                context.getVehicle() == null
                        ? pose.height * scale
                        : before ? context.getHeightBeforeTravel() : context.getMaxHeight());
        entities.beginMovementPositionReads();
        long phase = entities.passTickedThroughOrder();
        try {
            for (PacketEntityRavager ravager : ravagers) {
                if (!ravager.roarsThisTick(player) || !entities.ticksInClientTick(ravager)) continue;
                long order = ravager.tickingOrder(player);
                if ((order < localOrder) != before) continue;
                entities.setPassTickedThroughOrder(order);
                var sources = ravager.getPossibleMovementCollisionBoxCandidates();
                if (sources.isEmpty()) continue;
                Vec3 impulse = ClientRavagerRoars.impulse(sources.getLast(), target, position);
                if (!impulse.equals(Vec3.ZERO)) ticks.add(new Tick(order, impulse));
            }
        } finally {
            entities.setPassTickedThroughOrder(phase);
            entities.endMovementPositionReads();
        }
    }

    /**
     * The local player's dimension scale an entity's push or roar meets. LivingEntity#tick refreshes a dirty SCALE
     * after aiStep, so entities ticking after the player meet the box its acknowledged scale gives, while the travel
     * and earlier entities meet the one it travelled with.
     */
    private static float targetScale(CultPlayer player, SimulationContext context, boolean before, Pose passengerPose) {
        return before || passengerPose != null ? context.getScale() : player.getScale();
    }

    private static boolean anyRoarsThisTick(CultPlayer player, List<PacketEntityRavager> ravagers) {
        for (PacketEntityRavager ravager : ravagers) if (ravager.roarsThisTick(player)) return true;
        return false;
    }

    /** One entity's velocity write: the impulse its push or roar adds, or null for a firework rocket's boost. */
    record Tick(long order, @Nullable Vec3 impulse) {}

    private static Vec3 apply(List<Tick> ticks, Vec3 velocity, Vector3dm look) {
        for (Tick tick : ticks) velocity = tick.impulse == null ? boost(velocity, look) : velocity.add(tick.impulse);
        return velocity;
    }

    public static Vec3 boost(Vec3 movement, Vector3dm look) {
        return movement.add(
                look.getX() * 0.1D + (look.getX() * 1.5D - movement.x) * 0.5D,
                look.getY() * 0.1D + (look.getY() * 1.5D - movement.y) * 0.5D,
                look.getZ() * 0.1D + (look.getZ() * 1.5D - movement.z) * 0.5D);
    }
}
