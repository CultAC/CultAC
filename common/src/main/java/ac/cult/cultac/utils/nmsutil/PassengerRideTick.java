package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.checks.impl.prediction.ClientHorizontalCollision;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionCarry;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaInsideBlockEffects;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementPatch;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPassState;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPassengerTravel;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.data.ClientPistonDeltas;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySelf;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/** Complete local-passenger states after travel, positionRider and the later entity/block-entity ticks. */
public final class PassengerRideTick {
    /**
     * {@code recorded} is the passenger's Entity#movementThisTick between client ticks, {@code hardCollision} the
     * {@code horizontalCollision && !minorHorizontalCollision} its last Entity#move left; {@code eyeUnknown} when
     * {@code move} does not hold the client's fluidOnEyes, as when it mounted with no prediction to carry.
     */
    private record State(
            JavaPassState move,
            int jumpDelay,
            JavaMovementPatch patch,
            ClientFluidTagOrder order,
            Pose pose,
            List<JavaInsideBlockEffects.RecordedMove> recorded,
            DesyncStatus hardCollision,
            boolean eyeUnknown) {}

    private static final boolean[] SPRINTING = {true};
    private static final boolean[] NOT_SPRINTING = {false};
    private static final boolean[] EITHER = {true, false};

    private List<State> states = List.of();
    private int onFootJumpDelay;
    private PredictionResult observedPrediction;
    private int recordedTick = Integer.MIN_VALUE;
    private boolean inFluid;
    private boolean useSeats;
    private Vec3 movementInput = Vec3.ZERO;
    private boolean jumping;
    private PacketEntitySelf observedSelf;

    /** {@code recorded} is what the local player's Entity#movementThisTick holds when it mounts. */
    public void begin(
            CultPlayer player, PredictionCarry carry, DesyncStatus onGround,
            List<JavaInsideBlockEffects.RecordedMove> recorded) {
        if (observedSelf != player.compensatedEntities.getSelf()) {
            onFootJumpDelay = 0;
            movementInput = Vec3.ZERO;
            jumping = false;
            observedSelf = player.compensatedEntities.getSelf();
        }
        var initial = new ArrayList<State>();
        Vec3 start = new Vec3(player.x, player.y, player.z);
        var last = player.checkManager.getSimulationProcessor().getLastPrediction();
        // The first ride tick's aiStep reads the collision of the last move on foot.
        DesyncStatus hard = last == null ? DesyncStatus.UNKNOWN : ClientHorizontalCollision.hardForEveryReality(last);
        var support = last == null ? new MainSupportingBlockData(null, false)
                : last.getSimulationContext().getWorldData().getMainSupportingBlockPos();
        if (carry instanceof JavaPredictionCarry java && java.actor() == player.compensatedEntities.getSelf()) {
            for (var state : java.states()) {
                var anchor = state.pistonStart();
                initial.add(new State(new JavaPassState(start, Vec3.ZERO,
                        anchor == null ? onGround.determinePessimistically() : anchor.onGround(),
                        anchor == null ? support : anchor.support(), state.stuckSpeed(), state.fallDistance(),
                        anchor == null ? ClientPistonDeltas.NONE : anchor.pistonDeltas(), state.powderContact(),
                        false, false, state.playerEyeFluidContact(), false), onFootJumpDelay,
                        state.movementPatch(), state.fluidTagOrder(), player.pose, recorded, hard, false));
            }
        }
        if (initial.isEmpty()) initial.add(new State(new JavaPassState(start, Vec3.ZERO,
                onGround.determinePessimistically(), support, null, 0, ClientPistonDeltas.NONE),
                onFootJumpDelay, null, null, player.pose, recorded, hard, true));
        states = initial.stream().map(s -> new State(s.move(), s.jumpDelay(), s.patch(), s.order(),
                Pose.STANDING, s.recorded(), s.hardCollision(), s.eyeUnknown())).toList();
        useSeats = false;
    }

    /** LivingEntity#xxa and zza as the local player's last LocalPlayer#applyInput stored them, on foot or riding. */
    public Vec3 movementInput() {
        return movementInput;
    }

    /** LivingEntity#jumping as the local player's last LocalPlayer#applyInput stored it. */
    public boolean jumping() {
        return jumping;
    }

    /**
     * Whether the local player's LivingEntity holds neither xxa/zza nor jumping. Another entity's camera only decays
     * xxa/zza and keeps jumping (LivingEntity#applyInput), so this is decided by the last tick the player was its own
     * camera, at either side of the decay.
     */
    public boolean keepsNoInput(CultPlayer player) {
        if (observedSelf != player.compensatedEntities.getSelf()) return true;
        return movementInput.lengthSqr() == 0 && !jumping;
    }

