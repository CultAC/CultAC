package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionDebug;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionResult;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionTrigger;
import ac.cult.cultac.bedrock.prediction.integration.BedrockMovementEngine;
import ac.cult.cultac.bedrock.prediction.integration.BedrockProfileState;
import ac.cult.cultac.bedrock.prediction.integration.BedrockReplayAttributeEvent;
import ac.cult.cultac.bedrock.prediction.integration.BedrockSetbackJumpGuard;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVectorAdapter;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehiclePredictionState;
import ac.cult.cultac.bedrock.prediction.state.BedrockActorAttributes;
import ac.cult.cultac.bedrock.prediction.world.BedrockClimberFlags;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.bedrock.BedrockMovement;
import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.AuthoredMovementFrame;
import ac.cult.cultac.checks.impl.prediction.ClientHorizontalCollision;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionCarry;
import ac.cult.cultac.checks.impl.prediction.PredictionCommit;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.PredictionResult.Flag;
import ac.cult.cultac.checks.impl.prediction.PredictionSetbackState;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.SimulationContext.HardCollidingEntityCollision;
import ac.cult.cultac.checks.impl.prediction.SimulationContext.SpinRebound;
import ac.cult.cultac.checks.impl.prediction.checks.PredCheckRunner;
import ac.cult.cultac.checks.impl.prediction.checks.StepCollisionMemo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.pipeline.MovementEngine;
import ac.cult.cultac.checks.impl.prediction.pipeline.MovementEngines;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAiStepSprint;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAiStepSprint.SprintBlock;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaBlockEntityPass;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaCarriedDifference;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaEntityVelocityTicks;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaForwardMove;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaInsideBlockEffects;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMathRouter;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMoveCollision;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementMath;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementPatch;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPassAfterTravel;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPassState;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaRemoteBlockEntityPass;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaRootGround;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaRiddenTravel;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaRiptideRelease;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaSpinAttack;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaTravelInputs;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaUnreportedTravel;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaVehicleReport;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaVelocityRange;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaWithheldTravel;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfile;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.impl.prediction.stage.MovementModifiers;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CarriedPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ValidMovements;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldStageBuilder;
import ac.cult.cultac.checks.impl.sprint.SprintI;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.PositionListener;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.update.PositionUpdate;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.anticheat.update.RotationUpdate;
import ac.cult.cultac.utils.anticheat.update.VehiclePositionUpdate;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientFrost;
import ac.cult.cultac.utils.data.ClientPistonDeltas;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.ClientSwimState;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.HeadRotation;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.data.LastInstance;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.StuckSpeedData;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.data.packetentity.ClientMovementSpeed;
import ac.cult.cultac.utils.data.packetentity.ClientRootPaths;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.ClientBlockEntityPass;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.UnsentSlotStart;
import ac.cult.cultac.utils.lists.EvictingQueue;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.VectorUtils;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.ClientFluidTagOrder;
import ac.cult.cultac.utils.nmsutil.ClientKeyInput;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import ac.cult.cultac.utils.nmsutil.Friction;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.NextTickVelocityDeriver;
import ac.cult.cultac.utils.nmsutil.PassengerRideTick;
import ac.cult.cultac.utils.nmsutil.ReusableVelocitySet;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;
import ac.cult.cultac.utils.nmsutil.VelocityCandidates;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.Generated;
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData;
import org.jetbrains.annotations.Nullable;

public class SimulationProcessor extends CultProcessor implements PositionListener, ClientTickEndListener {
    static long computeTimeNS = 300000L;
    private static final AtomicInteger flags = new AtomicInteger(0);
    private static final MovementModifiers MOVEMENT_MODIFIERS = new MovementModifiers();
    private static final double TRAVEL_FLAG_DISTANCE_SQR = 400.0;
    /** Java clients move in doubles, so the travel that made a reported move leaves no offset above this. */
    private static final double EXPLAINED_VEHICLE_OFFSET = 1.0E-5;
    // LevelLoadTracker stops waiting after CLIENT_WAIT_TIMEOUT_MS (30 s) and LEVEL_LOAD_CLOSE_DELAY_MS (0.5 s).
    private static final int MAX_LOADING_LEVEL_TICKS = 610;
    /** Vehicle inputs by {@link #unitIndex} of strafe times three plus that of forward. */
    private static final Vec3[] UNIT_VEHICLE_INPUTS = unitVehicleInputs();

    EvictingQueue<Long> lastMovementTime = new EvictingQueue(3);
    private boolean predictingStationaryTick;
    Set<Vec3> validPlayerStartingVels = new HashSet<>();
    // The part of the carried velocity of the player, or of the root it controls, that only flagged reports explain.
    private Vec3 carriedDifference = Vec3.ZERO;
    PredictionResult lastPrediction = null;
    /** The supporting block a correction or a root's ground set after {@link #lastPrediction}; null when none did. */
    private MainSupportingBlockData supportAfterCorrection;
    /** The committed tick's LivingEntity#checkAutoSpinAttack certainly hit, so the next tick starts from the rebound. */
    private boolean certainSpinHit;
    /** The committed tick whose LivingEntity#checkAutoSpinAttack may have touched a LivingEntity. */
    private PredictionResult touchAttackTick;
    /**
     * The flags the last pass replayed between client ticks left for LocalPlayer#shouldStopRunSprinting, or null when
     * no such pass moved the local player since the last read.
     */
    private DesyncStatus hardCollisionAfterPass;

    int lastWorldEyeFluidContact = 0;
    PredCheckRunner flagger = new PredCheckRunner(this.player);
    private final TeleportGroundHold groundHold = new TeleportGroundHold(this.player);
    private final UnsentLook unsentLook = new UnsentLook();
    /** Whether the last accepted movement in a teleport's window was predicted with the sent columns. */
    private boolean preferInFlight;
    // Above the rounding of a travel that ends where it started, below any move of a falling client.
    private static final double SILENT_TRAVEL_OFFSET = 1.0E-9;
    // A tick without a position is judged by the prediction that probes it.
    private boolean judgesProbe;
    /** Whether a rejected tick's own travel took the pushes of the entities that ticked after the player. */
    private boolean rejectedTravelPushed;
    private PredictionResult lastSentLookProbe;
    DesyncStatus lastOnGround = DesyncStatus.FALSE;
    LastInstance lastFlying = new LastInstance(this.player);
    boolean lastSneaking = false;
    float lastXRot = 0.0F;
    float lastYRot = 0.0F;
    boolean lastMovementWasSetback = false;
    CarriedPush carriedPush = CarriedPush.IDENTITY;
    SimpleCollisionBox pushesWhileLoadingLevel = null;
    // Until the travel after the teleport that turned the velocity; null when the packets show the turn.
    private @Nullable KeptVelocityTurn keptVelocityTurn;
    int ticksWhileLoadingLevel = 0;
    PredictionCarry profileCarry;
    // Entity#pistonDeltas of the local player, which every block-entity pass the model commits updates.
    private ClientPistonDeltas pistonDeltas = ClientPistonDeltas.NONE;
    // From 1.21.5, Entity#movementThisTick of the actor a block-entity pass moved since its last travel, which that
    // actor's next travel's Entity#applyEffectsFromBlocks replays before its own movement.
    private PacketEntity recordedMovesActor;
    private List<JavaInsideBlockEffects.RecordedMove> recordedMoves = List.of();
    // Whether the prediction under way runs at a tick end, after the world advanced past that tick's block entities.
    private boolean predictingAtTickEnd;
    // Whether the prediction under way runs at ClientTickEndTimeout's synthetic tick end rather than a client's.
    private boolean predictingSyntheticTickEnd;
    // Whether lastPrediction ran at a synthetic tick end; read only by the cloud capture.
    private boolean lastPredictionSynthetic;
    // A tick while another entity was the camera left the client somewhere the engine could not follow; no later
    // camera tick can start from it until the client reports a position.
    private boolean cameraTravelUnknown;
    // Whether the prediction under way is judged against a position the client sent; only such a move shows its build.
    private boolean predictingReportedMove;
    // Whether a tick that sent no movement landed, and no movement has carried its onGround to the server since.
    private boolean landedUnsent;
    // PacketStateData#acceptedClientTick of the client tick whose entity moves before travel have been replayed.
    private int entityMovesTick = Integer.MIN_VALUE;
    private int debugUncertaintyTick = Integer.MIN_VALUE;
    private boolean debugUncertaintyOnTick;
    // Whether lastOnGround is false only because the last move left the client over the floor the engine landed it on.
    private boolean leftInAir;
    // The last reported move, when it ended above the floor its fall reached.
    private @Nullable MoveAboveFloor moveAboveFloor;

    /**
     * A reported move that ended above the floor its fall reached, whether it claimed the ground there, and the friction
     * LivingEntity#travelInAir leaves of its speed.
     */
    private record MoveAboveFloor(Vec3 travel, boolean claimed, double friction) {}

    /** Whether the last client tick ended with the local player a passenger. */
    private boolean rideTicked;
    /** The on-foot candidates a mount temporarily replaces before the first actual passenger tick. */
    @Nullable
    private Set<Vec3> startingVelsBeforeRide;
    // The carriedDifference of startingVelsBeforeRide.
    private Vec3 differenceBeforeRide = Vec3.ZERO;
    /** Whether a dismount after a passenger tick precedes the next prediction. */
    private boolean rideTicksSinceLastPrediction;
    /** Whether the last prediction was a Java LocalPlayer that a login or respawn has since replaced. */
    private boolean lastPredictionOfReplacedPlayer;
    /** Whether the last unpredicted tick under another camera since the last prediction left no stuck multiplier. */
    private boolean cameraTickClearedStuckSpeed;

    private final PassengerRideTick passengerRideTick = new PassengerRideTick();

    private boolean bedrockSleepingStateObserved;
    private TeleportData bedrockTeleport;
    // Whether the vehicle frame being processed takes a lerp step that drops the motion it carries.
    private boolean bedrockLerpStep;
    private PredictionSetbackState activeBedrockSetbackState;
    private final WorldStageBuilder worldStageBuilder = new WorldStageBuilder();
    private final NextTickVelocityDeriver.Scratch velocityScratch = new NextTickVelocityDeriver.Scratch();
    private final StepCollisionMemo stepCollisionMemo = new StepCollisionMemo();
    private final PredictionScratch scratch = new PredictionScratch();
    // Filled and emptied within the outermost predict call.
    private final List<ValidMovements> candidateMovements = new ArrayList<>();
    private boolean predicting;

    public SimulationProcessor(CultPlayer playerData) {
        super(playerData);
    }

    public NextTickVelocityDeriver.Scratch velocityScratch() {
        return this.velocityScratch;
    }

    public PredictionScratch scratch() {
        return this.scratch;
    }

    /** Entity#checkSupportingBlock after a move of {@code movement} that ended with the box {@code box}. */
    public ClientPistonDeltas getPistonDeltas() {
        return this.pistonDeltas;
    }

    /** Entity#pistonDeltas belong to the moved actor, including a locally controlled root. */
    public ClientPistonDeltas getPistonDeltas(PacketEntity actor) {
        return actor == this.player.compensatedEntities.getSelf()
                ? this.pistonDeltas
                : actor.blockEntityState == null ? ClientPistonDeltas.NONE : actor.blockEntityState.pistonDeltas();
    }

    /** LivingEntity#canGlide reads the ground state the last block-entity move left, before this tick's travel. */
    public boolean glideStartOnGround() {
        if (this.player.getClientVersion() == ClientVersion.V_1_21_9
                && this.profileCarry instanceof JavaPredictionCarry carry
                && carry.actor() == this.player.compensatedEntities.getSelf()
                && !carry.states().isEmpty()) {
            for (var state : carry.states()) {
                if (state.pistonStart() == null
                        ? !this.player.onGround
                        : !state.pistonStart().onGround()) return false;
            }
            return true;
        }
        return this.player.onGround;
    }

    /** A legal airborne glide command rules out an otherwise compatible patch whose piston left the player grounded. */
    public void commitAirborneGlideStart() {
        if (this.player.getClientVersion() != ClientVersion.V_1_21_9
                || !(this.profileCarry instanceof JavaPredictionCarry carry)
                || carry.actor() != this.player.compensatedEntities.getSelf()
                || carry.states().isEmpty()) return;
        var states = new ArrayList<JavaPredictionCarry.State>();
        for (var state : carry.states()) {
            if (state.pistonStart() == null
                    ? this.player.onGround
                    : state.pistonStart().onGround()) continue;
            states.add(state);
        }
        if (states.isEmpty()) return;
        this.profileCarry =
                new JavaPredictionCarry(carry.actor(), states.getFirst().fallDistance(), states);
        this.validPlayerStartingVels = new HashSet<>();
        for (var state : states) this.validPlayerStartingVels.add(state.velocity());
        var start = states.getFirst().pistonStart();
        if (start == null) return;
        this.pistonDeltas = start.pistonDeltas();
        this.lastOnGround = DesyncStatus.FALSE;
        this.player.onGround = false;
        Vec3 position = start.position();
        this.player.x = position.x;
        this.player.y = position.y;
        this.player.z = position.z;
        this.player.boundingBox =
                GetBoundingBox.getCollisionBoxForPlayer(this.player, position.x, position.y, position.z);
        this.player.packetStateData.clientSidePosition = position;
    }

    /**
     * From 26.3, the moves between this travel and its report: the Shulker#onPeekAmountChange moves of the shulkers
     * ticking after the player in ClientLevel#tickEntities, then the block-entity pass, for a movement packet the pass
     * of the tick in progress, at a tick end the one that tick end recorded. Null when none of its movers reaches where
     * the travel can end.
     */
    private ClientBlockEntityPass passAfterTravel(SimulationContext context) {
        ClientBlockEntityPass pass = (this.predictingAtTickEnd
                        ? this.player.compensatedWorld.lastBlockEntityPass()
                        : this.player.compensatedWorld.nextBlockEntityPass())
                .after(this.player.compensatedEntities.shulkerPeekMoves(false));
        if (pass.isEmpty()) return null;
        SimpleCollisionBox reach = context.getFromMaximumExtent()
                .union(context.getToMaximumExtent())
                .expand(1.0D);
        return pass.mayReach(reach) ? pass : null;
    }

    /**
     * Before 26.3 LocalPlayer#tick sends the position from the player's place in ClientLevel#tickEntities, so the
     * Shulker#onPeekAmountChange moves of the shulkers ticking after it and then the tick's block entities move the
     * player after its report and before the next tick's packets and travel.
     */
    private void applyBlockEntityPassAfterReport() {
        if (this.player.isBedrockMovement() || JavaBlockEntityPass.reportsAfterPass(this.player.getClientVersion()))
            return;
        this.replayPassBeforeTravel(
                this.player
                        .compensatedWorld
                        .lastBlockEntityPass()
                        .after(this.player.compensatedEntities.shulkerPeekMoves(false)),
                this.player.isSneaking);
    }

    /**
     * The Shulker#onPeekAmountChange moves of the shulkers ticking before the local player in ClientLevel#tickEntities,
     * which move it before the client tick's travel, from where its last report and any pass after it left it. Runs
     * once per client tick, before that tick's first prediction; Player#isSuppressingBounce still reads the last
     * tick's shift key.
     */
    public void applyEntityMovesBeforeTravel() {
        if (this.player.isBedrockMovement() || this.entityMovesTick == this.player.packetStateData.acceptedClientTick)
            return;
        this.entityMovesTick = this.player.packetStateData.acceptedClientTick;
        // handleKeybinds releases riptide before any entity ticks. Its possible outcomes must each run this pass
        // after their own lift; replaying it here would push an unlifted player before the release.
        if (this.player.packetStateData.riptideLevel > 0) return;
        this.replayPassBeforeTravel(
                ClientBlockEntityPass.EMPTY.after(this.player.compensatedEntities.shulkerPeekMoves(true)),
                this.lastSneaking);
    }

    /** The timer rejected the end of the client's tick; acceptedClientTick stays, and the next tick has its own moves. */
    public void onTickAfterRejected() {
        this.entityMovesTick = Integer.MIN_VALUE;
    }

    /**
     * Replays {@code pass} on every state the next travel may start from, and starts that travel where the pass left
     * the player. {@code sneaking} is the shift key Player#isSuppressingBounce reads during the pass.
     */
    private void replayPassBeforeTravel(ClientBlockEntityPass pass, boolean sneaking) {
        this.replayPassOnState(pass, sneaking);
        PacketEntity root = this.currentPredictionVehicle();
        if (root != null && !pass.isEmpty())
            this.player.compensatedEntities.vehicles.replayOnOtherRootStates(
                    root, () -> this.replayPassOnState(pass, sneaking));
    }

    private void replayPassOnState(ClientBlockEntityPass pass, boolean sneaking) {
        boolean simulatedBuild = this.player.loaderFluids.simulatesWithoutCurrent();
        boolean previousMath = this.player.trigHandler.isVanillaMath();
        try {
            this.replayPassBeforeTravel(pass, sneaking, simulatedBuild);
        } finally {
            this.player.trigHandler.setVanillaMath(previousMath);
            this.player.loaderFluids.restore(simulatedBuild);
        }
    }

