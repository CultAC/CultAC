package ac.cult.cultac.checks.impl.prediction.stage;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.SimulationContext.SpinRebound;
import ac.cult.cultac.checks.impl.prediction.runner.KeptVelocityTurn;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ExternalMovementUncertainty;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.FishingRodPull;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityShulker;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class MovementModifiers {
    public static final String FLUID_HOP_REASON = "swim hop";
    public static final String SLIME_BLOCK_LAUNCH = "Slime Block";
    /** A start whose fall a piston pass ended. */
    public static final String WITHOUT_FALL = "Piston Step";
    public static final String RIPTIDE_ATTACK = "riptide attack";
    public static final double FLUID_HOP_Y = (double) 0.3F;
    /** The size from which {@link #applyModifers} combines a tick's starts with no further modifier. */
    public static final int MAX_COMBINED = 2048;

    // Keep fluid-hop values centralized so Bedrock prediction and Java-shaped
    // starting-velocity candidates cannot drift through duplicated literals.
    public static final double RIDDEN_FLUID_HOP_ADDEND = (double) 0.04F;
    private static final double RIDDEN_FLUID_HOP_Y = FLUID_HOP_Y + RIDDEN_FLUID_HOP_ADDEND;

    public List<PredVector> applyModifers(
            CultPlayer player,
            Set<Vec3> initial,
            SimulationContext state,
            PredictionResult lastResult,
            boolean canTickSkip) {
        return applyModifers(player, initial, state, lastResult, canTickSkip, FluidHopMode.INCLUDE);
    }

    public List<PredVector> applyWithoutJavaFluidHop(
            CultPlayer player,
            Set<Vec3> initial,
            SimulationContext state,
            PredictionResult lastResult,
            boolean canTickSkip) {
        return applyModifers(player, initial, state, lastResult, canTickSkip, FluidHopMode.EXCLUDE);
    }

    public List<PredVector> applyBedrockModifiers(
            CultPlayer player,
            Set<Vec3> initial,
            SimulationContext state,
            PredictionResult lastResult,
            boolean canTickSkip) {
        List<PredVector> vectors =
                applyModifers(player, initial, state, lastResult, canTickSkip, FluidHopMode.EXCLUDE, false);
        TransactionVel receivedMotion = player.checkManager.getKnockbackHandler().secondBread;
        if (state.isBedrockTeleportTick() && receivedMotion != null) {
            // Travel is suppressed, so displacement cannot select the applied motion.
            // Its receipt proof makes the server velocity mandatory for carry instead.
            vectors.removeIf(vector -> !vector.hasPacketModifier(receivedMotion));
        }
        return vectors;
    }

    private List<PredVector> applyModifers(
            CultPlayer player,
            Set<Vec3> initial,
            SimulationContext state,
            PredictionResult lastResult,
            boolean canTickSkip,
            FluidHopMode fluidHopMode) {
        return applyModifers(player, initial, state, lastResult, canTickSkip, fluidHopMode, true);
    }

    private List<PredVector> applyModifers(
            CultPlayer player,
            Set<Vec3> initial,
            SimulationContext state,
            PredictionResult lastResult,
            boolean canTickSkip,
            FluidHopMode fluidHopMode,
            boolean includeSlimePistonLaunches) {
        List<PredVector> start = new ArrayList<>(Math.max(4, initial.size() + 2));
        // A sneaking edge's carried deltaMovement starts a client whose CLIENT_TICK_END proves no skipped tick.
        if (lastResult != null && lastResult.isSneakEdgeCarried()) canTickSkip = false;

        // This happens on first join, good to keep in case other things do this too.
        if (initial.isEmpty()) {
            start.add(new PredVector(Vec3.ZERO));
        }

        Set<Vec3> bubbleHops = lastResult == null ? null : lastResult.getJavaBubbleHops();
        boolean canStartWithFluidHop = bubbleHops == null
                && fluidHopMode == FluidHopMode.INCLUDE
                && canStartWithFluidHop(player, state, lastResult, canTickSkip);
        boolean canStartWithRiddenFluidHopFloat = canStartWithRiddenFluidHopFloat(lastResult);
        Set<Vec3> unrebounded = state.getSpinRebound() == SpinRebound.ONLY ? Set.of() : initial;
        if (canStartWithFluidHop) {
            for (Vec3 vector : unrebounded) {
                addFluidHopCandidates(start, PredVector.fromStartingVector(vector), canStartWithRiddenFluidHopFloat);
            }
        }

        if (lastResult != null
                && lastResult.getSimulationContext().getWorldData().isSpinAttackTarget()
                && state.getVehicle() == null
                && state.getSpinRebound() != SpinRebound.NONE) {
            // MCP-Reborn Player#causeExtraKnockback damps attacker X/Z by 0.6
            // before LivingEntity#checkAutoSpinAttack applies the -0.2 rebound.
            boolean sprintAttack =
                    lastResult.getSimulationContext().getWorldData().isSpinAttackPlayer()
                            && lastResult.getSimulationContext().getIsSprinting().determineOptimistically();
            for (Vec3 vector : initial) {
                PredVector carried = PredVector.fromStartingVector(vector);
                addSpinRebound(start, carried, sprintAttack);
                // LivingEntity#jumpOutOfFluid ends the travel that LivingEntity#checkAutoSpinAttack follows.
                if (canStartWithFluidHop) {
                    addSpinRebound(start, carried.withY(FLUID_HOP_Y, FLUID_HOP_REASON), sprintAttack);
                }
            }
        }

        // There may only be one first bread at a time.
        List<TransactionVel> packetEventsInOrder = List.of();
        TransactionVel knockbackFirst = player.checkManager.getKnockbackHandler().firstBread;
        TransactionVel explosionFirst = player.checkManager.getExplosionHandler().firstBread;
        TransactionVel knockbackSecond = player.checkManager.getKnockbackHandler().secondBread;
        TransactionVel explosionSecond = player.checkManager.getExplosionHandler().secondBread;
        if (knockbackFirst != null || explosionFirst != null || knockbackSecond != null || explosionSecond != null) {
            packetEventsInOrder = new ArrayList<>(4);
            if (knockbackFirst != null) packetEventsInOrder.add(knockbackFirst);
            if (explosionFirst != null) packetEventsInOrder.add(explosionFirst);
            if (knockbackSecond != null) packetEventsInOrder.add(knockbackSecond);
            if (explosionSecond != null) packetEventsInOrder.add(explosionSecond);
            if (state.isBedrockTeleportTick()) {
                // The outbound observer can see B + motion while A's reply is in flight.
                // Exclude that unconfirmed motion from A; firstBread retains it normally.
                TransactionVel possibleMotion = player.checkManager.getKnockbackHandler().firstBread;
                if (possibleMotion != null
                        && possibleMotion.getBedrockTeleportRevision()
                                > state.getBedrockTeleport().getBedrockTransportRevision()) {
                    packetEventsInOrder.removeIf(event -> event == possibleMotion);
                }
            }
            // ClientPacketListener applies replacement motion and additive explosions in wire order, even
            // when a single bundle ping proves all of them.
            packetEventsInOrder.sort(TransactionVel::compareClientOrder);
        }

        KeptVelocityTurn turn = player.checkManager.getSimulationProcessor().getKeptVelocityTurn();
        for (Vec3 vector : unrebounded) {
            PredVector carried = PredVector.fromStartingVector(vector);
            // Keep the hop lineage for the liquid jump and climb gates without replacing the column push.
            if (bubbleHops != null && lastResult.carriesColumnHop(state, vector))
                carried = carried.withY(vector.y, FLUID_HOP_REASON);
            start.add(carried);
            if (turn != null && state.getVehicle() == null) turn.addStarts(player, start, carried, state);
        }

        EntityPush.addVehiclePushCandidates(player, start, state, lastResult);
        addFireworkBoosts(player, start, state);
        addPistonStep(player, start, state, lastResult);
        addLidPushEnd(player, start, state);

        // To prevent trying to add a million vectors, we limit the overridden vels
        List<TransactionVel> overriddenVels = player.checkManager.getKnockbackHandler().overriddenVels;
        for (int i = 0, size = overriddenVels.size(); i < size; i++) {
            TransactionVel order = overriddenVels.get(i);
            PredVector overriddenVel = new PredVector(order.getVel());
            overriddenVel.setTickSkip(canTickSkip);
            overriddenVel.setEntityMotion(true);
            start.add(overriddenVel);
        }

        if (canTickSkip) {
            PredVector pointThree = new PredVector(Vec3.ZERO);
            pointThree.setTickSkip(true);
            start.add(pointThree);

            if (canStartWithFluidHop) {
                addFluidHopCandidates(start, pointThree, canStartWithRiddenFluidHopFloat);
                for (Vec3 vector : unrebounded) {
                    PredVector skippedVector = PredVector.fromStartingVector(vector);
                    skippedVector.setTickSkip(true);
                    addFluidHopCandidates(start, skippedVector, canStartWithRiddenFluidHopFloat);
                }
            }
        }

        // TODO: This is too brute forcey, we don't need duplicates in certain situations.
        // TODO: This should just be refactored for 1.20.4+ clients with tick end and bundle packet!
        for (int eventIndex = 0, eventCount = packetEventsInOrder.size(); eventIndex < eventCount; eventIndex++) {
            TransactionVel vel = packetEventsInOrder.get(eventIndex);
            for (int i = 0, size = start.size(); i < size && start.size() < MAX_COMBINED; i++) {
                PredVector vector = start.get(i);
                Vec3 eventVel = vel.getVel();

                if (vel.isVelocity()) { // Velocity
                    vector = vector.withXYZ(eventVel.x, eventVel.y, eventVel.z, "Velocity");
                    // ClientPacketListener#handleSetEntityMotion -> Entity#lerpMotion sets the whole delta movement.
                    vector.setTickSkip(false);
                } else { // Explosion
                    vector = vector.add(eventVel, "Explosion");
                }

                vector.addPacketModifier(vel);
                start.add(vector);
            }
        }

        addRodPulls(player, start, state);

        // The legacy launch happened in the preceding block-entity pass,
        // before this tick's queued velocity/explosion packets were processed.
        SimulationContext launched = includeSlimePistonLaunches ? passBeforeTravel(player, state, lastResult) : null;
        if (launched != null) addSlimePistonLaunches(start, launched);

        return start;
    }

    /**
     * FireworkRocketEntity#tick boosts the stored velocity after the last tick's LivingEntity#aiStep, with that
     * tick's look, so this tick's packets, attack and travel start from the boost. The travel may be a glide, or a
     * fluid or air travel once the server's fall flying flag arrives.
     */
    private static void addFireworkBoosts(CultPlayer player, List<PredVector> start, SimulationContext state) {
        int boosts = player.compensatedFireworks.getMaxFireworksAppliedPossible();
        if (boosts == 0 || state.getVehicle() != null) return;
        int certain = player.compensatedFireworks.getCertainFireworksApplied();
        List<PredVector> stored = new ArrayList<>(start);
        // Every rocket the client has applied and not yet removed boosted the stored velocity.
        if (certain > 0) start.clear();
        // The look reads either trig table, as the glide does.
        for (int fastMath = 0; fastMath < 2; fastMath++) {
            Vector3dm look = ReachUtils.getLook(player, state.getLastXRot(), state.getLastYRot());
            for (PredVector carried : stored) {
                if (start.size() >= MAX_COMBINED) break;
                Vec3 boosted = carried;
                for (int i = 1; i <= boosts; i++) {
                    boosted = ElytraTransform.boostFirework(boosted, look);
                    if (i >= certain) start.add(new ElytraTransform.Boosted(carried, boosted, i));
                }
            }
            player.trigHandler.toggleShitMath();
        }
    }

    /**
     * FishingHook#pullEntity adds its whole pull to deltaMovement while the client handles the packet, so Entity#move
     * collides, bounces and slows with the part a floor hides from the reported move.
     */
    private static void addRodPulls(CultPlayer player, List<PredVector> start, SimulationContext state) {
        List<FishingRodPull> pulls = player.compensatedEntities.fishingRodPulls;
        if (pulls.isEmpty() || player.isBedrockMovement()) return;
        SimpleCollisionBox hooked = state.getFromActualPose();
        Vec3 pulled = Vec3.ZERO;
        double heightReach = 0.0D;
        for (FishingRodPull pull : pulls) {
            // Entity#rideTick zeroes the delta movement of a rider.
            if (pull.vehicle() != state.getVehicle()) continue;
            Vec3 delta = pull.delta(hooked);
            if (delta == null) return;
            pulled = pulled.add(delta);
            heightReach += pull.heightReach();
        }
        if (pulled.equals(Vec3.ZERO)) return;
        for (int i = 0, size = start.size(); i < size; i++) start.add(start.get(i).withRodPull(pulled, heightReach));
    }

    /**
     * PistonMovingBlockEntity#moveEntityByPiston shoves with no y, so an Entity#move that steps the player up collides
     * vertically and, before 26.2, Block#updateEntityMovementAfterFallOn zeroes the y of deltaMovement before this
     * travel. From 26.2 Entity#move changes deltaMovement only where the requested y or a horizontal axis was cut. A
     * shove up or down that a block cuts zeroes it in every version.
     */
    private static void addPistonStep(
            CultPlayer player, List<PredVector> start, SimulationContext state, PredictionResult lastResult) {
        if (player.isBedrockMovement() || state.getVehicle() != null) return;
        // Entity#move that ends the stuck multiplier zeroes deltaMovement, also for MoverType.PISTON.
        boolean shovedStuck = state.consumesStuckSpeed()
                && player.compensatedWorld.pistons.unreportedMovement(state.getStart()) != null;
        if (shovedStuck
                || player.compensatedWorld.pistons.endedFall(state.getStart())
                || lastResult != null && lastResult.isFallEndedByPiston()) {
            addWithoutFall(start);
            return;
        }
        if (state.getEnd().y <= state.getStart().y
                || state.getVersion().isNewerThanOrEquals(ClientVersion.V_26_2)) return;
        SimpleCollisionBox shove = state.getWorldData().getPistonPushes().getPistonPush();
        if (shove.minX == 0.0D && shove.maxX == 0.0D && shove.minZ == 0.0D && shove.maxZ == 0.0D) return;
        // A computed pass that only shoved sideways and lifted nothing stepped the player up onto an entity at most.
        Vec3 computed = player.compensatedWorld.pistons.unreportedMovement(state.getStart());
        if (computed != null
                && computed.y == 0.0D
                && shove.minY == 0.0D
                && shove.maxY == 0.0D
                && !ExternalMovementUncertainty.steppedUpBesideEntity(player, state)) return;
        addWithoutFall(start);
    }

    /**
     * Shulker#onPeekAmountChange pushes with Entity#move, which zeroes the y of deltaMovement where a block cuts it: a
     * lid that presses the player against a ceiling, or two lids that press it between them, leave its next travel no
     * fall.
     */
    private static void addLidPushEnd(CultPlayer player, List<PredVector> start, SimulationContext state) {
        if (state.getVehicle() != null
                || !PacketEntityShulker.reportsEachStep(player)
                || state.getWorldData().getPistonPushes() == null) return;
        SimpleCollisionBox push = state.getWorldData().getPistonPushes().getShulkerPush();
        if (push.minY < 0.0D && push.maxY > 0.0D
                || cutsVertically(player, state, push.maxY)
                || cutsVertically(player, state, push.minY)) {
            addWithoutFall(start);
        }
    }

    private static boolean cutsVertically(CultPlayer player, SimulationContext state, double push) {
        if (push == 0.0D) return false;
        if (cuts(player, state.getFromActualPose(), push)) return true;
        // Player#updatePlayerPose keeps the pose of a player inside a lid, so the shift key changes no box there.
        if (state.getPose() != Pose.CROUCHING) return false;
        Vec3 from = state.getStart();
        float scale = state.getScale();
        return cuts(
                player,
                GetBoundingBox.getBoundingBoxFromPosAndSize(
                        from.x, from.y, from.z, Pose.STANDING.width * scale, Pose.STANDING.height * scale),
                push);
    }

    private static boolean cuts(CultPlayer player, SimpleCollisionBox box, double push) {
        return Collisions.collide(player, box, 0.0D, push, 0.0D, false).y != push;
    }

    private static void addWithoutFall(List<PredVector> start) {
        for (int i = 0, size = start.size(); i < size; i++) {
            PredVector vector = start.get(i);
            if (vector.y != 0.0D) start.add(vector.withY(0.0D, WITHOUT_FALL));
        }
    }

    /**
     * The context holding the pushes of the block-entity pass before this travel. From 26.3 Minecraft#tick runs
     * Level#tickBlockEntities between the travel and LocalPlayer#sendChanges, so that pass's pushes came with the last
     * packet.
     */
    private static SimulationContext passBeforeTravel(
            CultPlayer player, SimulationContext state, PredictionResult lastResult) {
        if (player.compensatedWorld == null || !player.compensatedWorld.pistons.reportsAfterBlockEntities()) {
            return state;
        }
        SimulationContext last = lastResult == null ? null : lastResult.getSimulationContext();
        return last == null || last.getWorldData() == null || last.getWorldData().getPistonPushes() == null
                ? null
                : last;
    }

    private static void addSlimePistonLaunches(List<PredVector> start, SimulationContext state) {
        for (int i = 0, size = start.size(); i < size; i++) {
            PredVector vector = start.get(i);
            for (Direction direction : state.getWorldData().getPistonPushes().getSlimeBlockLaunches()) {
                double x = direction.getModX() == 0 ? vector.getX() : direction.getModX();
                double y = direction.getModY() == 0 ? vector.getY() : direction.getModY();
                double z = direction.getModZ() == 0 ? vector.getZ() : direction.getModZ();
                start.add(vector.withXYZ(x, y, z, SLIME_BLOCK_LAUNCH));
            }
        }
    }

    private static void addSpinRebound(List<PredVector> start, PredVector vector, boolean sprintAttack) {
        PredVector rebound = vector.multiply(-0.2, RIPTIDE_ATTACK);
        start.add(rebound);
        if (sprintAttack) {
            start.add(rebound.withXYZ(rebound.x * 0.6, rebound.y, rebound.z * 0.6, "riptide sprint attack"));
        }
    }

    private static void addFluidHopCandidates(
            List<PredVector> start, PredVector vector, boolean canStartWithRiddenFluidHopFloat) {
        PredVector fluidHop = vector.withY(FLUID_HOP_Y, FLUID_HOP_REASON);
        start.add(fluidHop);
        if (canStartWithRiddenFluidHopFloat) {
            start.add(fluidHop.withY(RIDDEN_FLUID_HOP_Y, "ridden water float"));
        }
    }

    private boolean canStartWithFluidHop(
            CultPlayer player, SimulationContext state, PredictionResult lastResult, boolean canTickSkip) {
        if (!hopsOutOfFluid(player, state, lastResult, canTickSkip)) return false;
        if (state.getWorldData().isCanFluidHop()) {
            return true;
        }

        if (!canTickSkip || lastResult == null || lastResult.getSimulationContext() == null) {
            return false;
        }

        // MCP-Reborn LivingEntity#travelInWater/#travelInLava call jumpOutOfFluid after
        // movement, so the resulting 0.3 Y velocity is a carried start candidate for the
        // following simulated client tick. Tick-skipped packets can span that exact tick.
        return lastResult.getSimulationContext().getWorldData().isCanFluidHop()
                && lastResult.getSimulationContext().getWorldData().maybeInLiquid();
    }

    /**
     * From 26.4 LivingEntity#jumpOutOfFluid hops only an entity that is jumping, swimming or has a controlling
     * passenger: the vehicle the player controls, or the player whose last travel held the jump key or swam. A tick the
     * client did not report can lie between that travel and this one, with the keys of either.
     */
    private static boolean hopsOutOfFluid(
            CultPlayer player, SimulationContext state, PredictionResult lastResult, boolean canTickSkip) {
        if (player.isBedrockMovement()
                || state.getVersion().isOlderThan(ClientVersion.V_26_4)
                || state.getVehicle() != null) {
            return true;
        }
        if (canTickSkip && (state.getKeys().jump() || state.getWorldData().isSwimming())) return true;
        SimulationContext last = lastResult == null ? null : lastResult.getSimulationContext();
        return last != null
                && (last.getVehicle() != null
                        || last.getKeys().jump()
                        || last.getWorldData() != null && last.getWorldData().isSwimming());
    }

    private boolean canStartWithRiddenFluidHopFloat(PredictionResult lastResult) {
        if (lastResult == null || lastResult.getSimulationContext() == null) {
            return false;
        }

        return lastResult.getSimulationContext().getWorldData() != null
                && lastResult.getSimulationContext().getWorldData().isCouldFloatWhileRidden();
    }

    private enum FluidHopMode {
        INCLUDE,
        EXCLUDE
    }
}