    /** Called once at each tick end; repeated notifications for the same boundary are idempotent. */
    public void offVehicle(CultPlayer player, PredictionResult result) {
        if (observedSelf != player.compensatedEntities.getSelf()) {
            observedSelf = player.compensatedEntities.getSelf();
            onFootJumpDelay = 0;
            movementInput = Vec3.ZERO;
            jumping = false;
            observedPrediction = null;
            recordedTick = Integer.MIN_VALUE;
        }
        int tick = player.packetStateData.acceptedClientTick;
        if (recordedTick == tick) return;
        recordedTick = tick;
        // LocalPlayer#tick, with its applyInput and LivingEntity#aiStep's jump delay, waits for
        // ClientPacketListener#hasClientLoaded and stops once tickDeath removes the player, so xxa/zza and jumping
        // stay as they are: nothing for a respawned LocalPlayer, whatever keys the client already holds.
        if (!player.localPlayerTicks()) {
            observedPrediction = result;
            return;
        }
        if (result != observedPrediction && result != null && result.getSimulationContext() != null)
            updateInput(player, result.getSimulationContext(), false);
        else if (!player.cameraEntity.isSelf()) decayInput();
        if (!jumping || player.isFlying || player.isInBed || !observedSelf.actionAlive) onFootJumpDelay = 0;
        else onFootJumpDelay = result != observedPrediction && result != null && result.getInitialStartingVel() != null
                        && result.getInitialStartingVel().isJump() ? 10 : Math.max(0, onFootJumpDelay - 1);
        observedPrediction = result;
    }

    public void record(CultPlayer player) {
        int tick = player.packetStateData.acceptedClientTick;
        if (recordedTick == tick) return;
        recordedTick = tick;
        if (states.isEmpty()) begin(player, null, DesyncStatus.fromBoolean(player.onGround), List.of());
        var riding = player.compensatedEntities.getSelf().getRiding();
        long phase = player.compensatedEntities.passTickedThroughOrder();
        // ClientLevel#tickNonPassenger ticks the riding root before recursing into this passenger's rideTick.
        player.compensatedEntities.setPassTickedThroughOrder(
                player.compensatedEntities.clientTickOrder(player.compensatedEntities.getSelf()));
        try {
            // Entity#rideTick zeroes the rider and positionRider seats it either way, but LocalPlayer#tick, with its
            // applyInput, travel and pose, waits for ClientPacketListener#hasClientLoaded.
            boolean playerTicks = player.localPlayerTicks();
            if (playerTicks)
                updateInput(player, context(player, states.getFirst().move().position(), states.getFirst()), true);
            var boxes = player.compensatedEntities.ridingPositionCandidates(riding);
            // This tick's aiStep already ran: a flag it may have cleared travels both ways.
            boolean[] sprints = !player.sprintState.flag() ? NOT_SPRINTING
                    : player.sprintMaybeClearedAsPassenger ? EITHER : SPRINTING;
            // Entity#move of a later entity or block-entity pass sets the collision flags again.
            boolean latePasses = !player.compensatedWorld.lastBlockEntityPass().isEmpty()
                    || !player.compensatedEntities.shulkerPeekMoves(false).isEmpty();
            var next = new ArrayList<State>();
            JavaPassState frost = null;
            for (State prior : states) {
                List<ClientFluidTagOrder> orders = prior.order() != null ? List.of(prior.order())
                        : ClientFluidTagOrder.hasOverlap(player)
                                ? ClientFluidTagOrder.candidates(player) : Collections.singletonList(null);
                List<JavaMovementPatch> patches = Collections.singletonList(
                        player.getClientVersion() == ClientVersion.V_1_21_9 && prior.patch() == null
                                ? JavaMovementPatch.assumed(player.provenMovementPatch)
                                : prior.patch());
                for (ClientFluidTagOrder order : orders) {
                    try (var ignored = ClientFluidTagOrder.use(player, order)) {
                        for (JavaMovementPatch patch : patches) {
                            var context = context(player, prior.move().position(), prior);
                            context.setMovementPatch(patch);
                            var before = JavaPassengerTravel.beforeTick(
                                    player, context, prior.move(), prior.recorded());
                            context = context(player, before.state().position(), prior);
                            context.setMovementPatch(patch);
                            context.setMovesBeforeTravel(before.recorded());
                            for (var box : boxes) for (boolean sprint : sprints) {
                                context.setRideTickVehicleBox(box);
                                var replay = playerTicks
                                        ? JavaPassengerTravel.tick(player, context, before.state(),
                                                prior.jumpDelay(), box, movementInput, jumping, sprint)
                                        : new JavaPassengerTravel.Result(
                                                before.state().withVelocity(Vec3.ZERO), prior.jumpDelay(), null);
                                DesyncStatus hard = latePasses ? DesyncStatus.UNKNOWN
                                        : replay.hardCollision() != null ? replay.hardCollision()
                                        : prior.hardCollision();
                                Vec3 end = replay.state().position();
                                var pose = playerTicks && player.canPlayerFitWithinBlocksAndEntitiesWhen(
                                                Pose.SWIMMING, end.x, end.y, end.z)
                                        ? player.updatedPose(false, false, end.x, end.y, end.z) : prior.pose();
                                Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(riding,
                                        player.compensatedEntities.getSelf(), player, box);
                                if (frost == null && playerTicks) frost = replay.state();
                                for (var moved : JavaPassengerTravel.afterTick(
                                        player, context, replay.state(), seat, pose, before.state().position())) {
                                    var state = new State(moved.state(), replay.jumpDelay(), patch, order, pose,
                                            moved.recorded(), hard, false);
                                    if (!next.contains(state)) next.add(state);
                                }
                            }
                        }
                    }
                }
            }
            if (frost != null)
                player.compensatedEntities.getSelf().updateClientFrost(frost.position(), frost.support());
            states = List.copyOf(next);
            inFluid = states.stream().anyMatch(s -> s.move().inWater() || s.move().inLava());
            useSeats = false;
            if (!states.isEmpty()) {
                player.refreshPlayerPose(states.getFirst().pose());
                var positions = new ArrayList<Vec3>();
                for (var state : states) if (!positions.contains(state.move().position())) positions.add(state.move().position());
                player.compensatedEntities.recordRideTickSeats(positions);
            }
        } finally {
            player.compensatedEntities.setPassTickedThroughOrder(phase);
        }
    }