    private void replayPassBeforeTravel(ClientBlockEntityPass pass, boolean sneaking, boolean simulatedBuild) {
        if (this.player.gamemode == GameMode.SPECTATOR
                || this.lastPrediction == null
                || this.lastPrediction.getSimulationContext() == null
                || this.lastPrediction.getSimulationContext().getWorldData() == null) return;
        if (pass.isEmpty()) return;
        SimulationContext context = this.lastPrediction.getSimulationContext();
        PacketEntity vehicle = this.currentPredictionVehicle();
        if (context.getVehicle() != vehicle
                || vehicle != null && !this.player.packetStateData.isVehicleMovementFromClientTick()) return;
        PacketEntity actor = vehicle == null ? this.player.compensatedEntities.getSelf() : vehicle;
        Vec3 position = vehicle == null
                ? new Vec3(this.player.x, this.player.y, this.player.z)
                : vehicle.clientPhysicalPosition;
        WorldData world = context.getWorldData();
        boolean onGround = this.lastOnGround == DesyncStatus.UNKNOWN
                ? this.player.onGround
                : this.lastOnGround == DesyncStatus.TRUE;
        JavaPredictionCarry carry =
                this.profileCarry instanceof JavaPredictionCarry javaCarry && javaCarry.actor() == actor
                        ? javaCarry
                        : null;
        List<JavaPredictionCarry.State> starts = new ArrayList<>();
        // A packet or a tick nobody steered can have set another velocity than the carried states hold.
        if (carry != null)
            for (var state : carry.states())
                if (this.validPlayerStartingVels.contains(state.velocity())) starts.add(state);
        boolean perState = !starts.isEmpty();
        if (!perState) {
            double fallDistance = carry == null ? actor.keptFallDistance : carry.fallDistance();
            Vec3 stuck =
                    world.getStuckSpeed() == null ? null : world.getStuckSpeed().getStuckSpeedMultiplier();
            for (Vec3 velocity : this.validPlayerStartingVels)
                starts.add(new JavaPredictionCarry.State(
                        velocity,
                        fallDistance,
                        stuck,
                        null,
                        null,
                        carry != null && carry.powderContact(),
                        world.getEyeFluidContact()));
        }
        if (starts.isEmpty()) return;
        boolean reaches = false;
        // A shulker's lid opens by each trig table's own height: a state no table left yet is shoved by both.
        boolean tables = false;
        List<JavaPredictionCarry.State> shoved = new ArrayList<>(starts.size());
        for (var state : starts) {
            Vec3 from =
                    state.pistonStart() == null ? position : state.pistonStart().position();
            SimpleCollisionBox box = vehicle == null
                    ? GetBoundingBox.getCollisionBoxForPlayer(this.player, from.x, from.y, from.z)
                    : GetBoundingBox.getPacketEntityBoundingBox(this.player, from.x, from.y, from.z, actor);
            reaches |= pass.mayReach(box);
            boolean apart = pass.readsTable(box);
            tables |= apart;
            if (state.vanillaMath() == null && apart) {
                boolean preferred = this.player.trigHandler.isPreferredVanillaMath();
                shoved.add(state.withVanillaMath(preferred));
                shoved.add(state.withVanillaMath(!preferred));
            } else shoved.add(state);
        }
        if (!reaches) return;
        if (tables) starts = shoved;
        boolean defaultMath = this.player.trigHandler.isVanillaMath();

        Boolean waterAfterTick = JavaMovementEngine.touchingWaterAfterTick(this.lastPrediction);
        Boolean lavaAfterTick = JavaMovementEngine.touchingLavaAfterTick(this.lastPrediction);
        boolean waterBeforePass = waterAfterTick == null ? world.isInWater() : waterAfterTick;
        boolean lavaBeforePass = lavaAfterTick == null ? world.isInLava() : lavaAfterTick;
        JavaBlockEntityPass.Result first = null;
        DesyncStatus passHard = null;
        boolean movedSelf = false;
        List<JavaPredictionCarry.State> after = new ArrayList<>(starts.size());
        var fluids = this.player.loaderFluids;
        fluids.watch();
        for (int index = 0; index < starts.size() * 2; index++) {
            if (index == starts.size()) {
                // No report tells the builds of a claimed mod loader apart inside the pass: the other build replays
                // it too, once checkFallDamage reached a current they disagree on.
                if (!fluids.buildsApart() || !fluids.decided()) break;
                fluids.select(!simulatedBuild);
            }
            JavaPredictionCarry.State state = starts.get(index % starts.size());
            this.player.trigHandler.setVanillaMath(state.vanillaMath() == null ? defaultMath : state.vanillaMath());
            JavaPredictionCarry.PistonStart anchored = state.pistonStart();
            var start = new JavaPassState(
                    anchored == null ? position : anchored.position(),
                    state.velocity(),
                    anchored == null ? onGround : anchored.onGround(),
                    anchored == null ? this.lastTickSupport(this.lastPrediction) : anchored.support(),
                    state.stuckSpeed(),
                    state.fallDistance(),
                    anchored == null ? this.getPistonDeltas(actor) : anchored.pistonDeltas(),
                    state.powderContact(),
                    stateFluidContact(state, true, waterBeforePass),
                    stateFluidContact(state, false, lavaBeforePass),
                    state.playerEyeFluidContact(),
                    state.sweptWater());
            boolean forks = JavaMovementPatch.forksPistonRule(
                    this.player.getClientVersion(), this.player.provenMovementPatch, state.movementPatch());
            for (int fork = 0; fork < (forks ? 2 : 1); fork++) {
                // 1.21.9's Entity#move scales a PISTON move by stuckSpeedMultiplier; 1.21.10 does not.
                JavaMovementPatch patch = fork == 0 ? state.movementPatch() : JavaMovementPatch.V_1_21_9;
                JavaBlockEntityPass.Result result;
                try (var ignored = ClientFluidTagOrder.use(this.player, state.fluidTagOrder())) {
                    result = JavaBlockEntityPass.run(
                            this.player,
                            context,
                            pass,
                            start,
                            this.player.pose,
                            sneaking,
                            context.getStart(),
                            patch);
                }
                if (first == null) {
                    first = result;
                    this.recordMoves(actor, result.recorded());
                }
                if (vehicle == null) {
                    // Each Entity#move sets the collision flags the next LocalPlayer#aiStep reads; a state the pass did
                    // not move keeps the travel's.
                    var last = result.lastMove();
                    movedSelf |= last != null;
                    DesyncStatus hard = last == null
                            ? DesyncStatus.UNKNOWN
                            : ClientHorizontalCollision.afterMove(this.lastPrediction, last.delta(), last.movement());
                    passHard = passHard == null || passHard == hard ? hard : DesyncStatus.UNKNOWN;
                }
                JavaPassState end = result.state();
                Vec3 velocity = end.velocity();
                if (state.velocity() instanceof PredVector ranged && ranged.getVelocityRange() != null) {
                    // The pass moves every velocity of a carried range: replayed from the range's corners, they bound
                    // where it leaves the rest.
                    var range = ranged.getVelocityRange();
                    var corners = new ArrayList<Vec3>(2);
                    for (Vec3 corner : List.of(
                            new Vec3(ranged.x + range.minX, ranged.y + range.minY, ranged.z + range.minZ),
                            new Vec3(ranged.x + range.maxX, ranged.y + range.maxY, ranged.z + range.maxZ))) {
                        try (var ignored = ClientFluidTagOrder.use(this.player, state.fluidTagOrder())) {
                            corners.add(JavaBlockEntityPass.run(
                                            this.player,
                                            context,
                                            pass,
                                            start.withVelocity(corner),
                                            this.player.pose,
                                            sneaking,
                                            context.getStart(),
                                            patch)
                                    .state()
                                    .velocity());
                        }
                    }
                    velocity = JavaVelocityRange.hull(
                            velocity instanceof PredVector vector ? vector.withVelocityRange(null) : velocity, corners);
                }
                // The pass falls both ends of a carried fall distance range by the same move, or resets both.
                double fallHigh = end.fallDistance() == 0 && state.fallDistance() != 0
                        ? 0
                        : state.fallDistanceMax() + end.fallDistance() - state.fallDistance();
                var next = new JavaPredictionCarry.State(
                                velocity,
                                end.fallDistance(),
                                end.stuckSpeed(),
                                patch,
                                patch == null && state.pistonStart() == null && !tables
                                        ? null
                                        : new JavaPredictionCarry.PistonStart(
                                                end.position(), end.onGround(), end.support(), end.pistonDeltas()),
                                end.powderContact(),
                                end.playerEyeFluidContact(),
                                state.fluidTagOrder(),
                                state.spinRebound())
                        .withFallDistance(end.fallDistance(), fallHigh)
                        .withVanillaMath(state.vanillaMath())
                        .withSweptWater(end.sweptWater());
                // The 1.21.9 alternative stays only where its stuck-scaled moves changed the outcome.
                if (fork == 1 && after.contains(next.withPatch(state.movementPatch()))) continue;
                if (!after.contains(next)) after.add(next);
            }
        }
        if (movedSelf) this.hardCollisionAfterPass = passHard;
        if (!first.moved() && after.equals(starts)) return;

        JavaPassState end = first.state();
        // Each Entity#move of the pass refreshed the fluids a later riptide release and pass start from.
        this.lastPrediction.setJavaReplayedPassState(end);
        if (vehicle == null) this.pistonDeltas = end.pistonDeltas();
        else {
            vehicle.blockEntityState = end;
            if (vehicle instanceof PacketEntityStrider strider) strider.commitFluidHeights(first.fluidHeights());
            vehicle.deltaMovement = end.velocity();
            vehicle.onGround = end.onGround();
            if (vehicle.isBoat() && first.boatLastYd() != null) this.player.boatData.lastYd = first.boatLastYd();
            if (first.moved())
                vehicle.applyBlockEntityMovement(
                        this.player,
                        GetBoundingBox.getPacketEntityBoundingBox(
                                this.player, end.position().x, end.position().y, end.position().z, vehicle),
                        end.position().subtract(position));
        }
        if (first.moved() && vehicle == null) {
            Vec3 moved = end.position();
            this.player.lastX = this.player.x;
            this.player.lastY = this.player.y;
            this.player.lastZ = this.player.z;
            this.player.x = moved.x;
            this.player.y = moved.y;
            this.player.z = moved.z;
            this.player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(this.player, moved.x, moved.y, moved.z);
            this.player.packetStateData.clientSidePosition = moved;
            this.lastOnGround = DesyncStatus.fromBoolean(end.onGround());
            // LocalPlayer#aiStep and its commands read the state Entity#move(PISTON) left,
            // which can differ from the grounded position packet sent before this pass.
            this.player.onGround = end.onGround();
            // The next context's support comes from the last one's world data, as Entity#checkSupportingBlock's does.
            world.setMainSupportingBlockPos(end.support());
        }
        if (first.moved() && vehicle != null) {
            this.lastOnGround = DesyncStatus.fromBoolean(end.onGround());
            this.supportAfterCorrection = null;
            world.setMainSupportingBlockPos(end.support());
        }
        this.validPlayerStartingVels = new HashSet<>(after.size());
        for (JavaPredictionCarry.State state : after) this.validPlayerStartingVels.add(state.velocity());
        if (this.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1))
            this.lastWorldEyeFluidContact = after.stream()
                    .mapToInt(JavaPredictionCarry.State::playerEyeFluidContact)
                    .reduce(0, (a, b) -> a | b);
        JavaPredictionCarry previous = carry;
        if (perState) {
            this.profileCarry =
                    new JavaPredictionCarry(carry.actor(), after.getFirst().fallDistance(), after);
        } else {
            this.profileCarry = new JavaPredictionCarry(
                    actor,
                    after.getFirst().fallDistance(),
                    List.of(),
                    after.getFirst().powderContact());
            world.setStuckSpeed(new StuckSpeedData(after.getFirst().stuckSpeed(), null));
        }
        JavaFallDistance.keepOnVehicle(this.player, this.profileCarry);
    }

    /** Late callbacks read the contact cached by the complete travel state that reached them. */
    private boolean stateFluidContact(JavaPredictionCarry.State state, boolean water, boolean fallback) {
        if (state.fluidTagOrder() == null || this.lastPrediction == null) return fallback;
        for (var prediction : this.lastPrediction.getRealities()) {
            if (prediction.getSimulationContext().getFluidTagOrder() != state.fluidTagOrder()) continue;
            Boolean touching = water
                    ? JavaMovementEngine.touchingWaterAfterTick(prediction)
                    : JavaMovementEngine.touchingLavaAfterTick(prediction);
            var world = prediction.getSimulationContext().getWorldData();
            return touching == null ? water ? world.isInWater() : world.isInLava() : touching;
        }
        return fallback;
    }

    /** Entity#checkSupportingBlock after a move that started on {@code previous}'s support. */
    public MainSupportingBlockData mainSupportingBlockAfter(
            MainSupportingBlockData previous, SimpleCollisionBox box, Vec3 movement, boolean onGround) {
        return this.worldStageBuilder.findMainSupportingBlockPos(
                player, previous, movement.x, movement.z, box, onGround);
    }

    /** The same support for a replayed move, scored against that mover's own post-move position. */
    public MainSupportingBlockData mainSupportingBlockAfter(
            MainSupportingBlockData previous,
            SimpleCollisionBox box,
            Vec3 movement,
            boolean onGround,
            Vec3 ownPosition) {
        return this.worldStageBuilder.findMainSupportingBlockPos(
                player, previous, movement.x, movement.z, box, onGround, ownPosition);
    }

    /** Entity#setOnGround(true)'s support, after {@code previous}, for the mover's box at {@code ownPosition}. */
    public MainSupportingBlockData mainSupportingBlockAfterSetOnGround(
            MainSupportingBlockData previous, SimpleCollisionBox box, Vec3 ownPosition) {
        return this.worldStageBuilder.findMainSupportingBlockPosWithoutMovement(player, previous, box, ownPosition);
    }

    public MainSupportingBlockData mainSupportingBlockAfter(SimpleCollisionBox box, Vec3 movement, boolean onGround) {
        return this.worldStageBuilder.findMainSupportingBlockPos(
                player, this.lastTickSupport(this.lastPrediction), movement.x, movement.z, box, onGround);
    }

    /**
     * The supporting block a tick after {@code lastPrediction} starts with: the one a correction accepted since the
     * player's last committed tick set, else the one that tick ended with. Null without either.
     */
    public @Nullable MainSupportingBlockData lastTickSupport(@Nullable PredictionResult lastPrediction) {
        if (this.supportAfterCorrection != null && lastPrediction == this.lastPrediction) {
            return this.supportAfterCorrection;
        }
        return lastPrediction == null
                ? null
                : lastPrediction.getSimulationContext().getWorldData().getMainSupportingBlockPos();
    }

    public StepCollisionMemo getStepCollisionMemo() {
        return this.stepCollisionMemo;
    }

    public Set<Vec3> getValidPlayerStartingVels() {
        return this.validPlayerStartingVels;
    }

    // Carry-only readers use this to avoid snapshotting the starting velocity set.
    public PredictionCarry getCurrentPredictionCarry() {
        return this.profileCarry;
    }

    /** The accepted relative teleport's echo proves which complete pre-teleport piston states it started from. */
    public void acceptRelativePistonTeleport(JavaPredictionCarry.TeleportMatch match) {
        if (!match.matched()) return;
        this.profileCarry = match.carry();
        this.validPlayerStartingVels = new HashSet<>();
        for (var state : match.carry().states()) this.validPlayerStartingVels.add(state.velocity());
    }

    public PredictionCommit getCurrentPredictionCommit() {
        return new PredictionCommit(this.profileCarry, this.validPlayerStartingVels);
    }

    public void applyInactiveBedrockAttributes(BedrockReplayAttributeEvent event) {
        if (!this.player.isBedrockMovement()) return;
        this.applyProfileCommit(
                ((BedrockReplayAttributeEvent) event.ordinary()).apply(this.getCurrentPredictionCommit()));
    }

    public void applyAcknowledgedBedrockGliding(boolean gliding) {
        if (this.player.isBedrockMovement() && this.profileCarry != null) {
            this.profileCarry = MovementEngines.requireForProfile(MovementProfiles.forPlayer(this.player))
                    .applyAcknowledgedGlidingToCarry(this.profileCarry, gliding);
        }
    }

    public void handleBedrockActorCreation(long runtimeEntityId) {
        if (!this.player.isBedrockMovement() || this.player.bedrockState == null) return;
        // Start fresh camera history before the new actor's first frame, while
        // retaining metadata already acknowledged for that actor.
        this.player.bedrockState.recordActorCreation();
        this.player.compensatedEntities.getSelf().bedrockRuntimeId = runtimeEntityId;
        this.player.compensatedEntities.getSelf().bedrockAttributes = BedrockActorAttributes.EMPTY;
        this.profileCarry = null;
        this.validPlayerStartingVels = new HashSet<>(Set.of(Vec3.ZERO));
    }

    /** Apply on the player's packet thread at the acknowledged clientbound boundary. */
    public void applyAcknowledgedBedrockMetadata(
            Float width, Float height, Boolean gliding, Boolean crawling, Boolean swimming) {
        applyAcknowledgedBedrockMetadata(width, height, gliding, crawling, swimming, null, null, null);
    }

    public void applyAcknowledgedBedrockMetadata(
            Float width,
            Float height,
            Boolean gliding,
            Boolean crawling,
            Boolean swimming,
            Boolean sneaking,
            Boolean spinning,
            Boolean sleeping) {
        applyAcknowledgedBedrockMetadata(
                width, height, gliding, crawling, swimming, sneaking, spinning, sleeping, null);
    }

    public void applyAcknowledgedBedrockMetadata(
            Float width,
            Float height,
            Boolean gliding,
            Boolean crawling,
            Boolean swimming,
            Boolean sneaking,
            Boolean spinning,
            Boolean sleeping,
            Boolean usingItem) {
        applyAcknowledgedBedrockMetadata(
                width, height, gliding, crawling, swimming, sneaking, spinning, sleeping, usingItem, null);
    }

    public void applyAcknowledgedBedrockMetadata(
            Float width,
            Float height,
            Boolean gliding,
            Boolean crawling,
            Boolean swimming,
            Boolean sneaking,
            Boolean spinning,
            Boolean sleeping,
            Boolean usingItem,
            Boolean sprinting) {
        if (!this.player.isBedrockMovement() || this.player.bedrockState == null) {
            return;
        }
        if (sprinting != null) {
            this.player.bedrockState.acknowledgedSprinting = sprinting;
            this.profileCarry =
                    BedrockMovementEngine.INSTANCE.applyAcknowledgedSprintingToCarry(this.profileCarry, sprinting);
        }
        this.player.bedrockState.applyAcknowledgedBoundingBoxMetadata(width, height);
        this.player.bedrockState.applyAcknowledgedItemUseMetadata(usingItem);
        this.player.bedrockState.applyAcknowledgedPoseMetadata(
                crawling, swimming, sneaking, spinning, sleeping, gliding);
        if (gliding != null) {
            this.applyAcknowledgedBedrockGliding(gliding);
        }
        if ((spinning != null || swimming != null || crawling != null) && this.profileCarry != null) {
            this.profileCarry = MovementEngines.requireForProfile(MovementProfiles.forPlayer(this.player))
                    .applyAcknowledgedPoseToCarry(this.profileCarry, crawling, swimming, spinning);
        }
        if (sleeping != null) {
            this.handleBedrockSleepingStateChange(sleeping);
        }
    }

    /** Apply on the player's packet thread at the acknowledged clientbound boundary. */
    public void applyAcknowledgedBedrockClimberFlags(BedrockClimberFlags flags) {
        if (!this.player.isBedrockMovement() || this.player.bedrockState == null) return;
        this.profileCarry =
                BedrockMovementEngine.INSTANCE.applyAcknowledgedClimberFlagsToCarry(this.profileCarry, flags);
    }

    /** The poses the local player's last Entity#rideTick may have left it in. */
    public List<Pose> ridePoses() {
        return this.passengerRideTick.poses();
    }

    public Set<Vec3> getLastStartingVelocitiesUsed() {
        return this.validPlayerStartingVels;
    }

    public Set<Vec3> getLastDerivedNextTickVelocities() {
        return this.validPlayerStartingVels;
    }

    public PredictionSetbackState getBedrockSetbackState() {
        if (this.activeBedrockSetbackState != null) {
            return this.activeBedrockSetbackState;
        } else {
            var vehicle = this.player.isBedrockMovement() ? BedrockVehicleControl.controlledVehicle(this.player) : null;
            if (vehicle != null && vehicle.bedrockPrediction != null) {
                return BedrockMovementEngine.INSTANCE.captureSetbackState(vehicle.bedrockPrediction.commit());
            }
            return this.player.isBedrockMovement() && this.profileCarry != null
                    ? MovementEngines.requireForProfile(MovementProfiles.forPlayer(this.player))
                            .captureSetbackState(new PredictionCommit(this.profileCarry, this.validPlayerStartingVels))
                    : null;
        }
    }

    private boolean isPassengerRotationOnlyTick(ServerboundMovePlayer packet) {
        return packet.rotationOnly()
                && (this.player.packetStateData.hasPassengerRotationThisClientTick()
                        || this.player.compensatedEntities.getSelf().inVehicle()
                        || this.player.compensatedEntities.vehicles.hasClientObservedServerVehicle()
                        || this.player.compensatedEntities.vehicles.hasClientPlayerPassengerState());
    }

    /**
     * LocalPlayer#tick waits for the level while ClientLevel ticks the other entities. Entity#rideTick runs the
     * rider's push before positionRider, so read its previous seat before the vehicle steps.
     */
    public boolean beginLoadingLevelTick() {
        var state = this.player.packetStateData;
        if (this.player.isBedrockMovement()
                || this.player.compensatedEntities.getSelf().isRemovedFromLevel()
                || this.player.localPlayerTicks()
                || state.receivedMovementThisClientTick
                || state.hasPassengerRotationThisClientTick()
                || this.player.compensatedEntities.vehicles.hasClientPlayerPassengerState()
                || this.ticksWhileLoadingLevel >= MAX_LOADING_LEVEL_TICKS) return false;
        this.ticksWhileLoadingLevel++;
        if (this.pushesWhileLoadingLevel == null) {
            this.pushesWhileLoadingLevel = new SimpleCollisionBox(0, 0, 0, 0, 0, 0);
        }
        this.worldStageBuilder.addPushesOnStandingPlayer(this.player, this.pushesWhileLoadingLevel, true);
        return true;
    }

    /** The other pushers have taken their interpolation step. No travel or friction separates the pushes. */
    public void finishLoadingLevelTick() {
        this.worldStageBuilder.addPushesOnStandingPlayer(this.player, this.pushesWhileLoadingLevel, false);
    }

    public void onPlayerTickEnd(PacketReceiveEvent event) {
        // ClientLevel no longer holds a player LocalPlayer#tickDeath removed: it travels no more, and no entity
        // pushes it and no block entity moves it.
        if (!this.player.isBedrockMovement()
                && !this.player.compensatedEntities.getSelf().isRemovedFromLevel()) {
            if (!this.player.compensatedEntities.vehicles.hasClientPlayerPassengerState()
                    && !this.player.packetStateData.hasPassengerRotationThisClientTick()) {
                if (!this.player.packetStateData.receivedMovementThisClientTick) {
                    if (this.player.localPlayerTicks()) {
                        this.applyEntityMovesBeforeTravel();
                        this.predictingAtTickEnd = true;
                        this.predictingSyntheticTickEnd = event.isSynthetic();
                        // World compensation has advanced to the completed tick. Travel and its input check
                        // still collide before Level#tickBlockEntities, including a tick with no movement packet.
                        try (var ignored = this.player.compensatedWorld.beginBlockEntityReplay(
                                this.player.compensatedWorld.lastBlockEntityPass())) {
                            Vec3 position = new Vec3(this.player.x, this.player.y, this.player.z);
                            if (this.player.cameraEntity.isSelf()) {
                                this.advanceNoPositionClientTick(position, this.player.xRot, this.player.yRot);
                                this.passengerRideTick.idleTravel(this.player, this.lastPrediction);
                            } else {
                                this.advanceCameraClientTick(position, this.player.xRot, this.player.yRot);
                            }
                        } finally {
                            this.predictingAtTickEnd = false;
                            this.predictingSyntheticTickEnd = false;
                        }
                        // ClientLevel#tickPassenger seats the player's riders after Player#updatePlayerPose.
                        this.player.compensatedEntities.reseatRidersOfSelf();
                        // Player#tick clears a spectator's onGround every tick, and LocalPlayer#sendPosition sends
                        // nothing while another entity is the camera.
                        if (this.player.gamemode == GameMode.SPECTATOR
                                && this.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
                            this.player.onGround = false;
                            this.lastOnGround = DesyncStatus.FALSE;
                        }
                    }
                }
            }
            // Entity interpolation has ticked, and even an idle tick now has its own committed prediction.
            // Recounting before that idle prediction writes the previous tick, dropping the next travel's push.
            if (this.lastPrediction != null)
                WorldStageBuilder.recountCollidingTickingAfterPlayer(this.player, this.lastPrediction);
            this.applyEntityVelocityTicksAfterReport();
            // After travel, the block entities move the local player or its locally controlled root.
            this.applyBlockEntityPassAfterReport();
        }
        if (this.player.packetStateData.flyingStopAfterTravel) {
            this.stopFlyingAfterTravel();
        }
        // Foreign entities' piston moves also follow the player's travel, including deferred idle prediction.
        if (!this.player.isBedrockMovement()) {
            this.player.compensatedEntities.fishingPulls.finishClientTick(this.player);
            this.player.compensatedWorld.finishProjectileHits();
        }
        JavaRemoteBlockEntityPass.tick(this.player);
        this.player.checkManager.getDebugHandler().onClientTickEnd(this.validPlayerStartingVels);
    }

    /**
     * Through 26.2 the report is inside LocalPlayer#tick; late rockets and boats run before the block entities. A
     * passenger's own motion feeds no travel: Entity#rideTick zeroes it, and the starting velocities are its root's.
     * The root the client moved this tick keeps what a late entity adds to its delta movement, as a 1.21.2 to 1.21.5
     * Ravager#roar does to every LivingEntity in reach.
     */
    private void applyEntityVelocityTicksAfterReport() {
        if (!JavaBlockEntityPass.reportsAfterPass(this.player.getClientVersion()))
            this.applyEntityVelocityTicks();
    }

    /**
     * The entities that ticked after the player in a tick whose end the timer rejects pushed it from where they
     * stepped to. A rejected movement's correction replaces the velocity the pushes of its tick went to.
     */
    public void pushAfterRejectedTick() {
        if (this.rejectedTravelPushed
                || this.lastPrediction == null
                || this.player.packetStateData.receivedMovementThisClientTick
                || this.player.packetStateData.hasPassengerRotationThisClientTick()
                || this.player.inVehicle()
                || this.player.compensatedEntities.vehicles.hasClientPlayerPassengerState()
                || this.player.getSetbackTeleportUtil().isPendingSetback()) return;
        WorldStageBuilder.recountCollidingTickingAfterPlayer(this.player, this.lastPrediction);
        this.applyEntityVelocityTicks();
    }

    private void applyEntityVelocityTicks() {
        if (!this.player.localPlayerTicks()
                || this.lastPrediction == null
                || !(this.profileCarry instanceof JavaPredictionCarry carry)
                || carry.states().isEmpty()) return;
        var context = this.lastPrediction.getSimulationContext();
        PacketEntity root = this.player.compensatedEntities.getSelf().inVehicle() ? context.getVehicle() : null;
        if (root == null
                ? this.player.compensatedEntities.getSelf().inVehicle()
                : root != this.currentPredictionVehicle()
                        || !this.player.packetStateData.isVehicleMovementFromClientTick()) return;
        if (carry.actor() != (root == null ? this.player.compensatedEntities.getSelf() : root)) return;
        var states = new ArrayList<JavaPredictionCarry.State>();
        Vec3 end = root == null ? new Vec3(this.player.x, this.player.y, this.player.z) : root.clientPhysicalPosition;
        var carried = carry.states();
        // A rocket reads Entity#getLookAngle with the trig table each state travelled with; untied states with the
        // committed travel's.
        for (Boolean table : new Boolean[] {null, Boolean.TRUE, Boolean.FALSE}) {
            var group = new ArrayList<JavaPredictionCarry.State>(carried.size());
            for (var state : carried) if (Objects.equals(table, state.vanillaMath())) group.add(state);
            if (group.isEmpty()) continue;
            var velocities = new ArrayList<Vec3>(group.size());
            for (var state : group) velocities.add(state.velocity());
            PredVector math = table == null
                    ? this.lastPrediction.getInitialStartingVel()
                    : new JavaMovementMath(new PredVector(Vec3.ZERO), table);
            var pushed = JavaEntityVelocityTicks.afterPlayerTick(this.player, context, math, end, velocities);
            for (int i = 0; i < group.size(); i++) {
                var state = group.get(i);
                for (Vec3 velocity : pushed.get(i)) {
                    var next = state.withVelocity(velocity);
                    if (!states.contains(next)) states.add(next);
                }
            }
        }
        if (root == null && !this.carriedDifference.equals(Vec3.ZERO)) {
            var late = JavaEntityVelocityTicks.afterPlayerTick(
                    this.player,
                    context,
                    this.lastPrediction.getInitialStartingVel(),
                    end,
                    List.of(this.carriedDifference, Vec3.ZERO));
            this.carriedDifference = late.get(0).getFirst().subtract(late.get(1).getFirst());
        }
        // No late entity reached the root: its carried states stand as its travel left them.
        if (root != null && new HashSet<>(states).equals(new HashSet<>(carry.states()))) return;
        this.profileCarry = carry.withStates(states);
        this.validPlayerStartingVels = new HashSet<>();
        for (var state : states) this.validPlayerStartingVels.add(state.velocity());
    }

    private void handleMovePlayer(ServerboundMovePlayer packet, boolean teleport) {
        if (!this.player.isBedrockMovement()) {
            ServerboundMovePlayer flying = packet;
            if (!flying.hasPosition()) {
                // A rotation-only packet answering a teleport came from the packet handler, not LocalPlayer#tick.
                if (!teleport) {
                    if (!this.isPassengerRotationOnlyTick(packet)) {
                        this.player.onGround = flying.onGround();
                        PredictionResult result = this.advanceNoPositionClientTick(
                                new Vec3(this.player.x, this.player.y, this.player.z),
                                this.player.xRot,
                                this.player.yRot);
                        boolean didFlagNoFall = result.hasFlag(NoFallPseudo.class);
                        if (didFlagNoFall || result.isGroundHeld()) {
                            Boolean desiredOnGround = result.getDesiredOnGround();
                            if (desiredOnGround != null) {
                                this.player.packetStateData.stageDesiredOnGround(desiredOnGround);
                            }

                            if (result.raises(NoFallPseudo.class) && !result.isExempt()) {
                                ((NoFallExecutor) this.player.checkManager.getListener(NoFallExecutor.class))
                                        .flag("nopos,g=" + flying.onGround());
                            }
                        }

                        if (!didFlagNoFall && !result.isGroundHeld() || result.isExempt()) {
                            this.lastOnGround = DesyncStatus.fromBoolean(flying.onGround());
                        }
                        this.stageUnsentLanding(result);
                    } else {
                        // PlayerInput precedes the passenger Rot each riding tick, even
                        // when this passenger never commits a vehicle prediction.
                        this.lastSneaking = this.player.isSneaking;
                        // Entity#rideTick runs LivingEntity#tick, and its updatingUsingItem, before the passenger Rot.
                        if (this.player.usesModernJavaItemUse()) ItemUseInventory.prepare(this.player);
                    }
                }
            }
        }
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        this.handleMovePlayer(packet, event.answersTeleport());
    }

    public void onPositionUpdate(PositionUpdate positionUpdate) {
        this.cameraTravelUnknown = false;
        if (positionUpdate.getTeleportData().isTeleport()) {
            this.handleTeleport(positionUpdate.getTeleportData());
        } else {
            boolean packetOnGround = positionUpdate.isOnGround();
            PredictionResult result;
            boolean repeatsOffFloor = this.lastPrediction != null && this.lastPrediction.isEndedOffFloor();
            this.predictingReportedMove = true;
            try {
                result = this.callPrediction(
                        positionUpdate.getTo(),
                        positionUpdate.getFrom(),
                        packetOnGround,
                        this.player.xRot,
                        this.player.yRot,
                        positionUpdate.getAuthoredMovementFrame());
            } finally {
                this.predictingReportedMove = false;
            }
            boolean didFlagNoFall = result != null
                    && !result.isExempt()
                    && (result.hasFlag(NoFallPseudo.class) || result.isGroundHeld());
            if (didFlagNoFall) {
                Boolean desiredOnGround = result.getDesiredOnGround();
                if (desiredOnGround != null) {
                    this.player.packetStateData.stageDesiredOnGround(desiredOnGround);
                    this.leftInAir = desiredOnGround
                            && result.isEndedOffFloor()
                            && !result.isUnmovedRise()
                            && !repeatsOffFloor;
                    this.lastOnGround = DesyncStatus.fromBoolean(
                            desiredOnGround ? !this.leftInAir : packetOnGround && landedByAcceptedMove(result));
                } else {
                    this.lastOnGround = DesyncStatus.fromBoolean(!positionUpdate.isOnGround());
                }
            } else {
                this.lastOnGround = DesyncStatus.fromBoolean(packetOnGround);
                // The client fell on past a floor only the engine and the server hold.
                if (result != null && !result.isExempt() && result.getDesiredOnGround() != null) {
                    this.player.packetStateData.stageDesiredOnGround(result.getDesiredOnGround());
                }
            }
            // LocalPlayer#sendPosition sends the position Entity#move left, so the client was never at one that rises
            // where no accepted move does: the move is set back.
            if (result != null && !result.isExempt() && result.isUnmovedRise()) {
                this.player.checkManager.getNoFall().executeViolationSetback();
            }
            this.stageUnsentLanding(result);
            this.moveAboveFloor = result != null
                            && !result.isExempt()
                            && (result.isEndedOffFloor() || result.isClaimedAboveFloor())
                    ? new MoveAboveFloor(
                            result.getTarget(), result.isClaimedAboveFloor(), this.frictionAboveFloor(result))
                    : null;

            this.player.onGround = packetOnGround;
        }
    }

    /** The server receives {@code packet} of a Java client. */
    public void onMovementForwarded(ServerboundMovePlayer packet) {
        this.groundHold.movementForwarded(packet);
    }

    private void handleTeleport(TeleportAcceptData teleportAcceptData) {
        this.leftInAir = false;
        this.moveAboveFloor = null;
        TeleportData teleportData = teleportAcceptData.getTeleportData();
        if (!this.player.isBedrockMovement())
            this.player.compensatedEntities.ravagerRoars.afterTeleport(
                    teleportData, this.player.compensatedEntities.getSelf());
        if (!this.player.isBedrockMovement())
            this.player.compensatedEntities.fishingPulls.afterTeleport(
                    teleportData, this.player.compensatedEntities.getSelf());
        PredictionResult result =
                new PredictionResult(this.player, null, null, null, teleportData, new ArrayList(), new ArrayList());
        result.setTeleport(true);
        if (!this.player.isBedrockMovement() && !this.player.compensatedEntities.getSelf().inVehicle()) {
            this.groundHold.teleportAccepted(teleportData, this.lastOnGround);
        } else {
            this.groundHold.reset();
        }
        Vec3 position = teleportData.getLocation();
        this.player.boundingBox =
                GetBoundingBox.getCollisionBoxForPlayer(this.player, position.x, position.y, position.z);
        if (!this.player.compensatedEntities.getSelf().inVehicle()) {
            this.carriedPush = this.carriedPush.after(teleportData);
            this.keptVelocityTurn = this.player.isBedrockMovement() ? null : KeptVelocityTurn.of(teleportData);
            if (this.pushesWhileLoadingLevel != null) {
                this.pushesWhileLoadingLevel = inheritedRange(teleportData, this.pushesWhileLoadingLevel);
                if (this.pushesWhileLoadingLevel == null) this.ticksWhileLoadingLevel = 0;
            }
            this.carriedDifference = teleportData.transformInheritedVelocity(this.carriedDifference);
            Set<Vec3> existingVectors = this.validPlayerStartingVels;
            this.validPlayerStartingVels = new HashSet<>();

            for (Vec3 vector : existingVectors) {
                this.validPlayerStartingVels.add(
                        this.player.isBedrockMovement() ? Vec3.ZERO : teleportData.applyToVelocity(vector));
            }

            if (!this.player.isBedrockMovement()
                    && this.profileCarry instanceof JavaPredictionCarry carry
                    && carry.actor() == this.player.compensatedEntities.getSelf()) {
                this.profileCarry = carry.afterTeleport(teleportData);
            }
            // Entity#teleportSetPosition clears the movements recorded since the last travel.
            if (this.recordedMovesActor == this.player.compensatedEntities.getSelf()) this.clearRecordedMoves();

            if (!teleportData.isRelativeDeltaX()
                    && !teleportData.isRelativeDeltaY()
                    && !teleportData.isRelativeDeltaZ()) {
                this.lastFlying.setRaw(20);
            }
        }

        PredictionCommit teleportCommit = null;
        if (this.player.isBedrockMovement()) {
            teleportCommit = MovementEngines.requireForProfile(MovementProfiles.forPlayer(this.player))
                    .applyTeleportToCarry(this.profileCarry, teleportData);
        }

        this.callPredictionEndListeners(result, teleportCommit);
        Boolean sentOnGround = teleportData.getSentOnGround();
        if (sentOnGround != null && !this.player.compensatedEntities.getSelf().inVehicle()) {
            // The correction's bundle ends with two ClientPacketListener#handleTeleportEntity calls on the player. The
            // hop away clears the supporting block; the hop back's Entity#setOnGround runs
            // Entity#checkSupportingBlock(onGround, null) at this position. The client's next tick starts from
            // exactly that ground and supporting block, not from the movement the correction rejected. A later
            // server teleport may have replaced the correction as the required one, but its player_position leaves
            // the ground alone, so the ground comes from the teleport answered here. A passenger's lastOnGround is
            // its vehicle's, which the bundle does not touch.
            // Minecraft#handleKeybinds reads the same Entity#onGround before that tick: Player#getDestroySpeed divides
            // by five off the ground.
            boolean onGround = sentOnGround;
            this.lastOnGround = DesyncStatus.fromBoolean(onGround);
            this.player.packetStateData.packetPlayerOnGround = onGround;
            this.supportAfterCorrection = this.worldStageBuilder.findMainSupportingBlockPos(
                    this.player,
                    null,
                    0.0D,
                    0.0D,
                    GetBoundingBox.getPlayerBoundingBox(this.player, position.x, position.y, position.z),
                    onGround);
        }
        // A Geyser or GFP teleport's answer can follow the actual Cult setback
        // before any Bedrock travel. It must not consume that setback's guard.
        if (!this.player.isBedrockMovement()
                || teleportAcceptData.getSetback() != null
                || teleportData.mayCompleteCultSetback()) {
            this.lastMovementWasSetback = teleportAcceptData.getSetback() != null
                    && !teleportAcceptData.getSetback().isPlugin();
        }
        this.certainSpinHit = false;
        this.player.riptideSpinCertain = false;

        if (this.player.isBedrockMovement()) {
            if (teleportCommit != null) {
                this.applyProfileCommit(teleportCommit);
            } else {
                this.profileCarry = null;
            }
        }
    }

    public void applyAcceptedBedrockTeleport(TeleportAcceptData teleportAcceptData) {
        if (teleportAcceptData != null
                && teleportAcceptData.isTeleport()
                && teleportAcceptData.getTeleportData() != null) {
            this.player.bedrockState.movementCorrections.clear();
            this.handleTeleport(teleportAcceptData);
            TeleportData teleport = teleportAcceptData.getTeleportData();
            this.commitPlayerPosition(teleport.getLocation());
        }
    }

    /**
     * The client puts its actor at a dimension change's position, at rest, as it starts that change's loading screen.
     * Its ticks stay there until it takes the teleport that follows the change.
     */
    public void applyBedrockDimensionChange(Vec3 wireFeetPosition) {
        BedrockCoordinateFrame frame =
                this.player.getSetbackTeleportUtil().bedrockTeleports().getActiveBedrockCoordinateFrame();
        TeleportData placement = new TeleportData(
                frame.toWorld(wireFeetPosition),
                new RelativeFlag(0),
                Vec3.ZERO,
                this.player.lastTransactionReceived.get(),
                0);
        placement.setPositionOnly(true);
        placement.setBedrockCoordinateFrame(frame);
        placement.setBedrockDimensionChange(true);
        TeleportAcceptData accepted = new TeleportAcceptData();
        accepted.setTeleport(true);
        accepted.setTeleportData(placement);
        this.applyAcceptedBedrockTeleport(accepted);
    }

    /** What a root's next travel starts from beside the root's own fields; see {@link ClientRootPaths}. */
    public record RootStart(
            Set<Vec3> velocities,
            Vec3 difference,
            DesyncStatus onGround,
            MainSupportingBlockData support,
            PredictionCarry carry,
            @Nullable PredictionResult last,
            @Nullable PassEnd pass) {}

    /** What a replayed pass of the block entities or of opening shulkers writes beside the root's own fields. */
    private record PassEnd(
            @Nullable JavaPassState state,
            MainSupportingBlockData support,
            StuckSpeedData stuckSpeed,
            int playerEyeFluidContact,
            PacketEntity movedActor,
            List<JavaInsideBlockEffects.RecordedMove> moves) {}

    public RootStart captureRootStart() {
        PassEnd pass = null;
        if (this.lastPrediction != null
                && this.lastPrediction.getSimulationContext() != null
                && this.lastPrediction.getSimulationContext().getWorldData() != null) {
            WorldData world = this.lastPrediction.getSimulationContext().getWorldData();
            pass = new PassEnd(
                    this.lastPrediction.getJavaReplayedPassState(),
                    world.getMainSupportingBlockPos(),
                    world.getStuckSpeed(),
                    this.lastWorldEyeFluidContact,
                    this.recordedMovesActor,
                    this.recordedMoves);
        }
        return new RootStart(
                Set.copyOf(this.validPlayerStartingVels),
                this.carriedDifference,
                this.lastOnGround,
                this.supportAfterCorrection,
                this.profileCarry,
                this.lastPrediction,
                pass);
    }

    public void restoreRootStart(RootStart start) {
        this.validPlayerStartingVels = new HashSet<>(start.velocities());
        this.carriedDifference = start.difference();
        this.lastOnGround = start.onGround();
        this.supportAfterCorrection = start.support();
        this.profileCarry = start.carry();
        this.lastPrediction = start.last();
        PassEnd pass = start.pass();
        if (pass == null) return;
        WorldData world = this.lastPrediction.getSimulationContext().getWorldData();
        this.lastPrediction.setJavaReplayedPassState(pass.state());
        world.setMainSupportingBlockPos(pass.support());
        world.setStuckSpeed(pass.stuckSpeed());
        this.lastWorldEyeFluidContact = pass.playerEyeFluidContact();
        this.recordedMovesActor = pass.movedActor();
        this.recordedMoves = pass.moves();
    }

    /** The travel of the controlled root's tick from {@code from} against its reported move to {@code to}, not committed. */
    public PredictionResult probeVehicleMove(Vec3 from, Vec3 to, float xRot, float yRot) {
        this.judgesProbe = true;
        try {
            return this.callPrediction(
                    to.subtract(from), from, to, true, xRot, yRot, null, MovementProfiles.forPlayer(this.player));
        } finally {
            this.judgesProbe = false;
        }
    }

    /**
     * Whether {@code probe} makes exactly the move and the ground the root reported, without the room a withheld position
     * leaves: ServerboundMoveVehiclePacket reports every tick.
     */
    public boolean explainsVehicleMove(PredictionResult probe, boolean onGround) {
        double offset = probe.getOffset();
        if (probe.getJavaReportedMovement() == null
                && probe.getLegacyLikePredictionVector() instanceof PredVector travel
                && travel.hasReason(ValidMovements.WITHHELD_POSITION_REASON))
            offset = travel.vectorBeforeFirstReason(ValidMovements.WITHHELD_POSITION_REASON)
                    .distanceTo(probe.getTarget());
        if (offset >= EXPLAINED_VEHICLE_OFFSET) return false;
        Boolean ground = this.player.packetStateData.vehicleMovementOnGroundPresent
                ? JavaRootGround.after(this.player, probe)
                : null;
        return ground == null || ground == onGround;
    }

    /** What the root's next travel starts from after {@code probe}'s travel. */
    public void commitProbe(PredictionResult probe, Vec3 diff, boolean onGround) {
        this.showWorldOf(probe);
        try {
            PredictionCommit commit = MovementEngines.requireForProfile(MovementProfiles.forPlayer(this.player))
                    .commitNextTick(this.player, probe, this.lastPrediction, diff, this.profileCarry);
            this.carriedDifference = JavaMovementEngine.carriedDifference(
                    this.player, probe, this.lastPrediction, this.carriedDifference(probe));
            this.validPlayerStartingVels = new HashSet<>(commit.startingVelocities());
            this.profileCarry = commit.carry();
            this.commitPassAfterTravel(probe);
        } finally {
            this.showPacketWorld();
        }
        this.lastPrediction = probe;
        this.lastOnGround = DesyncStatus.fromBoolean(onGround);
        this.supportAfterCorrection = onGround ? null : new MainSupportingBlockData(null, false);
    }

    /** A passive root's movement packet can overwrite ground before its rider takes control again. */
    public void applyVehiclePacketGround(PacketEntity vehicle, boolean ground) {
        if (this.player.isBedrockMovement() || this.currentPredictionVehicle() != vehicle) return;
        if (this.lastPrediction != null
                && this.lastPrediction.getSimulationContext() != null
                && this.lastPrediction.getSimulationContext().getVehicle() == vehicle) {
            this.lastOnGround = DesyncStatus.fromBoolean(ground);
            this.supportAfterCorrection = this.supportAfterPacketGround(vehicle, ground);
        }
        if (this.profileCarry instanceof JavaPredictionCarry carry && carry.actor() == vehicle)
            this.profileCarry = carry.withPacketGround(ground);
    }

    /** Entity#setOnGroundWithMovement's checkSupportingBlock empties the supporting block of a root it leaves off the ground. */
    public void leaveSupport() {
        this.supportAfterCorrection = new MainSupportingBlockData(null, false);
    }

    /**
     * The onGround a corrected root's next travel starts with. The supporting block of a withheld tick belongs to the
     * place that tick ended at, not to the corrected one.
     */
    public void setCorrectedRootGround(boolean ground) {
        this.setLastOnGround(DesyncStatus.fromBoolean(ground));
        if (!ground) this.leaveSupport();
        else if (this.supportAfterCorrection != null && this.supportAfterCorrection.getBlockPos() == null)
            this.supportAfterCorrection = null;
    }

    /** Entity#setOnGround's checkSupportingBlock(ground, null) at the position the packet handler left {@code vehicle}. */
    private MainSupportingBlockData supportAfterPacketGround(PacketEntity vehicle, boolean ground) {
        MainSupportingBlockData previous = this.lastTickSupport(this.lastPrediction);
        Vec3 position = vehicle.clientPhysicalPosition;
        if (!ground) return new MainSupportingBlockData(null, false);
        if (previous == null || position == null) return previous;
        return this.worldStageBuilder.findMainSupportingBlockPosWithoutMovement(
                this.player,
                previous,
                GetBoundingBox.getPacketEntityBoundingBox(
                        this.player, position.x, position.y, position.z, vehicle),
                position);
    }

    public PredictionResult onVehiclePositionUpdate(VehiclePositionUpdate positionUpdate) {
        if (!this.player.isBedrockMovement() && !positionUpdate.isHasOnGround()) {
            PacketEntity vehicle = this.currentPredictionVehicle();
            if (vehicle != null
                    && (this.lastPrediction == null
                            || this.lastPrediction.getSimulationContext().getVehicle() != vehicle)) {
                this.lastOnGround = DesyncStatus.fromBoolean(vehicle.onGround);
            }
        }

        PredictionResult result;
        this.predictingReportedMove = positionUpdate.isReported();
        try {
            result = this.callPrediction(
                    positionUpdate.getTo(),
                    positionUpdate.getFrom(),
                    positionUpdate.isOnGround(),
                    positionUpdate.getXRot(),
                    positionUpdate.getYRot());
        } finally {
            this.predictingReportedMove = false;
        }
        if (positionUpdate.isHasOnGround()) {
            boolean ground = positionUpdate.isOnGround();
            if (result != null
                    && !result.isExempt()
                    && result.hasFlag(NoFallPseudo.class)
                    && result.getDesiredOnGround() != null) {
                // The root's own move set its ground, and the server applies the same one.
                ground = result.getDesiredOnGround();
                this.player.packetStateData.stageDesiredOnGround(ground);
            }
            this.lastOnGround = DesyncStatus.fromBoolean(ground);
        }

        return result;
    }

    // The client tick of the last Bedrock input, whether the player has died since one arrived, and whether a
    // dolphin was in its reach as it died.
    private long lastBedrockClientTick = -1L;
    private boolean bedrockDiedSinceInput;
    private boolean bedrockDolphinNearAtDeath;

    /** The client handled its own death: it sends no input until it respawns, while its ticks run on. */
    public void markBedrockDeath() {
        this.bedrockDiedSinceInput = true;
        this.bedrockDolphinNearAtDeath = this.profileCarry != null
                && MovementEngines.requireForProfile(MovementProfiles.forPlayer(this.player))
                        .dolphinNearCarry(this.player, this.profileCarry);
    }

    /**
     * An input of client tick {@code clientTick} arrived. The first one after a death ages the carry over the
     * ticks the client sent none for.
     */
    public void observeBedrockClientTick(long clientTick) {
        long unsent = this.lastBedrockClientTick < 0L ? 0L : clientTick - this.lastBedrockClientTick - 1L;
        this.lastBedrockClientTick = clientTick;
        if (!this.bedrockDiedSinceInput) return;
        if (unsent <= 0L) {
            // An input sent before the client handled the death; one after a respawn without a gap ends the wait.
            if (!this.player.compensatedEntities.getSelf().isDead) this.bedrockDiedSinceInput = false;
            return;
        }
        this.bedrockDiedSinceInput = false;
        if (this.profileCarry != null) {
            this.profileCarry = MovementEngines.requireForProfile(MovementProfiles.forPlayer(this.player))
                    .applyUnsentTicksToCarry(this.profileCarry, unsent, this.bedrockDolphinNearAtDeath);
        }
    }

    @Nullable
    public PredictionResult processBedrockAuthInputFrame(
            BedrockAuthInputFrame frame, BedrockPredictionTrigger trigger) {
        return processBedrockAuthInputFrame(frame, trigger, null);
    }

    public PredictionResult processBedrockAuthInputFrame(
            BedrockAuthInputFrame frame, BedrockPredictionTrigger trigger, @Nullable TeleportData acceptedTeleport) {
        this.bedrockTeleport = acceptedTeleport;
        try {
            return processBedrockAuthInputTick(frame, trigger);
        } finally {
            this.bedrockTeleport = null;
        }
    }

    private PredictionResult processBedrockAuthInputTick(
            BedrockAuthInputFrame frame, BedrockPredictionTrigger trigger) {
        if (!this.player.isBedrockMovement() || this.player.bedrockState == null || frame == null) {
            return null;
        }
        var vehicle = BedrockVehicleControl.controlledVehicle(this.player);
        if (!frame.hasRawInputFlag(PlayerAuthInputData.IN_CLIENT_PREDICTED_IN_VEHICLE))
            this.player.bedrockState.predictedVehicle = null;
        this.player.bedrockState.tickRidingJump(frame, vehicle instanceof PacketEntityHorse);
        if (vehicle != null) {
            if (!BedrockVehicleControl.matches(frame, vehicle)) {
                this.player.packetStateData.bedrockTranslatedMovement.reject();
                return null;
            }
            return this.processBedrockVehicleFrame(frame, trigger, vehicle);
        }
        if (this.player.compensatedEntities.vehicles.hasPlayerPassengerState()) {
            // A mount may be pending on the compensated timeline. Reject vehicle movement
            // until control is established, including unmapped or unsupported vehicle IDs.
            if (frame.getPredictedVehicleId() != null && frame.getPredictedVehicleId() != -1L
                    || frame.hasRawInputFlag(PlayerAuthInputData.IN_CLIENT_PREDICTED_IN_VEHICLE)) {
                this.player.packetStateData.bedrockTranslatedMovement.reject();
            } else if (this.player.compensatedEntities.getSelf().getRiding() != null) {
                this.recordProcessedBedrockAuthInputFrame(frame, trigger);
                this.advanceBedrockPassenger(frame, this.player.compensatedEntities.getSelf().clientPhysicalPosition);
            }
            return null;
        }
        if (frame.getPredictedVehicleId() != null && frame.getPredictedVehicleId() != -1L) {
            this.player.packetStateData.bedrockTranslatedMovement.reject();
            return null;
        }
        if (this.bedrockSleepingStateObserved) {
            this.recordProcessedBedrockAuthInputFrame(frame, trigger);
            this.applyBedrockImmobileState(frame);
            return null;
        } else {
            return this.processAuthoredInputFrame(frame, trigger);
        }
    }

    private PredictionResult processBedrockVehicleFrame(
            BedrockAuthInputFrame frame, BedrockPredictionTrigger trigger, PacketEntity vehicle) {
        PredictionCommit riderCarry = this.getCurrentPredictionCommit();
        PredictionResult riderPrediction = this.lastPrediction;
        DesyncStatus riderGround = this.lastOnGround;
        boolean riderOnGround = this.player.onGround;
        PredictionResult vehicleResult = null;
        if (this.player.bedrockState.predictedVehicle != vehicle) {
            this.player.bedrockState.predictedVehicle = vehicle;
            this.bedrockLerpStep = BedrockVehiclePredictionState.beginClientPrediction(this.player, vehicle);
        }
        try {
            var previous = vehicle.bedrockPrediction;
            this.applyProfileCommit(
                    previous == null ? new PredictionCommit(null, Set.of(vehicle.deltaMovement)) : previous.commit());
            this.lastPrediction = previous == null ? null : previous.previousPrediction();
            this.lastOnGround = DesyncStatus.fromBoolean(vehicle.onGround);
            this.player.onGround = vehicle.onGround;
            PredictionResult result = this.processAuthoredInputFrame(frame, trigger);
            vehicleResult = result;
            PredictionCommit commit = this.getCurrentPredictionCommit();
            vehicle.bedrockPrediction = new BedrockVehiclePredictionState(commit, this.lastPrediction);
            return result;
        } finally {
            this.applyProfileCommit(riderCarry);
            this.lastPrediction = riderPrediction;
            this.lastOnGround = riderGround;
            this.player.onGround = riderOnGround;
            this.bedrockLerpStep = false;
            if (vehicleResult != null) {
                this.advanceBedrockPassenger(frame, vehicleResult);
            }
        }
    }

    private void advanceBedrockPassenger(BedrockAuthInputFrame frame, PredictionResult result) {
        BedrockPredictionResult vehicle = result.getProfileResult(BedrockPredictionResult.class);
        if (vehicle == null || vehicle.movementResult() == null) return;
        Vec3 position = BedrockVehiclePredictionState.passengerPosition(vehicle);
        this.advanceBedrockPassenger(frame, position);
    }

    private void advanceBedrockPassenger(BedrockAuthInputFrame frame, Vec3 position) {
        MovementProfile profile = MovementProfiles.forPlayer(this.player);
        SimulationContext context = this.createSimulationContext(
                this.player,
                this.lastPrediction,
                Vec3.ZERO,
                position,
                position,
                false,
                frame.getYaw(),
                frame.getPitch(),
                frame,
                profile,
                false,
                null,
                null);
        this.applyProfileCommit(
                BedrockMovementEngine.INSTANCE.advancePassenger(this.player, this.profileCarry, context));
        this.commitAuthoredInputPlayerState(frame, position, frame.getYaw(), frame.getPitch());
    }

    public void handleBedrockSleepingStateChange(boolean sleeping) {
        if (this.player.isBedrockMovement() && this.bedrockSleepingStateObserved != sleeping) {
            this.bedrockSleepingStateObserved = sleeping;
            this.player.bedrockState.movementCorrections.clear();
            this.player.bedrockState.applyAcknowledgedPoseMetadata(null, null, null, null, sleeping);
            if (sleeping) {
                this.player.packetStateData.bedrockTranslatedMovement.clear();
                this.applyBedrockImmobileState(null);
            }
            // Sleep changes the travel gate, not the already ordered actor actions.
        }
    }

    public boolean isBedrockSleepingStateObserved() {
        return this.bedrockSleepingStateObserved;
    }

    private void applyBedrockImmobileState(@Nullable BedrockAuthInputFrame frame) {
        MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
        SimulationContext context = null;
        if (frame != null) {
            Vec3 unchangedPosition = movementProfile.authoredPredictionStart(
                    this.player, frame, new Vec3(this.player.x, this.player.y, this.player.z), this.profileCarry);
            float xRot = frame.hasRotation() ? frame.getYaw() : this.player.xRot;
            float yRot = frame.hasRotation() ? frame.getPitch() : this.player.yRot;
            context = this.createSimulationContext(
                    this.player,
                    this.lastPrediction,
                    Vec3.ZERO,
                    unchangedPosition,
                    unchangedPosition,
                    false,
                    xRot,
                    yRot,
                    frame,
                    movementProfile,
                    false);
        }

        PredictionCommit immobileCommit = MovementEngines.requireForProfile(movementProfile)
                .applyImmobileStateToCarry(this.player, this.profileCarry, frame, context);
        if (immobileCommit == null) {
            this.validPlayerStartingVels.clear();
            this.validPlayerStartingVels.add(Vec3.ZERO);
        } else {
            this.applyProfileCommit(immobileCommit);
        }
    }

    @Nullable
    private PredictionResult processAuthoredInputFrame(AuthoredMovementFrame frame, BedrockPredictionTrigger trigger) {
        if (frame == null) {
            return null;
        }

        Vec3 currentPosition = frame.getPosition();
        if (currentPosition == null) {
            return null;
        }

        this.recordProcessedBedrockAuthInputFrame(frame, trigger);
        MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
        var horse = this.player.isBedrockMovement() ? BedrockVehicleControl.controlledVehicle(this.player) : null;
        if (frame instanceof BedrockAuthInputFrame bedrockFrame) {
            PredictionCommit current = this.getCurrentPredictionCommit();
            PredictionCommit replayed =
                    this.player.bedrockState.movementCorrections.prepareFrame(this.player, bedrockFrame, current);
            if (replayed != current) {
                this.applyProfileCommit(replayed);
                this.lastPrediction = null;
                var state = BedrockProfileState.previousState(replayed.carry());
                if (state != null) {
                    this.lastOnGround = DesyncStatus.fromBoolean(state.movementGrounded());
                    this.player.onGround = state.movementGrounded();
                    if (horse != null) BedrockVehiclePredictionState.commitTransform(horse, replayed.carry());
                    else this.commitPlayerPosition(BedrockVectorAdapter.toJava(state.physicalFeetPosition()));
                }
            }
        }
        Vec3 previousPosition = movementProfile.authoredPredictionStart(
                this.player,
                frame,
                horse != null ? horse.clientPhysicalPosition : new Vec3(this.player.x, this.player.y, this.player.z),
                this.profileCarry);
        if (frame instanceof BedrockAuthInputFrame) {
            previousPosition = this.player.bedrockState.movementCorrections.predictionStart(previousPosition);
        }
        boolean onGround = this.player.onGround;
        float xRot = frame.hasRotation() ? frame.getYaw() : this.player.xRot;
        float yRot = frame.hasRotation() ? frame.getPitch() : this.player.yRot;
        PredictionResult result = frame instanceof BedrockAuthInputFrame bedrock
                ? this.simulateBedrockTick(currentPosition, previousPosition, xRot, yRot, bedrock, movementProfile)
                : this.callPrediction(currentPosition, previousPosition, onGround, xRot, yRot, frame);
        if (result != null
                && (!this.player.isBedrockMovement()
                        || this.bedrockTeleport != null
                        || !this.player
                                .getSetbackTeleportUtil()
                                .bedrockTeleports()
                                .mustAcknowledgeBedrockTransportTeleport())) {
            var simulated = BedrockProfileState.previousState(this.profileCarry);
            if (simulated != null) currentPosition = BedrockVectorAdapter.toJava(simulated.physicalFeetPosition());
            boolean canonicalGround = canonicalBedrockGround(result, onGround);
            this.lastOnGround = DesyncStatus.fromBoolean(canonicalGround);
            this.player.onGround = canonicalGround;
            if (horse != null) {
                BedrockVehiclePredictionState.commitTransform(horse, this.profileCarry);
            } else {
                this.commitAuthoredInputPlayerState(frame, currentPosition, xRot, yRot);
            }
        }

        return result;
    }

    private PredictionResult simulateBedrockTick(
            Vec3 observed, Vec3 start, float yaw, float pitch, BedrockAuthInputFrame frame, MovementProfile profile) {
        boolean pendingTeleport = this.bedrockTeleport == null
                && this.player.getSetbackTeleportUtil().bedrockTeleports().mustAcknowledgeBedrockTransportTeleport();
        PredictionResult result = this.getPredictionResult(
                this.player,
                this.validPlayerStartingVels,
                this.lastPrediction,
                observed.subtract(start),
                start,
                observed,
                false,
                yaw,
                pitch,
                frame,
                profile);
        if (!pendingTeleport && this.isMovementModeExempt(profile, result.getSimulationContext())) {
            result.exempt();
        }
        PredictionCommit commit = this.prepareBedrockCommit(result, observed.subtract(start), profile);
        if (commit == null || BedrockProfileState.previousState(commit.carry()) == null) {
            this.player.packetStateData.bedrockTranslatedMovement.reject();
            return null;
        }
        if (pendingTeleport) {
            this.applyProfileCommit(commit);
            this.player.bedrockState.movementCorrections.record(
                    this.player, frame, result.getSimulationContext().getVehicle(), result, commit);
            this.player.packetStateData.bedrockTranslatedMovement.reject();
            return null;
        }
        result.getSimulationContext()
                .setEnd(BedrockVectorAdapter.toJava(
                        BedrockProfileState.previousState(commit.carry()).physicalFeetPosition()));
        this.handlePossibleRealities(result);
        boolean verbose = profile.shouldCreateVerboseLog(this.player, result);
        boolean flagged = !result.isExempt() && result.hasEffectiveFlags();
        if (flagged || verbose || BedrockPredictionDebug.shouldRecordMovementDebug(this.player, result)) {
            result.setIdentifier(nextDebugIdentifier());
            result.setProfileVerboseLog(verbose);
        }
        this.callPredictionEndListeners(result, commit);
        // A flagged frame is corrected to the engine's own state, so its claim draws the model nowhere.
        // An observe-only server sends no correction, so there the model goes on from what the client reports.
        PredictionCommit reconciledCommit;
        if (this.bedrockTeleport == null
                && this.player
                        .getSetbackTeleportUtil()
                        .bedrockTeleports()
                        .mustAcknowledgeBedrockTransportTeleport()) {
            reconciledCommit = commit;
        } else if (flagged) {
            reconciledCommit = this.player.isObserveOnly()
                    ? BedrockMovementEngine.INSTANCE.followReportedMovement(commit, frame)
                    : commit;
        } else {
            reconciledCommit = BedrockMovementEngine.INSTANCE.reconcileCommittedPosition(
                    commit,
                    frame.getPosition(),
                    CultAPI.INSTANCE.getConfigManager().getBedrockMovementPositionReconciliationStep());
        }
        this.commitPredictionState(result, observed, observed.subtract(start), yaw, pitch, profile, reconciledCommit);
        this.player.bedrockState.movementCorrections.record(
                this.player, frame, result.getSimulationContext().getVehicle(), result, reconciledCommit);
        return result;
    }

    private static boolean canonicalBedrockGround(PredictionResult result, boolean fallback) {
        BedrockPredictionResult bedrockResult =
                (BedrockPredictionResult) result.getProfileResult(BedrockPredictionResult.class);
        return bedrockResult != null && bedrockResult.nextTickBaseState() != null
                ? bedrockResult.nextTickBaseState().movementGrounded()
                : fallback;
    }

    private void recordProcessedBedrockAuthInputFrame(AuthoredMovementFrame frame, BedrockPredictionTrigger trigger) {
        if (this.player.bedrockState != null && frame instanceof BedrockAuthInputFrame bedrockFrame) {
            this.player.bedrockState.recordProcessedAuthInputFrame(bedrockFrame, trigger);
        }
    }

    private void commitAuthoredInputPlayerState(AuthoredMovementFrame frame, Vec3 position, float xRot, float yRot) {
        this.commitPlayerPosition(position);
        if (frame.hasRotation()) {
            HeadRotation from = new HeadRotation(this.player.xRot, this.player.yRot);
            if (this.player.xRot != xRot || this.player.yRot != yRot) {
                this.player.lastTickXRot = this.player.xRot;
                this.player.lastTickYRot = this.player.yRot;
            }

            this.player.xRot = xRot;
            this.player.yRot = yRot;
            RotationUpdate update = new RotationUpdate(
                    from,
                    new HeadRotation(this.player.xRot, this.player.yRot),
                    this.player.xRot - from.yaw(),
                    this.player.yRot - from.pitch());
            if (update.getDeltaXRot() != 0 || update.getDeltaYRot() != 0) {
                this.player.lastRotated = System.currentTimeMillis();
            }
            this.player.checkManager.onRotationUpdate(update);
        }
    }

    private void commitPlayerPosition(Vec3 position) {
        Vec3 clampedPosition = VectorUtils.clampVector(position);
        this.player.lastX = this.player.x;
        this.player.lastY = this.player.y;
        this.player.lastZ = this.player.z;
        this.player.x = clampedPosition.x;
        this.player.y = clampedPosition.y;
        this.player.z = clampedPosition.z;
        this.player.packetStateData.clientSidePosition = clampedPosition;
    }

    private boolean movementStartOnGround(boolean packetOnGround) {
        PacketEntity vehicle = this.player.compensatedEntities.vehicles.getVelocityMovementVehicle();
        if (vehicle == null) {
            return packetOnGround;
        } else if (this.player.packetStateData.isVehicleMovementFromClientTick()) {
            return this.player.packetStateData.vehicleMovementOnGroundPresent
                    ? this.player.packetStateData.vehicleMovementStartOnGround
                    : this.lastOnGround.determineOptimistically();
        } else {
            return packetOnGround;
        }
    }

    @Nullable
    public PredictionResult callPrediction(Vec3 to, Vec3 from, boolean onGround, float xRot, float yRot) {
        return this.callPrediction(to, from, onGround, xRot, yRot, null);
    }

    @Nullable
    public PredictionResult callPrediction(
            Vec3 to, Vec3 from, boolean onGround, float xRot, float yRot, AuthoredMovementFrame authoredMovementFrame) {
        this.activeBedrockSetbackState = null;
        long start = System.nanoTime();
        this.lastMovementTime.add(start);
        Vec3 diff = to.subtract(from);
        // A root still interpolating reports its target, up to ClientPacketListener's 64-block interpolation limit
        // from where it physically is: its own travel is the report's distance from that target.
        PacketEntity reporting = this.currentPredictionVehicle();
        Vec3 travelOrigin = JavaVehicleReport.followsTarget(this.player, reporting)
                ? reporting.newPacketLocation.targetPosition()
                : from;
        Vec3 reportedTravel = to.subtract(travelOrigin);
        double length = reportedTravel.lengthSqr();
        if (length > 1.0) {
            Check crashCheck = (Check) this.player.checkManager.getListener(CrashF.class);
            crashCheck.debug(() -> "length=" + length);
        }

        boolean groundBefore = this.player.onGround;
        boolean flyingBefore = this.player.isFlying;
        boolean flyingStopBefore = this.player.packetStateData.flyingStopAfterTravel;
        boolean flyingThroughTravel = this.keepsFlyingThroughTravel(onGround);
        boolean predictionOnGround = this.movementStartOnGround(onGround);
        this.player.onGround = predictionOnGround;
        MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
        if (this.leftInAir) {
            this.leftInAir = false;
            if (!onGround && diff.y <= 0.0D && this.staysOffFloor(diff, from, to, xRot, yRot, movementProfile)) {
                this.lastOnGround = DesyncStatus.TRUE;
            }
        }
        boolean turned = authoredMovementFrame == null
                && !this.player.isBedrockMovement()
                && this.unsentLook.holds()
                && (this.unsentLook.taken()
                        || this.movesWithUnsentLook(diff, from, to, false, xRot, yRot, movementProfile));
        if (turned) {
            xRot = this.unsentLook.yaw();
            yRot = this.unsentLook.pitch();
        }
        PredictionResult result =
                this.callPrediction(diff, from, to, false, xRot, yRot, authoredMovementFrame, movementProfile);
        if (this.lastSentLookProbe != null) this.unsentLook.withhold(this.lastSentLookProbe, result);
        this.lastSentLookProbe = null;
        this.groundHold.apply(result);
        // A move over 20 blocks is legitimate only up to the longest travel the engine produced this tick (a
        // large jump boost or jump strength, a velocity, a riptide); anything longer than that and the report's own
        // rounding is rejected before any state is committed.
        if (length > 400.0 && Math.sqrt(length) > longestTravel(result, travelOrigin, to, reportedTravel)) {
            this.player.onGround = groundBefore;
            this.player.isFlying = flyingBefore;
            this.player.packetStateData.flyingStopAfterTravel = flyingStopBefore;
            Check crashCheck = (Check) this.player.checkManager.getListener(CrashF.class);
            if (this.player.getSetbackTeleportUtil().hasFullyLoaded()) {
                crashCheck.flag("len " + Math.sqrt(length));
            }

            this.player.getSetbackTeleportUtil().executeViolationSetback(crashCheck);
            return null;
        }
        if (result.getSimulationContext() != null
                && result.getSimulationContext().getVehicle() != null) {
            this.player.onGround = onGround;
        }

        this.handlePossibleRealities(result);
        if (this.player.isBedrockMovement()) {
            this.activeBedrockSetbackState =
                    MovementEngines.requireForProfile(movementProfile).prepareSetbackState(this.player, result);
        }

        boolean desync = !result.isExempt() && this.isDesync(result);
        if (desync) {
            SetbackTeleportUtil setbackUtil = this.player.getSetbackTeleportUtil();
            if (setbackUtil.isPendingSetback()) {
                setbackUtil.blockOffsetsUntilSetbackAccepted();
            }

            setbackUtil.executeForceResync("sim desync");
            result.exempt();
            this.lastOnGround = DesyncStatus.fromBoolean(onGround);
        }
        if (!this.player.isBedrockMovement() && authoredMovementFrame == null) {
            this.unsentLook.settle(result);
        }

        boolean createProfileVerboseLog = movementProfile.shouldCreateVerboseLog(this.player, result);
        boolean recordProfileDebug = BedrockPredictionDebug.shouldRecordMovementDebug(this.player, result);
        this.player.compensatedEntities.vehicles.consumeVehicleSwitchPredictionOffset(result);
        this.prepareFlaggedPrediction(result, createProfileVerboseLog);

        if (result.getIdentifier() == 0 && (createProfileVerboseLog || recordProfileDebug)) {
            result.setIdentifier(nextDebugIdentifier());
            result.setProfileVerboseLog(createProfileVerboseLog);
        }

        PredictionCommit preparedCommit = this.prepareBedrockCommit(result, diff, movementProfile);
        this.callPredictionEndListeners(result, preparedCommit);
        if (!this.player.isBedrockMovement()
                && this.player.platformPlayer != null
                && this.player.isGliding
                && result.getInitialStartingVel().hasReason(VelocityTransformer.SPRINT_JUMP_REASON)
                && !CultAPI.INSTANCE
                        .getConfigManager()
                        .getConfig()
                        .getBooleanElse("exploit.allow-sprint-jumping-when-using-elytra", true)) {
            this.player.getSetbackTeleportUtil().scaleSafeVelocity(new Vec3(0.546, 1.0, 0.546));
            this.player.getSetbackTeleportUtil().executeNonSimulatingSetback();
        }

        this.commitPredictionState(
                result,
                to,
                this.player.compensatedEntities.vehicles.committedVehicleMovement(result, diff),
                xRot,
                yRot,
                movementProfile,
                preparedCommit);
        if (flyingThroughTravel) {
            this.stopFlyingAfterTravel();
        }
        this.activeBedrockSetbackState = null;
        long took = System.nanoTime() - start;
        computeTimeNS = (long) (computeTimeNS * 499L / 500.0 + took / 500.0);
        return result;
    }

    /**
     * Whether the client's unsent turned look ({@link UnsentLook}) explains this position-only move that the last sent
     * look flags. A tick that {@code withheld} its position ends within LocalPlayer#sendPosition's threshold of the last
     * sent one; a sent position is judged exactly. Both are judged as probes; {@link #lastSentLookProbe} keeps the last
     * sent look's verdict.
     */
    private boolean movesWithUnsentLook(
            Vec3 diff,
            Vec3 from,
            Vec3 to,
            boolean withheld,
            float xRot,
            float yRot,
            MovementProfile movementProfile) {
        this.judgesProbe = true;
        try {
            PredictionResult sent = this.callPrediction(diff, from, to, withheld, xRot, yRot, null, movementProfile);
            if (sent.isExempt() || sent.getFlags().isEmpty()) return false;
            PredictionResult turned = this.callPrediction(
                    diff, from, to, withheld, this.unsentLook.yaw(), this.unsentLook.pitch(), null, movementProfile);
            if (!UnsentLook.explains(sent, turned)) return false;
            this.lastSentLookProbe = sent;
            return true;
        } finally {
            this.judgesProbe = false;
        }
    }

    /**
     * Whether the client's own travel, accepted in place of a setback, went down on to a floor: Entity#move, which left
     * the client there, collided below.
     */
    private static boolean landedByAcceptedMove(PredictionResult result) {
        if (!result.isAcceptedInPlaceOfSetback()) return false;
        SimulationContext context = result.getSimulationContext();
        Vec3 travel = context.getPacketMovement().subtract(context.getPreTravelMovement());
        return travel.y < 0.0D
                && JavaForwardMove.contactsAfter(result, travel, travel).verticalCollision();
    }

    /**
     * Whether a client left in the air over a floor is still off it after the fall that ends there. Entity#move makes
     * no such travel, so the client was not in the air of its own fall: the tick starts from the ground it landed on.
     */
    private boolean staysOffFloor(
            Vec3 diff, Vec3 from, Vec3 to, float xRot, float yRot, MovementProfile movementProfile) {
        this.judgesProbe = true;
        try {
            return this.callPrediction(diff, from, to, true, xRot, yRot, null, movementProfile)
                    .isEndedOffFloor();
        } finally {
            this.judgesProbe = false;
        }
    }

    /** The unsent look this processor's player turned to. */
    public UnsentLook getUnsentLook() {
        return this.unsentLook;
    }

    private void prepareFlaggedPrediction(PredictionResult result, boolean createProfileVerboseLog) {
        if (result.isExempt() || result.getFlagSeverity() <= 0.0) return;
        this.dumpRecentFlagsWhenDebugging(result);
        if (this.player.checkManager.getOffsetHandler().mayModifyPackets()) {
            this.player.getSetbackTeleportUtil().sender().resyncWorld();
        }
        boolean bedrockMovementFlag = this.player.isBedrockMovement() && result.hasFlag(BedrockMovement.class);
        boolean identifierShown = this.player.shouldEnforceMovementSetbacks()
                && (this.player.isBedrockMovement() || this.canFlagWithIdentifier(result));
        if (createProfileVerboseLog) {
            result.setIdentifier(nextDebugIdentifier());
            result.setProfileVerboseLog(true);
        } else if (identifierShown || bedrockMovementFlag) {
            // SuperDebug builds the log only once an alert, verbose line or punishment command renders the identifier.
            result.setLogOffered(true);
        }
    }

    /** Whether a check whose flag shows the debug identifier, the offset handler or a flagged check, can flag. */
    private boolean canFlagWithIdentifier(PredictionResult result) {
        if (this.player.checkManager.getOffsetHandler().canRecordFlags()) return true;
        for (Flag flag : result.getFlags()) {
            if (flag.getCheck().canRecordFlags()) return true;
        }
        return false;
    }

    private PredictionCommit prepareBedrockCommit(
            PredictionResult result, Vec3 acceptedDiff, MovementProfile movementProfile) {
        return this.player.isBedrockMovement()
                        && result != null
                        && result.getSimulationContext() != null
                        && result.getSimulationContext().hasTrustedAuthoredInput()
                ? MovementEngines.requireForProfile(movementProfile)
                        .commitNextTick(this.player, result, this.lastPrediction, acceptedDiff, this.profileCarry)
                : null;
    }

    private void commitPredictionState(
            PredictionResult result, Vec3 to, Vec3 diff, float xRot, float yRot, MovementProfile movementProfile) {
        this.commitPredictionState(result, to, diff, xRot, yRot, movementProfile, null);
    }

    private void commitPredictionState(
            PredictionResult result,
            Vec3 to,
            Vec3 diff,
            float xRot,
            float yRot,
            MovementProfile movementProfile,
            PredictionCommit preparedCommit) {
        if (preparedCommit == null
                || !this.player.isBedrockMovement()
                || this.bedrockTeleport != null
                || !this.player.getSetbackTeleportUtil().bedrockTeleports().mustAcknowledgeBedrockTransportTeleport()) {
            if (!this.player.isBedrockMovement() || BedrockSetbackJumpGuard.advancesTravel(result)) {
                this.lastMovementWasSetback = false;
            }
            this.validPlayerStartingVels.clear();
            PredictionCommit commit = preparedCommit;
            if (commit == null || !this.player.isBedrockMovement()) {
                // The movement's end state is resolved in the world it was predicted in.
                this.showWorldOf(result);
                try {
                    if (commit == null)
                        commit = MovementEngines.requireForProfile(movementProfile)
                                .commitNextTick(this.player, result, this.lastPrediction, diff, this.profileCarry);
                    this.carriedDifference = this.player.isBedrockMovement()
                            ? Vec3.ZERO
                            : JavaMovementEngine.carriedDifference(
                                    this.player, result, this.lastPrediction, this.carriedDifference(result));
                } finally {
                    this.showPacketWorld();
                }
            }
            PredictionCarry carryBefore = this.profileCarry;
            int eyeContactBefore = this.lastWorldEyeFluidContact;
            this.applyProfileCommit(commit);
            this.profileCarry = this.groundHold.carryAfterSkippedMove(this.profileCarry);
            if (!this.player.isBedrockMovement()) {
                this.worldStageBuilder.commitJavaNetherPortalContact(this.player, result);
                this.commitPassAfterTravel(result);
                this.player
                        .getSetbackTeleportUtil()
                        .onJavaPredictionCommitted(result, commit.startingVelocities(), this.carriedDifference);
            }
            this.player.checkManager.getDebugHandler().onPredictionCommitted(result, this.validPlayerStartingVels);
            if (!this.player.isBedrockMovement()
                    && result.getSimulationContext().stopsFallFlyingAfterTravel()) {
                PacketEntity vehicle = result.getSimulationContext().getVehicle();
                if (vehicle == null) this.player.isGliding = false;
                // The root's LivingEntity#stopFallFlying holds until a set_entity_data carries its flags again.
                else vehicle.actionSharedFlags &= ~0x80;
            }
            PredictionResult previous = this.lastPrediction;
            this.lastPrediction = result;
            this.lastPredictionSynthetic = this.predictingSyntheticTickEnd;
            this.supportAfterCorrection = null;
            this.lastWorldEyeFluidContact =
                    result.getSimulationContext().getWorldData().getEyeFluidContact();
            if (!this.player.isBedrockMovement()
                    && result.getSimulationContext().getVersion().isNewerThanOrEquals(ClientVersion.V_26_1)
                    && commit.carry() instanceof JavaPredictionCarry carried
                    && !carried.states().isEmpty())
                this.lastWorldEyeFluidContact = carried.states().stream()
                        .mapToInt(JavaPredictionCarry.State::playerEyeFluidContact)
                        .reduce(0, (a, b) -> a | b);
            this.carriedPush = CarriedPush.IDENTITY;
            this.rideTicksSinceLastPrediction = false;
            this.lastPredictionOfReplacedPlayer = false;
            this.cameraTickClearedStuckSpeed = false;
            this.pushesWhileLoadingLevel = null;
            this.keptVelocityTurn = null;
            this.ticksWhileLoadingLevel = 0;
            this.lastXRot = xRot;
            this.lastYRot = yRot;
            this.commitSprintOutcomes(result);
            if (!this.player.isBedrockMovement()) this.commitClientFrost(result, to);
            boolean possibleAttackReset = this.player.maxPlayerAttackSlow > this.player.minPlayerAttackSlow;
            this.player.minPlayerAttackSlow = 0;
            this.player.maxPlayerAttackSlow = 0;
            this.player.attackSlowsAfterTravel = 0;
            this.player.unreportedSprintHit = false;
            this.player.travelPredictedThisClientTick = true;
            if (this.player.isFlying) {
                this.lastFlying.reset();
            }

            this.lastSneaking = this.player.isSneaking;
            if (!this.player.isBedrockMovement()) this.endSpinAttack(result, previous);
            this.player.packetStateData.riptideLevel = 0;
            this.player.packetStateData.riptideAlternativeLevels = List.of();
            this.player.packetStateData.riptideReleaseCertain = false;
            this.player.riptideSpinAttackTicks = Math.max(0, this.player.riptideSpinAttackTicks - 1);
            this.player.compensatedEntities.fishingRodPulls.clear();
            this.player.compensatedEntities.ravagerRoars.clear();
            this.player.compensatedEntities.fishingPulls.clear();
            if (!this.player.isBedrockMovement()) {
                var world = result.getSimulationContext().getWorldData();
                this.player.swimState.onClientTick(world.isSwimming(), world.isInWater());
            }
            JavaPassAfterTravel posePass = JavaMovementEngine.passAfterTravel(result);
            // Player#updatePlayerPose meets every entity at its place in the player's own tick.
            this.player.compensatedEntities.beginMovementPositionReads();
            try {
                this.commitSwimExit(result, posePass, possibleAttackReset, carryBefore, eyeContactBefore);
                if (posePass == null) this.player.refreshPlayerPose();
                else this.player.refreshPlayerPose(posePass.pose());
            } finally {
                this.player.compensatedEntities.endMovementPositionReads();
            }
        } else {
            this.applyProfileCommit(preparedCommit);
        }
    }

    /**
     * Player#causeExtraKnockback's setSprinting(false) may have run before Entity#baseTick's updateSwimming, which then
     * left the swim. That client stays out of the swim until an updateSwimming finds it sprinting,
     * LocalPlayer#isUnderWater and in water at Entity#blockPosition. Out of the swim in water with its eye out of it,
     * LocalPlayer#aiStep cannot keep or start a sprint, so the client ends such a tick with STOP_SPRINTING announced.
     */
    private void commitSwimExit(
            PredictionResult result,
            @Nullable JavaPassAfterTravel posePass,
            boolean possibleAttackReset,
            @Nullable PredictionCarry carryBefore,
            int eyeContactBefore) {
        ClientSwimState swim = this.player.swimState;
        SimulationContext context = result.getSimulationContext();
        if (context.getVehicle() != null || !this.player.knowsActingPose()) {
            swim.endExit();
            return;
        }
        if (!context.getWorldData().isSwimming()) {
            Pose kept = swim.exitPose();
            // Player#updatePlayerPose changes neither client's pose while not even the swimming box fits.
            if (kept == null || this.fitsSwimming(this.travelEnd(posePass))) swim.endExit();
            else swim.onPossibleExit(kept, false, true, this.exitEyeInWater(context.getStart(), kept));
            return;
        }
        boolean sprintAnnounced = this.player.isSprinting;
        boolean left = possibleAttackReset
                && (!sprintAnnounced || this.wasUnderwater(result, carryBefore, eyeContactBefore, false));
        Pose exit = swim.exitPose();
        boolean stayed = false;
        Boolean exitEye = null;
        Vec3 from = context.getStart();
        if (exit != null) {
            // A swimming client's updateSwimming needs only isInWater, which its taller box has where the engine swims.
            boolean resumable = !possibleAttackReset
                    && this.player.sprintState.flagBeforeAiStep()
                    && (swim.exitSwimming()
                            || ClientFluidQueries.is(
                                    this.player,
                                    ClientFluidQueries.fluidAt(
                                            this.player.compensatedWorld,
                                            BlockPos.containing(from.x, from.y, from.z)),
                                    FluidTags.WATER));
            // Out of the swim with LocalPlayer#isUnderWater, aiStep's isInShallowWater lets the sprint stand.
            boolean sprintStands = !sprintAnnounced
                    || swim.exitUnderwaterInAny(this.wasUnderwater(result, carryBefore, eyeContactBefore, false));
            if (!resumable) {
                stayed = sprintStands;
            } else if (context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_4)) {
                // From 26.4 Entity#updateSwimming starts the swim on isEyeInFluid, the eye this tick's
                // Entity#baseTick sampled in the pose the client stood out of the swim in.
                exitEye = this.exitEyeInWater(from, exit);
                stayed = !swim.exitSwimming() && !exitEye && sprintStands;
            } else {
                stayed = !swim.exitSwimming()
                        && !sprintAnnounced
                        && !this.player.loaderFluids.mustStartSwim(
                                swim.exitUnderwaterInEvery(
                                        this.wasUnderwater(result, carryBefore, eyeContactBefore, true)),
                                this.exitEyeInWater(from, exit),
                                true);
            }
        }
        if (!left && !stayed) {
            swim.endExit();
            return;
        }
        boolean underwater = stayed && (exitEye != null ? exitEye : this.exitEyeInWater(from, exit));
        swim.onPossibleExit(
                this.exitPose(context, posePass, stayed ? exit : this.player.pose), left, stayed, underwater);
    }

    /** The eye Entity#baseTick samples at {@code from} for a client standing out of the swim in {@code exit}. */
    private boolean exitEyeInWater(Vec3 from, Pose exit) {
        float scale = this.player.dimensionScale;
        SimpleCollisionBox body = GetBoundingBox.getBoundingBoxFromPosAndSize(
                new SimpleCollisionBox(), from.x, from.y, from.z, exit.width * scale, exit.height * scale);
        return ClientFluidQueries.eyesInWater(this.player, body, from, from.y + exit.eyeHeight * scale);
    }

    /**
     * LocalPlayer#isUnderWater as the committed tick read it, in any or in {@code every} state the engine's client
     * started that tick from: the eye Player#updateIsUnderwater took before the tick's Entity#baseTick.
     */
    private boolean wasUnderwater(
            PredictionResult result, @Nullable PredictionCarry carryBefore, int eyeContactBefore, boolean every) {
        SimulationContext context = result.getSimulationContext();
        boolean committed = context.getWorldData().isUnderwater();
        if (!every) return committed || ClientFluidQueries.eyeContactInWater(this.player, eyeContactBefore);
        if (!committed) return false;
        if (context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_1)
                && carryBefore instanceof JavaPredictionCarry carried
                && !carried.states().isEmpty()) {
            for (JavaPredictionCarry.State state : carried.states()) {
                if (!ClientFluidQueries.eyeContactInWater(this.player, state.playerEyeFluidContact())) return false;
            }
            return true;
        }
        return ClientFluidQueries.eyeContactInWater(this.player, eyeContactBefore);
    }

    // Player#updatePlayerPose out of the swim; without room to swim it keeps the pose the tick started in.
    private Pose exitPose(SimulationContext context, @Nullable JavaPassAfterTravel posePass, Pose current) {
        Vec3 end = this.travelEnd(posePass);
        boolean gliding = posePass == null
                ? this.player.isGliding
                : context.isGliding() && !context.stopsFallFlyingAfterTravel();
        if (!this.fitsSwimming(end)) return current;
        return this.player.updatedPose(false, gliding, end.x, end.y, end.z);
    }

    private Vec3 travelEnd(@Nullable JavaPassAfterTravel posePass) {
        return posePass == null
                ? new Vec3(this.player.x, this.player.y, this.player.z)
                : posePass.travel().position();
    }

    private boolean fitsSwimming(Vec3 at) {
        return this.player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.SWIMMING, at.x, at.y, at.z);
    }

    /**
     * LivingEntity#aiStep's removeFrost and tryAddFrost after the committed travel, for the local player or for the
     * vehicle it controls, at the travel's end and supporting block. {@link ClientFrost} has the versions that run it.
     */
    private void commitClientFrost(PredictionResult result, Vec3 to) {
        MainSupportingBlockData support =
                result.getSimulationContext().getWorldData().getMainSupportingBlockPos();
        PacketEntity vehicle = result.getSimulationContext().getVehicle();
        if (vehicle == null) {
            this.player.compensatedEntities.getSelf().updateClientFrost(to, support);
            return;
        }
        ClientMovementSpeed ridden = vehicle.riddenMovementSpeed();
        if (ridden != null
                && ClientFrost.replacedAfterTravel(this.player)
                && ridden.replaceClientFrost(this.player, to, support)) {
            vehicle.refreshRiddenMovementSpeed();
        }
    }

    /**
     * From 1.21.5 Entity#move records each movement in Entity#movementThisTick, which the actor's next travel's
     * Entity#applyEffectsFromBlocks replays and clears; teleportSetPosition clears it too.
     */
    private void recordMoves(PacketEntity actor, JavaBlockEntityPass.Recorded recorded) {
        if (this.player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5)) return;
        this.recordedMoves = recorded.after(actor == this.recordedMovesActor ? this.recordedMoves : List.of());
        this.recordedMovesActor = actor;
    }

    private void clearRecordedMoves() {
        this.recordedMoves = List.of();
        this.recordedMovesActor = null;
    }

    /** The piston deltas and recorded movements the committed travel's block-entity pass left, from 26.3. */
    private void commitPassAfterTravel(PredictionResult result) {
        // The travel's Entity#applyEffectsFromBlocks replayed and cleared every movement recorded before it.
        this.clearRecordedMoves();
        if (result.getValidMovements() == null || result.getValidMovements().getClosestTrace() == null) return;
        JavaPassAfterTravel pass = result.getValidMovements().getClosestTrace().passAfterTravel();
        if (pass != null) {
            PacketEntity vehicle = result.getSimulationContext().getVehicle();
            this.recordMoves(
                    vehicle == null ? this.player.compensatedEntities.getSelf() : vehicle,
                    pass.result().recorded());
            if (vehicle == null) this.pistonDeltas = pass.result().state().pistonDeltas();
            else {
                vehicle.blockEntityState = pass.result().state();
                vehicle.onGround = pass.result().state().onGround();
                if (pass.result().interpolation() != null)
                    vehicle.newPacketLocation = pass.result().interpolation();
            }
        }
        this.placePath(result.getSimulationContext());
    }

    /** From 26.3 a pushing Entity#move takes the path along: the one of a start apart from the vehicle's position. */
    private void placePath(SimulationContext context) {
        PacketEntity vehicle = context.getVehicle();
        if (vehicle == null
                || vehicle.clientPhysicalPosition == null
                || !vehicle.hasActiveLocalRootInterpolation()
                || context.getVersion().isOlderThan(ClientVersion.V_26_3)) return;
        vehicle.newPacketLocation.applyPredictedMovement(
                this.player, vehicle, context.getStart().subtract(vehicle.clientPhysicalPosition));
    }

    /**
     * Ends the spin where LivingEntity#checkAutoSpinAttack sets autoSpinAttackTicks to 0. A tick that starts from the
     * rebound ran no check, as the last tick's hit ended the spin. A hit on a LivingEntity the travel certainly
     * touched ends it now and leaves the next tick only the rebound.
     */
    private void endSpinAttack(PredictionResult result, PredictionResult previous) {
        this.certainSpinHit = false;
        SimulationContext context = result.getSimulationContext();
        PredVector start = result.getInitialStartingVel();
        boolean rebounded = context.getSpinRebound() == SpinRebound.ONLY
                || start != null && start.hasReason(MovementModifiers.RIPTIDE_ATTACK);
        this.settleTouchAttack(result, previous, rebounded);
        if (this.player.riptideSpinAttackTicks <= 0) return;
        boolean spinStarted = this.player.packetStateData.riptideLevel > 0;
        if (!spinStarted && rebounded) {
            this.player.riptideSpinAttackTicks = 0;
            context.getWorldData().setSpinAttack(false, false);
            return;
        }
        // A rider's own LivingEntity#checkAutoSpinAttack sweeps the rider's boxes, which hold its seat in the vehicle:
        // the vehicle is in that entity list, so the empty-list horizontal-collision branch cannot run. The vehicle's
        // Entity#move never writes the rider's horizontalCollision either.
        if (context.getVehicle() != null) return;
        var pass = JavaMovementEngine.passAfterTravel(result);
        var moved = result.getJavaCommittedMove();
        Vec3 travelEnd = pass != null
                ? pass.travel().position()
                : moved == null ? context.getEnd() : context.getStart().add(moved.movement());
        var entities = this.player.compensatedEntities;
        entities.beginMovementPositionReads();
        JavaSpinAttack.Hit hit;
        try {
            hit = JavaSpinAttack.check(this.player, context, travelEnd);
        } finally {
            entities.endMovementPositionReads();
        }
        var absent = JavaSpinAttack.Presence.ABSENT;
        var certain = JavaSpinAttack.Presence.CERTAIN;
        context.getWorldData().setSpinAttack(hit.living() != absent, hit.player());
        // Player#attack calls onAttack from LivingEntity#checkAutoSpinAttack's doAutoAttackOnTouch since 1.21.11.
        if (hit.living() != absent && this.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
            this.player.attackStrength.onPossibleTouchAttack();
            this.touchAttackTick = result;
        }
        if (this.player.riptideSpinCertain && hit.living() == certain) {
            this.player.riptideSpinAttackTicks = 0;
            this.certainSpinHit = true;
        } else if (hit.living() != absent) {
            this.player.riptideSpinCertain = false;
        } else if (result.getCollideAxisData() instanceof JavaMoveCollision move) {
            // A non-living entity in the list suppresses the empty-list horizontal-collision branch too.
            if (move.horizontalCollision() && hit.anyEntity() == absent) this.player.riptideSpinAttackTicks = 0;
            else if (move.horizontalCollision() && hit.anyEntity() != certain) this.player.riptideSpinCertain = false;
        } else if (!this.certainlyMissesWalls(result)) {
            this.player.riptideSpinCertain = false;
        }
    }

    /**
     * The movement after a possible spin touch proves it when it starts from the touch's -0.2 rebound, which
     * MovementModifiers#RIPTIDE_ATTACK and SpinRebound.ONLY contexts offer only on foot after that tick. The rebound of
     * a still start is that start, which proves nothing.
     */
    private void settleTouchAttack(PredictionResult result, PredictionResult previous, boolean rebounded) {
        PredictionResult touchTick = this.touchAttackTick;
        this.touchAttackTick = null;
        if (touchTick == null) return;
        SimulationContext context = result.getSimulationContext();
        PredVector start = result.getInitialStartingVel();
        this.player.attackStrength.settleTouchAttack(previous == touchTick
                && rebounded
                && start != null
                && (start.x != 0.0 || start.y != 0.0 || start.z != 0.0)
                && context.getVehicle() == null
                && !context.isWithheldPosition());
    }

    private boolean certainlyMissesWalls(PredictionResult result) {
        CollideAxisData collide = result.getCollideAxisData();
        return !result.getSimulationContext().isWithheldPosition()
                && collide != null
                && collide.getX() != null
                && collide.getZ() != null
                && !collide.couldCollideHorizontally();
    }

    /**
     * Keeps the sprint modifiers of the movement this commit carries on; a setback this tick returns to its anchor's
     * instead.
     */
    private void commitSprintOutcomes(PredictionResult result) {
        ClientSprintState state = this.player.sprintState;
        // The client ran this tick's aiStep and spin, whatever a setback restores below.
        switch (aiStepSprintClear(this.player, result)) {
            case TRUE -> state.onModifierCleared();
            case UNKNOWN -> state.onModifierPossiblyCleared();
            case FALSE -> {}
        }
        switch (aiStepSprintRestart(this.player, result)) {
            case TRUE -> state.onModifierRestarted();
            case UNKNOWN -> state.onModifierPossiblyRestarted();
            case FALSE -> {}
        }
        SprintBlock blocked = announcementBlock(this.player, result);
        // The engine's place and pose are not the client's on a tick made before it applied a correction.
        if (blocked != null && !(blocked == SprintBlock.MOVING_SLOWLY && result.isExempt())) {
            if (!state.announcementImpossible() && !state.startReported() && acceptsAny(result))
                this.player.checkManager.getCheck(SprintI.class).onImpossibleAnnouncement(blocked);
            state.onImpossibleAnnouncement();
        }
        SetbackTeleportUtil setbacks = this.player.getSetbackTeleportUtil();
        if (setbacks.isPendingSetback() && setbacks.safePosition() != null) {
            state.restore(setbacks.safePosition().getSprintOutcomes());
            state.settleReset();
            return;
        }
        if (!state.outcomeOpen()) return;
        state.commit(sprintOutcomesAfter(this.player, result));
    }

    /**
     * Whether the committed tick removed the sprint modifier with the flag clear, in aiStep or by the spin after
     * travel, over every accepted candidate's context: they all ran one tick, so one that disagrees leaves it possible.
     */
    private static DesyncStatus aiStepSprintClear(CultPlayer player, PredictionResult result) {
        if (result == null || result.getSimulationContext() == null) return DesyncStatus.FALSE;
        DesyncStatus cleared = null;
        if (result.getRealities() != null) {
            for (PredictionResult reality : result.getRealities()) {
                SimulationContext context = reality.getSimulationContext();
                if (reality.getFlagSeverity() != 0.0 || context == null) continue;
                DesyncStatus verdict = JavaAiStepSprint.clearsModifierThisTick(player, context);
                cleared = cleared == null || cleared == verdict ? verdict : DesyncStatus.UNKNOWN;
            }
        }
        if (cleared != null) return cleared;
        return JavaAiStepSprint.clearsModifierThisTick(player, result.getSimulationContext());
    }

    /**
     * Why every accepted candidate's tick leaves the announced sprint one its aiStep cannot have left set
     * (JavaAiStepSprint#announcementBlock), the first accepted candidate's reason; the committed candidate's when none
     * was accepted. Null when any accepted candidate's aiStep can have left it set.
     */
    private static @Nullable SprintBlock announcementBlock(CultPlayer player, PredictionResult result) {
        if (player.isBedrockMovement() || result == null || result.getSimulationContext() == null) return null;
        SprintBlock first = null;
        if (result.getRealities() != null) {
            for (PredictionResult reality : result.getRealities()) {
                SimulationContext context = reality.getSimulationContext();
                if (reality.getFlagSeverity() != 0.0 || context == null) continue;
                SprintBlock blocked = JavaAiStepSprint.announcementBlock(player, context);
                if (blocked == null) return null;
                if (first == null) first = blocked;
            }
        }
        return first != null ? first : JavaAiStepSprint.announcementBlock(player, result.getSimulationContext());
    }

    /** Whether {@code result} carries an accepted candidate's context. */
    private static boolean acceptsAny(PredictionResult result) {
        if (result.getRealities() == null) return false;
        for (PredictionResult reality : result.getRealities()) {
            if (reality.getFlagSeverity() == 0.0 && reality.getSimulationContext() != null) return true;
        }
        return false;
    }

    /** {@link #aiStepSprintClear} for 1.21.4's silent restart on a set flag (JavaAiStepSprint#restartsModifier). */
    private static DesyncStatus aiStepSprintRestart(CultPlayer player, PredictionResult result) {
        if (result == null || result.getSimulationContext() == null) return DesyncStatus.FALSE;
        DesyncStatus restarted = null;
        if (result.getRealities() != null) {
            for (PredictionResult reality : result.getRealities()) {
                SimulationContext context = reality.getSimulationContext();
                if (reality.getFlagSeverity() != 0.0 || context == null) continue;
                DesyncStatus verdict = context.aiStepSprintRestart(player);
                restarted = restarted == null || restarted == verdict ? verdict : DesyncStatus.UNKNOWN;
            }
        }
        return restarted != null ? restarted : result.getSimulationContext().aiStepSprintRestart(player);
    }

    /**
     * The sprint modifier state after committing {@code result}: the modifiers its accepted candidates moved with, or,
     * when none was accepted, the one the committed candidate moved with.
     */
    public static ClientSprintState.Outcomes sprintOutcomesAfter(CultPlayer player, PredictionResult result) {
        ClientSprintState state = player.sprintState;
        if (result == null || !state.outcomeOpen()) return state.outcomes();
        boolean[] used = new boolean[2];
        for (PredictionResult reality : result.getRealities()) {
            if (reality.getFlagSeverity() == 0.0) addSprintOutcome(player, reality, used);
        }
        if (!used[0] && !used[1]) addSprintOutcome(player, result, used);
        if (!used[0] && !used[1]) return state.outcomes();
        return state.outcomesAfter(used[0], used[1]);
    }

    private static void addSprintOutcome(CultPlayer player, PredictionResult candidate, boolean[] used) {
        if (candidate.getInitialStartingVel() == null || candidate.getSimulationContext() == null) return;
        switch (candidate.getSimulationContext().getSprintOutcome(player, candidate.getInitialStartingVel())) {
            case CANONICAL -> used[0] = true;
            case HELD -> used[1] = true;
            default -> used[0] = used[1] = true;
        }
    }

    private void applyProfileCommit(PredictionCommit commit) {
        if (commit == null) {
            this.validPlayerStartingVels.clear();
            this.profileCarry = null;
        } else {
            Set<Vec3> velocities = commit.startingVelocities();
            if (!(this.validPlayerStartingVels instanceof ReusableVelocitySet reusable
                    && reusable.refill(velocities))) {
                this.validPlayerStartingVels = new ReusableVelocitySet(velocities);
            }
            this.profileCarry = commit.carry();
            JavaFallDistance.keepOnVehicle(this.player, this.profileCarry);
        }
    }

    /**
     * The collision flags a pass replayed since the last read left for the next LocalPlayer#aiStep, or null when none
     * moved the local player; reading clears it.
     */
    public DesyncStatus takeHardCollisionAfterPass() {
        DesyncStatus hard = this.hardCollisionAfterPass;
        this.hardCollisionAfterPass = null;
        return hard;
    }

    /** ClientPacketListener#applyPlayerInfoUpdate -> LocalPlayer#onGameModeChanged, at the packet proof. */
    public void applyPlayerInfoSpectatorReset(long sequence) {
        var self = this.player.compensatedEntities.getSelf();
        // The travel actor may be a vehicle; the packet always writes the local player, never its mount.
        if (self.getRiding() == null) {
            this.validPlayerStartingVels = withZeroY(this.validPlayerStartingVels);
        }
        if (this.profileCarry instanceof JavaPredictionCarry carry && carry.actor() == self)
            this.profileCarry = carry.withVelocityY(0);
        if (this.startingVelsBeforeRide != null) this.startingVelsBeforeRide = withZeroY(this.startingVelsBeforeRide);
        this.carriedDifference = this.carriedDifference.with(Direction.Axis.Y, 0);
        this.differenceBeforeRide = this.differenceBeforeRide.with(Direction.Axis.Y, 0);
        this.passengerRideTick.setMotionY(0);
        self.deltaMovement = self.deltaMovement.with(Direction.Axis.Y, 0);
        // Pending packet modifiers are a decomposition of that same delta. Zero only the contributions already
        // written, keeping their identities for AntiKB.
        this.player.checkManager.getKnockbackHandler().resetVerticalBefore(sequence);
        this.player.checkManager.getExplosionHandler().resetVerticalBefore(sequence);
        this.player.compensatedEntities.fishingPulls.resetVerticalBefore(self, sequence);
        this.player.compensatedEntities.ravagerRoars.resetVerticalBefore(self, sequence);
    }

    private static Set<Vec3> withZeroY(Set<Vec3> velocities) {
        Set<Vec3> next = new HashSet<>();
        for (var velocity : velocities)
            next.add(
                    velocity instanceof PredVector vector
                            ? vector.withY(0, "PlayerInfo spectator")
                            : velocity.with(Direction.Axis.Y, 0));
        return next;
    }

    public void seedVehicleStartingVelocity(Vec3 velocity) {
        this.seedStartingVelocity(velocity);
    }

    public void seedStartingVelocity(Vec3 velocity) {
        this.seedStartingVelocities(List.of(velocity));
    }

    public void seedStartingVelocities(Collection<Vec3> velocities) {
        this.seedStartingVelocities(velocities, Vec3.ZERO);
    }

    /** As {@link #seedStartingVelocities(Collection)}, {@code difference} being the part only flagged reports explain. */
    public void seedStartingVelocities(Collection<Vec3> velocities, Vec3 difference) {
        this.validPlayerStartingVels = new HashSet<>(velocities);
        this.keptVelocityTurn = null;
        this.carriedDifference = difference;
    }

    /** The part of the starting velocities only flagged reports explain. */
    public Vec3 getCarriedDifference() {
        return this.carriedDifference;
    }

    /**
     * The part of the deltaMovement {@code result}'s travel hands Entity#move that only earlier flagged reports explain:
     * zero once a set_entity_motion replaced deltaMovement.
     */
    private Vec3 carriedDifference(PredictionResult result) {
        PredVector start = result.getInitialStartingVel();
        if (this.carriedDifference.equals(Vec3.ZERO)
                || start == null
                || start.isKnockback()
                || start.isEntityMotion()
                || !VelocityCandidates.hasEngineTrace(result)) return Vec3.ZERO;
        return JavaCarriedDifference.beforeMove(this.player, result, this.carriedDifference);
    }

    /**
     * The friction of a move that ended above the floor. LivingEntity#travelInAir reads the block and the ground the move
     * started on, and a client whose move before also ended above the floor its fall reached started on that floor.
     */
    private double frictionAboveFloor(PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        return Friction.getPlayerFriction(
                this.player,
                context.getStart(),
                context.getLastTickMainSupportingBlockData(),
                this.moveAboveFloor != null || context.getLastOnGround() == DesyncStatus.TRUE);
    }

    /**
     * How much further {@code result} goes than any client on the floor, when it and the move before it both ended above the
     * floor their falls reached and one of them claimed the ground there. Entity#move ends the first fall on the floor, so
     * the second move starts with what {@link #frictionAboveFloor} leaves and has only the ground's input and what
     * entities push. A wall, or a block that slows the client, can only shorten that.
     */
    public double glideAboveFloor(PredictionResult result) {
        MoveAboveFloor before = this.moveAboveFloor;
        if (before == null
                || !result.isEndedOffFloor() && !result.isClaimedAboveFloor()
                || !before.claimed() && !result.isClaimedAboveFloor()) return 0;
        SimulationContext context = result.getSimulationContext();
        PredVector start = result.getInitialStartingVel();
        if (context.getVehicle() != null
                || context.getWorldData().isInLiquid()
                || context.isGliding()
                || this.player.isFlying
                || start == null
                || start.isKnockback()
                || start.isEntityMotion()
                || !start.getPacketModifiers().isEmpty()
                || start.isJump()) return 0;
        Vec3 move = result.getTarget();
        double x = before.travel().x * before.friction();
        double z = before.travel().z * before.friction();
        double onFloor = 0;
        if (JavaTravelInputs.usesReportedKeys(this.player, context)) {
            for (Vec3 keys : ClientKeyInput.groundInputs(this.player, context)) {
                // Entity#move leaves no speed on an axis a wall stopped.
                for (double keptX : new double[] {0, x})
                    for (double keptZ : new double[] {0, z})
                        onFloor = Math.max(onFloor, Math.hypot(keptX + keys.x, keptZ + keys.z));
            }
        } else {
            for (float speed : context.getGroundMoveRelativeSpeeds(this.player, ClientSprintState.Outcome.ANY))
                onFloor = Math.max(onFloor, Math.hypot(x, z) + speed);
        }
        double pushed = EntityPush.maxHorizontalImpulse(context.getWorldData().getNumPushing());
        return Math.max(0, Math.hypot(move.x, move.z) - onFloor - pushed);
    }

    /** {@code result}'s move without the velocity only earlier flagged reports explain, or null when it carried none. */
    public Vec3 moveWithoutCarriedDifference(PredictionResult result) {
        Vec3 difference = this.carriedDifference(result);
        if (difference.lengthSqr() == 0) return null;
        this.showWorldOf(result);
        try {
            Vec3 without = JavaCarriedDifference.moveWithout(this.player, result, difference);
            // A root still interpolating reports the path the server authored, but moves by its own travel all the same:
            // the path's target takes that travel on the next tick.
            return result.getJavaReportedMovement() == null
                    ? without
                    : result.getTarget().subtract(result.getLegacyLikePredictionVector().subtract(without));
        } finally {
            this.showPacketWorld();
        }
    }

    private void showWorldOf(PredictionResult result) {
        this.player.compensatedWorld.setInFlightView(result.isInFlightWorld());
        if (result.isKeptFloorWorld())
            this.player.compensatedWorld.showKeptFloor(
                    (int) result.getSimulationContext().getEnd().y);
        this.player.compensatedWorld.setClientOnlyView(result.isClientOnlyWorld() || result.isClientLevelEnd());
        this.player.compensatedWorld.setRestView(result.isClientRestWorld());
        this.player.compensatedWorld.setServerStateView(result.isServerStateWorld());
    }

    private void showPacketWorld() {
        this.player.compensatedWorld.hideKeptFloor();
        this.player.compensatedWorld.setInFlightView(false);
        this.player.compensatedWorld.setClientOnlyView(false);
        this.player.compensatedWorld.setRestView(false);
        this.player.compensatedWorld.setServerStateView(false);
    }

    /**
     * Carries a tick the client ran for the vehicle it controls without reporting it (JavaRiddenBoatTick): its
     * complete end states start the next tick, whose ground they state, and its move consumed the stuck speed the
     * last reported tick required.
     */
    public void carryUnreportedVehicleTick(JavaPredictionCarry carry, DesyncStatus onGround) {
        this.profileCarry = carry;
        this.validPlayerStartingVels = new HashSet<>();
        for (var state : carry.states()) this.validPlayerStartingVels.add(state.velocity());
        this.lastOnGround = onGround;
        this.rideTicksSinceLastPrediction = true;
    }

    /** A passenger packet changes the simulated actor, but does not consume the player's on-foot motion. */
    public void beginRide() {
        this.startingVelsBeforeRide = new HashSet<>(this.validPlayerStartingVels);
        this.differenceBeforeRide = this.carriedDifference;
        // The first ride tick's travel replays the movements the local player recorded on foot.
        this.passengerRideTick.begin(this.player, this.profileCarry, this.lastOnGround,
                this.recordedMovesActor == this.player.compensatedEntities.getSelf() ? this.recordedMoves : List.of());
        // Entity#startRiding changes the pose immediately, before the first passenger tick.
        this.player.refreshPlayerPose(Pose.STANDING);
        this.player.swimState.endExit();
    }

    /** Records whether this client tick ran the local player's Entity#rideTick. */
    public void recordRideTick() {
        this.rideTicked =
                !this.player.isBedrockMovement() && this.player.compensatedEntities.playerEntity.getRiding() != null;
        if (!this.rideTicked) {
            if (!this.player.isBedrockMovement()) this.passengerRideTick.offVehicle(this.player, this.lastPrediction);
            return;
        }
        this.endOnFootMotion();
        this.passengerRideTick.record(this.player);
    }

    /** Records the local player's Entity#rideTick in a client tick whose end the timer rejected, before {@code pass}. */
    public void recordRejectedRideTick(ClientBlockEntityPass pass) {
        this.rideTicked = true;
        this.endOnFootMotion();
        this.passengerRideTick.recordRejected(this.player, pass);
    }

    /** Entity#rideTick zeroes the motion the local player mounted with. */
    private void endOnFootMotion() {
        this.startingVelsBeforeRide = null;
        this.player.riptideSpinCertain = false;
        this.player.compensatedEntities.fishingPulls.rideTick(this.player.compensatedEntities.getSelf());
    }

    /** Whether the current ride has executed Entity#rideTick, rather than only passenger packet handlers. */
    public boolean hasRideTick() {
        return this.rideTicked;
    }

    /**
     * LocalPlayer#getDeltaMovement while it rides, which Entity#getKnownMovement hands a vehicle it controls: what the
     * last Entity#rideTick left, or before the first one the on-foot motion it mounted with.
     */
    public List<Vec3> riderKnownMovements() {
        if (this.rideTicked) {
            List<Vec3> velocities = this.passengerRideTick.knownMovements();
            if (!velocities.isEmpty()) return velocities;
        }
        if (this.startingVelsBeforeRide != null && !this.startingVelsBeforeRide.isEmpty())
            return List.copyOf(this.startingVelsBeforeRide);
        return List.of(this.player.compensatedEntities.getSelf().deltaMovement);
    }

    /** The xxa/zza a ridden root's getRiddenInput may read before the rider ticks, the context's own first. */
    public List<Vec3> riderMovementInputs() {
        return this.passengerRideTick.movementInputs();
    }

    /** LivingEntity#jumping of the local player, which a ridden root's getRiddenInput reads before the rider ticks. */
    public boolean riderJumping() {
        return this.passengerRideTick.jumping();
    }

    /** A set_entity_motion of the local passenger sets the delta it rides with and a dismount keeps. */
    public void replaceRideTickVelocity(Vec3 velocity) {
        if (this.rideTicked) this.passengerRideTick.setMotion(velocity);
        else if (this.startingVelsBeforeRide != null) {
            this.startingVelsBeforeRide = new HashSet<>(List.of(velocity));
            this.differenceBeforeRide = Vec3.ZERO;
        }
    }

    /**
     * Entity#setPos on the local passenger between client ticks. Its next Entity#rideTick starts there before
     * Entity#positionRider seats it, and a dismount before that tick leaves it there.
     */
    public void moveRider(Vec3 position) {
        this.passengerRideTick.setPosition(position);
        this.player.compensatedEntities.moveRideTickSeat(position);
    }

    /** Seeds the delta movements the last Entity#rideTick can have left, which a dismount with no velocity resync keeps. */
    public void seedRideTickVelocity() {
        if (!this.rideTicked) {
            if (this.startingVelsBeforeRide != null) {
                this.seedStartingVelocities(this.startingVelsBeforeRide);
                this.carriedDifference = this.differenceBeforeRide;
            }
            return;
        }
        List<Vec3> velocities = this.passengerRideTick.velocities();
        if (velocities.isEmpty()) return;
        this.player.compensatedEntities.playerEntity.deltaMovement = velocities.get(0);
        this.seedStartingVelocities(velocities);
    }

    /** Carries what the last ride tick can have left once the player leaves its vehicle; with none, the on-foot carry stays. */
    public void endRide() {
        this.startingVelsBeforeRide = null;
        if (!this.rideTicked) return;
        this.rideTicked = false;
        this.rideTicksSinceLastPrediction = true;
        JavaPredictionCarry carry = this.passengerRideTick.carry(this.player, this.validPlayerStartingVels);
        this.profileCarry = carry;
        // The ride ticks' travels replayed the on-foot recordings; the next travel replays the last ride tick's.
        this.clearRecordedMoves();
        this.recordMoves(this.player.compensatedEntities.getSelf(),
                new JavaBlockEntityPass.Recorded(0, this.passengerRideTick.recordedMoves()));
        this.lastWorldEyeFluidContact = carry.states().stream()
                .mapToInt(JavaPredictionCarry.State::playerEyeFluidContact)
                .reduce(0, (a, b) -> a | b);
        this.lastOnGround = this.passengerRideTick.onGround();
        this.player.onGround = this.lastOnGround.determinePessimistically();
    }

    public static int nextDebugIdentifier() {
        return flags.getAndIncrement() % 128 + 1;
    }

    private void handlePossibleRealities(PredictionResult result) {
        SimpleCollisionBox valid = null;
        if (this.lastPrediction != null) {
            valid = this.lastPrediction.getRealitiesExtent();
            if (valid != null) {
                float blockFriction = BlockProperties.getMaterialFriction(
                        result.getSimulationContext().getWorldData().getOnBlock());
                double trueFriction =
                        result.getSimulationContext().getLastOnGround().determinePessimistically()
                                ? blockFriction * 0.91
                                : 0.91;
                if (result.getSimulationContext().getWorldData().isInLava()) {
                    trueFriction = 0.5;
                }

                if (result.getSimulationContext().getWorldData().mayBeInWater()) {
                    trueFriction = 0.96;
                }

                if (result.getSimulationContext().usesFallFlyingMovement()) {
                    trueFriction = 0.99;
                }

                valid = new SimpleCollisionBox(
                        valid.minX * trueFriction,
                        0.0,
                        valid.minZ * trueFriction,
                        valid.maxX * trueFriction,
                        0.0,
                        valid.maxZ * trueFriction);
            }
        }

        for (PredictionResult reality : result.getRealities()) {
            if (reality.getInitialStartingVel().packetModifiersLength() != 0) {
                SimpleCollisionBox knockbackVel =
                        new SimpleCollisionBox(reality.getInitialStartingVel(), reality.getInitialStartingVel());
                if (valid == null) {
                    valid = knockbackVel;
                } else {
                    valid = valid.union(knockbackVel);
                }
            }
        }

        result.setRealitiesExtent(valid);
    }

    /**
     * The accepted travel that ends within LocalPlayer#sendPosition's movement threshold of xLast, the best one if it
     * does, else the one ending nearest; a travel ending farther away would have sent its position.
     */
    static PredictionResult travelWithinMovementThreshold(
            PredictionResult travelled, Vec3 position, Vec3 sent, double threshold) {
        double nearestSqr = threshold * threshold;
        if (sent.distanceToSqr(position.add(travelled.getAcceptedClosestToTarget())) <= nearestSqr) {
            return travelled;
        }
        PredictionResult nearest = null;
        List<PredictionResult> realities = travelled.getRealities();
        for (int i = 0, size = realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality.getFlagSeverity() != 0.0) continue;
            double distanceSqr = sent.distanceToSqr(position.add(reality.getAcceptedClosestToTarget()));
            if (distanceSqr <= nearestSqr) {
                nearestSqr = distanceSqr;
                nearest = reality;
            }
        }
        return nearest;
    }

    /** A hypothetical tick that stays at {@code withPos}, testing a player who stopped sending ticks. */
    public PredictionResult predictStationaryTick(Vec3 withPos, float xRot, float yRot) {
        this.predictingStationaryTick = true;
        try {
            return this.callPrediction(
                    Vec3.ZERO, withPos, withPos, true, xRot, yRot, null, MovementProfiles.forPlayer(this.player));
        } finally {
            this.predictingStationaryTick = false;
        }
    }

    /** Whether the prediction running now is {@link #predictStationaryTick}'s, which no client tick ran. */
    public boolean isPredictingStationaryTick() {
        return this.predictingStationaryTick;
    }

    /** Whether the prediction running now is judged against a position the client sent. */
    public boolean isPredictingReportedMove() {
        return this.predictingReportedMove;
    }

    /** Stages the onGround of a landing no movement carried, for the movement the server is about to receive. */
    private void stageUnsentLanding(PredictionResult result) {
        if (!this.landedUnsent
                || result == null
                || result.isExempt()
                || this.player.getSetbackTeleportUtil().isPendingSetback()) return;
        this.landedUnsent = false;
        this.player.packetStateData.stageDesiredOnGround(true);
    }

    /**
     * LocalPlayer#travel of a tick in the air that sent no movement and whose end the timer rejected. A client at rest
     * starts to fall in it and moves only in the next tick. A travel that does not end where it started is not one the
     * client kept to itself, and changes nothing.
     */
    public void travelRejectedSilentTick() {
        this.rejectedTravelPushed = false;
        boolean reportedOnGround = this.player.packetStateData.lastSendPositionOnGround;
        if (this.player.isBedrockMovement()
                || reportedOnGround
                || this.player.packetStateData.receivedMovementThisClientTick
                || this.player.packetStateData.hasPassengerRotationThisClientTick()
                || !this.player.localPlayerTicks()
                || !this.player.cameraEntity.isSelf()
                || this.player.compensatedEntities.getSelf().isRemovedFromLevel()
                || this.player.compensatedEntities.getSelf().inVehicle()
                || this.player.compensatedEntities.vehicles.hasClientPlayerPassengerState()
                || this.player.getSetbackTeleportUtil().isPendingSetback()) return;
        Vec3 position = new Vec3(this.player.x, this.player.y, this.player.z);
        // LocalPlayer#sendPosition sends a position that is not the one it last sent.
        Vec3 sent = this.player.packetStateData.lastSentTickPosition;
        if (sent != null && sent.distanceTo(position) > this.player.getMovementThreshold()) return;
        boolean groundBefore = this.player.onGround;
        this.player.onGround = false;
        boolean stopsFlying = this.player.packetStateData.flyingStopAfterTravel;
        this.keepsFlyingThroughTravel(false);
        this.judgesProbe = true;
        try {
            PredictionResult travel = this.callPrediction(
                    Vec3.ZERO,
                    position,
                    position,
                    true,
                    this.player.xRot,
                    this.player.yRot,
                    null,
                    MovementProfiles.forPlayer(this.player));
            if (travel.getFlags().isEmpty() && travel.getOffset() < SILENT_TRAVEL_OFFSET) {
                this.commitProbe(travel, Vec3.ZERO, false);
                this.rejectedTravelPushed = JavaBlockEntityPass.reportsAfterPass(this.player.getClientVersion());
            }
        } finally {
            this.judgesProbe = false;
            this.player.onGround = groundBefore;
            // Player#updatePlayerPose ends every tick, whether or not its travel is the client's.
            if (stopsFlying) this.player.refreshPlayerPose();
        }
    }

    private PredictionResult advanceNoPositionClientTick(Vec3 position, float xRot, float yRot) {
        // sendPosition emits StatusOnly if its cached ground bit changes. With no movement packet,
        // travel's reported ground is still that cache, even if last tick's later piston move or a correction
        // changed the actor's actual onGround. The start of travel remains this.lastOnGround in the context.
        boolean reportedOnGround = this.player.packetStateData.lastSendPositionOnGround;
        this.player.onGround = reportedOnGround;
        // A client in the air falls: one that stays where it is was not left there by its own travel.
        if (this.leftInAir && !reportedOnGround) this.lastOnGround = DesyncStatus.TRUE;
        this.leftInAir = false;
        // Minecraft#handleKeybinds of the next tick reads the ground this travel ends on.
        this.player.packetStateData.packetPlayerOnGround = reportedOnGround;
        this.moveAboveFloor = null;
        boolean flyingThroughTravel = this.keepsFlyingThroughTravel(this.player.onGround);
        // LocalPlayer#sendPosition withholds a move within 2.0E-4 of xLast; no travel reaches one past the guard.
        Vec3 sent = this.player.packetStateData.lastSentTickPosition;
        Vec3 end = sent == null || sent.equals(position) || sent.distanceToSqr(position) > TRAVEL_FLAG_DISTANCE_SQR
                ? position
                : sent;
        Vec3 movement = end == position ? Vec3.ZERO : end.subtract(position);
        MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
        if (this.unsentLook.holdsStated()
                && (this.unsentLook.taken()
                        || this.movesWithUnsentLook(movement, position, end, true, xRot, yRot, movementProfile))) {
            xRot = this.unsentLook.yaw();
            yRot = this.unsentLook.pitch();
        }
        PredictionResult result;
        this.judgesProbe = true;
        try {
            result = this.callPrediction(movement, position, end, true, xRot, yRot, null, movementProfile);
        } finally {
            this.judgesProbe = false;
        }
        if (this.lastSentLookProbe != null) this.unsentLook.withhold(this.lastSentLookProbe, result);
        this.lastSentLookProbe = null;
        this.handlePossibleRealities(result);
        this.player.compensatedEntities.vehicles.consumeVehicleSwitchPredictionOffset(result);
        boolean exactWithheldTravel = false;
        PredictionCommit tableCommit = null;
        if (!result.isExempt() && result.getFlags().isEmpty()) {
            Vec3 physical = JavaWithheldTravel.uniquePosition(
                    this.player, result, sent == null ? position : sent, this.player.getMovementThreshold());
            Vec3[] tables = physical != null
                    ? null
                    : JavaWithheldTravel.tablePositions(
                            this.player, result, sent == null ? position : sent, this.player.getMovementThreshold());
            if (tables != null) {
                // Each trig table travelled to its own end; the position takes the evaluated-first table's, and the
                // other table's state starts its next travel at its own end until a report tells them apart.
                boolean table = this.player.trigHandler.isPreferredVanillaMath();
                Vec3 own = tables[table ? 0 : 1];
                Vec3 other = tables[table ? 1 : 0];
                PredictionResult otherTravel = this.callPrediction(
                        other.subtract(position), position, other, true, xRot, yRot, null, movementProfile);
                PredictionResult travelled = this.callPrediction(
                        own.subtract(position), position, own, false, xRot, yRot, null, movementProfile);
                if (!travelled.isExempt()
                        && travelled.getFlags().isEmpty()
                        && !otherTravel.isExempt()
                        && otherTravel.getFlags().isEmpty()) {
                    tableCommit = this.tableCommit(
                            travelled,
                            own.subtract(position),
                            table,
                            otherTravel,
                            other.subtract(position),
                            other,
                            reportedOnGround,
                            movementProfile);
                }
                if (tableCommit != null) {
                    result = travelled;
                    movement = own.subtract(position);
                    end = own;
                    exactWithheldTravel = true;
                    this.handlePossibleRealities(result);
                }
            } else if (physical != null && !physical.equals(position)) {
                Vec3 physicalMovement = physical.subtract(position);
                PredictionResult travelled = this.callPrediction(
                        physicalMovement, position, physical, false, xRot, yRot, null, movementProfile);
                if (!travelled.isExempt() && travelled.getFlags().isEmpty()) {
                    result = travelled;
                    movement = physicalMovement;
                    end = physical;
                    exactWithheldTravel = true;
                    this.handlePossibleRealities(result);
                }
            } else if (physical != null && end != position) {
                // The travel ended where it started, short of the last sent position: LocalPlayer#sendPosition
                // withheld it, and the client stays where its earlier withheld travel left it.
                PredictionResult still = this.callPrediction(
                        Vec3.ZERO, position, position, false, xRot, yRot, null, movementProfile);
                if (!still.isExempt() && still.getFlags().isEmpty()) {
                    result = still;
                    movement = Vec3.ZERO;
                    end = position;
                    exactWithheldTravel = true;
                    this.handlePossibleRealities(result);
                }
            }
        }
        this.groundHold.apply(result);
        if (result.getFlags().isEmpty() && !result.isExempt() && !result.isGroundHeld()) {
            PredictionResult committed = result;
            if (end != position) {
                if (!exactWithheldTravel) {
                    // The withheld position lies anywhere within the threshold; the client is where it travelled.
                    PredictionResult travelled =
                            this.callPrediction(movement, position, end, false, xRot, yRot, null, movementProfile);
                    PredictionResult withheld = travelled.getFlags().isEmpty() && !travelled.isExempt()
                            ? travelWithinMovementThreshold(
                                    travelled, position, sent, this.player.getMovementThreshold())
                            : null;
                    if (withheld != null) {
                        withheld.setClientOnlyWorld(travelled.isClientOnlyWorld());
                        withheld.setClientLevelEnd(travelled.isClientLevelEnd());
                        withheld.setClientRestWorld(travelled.isClientRestWorld());
                        withheld.setServerStateWorld(travelled.isServerStateWorld());
                        this.handlePossibleRealities(withheld);
                        committed = withheld;
                        movement = withheld.getAcceptedClosestToTarget();
                        end = position.add(movement);
                    }
                }
                this.commitPlayerPosition(end);
            }
            this.callPredictionEndListeners(committed, null, end == position ? null : end);
            this.commitPredictionState(committed, end, movement, xRot, yRot, movementProfile, tableCommit);
            this.lastOnGround = DesyncStatus.fromBoolean(reportedOnGround);
        } else if (!result.isExempt() && (result.hasEffectiveFlags() || result.isGroundHeld())) {
            // LocalPlayer#sendPosition withholds a position only within 2.0E-4 of xLast and before the 20th tick, so
            // this tick ended there. Exact forward input can expose the violation as geometric offset as well
            // as InputKeys; every failed invariant must reach the normal listeners, just like a sent move.
            if (end != position) this.commitPlayerPosition(end);
            this.prepareFlaggedPrediction(result, movementProfile.shouldCreateVerboseLog(this.player, result));
            this.callPredictionEndListeners(result, null);
            this.commitPredictionState(result, end, movement, xRot, yRot, movementProfile);
            this.lastOnGround = DesyncStatus.fromBoolean(
                    result.getDesiredOnGround() == null ? reportedOnGround : result.getDesiredOnGround());
            // LocalPlayer#sendPosition sends StatusOnly whenever onGround changes. A tick that landed and sent no
            // movement gave the server no onGround, so the next movement carries it.
            if (this.predictingAtTickEnd && !reportedOnGround && Boolean.TRUE.equals(result.getDesiredOnGround())) {
                this.landedUnsent = true;
            }
        } else if (result.isExempt()) {
            // An exempt tick still ran LocalPlayer#tick, so it commits its simulated travel as a sent exempt move does.
            if (end != position) this.commitPlayerPosition(end);
            this.callPredictionEndListeners(result, null);
            this.commitPredictionState(result, end, movement, xRot, yRot, movementProfile);
            this.lastOnGround = DesyncStatus.fromBoolean(reportedOnGround);
        }
        if (flyingThroughTravel) {
            this.stopFlyingAfterTravel();
        }

        return result;
    }

    /**
     * A client tick while another entity is the camera (ClientPacketListener#handleSetCamera). Unless isControlledCamera,
     * LocalPlayer#sendPosition sends nothing but its sprint change, so this tick end bounds no position: neither the
     * 2.0E-4 threshold nor positionReminder applies. LocalPlayer#tick still travelled, by LivingEntity#applyInput's
     * decayed xxa/zza and kept jumping, at a look the client no longer reports. Holding neither, outside flight, that
     * travel is the engine's own where its candidates agree: commit it as the client's position. Otherwise the position
     * is unknown until the client reports one, and nothing is predicted.
     */
    private void advanceCameraClientTick(Vec3 position, float xRot, float yRot) {
        if (this.cameraTravelUnknown || this.player.isFlying || !this.passengerRideTick.keepsNoInput(this.player)) {
            this.loseCameraTravel();
            return;
        }
        MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
        PredictionResult probe =
                this.callPrediction(Vec3.ZERO, position, position, true, xRot, yRot, null, movementProfile);
        this.player.compensatedEntities.vehicles.consumeVehicleSwitchPredictionOffset(probe);
        JavaUnreportedTravel.End end = probe.isExempt() ? null : JavaUnreportedTravel.unique(this.player, probe, null);
        if (end == null) {
            this.loseCameraTravel();
            return;
        }
        Vec3 movement = end.position().subtract(position);
        // Entity#move set onGround; sendPosition's cached ground bit stays the one it last sent.
        this.player.onGround = end.onGround();
        PredictionResult travelled =
                this.callPrediction(movement, position, end.position(), false, xRot, yRot, null, movementProfile);
        if (travelled.isExempt() || !travelled.getFlags().isEmpty()) {
            this.loseCameraTravel();
            return;
        }
        this.handlePossibleRealities(travelled);
        this.commitPlayerPosition(end.position());
        this.callPredictionEndListeners(travelled, null);
        this.commitPredictionState(travelled, end.position(), movement, xRot, yRot, movementProfile);
        this.lastOnGround = DesyncStatus.fromBoolean(end.onGround());
    }

    /**
     * The camera tick's travel ran where the engine cannot follow. Unless Player#tick made it noPhysics, its Entity#move
     * applied and cleared the stuck multiplier, and Player#makeStuckInBlock set one again unless the tick flew.
     */
    private void loseCameraTravel() {
        this.cameraTravelUnknown = true;
        if (this.isClientSpectator()) return;
        this.cameraTickClearedStuckSpeed = this.player.isFlying;
        if (!(this.profileCarry instanceof JavaPredictionCarry carry)) return;
        this.profileCarry = this.player.isFlying
                ? carry.withoutStuckSpeed()
                : carry.withOrWithoutStuckSpeed(this.lastRequiredStuckSpeed());
    }

    private Vec3 lastRequiredStuckSpeed() {
        if (this.lastPrediction == null || this.lastPrediction.getSimulationContext() == null) return null;
        var stuck = this.lastPrediction.getSimulationContext().getWorldData().getStuckSpeed();
        return stuck == null ? null : stuck.getStuckSpeedMultiplier();
    }

    /**
     * Player#isSpectator on the client, which Player#tick copies into noPhysics: AbstractClientPlayer#gameMode reads the
     * local player's own PlayerInfo, not the game mode a game_event sets.
     */
    private boolean isClientSpectator() {
        return this.player.compensatedEntities.clientPlayerModes.localPlayerSpectates(this.player.playerUUID);
    }

    /**
     * Where {@code root}, the root the local player controls, ends a client tick that sends no MoveVehicle, staged as
     * one: its travel from {@code from} with the rider holding neither xxa/zza nor jumping, where the engine's
     * candidates agree on it and it moves as the engine's own; otherwise null. The staged report claims the end's
     * Entity#onGround; nothing is committed.
     */
    public JavaUnreportedTravel.End unreportedVehicleTravel(PacketEntity root, Vec3 from, float yaw, float pitch) {
        if (!this.passengerRideTick.movementInputs().getFirst().equals(Vec3.ZERO) || this.passengerRideTick.jumping())
            return null;
        MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
        boolean onGround = this.player.onGround;
        this.player.onGround = this.movementStartOnGround(onGround);
        try {
            PredictionResult probe =
                    this.callPrediction(Vec3.ZERO, from, from, true, yaw, pitch, null, movementProfile);
            JavaUnreportedTravel.End end =
                    probe.isExempt() ? null : JavaUnreportedTravel.unique(this.player, probe, root);
            if (end == null) return null;
            this.player.packetStateData.vehicleMovementReportedOnGround = end.onGround();
            PredictionResult travelled = this.callPrediction(
                    end.position().subtract(from), from, end.position(), true, yaw, pitch, null, movementProfile);
            return travelled.isExempt() || !travelled.getFlags().isEmpty() ? null : end;
        } finally {
            this.player.onGround = onGround;
        }
    }

    /**
     * One commit of a withheld travel whose end depends on the trig table: {@code own}'s states, tied to {@code table},
     * and {@code other}'s, tied to the other table and starting their next travel at {@code otherEnd}. Null when either
     * commit carries no complete state.
     */
    private PredictionCommit tableCommit(
            PredictionResult own,
            Vec3 ownMovement,
            boolean table,
            PredictionResult other,
            Vec3 otherMovement,
            Vec3 otherEnd,
            boolean onGround,
            MovementProfile movementProfile) {
        MovementEngine engine = MovementEngines.requireForProfile(movementProfile);
        PredictionCommit ownCommit =
                engine.commitNextTick(this.player, own, this.lastPrediction, ownMovement, this.profileCarry);
        PredictionCommit otherCommit =
                engine.commitNextTick(this.player, other, this.lastPrediction, otherMovement, this.profileCarry);
        if (!(ownCommit.carry() instanceof JavaPredictionCarry ownCarry)
                || !(otherCommit.carry() instanceof JavaPredictionCarry otherCarry)
                || ownCarry.actor() != otherCarry.actor()
                || ownCarry.states().isEmpty()
                || otherCarry.states().isEmpty()) return null;
        // LocalPlayer#sendPosition's cached ground is the next travel's start for either end.
        var anchor = new JavaPredictionCarry.PistonStart(
                otherEnd,
                onGround,
                other.getSimulationContext().getWorldData().getMainSupportingBlockPos(),
                this.getPistonDeltas(ownCarry.actor()));
        var states = new ArrayList<JavaPredictionCarry.State>();
        for (var state : ownCarry.states())
            if (state.vanillaMath() == null || state.vanillaMath() == table) states.add(state.withVanillaMath(table));
        for (var state : otherCarry.states())
            if (state.vanillaMath() == null || state.vanillaMath() != table)
                states.add(state.withVanillaMath(!table).withPistonStart(anchor));
        var velocities = new LinkedHashSet<Vec3>();
        for (var state : states) velocities.add(state.velocity());
        return new PredictionCommit(
                new JavaPredictionCarry(ownCarry.actor(), ownCarry.fallDistance(), states, ownCarry.powderContact()),
                velocities);
    }

    // LocalPlayer#aiStep stops flight after a grounded travel; any other stop is the double-jump toggle before it.
    /**
     * The length of the longest travel among every candidate the engine simulated for this tick, widened only by the
     * floating-point rounding of the report {@code to} minus {@code origin}.
     */
    private static double longestTravel(PredictionResult result, Vec3 origin, Vec3 to, Vec3 reported) {
        double longest = travel(result).lengthSqr();
        for (PredictionResult candidate : result.getAnyReality()) {
            longest = Math.max(longest, travel(candidate).lengthSqr());
        }
        return Math.sqrt(longest) + JavaMathRouter.positionRounding(origin, to, reported);
    }

    /** The candidate's whole tick: the moves before its travel, such as a riptide release's lift, then the travel. */
    private static Vec3 travel(PredictionResult candidate) {
        SimulationContext context = candidate.getSimulationContext();
        return context.getPreTravelMovement()
                .add(candidate.getAcceptedClosestToTarget().multiply(context.getLastStuckSpeed()));
    }

    /**
     * The client handled the column at the chunk position, sent while {@code lastBeforeSend} was the last move, by the
     * time it answered the column's proof. A column sent before the last move can be in the world that tick's
     * LivingEntity#aiStep applyEffectsFromBlocks ran in, so the next move may take a stuck block it holds; one sent
     * after it cannot.
     */
    public void handleColumnLanded(int chunkX, int chunkZ, PredictionResult lastBeforeSend) {
        PredictionResult last = this.lastPrediction;
        if (last == null || last == lastBeforeSend || last.isInFlightWorld()) return;
        // Entity#isAffectedByBlocks is false with noPhysics.
        if (this.isClientSpectator()) return;
        var self = this.player.compensatedEntities.getSelf();
        if (this.player.isBedrockMovement() || self.inVehicle()) return;
        if (!(this.profileCarry instanceof JavaPredictionCarry carry) || carry.actor() != self) return;
        SimulationContext context = last.getSimulationContext();
        if (context == null || !JavaMovementEngine.contextUsesExactEffects(context)) return;
        SimpleCollisionBox reach = context.getToMaximumExtent().expand(1.0);
        int minX = chunkX << 4;
        int minZ = chunkZ << 4;
        if (reach.maxX < minX || reach.minX > minX + 16 || reach.maxZ < minZ || reach.minZ > minZ + 16) return;
        this.profileCarry = JavaMovementEngine.withStuckStatesFromCurrentWorld(this.player, last, carry);
    }

    private boolean keepsFlyingThroughTravel(boolean onGround) {
        if (!this.player.packetStateData.flyingStopAfterTravel) return false;
        if (onGround && !FlightToggle.stopsBeforeTravel(this.player)) return true;
        this.player.packetStateData.flyingStopAfterTravel = false;
        this.player.isFlying = false;
        return false;
    }

    /** The travel a flight stop was sent after has run. */
    public void stopFlyingAfterTravel() {
        this.player.packetStateData.flyingStopAfterTravel = false;
        this.player.isFlying = false;
        this.player.refreshPlayerPose();
    }

    private PredictionResult callPrediction(
            Vec3 target,
            Vec3 from,
            Vec3 to,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        this.lastOnGround = this.groundHold.startGround(this.lastOnGround);
        PredictionResult result = this.getPredictionResult(
                this.player,
                this.validPlayerStartingVels,
                this.lastPrediction,
                target,
                from,
                to,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        if (this.isExempt(movementProfile, result.getSimulationContext())) {
            result.exempt();
        }

        return result;
    }

    private boolean isDesync(PredictionResult result) {
        if (this.lastMovementWasSetback && result.getInitialStartingVel().isJump()) {
            boolean onGround = this.player.isBedrockMovement()
                    ? BedrockSetbackJumpGuard.hasSupportAtStart(this.player, result)
                    : Collisions.collide(this.player, 0.0, -1.0E-7, 0.0, false).y == 0.0;
            if (!onGround) {
                this.logDesyncTrace("T0");
                return true;
            }
        }

        if (this.player.getSetbackTeleportUtil().tooFarFromUnloadedChunk()) {
            this.logDesyncTrace("T1");
            return true;
        }

        if (this.player.getSetbackTeleportUtil().isBlockingOffsets()) {
            SetbackTeleportUtil setbackUtil = this.player.getSetbackTeleportUtil();
            boolean awaitingSetback = setbackUtil.isPendingSetback();
            if (!awaitingSetback) {
                setbackUtil.executeForceResync("offsets");
                this.logDesyncTrace("T2 | " + awaitingSetback);
            }

            return true;
        } else {
            return false;
        }
    }

    private void logDesyncTrace(String marker) {
        if (this.player.getSetbackTeleportUtil().isDebug()) {
            LogUtil.warn(this.player.getName() + " : " + marker);
        }
    }

    private void dumpRecentFlagsWhenDebugging(PredictionResult prediction) {
        if (this.player.getSetbackTeleportUtil().isDebug()) {
            LogUtil.info("Recent flags: (" + prediction.getFlagSeverity() + ") ");

            for (Flag entry : prediction.getFlags()) {
                String verboseText = entry.getVerbose().getString();
                LogUtil.info(entry.getCheck().getCheckName() + ": severity=" + entry.getSeverity() + " verbose="
                        + verboseText);
            }
        }
    }

    private void callPredictionEndListeners(PredictionResult result) {
        this.callPredictionEndListeners(result, null);
    }

    private void callPredictionEndListeners(PredictionResult result, PredictionCommit preparedCommit) {
        this.callPredictionEndListeners(result, preparedCommit, null);
    }

    private void callPredictionEndListeners(
            PredictionResult result, PredictionCommit preparedCommit, Vec3 withheldPosition) {
        this.player.compensatedEntities.vehicles.consumeVehicleSwitchPredictionOffset(result);
        PredictionComplete complete = new PredictionComplete(result, preparedCommit, withheldPosition);
        this.player.checkManager.onPredictionFinish(complete);
        // The state a Cult Log reads moves on from here.
        if (result != null) result.closeLog();
    }

    public boolean isExempt() {
        MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
        return this.isExempt(movementProfile, null);
    }

    private boolean isExempt(MovementProfile movementProfile, SimulationContext context) {
        return this.isMovementModeExempt(movementProfile, context)
                || this.player.getSetbackTeleportUtil().shouldBlockMovement();
    }

    private boolean isMovementModeExempt(MovementProfile movementProfile, SimulationContext context) {
        boolean flyingExempt = movementProfile.usesFlyingExemption(this.player)
                && (this.player.isFlying
                        || this.lastFlying.hasOccurredSince(2)
                        || movementProfile.startsFlyingExemptionThisFrame(this.player, context));
        return flyingExempt || this.player.gamemode == GameMode.SPECTATOR;
    }

    public void handleRespawn() {
        this.keptVelocityTurn = null;
        this.leftInAir = false;
        this.groundHold.reset();
        this.lastOnGround = DesyncStatus.FALSE;
        this.landedUnsent = false;
        this.lastFlying.setRaw(20);
        this.lastSneaking = false;
        this.player.packetStateData.bedrockTranslatedMovement.clear();
        if (this.player.bedrockState != null) {
            this.lastMovementWasSetback = false;
        }
        // A Java respawn is not a Bedrock LocalPlayer construction boundary.
        // Bedrock metadata and position resets arrive through their own ordered
        // bridge events. The persistent camera and water components survive.
        if (!this.player.isBedrockMovement()) {
            this.bedrockSleepingStateObserved = false;
            this.profileCarry = null;
            // Entity#stuckSpeedMultiplier starts at Vec3.ZERO on the new LocalPlayer.
            this.lastPredictionOfReplacedPlayer =
                    this.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11);
            // Respawn constructs a fresh LocalPlayer, even when its synchronized entity data is retained.
            this.lastWorldEyeFluidContact = 0;
            // A respawn constructs a new LocalPlayer, whose Entity#pistonDeltas start empty.
            this.pistonDeltas = ClientPistonDeltas.NONE;
            this.clearRecordedMoves();
            this.player.checkManager.getWorldBorder().setUncertainGather(false);
        }
    }

    public PredictionResult getPredictionResult(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot) {
        return this.getPredictionResult(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                null,
                MovementProfiles.forPlayer(player));
    }

    public PredictionResult getPredictionResult(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        var previousFluidOrder = player.clientFluidTagOrder;
        // A time-based border lerp makes every collision read the clock, so a memoised one could go stale.
        stepCollisionMemo.open(!player.isBedrockMovement()
                && player.checkManager.getWorldBorder().hasClockIndependentDiameter());
        player.compensatedEntities.beginMovementPositionReads();
        scratch.openKeptHandlers();
        try {
            return predictClientOnlyBlocks(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
        } finally {
            player.compensatedEntities.endMovementPositionReads();
            stepCollisionMemo.close();
            scratch.closeKeptHandlers();
            player.clientFluidTagOrder = previousFluidOrder;
        }
    }

    /**
     * The prediction in the engine's world and, when it flags while the client holds block states the server does not
     * have, in the ClientLevel with those states: MultiPlayerGameMode#useItemOn and #useItem write their prediction
     * whether or not the server receives the use, and the client collides with it until it applies the correction. A
     * movement only the second world accepts rests on a state the server does not have; GhostBlockMitigator resyncs
     * the client, so it reaches neither the server nor the safe position. It is tried only where that resync is sent.
     *
     * <p>Before it, the movement is predicted with each block of {@link CompensatedWorld#placedBlocksMeeting} alone:
     * the server received that placement and a vanilla client stands on the block until it applies the
     * acknowledgement. A movement such a world accepts is the client's; it is no safe position.
     *
     * <p>A movement that flags beside a placement the client has not ended is predicted with the server's states at
     * the positions predicted for it: the client holds those wherever its own prediction changed nothing.
     * GhostBlockMitigator resyncs that movement as well.
     *
     * <p>Last, it is predicted without the block a START may have broken at once with a slot the client has yet to
     * send ({@link UnsentSlotStart#holdBroken}); a movement that accepts leaves the break held.
     */
    private PredictionResult predictClientOnlyBlocks(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        PredictionResult selected = predictKeptFloor(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        CompensatedWorld world = player.compensatedWorld;
        if (testing && !this.judgesProbe
                || player.isBedrockMovement()
                || selected.isExempt()
                || this.isExempt(movementProfile, selected.getSimulationContext())) return selected;
        if (selected.getFlags().isEmpty()) {
            if (!world.holdsClientOnlyMeeting(start, end)) return selected;
            return continueInClientLevel(
                    player,
                    selected,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
        }
        if (!player.getSetbackTeleportUtil().resyncsClient()) return selected;
        boolean pending = world.hasPendingBlockPredictions()
                && player.getGhostBlockMitigator().meetsPendingPlacement(start, end);
        boolean preferred = this.preferInFlight;
        long[] placed = world.placedBlocksMeeting(start, end);
        for (int view = 0; view < placed.length + 3; view++) {
            boolean rest = view < placed.length;
            boolean broken = view == placed.length + 2;
            boolean clientOnly = view == placed.length || broken;
            if (broken) {
                if (!world.unsentSlotStart().holdBroken(start, end)) continue;
            } else if (!rest && (clientOnly ? !world.holdsClientOnly() : !pending)) continue;
            // The memo holds colliders gathered in the other world.
            stepCollisionMemo.clear();
            if (rest) world.setRestView(placed[view], true);
            else if (clientOnly) world.setClientOnlyView(true);
            else world.setServerStateView(true);
            try {
                PredictionResult other = predictInFlightColumns(
                        player,
                        startingVel,
                        lastPrediction,
                        target,
                        start,
                        end,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile);
                if (other.getFlags().isEmpty()) {
                    if (rest) {
                        world.restOn(placed[view]);
                        other.setClientRestWorld(true);
                    } else if (clientOnly) other.setClientOnlyWorld(true);
                    else other.setServerStateWorld(true);
                    return other;
                }
                this.preferInFlight = preferred;
            } finally {
                world.setRestView(false);
                world.setClientOnlyView(false);
                world.setServerStateView(false);
                stepCollisionMemo.clear();
            }
            if (broken) world.unsentSlotStart().releaseBroken();
        }
        return selected;
    }

    /**
     * The movement {@code selected} the engine's world accepts, predicted again in the ClientLevel with the states only
     * the client holds: Entity#baseTick, LivingEntity#travel and Entity#applyEffectsFromBlocks read the ClientLevel, so a
     * movement both levels accept ends in the state the client reached in its own. A movement only the ClientLevel
     * rejects keeps the engine's world.
     */
    private PredictionResult continueInClientLevel(
            CultPlayer player,
            PredictionResult selected,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        CompensatedWorld world = player.compensatedWorld;
        boolean preferred = this.preferInFlight;
        // The memo holds colliders gathered in the other world.
        stepCollisionMemo.clear();
        world.setClientOnlyView(true);
        try {
            PredictionResult client = predictInFlightColumns(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            if (client.getFlags().isEmpty() && !client.isExempt()) {
                client.setClientLevelEnd(true);
                return client;
            }
            this.preferInFlight = preferred;
            return selected;
        } finally {
            world.setClientOnlyView(false);
            stepCollisionMemo.clear();
        }
    }

    /**
     * {@link #predictInFlightColumns}, and when it fails while the client claims to stand on a column the server has
     * not sent, the same with a floor at the claimed level in every such column: LivingEntity#travel on terrain the
     * client kept from an earlier visit.
     */
    private PredictionResult predictKeptFloor(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        PredictionResult selected = predictInFlightColumns(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        if (selected.getFlags().isEmpty() || !this.groundHold.standsOnKeptFloor(selected)) return selected;
        CompensatedWorld world = player.compensatedWorld;
        // The memo holds colliders gathered in the other world.
        stepCollisionMemo.clear();
        world.setInFlightView(true);
        world.showKeptFloor((int) end.y);
        try {
            PredictionResult kept = predictBorderGathers(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                        testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            if (!kept.getFlags().isEmpty() || kept.isExempt()) return selected;
            kept.setInFlightWorld(true);
            kept.setKeptFloorWorld(true);
            return kept;
        } finally {
            world.hideKeptFloor();
            world.setInFlightView(false);
            stepCollisionMemo.clear();
        }
    }

    /**
     * The prediction in the engine's world and, inside a teleport's window while a column under the box is not proven,
     * in the world with the columns the server sent as it sent them, whose proofs are in flight: a client that has
     * handled the packets stands and walks on them before its answer arrives. The second world is tried when the first
     * prediction flags after reading such a column, and the better candidate is kept; a movement accepted in either
     * world keeps that world first for the next predictions of the window. A movement the sent world accepts and the
     * engine's world rejects shows the client holds a sent column it read: the oldest such column under the moving box
     * (or of all it read, when none is under it) and every column sent before it stay as sent in both worlds for the
     * rest of the window.
     */
    private PredictionResult predictInFlightColumns(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        if (player.isBedrockMovement() || !this.groundHold.inFlightWorld()) {
            this.preferInFlight = false;
            return predictBorderGathers(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
        }
        CompensatedWorld world = player.compensatedWorld;
        boolean preferred = this.preferInFlight;
        boolean chosen = preferred;
        PredictionResult selected = null;
        world.watchInFlight();
        world.setInFlightView(preferred);
        try {
            selected = predictBorderGathers(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            selected.setInFlightWorld(preferred);
            if (!world.readInFlight() || selected.getFlags().isEmpty() || selected.isExempt()) {
                if (testing || !preferred || !world.readInFlight() || !acceptedInFlight(selected)) return selected;
                long held = oldestInFlightReadUnder(player, start, end);
                var border = player.checkManager.getWorldBorder();
                boolean gather = border.getUncertainGather();
                // The memo holds colliders gathered in the other world.
                stepCollisionMemo.clear();
                world.setInFlightView(false);
                try {
                    PredictionResult engine = predictBorderGathers(
                            player,
                            startingVel,
                            lastPrediction,
                            target,
                            start,
                            end,
                            false,
                            xRot,
                            yRot,
                            authoredMovementFrame,
                            movementProfile);
                    if (!acceptedInFlight(engine)) world.handledInFlightThrough(held);
                } finally {
                    border.setUncertainGather(gather);
                }
                return selected;
            }
            // The memo holds colliders gathered in the other world.
            stepCollisionMemo.clear();
            world.setInFlightView(!preferred);
            world.watchInFlight();
            PredictionResult other = predictBorderGathers(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            other.setInFlightWorld(!preferred);
            if (JavaMovementEngine.INSTANCE.isBetterCandidate(other, selected)) {
                selected = other;
                chosen = !preferred;
            }
            if (!testing && chosen && !preferred && acceptedInFlight(selected)) {
                world.handledInFlightThrough(oldestInFlightReadUnder(player, start, end));
            }
            return selected;
        } finally {
            world.setInFlightView(false);
            world.stopWatchingInFlight();
            stepCollisionMemo.clear();
            if (!testing && selected != null) this.preferInFlight = selected.getFlags().isEmpty() ? chosen : preferred;
        }
    }

    /** The distinct travels per simulation context whose debug allowance gap is read as velocity too. */
    private static final int DEBUG_READ_TRAVELS = 4;

    /**
     * The debug allowance's gap may have been deltaMovement, and the allowance can make several travels fit. The
     * distinct travels it moved that were nearest the report before it ran, a few per simulation context, read their
     * gap as velocity too, even one a check flagged (a NoFall a landing reading would clear), and those readings
     * compete as candidates. Every family that explains the report as well as the winner is carried with it: the
     * allowance cannot tell them apart.
     */
    private PredictionResult withDebugVelocityReadings(
            MovementEngine engine,
            PredictionResult best,
            PredictionResult lastPrediction,
            List<PredictionResult> alternativeRealities,
            List<PredictionResult> invalidOrValidRealities) {
        var travels = new ArrayList<PredictionResult>();
        for (PredictionResult candidate : invalidOrValidRealities)
            if (candidate.getValidMovements().readsDebugVelocity(invalidOrValidRealities)) travels.add(candidate);
        travels.sort(Comparator.comparingDouble(PredictionResult::getOffset)
                .thenComparingDouble(PredictionResult::selectionOffset)
                .thenComparingDouble(PredictionResult::getFlagSeverity));
        var perContext = new IdentityHashMap<SimulationContext, Integer>();
        for (PredictionResult candidate : travels) {
            if (perContext.merge(candidate.getSimulationContext(), 1, Integer::sum) > DEBUG_READ_TRAVELS) continue;
            for (PredictionResult reading : candidate.getValidMovements().debugVelocityReadings()) {
                engine.evaluateCandidate(this.player, reading);
                this.flagger.handleResult(reading, lastPrediction);
                if (reading.getFlagSeverity() == 0.0) alternativeRealities.add(reading);
                invalidOrValidRealities.add(reading);
                if (engine.isBetterCandidate(reading, best)) best = reading;
            }
        }
        if (best.getFlagSeverity() != 0.0) return best;
        // PredictionResult's equality reads its candidate lists, which hold it: collect by identity.
        var carried = new ArrayList<PredictionResult>();
        addAllOnce(carried, best.getValidMovements().debugFamily());
        for (PredictionResult candidate : invalidOrValidRealities) {
            if (candidate.getFlagSeverity() != 0.0
                    || candidate.getOffset() > best.getOffset() + 1.0E-9
                    || candidate.selectionOffset() > best.selectionOffset() + 1.0E-9) continue;
            List<PredictionResult> family = candidate.getValidMovements().debugFamily();
            addAllOnce(carried, family.isEmpty() ? List.of(candidate) : family);
        }
        // Candidates that moved the same travel in the same context commit the same states.
        var distinct = new ArrayList<PredictionResult>(carried.size());
        for (PredictionResult candidate : carried)
            if (candidate == best || !sameTravelEarlier(carried, candidate)) distinct.add(candidate);
        if (distinct.size() > 1) best.getValidMovements().carryDebugReadings(List.copyOf(distinct));
        return best;
    }

    private static boolean sameTravelEarlier(List<PredictionResult> carried, PredictionResult candidate) {
        for (PredictionResult other : carried) {
            if (other == candidate) return false;
            if (other.getSimulationContext() == candidate.getSimulationContext()
                    && other.getValidMovements().sameTravel(candidate.getValidMovements())) return true;
        }
        return false;
    }

    private static void addAllOnce(List<PredictionResult> into, List<PredictionResult> from) {
        for (PredictionResult result : from) {
            boolean present = false;
            for (PredictionResult other : into) present |= other == result;
            if (!present) into.add(result);
        }
    }

    /** Replays and all candidates for one accepted Java/Bedrock tick share the same debug choice. */
    private boolean shouldApplyDebugUncertainty() {
        Vec3 radius = this.player.debugUncertainty;
        if (radius.x == 0 && radius.y == 0 && radius.z == 0) return false;
        double chance = this.player.debugUncertaintyChancePercent;
        if (chance >= 100.0D) return true;
        if (chance <= 0.0D) return false;
        int tick = this.player.packetStateData.acceptedClientTick;
        if (this.debugUncertaintyTick != tick) {
            this.debugUncertaintyTick = tick;
            this.debugUncertaintyOnTick = ThreadLocalRandom.current().nextDouble(100.0D) < chance;
        }
        return this.debugUncertaintyOnTick;
    }

    private static boolean acceptedInFlight(PredictionResult result) {
        return result.getFlags().isEmpty() || result.isExempt();
    }

    /**
     * {@link CompensatedWorld#oldestInFlightRead} over the columns of the blocks the player's box touches from
     * {@code start} to {@code end}.
     */
    private static long oldestInFlightReadUnder(CultPlayer player, Vec3 start, Vec3 end) {
        SimpleCollisionBox from = GetBoundingBox.getCollisionBoxForPlayer(player, start.x, start.y, start.z);
        SimpleCollisionBox to = GetBoundingBox.getCollisionBoxForPlayer(player, end.x, end.y, end.z);
        return player.compensatedWorld.oldestInFlightRead(
                (int) Math.floor(Math.min(from.minX, to.minX) - 1.0E-7) >> 4,
                (int) Math.floor(Math.max(from.maxX, to.maxX) + 1.0E-7) >> 4,
                (int) Math.floor(Math.min(from.minZ, to.minZ) - 1.0E-7) >> 4,
                (int) Math.floor(Math.max(from.maxZ, to.maxZ) + 1.0E-7) >> 4);
    }

    /**
     * The prediction with the border gather the last prediction followed where the border the client holds leaves
     * WorldBorder#isInsideCloseToBorder open, and with the other gather when that one fails. An accepted movement keeps
     * its gather for the next predictions.
     */
    private PredictionResult predictBorderGathers(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        var border = player.checkManager.getWorldBorder();
        boolean preferred = border.getUncertainGather();
        border.watchUncertainGather();
        PredictionResult selected = predictSwimStarts(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        if (!border.readUncertainGather()) return selected;
        if (!selected.getFlags().isEmpty() && !selected.isExempt()) {
            boolean chosen = preferred;
            stepCollisionMemo.clear();
            border.setUncertainGather(!preferred);
            try {
                PredictionResult other = predictSwimStarts(
                        player,
                        startingVel,
                        lastPrediction,
                        target,
                        start,
                        end,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile);
                if (JavaMovementEngine.INSTANCE.isBetterCandidate(other, selected)) {
                    selected = other;
                    chosen = !preferred;
                }
            } finally {
                border.setUncertainGather(!testing && selected.getFlags().isEmpty() ? chosen : preferred);
            }
        }
        // A movement simulated on a gather the client's border leaves open shows no loader build.
        selected.getSimulationContext().setLoaderBuildShown(false);
        selected.getSimulationContext().setOpenBorderGather(true);
        return selected;
    }

    /**
     * The prediction by the rule the player last started a swim on, and by the other one the client may follow when that
     * one fails in a tick whose swim they disagree on. An accepted movement keeps its rule for the next predictions.
     */
    private PredictionResult predictSwimStarts(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        var fluids = player.loaderFluids;
        boolean preferred = fluids.prefersOtherSwimStart();
        try {
            fluids.selectSwimStart(preferred);
            PredictionResult selected = predictSwimEnds(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            if (!fluids.swimStartOpen() || selected.getFlags().isEmpty() || selected.isExempt()) return selected;
            fluids.selectSwimStart(!preferred);
            PredictionResult other = predictSwimEnds(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            if (!JavaMovementEngine.INSTANCE.isBetterCandidate(other, selected)) return selected;
            if (!testing && other.getFlags().isEmpty()) fluids.preferSwimStart(!preferred);
            return other;
        } finally {
            fluids.selectSwimStart(fluids.prefersOtherSwimStart());
        }
    }

    /**
     * The prediction of a swimmer an attack may have taken out of the swim. Player#causeExtraKnockback damps
     * deltaMovement and clears the sprint together, before Entity#baseTick's updateSwimming, so the client that was
     * damped travels this tick out of the swim. Only a movement that client makes and no undamped swimmer does ends
     * the engine's swim.
     */
    private PredictionResult predictSwimEnds(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        PredictionResult selected = predict(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        int certain = player.minPlayerAttackSlow;
        int possible = player.maxPlayerAttackSlow;
        if (possible <= certain
                || !player.knowsActingPose()
                || selected.isExempt()
                || !selected.getSimulationContext().getWorldData().isSwimming()) return selected;
        // Out of the swim with its eye out of the water, LocalPlayer#aiStep cannot sprint again: that client would have
        // announced STOP_SPRINTING.
        if (player.isSprinting
                && !selected.getSimulationContext().getWorldData().isUnderwater()
                && !this.isLastWorldEyeInWater()) return selected;
        try {
            player.sprintState.assumeAttackReset(true);
            PredictionResult ended = predict(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            player.sprintState.assumeAttackReset(false);
            if (!ended.getFlags().isEmpty()) return selected;
            if (!selected.getFlags().isEmpty()) return ended;
            player.maxPlayerAttackSlow = certain;
            PredictionResult kept = predict(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            return kept.getFlags().isEmpty() ? selected : ended;
        } finally {
            player.sprintState.assumeAttackReset(false);
            player.maxPlayerAttackSlow = possible;
        }
    }

    /** Whether LocalPlayer#canStartSprinting certainly lets a client on foot sprint by its food, effects and use. */
    private boolean mayStartSprinting(CultPlayer player) {
        return (player.food > 6 || player.canFly)
                && !player.compensatedEntities.hasPotionEffect(MovementEffect.BLINDNESS)
                && !player.isSneaking
                && !player.isClientUsingItem()
                && (this.lastPrediction == null
                        || !this.lastPrediction
                                .getSimulationContext()
                                .getWorldData()
                                .isInWater());
    }

    /**
     * The prediction on the claimed mod loader's build the player last followed, and on its other build when that one
     * fails or the movement is one the client sent, over a fluid current the two disagree on. An accepted movement
     * keeps its build for the next ticks; one only its build explains shows the client's build.
     */
    private PredictionResult predict(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        var fluids = player.loaderFluids;
        boolean preferred = fluids.prefersWithoutCurrent();
        try {
            fluids.select(preferred);
            fluids.watch();
            PredictionResult selected = predictTables(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            if (!fluids.decided() || !fluids.buildsApart() || selected.isExempt()) return selected;
            boolean clean = selected.getFlags().isEmpty();
            boolean shows = !testing && this.predictingReportedMove;
            if (!clean || shows) {
                fluids.select(!preferred);
                PredictionResult other = predictTables(
                        player,
                        startingVel,
                        lastPrediction,
                        target,
                        start,
                        end,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile);
                boolean otherClean = other.getFlags().isEmpty();
                if (!clean && JavaMovementEngine.INSTANCE.isBetterCandidate(other, selected)) selected = other;
                if (shows && clean != otherClean && selected.getFlags().isEmpty())
                    selected.getSimulationContext().setLoaderBuildShown(true);
            }
            if (!testing && selected.getFlags().isEmpty())
                fluids.prefer(selected.getSimulationContext().isLoaderWithoutCurrent());
            return selected;
        } finally {
            // Outside a prediction the player's own build is the one simulated.
            fluids.select(fluids.prefersWithoutCurrent());
        }
    }

    private PredictionResult predictTables(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        if (MovementEngines.requireForProfile(movementProfile) != JavaMovementEngine.INSTANCE) {
            PredictionResult result = predictOnce(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            movementProfile.evaluatePredictionResult(player, result);
            return result;
        }
        var trig = player.trigHandler;
        Boolean previousRequest = trig.getPredictionMath();
        boolean previousMath = trig.isVanillaMath();
        boolean preferred = trig.isPreferredVanillaMath();
        // States each trig table left travel only with that table: both attempts run while both remain.
        boolean carriesPreferred = carriesTable(preferred);
        boolean carriesOther = carriesTable(!preferred);
        if (carriesOther && !carriesPreferred && !carriesUntagged()) preferred = !preferred;
        try {
            trig.setPredictionMath(preferred);
            trig.setVanillaMath(preferred);
            PredictionResult first = predictOnce(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            PredictionResult selected = first;
            boolean missingImpulse = first.getInitialStartingVel().getAttackSlows() < player.minPlayerAttackSlow
                    || missing(
                                    first.getInitialStartingVel(),
                                    unread(player.checkManager.getKnockbackHandler().secondBread),
                                    unread(player.checkManager.getExplosionHandler().secondBread))
                            != 0;
            if (JavaMathRouter.needsAlternate(first)
                    || carriesPreferred && carriesOther
                    || missingImpulse && !JavaMathRouter.samePlayerTables(player, first.getSimulationContext())) {
                trig.setPredictionMath(!preferred);
                trig.setVanillaMath(!preferred);
                PredictionResult second = predictOnce(
                        player,
                        startingVel,
                        lastPrediction,
                        target,
                        start,
                        end,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile);
                mergeMathRealities(first, second);
                if (JavaMovementEngine.INSTANCE.isBetterCandidate(second, first)) selected = second;
            }
            if (!testing
                    && selected.getFlags().isEmpty()
                    && selected.selectionOffset() <= JavaMathRouter.reportRounding(selected.getSimulationContext())) {
                var choice = selected.getInitialStartingVel().firstInLineage(JavaMovementMath.class);
                if (choice != null) trig.preferVanillaMath(choice.vanilla());
            }
            movementProfile.evaluatePredictionResult(player, selected);
            return selected;
        } finally {
            trig.setPredictionMath(previousRequest);
            trig.setVanillaMath(previousMath);
        }
    }

    /** Whether a carried state is tied to {@code vanilla}'s trig table. */
    private boolean carriesTable(boolean vanilla) {
        if (!(this.profileCarry instanceof JavaPredictionCarry carry)) return false;
        for (var state : carry.states()) if (Boolean.valueOf(vanilla).equals(state.vanillaMath())) return true;
        return false;
    }

    /** Whether a carried state, or the carry's absence of states, leaves the table to each attempt. */
    private boolean carriesUntagged() {
        if (!(this.profileCarry instanceof JavaPredictionCarry carry)
                || carry.states().isEmpty()) return true;
        for (var state : carry.states()) if (state.vanillaMath() == null) return true;
        return false;
    }

    /** Both attempts share the same pre-tick state, and their complete traces feed the existing carry and checks. */
    private static void mergeMathRealities(PredictionResult first, PredictionResult second) {
        var realities = new ArrayList<PredictionResult>();
        addAllOnce(realities, first.getRealities());
        addAllOnce(realities, second.getRealities());
        var all = new ArrayList<PredictionResult>();
        addAllOnce(all, first.getAnyReality());
        addAllOnce(all, second.getAnyReality());
        first.getRealities().clear();
        first.getRealities().addAll(realities);
        second.getRealities().clear();
        second.getRealities().addAll(realities);
        first.getAnyReality().clear();
        first.getAnyReality().addAll(all);
        second.getAnyReality().clear();
        second.getAnyReality().addAll(all);
    }

    private PredictionResult predictOnce(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        List<PredictionResult> alternativeRealities = new ArrayList<>();
        List<PredictionResult> invalidOrValidRealities = new ArrayList<>();
        if (this.predicting) {
            return this.predictOnce(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    alternativeRealities,
                    invalidOrValidRealities,
                    new ArrayList<>());
        }
        List<ValidMovements> valid = this.candidateMovements;
        valid.clear();
        this.predicting = true;
        try {
            return this.predictOnce(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    alternativeRealities,
                    invalidOrValidRealities,
                    valid);
        } finally {
            this.predicting = false;
            valid.clear();
        }
    }

    private PredictionResult predictOnce(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            List<PredictionResult> alternativeRealities,
            List<PredictionResult> invalidOrValidRealities,
            List<ValidMovements> valid) {
        MovementEngine engine = MovementEngines.requireForProfile(movementProfile);
        boolean debugUncertainty = this.shouldApplyDebugUncertainty();

        List<SimulationContext> contexts = this.createReleaseSimulationContexts(
                player,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        for (int contextIndex = 0, contextCount = contexts.size(); contextIndex < contextCount; contextIndex++) {
            SimulationContext curSimulationContext = contexts.get(contextIndex);
            player.clientFluidTagOrder = curSimulationContext.getFluidTagOrder();
            List<PredVector> contextPacketStart = engine.applyModifiers(
                    MOVEMENT_MODIFIERS, player, startingVel, curSimulationContext, lastPrediction);
            for (JavaRiptideRelease.Prepared release : JavaSpinAttack.sprintContexts(
                    player,
                    JavaRiptideRelease.prepare(
                            player,
                            this.worldStageBuilder,
                            curSimulationContext,
                            lastPrediction,
                            contextPacketStart))) {
                SimulationContext releaseContext = release.context();
                List<PredVector> validInitialVelocities = engine.startingVelocities(
                        new VelocityTransformer(releaseContext), player, release.velocities(), releaseContext);
                Vec3 sortTarget = releaseContext.getTarget();
                boolean java = !player.isBedrockMovement();
                TransactionVel receivedVelocity =
                        java ? unread(player.checkManager.getKnockbackHandler().secondBread) : null;
                TransactionVel receivedExplosion =
                        java ? unread(player.checkManager.getExplosionHandler().secondBread) : null;
                // Empty or single-candidate lists need no ordering and may be immutable.
                if (validInitialVelocities.size() > 1)
                    validInitialVelocities.sort((first, second) ->
                            compareStartingVelocities(first, second, sortTarget, receivedVelocity, receivedExplosion));

                for (int i = 0, size = validInitialVelocities.size(); i < size; i++) {
                    PredVector initialStartingVel = validInitialVelocities.get(i);
                    PredictionResult thisResult = new PredictionResult(
                            player,
                            initialStartingVel,
                            releaseContext,
                            releaseContext.getTarget(),
                            null,
                            alternativeRealities,
                            invalidOrValidRealities);
                    ValidMovements validMovement = engine.createValidMovements(
                                    thisResult.getInitialStartingVel(), player, thisResult)
                            .computeExtents(lastPrediction);
                    valid.add(validMovement);
                }
            }
        }

        PredictionResult bestResult = null;

        for (int i = 0, size = valid.size(); i < size; i++) {
            ValidMovements validMovements = valid.get(i);
            PredictionResult thisResult = validMovements.getResult();
            boolean previousMath = JavaMovementMath.select(player, thisResult.getInitialStartingVel());
            try {
                player.clientFluidTagOrder = thisResult.getSimulationContext().getFluidTagOrder();
                boolean forward = engine == JavaMovementEngine.INSTANCE;
                if (forward) {
                    validMovements.computeCollisionIgnoredMovement(lastPrediction);
                    validMovements.applyForwardMove(lastPrediction);
                } else {
                    thisResult.setCollideAxisData(engine.travelCollisions(thisResult));
                    validMovements.computeClosest(lastPrediction);
                }
                if (!player.isBedrockMovement() && !JavaSpinAttack.validSprintContext(player, thisResult)) continue;
                if (debugUncertainty) {
                    if (forward) {
                        // Rank by how far off the candidate was before the allowance, which can make many fit.
                        engine.evaluateCandidate(player, thisResult);
                        thisResult.selectionOffset();
                    }
                    validMovements.applyDebugUncertainty();
                }
                engine.evaluateCandidate(player, thisResult);
                this.flagger.handleResult(thisResult, lastPrediction);
                bestResult = engine.isBetterCandidate(thisResult, bestResult) ? thisResult : bestResult;
                if (thisResult.getFlagSeverity() == 0.0) {
                    alternativeRealities.add(thisResult);
                }

                invalidOrValidRealities.add(thisResult);
            } finally {
                JavaMovementMath.restore(player, previousMath);
            }
        }

        if (debugUncertainty && engine == JavaMovementEngine.INSTANCE && bestResult != null)
            bestResult = this.withDebugVelocityReadings(
                    engine, bestResult, lastPrediction, alternativeRealities, invalidOrValidRealities);

        if (!alternativeRealities.contains(bestResult)) {
            alternativeRealities.add(bestResult);
        }

        assert bestResult != null;
        return bestResult;
    }

    private static int compareStartingVelocities(
            PredVector first, PredVector second, Vec3 target, TransactionVel velocity, TransactionVel explosion) {
        int order = Integer.compare(missing(first, velocity, explosion), missing(second, velocity, explosion));
        if (order != 0) return order;
        order = Integer.compare(first.packetModifiersLength(), second.packetModifiersLength());
        if (order != 0) return order;
        return Double.compare(first.distanceToSqr(target), second.distanceToSqr(target));
    }

    /** The bundled proof transaction precedes the next client tick, so that tick starts from the confirmed motion. */
    private static TransactionVel unread(TransactionVel confirmed) {
        return confirmed == null || confirmed.isConsumed() ? null : confirmed;
    }

    private static int missing(PredVector vector, TransactionVel velocity, TransactionVel explosion) {
        return (velocity != null && !vector.hasPacketModifier(velocity) ? 1 : 0)
                + (explosion != null && !vector.hasPacketModifier(explosion) ? 1 : 0);
    }

    /**
     * The carried contexts, each split by TridentItem#releaseUsing's outcome on a release tick: the release spins
     * only when Entity#isInWaterOrRain holds, and a spin leaves onGround false for the tick's LivingEntity#aiStep. A
     * release that may hand over tridents of several riptide levels spins once per level.
     */
    private List<SimulationContext> createReleaseSimulationContexts(
            CultPlayer player,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        List<SimulationContext> contexts = this.createSimulationContexts(
                player,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        if (player.packetStateData.riptideLevel == 0
                || player.isBedrockMovement()
                || this.currentPredictionVehicle() != null) {
            return this.withEndedSpinContexts(
                    contexts,
                    player,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
        }
        boolean certain = player.packetStateData.riptideReleaseCertain;
        List<SimulationContext> released = new ArrayList<>(contexts.size() * 2);
        if (!certain) {
            for (SimulationContext context : contexts) context.setRiptideLevel(0);
            released.addAll(contexts);
        }
        // A spin context builds its own world: the spin leaves onGround false for the tick's LivingEntity#aiStep.
        player.packetStateData.riptideReleaseCertain = true;
        try {
            List<SimulationContext> spins = certain
                    ? contexts
                    : this.createSimulationContexts(
                            player,
                            lastPrediction,
                            target,
                            start,
                            end,
                            testing,
                            xRot,
                            yRot,
                            authoredMovementFrame,
                            movementProfile);
            for (SimulationContext spin : spins) {
                spin.setWaterMovementEfficiency(
                        getWaterMovementEfficiency(player.compensatedEntities.getSelf(), DesyncStatus.FALSE));
                released.add(spin);
            }
            // Each other trident the release may hand TridentItem#releaseUsing pushes at its own riptide level.
            for (int level : player.packetStateData.riptideAlternativeLevels) {
                for (SimulationContext spin : this.createSimulationContexts(
                        player,
                        lastPrediction,
                        target,
                        start,
                        end,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile)) {
                    spin.setRiptideLevel(level);
                    spin.setWaterMovementEfficiency(
                            getWaterMovementEfficiency(player.compensatedEntities.getSelf(), DesyncStatus.FALSE));
                    released.add(spin);
                }
            }
        } finally {
            player.packetStateData.riptideReleaseCertain = certain;
        }
        return released;
    }

    /**
     * The contexts, split where the last tick's LivingEntity#checkAutoSpinAttack may have hit and this tick's may hit
     * too: a hit sets autoSpinAttackTicks to 0, so the rebound tick runs no spin check and travels with the sprint flag
     * the client sent, while a spin that hit nothing starts without the rebound and may hit this tick.
     */
    private List<SimulationContext> withEndedSpinContexts(
            List<SimulationContext> contexts,
            CultPlayer player,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        if (player.isBedrockMovement()
                || this.profileCarry instanceof JavaPredictionCarry carry
                        && !carry.states().isEmpty()
                || lastPrediction == null
                || !lastPrediction.getSimulationContext().getWorldData().isSpinAttackTarget()) return contexts;
        List<SimulationContext> split = new ArrayList<>(contexts.size() * 2);
        boolean needsSplit = false;
        for (SimulationContext context : contexts) {
            if (context.getWorldData().isSpinAttackTarget()) {
                context.setSpinRebound(SpinRebound.NONE);
                needsSplit = true;
            }
            split.add(context);
        }
        if (!needsSplit) return contexts;
        int spinTicks = player.riptideSpinAttackTicks;
        player.riptideSpinAttackTicks = 0;
        try {
            List<SimulationContext> rebounds = this.createSimulationContexts(
                    player,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            for (SimulationContext context : rebounds) context.setSpinRebound(SpinRebound.ONLY);
            split.addAll(rebounds);
        } finally {
            player.riptideSpinAttackTicks = spinTicks;
        }
        return split;
    }

    private List<SimulationContext> createSimulationContexts(
            CultPlayer player,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        if (!ClientFluidTagOrder.hasOverlap(player)
                || this.profileCarry instanceof JavaPredictionCarry carry
                        && !carry.states().isEmpty())
            return createFluidOrderContexts(
                    player,
                    lastPrediction,
                    target,
                    start,
                    end,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
        var contexts = new ArrayList<SimulationContext>();
        for (var order : ClientFluidTagOrder.candidates(player)) {
            try (var ignored = ClientFluidTagOrder.use(player, order)) {
                contexts.addAll(createFluidOrderContexts(
                        player,
                        lastPrediction,
                        target,
                        start,
                        end,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile));
            }
        }
        return contexts;
    }

    private List<SimulationContext> createFluidOrderContexts(
            CultPlayer player,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        if (!player.isBedrockMovement()
                && JavaMovementEngine.supportsExactEffects(player.getClientVersion())
                && this.profileCarry instanceof JavaPredictionCarry carry
                && !carry.states().isEmpty()
                && carry.actor()
                        == (currentPredictionVehicle() == null
                                ? player.compensatedEntities.getSelf()
                                : currentPredictionVehicle())) {
            JavaPredictionCarry carried = carry;
            List<SimulationContext> contexts = new ArrayList<>();
            PacketEntity vehicle = this.currentPredictionVehicle();
            var firstAnchor = carried.states().getFirst().pistonStart();
            Vec3 sharedAnchorPosition = firstAnchor == null ? null : firstAnchor.position();
            boolean vehicleStarts = vehicle != null
                    && vehicle.clientPhysicalPositionExact
                    && sharedAnchorPosition != null
                    && carried.states().stream().allMatch(state -> state.pistonStart() != null);
            // Every state's context is built from the same inputs before the state is applied to it.
            CarryWorld world = null;
            boolean worldSpinRebound = false;
            List<JavaPredictionCarry.State> states =
                    this.fluidOrderStates(this.movementPatchStates(this.fallRangeStates(carried.states(), start)));
            for (int stateIndex = 0, stateCount = states.size(); stateIndex < stateCount; stateIndex++) {
                var state = states.get(stateIndex);
                if (world != null && stateIndex == stateCount - 1) world.handOff = true;
                JavaPredictionCarry.PistonStart anchored = state.pistonStart();
                // Packet processing/interpolation placed the vehicle after the pass whose first end is its position:
                // the other ends keep their distance from it.
                if (vehicleStarts)
                    anchored = new JavaPredictionCarry.PistonStart(
                            this.placedStart(vehicle, sharedAnchorPosition, anchored.position(), start),
                            anchored.onGround(),
                            anchored.support(),
                            anchored.pistonDeltas());
                Vec3 stateStart = anchored == null ? start : anchored.position();
                CarryWorld stateWorld = anchored == null && state.spinRebound() == worldSpinRebound ? world : null;
                if (state.fluidTagOrder() != null) stateWorld = null;
                if (stateWorld != null
                        && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1)
                        && stateWorld.world.isUnderwater()
                                != ClientFluidQueries.eyeContactInWater(player, state.playerEyeFluidContact()))
                    stateWorld = null;
                SimulationContext context = this.createSimulationContext(
                        player,
                        lastPrediction,
                        target.add(start.subtract(stateStart)),
                        stateStart,
                        end,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile,
                        false,
                        this.currentPredictionVehicle(),
                        stateWorld,
                        anchored,
                        new JavaPredictionCarry(carry.actor(), state.fallDistance(), List.of(state)));
                if (anchored == null && world == null && carried.states().size() > 1) {
                    world = CarryWorld.of(context);
                    worldSpinRebound = state.spinRebound();
                }
                context.setMovementPatch(state.movementPatch());
                Vec3 stuck =
                        player.boatData.adjustStuckSpeedMultiplierForCurrentTick(player, context, state.stuckSpeed());
                context.setRequiredCurrentMoveStuckSpeed(stuck);
                context.handleLastRequiredStuckSpeed(stuck);
                contexts.add(context);
            }
            return contexts;
        }
        boolean carryLastRequiredStuckSpeed = movementProfile.usesJavaEntityMoveStuckSpeed(player)
                && this.shouldCarryLastRequiredStuckSpeed(lastPrediction);
        SimulationContext primary = this.createSimulationContext(
                player,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile,
                carryLastRequiredStuckSpeed);
        if (!player.isBedrockMovement() && player.getClientVersion() == ClientVersion.V_1_21_9) {
            primary.setMovementPatch(JavaMovementPatch.assumed(player.provenMovementPatch));
        }
        return List.of(primary);
    }

    /** Where {@code anchor} is once {@code vehicle}, which the pass left at {@code first}, travels from {@code start}. */
    private Vec3 placedStart(PacketEntity vehicle, Vec3 first, Vec3 anchor, Vec3 start) {
        if (anchor.equals(first)) return start;
        if (start.equals(first)) return anchor;
        Vec3 apart = anchor.subtract(first);
        // Through 1.21.4 LivingEntity#aiStep lerps to a fixed place, and each step takes its share of the distance.
        if (this.player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5)
                && vehicle.interpolatedBeforeLocalTravel(this.player)) {
            int left = vehicle.hasActiveLocalRootInterpolation() ? vehicle.newPacketLocation.remainingLerpSteps() : 0;
            apart = apart.scale((double) left / (left + 1));
        }
        return start.add(apart);
    }

    /**
     * A state carrying a fall distance range runs once, on its low end, unless its ends move differently: the range
     * reaches across PowderSnowBlock#getCollisionShape's 2.5 with powder snow in reach of this travel, or a sneaking
     * player's Player#isAboveGround, which lets Player#maybeBackOffFromEdge run, holds at one end and not the other.
     * Then each end runs.
     */
    private List<JavaPredictionCarry.State> fallRangeStates(List<JavaPredictionCarry.State> states, Vec3 start) {
        List<JavaPredictionCarry.State> split = null;
        for (int i = 0; i < states.size(); i++) {
            var state = states.get(i);
            if (!(state.fallRangeMovesDifferently() && powderSnowInReach(state, start))
                    && !edgeBackoffReadsFallRange(state, start)) {
                if (split != null) split.add(state);
                continue;
            }
            if (split == null) split = new ArrayList<>(states.subList(0, i));
            split.add(state.withFallDistance(state.fallDistance(), state.fallDistance()));
            split.add(state.withFallDistance(state.fallDistanceMax(), state.fallDistanceMax()));
        }
        return split == null ? states : split;
    }

    /** Whether Player#isAboveGround differs between the ends of this state's fall distance range. */
    private boolean edgeBackoffReadsFallRange(JavaPredictionCarry.State state, Vec3 start) {
        if (!state.hasFallDistanceRange()
                || !this.player.isSneaking
                || this.player.isFlying
                || state.fallDistance() >= this.player.getMaxUpStep()) return false;
        var anchored = state.pistonStart();
        // On the ground Player#isAboveGround holds whatever the fall distance.
        if (anchored != null ? anchored.onGround() : this.lastOnGround == DesyncStatus.TRUE) return false;
        Vec3 at = anchored == null ? start : anchored.position();
        SimpleCollisionBox box = GetBoundingBox.getCollisionBoxForPlayer(this.player, at.x, at.y, at.z);
        return SneakEdgeBackoff.groundWithinStep(this.player, box, state.fallDistance())
                != SneakEdgeBackoff.groundWithinStep(this.player, box, state.fallDistanceMax());
    }

    /** Whether powder snow lies within the box this state's travel could sweep from {@code start}, plus a block. */
    private boolean powderSnowInReach(JavaPredictionCarry.State state, Vec3 start) {
        Vec3 velocity = state.velocity();
        var range = velocity instanceof PredVector vector ? vector.getVelocityRange() : null;
        double reach = velocity.length()
                + 1.0
                + (range == null
                        ? 0
                        : Math.max(
                                range.maxX - range.minX, Math.max(range.maxY - range.minY, range.maxZ - range.minZ)));
        int minX = (int) Math.floor(start.x - 0.3 - reach), maxX = (int) Math.floor(start.x + 0.3 + reach);
        int minY = (int) Math.floor(start.y - reach), maxY = (int) Math.floor(start.y + 1.8 + reach);
        int minZ = (int) Math.floor(start.z - 0.3 - reach), maxZ = (int) Math.floor(start.z + 0.3 + reach);
        return this.player.compensatedWorld.containsBlock(minX, minY, minZ, maxX, maxY, maxZ, BlockIds.POWDER_SNOW);
    }

    /** A JVM's tag order remains attached to its complete state across ticks, including dry ticks. */
    private List<JavaPredictionCarry.State> fluidOrderStates(List<JavaPredictionCarry.State> states) {
        if (!ClientFluidTagOrder.hasOverlap(this.player)) return states;
        var ordered = new ArrayList<JavaPredictionCarry.State>();
        for (var state : states) {
            if (state.fluidTagOrder() != null) ordered.add(state);
            else for (var order : ClientFluidTagOrder.candidates(player)) ordered.add(state.withFluidTagOrder(order));
        }
        return ordered;
    }

    /**
     * Protocol 773 uses the assumed 1.21.10 behavior, retaining the complete state it starts from. A state that a 1.21.9
     * bubble callback produced keeps its own patch.
     */
    private List<JavaPredictionCarry.State> movementPatchStates(List<JavaPredictionCarry.State> states) {
        if (this.player.getClientVersion() != ClientVersion.V_1_21_9) return states;
        var patched = new LinkedHashSet<JavaPredictionCarry.State>();
        for (var state : states)
            patched.add(
                    state.movementPatch() != null
                            ? state
                            : state.withPatch(JavaMovementPatch.assumed(this.player.provenMovementPatch)));
        return List.copyOf(patched);
    }

    private boolean shouldCarryLastRequiredStuckSpeed(PredictionResult lastPrediction) {
        if (this.rideTicksSinceLastPrediction
                || this.lastPredictionOfReplacedPlayer
                || this.cameraTickClearedStuckSpeed) {
            return false;
        } else if (lastPrediction != null && lastPrediction.getSimulationContext() != null) {
            PacketEntity lastVehicle = lastPrediction.getSimulationContext().getVehicle();
            PacketEntity currentVehicle = this.currentPredictionVehicle();
            return lastVehicle != null && currentVehicle != null
                    ? lastVehicle.getEntityId() == currentVehicle.getEntityId()
                    : lastVehicle == currentVehicle;
        } else {
            return false;
        }
    }

    private SimulationContext createSimulationContext(
            CultPlayer player,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean applyLastRequiredStuckSpeed) {
        return this.createSimulationContext(
                player,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile,
                applyLastRequiredStuckSpeed,
                this.currentPredictionVehicle(),
                null);
    }

    /**
     * LocalPlayer#aiStep updates the sprint flag before LivingEntity#travel, and LocalPlayer#sendPosition sends
     * the resulting START/STOP_SPRINTING before the movement, so the client's last START/STOP is the travel flag.
     * LivingEntity#checkAutoSpinAttack runs after travel and can reach Player#causeExtraKnockback ->
     * setSprinting(false) before that START/STOP when it hits a RemotePlayer, so a tick whose spin may hit one keeps
     * both states.
     */
    private DesyncStatus sprintingAtTravel(CultPlayer player, @Nullable PacketEntity riding) {
        if (riding != null) return DesyncStatus.FALSE;
        if (player.isBedrockMovement()) return DesyncStatus.UNKNOWN;
        return DesyncStatus.fromBoolean(player.isSprinting);
    }

    // The tick's START/STOP and movement have already reconciled ClientSprintState to post-aiStep.
    private boolean sprintModifierAtTravel(CultPlayer player, @Nullable PacketEntity riding) {
        if (riding != null || player.isBedrockMovement()) return true;
        return player.sprintState.modifier();
    }

    private SimulationContext createSimulationContext(
            CultPlayer player,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean applyLastRequiredStuckSpeed,
            @Nullable PacketEntity riding,
            @Nullable CarryWorld world) {
        return this.createSimulationContext(
                player,
                lastPrediction,
                target,
                start,
                end,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile,
                applyLastRequiredStuckSpeed,
                riding,
                world,
                null,
                null);
    }

    private SimulationContext createSimulationContext(
            CultPlayer player,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean applyLastRequiredStuckSpeed,
            @Nullable PacketEntity riding,
            @Nullable CarryWorld world,
            @Nullable JavaPredictionCarry.PistonStart anchored,
            @Nullable JavaPredictionCarry selectedCarry) {
        // ClientLevel#tickNonPassenger ticks a living root before its rider, so its getRiddenInput reads the xxa/zza
        // the rider's last LocalPlayer#applyInput stored, with the sneak and item-use scale of that tick. Bedrock
        // keeps the staged raw keys.
        Vec3 vehicleInputs = !player.isBedrockMovement()
                ? this.passengerRideTick.movementInputs().getFirst()
                : vehicleInputs(player.boatData.vehicleHoriz, player.boatData.vehicleForward);
        MainSupportingBlockData lastTickSupport = this.lastTickSupport(lastPrediction);
        SimulationContext context = new SimulationContext(
                start,
                end,
                target,
                player.getClientVersion(),
                player.trigHandler,
                player.compensatedEntities,
                riding,
                xRot,
                this.lastXRot,
                riding == null || player.isBedrockMovement() || !riding.isLivingEntity()
                        ? yRot
                        : player.compensatedEntities.vehicles.riddenPitch(riding),
                this.lastYRot,
                player.onGround,
                player.isSneaking,
                this.lastSneaking,
                riding == null ? player.isGliding : !player.isBedrockMovement() && JavaRiddenTravel.fallFlying(riding),
                player.compensatedEntities.getPotionLevelForPlayer(MovementEffect.JUMP_BOOST),
                this.sprintingAtTravel(player, riding),
                player.minPlayerAttackSlow,
                player.maxPlayerAttackSlow,
                player.packetStateData.riptideLevel,
                testing,
                vehicleInputs,
                player.packetStateData.clientMovementInputKnown,
                player.packetStateData.clientMovementInput,
                anchored != null
                        ? anchored.support()
                        : lastTickSupport == null
                                ? new MainSupportingBlockData(null, false)
                                // A root the last prediction did not move, such as one whose control just passed
                                // to the player, holds the support its client entity kept.
                                : riding != null
                                                && lastPrediction != null
                                                && lastPrediction
                                                                .getSimulationContext()
                                                                .getVehicle()
                                                        != riding
                                        ? riding.clientSupport(player)
                                        : lastTickSupport,
                player.pose,
                player.dimensionScale);
        context.setLoaderWithoutCurrent(player.loaderFluids.simulatesWithoutCurrent());
        // Player#tick assigns noPhysics and clears onGround before its travel.
        context.setNoPhysics(!player.isBedrockMovement() && riding == null && this.isClientSpectator());
        if (context.isNoPhysics() && context.getVersion().isOlderThan(ClientVersion.V_1_21_9)) {
            // Through 1.21.8 Entity#move's noPhysics branch leaves the previous collision flags unchanged.
            boolean horizontal = lastPrediction != null
                    && lastPrediction.getSimulationContext() != null
                    && (lastPrediction.getSimulationContext().isNoPhysics()
                            ? lastPrediction.getSimulationContext().isNoPhysicsHorizontalCollision()
                            : lastPrediction.getCollideAxisData() instanceof JavaMoveCollision move
                                    && move.horizontalCollision());
            context.setNoPhysicsHorizontalCollision(horizontal);
        }
        if (player.usesModernJavaItemUse()) {
            context.setItemUse(ItemUseInventory.prepare(player));
            context.setServerUseTracked(player.itemUseBurst.tracking());
        }
        context.setBedrockMovement(player.isBedrockMovement());
        context.setSprintModifier(this.sprintModifierAtTravel(player, riding));
        DesyncStatus contextLastOnGround = anchored != null
                ? DesyncStatus.fromBoolean(anchored.onGround())
                : riding == null
                        ? this.lastOnGround
                        : (player.packetStateData.vehicleMovementOnGroundPresent
                                ? DesyncStatus.fromBoolean(player.packetStateData.vehicleMovementStartOnGround)
                                : this.lastOnGround);
        if (context.isNoPhysics()) contextLastOnGround = DesyncStatus.FALSE;
        if (riding == null) {
            context.setMovementEfficiency((float) player.compensatedEntities.getSelf().movementEfficiency);
        }
        PacketEntity traveller = riding == null ? player.compensatedEntities.getSelf() : riding;
        context.setWaterMovementEfficiency(getWaterMovementEfficiency(traveller, contextLastOnGround));
        // AbstractBoat#controlBoat reads the keys stored on the boat itself.
        if (riding != null) context.setBoatInputs(riding.boatInput);
        context.setKeys(player.packetStateData.knownInput);
        context.setUnreportedSprintHit(player.unreportedSprintHit);
        context.setSprintAllowed(player.unreportedSprintHit && this.mayStartSprinting(player));
        // LivingEntity#travelRidden runs Camel#tickRidden after getRiddenInput and before travel. LocalPlayer#aiStep
        // set zza from the keys this tick's root reads.
        if (riding instanceof PacketEntityCamel camel
                && !player.isBedrockMovement()
                && camel.actionAlive
                && player.packetStateData.isVehicleMovementFromClientTick()) {
            context.setRiddenStandUp(camel.standsUpInTickRidden(
                    player.boatData.vehicleForward > 0.0F, player.compensatedWorld.clientGameTime()));
        }
        context.setRiptideReleaseCertain(player.packetStateData.riptideReleaseCertain);
        context.setProfileCarry(selectedCarry == null ? this.profileCarry : selectedCarry);
        if (!player.isBedrockMovement() && traveller == this.recordedMovesActor)
            context.setMovesBeforeTravel(this.recordedMoves);
        if (selectedCarry != null && !selectedCarry.states().isEmpty())
            context.setSpinRebound(
                    selectedCarry.states().getFirst().spinRebound() ? SpinRebound.ONLY : SpinRebound.NONE);
        context.setFluidTagOrder(
                selectedCarry != null && !selectedCarry.states().isEmpty()
                        ? selectedCarry.states().getFirst().fluidTagOrder()
                        : player.clientFluidTagOrder);
        if (!player.isBedrockMovement() && player.getClientVersion() == ClientVersion.V_1_21_9)
            context.setPistonStartState(
                    anchored == null
                            ? new JavaPredictionCarry.PistonStart(
                                    start,
                                    contextLastOnGround.determineOptimistically(),
                                    context.getLastTickMainSupportingBlockData(),
                                    this.getPistonDeltas(traveller))
                            : anchored);
        context.setBedrockTeleport(player.isBedrockMovement() ? this.bedrockTeleport : null);
        context.setBedrockLerpStep(player.isBedrockMovement() && this.bedrockLerpStep);
        context = movementProfile.createContext(player, context, authoredMovementFrame);
        if (!player.isBedrockMovement()
                && (riding == null || player.packetStateData.isVehicleMovementFromClientTick())
                && JavaBlockEntityPass.reportsAfterPass(player.getClientVersion())) {
            context.setPassAfterTravel(this.passAfterTravel(context));
        }
        if (world == null) {
            MovementEngine engine = MovementEngines.requireForProfile(movementProfile);
            try (var ignored = ClientFluidTagOrder.use(player, context.getFluidTagOrder())) {
                context.setWorldData(engine.buildWorld(
                        this.worldStageBuilder, player, context, lastPrediction, contextLastOnGround));
            }
        } else {
            world.attachTo(context);
        }
        if (context.getWorldData().isSpinAttackPlayer()) {
            context.setIsSprinting(DesyncStatus.UNKNOWN);
            context.setSprintModifier(true);
        }
        if (selectedCarry == null && this.certainSpinHit && riding == null) context.setSpinRebound(SpinRebound.ONLY);
        if (applyLastRequiredStuckSpeed && lastPrediction != null) {
            Vec3 lastRequiredStuckSpeed = lastPrediction
                    .getSimulationContext()
                    .getWorldData()
                    .getStuckSpeed()
                    .getStuckSpeedMultiplier();
            Vec3 requiredCurrentMoveStuckSpeed =
                    player.boatData.adjustStuckSpeedMultiplierForCurrentTick(player, context, lastRequiredStuckSpeed);
            context.setRequiredCurrentMoveStuckSpeed(requiredCurrentMoveStuckSpeed);
            context.handleLastRequiredStuckSpeed(requiredCurrentMoveStuckSpeed);
        }

        return context;
    }

    @Nullable
    private PacketEntity currentPredictionVehicle() {
        PacketEntity riding = this.player.compensatedEntities.getSelf().getRiding();
        if (riding != null) {
            return riding;
        } else {
            return !this.player.packetStateData.isVehicleMovementFromClientTick()
                    ? null
                    : this.player.compensatedEntities.vehicles.getVelocityMovementVehicle();
        }
    }

    private static float getWaterMovementEfficiency(PacketEntity traveller, DesyncStatus onGround) {
        // The nautilus and happy ghast override travel and never reach LivingEntity#travelInWater
        if (traveller instanceof PacketEntityNautilus || traveller instanceof PacketEntityHappyGhast) return 0.0F;
        float efficiency = (float) traveller.waterMovementEfficiency;
        return onGround == DesyncStatus.FALSE ? efficiency * 0.5F : efficiency;
    }

    @Generated
    public static long getComputeTimeNS() {
        return computeTimeNS;
    }

    @Generated
    public EvictingQueue<Long> getLastMovementTime() {
        return this.lastMovementTime;
    }

    @Generated
    public PredictionResult getLastPrediction() {
        return this.lastPrediction;
    }

    /** Whether {@link #getLastPrediction()} is the idle tick ClientTickEndTimeout's synthetic tick end predicted. */
    public boolean isLastPredictionSynthetic() {
        return this.lastPredictionSynthetic;
    }

    /** The shift key of the last committed client tick, which Player#isShiftKeyDown reads in the next aiStep. */
    public boolean isLastSneaking() {
        return this.lastSneaking;
    }

    /**
     * Whether the next LocalPlayer#aiStep starts where the player is: no piston state of the last tick's pass and no
     * shulker ticking before the player moves it first.
     */
    public boolean nextAiStepStartsAtPlayer() {
        if (this.profileCarry instanceof JavaPredictionCarry carried
                && carried.states().stream().anyMatch(state -> state.pistonStart() != null)) return false;
        return this.player.compensatedEntities.shulkerPeekMoves(true).isEmpty();
    }

    /**
     * Whether Entity#isInWater may hold at the next tick's Entity#updateSwimming: Entity#baseTick's
     * updateInWaterStateAndDoFluidPushing finds water where the last client tick's travel left the player.
     */
    public boolean mayBeLastInWater() {
        if (this.lastPrediction == null || this.lastPrediction.getSimulationContext() == null) return true;
        Boolean touching = JavaMovementEngine.touchingWaterAfterTick(this.lastPrediction);
        return touching == null || touching;
    }

    /** Whether a committed player eye cache can be in water at the next tick's underwater/swimming update. */
    public boolean isLastWorldEyeInWater() {
        return ClientFluidQueries.eyeContactInWater(this.player, this.lastWorldEyeFluidContact);
    }

    /** Cached contact itself, for a later query after the client may have received new fluid tags. */
    public int getLastWorldEyeFluidContact() {
        return this.lastWorldEyeFluidContact;
    }

    public CarriedPush getCarriedPush() {
        return this.carriedPush;
    }

    public @Nullable KeptVelocityTurn getKeptVelocityTurn() {
        return this.keptVelocityTurn;
    }

    /**
     * The x/z range of the entity pushes the player took while it waited for its level to load, carried into its
     * first loaded travel; null when none.
     */
    public SimpleCollisionBox getPushesWhileLoadingLevel() {
        return this.pushesWhileLoadingLevel;
    }

    /** The horizontal range a teleport's inherited-velocity transform maps {@code range} into; null when none is kept. */
    private static SimpleCollisionBox inheritedRange(TeleportData teleportData, SimpleCollisionBox range) {
        SimpleCollisionBox inherited = null;
        for (double x : new double[] {range.minX, range.maxX}) {
            for (double z : new double[] {range.minZ, range.maxZ}) {
                Vec3 corner = teleportData.transformInheritedVelocity(new Vec3(x, 0.0, z));
                if (inherited == null) inherited = new SimpleCollisionBox(corner.x, 0, corner.z, corner.x, 0, corner.z);
                else inherited.union(new SimpleCollisionBox(corner.x, 0, corner.z, corner.x, 0, corner.z));
            }
        }
        boolean kept = inherited.minX != 0.0 || inherited.maxX != 0.0 || inherited.minZ != 0.0 || inherited.maxZ != 0.0;
        return kept ? inherited : null;
    }

    @Generated
    public DesyncStatus getLastOnGround() {
        return this.lastOnGround;
    }

    public void setLastOnGround(DesyncStatus lastOnGround) {
        this.leftInAir = false;
        this.lastOnGround = lastOnGround;
    }

    /** The vector {@code (horiz, 0.0, forward)}; a shared one when both are +0.0F, 1.0F or -1.0F. */
    private static Vec3 vehicleInputs(float horiz, float forward) {
        int h = unitIndex(horiz);
        int f = unitIndex(forward);
        return h < 0 || f < 0 ? new Vec3(horiz, 0.0, forward) : UNIT_VEHICLE_INPUTS[h * 3 + f];
    }

    /** 0 for -1.0F, 1 for +0.0F, 2 for 1.0F, by raw bits; else -1. */
    private static int unitIndex(float value) {
        int bits = Float.floatToRawIntBits(value);
        if (bits == 0) return 1;
        if (bits == Float.floatToRawIntBits(1.0F)) return 2;
        return bits == Float.floatToRawIntBits(-1.0F) ? 0 : -1;
    }

    private static Vec3[] unitVehicleInputs() {
        Vec3[] inputs = new Vec3[9];
        for (int h = 0; h < 3; h++) {
            for (int f = 0; f < 3; f++) {
                inputs[h * 3 + f] = h == 1 && f == 1 ? Vec3.ZERO : new Vec3(h - 1.0F, 0.0, f - 1.0F);
            }
        }
        return inputs;
    }

    /**
     * The world one carry state's context built, as it stood before that state was applied. Only this holds that
     * world, so once {@link #handOff} is set the next context takes it in place of a copy and none follows.
     */
    private static final class CarryWorld {
        private final WorldData world;
        private final List<SimpleCollisionBox> entityCollisionBoxes;
        private final List<HardCollidingEntityCollision> hardCollidingEntityCollisions;
        private boolean handOff;

        private CarryWorld(
                WorldData world,
                List<SimpleCollisionBox> entityCollisionBoxes,
                List<HardCollidingEntityCollision> hardCollidingEntityCollisions) {
            this.world = world;
            this.entityCollisionBoxes = entityCollisionBoxes;
            this.hardCollidingEntityCollisions = hardCollidingEntityCollisions;
        }

        private static CarryWorld of(SimulationContext built) {
            return new CarryWorld(
                    built.getWorldData().copy(),
                    built.getEntityCollisionBoxesForMovementTick(),
                    built.getHardCollidingEntityCollisionsForMovementTick());
        }

        private void attachTo(SimulationContext context) {
            context.setWorldData(handOff ? world : world.copy());
            context.cacheEntityCollisionBoxesForMovementTick(entityCollisionBoxes);
            context.cacheHardCollidingEntityCollisionsForMovementTick(hardCollidingEntityCollisions);
        }
    }
}