    private void updateInput(CultPlayer player, SimulationContext context, boolean passenger) {
        if (player.cameraEntity.isSelf()) {
            float itemUse = passenger ? 1 : context.getItemUse().legalMultiplier();
            float slow = passenger ? 1 : ClientKeyInput.movingSlowlyFactors(player, context)[0];
            movementInput = ClientKeyInput.movementInput(context, player.packetStateData.knownInput, itemUse, slow);
            jumping = player.packetStateData.knownInput.jump();
        } else decayInput();
        if (!player.compensatedEntities.getSelf().actionAlive || player.isInBed) {
            movementInput = Vec3.ZERO;
            jumping = false;
        }
    }

    private void decayInput() {
        // LocalPlayer#applyInput falls back to LivingEntity#applyInput when another entity is the camera.
        movementInput = new Vec3((float) movementInput.x * .98F, 0, (float) movementInput.z * .98F);
    }

    private static SimulationContext context(CultPlayer player, Vec3 start, State state) {
        var move = state.move();
        float travelYaw = player.xRot;
        var vehicle = player.compensatedEntities.getSelf().getRiding();
        // 26.3 Minecraft#tick calls sendChanges after positionRider; older LocalPlayer#tick reports before it.
        if (vehicle != null && vehicle.isBoat() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                && !ClientFluidQueries.clientTags(player).entities()
                        .getOrDefault("minecraft:can_turn_in_boats", List.of()).contains("minecraft:player"))
            travelYaw -= player.boatData.deltaRotationOf(vehicle);
        var context = new SimulationContext(start, start, Vec3.ZERO, player.getClientVersion(), player.trigHandler,
                player.compensatedEntities, null, travelYaw, travelYaw, player.yRot, player.yRot,
                move.onGround(), false, false, false, null, DesyncStatus.fromBoolean(player.sprintState.flag()),
                0, 0, 0, false, Vec3.ZERO, false, Vec3.ZERO, move.support(), state.pose(), player.dimensionScale);
        context.setMovementEfficiency((float) player.compensatedEntities.getSelf().movementEfficiency);
        context.setMovementPatch(state.patch());
        context.setProfileCarry(new JavaPredictionCarry(player.compensatedEntities.getSelf(), move.fallDistance(),
                List.of(new JavaPredictionCarry.State(Vec3.ZERO, move.fallDistance(), move.stuckSpeed(), state.patch(),
                        null, move.powderContact(), move.playerEyeFluidContact(), state.order()))));
        return context;
    }

    public void setMotion(Vec3 velocity) {
        var next = new ArrayList<State>(states.size());
        for (var state : states)
            next.add(new State(state.move().withVelocity(velocity), state.jumpDelay(),
                    state.patch(), state.order(), state.pose(), state.recorded(), state.hardCollision(),
                    state.eyeUnknown()));
        states = List.copyOf(next);
    }

    /** Entity#setPos replaces only the passenger's position; the next ride tick starts every state there. */
    public void setPosition(Vec3 position) {
        var next = new ArrayList<State>(states.size());
        for (var state : states) {
            var moved = new State(state.move().withPosition(position), state.jumpDelay(), state.patch(),
                    state.order(), state.pose(), state.recorded(), state.hardCollision(), state.eyeUnknown());
            if (!next.contains(moved)) next.add(moved);
        }
        states = List.copyOf(next);
    }

    /** A packet callback overwrites passenger motion without changing any ride-tick state. */
    public void setMotionY(double y) {
        states = states.stream().map(state -> new State(state.move().withVelocity(state.move().velocity().with(Direction.Axis.Y, y)),
                state.jumpDelay(), state.patch(), state.order(), state.pose(), state.recorded(),
                state.hardCollision(), state.eyeUnknown())).toList();
    }

    /** The movements the last ride tick recorded after its travel, which the next travel replays. */
    public List<JavaInsideBlockEffects.RecordedMove> recordedMoves() {
        return states.isEmpty() ? List.of() : states.getFirst().recorded();
    }

    /** The poses the kept states' Player#updatePlayerPose left. */
    public List<Pose> poses() {
        List<Pose> poses = new ArrayList<>(1);
        for (State state : states) if (!poses.contains(state.pose())) poses.add(state.pose());
        return poses;
    }

    public boolean inFluid() {
        return inFluid;
    }

    public List<Vec3> velocities() {
        useSeats = true;
        return knownMovements();
    }

    /** The passenger's delta movement between client ticks, after any velocity packet since; reading changes nothing. */
    public List<Vec3> knownMovements() {
        var result = new ArrayList<Vec3>();
        for (var state : states) if (!result.contains(state.move().velocity())) result.add(state.move().velocity());
        return result;
    }

    /** Carries exactly the stuck speed left by the callbacks, paired with that same travel's velocity and ground. */
    public JavaPredictionCarry carry(CultPlayer player, Collection<Vec3> currentVelocities) {
        var next = new ArrayList<JavaPredictionCarry.State>();
        Vec3 reported = new Vec3(player.x, player.y, player.z);
        for (var state : states) {
            var move = state.move();
            Vec3 seat = useSeats ? move.position() : reported;
            for (Vec3 velocity : useSeats ? List.of(move.velocity()) : currentVelocities) {
                var carry = new JavaPredictionCarry.State(velocity, move.fallDistance(), move.stuckSpeed(), state.patch(),
                        new JavaPredictionCarry.PistonStart(seat, move.onGround(), move.support(), move.pistonDeltas()),
                        move.powderContact(), move.playerEyeFluidContact(), state.order());
                if (!next.contains(carry)) next.add(carry);
            }
        }
        onFootJumpDelay = states.isEmpty() ? 0 : states.getFirst().jumpDelay();
        return new JavaPredictionCarry(player.compensatedEntities.getSelf(),
                next.isEmpty() ? 0 : next.getFirst().fallDistance(), next);
    }

    /**
     * Whether the on-foot sprint stop of this tick's LocalPlayer#aiStep fires for a passenger holding forward:
     * {@code horizontalCollision && !minorHorizontalCollision} from the last Entity#move, or {@code isInWater() &&
     * !isUnderWater()}. Entity#baseTick refreshed wasTouchingWater where each state stands, the seat positionRider left
     * (or where the player mounted); LocalPlayer#isUnderWater is the wasUnderwater Player#tick took before that
     * baseTick from the fluidOnEyes each state keeps. TRUE when it fires in every state, FALSE when in none, else
     * UNKNOWN.
     */
    public DesyncStatus stopsSprintingHoldingForward(CultPlayer player) {
        if (states.isEmpty()) return DesyncStatus.UNKNOWN;
        DesyncStatus verdict = null;
        for (var state : states) {
            DesyncStatus stop = state.hardCollision() == null ? DesyncStatus.UNKNOWN : state.hardCollision();
            if (stop != DesyncStatus.TRUE) {
                Vec3 feet = state.move().position();
                var context = context(player, feet, state);
                var fluids = JavaPassengerFluids.sample(player, context.getFromActualPose(), feet, Vec3.ZERO, null,
                        feet.y + context.getPose().eyeHeight * context.getScale(), false);
                if (fluids.water() && state.eyeUnknown()) stop = DesyncStatus.UNKNOWN;
                else if (fluids.water()
                        && !ClientFluidQueries.eyeContactInWater(player, state.move().playerEyeFluidContact()))
                    stop = DesyncStatus.TRUE;
            }
            if (verdict == null) verdict = stop;
            else if (verdict != stop) return DesyncStatus.UNKNOWN;
        }
        return verdict;
    }

    public DesyncStatus onGround() {
        if (states.isEmpty()) return DesyncStatus.FALSE;
        DesyncStatus ground = DesyncStatus.fromBoolean(states.getFirst().move().onGround());
        for (var state : states) ground = ground.addBoolean(state.move().onGround());
        return ground;
    }
}
