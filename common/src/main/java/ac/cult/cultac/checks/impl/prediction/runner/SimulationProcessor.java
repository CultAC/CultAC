package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockTags;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionDebug;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionResult;
import ac.cult.cultac.bedrock.prediction.BedrockPredictionTrigger;
import ac.cult.cultac.bedrock.prediction.integration.BedrockMovementEngine;
import ac.cult.cultac.bedrock.prediction.integration.BedrockProfileState;
import ac.cult.cultac.bedrock.prediction.integration.BedrockSetbackJumpGuard;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVectorAdapter;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehiclePredictionState;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.bedrock.BedrockMovement;
import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.AuthoredMovementFrame;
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
import ac.cult.cultac.checks.impl.prediction.checks.ReportedKeyInput;
import ac.cult.cultac.checks.impl.prediction.checks.StepCollisionMemo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.checks.impl.prediction.pipeline.MovementEngine;
import ac.cult.cultac.checks.impl.prediction.pipeline.MovementEngines;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAutoJump;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaInsideBlockEffects;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfile;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.impl.prediction.stage.MovementModifiers;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.AquaticUpdateSwim;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CarriedPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CollisionModifier;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ExternalMovementUncertainty;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ValidMovements;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldStageBuilder;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.PositionListener;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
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
import ac.cult.cultac.utils.collisions.datatypes.CollisionBoxPool;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.HeadRotation;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.data.LastInstance;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.StuckSpeedData;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.lists.EvictingQueue;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorldPistons;
import ac.cult.cultac.utils.latency.UnsentSlotStart;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.VectorUtils;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.GeyserVelocity;
import ac.cult.cultac.utils.nmsutil.NextTickVelocityDeriver;
import ac.cult.cultac.utils.nmsutil.PassengerRideTick;
import ac.cult.cultac.utils.nmsutil.ReusableVelocitySet;
import ac.cult.cultac.utils.nmsutil.RideTickStuckContact;
import ac.cult.cultac.utils.nmsutil.RootVehicleInterpolationCollision;
import ac.cult.cultac.utils.nmsutil.SprintKeyStart;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import lombok.Generated;
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData;
import org.jetbrains.annotations.Nullable;

public class SimulationProcessor extends CultProcessor implements PositionListener, ClientTickEndListener {
    static long computeTimeNS = 300000L;
    private static final AtomicInteger flags = new AtomicInteger(0);
    private static final MovementModifiers MOVEMENT_MODIFIERS = new MovementModifiers();
    private static final double TELEPORT_GROUND_UNCERTAIN_DISTANCE_SQ = 4.0E-8;
    private static final double TRAVEL_DEBUG_DISTANCE_SQR = 1.0;
    private static final double TRAVEL_FLAG_DISTANCE_SQR = 400.0;
    /** LivingEntity#updateFallFlyingMovement keeps the most of a speed. */
    private static final double LEAST_DRAG = 0.99;
    // LevelLoadTracker stops waiting after CLIENT_WAIT_TIMEOUT_MS (30 s) and LEVEL_LOAD_CLOSE_DELAY_MS (0.5 s).
    private static final int MAX_LOADING_LEVEL_TICKS = 610;
    /** The most starts one prediction simulates. */
    static final int MAX_STARTS = 512;
    /** The second one starts past the movement threshold that hides part of what the first one lacks. */
    private static final int MISSING_STATE_ATTEMPTS = 2;
    /** The most travels tried for a move that hides which one a root made. */
    private static final int MAX_HAND_OVER_TRAVELS = 32;
    /** The most client-only blocks a rejected move is tried on. */
    private static final int MAX_PLACED_VIEWS = 16;
    private static final long LEFT_OUT_LOG_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);
    private static final AtomicLong LAST_LEFT_OUT_LOG = new AtomicLong();
    /** Vehicle inputs by {@link #unitIndex} of strafe times three plus that of forward. */
    private static final Vec3[] UNIT_VEHICLE_INPUTS = unitVehicleInputs();

    LastInstance lastTickSkip = new LastInstance(this.player);
    LastInstance lastOnGroundSkip = new LastInstance(this.player);
    EvictingQueue<Long> lastMovementTime = new EvictingQueue(3);
    boolean couldPotentiallyTickSkip = false;
    Set<Vec3> validPlayerStartingVels = new HashSet<>();
    /** Whether the client's state may lie between the carried ones without being one of them. */
    private boolean statesLeftOut;
    PredictionResult lastPrediction = null;
    // Where the last committed tick ended on foot, and that tick's context; the end is null after a ridden tick.
    private @Nullable Vec3 collidedEnd;
    private @Nullable SimulationContext collidedContext;
    /**
     * The squared length of the largest carried starting velocity, recorded by a commit whose prediction was neither
     * flagged nor exempt: a carry derived from a move the prediction refused never lengthens the next move. Any other
     * long move carries no more than {@link #longMoveCarrySqr}, and a shorter or desynced one zero.
     */
    private double trustedCarrySqr;
    /** The most the move being predicted may carry into the next one unjudged when it is long, else zero. */
    private double longMoveCarrySqr;
    /** The supporting block an accepted correction set after {@link #lastPrediction}; null when none did. */
    private MainSupportingBlockData supportAfterCorrection;
    /** The committed tick's LivingEntity#checkAutoSpinAttack certainly hit, so the next tick starts from the rebound. */
    private boolean certainSpinHit;
    /** The committed tick whose LivingEntity#checkAutoSpinAttack may have touched a LivingEntity. */
    private PredictionResult touchAttackTick;

    boolean lastWorldEyeInWater = false;
    /** The eye the last Entity#rideTick sampled. */
    private boolean rideTickEyeInWater;
    PredCheckRunner flagger = new PredCheckRunner(this.player);
    private final TeleportGroundHold groundHold = new TeleportGroundHold(this.player);
    private final UnsentLook unsentLook = new UnsentLook();
    /** Whether the last accepted movement in a teleport's window was predicted with the sent columns. */
    private boolean preferInFlight;
    // Above the rounding of a travel that ends where it started, below any move of a falling client.
    private static final double SILENT_TRAVEL_OFFSET = 1.0E-9;
    // A tick without a position is judged by the prediction that probes it.
    private boolean judgesProbe;
    /** The travels the last vehicle move may hide, and the starting velocities it left. */
    private List<HandOverTravel> handOverTravels = List.of();

    private Set<Vec3> handOverVelocities = Set.of();
    private PredictionResult lastSentLookProbe;
    private boolean probesSentPosition;
    // Whether the prediction under way is judged against a position the client sent.
    private boolean predictingReportedMove;
    DesyncStatus lastOnGround = DesyncStatus.FALSE;
    /** {@link #lastOnGround} as the last client tick's travel left it, before that tick's piston pass. */
    private DesyncStatus groundBeforePistonPass = DesyncStatus.FALSE;
    LastInstance lastFlying = new LastInstance(this.player);
    boolean lastSneaking = false;
    float lastXRot = 0.0F;
    float lastYRot = 0.0F;
    boolean lastMovementWasSetback = false;
    CarriedPush carriedPush = CarriedPush.IDENTITY;
    SimpleCollisionBox pushesWhileLoadingLevel = null;
    /** What pushed the rider after its last Entity#rideTick, which a dismount keeps until the next travel. */
    private RiderPushes riderPushes = RiderPushes.NONE;
    // Until the travel after the teleport that turned the velocity; null when the packets show the turn.
    private @Nullable KeptVelocityTurn keptVelocityTurn;
    int ticksWhileLoadingLevel = 0;
    PredictionCarry profileCarry;
    // Whether the prediction under way runs at ClientTickEndTimeout's synthetic tick end rather than a client's.
    private boolean predictingSyntheticTickEnd;
    // Whether lastPrediction ran at a synthetic tick end; read only by the cloud capture.
    private boolean lastPredictionSynthetic;
    /** The carry a stuck-speed block changed on along its move, re-resolved once the world holds the change. */
    @Nullable
    private JavaPredictionCarry carryWithChangedStuckBlock;
    /**
     * A stuck-speed block that changed after the client ended the tick of {@link #lastPrediction}, held until a client
     * tick ends without committing a prediction.
     */
    @Nullable
    private Vec3 stuckSpeedChangedAfterTick;
    /** The prediction {@link #stuckSpeedChangedAfterTick} changed after. */
    @Nullable
    private PredictionResult stuckSpeedChangedAfterPrediction;
    /** Whether the last client tick ended with the local player a passenger. */
    private boolean rideTicked;
    // The item use that slowed the xxa and zza of the last LocalPlayer#aiStep; NONE when it ran as a passenger.
    private ClientItemUseState.Snapshot lastInputItemUse = ClientItemUseState.Snapshot.NONE;
    // LocalPlayer#modifyInput's slow factor for the xxa and zza of a passenger's last aiStep, which may not apply in water.
    private float lastRideInputSlow = 1.0F;
    /** The on-foot candidates a mount temporarily replaces before the first actual passenger tick. */
    @Nullable
    private Set<Vec3> startingVelsBeforeRide;
    /** The multipliers that ride tick can have left, as RideTickStuckContact bits. */
    private int rideTickStuckSpeeds;
    /** Whether a dismount after a passenger tick precedes the next prediction. */
    private boolean rideTicksSinceLastPrediction;
    /** The multipliers the first move after that dismount can take, as RideTickStuckContact bits. */
    private int dismountStuckSpeeds = RideTickStuckContact.ANY;
    /** The last vehicle the client moved before leaving it. */
    @Nullable
    private PacketEntity leftVehicle;
    /**
     * The multipliers the blocks of its last move can have given {@link #leftVehicle}: only an entity's own move
     * consumes them, and the client moves no vehicle it does not control.
     */
    private Set<Vec3> leftVehicleStuckSpeeds = Set.of();
    /** Whether the last prediction was a Java LocalPlayer that a login or respawn has since replaced. */
    private boolean lastPredictionOfReplacedPlayer;
    /** Whether the last unpredicted tick under another camera since the last prediction left no stuck multiplier. */
    private boolean cameraTickClearedStuckSpeed;

    private final RideTickStuckContact rideTickStuckContact = new RideTickStuckContact();
    private final PassengerRideTick passengerRideTick = new PassengerRideTick();

    private boolean bedrockSleepingStateObserved;
    private TeleportData bedrockTeleport;
    private PredictionSetbackState activeBedrockSetbackState;
    private final WorldStageBuilder worldStageBuilder = new WorldStageBuilder();
    private final CollisionModifier collisionProbe = new CollisionModifier();
    private int nextResultPoolGen;
    private final SimpleCollisionBox highestRiseBox = new SimpleCollisionBox();
    private final NextTickVelocityDeriver.Scratch velocityScratch = new NextTickVelocityDeriver.Scratch();
    private final StepCollisionMemo stepCollisionMemo = new StepCollisionMemo();
    private final SimpleCollisionBox changedBlockScratch = new SimpleCollisionBox();
    private final SimpleCollisionBox changedBlockReachScratch = new SimpleCollisionBox();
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

    /**
     * Whether the client's Entity#collide may have placed the player at {@code (x, y, z)} against the entity at
     * {@code box}, which overlaps the fit box {@code fit} by under 1.0E-7 on some axes: the last committed tick ended
     * there on foot and kept no entity boxes, or one of the entity boxes it gathered met the player's box beyond
     * 1.0E-7 on every other axis and had each overlapped face at least as far out as {@code box} has it.
     * VoxelShape#collideX stops a move against a face only past 1.0E-7 of overlap on the other two axes, and
     * then onto that face, so a face that since moved toward the player leaves a rounding overlap. A step onto
     * {@code box} is no such placement when its float height ends the player inside the box.
     */
    public boolean collidedAtEndWith(double x, double y, double z, SimpleCollisionBox box, SimpleCollisionBox fit) {
        Vec3 end = this.collidedEnd;
        if (end == null || end.x != x || end.y != y || end.z != z) return false;
        SimulationContext context = this.collidedContext;
        if (steppedInto(context.getStart().y, y, box.maxY)) return false;
        List<SimpleCollisionBox> boxes = context.getEntityCollisionBoxesForMovementTick();
        List<SimulationContext.HardCollidingEntityCollision> hard =
                context.getHardCollidingEntityCollisionsForMovementTick();
        if (boxes == null || hard == null) return true;
        for (int i = 0, size = boxes.size(); i < size; i++) {
            if (heldFaces(boxes.get(i), box, fit)) return true;
        }
        for (int i = 0, size = hard.size(); i < size; i++) {
            if (heldFaces(hard.get(i).box(), box, fit)) return true;
        }
        return false;
    }

    /**
     * Whether a step from {@code startY} onto {@code top} ends at {@code endY} below it: Entity#collide raises the
     * player by a height Entity#collectCandidateStepUpHeights rounds to float.
     */
    private static boolean steppedInto(double startY, double endY, double top) {
        return endY > startY && endY < top && endY == startY + (float) (top - startY);
    }

    private static boolean heldFaces(SimpleCollisionBox gathered, SimpleCollisionBox box, SimpleCollisionBox fit) {
        return heldFace(gathered.minX, gathered.maxX, box.minX, box.maxX, fit.minX, fit.maxX)
                && heldFace(gathered.minY, gathered.maxY, box.minY, box.maxY, fit.minY, fit.maxY)
                && heldFace(gathered.minZ, gathered.maxZ, box.minZ, box.maxZ, fit.minZ, fit.maxZ);
    }

    /**
     * On one axis: where {@code box} overlaps {@code fit} past 1.0E-7, the gathered box met the player's box (the fit
     * box grown by 1.0E-7) past 1.0E-7 too; elsewhere the gathered box reached as far toward the player on the
     * overlapped face.
     */
    private static boolean heldFace(
            double gatheredMin, double gatheredMax, double min, double max, double fitMin, double fitMax) {
        double epsilon = SimpleCollisionBox.COLLISION_EPSILON;
        if (fitMax - epsilon > min && fitMin + epsilon < max) {
            return gatheredMin <= fitMax && fitMin < gatheredMax;
        }
        return min + max < fitMin + fitMax ? gatheredMax >= max : gatheredMin <= min;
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

    public PredictionCommit getCurrentPredictionCommit() {
        return new PredictionCommit(this.profileCarry, this.validPlayerStartingVels);
    }

    public void applyInactiveBedrockAttributes(
            ac.cult.cultac.bedrock.prediction.integration.BedrockReplayAttributeEvent event) {
        if (!this.player.isBedrockMovement()) return;
        this.applyProfileCommit(
                ((ac.cult.cultac.bedrock.prediction.integration.BedrockReplayAttributeEvent) event.ordinary())
                        .apply(this.getCurrentPredictionCommit()));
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
        this.player.bedrockState.recordActorCreation(runtimeEntityId);
        this.player.compensatedEntities.getSelf().bedrockRuntimeId = runtimeEntityId;
        this.player.compensatedEntities.getSelf().bedrockAttributes =
                ac.cult.cultac.bedrock.prediction.state.BedrockActorAttributes.EMPTY;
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
        if (state.playerLoadedIntoLevel
                || this.player.isBedrockMovement()
                || this.player.localPlayerTicks()
                || state.localPlayerRemoved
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
        var caps = GeyserVelocity.loadingCaps(this.player);
        if (caps.isEmpty()) return;
        // Before the first prediction the set can still be empty. Entity starts with deltaMovement = Vec3.ZERO.
        Set<Vec3> starts = this.validPlayerStartingVels.isEmpty() ? Set.of(Vec3.ZERO) : this.validPlayerStartingVels;
        this.validPlayerStartingVels = GeyserVelocity.applyLaunchCaps(starts, caps);
        if (this.profileCarry instanceof JavaPredictionCarry carry
                && carry.actor() == this.player.compensatedEntities.getSelf()) {
            this.profileCarry = carry.afterGeysers(caps);
        }
    }

    public void onPlayerTickEnd(PacketReceiveEvent event) {
        // LocalPlayer#tick skips LivingEntity#aiStep while removed, in its deathTime-20 tick, and before the level loads.
        boolean aiStepSkipped = !this.player.packetStateData.receivedMovementThisClientTick
                && (!this.player.localPlayerTicks() || this.player.localPlayerRemovedThisTick());
        if (!this.player.isBedrockMovement()) {
            if (!this.player.compensatedEntities.vehicles.hasClientPlayerPassengerState()
                    && !this.player.packetStateData.hasPassengerRotationThisClientTick()) {
                // The shove meets the pose Player#updatePlayerPose left at the end of the tick.
                SimpleCollisionBox pistonPush = this.currentPredictionVehicle() == null
                                && !this.player.compensatedWorld.pistons.reportsAfterBlockEntities()
                                && this.player.compensatedWorld.pistons.hasTickEndPistons()
                        ? this.player.compensatedWorld.pistons.pushOnLastClientTick(
                                this.player.compensatedEntities.getSelf().getRiding() != null
                                        ? GetBoundingBox.getCollisionBoxForPlayer(
                                                this.player, this.player.x, this.player.y, this.player.z)
                                        : GetBoundingBox.getPlayerBoundingBox(
                                                this.player,
                                                this.player.poseAtTickEnd(),
                                                this.player.x,
                                                this.player.y,
                                                this.player.z))
                        : null;
                // LocalPlayer#tickDeath removes the player at deathTime 20: that tick skips aiStep, later ones skip
                // LocalPlayer#tick, until login or respawn.
                if (!this.player.packetStateData.receivedMovementThisClientTick
                        && !this.player.packetStateData.localPlayerRemoved
                        && !this.player.localPlayerRemovedThisTick()) {
                    if (this.player.localPlayerTicks()) {
                        Vec3 from = new Vec3(this.player.x, this.player.y, this.player.z);
                        this.player.checkManager.getExplosionHandler().beforeNoPositionTravel(from);
                        PredictionResult result;
                        this.predictingSyntheticTickEnd = event.isSynthetic();
                        this.player.compensatedWorld.pistons.judgeEndedTravel(true);
                        try {
                            result = this.advanceNoPositionClientTick(
                                    from,
                                    this.player.xRot,
                                    this.player.yRot,
                                    this.player.cameraEntity.mayLeaveTicksUnreported());
                        } finally {
                            this.player.compensatedWorld.pistons.judgeEndedTravel(false);
                            this.predictingSyntheticTickEnd = false;
                        }
                        if (this.isAcceptedNoPositionTick(result)) {
                            this.couldPotentiallyTickSkip = true;
                        }
                        // LocalPlayer#sendPosition sends StatusOnly whenever onGround changes, so a tick without
                        // one keeps the last sent onGround, judged like that StatusOnly.
                        if (!result.isExempt() && !result.hasFlag(NoFallPseudo.class) && !result.isGroundHeld()) {
                            this.lastOnGround = DesyncStatus.fromBoolean(this.player.onGround);
                        }
                        // Player#tick clears a spectator's onGround every tick, and LocalPlayer#sendPosition sends
                        // nothing while another entity is the camera.
                        if (this.player.gamemode == GameMode.SPECTATOR
                                && this.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
                            this.player.onGround = false;
                            this.lastOnGround = DesyncStatus.FALSE;
                        }
                    }
                }
                // Minecraft#tick runs piston block entities after LocalPlayer#tick
                // and its movement packet. Entity#move(PISTON) can change onGround
                // at that later boundary. Preserve the existing push approximation
                // in the carried ground state, including across handleMovePlayer's
                // position corrections, which do not assign Entity#onGround.
                // Do this after idle travel too, so it affects the following tick.
                // From 26.3 Minecraft#tick sends changes after block entities, so a shove that changes onGround
                // always sends a movement packet.
                this.groundBeforePistonPass = this.lastOnGround;
                if (pistonPush != null && !pistonPush.isEmpty()) {
                    boolean staysOff = this.lastOnGround == DesyncStatus.FALSE && pistonPush.minY >= 0.0D;
                    this.lastOnGround = staysOff || this.player.compensatedWorld.pistons.shovedUp()
                            ? DesyncStatus.FALSE
                            : DesyncStatus.UNKNOWN;
                }
            }
        }
        if (!this.player.isBedrockMovement()) this.slowByPistonShoves();
        if (this.player.packetStateData.flyingStopAfterTravel) {
            this.stopFlyingAfterTravel();
        }
        this.player.checkManager.getExplosionHandler().afterLocalTravel();
        if (!aiStepSkipped) this.recordInputItemUse();
        this.endTickForChangedStuckSpeed(aiStepSkipped);
        this.player.packetEntityReplication.tickEntitiesAfterTravel();
    }

    /** The Entity#getBlockSpeedFactor of the piston shoves after this tick's travel, on the velocity it left. */
    private void slowByPistonShoves() {
        CompensatedWorldPistons pistons = this.player.compensatedWorld.pistons;
        float factor = pistons.shoveSpeedFactor();
        if (factor == 1.0F) return;
        Set<Vec3> slowed = new HashSet<>();
        for (Vec3 velocity : this.validPlayerStartingVels) {
            if (pistons.isShoveSpeedFactorOpen()) slowed.add(velocity);
            slowed.add(new Vec3(velocity.x * factor, velocity.y, velocity.z * factor));
        }
        this.validPlayerStartingVels = slowed;
        if (this.profileCarry instanceof JavaPredictionCarry carry
                && carry.actor() == this.player.compensatedEntities.getSelf()) {
            this.profileCarry = carry.withSpeedFactor(factor, pistons.isShoveSpeedFactorOpen());
        }
    }

    /** LocalPlayer#modifyInput of the client tick that ends: the item in use slows no passenger's input. */
    private void recordInputItemUse() {
        this.lastInputItemUse = !this.player.usesModernJavaItemUse()
                        || this.player.compensatedEntities.playerEntity.getRiding() != null
                ? ClientItemUseState.Snapshot.NONE
                : ItemUseInventory.prepare(this.player);
    }

    private void handleMovePlayer(ServerboundMovePlayer packet, boolean teleport) {
        if (!this.player.isBedrockMovement()) {
            ServerboundMovePlayer flying = packet;
            if (!flying.hasPosition()) {
                // A rotation-only packet answering a teleport came from the packet handler, not LocalPlayer#tick.
                if (!teleport) {
                    if (!this.isPassengerRotationOnlyTick(packet)) {
                        this.player.cameraEntity.onOwnCameraMove();
                        this.player.onGround = flying.onGround();
                        Vec3 from = new Vec3(this.player.x, this.player.y, this.player.z);
                        this.player.checkManager.getExplosionHandler().beforeLocalTravel(from);
                        PredictionResult result =
                                this.advanceNoPositionClientTick(from, this.player.xRot, this.player.yRot, false);
                        boolean isPointThree = this.isAcceptedNoPositionTick(result);
                        if (isPointThree) {
                            this.couldPotentiallyTickSkip = true;
                        }

                        boolean didFlagNoFall = result.hasFlag(NoFallPseudo.class);
                        if (didFlagNoFall || result.isGroundHeld()) {
                            Boolean desiredOnGround = result.getDesiredOnGround();
                            if (desiredOnGround != null) {
                                this.player.packetStateData.stageDesiredOnGround(desiredOnGround);
                            }

                            if (didFlagNoFall && !result.isExempt()) {
                                ((NoFallExecutor) this.player.checkManager.getListener(NoFallExecutor.class))
                                        .flag("nopos,g=" + flying.onGround());
                            }
                        }

                        if (!didFlagNoFall && !result.isGroundHeld() || result.isExempt()) {
                            this.lastOnGround = DesyncStatus.fromBoolean(flying.onGround());
                            if (!this.lastOnGround.is(flying.onGround()) && this.lastPrediction != null) {
                                this.lastOnGroundSkip.reset();
                            }
                        }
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
        if (positionUpdate.getTeleportData().isTeleport()) {
            this.handleTeleport(positionUpdate.getTeleportData());
        } else {
            this.player.cameraEntity.onOwnCameraMove();
            this.player.checkManager.getExplosionHandler().beforeLocalTravel(positionUpdate.getFrom());
            if (!this.player.isBedrockMovement()
                    && (this.player.checkManager.getKnockbackHandler().hasPacketVelocity()
                            || this.player.checkManager.getExplosionHandler().hasPacketVelocity())) {
                this.tryToAchievePointThree(
                        new Vec3(this.player.x, this.player.y, this.player.z), this.player.xRot, this.player.yRot);
            }

            boolean packetOnGround = positionUpdate.isOnGround();
            PredictionResult result;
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
                    this.lastOnGround = DesyncStatus.fromBoolean(desiredOnGround);
                } else {
                    this.lastOnGround = DesyncStatus.fromBoolean(!positionUpdate.isOnGround());
                }
            } else {
                this.lastOnGround = DesyncStatus.fromBoolean(packetOnGround);
            }
            // LocalPlayer#sendPosition sends the position Entity#move left, so the client was never at one that rises
            // where no accepted move does: the move is set back.
            if (result != null && !result.isExempt() && result.isUnmovedRise()) {
                this.player.checkManager.getNoFall().executeViolationSetback();
            }

            this.player.onGround = packetOnGround;
        }
    }

    /** The server receives {@code packet} of a Java client. */
    public void onMovementForwarded(ServerboundMovePlayer packet) {
        this.groundHold.movementForwarded(packet);
    }

    private void handleTeleport(TeleportAcceptData teleportAcceptData) {
        TeleportData teleportData = teleportAcceptData.getTeleportData();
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
            // The teleport may turn or replace the deltaMovement the edge held.
            if (this.lastPrediction != null && !teleportData.keepsVelocity()) this.lastPrediction.setSneakEdgeDelta(null);
            if (this.pushesWhileLoadingLevel != null) {
                this.pushesWhileLoadingLevel = inheritedRange(teleportData, this.pushesWhileLoadingLevel);
                if (this.pushesWhileLoadingLevel == null) this.ticksWhileLoadingLevel = 0;
            }
            Set<Vec3> existingVectors = this.player.compensatedFireworks.boosted(
                    this.validPlayerStartingVels, this.lastXRot, this.lastYRot);
            this.validPlayerStartingVels = new HashSet<>();

            for (Vec3 vector : existingVectors) {
                this.validPlayerStartingVels.add(
                        this.player.isBedrockMovement() ? Vec3.ZERO : teleportData.applyToVelocity(vector));
            }
            if (this.profileCarry instanceof JavaPredictionCarry carry && !carry.states().isEmpty()) {
                JavaPredictionCarry moved = this.carryThroughTeleport(carry, teleportData);
                if (this.carryWithChangedStuckBlock == carry) this.carryWithChangedStuckBlock = moved;
                this.profileCarry = moved;
            }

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
        this.couldPotentiallyTickSkip = false;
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

    /** Each candidate keeps its fall distance and stuck speed through the last tick's boosts and the teleport. */
    private JavaPredictionCarry carryThroughTeleport(JavaPredictionCarry carry, TeleportData teleportData) {
        List<JavaPredictionCarry.State> states = new ArrayList<>();
        for (JavaPredictionCarry.State state : carry.states()) {
            for (Vec3 velocity : this.player.compensatedFireworks.boosted(
                    Set.of(state.velocity()), this.lastXRot, this.lastYRot)) {
                JavaPredictionCarry.State moved = new JavaPredictionCarry.State(
                        teleportData.applyToVelocity(velocity), state.fallDistance(), state.stuckSpeed());
                if (!states.contains(moved)) states.add(moved);
            }
        }
        return new JavaPredictionCarry(carry.actor(), carry.fallDistance(), states);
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
     * Entity#setOnGround of a movement packet the client handled for {@code root}: its checkSupportingBlock looks for
     * the supporting block where the root is.
     */
    public void applyPacketGround(PacketEntity root, boolean onGround) {
        if (this.lastPrediction == null
                || this.lastPrediction.getSimulationContext().getVehicle() != root) return;
        if (root.clientPhysicalPosition == null) return;
        this.supportAfterCorrection = this.supportUnder(root, root.clientPhysicalPosition, onGround);
    }

    /** Whether Entity#checkSupportingBlock finds a block under {@code root} at {@code at}. */
    public boolean standsOnBlock(PacketEntity root, @Nullable Vec3 at) {
        return at != null && this.supportUnder(root, at, true).getBlockPos() != null;
    }

    private MainSupportingBlockData supportUnder(PacketEntity root, Vec3 at, boolean onGround) {
        return this.worldStageBuilder.findMainSupportingBlockPos(
                this.player,
                null,
                0.0D,
                0.0D,
                GetBoundingBox.getPacketEntityBoundingBox(this.player, at.x, at.y, at.z, root),
                onGround);
    }

    public PredictionResult onVehiclePositionUpdate(VehiclePositionUpdate positionUpdate) {
        this.player.checkManager.getExplosionHandler().beforeLocalTravel(positionUpdate.getFrom());

        if (!this.player.isBedrockMovement() && !positionUpdate.isHasOnGround()) {
            PacketEntity vehicle = this.currentPredictionVehicle();
            if (vehicle != null
                    && (this.lastPrediction == null
                            || this.lastPrediction.getSimulationContext().getVehicle() != vehicle)) {
                this.lastOnGround = DesyncStatus.fromBoolean(vehicle.onGround);
            }
        }

        List<HandOverTravel> travels = this.possibleHandOverTravels(positionUpdate);
        PredictionResult result = this.callPrediction(
                positionUpdate.getTo(),
                positionUpdate.getFrom(),
                positionUpdate.isOnGround(),
                positionUpdate.getXRot(),
                positionUpdate.getYRot());
        this.handOverTravels = result == null ? List.of() : travels;
        if (!travels.isEmpty()) this.handOverVelocities = Set.copyOf(this.validPlayerStartingVels);
        if (positionUpdate.isHasOnGround()) {
            this.lastOnGround = DesyncStatus.fromBoolean(positionUpdate.isOnGround());
        }

        return result;
    }

    /** A travel a root may have made while its move reported its interpolation target, and what it leaves. */
    private record HandOverTravel(Vec3 travel, PredictionResult result, PredictionCommit commit) {}

    /**
     * The travel from each velocity the root may start with, when its move reports the interpolation target: that move
     * tells none of them apart. Empty when one velocity is left or too many are.
     */
    private List<HandOverTravel> possibleHandOverTravels(VehiclePositionUpdate update) {
        CompensatedVehicleState vehicles = this.player.compensatedEntities.vehicles;
        Set<Vec3> starts = this.validPlayerStartingVels;
        if (starts.size() < 2
                || starts.size() > MAX_HAND_OVER_TRAVELS
                || this.player.isBedrockMovement()
                || !vehicles.reportsHandOverTarget(this.currentPredictionVehicle(), update.getTo())) return List.of();
        MovementProfile profile = MovementProfiles.forPlayer(this.player);
        List<HandOverTravel> travels = new ArrayList<>(starts.size());
        try {
            for (Vec3 start : List.copyOf(starts)) {
                this.validPlayerStartingVels = new HashSet<>(Set.of(start));
                PredictionResult result =
                        this.probeVehicleMove(update.getFrom(), update.getTo(), update.getXRot(), update.getYRot());
                Vec3 travel = vehicles.acceptHandOverTravel(result);
                travels.add(new HandOverTravel(
                        travel,
                        result,
                        MovementEngines.requireForProfile(profile)
                                .commitNextTick(this.player, result, this.lastPrediction, travel, this.profileCarry)));
            }
        } finally {
            this.validPlayerStartingVels = starts;
        }
        return travels;
    }

    /**
     * Before {@code root} steps along the path whose target its last move reported: of the travels that move may hide,
     * the root made the one this move, {@code report}, follows from. InterpolationHandler#interpolate carries the travel
     * into the target, which the root reports until the last step and starts its next travel from after it. A velocity
     * given to the root since that travel stays: it replaces what the travel left, not the travel.
     */
    public void settleHandOverTravel(PacketEntity root, Vec3 report, float xRot, float yRot) {
        List<HandOverTravel> travels = this.handOverTravels;
        this.handOverTravels = List.of();
        CompensatedVehicleState vehicles = this.player.compensatedEntities.vehicles;
        if (travels.isEmpty() || !vehicles.reportedHandOverTargetLastTick(root)) return;
        boolean replaced = !this.handOverVelocities.equals(this.validPlayerStartingVels);
        PredictionCommit committed = this.getCurrentPredictionCommit();
        PredictionResult last = this.lastPrediction;
        HandOverTravel made = null;
        try {
            double best = this.missedBy(root, vehicles.lastHandOverTravel(), report, xRot, yRot);
            for (HandOverTravel travel : travels) {
                if (!replaced) this.applyHandOverTravel(travel);
                double missed = this.missedBy(root, travel.travel(), report, xRot, yRot);
                if (missed >= best) continue;
                best = missed;
                made = travel;
            }
        } finally {
            this.applyProfileCommit(committed);
            this.lastPrediction = last;
        }
        if (made == null) return;
        if (!replaced) this.applyHandOverTravel(made);
        vehicles.replaceHandOverTravel(root, made.travel());
    }

    private void applyHandOverTravel(HandOverTravel travel) {
        this.applyProfileCommit(travel.commit());
        this.lastPrediction = travel.result();
    }

    /** How far {@code report} is from the moves {@code root} can send after {@code travel}. */
    private double missedBy(PacketEntity root, Vec3 travel, Vec3 report, float xRot, float yRot) {
        Vec3 target = root.newPacketLocation.targetPosition();
        if (RootVehicleInterpolationCollision.carriesSinceLastStep(this.player, travel.lengthSqr())
                && RootVehicleInterpolationCollision.shouldShiftRootInterpolationTarget(
                        this.player, root, target, travel)) {
            target = target.add(travel);
        }
        if (root.newPacketLocation.remainingPathTicks() > 1) return report.distanceTo(target);
        PredictionResult result = this.probeVehicleMove(target, report, xRot, yRot);
        return result.getTarget().distanceTo(result.getAcceptedClosestToTarget());
    }

    /** What a root's next travel starts from beside the root's own fields. */
    public record RootStart(
            Set<Vec3> velocities,
            DesyncStatus onGround,
            @Nullable MainSupportingBlockData support,
            @Nullable PredictionCarry carry) {}

    public RootStart captureRootStart() {
        return new RootStart(
                Set.copyOf(this.validPlayerStartingVels),
                this.lastOnGround,
                this.supportAfterCorrection,
                this.profileCarry);
    }

    public void restoreRootStart(RootStart start) {
        this.validPlayerStartingVels = new HashSet<>(start.velocities());
        this.lastOnGround = start.onGround();
        this.supportAfterCorrection = start.support();
        this.profileCarry = start.carry();
    }

    /**
     * The travel of a root's tick from {@code from} whose move {@code report} names its path's target, after which the
     * root's next travel starts from what this one leaves.
     */
    public Vec3 endHiddenTravel(Vec3 from, Vec3 report, boolean onGround, float xRot, float yRot) {
        PredictionResult result = this.probeVehicleMove(from, report, xRot, yRot);
        Vec3 travel = this.player.compensatedEntities.vehicles.acceptHandOverTravel(result);
        PredictionCommit commit = MovementEngines.requireForProfile(MovementProfiles.forPlayer(this.player))
                .commitNextTick(this.player, result, this.lastPrediction, travel, this.profileCarry);
        this.validPlayerStartingVels = new HashSet<>(commit.startingVelocities());
        this.profileCarry = commit.carry();
        this.statesLeftOut |= commit.leftOut();
        this.lastOnGround = DesyncStatus.fromBoolean(onGround);
        PacketEntity root = result.getSimulationContext().getVehicle();
        Vec3 end = from.add(travel);
        this.supportAfterCorrection = this.mainSupportingBlockAfter(
                GetBoundingBox.getPacketEntityBoundingBox(this.player, end.x, end.y, end.z, root), travel, onGround);
        return travel;
    }

    /** Where the travel of {@link #endHiddenTravel} ends. */
    public Vec3 hiddenTravelEnd(Vec3 from, Vec3 report, float xRot, float yRot) {
        PredictionResult result = this.probeVehicleMove(from, report, xRot, yRot);
        return from.add(this.player.compensatedEntities.vehicles.acceptHandOverTravel(result));
    }

    /** How far the travel of a root's tick from {@code from} ends from its reported move to {@code to}. */
    public double vehicleMoveMissedBy(Vec3 from, Vec3 to, float xRot, float yRot) {
        PredictionResult result = this.probeVehicleMove(from, to, xRot, yRot);
        return result == null
                ? Double.POSITIVE_INFINITY
                : result.getTarget().distanceTo(result.getAcceptedClosestToTarget());
    }

    private PredictionResult probeVehicleMove(Vec3 from, Vec3 to, float xRot, float yRot) {
        this.judgesProbe = true;
        try {
            return this.callPrediction(
                    to.subtract(from), from, to, true, xRot, yRot, null, MovementProfiles.forPlayer(this.player));
        } finally {
            this.judgesProbe = false;
        }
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
                this.lastTickSkip,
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

    public void relocateBedrockPassenger(ac.cult.cultac.bedrock.prediction.state.BedrockMovementState vehicle) {
        Vec3 position = BedrockVehiclePredictionState.passengerPosition(vehicle);
        this.applyProfileCommit(BedrockMovementEngine.INSTANCE.relocatePassenger(
                this.profileCarry, position, vehicle.coordinateFrame()));
        this.commitPlayerPosition(position);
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
                    this.lastTickSkip,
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
                this.lastTickSkip,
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
        PredictionCommit reconciledCommit = this.bedrockTeleport == null
                        && this.player
                                .getSetbackTeleportUtil()
                                .bedrockTeleports()
                                .mustAcknowledgeBedrockTransportTeleport()
                ? commit
                : BedrockMovementEngine.INSTANCE.reconcileCommittedPosition(
                        commit,
                        frame.getPosition(),
                        CultAPI.INSTANCE.getConfigManager().getBedrockMovementPositionReconciliationStep());
        this.commitPredictionState(result, observed, observed.subtract(start), yaw, pitch, profile, reconciledCommit);
        this.player.bedrockState.movementCorrections.record(
                this.player, frame, result.getSimulationContext().getVehicle(), result, reconciledCommit);
        return result;
    }

    public void resetBedrockVehicle(
            PacketEntity vehicle,
            Vec3 position,
            Vec3 velocity,
            float yaw,
            float pitch,
            boolean onGround,
            PredictionSetbackState setback) {
        PredictionCommit old = setback != null
                ? setback.commit()
                : vehicle.bedrockPrediction == null ? null : vehicle.bedrockPrediction.commit();
        vehicle.clientPhysicalPosition = position;
        vehicle.deltaMovement = velocity;
        vehicle.onGround = onGround;
        if (old == null) return;
        var entries = BedrockProfileState.profileEntries(old.carry()).stream()
                .map(entry -> {
                    var state = entry.state();
                    return entry.withState(
                            state.withPhysicalFeetPosition(BedrockVectorAdapter.toBedrock(position), 0.0D)
                                    .withRotation(yaw + (state.isBoat() ? 90.0F : 0.0F), pitch)
                                    .withVelocityAndCollisionFlags(
                                            BedrockVectorAdapter.toBedrock(velocity),
                                            state.collisionFlags().withTeleportOnGround(onGround)));
                })
                .toList();
        PredictionCommit commit = new PredictionCommit(
                new ac.cult.cultac.bedrock.prediction.integration.BedrockNextTickStates(entries), Set.of(velocity));
        vehicle.bedrockPrediction = new BedrockVehiclePredictionState(commit, null);
        BedrockVehiclePredictionState.commitTransform(vehicle, commit.carry());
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

    /**
     * The squared length of the largest delta movement the client can start this move with: a trusted carried
     * velocity or a pending set_entity_motion, plus a pending explosion push and this tick's riptide push. Entity#move
     * takes the whole delta, so a move this long is a vanilla move the prediction judges.
     */
    private double maxKnownDeltaMovementSqr() {
        double replacedSqr = Math.max(
                maxPacketVelocitySqr(this.player.checkManager.getKnockbackHandler()),
                Math.min(this.trustedCarrySqr, maxLengthSqr(this.validPlayerStartingVels)));
        double speed = Math.sqrt(replacedSqr)
                + Math.sqrt(maxPacketVelocitySqr(this.player.checkManager.getExplosionHandler()))
                + this.riptideReleasePush();
        return speed * speed;
    }

    /**
     * What a long move the prediction leaves unjudged may carry on: a single velocity the server sent, or the carry it
     * started with after the least drag of the travel methods. No sum, which an unanswered packet would add to each move.
     */
    private double unjudgedCarrySqr() {
        return Math.max(
                Math.max(
                        maxPacketVelocitySqr(this.player.checkManager.getKnockbackHandler()),
                        maxPacketVelocitySqr(this.player.checkManager.getExplosionHandler())),
                this.trustedCarrySqr * LEAST_DRAG * LEAST_DRAG);
    }

    /**
     * The length of the push TridentItem#releaseUsing adds to the delta movement on this tick's released spin: the
     * trident_spin_attack_strength of the released trident, 1.5 plus 0.75 per riptide level above the first.
     */
    private double riptideReleasePush() {
        int level = this.player.packetStateData.riptideLevel;
        if (level == 0 || this.player.isBedrockMovement() || this.currentPredictionVehicle() != null) return 0.0;
        return 3.0F * ((1.0F + level) / 4.0F);
    }

    private static double maxLengthSqr(Set<Vec3> velocities) {
        double max = 0.0;
        for (Vec3 velocity : velocities) {
            max = Math.max(max, velocity.lengthSqr());
        }
        return max;
    }

    private static double maxPacketVelocitySqr(PacketModHandler handler) {
        double max = Math.max(lengthSqr(handler.firstBread), lengthSqr(handler.secondBread));
        for (TransactionVel velocity : handler.overriddenVels) {
            max = Math.max(max, lengthSqr(velocity));
        }
        return max;
    }

    private static double lengthSqr(TransactionVel velocity) {
        return velocity == null ? 0.0 : velocity.getVel().lengthSqr();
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
        double length = diff.lengthSqr();
        if (length > 1.0) {
            Check crashCheck = (Check) this.player.checkManager.getListener(CrashF.class);
            crashCheck.debug(() -> "length=" + length);
        }

        if (length > 400.0
                && length - this.maxKnownDeltaMovementSqr() > 400.0
                && !this.player.compensatedEntities.vehicles.reportsHandOverTarget(
                        this.currentPredictionVehicle(), to)) {
            Check crashCheck = (Check) this.player.checkManager.getListener(CrashF.class);
            if (this.player.getSetbackTeleportUtil().hasFullyLoaded() && !this.player.serverChecksOff()) {
                crashCheck.flag("len " + diff.length());
            }

            this.player.getSetbackTeleportUtil().executeViolationSetback(crashCheck);
            return null;
        } else {
            this.longMoveCarrySqr = length > 400.0 ? this.unjudgedCarrySqr() : 0.0;
            boolean flyingThroughTravel = this.keepsFlyingThroughTravel(onGround);
            boolean predictionOnGround = this.movementStartOnGround(onGround);
            this.player.onGround = predictionOnGround;
            MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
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
                this.longMoveCarrySqr = 0.0;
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
        this.probesSentPosition = !withheld;
        try {
            PredictionResult sent = this.callPrediction(diff, from, to, true, xRot, yRot, null, movementProfile);
            if (sent.isExempt() || sent.getFlags().isEmpty()) return false;
            PredictionResult turned = this.callPrediction(
                    diff, from, to, true, this.unsentLook.yaw(), this.unsentLook.pitch(), null, movementProfile);
            if (!UnsentLook.explains(sent, turned)) return false;
            this.lastSentLookProbe = sent;
            return true;
        } finally {
            this.judgesProbe = false;
            this.probesSentPosition = false;
        }
    }

    /** The unsent look this processor's player turned to. */
    public UnsentLook getUnsentLook() {
        return this.unsentLook;
    }

    /** Whether the probe running now predicts a move whose exact position the client sent. */
    public boolean probesSentPosition() {
        return this.probesSentPosition;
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
            if (this.predictingReportedMove && !this.player.isBedrockMovement()) {
                PistonPushes pushes =
                        result.getSimulationContext().getWorldData().getPistonPushes();
                result.setFallEndedByPiston(pushes != null
                        && !pushes.getPistonPush().isEmpty()
                        && this.player.compensatedWorld.pistons.reportsAfterBlockEntities()
                        && this.player.compensatedWorld.pistons.endedFallAfterTravel(
                                ExternalMovementUncertainty.reportedBoxAfterTravel(this.player, result)));
            }
            PredictionCommit commit = preparedCommit;
            if (commit == null) {
                // The movement's end state is resolved in the world it was predicted in.
                this.player.compensatedWorld.setInFlightView(result.isInFlightWorld());
                if (result.isKeptFloorWorld()) {
                    this.player.compensatedWorld.showKeptFloor(
                            result.getSimulationContext().getEnd().y);
                }
                this.player.compensatedWorld.setClientOnlyView(result.isClientOnlyWorld() || result.isClientLevelEnd());
                this.player.compensatedWorld.setRestView(result.isClientRestWorld());
                this.player.compensatedWorld.setServerStateView(result.isServerStateWorld());
                try {
                    commit = MovementEngines.requireForProfile(movementProfile)
                            .commitNextTick(this.player, result, this.lastPrediction, diff, this.profileCarry);
                    if (!this.player.isBedrockMovement()) {
                        this.lastWorldEyeInWater = this.worldStageBuilder.eyeInWaterAfterTravel(
                                this.player, result.getSimulationContext(), to);
                        WorldData endedWorld = result.getSimulationContext().getWorldData();
                        endedWorld.setEyeLeftInWater(this.lastWorldEyeInWater || endedWorld.isEyeOpen());
                    }
                } finally {
                    this.player.compensatedWorld.hideKeptFloor();
                    this.player.compensatedWorld.setInFlightView(false);
                    this.player.compensatedWorld.setClientOnlyView(false);
                    this.player.compensatedWorld.setRestView(false);
                    this.player.compensatedWorld.setServerStateView(false);
                }
            }
            this.statesLeftOut |= result.isStartsLeftOut();
            if (this.statesLeftOut && diff.lengthSqr() != 0.0D && !JavaMovementEngine.hidesStart(result)) {
                this.statesLeftOut = false;
            }
            this.applyProfileCommit(commit);
            if (commit != null && commit.leftOut() || result.isStartsLeftOut()) this.logLeftOutStates();
            if (this.validPlayerStartingVels.size() < 2) this.statesLeftOut = false;
            this.profileCarry = this.groundHold.carryAfterSkippedMove(this.profileCarry);
            PredictionResult previous = this.lastPrediction;
            if (!this.player.isBedrockMovement()
                    && result.getSimulationContext().stopsFallFlyingAfterTravel()) {
                PacketEntity vehicle = result.getSimulationContext().getVehicle();
                if (vehicle == null) this.player.isGliding = false;
                // The root's LivingEntity#stopFallFlying holds until a set_entity_data carries its flags again.
                else vehicle.actionSharedFlags &= ~0x80;
            }
            this.lastPrediction = result;
            this.lastPredictionSynthetic = this.predictingSyntheticTickEnd;
            this.collidedEnd = result.getSimulationContext().getVehicle() == null ? to : null;
            this.collidedContext = result.getSimulationContext();
            this.supportAfterCorrection = null;
            this.carriedPush = CarriedPush.IDENTITY;
            this.rideTicksSinceLastPrediction = false;
            this.cameraTickClearedStuckSpeed = false;
            this.lastPredictionOfReplacedPlayer = false;
            this.pushesWhileLoadingLevel = null;
            this.keptVelocityTurn = null;
            this.ticksWhileLoadingLevel = 0;
            this.lastXRot = xRot;
            this.lastYRot = yRot;
            this.commitSprintOutcomes(result);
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
            this.player.packetStateData.riptideAlternativeLevel = 0;
            this.player.packetStateData.riptideReleaseCertain = false;
            this.player.riptideSpinAttackTicks = Math.max(0, this.player.riptideSpinAttackTicks - 1);
            this.couldPotentiallyTickSkip = false;
            this.player.compensatedEntities.fishingRodPulls.clear();
            Pose heldPoseOutOfSwim = null;
            if (!this.player.isBedrockMovement()) {
                WorldData worldData = result.getSimulationContext().getWorldData();
                boolean swimming = worldData.isSwimming();
                boolean swimMayHaveEnded = worldData.isSwimMayHaveEnded();
                DesyncStatus water = this.worldStageBuilder.waterAfterRelease(this.player, result);
                if (water != null) {
                    swimming &= water.determineOptimistically();
                    swimMayHaveEnded = swimming && water == DesyncStatus.UNKNOWN;
                }
                heldPoseOutOfSwim = this.player.swimState.poseOutOfSwim();
                this.player.swimState.onClientTick(swimming, swimMayHaveEnded, this.player.isFlying);
                this.player.swimState.onWater(worldData.getInWater() == DesyncStatus.FALSE);
            }
            this.updatePoseAfterTravel(result, heldPoseOutOfSwim);
        } else {
            this.applyProfileCommit(preparedCommit);
        }
        double carrySqr = maxLengthSqr(this.validPlayerStartingVels);
        boolean judged = !result.isExempt() && result.getFlags().isEmpty();
        this.trustedCarrySqr = judged ? carrySqr : Math.min(carrySqr, this.longMoveCarrySqr);
        this.longMoveCarrySqr = 0.0;
    }

    private void updatePoseAfterTravel(PredictionResult result, Pose heldPoseOutOfSwim) {
        // A rider's pose follows its own tick at its seat, which recordRideTick runs.
        if (!this.player.isBedrockMovement() && this.player.inVehicle()) {
            this.player.refreshPlayerPose(this.player.pose);
            this.player.swimState.onPoseUpdated(null);
            return;
        }
        // Player#updatePlayerPose tests the same ClientLevel the player just moved in. A correction can put the
        // player below a placement whose acknowledgement has not yet removed it from that level. A move that waits for
        // its correction's answer is judged in neither level, and its pose is the one the next judged move starts with.
        boolean clientLevel = result.isClientOnlyWorld()
                || result.isClientLevelEnd()
                || this.player.getSetbackTeleportUtil().shouldBlockMovement();
        if (clientLevel) this.player.compensatedWorld.setClientOnlyView(true);
        try {
            Vec3 at = new Vec3(this.player.x, this.player.y, this.player.z);
            // From 26.3 the reported position holds the shoves that follow Player#updatePlayerPose.
            at = at.subtract(ExternalMovementUncertainty.shoveAfterTravel(this.player, result));
            this.player.refreshPlayerPose(
                    this.player.updatedPose(this.player.swimState.swimming(), at.x, at.y, at.z));
            // Player#updatePlayerPose changes no pose while not even the swimming box fits.
            boolean keepsPose = heldPoseOutOfSwim != null
                    && !this.player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.SWIMMING, at.x, at.y, at.z);
            if (keepsPose) {
                this.player.swimState.onPoseUpdated(heldPoseOutOfSwim);
            } else {
                this.player.swimState.onPoseUpdated(
                        this.player.swimState.mayHaveEnded()
                                ? this.player.updatedPose(false, at.x, at.y, at.z)
                                : null);
            }
        } finally {
            if (clientLevel) this.player.compensatedWorld.setClientOnlyView(false);
        }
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
            return;
        }
        // Player#attack calls onAttack from LivingEntity#checkAutoSpinAttack's doAutoAttackOnTouch since 1.21.11.
        if (context.getVehicle() == null
                && context.getWorldData().isSpinAttackTarget()
                && this.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
            this.player.attackStrength.onPossibleTouchAttack();
            this.touchAttackTick = result;
        }
        if (this.player.riptideSpinCertain && WorldStageBuilder.certainlySpinAttacks(this.player, context)) {
            this.player.riptideSpinAttackTicks = 0;
            this.certainSpinHit = true;
        } else if (context.getWorldData().isSpinAttackTarget() || !this.certainlyMissesWalls(result)) {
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
                && !context.isTestingPointThree());
    }

    private boolean certainlyMissesWalls(PredictionResult result) {
        CollideAxisData collide = result.getCollideAxisData();
        return !result.getSimulationContext().isTestingPointThree()
                && this.player.isTickingReliablyFor(1)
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

    /** Each candidate once per sprint modifier it can travel with while a possible attack reset leaves it open. */
    private static List<PredVector> withSprintOutcomes(
            CultPlayer player, SimulationContext context, List<PredVector> candidates) {
        if (context.getVehicle() != null || !player.sprintState.outcomeOpen()) return candidates;
        List<PredVector> split = new ArrayList<>(candidates.size() * 2);
        for (PredVector candidate : candidates) {
            for (ClientSprintState.Outcome outcome : player.sprintState.outcomesFor(candidate.getAttackSlows())) {
                split.add(candidate.withSprintOutcome(outcome));
            }
        }
        return split;
    }

    private void applyProfileCommit(PredictionCommit commit) {
        if (commit == null) {
            this.validPlayerStartingVels.clear();
            this.profileCarry = null;
            this.statesLeftOut = false;
        } else {
            Set<Vec3> velocities = commit.startingVelocities();
            if (!(this.validPlayerStartingVels instanceof ReusableVelocitySet reusable
                    && reusable.refill(velocities))) {
                this.validPlayerStartingVels = new ReusableVelocitySet(velocities);
            }
            this.profileCarry = commit.carry();
            this.statesLeftOut |= commit.leftOut();
            JavaFallDistance.keepOnVehicle(this.player, this.profileCarry);
        }
    }

    /** ClientPacketListener#applyPlayerInfoUpdate -> LocalPlayer#onGameModeChanged(SPECTATOR), at the packet proof. */
    public void applyPlayerInfoSpectatorReset(long sequence) {
        var self = this.player.compensatedEntities.getSelf();
        // The packet writes the local player's deltaMovement, never its mount's.
        if (self.getRiding() == null) {
            this.validPlayerStartingVels = withZeroY(this.validPlayerStartingVels);
            if (this.profileCarry instanceof JavaPredictionCarry carry && carry.actor() == self)
                this.profileCarry = carry.withVelocityY(0);
        }
        if (this.startingVelsBeforeRide != null) this.startingVelsBeforeRide = withZeroY(this.startingVelsBeforeRide);
        self.deltaMovement = self.deltaMovement.with(Direction.Axis.Y, 0);
        this.player.checkManager.getKnockbackHandler().resetVerticalBefore(sequence);
        this.player.checkManager.getExplosionHandler().resetVerticalBefore(sequence);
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

    /** Adds a start with each of {@code speeds} as its vertical deltaMovement to the next tick's starts. */
    public void addVerticalStarts(double[] speeds) {
        Set<Vec3> starts = new HashSet<>(this.validPlayerStartingVels);
        for (Vec3 start : this.validPlayerStartingVels) {
            for (double speed : speeds) starts.add(start.with(Direction.Axis.Y, speed));
        }
        this.validPlayerStartingVels = starts;
        if (this.profileCarry instanceof JavaPredictionCarry carry) this.profileCarry = carry.withVelocitiesY(speeds);
    }

    /**
     * Adds the starts the last tick's moving slime blocks gave the vehicle in {@code box}, which Entity#absSnapTo
     * leaves it. From 26.3 the move before the snap already carried them.
     */
    public void keepSlimeLaunches(SimpleCollisionBox box) {
        CompensatedWorldPistons pistons = this.player.compensatedWorld.pistons;
        if (pistons.reportsAfterBlockEntities()) return;
        for (Direction launch :
                pistons.tickPlayerInPistonPushingArea(box).getSlimeBlockLaunches()) {
            // PistonMovingBlockEntity#moveCollidedEntities sets the axis to the direction's step.
            int step = launch.getModX() + launch.getModY() + launch.getModZ();
            Set<Vec3> starts = new HashSet<>(this.validPlayerStartingVels);
            for (Vec3 start : this.validPlayerStartingVels) starts.add(start.with(launch.getAxis(), step));
            this.validPlayerStartingVels = starts;
            if (this.profileCarry instanceof JavaPredictionCarry carry) {
                this.profileCarry = carry.withVelocities(launch.getAxis(), step);
            }
        }
    }

    public void seedStartingVelocities(Collection<Vec3> velocities) {
        this.validPlayerStartingVels = new HashSet<>(velocities);
        this.keptVelocityTurn = null;
        if (this.lastPrediction != null) this.lastPrediction.setSneakEdgeDelta(null);
    }

    /** Gives each state {@code vehicle} carries every one of {@code velocities} as its deltaMovement. */
    public void replaceCarriedVelocities(PacketEntity vehicle, Collection<Vec3> velocities) {
        if (this.profileCarry instanceof JavaPredictionCarry carry && carry.actor() == vehicle) {
            this.profileCarry = carry.replacingVelocities(velocities);
        }
    }

    /** A rider sends each move of the mount it steers, so its own unsent positions on foot leave the mount's exact. */
    public void endUnsentPositions() {
        this.couldPotentiallyTickSkip = false;
        this.lastTickSkip.setRaw(100);
    }

    /** A passenger packet changes the simulated actor, but does not consume the player's on-foot motion. */
    public void beginRide() {
        this.startingVelsBeforeRide = new HashSet<>(this.validPlayerStartingVels);
        this.standForRide();
    }

    /**
     * Entity#startRiding sets the standing pose, which the next passenger tick replaces. Every passenger list runs it
     * again for the riders it names.
     */
    public void standForRide() {
        this.player.refreshPlayerPose(Pose.STANDING);
        this.player.swimState.onPoseUpdated(null);
    }

    /** The entities that pushed a rider after its Entity#rideTick, and the x/z range of their pushes. */
    public record RiderPushes(int pushers, SimpleCollisionBox pushes) {
        public static final RiderPushes NONE = new RiderPushes(0, new SimpleCollisionBox(0, 0, 0, 0, 0, 0));
    }

    public void findRidersTickingAfterRide(List<PacketEntity> riders, List<SimpleCollisionBox> boxes) {
        this.worldStageBuilder.findRidersTickingAfterRide(this.player, riders, boxes);
    }

    public void recordPushesAfterRide(Vec3 seat, List<PacketEntity> riders, List<SimpleCollisionBox> boxes) {
        this.riderPushes = this.worldStageBuilder.pushesAfterRide(this.player, seat, riders, boxes);
    }

    /** The pushes the first travel after a dismount starts with; null while the last travel's pushes are carried. */
    public @Nullable RiderPushes getRiderPushes() {
        return this.rideTicksSinceLastPrediction ? this.riderPushes : null;
    }

    /** Records whether this client tick ran the local player's Entity#rideTick. */
    public void recordRideTick() {
        this.rideTicked =
                !this.player.isBedrockMovement() && this.player.compensatedEntities.playerEntity.getRiding() != null;
        // LivingEntity#isVisuallySwimming: a crawl, and the FALL_FLYING pose of a glide the server ended, last until this
        // tick's end.
        boolean crawls = this.player.pose == Pose.SWIMMING
                || this.player.pose == Pose.FALL_FLYING && !this.player.isGliding;
        this.lastRideInputSlow = this.rideTicked && crawls
                ? (float) this.player.compensatedEntities.getSelf().sneakingSpeed.value()
                : 1.0F;
        if (!this.rideTicked) {
            this.rideTickStuckSpeeds = 0;
            this.passengerRideTick.clearBoat();
            return;
        }
        this.startingVelsBeforeRide = null;
        this.player.compensatedEntities.fishingRodPulls.removeIf(pull -> pull.vehicle() == null);
        this.player.riptideSpinCertain = false;
        this.rideTickEyeInWater = WorldStageBuilder.passengerEyeInWater(this.player);
        this.lastWorldEyeInWater = this.rideTickEyeInWater;
        Vec3 seat = this.player.compensatedEntities.lastRideTickSeat();
        if (seat == null) {
            this.passengerRideTick.record(this.player, this.player.x, this.player.y, this.player.z, true);
        } else {
            this.passengerRideTick.record(
                    this.player, seat.x, seat.y, seat.z, this.rideTickStuckContact.touchedPowderSnow());
        }
        this.rideTickStuckSpeeds = this.rideTickStuckContact.scan(
                this.player,
                this.player.compensatedEntities.playerEntity.getRiding(),
                seat,
                this.passengerRideTick.inFluid());
        // Player#updatePlayerPose ends the passenger's own tick, before Entity#positionRider seats it again.
        Vec3 at = seat == null ? new Vec3(this.player.x, this.player.y, this.player.z) : seat;
        Pose pose = this.player.updatedPose(false, at.x, at.y, at.z);
        if (pose == this.player.pose) return;
        float pickScale = this.player.pickScale;
        this.player.refreshPlayerPose(pose);
        this.player.pickScale = pickScale;
    }

    public TeleportGroundHold getGroundHold() {
        return this.groundHold;
    }

    /** Whether the current ride has executed Entity#rideTick, rather than only passenger packet handlers. */
    public boolean hasRideTick() {
        return this.rideTicked;
    }

    /** A set_entity_motion of the local passenger after its last Entity#rideTick sets the delta a dismount keeps. */
    public void replaceRideTickVelocity(Vec3 velocity) {
        if (!this.rideTicked) return;
        this.passengerRideTick.setMotion(velocity);
        this.riderPushes = RiderPushes.NONE;
    }

    /** The delta movements the passenger can hold: what its last Entity#rideTick left, else its own from foot. */
    public Collection<Vec3> riderVelocities() {
        List<Vec3> velocities = this.rideTicked ? this.passengerRideTick.velocities() : List.of();
        if (!velocities.isEmpty()) return velocities;
        if (this.startingVelsBeforeRide != null && !this.startingVelsBeforeRide.isEmpty()) {
            return this.startingVelsBeforeRide;
        }
        return List.of(this.player.compensatedEntities.playerEntity.deltaMovement);
    }

    /** Seeds the delta movements the last Entity#rideTick can have left, which a dismount with no velocity resync keeps. */
    public void seedRideTickVelocity() {
        if (!this.rideTicked) {
            if (this.startingVelsBeforeRide != null) this.seedStartingVelocities(this.startingVelsBeforeRide);
            return;
        }
        List<Vec3> velocities = this.passengerRideTick.velocities();
        if (velocities.isEmpty()) return;
        this.player.compensatedEntities.playerEntity.deltaMovement = velocities.get(0);
        this.seedStartingVelocities(velocities);
    }

    /** Seeds the set_entity_motion of a dismount resync, which replaces what the last Entity#rideTick left. */
    public void resyncRideTickVelocity(Vec3 velocity) {
        this.seedStartingVelocity(velocity);
        this.riderPushes = RiderPushes.NONE;
    }

    /** Carries what the last ride tick can have left once the player leaves its vehicle; with none, the on-foot carry stays. */
    public void endRide() {
        this.startingVelsBeforeRide = null;
        if (!this.rideTicked) return;
        this.recordLeftVehicle();
        this.rideTicked = false;
        this.rideTicksSinceLastPrediction = true;
        this.carriedPush = CarriedPush.IDENTITY;
        this.dismountStuckSpeeds = this.rideTickStuckSpeeds;
        if (this.profileCarry instanceof JavaPredictionCarry carry) {
            // LivingEntity#rideTick resets the fall distance after every passenger tick.
            List<JavaPredictionCarry.State> states = new ArrayList<>();
            if (!carry.states().isEmpty()) {
                for (Vec3 velocity : this.validPlayerStartingVels) {
                    states.add(new JavaPredictionCarry.State(velocity, 0.0D, null));
                    for (int i = 0; i < Collisions.PLAYER_STUCK_SPEEDS.size(); i++) {
                        if ((this.dismountStuckSpeeds & (1 << i)) == 0) continue;
                        states.add(
                                new JavaPredictionCarry.State(velocity, 0.0D, Collisions.PLAYER_STUCK_SPEEDS.get(i)));
                    }
                }
            }
            this.profileCarry = new JavaPredictionCarry(this.player.compensatedEntities.getSelf(), 0.0D, states);
            this.carryWithChangedStuckBlock = null;
        }
    }

    private void recordLeftVehicle() {
        SimulationContext last = this.lastPrediction == null ? null : this.lastPrediction.getSimulationContext();
        if (this.player.isBedrockMovement() || last == null || last.getVehicle() == null) return;
        this.leftVehicle = last.getVehicle();
        this.leftVehicleStuckSpeeds = new HashSet<>();
        if (this.profileCarry instanceof JavaPredictionCarry carry && carry.actor() == this.leftVehicle) {
            for (JavaPredictionCarry.State state : carry.states()) {
                if (state.stuckSpeed() != null) this.leftVehicleStuckSpeeds.add(state.stuckSpeed());
            }
        } else {
            Vec3 stuckSpeed = this.lastRequiredStuckSpeed();
            if (stuckSpeed != null) this.leftVehicleStuckSpeeds.add(stuckSpeed);
        }
    }

    /** The multipliers the first move of {@code vehicle} after a mount can take besides none. */
    private Set<Vec3> stuckSpeedsBeforeMount(@Nullable PacketEntity vehicle, @Nullable PredictionResult lastPrediction) {
        if (vehicle == null || vehicle != this.leftVehicle) return Set.of();
        SimulationContext last = lastPrediction == null ? null : lastPrediction.getSimulationContext();
        return last != null && last.getVehicle() == vehicle && !this.rideTicksSinceLastPrediction
                ? Set.of()
                : this.leftVehicleStuckSpeeds;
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
                if (result.getSimulationContext().getWorldData().getInLava().determinePessimistically()) {
                    trueFriction = 0.5;
                }

                if (result.getSimulationContext().getWorldData().getInWater().determineOptimistically()) {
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

            if (reality.getInitialStartingVel().isTickSkip() && reality.getFlagSeverity() == 0.0) {
                this.lastTickSkip.reset();
            }
        }

        result.setRealitiesExtent(valid);
    }

    /**
     * The accepted travel that ends within LocalPlayer#sendPosition's movement threshold of xLast, the best one if it
     * does, else the one ending nearest; a travel ending farther away would have sent its position. A travel moves by
     * its legacy-like prediction vector: LivingEntity#travel's moveRelative input is part of the Entity#move delta.
     */
    static PredictionResult travelWithinMovementThreshold(
            PredictionResult travelled, Vec3 position, Vec3 sent, double threshold) {
        double nearestSqr = threshold * threshold;
        if (sent.distanceToSqr(position.add(travelled.getLegacyLikePredictionVector())) <= nearestSqr) {
            return travelled;
        }
        PredictionResult nearest = null;
        List<PredictionResult> realities = travelled.getRealities();
        for (int i = 0, size = realities.size(); i < size; i++) {
            PredictionResult reality = realities.get(i);
            if (reality.getFlagSeverity() != 0.0) continue;
            double distanceSqr = sent.distanceToSqr(position.add(reality.getLegacyLikePredictionVector()));
            if (distanceSqr <= nearestSqr) {
                nearestSqr = distanceSqr;
                nearest = reality;
            }
        }
        return nearest;
    }

    /**
     * The travel the client's keys give that ends within LocalPlayer#sendPosition's movement threshold of xLast, the
     * one ending nearest it; null when the keys decide no travel or none ends there. A travel fitted to xLast can take
     * any input direction and ends on xLast itself, which the client was up to the threshold away from.
     */
    static @Nullable Vec3 keyedTravelWithinMovementThreshold(
            PredictionResult travelled, @Nullable List<Vec3> inputs, Vec3 position, Vec3 sent, double threshold) {
        if (inputs == null) return null;
        double nearestSqr = threshold * threshold;
        Vec3 nearest = null;
        List<PredictionResult> realities = travelled.getRealities();
        for (int i = -1, size = realities.size(); i < size; i++) {
            PredictionResult reality = i < 0 ? travelled : realities.get(i);
            Vec3 velocity = reality.getInitialStartingVel();
            if (velocity == null || reality.getFlagSeverity() != 0.0) continue;
            double y = reality.getLegacyLikePredictionVector().y;
            for (Vec3 input : inputs) {
                Vec3 travel = new Vec3(velocity.x + input.x, y, velocity.z + input.z);
                double distanceSqr = sent.distanceToSqr(position.add(travel));
                if (distanceSqr > nearestSqr) continue;
                nearestSqr = distanceSqr;
                nearest = travel;
            }
        }
        return nearest;
    }

    /**
     * What Entity#collide leaves of {@code movement} where that still ends within LocalPlayer#sendPosition's movement
     * threshold of xLast, else null. The client can stand up to the threshold away from xLast, so a wall between the two
     * keeps it on the near side.
     */
    private @Nullable Vec3 stoppedWithinMovementThreshold(
            PredictionResult travelled, Vec3 position, Vec3 movement, Vec3 sent) {
        SimulationContext context = travelled.getSimulationContext();
        if (context == null || context.getVehicle() != null || this.player.isBedrockMovement()) return null;
        Vec3 stopped = Collisions.collide(
                this.player, context.getFromActualPose(), movement.x, movement.y, movement.z, false);
        double threshold = this.player.getMovementThreshold();
        return stopped.equals(movement) || sent.distanceToSqr(position.add(stopped)) > threshold * threshold
                ? null
                : stopped;
    }

    /**
     * Entity#move scales the last rise of a jump before LocalPlayer#sendPosition compares it to yLast.
     * The probe can fit zero, but the client still travelled the scaled distance before clearing its velocity.
     */
    private @Nullable Vec3 withheldStuckRise(PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        if (context == null || !context.consumesStuckSpeed() || context.getVehicle() != null) return null;
        PredVector start = result.getInitialStartingVel();
        if (start.isTickSkip()
                || this.player.checkManager.getKnockbackHandler().hasPacketVelocity()
                || this.player.checkManager.getExplosionHandler().hasPacketVelocity()
                || start.x != 0.0D
                || start.z != 0.0D
                || context.getKeys().forwardImpulse() != 0
                || context.getKeys().strafeImpulse() != 0) return null;
        double rise = start.y * context.getLastStuckSpeed().y;
        return rise > 0.0D && rise <= this.player.getMovementThreshold() ? new Vec3(0.0D, rise, 0.0D) : null;
    }

    /** A probe between client ticks: the eye the last tick left stands. */
    public PredictionResult tryToAchievePointThree(Vec3 withPos, float xRot, float yRot) {
        boolean tickEyeInWater = this.lastWorldEyeInWater;
        try {
            return this.callPrediction(
                    Vec3.ZERO, withPos, withPos, true, xRot, yRot, null, MovementProfiles.forPlayer(this.player));
        } finally {
            this.lastWorldEyeInWater = tickEyeInWater;
        }
    }

    /**
     * @param unreported whether the tick sent nothing because another entity may be the camera: LocalPlayer#sendPosition
     *     then sends no move however far the tick travelled
     */
    private PredictionResult advanceNoPositionClientTick(
            Vec3 position, float xRot, float yRot, boolean unreported) {
        // LocalPlayer#sendPosition sends StatusOnly when onGround differs from the one it last sent, so a silent tick
        // ends on that one, which Minecraft#handleKeybinds of the next tick reads.
        if (!unreported) {
            this.player.packetStateData.packetPlayerOnGround = this.player.packetStateData.lastSendPositionOnGround;
        }
        boolean flyingThroughTravel = this.keepsFlyingThroughTravel(this.player.onGround);
        // LocalPlayer#sendPosition withholds a move within 2.0E-4 of xLast; no travel reaches one past the guard.
        Vec3 sent = this.player.packetStateData.lastSentTickPosition;
        Vec3 end = unreported
                        || sent == null
                        || sent.equals(position)
                        || sent.distanceToSqr(position) > TRAVEL_FLAG_DISTANCE_SQR
                ? position
                : sent;
        Vec3 movement = end == position ? Vec3.ZERO : end.subtract(position);
        MovementProfile movementProfile = MovementProfiles.forPlayer(this.player);
        if (this.unsentLook.holdsStated()
                && (this.unsentLook.taken()
                        || !unreported
                                && this.movesWithUnsentLook(
                                        movement, position, end, true, xRot, yRot, movementProfile))) {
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
        this.groundHold.apply(result);
        this.handlePossibleRealities(result);
        this.player.compensatedEntities.vehicles.consumeVehicleSwitchPredictionOffset(result);
        // Standing still does not explain this tick, and nothing the client sent says that it stood still.
        if (unreported && !result.getFlags().isEmpty()) result.exempt();
        if (result.getFlags().isEmpty()
                && (!result.isExempt() || !unreported && this.landedFromFlight(result))
                && !result.isGroundHeld()) {
            PredictionResult committed = result;
            if (!unreported && position.equals(sent) && !result.isExempt()) {
                Vec3 rise = this.withheldStuckRise(result);
                if (rise != null) {
                    Vec3 apex = position.add(rise);
                    PredictionResult travelled =
                            this.callPrediction(rise, position, apex, false, xRot, yRot, null, movementProfile);
                    if (travelled.getFlags().isEmpty()
                            && !travelled.isExempt()
                            && travelled.getOffset() < SILENT_TRAVEL_OFFSET) {
                        this.handlePossibleRealities(travelled);
                        committed = travelled;
                        movement = rise;
                        end = apex;
                        this.commitPlayerPosition(end);
                    }
                }
            } else if (end != position) {
                // The withheld position lies anywhere within the threshold; the client is where it travelled.
                PredictionResult travelled =
                        this.callPrediction(movement, position, end, false, xRot, yRot, null, movementProfile);
                boolean travels = travelled.getFlags().isEmpty() && !travelled.isExempt();
                Vec3 keyed = travels
                        ? keyedTravelWithinMovementThreshold(
                                travelled,
                                AquaticUpdateSwim.pullsBeforeCollision(this.player, travelled.getSimulationContext())
                                        ? ReportedKeyInput.swimmingTravelInputs(this.player, travelled)
                                        : ReportedKeyInput.travelInputs(this.player, travelled, this.lastPrediction),
                                position,
                                sent,
                                this.player.getMovementThreshold())
                        : null;
                PredictionResult byKeys = keyed == null
                        ? null
                        : this.callPrediction(
                                keyed, position, position.add(keyed), false, xRot, yRot, null, movementProfile);
                PredictionResult withheld = travels
                        ? travelWithinMovementThreshold(travelled, position, sent, this.player.getMovementThreshold())
                        : null;
                if (byKeys != null && byKeys.getFlags().isEmpty() && !byKeys.isExempt()) {
                    this.handlePossibleRealities(byKeys);
                    committed = byKeys;
                    movement = keyed;
                    end = position.add(keyed);
                } else if (withheld != null) {
                    withheld.setClientOnlyWorld(travelled.isClientOnlyWorld());
                    withheld.setClientLevelEnd(travelled.isClientLevelEnd());
                    withheld.setClientRestWorld(travelled.isClientRestWorld());
                    withheld.setServerStateWorld(travelled.isServerStateWorld());
                    this.handlePossibleRealities(withheld);
                    committed = withheld;
                    movement = withheld.getLegacyLikePredictionVector();
                    end = position.add(movement);
                }
                Vec3 stopped = this.stoppedWithinMovementThreshold(travelled, position, movement, sent);
                if (stopped != null) {
                    movement = stopped;
                    end = position.add(stopped);
                }
                this.commitPlayerPosition(end);
            }
            this.callPredictionEndListeners(committed, null, end == position ? null : end);
            this.commitPredictionState(committed, end, movement, xRot, yRot, movementProfile);
        } else if (!result.isExempt()
                || end != position && !this.player.getSetbackTeleportUtil().shouldBlockMovement()) {
            // LocalPlayer#sendPosition withholds a position only within 2.0E-4 of xLast and before the 20th tick, so
            // this tick ended there; no candidate leaves the client there. Judge it like a sent move.
            if (end != position) this.commitPlayerPosition(end);
            if (!result.isExempt()) {
                this.prepareFlaggedPrediction(result, movementProfile.shouldCreateVerboseLog(this.player, result));
            }
            this.callPredictionEndListeners(result, null);
            this.commitPredictionState(result, end, movement, xRot, yRot, movementProfile);
        } else if (result.isExempt()) {
            // LocalPlayer#aiStep crouches the next tick from this tick's shift, whether or not it sends a position.
            this.lastSneaking = this.player.isSneaking;
            this.player.checkManager.getListener(JavaAutoJump.class).onExemptNoPositionTick(result);
            // An exempt tick completes no prediction, yet the client's tick still passes.
            this.player.lastInstanceManager.tick();
            // Player#tick ends with updatePlayerPose in every tick, here where the client last reported itself.
            if (!this.player.inVehicle()) this.player.refreshPlayerPose();
            if (!this.player.cameraEntity.isSelf()) this.consumeStuckSpeedUnpredicted();
            else this.settleStuckSpeedOfUnjudgedTick(result, flyingThroughTravel);
            if (this.player.isFlying) this.lastFlying.reset();
        }
        if (flyingThroughTravel) {
            this.stopFlyingAfterTravel();
        }

        return result;
    }

    /**
     * LocalPlayer#travel of a tick in the air that sent no movement and whose end the timer rejected. A client at rest
     * starts to fall in it and moves only in the next tick. A travel that does not end where it started is not one the
     * client kept to itself, and changes nothing.
     */
    public void travelRejectedSilentTick() {
        if (this.player.isBedrockMovement()
                || this.player.packetStateData.lastSendPositionOnGround
                || this.player.packetStateData.receivedMovementThisClientTick
                || this.player.packetStateData.hasPassengerRotationThisClientTick()
                || !this.player.localPlayerTicks()
                || this.player.localPlayerRemovedThisTick()
                || !this.player.cameraEntity.isSelf()
                || this.player.compensatedEntities.getSelf().inVehicle()
                || this.player.compensatedEntities.vehicles.hasClientPlayerPassengerState()
                || this.player.getSetbackTeleportUtil().isPendingSetback()) return;
        Vec3 position = new Vec3(this.player.x, this.player.y, this.player.z);
        // LocalPlayer#sendPosition sends a position that is not the one it last sent.
        Vec3 sent = this.player.packetStateData.lastSentTickPosition;
        if (sent != null && sent.distanceTo(position) > this.player.getMovementThreshold()) return;
        // A client with a vertical speed moves by it, or lands and sends its onGround.
        boolean startsAtRest = false;
        for (Vec3 speed : this.validPlayerStartingVels)
            startsAtRest |= Math.abs(speed.y) <= this.player.getMovementThreshold();
        if (!startsAtRest) return;
        MovementProfile profile = MovementProfiles.forPlayer(this.player);
        boolean groundBefore = this.player.onGround;
        boolean tickEyeInWater = this.lastWorldEyeInWater;
        this.player.onGround = false;
        boolean stopsFlying = this.player.packetStateData.flyingStopAfterTravel;
        this.keepsFlyingThroughTravel(false);
        this.judgesProbe = true;
        try {
            PredictionResult travel = this.callPrediction(
                    Vec3.ZERO, position, position, true, this.player.xRot, this.player.yRot, null, profile);
            // A view of the world other than the packets' lasts only through the prediction.
            if (!travel.getFlags().isEmpty()
                    || travel.getOffset() >= SILENT_TRAVEL_OFFSET
                    || travel.isInFlightWorld()
                    || travel.isClientOnlyWorld()
                    || travel.isClientLevelEnd()
                    || travel.isClientRestWorld()
                    || travel.isServerStateWorld()) return;
            this.applyProfileCommit(MovementEngines.requireForProfile(profile)
                    .commitNextTick(this.player, travel, this.lastPrediction, Vec3.ZERO, this.profileCarry));
            this.lastPrediction = travel;
            this.lastOnGround = DesyncStatus.FALSE;
        } finally {
            this.lastWorldEyeInWater = tickEyeInWater;
            this.judgesProbe = false;
            this.player.onGround = groundBefore;
            // Player#updatePlayerPose ends every tick, whether or not its travel is the client's.
            if (stopsFlying) this.player.refreshPlayerPose();
        }
    }

    // LocalPlayer#aiStep stops flight after a grounded travel; any other stop is the double-jump toggle before it.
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

    private boolean isAcceptedNoPositionTick(PredictionResult result) {
        return result.getFlags().isEmpty() && !result.isGroundHeld() || result.isExempt();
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
                this.lastTickSkip,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        if (this.isExempt(movementProfile, result.getSimulationContext())) {
            result.exempt();
            return result;
        }
        if (result.getFlags().isEmpty()
                || this.player.isBedrockMovement()
                || !this.statesLeftOut && !result.isStartsLeftOut()) return result;
        PredictionResult closer = result;
        for (int attempt = 0; attempt < MISSING_STATE_ATTEMPTS && closer != null; attempt++) {
            closer = this.predictMissingState(closer, target, from, to, testing, xRot, yRot, movementProfile);
            if (closer != null && closer.getFlags().isEmpty()) return closer;
        }
        return result;
    }

    /** The prediction from the left out states that the flagged {@code result} points at, null when there are none. */
    private @Nullable PredictionResult predictMissingState(
            PredictionResult result,
            Vec3 target,
            Vec3 from,
            Vec3 to,
            boolean testing,
            float xRot,
            float yRot,
            MovementProfile movementProfile) {
        List<JavaPredictionCarry.State> states =
                JavaMovementEngine.missingStates(result, this.validPlayerStartingVels);
        if (states.isEmpty()) return null;
        Set<Vec3> starts = new HashSet<>();
        for (JavaPredictionCarry.State state : states) starts.add(state.velocity());
        PredictionCarry kept = this.profileCarry;
        if (kept instanceof JavaPredictionCarry carry && !carry.states().isEmpty()) {
            this.profileCarry = new JavaPredictionCarry(carry.actor(), carry.fallDistance(), states);
        }
        try {
            return this.getPredictionResult(
                    this.player,
                    starts,
                    this.lastPrediction,
                    target,
                    from,
                    to,
                    this.lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    null,
                    movementProfile);
        } finally {
            this.profileCarry = kept;
        }
    }

    private void logLeftOutStates() {
        long now = System.nanoTime();
        long last = LAST_LEFT_OUT_LOG.get();
        if ((last == 0L || now - last > LEFT_OUT_LOG_INTERVAL_NANOS) && LAST_LEFT_OUT_LOG.compareAndSet(last, now)) {
            LogUtil.info(this.player.getName() + " reached the movement states kept per tick");
        }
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

    /** Whether a still tick explains {@code result}, which is exempt only because the player flew a moment ago. */
    private boolean landedFromFlight(PredictionResult result) {
        return !this.player.isBedrockMovement()
                && result.getOffset() < SILENT_TRAVEL_OFFSET
                && !this.player.isFlying
                && this.lastFlying.hasOccurredSince(2)
                && !this.player.isInBed
                && this.player.gamemode != GameMode.SPECTATOR
                && !this.isClientSpectator()
                && this.player.cameraEntity.isSelf()
                && result.getSimulationContext().getVehicle() == null
                && !this.player.getSetbackTeleportUtil().shouldBlockMovement();
    }

    private boolean isMovementModeExempt(MovementProfile movementProfile, SimulationContext context) {
        boolean flyingExempt = movementProfile.usesFlyingExemption(this.player)
                && (this.player.isFlying
                        || this.lastFlying.hasOccurredSince(2)
                        || movementProfile.startsFlyingExemptionThisFrame(this.player, context));
        return !this.player.isBedrockMovement() && this.player.isInBed
                || flyingExempt
                || this.player.gamemode == GameMode.SPECTATOR;
    }

    public void handleRespawn() {
        this.keptVelocityTurn = null;
        this.groundHold.reset();
        this.player.compensatedWorld.pistons.newLocalPlayer();
        this.lastOnGround = DesyncStatus.FALSE;
        this.lastFlying.setRaw(20);
        this.lastSneaking = false;
        this.lastInputItemUse = ClientItemUseState.Snapshot.NONE;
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
            this.lastWorldEyeInWater = false;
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
            LastInstance lastTickSkip,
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
                lastTickSkip,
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        // A time-based border lerp makes every collision read the clock, so a memoised one could go stale.
        boolean memoise = !player.isBedrockMovement()
                && player.checkManager.getWorldBorder().hasClockIndependentDiameter();
        boolean openedResultPool = false;
        int openedGen = -1;
        if (!testing && !player.isBedrockMovement() && !collisionProbe.hasOpenResultPool()) {
            int keptGen = lastPrediction == null ? -1 : lastPrediction.getCollidePoolGen();
            int ownGen = this.lastPrediction == null ? -1 : this.lastPrediction.getCollidePoolGen();
            for (int i = 0; i < CollisionModifier.RESULT_POOL_GENERATIONS; i++) {
                int candidate = (this.nextResultPoolGen + i) % CollisionModifier.RESULT_POOL_GENERATIONS;
                if (candidate != keptGen && candidate != ownGen) {
                    openedGen = candidate;
                    this.nextResultPoolGen = (candidate + 1) % CollisionModifier.RESULT_POOL_GENERATIONS;
                    collisionProbe.openResultPool(openedGen);
                    openedResultPool = true;
                    break;
                }
            }
        }
        stepCollisionMemo.open(memoise);
        collisionProbe.openGatherMemo(memoise);
        scratch.openKeptHandlers();
        try {
            PredictionResult result = predictClientOnlyBlocks(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    memoise);
            if (openedResultPool && result != null) {
                result.setCollidePoolGen(openedGen);
                List<PredictionResult> realities = result.getRealities();
                if (realities != null) {
                    for (int i = 0, size = realities.size(); i < size; i++) {
                        realities.get(i).setCollidePoolGen(openedGen);
                    }
                }
            }
            return result;
        } finally {
            stepCollisionMemo.close();
            collisionProbe.closeGatherMemo();
            scratch.closeKeptHandlers();
            if (openedResultPool) collisionProbe.closeResultPool();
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean memoise) {
        PredictionResult selected = predictKeptFloor(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                lastTickSkip,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile,
                memoise);
        CompensatedWorld world = player.compensatedWorld;
        if (testing && !this.judgesProbe
                || player.isBedrockMovement()
                || selected.isExempt()
                || this.isExempt(movementProfile, selected.getSimulationContext())) return selected;
        // The client's cached ray shape is fixed. Only a reported move which distinguishes the two
        // complete predictions can settle it. A tie keeps the prediction open through its acknowledgement.
        if (!testing && predictingReportedMove && world.canCompareStackedPickup(start)
                && (selected.getFlags().isEmpty() || selected.hasFlag(VerticalOffset.class))) {
            boolean preferred = preferInFlight;
            boolean keepLower = false;
            boolean keepUpper = false;
            stepCollisionMemo.open(memoise);
            collisionProbe.openGatherMemo(memoise);
            world.showLowerPickup(true);
            try {
                PredictionResult other = predictKeptFloor(
                        player, startingVel, lastPrediction, target, start, end, lastTickSkip, testing,
                        xRot, yRot, authoredMovementFrame, movementProfile, memoise);
                if (!other.isExempt() && !isExempt(movementProfile, other.getSimulationContext())) {
                    keepLower = selected.hasFlag(VerticalOffset.class)
                            && other.getFlags().isEmpty() && other.getOffset() < 1.0E-5;
                    keepUpper = other.hasFlag(VerticalOffset.class)
                            && selected.getFlags().isEmpty() && selected.getOffset() < 1.0E-5;
                    if (keepLower) return other;
                }
            } finally {
                if (!keepLower) {
                    world.showLowerPickup(false);
                    preferInFlight = preferred;
                }
                if (keepLower || keepUpper) world.resolveStackedPickup(keepLower);
                stepCollisionMemo.open(memoise);
                collisionProbe.openGatherMemo(memoise);
            }
        }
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
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    memoise);
        }
        if (!player.getSetbackTeleportUtil().resyncsClient()) return selected;
        boolean pending = world.hasPendingBlockPredictions()
                && player.getGhostBlockMitigator().meetsPendingPlacement(start, end);
        boolean preferred = this.preferInFlight;
        long[] placed = world.placedBlocksMeeting(start, end);
        int rests = Math.min(placed.length, MAX_PLACED_VIEWS);
        for (int view = 0; view < rests + 3; view++) {
            boolean rest = view < rests;
            boolean broken = view == rests + 2;
            boolean clientOnly = view == rests || broken;
            if (broken) {
                if (!world.unsentSlotStart().holdBroken(start, end)) continue;
            } else if (!rest && (clientOnly ? !world.holdsClientOnly() : !pending)) continue;
            // Both memos hold colliders gathered in the other world.
            stepCollisionMemo.open(memoise);
            collisionProbe.openGatherMemo(memoise);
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
                        lastTickSkip,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile,
                        memoise);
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
                stepCollisionMemo.open(memoise);
                collisionProbe.openGatherMemo(memoise);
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean memoise) {
        CompensatedWorld world = player.compensatedWorld;
        boolean preferred = this.preferInFlight;
        // Both memos hold colliders gathered in the other world.
        stepCollisionMemo.open(memoise);
        collisionProbe.openGatherMemo(memoise);
        world.setClientOnlyView(true);
        try {
            PredictionResult client = predictInFlightColumns(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    memoise);
            if (client.getFlags().isEmpty() && !client.isExempt()) {
                client.setClientLevelEnd(true);
                return client;
            }
            this.preferInFlight = preferred;
            return selected;
        } finally {
            world.setClientOnlyView(false);
            stepCollisionMemo.open(memoise);
            collisionProbe.openGatherMemo(memoise);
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean memoise) {
        PredictionResult selected = predictInFlightColumns(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                lastTickSkip,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile,
                memoise);
        if (selected.getFlags().isEmpty() || !this.groundHold.standsOnKeptFloor(selected)) return selected;
        CompensatedWorld world = player.compensatedWorld;
        // Both memos hold colliders gathered in the other world.
        stepCollisionMemo.open(memoise);
        collisionProbe.openGatherMemo(memoise);
        world.setInFlightView(true);
        world.showKeptFloor(end.y);
        try {
            PredictionResult kept = predictBorderWalls(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    memoise);
            if (!kept.getFlags().isEmpty() || kept.isExempt()) return selected;
            kept.setInFlightWorld(true);
            kept.setKeptFloorWorld(true);
            return kept;
        } finally {
            world.hideKeptFloor();
            world.setInFlightView(false);
            stepCollisionMemo.open(memoise);
            collisionProbe.openGatherMemo(memoise);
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean memoise) {
        if (player.isBedrockMovement() || !this.groundHold.inFlightWorld()) {
            this.preferInFlight = false;
            return predictBorderWalls(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    memoise);
        }
        CompensatedWorld world = player.compensatedWorld;
        boolean preferred = this.preferInFlight;
        boolean chosen = preferred;
        PredictionResult selected = null;
        world.watchInFlight();
        world.setInFlightView(preferred);
        try {
            selected = predictBorderWalls(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    memoise);
            selected.setInFlightWorld(preferred);
            if (!world.readInFlight() || selected.getFlags().isEmpty() || selected.isExempt()) {
                if (testing || !preferred || !world.readInFlight() || !acceptedInFlight(selected)) return selected;
                long held = oldestInFlightReadUnder(player, start, end);
                var border = player.checkManager.getWorldBorder();
                boolean gather = border.getUncertainGather();
                // Both memos hold colliders gathered in the other world.
                stepCollisionMemo.open(memoise);
                collisionProbe.openGatherMemo(memoise);
                world.setInFlightView(false);
                try {
                    PredictionResult engine = predictBorderWalls(
                            player,
                            startingVel,
                            lastPrediction,
                            target,
                            start,
                            end,
                            lastTickSkip,
                            false,
                            xRot,
                            yRot,
                            authoredMovementFrame,
                            movementProfile,
                            memoise);
                    if (!acceptedInFlight(engine) && !this.groundHold.keepsEarlierGround(engine)) {
                        world.handledInFlightThrough(held);
                    }
                } finally {
                    border.setUncertainGather(gather);
                }
                return selected;
            }
            // Both memos hold colliders gathered in the other world.
            stepCollisionMemo.open(memoise);
            collisionProbe.openGatherMemo(memoise);
            world.setInFlightView(!preferred);
            world.watchInFlight();
            PredictionResult other = predictBorderWalls(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    memoise);
            other.setInFlightWorld(!preferred);
            PredictionResult engine = preferred ? other : selected;
            if (this.groundHold.keepsEarlierGround(engine)) {
                selected = engine;
                chosen = false;
            } else if (JavaMovementEngine.INSTANCE.isBetterCandidate(other, selected)) {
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
            stepCollisionMemo.open(memoise);
            collisionProbe.openGatherMemo(memoise);
            if (!testing && selected != null) this.preferInFlight = selected.getFlags().isEmpty() ? chosen : preferred;
        }
    }

    private static boolean acceptedInFlight(PredictionResult result) {
        return result.getFlags().isEmpty() || result.isExempt();
    }

    /**
     * {@link CompensatedWorld#oldestInFlightRead} over the columns of the blocks the player's box touches from
     * {@code start} to {@code end}.
     */
    private static long oldestInFlightReadUnder(CultPlayer player, Vec3 start, Vec3 end) {
        CollisionBoxPool pool = CollisionBoxPool.current();
        int boxMark = pool.markBoxes();
        try {
            SimpleCollisionBox from =
                    GetBoundingBox.getCollisionBoxForPlayer(pool.box(), player, start.x, start.y, start.z);
            SimpleCollisionBox to = GetBoundingBox.getCollisionBoxForPlayer(pool.box(), player, end.x, end.y, end.z);
            return player.compensatedWorld.oldestInFlightRead(
                    (int) Math.floor(Math.min(from.minX, to.minX) - 1.0E-7) >> 4,
                    (int) Math.floor(Math.max(from.maxX, to.maxX) + 1.0E-7) >> 4,
                    (int) Math.floor(Math.min(from.minZ, to.minZ) - 1.0E-7) >> 4,
                    (int) Math.floor(Math.max(from.maxZ, to.maxZ) + 1.0E-7) >> 4);
        } finally {
            pool.releaseBoxes(boxMark);
        }
    }

    /**
     * {@link #predictBorderGathers}, and when it fails the same against the border the client can hold whose wall the
     * player's box touches at {@code end}.
     */
    private PredictionResult predictBorderWalls(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean memoise) {
        PredictionResult selected = predictBorderGathers(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                lastTickSkip,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile,
                memoise);
        if (selected.getFlags().isEmpty() || selected.isExempt()) return selected;
        var border = player.checkManager.getWorldBorder();
        if (!border.viewWallAt(
                GetBoundingBox.getCollisionBoxForPlayer(player, start.x, start.y, start.z),
                GetBoundingBox.getCollisionBoxForPlayer(player, end.x, end.y, end.z))) return selected;
        // Both memos hold colliders gathered with the engine's border.
        stepCollisionMemo.open(memoise);
        collisionProbe.openGatherMemo(memoise);
        try {
            PredictionResult other = predict(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile);
            return JavaMovementEngine.INSTANCE.isBetterCandidate(other, selected) ? other : selected;
        } finally {
            border.viewEngineBorder();
            stepCollisionMemo.open(memoise);
            collisionProbe.openGatherMemo(memoise);
        }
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean memoise) {
        var border = player.checkManager.getWorldBorder();
        boolean preferred = border.getUncertainGather();
        border.watchUncertainGather();
        PredictionResult selected = predict(
                player,
                startingVel,
                lastPrediction,
                target,
                start,
                end,
                lastTickSkip,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        if (!border.readUncertainGather() || selected.getFlags().isEmpty() || selected.isExempt()) return selected;
        boolean chosen = preferred;
        // Both memos hold colliders gathered with the other border gather.
        stepCollisionMemo.open(memoise);
        collisionProbe.openGatherMemo(memoise);
        border.setUncertainGather(!preferred);
        try {
            PredictionResult other = predict(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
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
        return selected;
    }

    private PredictionResult predict(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        List<PredictionResult> alternativeRealities = new ArrayList<>(2);
        List<PredictionResult> invalidOrValidRealities = new ArrayList<>(2);
        if (this.predicting) {
            return this.predict(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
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
            return this.predict(
                    player,
                    startingVel,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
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

    private PredictionResult predict(
            CultPlayer player,
            Set<Vec3> startingVel,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            List<PredictionResult> alternativeRealities,
            List<PredictionResult> invalidOrValidRealities,
            List<ValidMovements> valid) {
        MovementEngine engine = MovementEngines.requireForProfile(movementProfile);

        List<SimulationContext> contexts = this.createReleaseSimulationContexts(
                player,
                lastPrediction,
                target,
                start,
                end,
                lastTickSkip,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile);
        boolean leftOut = false;
        for (int contextIndex = 0, contextCount = contexts.size(); contextIndex < contextCount; contextIndex++) {
            if (valid.size() >= MAX_STARTS) {
                leftOut = true;
                break;
            }
            SimulationContext curSimulationContext = contexts.get(contextIndex);
            List<PredVector> contextPacketStart = engine.applyModifiers(
                    MOVEMENT_MODIFIERS,
                    player,
                    startingVel,
                    curSimulationContext,
                    lastPrediction,
                    this.couldPotentiallyTickSkip);
            if (contextPacketStart.size() >= MovementModifiers.MAX_COMBINED) {
                leftOut = true;
                contextPacketStart = contextPacketStart.subList(0, MovementModifiers.MAX_COMBINED);
            }
            List<PredVector> validInitialVelocities = withSprintOutcomes(
                    player,
                    curSimulationContext,
                    engine.startingVelocities(
                            new VelocityTransformer(curSimulationContext),
                            player,
                            contextPacketStart,
                            curSimulationContext));
            Vec3 sortTarget = curSimulationContext.getTarget();
            boolean java = !player.isBedrockMovement();
            TransactionVel receivedVelocity =
                    java ? unread(player.checkManager.getKnockbackHandler().secondBread) : null;
            if (curSimulationContext.getVehicle() == null) curSimulationContext.setConfirmedSelfMotion(receivedVelocity);
            TransactionVel receivedExplosion =
                    java ? unread(player.checkManager.getExplosionHandler().secondBread) : null;
            // Empty or single-candidate lists need no ordering and may be immutable.
            if (validInitialVelocities.size() > 1)
                validInitialVelocities.sort((first, second) ->
                        compareStartingVelocities(first, second, sortTarget, receivedVelocity, receivedExplosion));

            if (contextIndex == 0 && (long) contextCount * validInitialVelocities.size() > MAX_STARTS) {
                List<SimulationContext> ordered = new ArrayList<>(contextCount);
                ordered.add(curSimulationContext);
                ordered.addAll(JavaMovementEngine.outermostFirst(
                        contexts.subList(1, contextCount), JavaMovementEngine::carriedVelocity));
                contexts = ordered;
            }
            if (validInitialVelocities.size() > MAX_STARTS - valid.size()) {
                validInitialVelocities = JavaMovementEngine.outermostFirst(validInitialVelocities, v -> v);
            }

            for (int i = 0, size = validInitialVelocities.size(); i < size; i++) {
                if (valid.size() >= MAX_STARTS) {
                    leftOut = true;
                    break;
                }
                PredVector initialStartingVel = validInitialVelocities.get(i);
                PredictionResult thisResult = new PredictionResult(
                        player,
                        initialStartingVel,
                        curSimulationContext,
                        curSimulationContext.getTarget(),
                        null,
                        alternativeRealities,
                        invalidOrValidRealities);
                ValidMovements validMovement = engine.createValidMovements(
                                thisResult.getInitialStartingVel(), player, thisResult, false)
                        .computeExtents(lastPrediction);
                valid.add(validMovement);
            }
        }

        PredictionResult bestResult = null;

        for (int i = 0, size = valid.size(); i < size; i++) {
            ValidMovements validMovements = valid.get(i);
            boolean allowStep = false;

            do {
                PredictionResult thisResult = validMovements.getResult();
                SimpleCollisionBox attemptedExtents = validMovements.getCollisionIgnoredMaxStartingVelExtents();
                boolean useSelectedMovement = engine == JavaMovementEngine.INSTANCE
                        && !validMovements.isCanStep()
                        && !thisResult.getSimulationContext().isTestingPointThree();
                // Entity#collide resolves a step's X/Z on the grounded box raised to the step height.
                boolean probeAtStepHeight = engine == JavaMovementEngine.INSTANCE && validMovements.isCanStep();
                Vec3 collisionTarget = useSelectedMovement
                        ? validMovements.computeCollisionIgnoredMovement(lastPrediction)
                        : probeAtStepHeight
                                ? stepHeightCollisionTarget(
                                        player,
                                        thisResult,
                                        attemptedExtents,
                                        stepHorizontal(validMovements, lastPrediction))
                                : thisResult.getSimulationContext().getTarget();
                CollideAxisData collisionData = probeCollisions(
                        player,
                        engine,
                        thisResult,
                        attemptedExtents,
                        collisionTarget,
                        validMovements.isCanStep() && !probeAtStepHeight);

                thisResult.setCollideAxisData(collisionData);
                if (useSelectedMovement) {
                    validMovements.applyCollisionsToSelectedMovement(lastPrediction);
                    reselectPastClippedAxes(player, engine, validMovements, attemptedExtents, lastPrediction);
                    probeOtherAxisOrder(
                            player, engine, validMovements, attemptedExtents, collisionTarget, lastPrediction, false);
                } else {
                    validMovements.computeClosest(lastPrediction);
                    if (probeAtStepHeight) {
                        probeOtherAxisOrder(
                                player,
                                engine,
                                validMovements,
                                attemptedExtents,
                                collisionTarget,
                                lastPrediction,
                                true);
                    }
                }
                engine.evaluateCandidate(player, thisResult);
                this.flagger.handleResult(thisResult, lastPrediction);
                // A multiplier the first move after a dismount can take is chosen only when it explains the move.
                boolean selectable = !this.rideTicksSinceLastPrediction
                        || thisResult.getFlagSeverity() == 0.0
                        || thisResult.getSimulationContext().getRequiredCurrentMoveStuckSpeed() == null;
                bestResult = selectable && engine.isBetterCandidate(thisResult, bestResult) ? thisResult : bestResult;
                if (thisResult.getFlagSeverity() == 0.0) {
                    alternativeRealities.add(thisResult);
                }

                invalidOrValidRealities.add(thisResult);
                if (allowStep) {
                    break;
                }

                CollideAxisData probedCollisions = thisResult.getCollideAxisData();
                allowStep = thisResult.getInitialStartingVel().maxUpStep(player) > 0.0
                        && (thisResult.getSimulationContext().getLastOnGround().determineOptimistically()
                                || probedCollisions.getYNeg() != null
                                        && probedCollisions.getYNeg().isLikelyCollide()
                                        && probedCollisions.getYNeg().getResult() + 0.001
                                                > thisResult
                                                        .getValidMovements()
                                                        .getCollisionIgnoredMaxStartingVelExtents()
                                                        .minY);
                if (allowStep) {
                    // Entity#collide tests horizontal obstruction on the move before
                    // stepping. A landing-to-step packet can end above that obstacle.
                    // Preserve the lower probe for step discovery only; its contacts
                    // must not replace the ordinary move's collision/velocity state.
                    CollideAxisData stepEligibility = probedCollisions;
                    if (engine == JavaMovementEngine.INSTANCE && !stepEligibility.couldCollideHorizontally()) {
                        // Only couldCollideHorizontally reads this probe, so it may land in the probe's scratch.
                        collisionProbe.reuseNextResult(true);
                        try {
                            stepEligibility = probeCollisions(
                                    player,
                                    engine,
                                    thisResult,
                                    attemptedExtents,
                                    thisResult.getSimulationContext().getTarget(),
                                    true);
                        } finally {
                            collisionProbe.reuseNextResult(false);
                        }
                    }
                    allowStep = stepEligibility.couldCollideHorizontally()
                            || engine == JavaMovementEngine.INSTANCE
                                    && attemptedExtents.maxY > attemptedExtents.minY
                                    && stepsAtHighestRise(player, thisResult, attemptedExtents);
                }
                if (allowStep) {
                    thisResult = new PredictionResult(
                            player,
                            thisResult.getInitialStartingVel(),
                            thisResult.getSimulationContext(),
                            thisResult.getSimulationContext().getTarget(),
                            null,
                            alternativeRealities,
                            invalidOrValidRealities);
                    validMovements = engine.createValidMovements(
                                    thisResult.getInitialStartingVel(), player, thisResult, false)
                            .computeExtents(lastPrediction);
                    validMovements.setCanStep(true);
                }
            } while (allowStep);
        }

        if (!alternativeRealities.contains(bestResult)) {
            alternativeRealities.add(bestResult);
        }

        assert bestResult != null;
        bestResult.setStartsLeftOut(leftOut);
        movementProfile.evaluatePredictionResult(player, bestResult);
        return bestResult;
    }

    private static int compareStartingVelocities(
            PredVector first, PredVector second, Vec3 target, TransactionVel velocity, TransactionVel explosion) {
        int order = Integer.compare(first.tickSkippingComparator(), second.tickSkippingComparator());
        if (order != 0) return order;
        order = Integer.compare(missing(first, velocity, explosion), missing(second, velocity, explosion));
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
     * The movement whose X and Z order a step probe's horizontal axes. Entity#collide orders a step by the move
     * before collision.
     */
    private static Vec3 stepHorizontal(ValidMovements validMovements, PredictionResult lastPrediction) {
        PredictionResult result = validMovements.getResult();
        return !CollisionModifier.isJavaVehicleMove(result.getSimulationContext())
                ? result.getSimulationContext().getTarget()
                : validMovements.computeCollisionIgnoredMovement(lastPrediction);
    }

    /**
     * {@code horizontal} with its Y replaced by {@link #stepHeightProbeY}; probing with it moves the box to the step
     * height before the horizontal axes.
     */
    private static Vec3 stepHeightCollisionTarget(
            CultPlayer player, PredictionResult result, SimpleCollisionBox attemptedExtents, Vec3 horizontal) {
        SimulationContext context = result.getSimulationContext();
        double probeY = stepHeightProbeY(
                context.getTarget().y,
                attemptedExtents.minY,
                context.getLastStuckSpeed().y,
                result.getInitialStartingVel().maxUpStep(player));
        return new Vec3(horizontal.x, probeY, horizontal.z);
    }

    /**
     * {@code targetY} and {@code attemptedMinY} are pre-stuck (the probe multiplies by {@code stuckY}); the step
     * height is post-stuck movement, bounded like StepTransform's step candidate by the unscaled max up step.
     * Returns the pre-stuck Y whose scaled value is that bounded step height.
     */
    static double stepHeightProbeY(double targetY, double attemptedMinY, double stuckY, double maxUpStep) {
        double stepY = CultMath.clamp(targetY * stuckY, Math.min(0.0D, attemptedMinY * stuckY), maxUpStep);
        return stepY / stuckY;
    }

    /**
     * Reselects the collision-ignored movement towards {@link ValidMovements#targetPastClippedAxes}, probes
     * collisions for it, and keeps whichever clipped movement ends nearer the target.
     */
    private void reselectPastClippedAxes(
            CultPlayer player,
            MovementEngine engine,
            ValidMovements validMovements,
            SimpleCollisionBox attemptedExtents,
            PredictionResult lastPrediction) {
        PredictionResult result = validMovements.getResult();
        Vec3 retarget = validMovements.targetPastClippedAxes();
        if (retarget == result.getTarget()) return;

        // Entity#collideWithShapes orders X and Z by magnitude, so the reselected movement needs its own probe.
        keepNearerReselection(validMovements, retarget, lastPrediction, reselected -> {
            result.setCollideAxisData(probeCollisions(player, engine, result, attemptedExtents, reselected, false));
            validMovements.applyCollisionsToSelectedMovement(lastPrediction);
        });
    }

    /**
     * Entity#collide moves X and Z in Direction#axisStepOrder of the move before collision. When a vehicle's
     * collision-ignored extents hold moves of both orders, selects a move of the order {@code selected} does not
     * take, probes collisions for it, and keeps whichever clipped movement ends nearer the target.
     */
    private void probeOtherAxisOrder(
            CultPlayer player,
            MovementEngine engine,
            ValidMovements validMovements,
            SimpleCollisionBox attemptedExtents,
            Vec3 selected,
            PredictionResult lastPrediction,
            boolean step) {
        PredictionResult result = validMovements.getResult();
        if (!CollisionModifier.isJavaVehicleMove(result.getSimulationContext())
                || !holdsBothAxisOrders(attemptedExtents)) {
            return;
        }
        Vec3 retarget = otherAxisOrderTarget(result.getTarget(), selected, attemptedExtents);
        if (retarget == null) return;

        keepNearerReselection(validMovements, retarget, lastPrediction, reselected -> {
            if (step) {
                Vec3 stepTarget = stepHeightCollisionTarget(player, result, attemptedExtents, reselected);
                result.setCollideAxisData(probeCollisions(player, engine, result, attemptedExtents, stepTarget, false));
                validMovements.computeClosest(lastPrediction);
            } else {
                result.setCollideAxisData(probeCollisions(player, engine, result, attemptedExtents, reselected, false));
                validMovements.applyCollisionsToSelectedMovement(lastPrediction);
            }
        });
    }

    /**
     * Selects the collision-ignored movement towards {@code retarget}, has {@code clip} probe and clip it, and keeps
     * whichever clipped movement ends nearer the target.
     */
    private static void keepNearerReselection(
            ValidMovements validMovements, Vec3 retarget, PredictionResult lastPrediction, Consumer<Vec3> clip) {
        MovementTrace firstTrace = validMovements.getClosestTrace();
        CollideAxisData firstCollisions = validMovements.getResult().getCollideAxisData();
        clip.accept(validMovements.computeCollisionIgnoredMovement(retarget, lastPrediction));
        validMovements.keepNearerToTarget(firstTrace, firstCollisions);
    }

    /** Whether {@code extents} holds a move with |x| < |z| and one without. */
    private static boolean holdsBothAxisOrders(SimpleCollisionBox extents) {
        if (extents == null) return false;
        return nearestToZero(extents.minX, extents.maxX) < farthestFromZero(extents.minZ, extents.maxZ)
                && farthestFromZero(extents.minX, extents.maxX) >= nearestToZero(extents.minZ, extents.maxZ);
    }

    private static double nearestToZero(double min, double max) {
        return min <= 0.0D && max >= 0.0D ? 0.0D : Math.min(Math.abs(min), Math.abs(max));
    }

    private static double farthestFromZero(double min, double max) {
        return Math.max(Math.abs(min), Math.abs(max));
    }

    /**
     * {@code target} with the axis {@code selected} moves second carried to the edge of {@code extents} in its
     * direction, where that axis moves first; null when that edge does not reverse the order.
     */
    private static Vec3 otherAxisOrderTarget(Vec3 target, Vec3 selected, SimpleCollisionBox extents) {
        boolean xFirst = Math.abs(selected.x) >= Math.abs(selected.z);
        if (xFirst) {
            double z = farEdge(target.z, selected.z, extents.minZ, extents.maxZ);
            return Math.abs(target.x) < Math.abs(z) ? new Vec3(target.x, target.y, z) : null;
        }
        double x = farEdge(target.x, selected.x, extents.minX, extents.maxX);
        return Math.abs(x) >= Math.abs(target.z) && x != 0.0D ? new Vec3(x, target.y, target.z) : null;
    }

    /**
     * Whether Entity#collide ends the candidate's own move, raised by the highest attempted Y, in a step: the raised
     * box can meet a collider the lower heights pass under. The horizontal move is the reported one held within the
     * candidate's attempted extents.
     */
    private boolean stepsAtHighestRise(CultPlayer player, PredictionResult result, SimpleCollisionBox extents) {
        SimulationContext context = result.getSimulationContext();
        Vec3 stuck = context.getLastStuckSpeed();
        Vec3 target = context.getTarget();
        double x = Math.max(extents.minX, Math.min(extents.maxX, target.x)) * stuck.x;
        double y = extents.maxY * stuck.y;
        double z = Math.max(extents.minZ, Math.min(extents.maxZ, target.z)) * stuck.z;
        Collisions.SteppedCollision collision = Collisions.collideWithStepComparison(
                player,
                context.getFromActualPose(highestRiseBox),
                x,
                y,
                z,
                Collisions.getAxisStepOrder(new Vec3(x, y, z)),
                List.of(),
                context.getLastOnGround().determineOptimistically());
        return Collisions.getHorizontalDistanceSqr(collision.movement())
                > Collisions.getHorizontalDistanceSqr(collision.withoutStep());
    }

    private static double farEdge(double target, double selected, double min, double max) {
        double side = target != 0.0D ? target : selected;
        return side > 0.0D ? max : side < 0.0D ? min : 0.0D;
    }

    private CollideAxisData probeCollisions(
            CultPlayer player,
            MovementEngine engine,
            PredictionResult result,
            SimpleCollisionBox attemptedExtents,
            Vec3 collisionTarget,
            boolean canStep) {
        SimulationContext context = result.getSimulationContext();
        return engine.probeCollisions(
                collisionProbe,
                player,
                context,
                attemptedExtents.minY,
                collisionTarget,
                context.getStart(),
                result.getInitialStartingVel(),
                attemptedExtents,
                canStep);
    }

    /**
     * The carried contexts, each split by TridentItem#releaseUsing's outcome on a release tick: the release spins
     * only when Entity#isInWaterOrRain holds, and a spin leaves onGround false for the tick's LivingEntity#aiStep.
     */
    private List<SimulationContext> createReleaseSimulationContexts(
            CultPlayer player,
            PredictionResult lastPrediction,
            Vec3 target,
            Vec3 start,
            Vec3 end,
            LastInstance lastTickSkip,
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
                lastTickSkip,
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
                    lastTickSkip,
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
        int level = player.packetStateData.riptideLevel;
        int alternative = player.packetStateData.riptideAlternativeLevel;
        List<SimulationContext> spins = new ArrayList<>(certain ? contexts : List.of());
        try {
            for (int spinLevel : certain ? new int[] {alternative} : new int[] {level, alternative}) {
                if (spinLevel == 0) continue;
                player.packetStateData.riptideLevel = spinLevel;
                spins.addAll(this.createSimulationContexts(
                        player,
                        lastPrediction,
                        target,
                        start,
                        end,
                        lastTickSkip,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile));
            }
            for (SimulationContext spin : spins) {
                spin.setWaterMovementEfficiency(
                        getWaterMovementEfficiency(player.compensatedEntities.getSelf(), DesyncStatus.FALSE));
                released.add(spin);
                if (!spin.consumesStuckSpeed()
                        || !spin.getWorldData().getCarriedOnGround().getStates().contains(true)) continue;
                player.packetStateData.riptideLevel = spin.getRiptideLevel();
                SimulationContext lift = this.createSimulationContext(
                        player,
                        lastPrediction,
                        target,
                        start,
                        end,
                        lastTickSkip,
                        testing,
                        xRot,
                        yRot,
                        authoredMovementFrame,
                        movementProfile,
                        false,
                        null,
                        null);
                lift.setProfileCarry(spin.getProfileCarry());
                lift.setRiptideLiftStuck(spin.getLastStuckSpeed());
                lift.setWaterMovementEfficiency(spin.getWaterMovementEfficiency());
                released.add(lift);
            }
        } finally {
            player.packetStateData.riptideReleaseCertain = certain;
            player.packetStateData.riptideLevel = level;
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        if (player.isBedrockMovement()
                || lastPrediction == null
                || !lastPrediction.getSimulationContext().getWorldData().isSpinAttackTarget()) return contexts;
        List<SimulationContext> split = new ArrayList<>(contexts.size() * 2);
        for (SimulationContext context : contexts) {
            if (!context.getWorldData().isSpinAttackTarget()) continue;
            context.setSpinRebound(SpinRebound.NONE);
            split.add(context);
        }
        if (split.isEmpty()) return contexts;
        int spinTicks = player.riptideSpinAttackTicks;
        player.riptideSpinAttackTicks = 0;
        try {
            List<SimulationContext> rebounds = this.createSimulationContexts(
                    player,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile) {
        if (!player.isBedrockMovement()
                && JavaMovementEngine.supportsExactEffects(player.getClientVersion())
                && this.profileCarry
                        instanceof ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry carry
                && !carry.states().isEmpty()
                && carry.actor()
                        == (currentPredictionVehicle() == null
                                ? player.compensatedEntities.getSelf()
                                : currentPredictionVehicle())) {
            JavaPredictionCarry carried = carry;
            if (carried == this.carryWithChangedStuckBlock && lastPrediction != null) {
                carried = JavaMovementEngine.withStuckStatesFromCurrentWorld(player, lastPrediction, carried);
                if (!testing) {
                    this.profileCarry = carried;
                    this.carryWithChangedStuckBlock = null;
                }
            }
            List<JavaPredictionCarry.State> states = carried.states();
            int stateCount = states.size();
            List<SimulationContext> contexts = stateCount > 1 ? new ArrayList<>(stateCount) : null;
            SimulationContext singleContext = null;
            // Every state's context is built from the same inputs before the state is applied to it.
            CarryWorld world = null;
            for (int stateIndex = 0; stateIndex < stateCount; stateIndex++) {
                var state = states.get(stateIndex);
                if (world != null && stateIndex == stateCount - 1) world.handOff = true;
                // A boat an entity may keep from landing on the water: lands first, keeps its fall in a second context.
                boolean open = false;
                boolean blocked = false;
                do {
                    SimulationContext context = this.createSimulationContext(
                            player,
                            lastPrediction,
                            target,
                            start,
                            end,
                            lastTickSkip,
                            testing,
                            xRot,
                            yRot,
                            authoredMovementFrame,
                            movementProfile,
                            false,
                            this.currentPredictionVehicle(),
                            blocked ? null : world);
                    if (blocked) {
                        context.setBoatEntryBlocked(DesyncStatus.TRUE);
                    } else if (state.stuckSpeed() != null
                            && BoatTransform.mayMeetEntityEnteringWater(player, context)) {
                        // The multiplier scales a kept fall and not the landing.
                        context.setBoatEntryBlocked(DesyncStatus.FALSE);
                        open = true;
                    }
                    if (world == null && stateCount > 1) world = CarryWorld.of(context);
                    JavaPredictionCarry stateCarry = stateCount == 1
                                    && Double.doubleToRawLongBits(carried.fallDistance())
                                            == Double.doubleToRawLongBits(state.fallDistance())
                            ? carried
                            : new JavaPredictionCarry(carry.actor(), state.fallDistance(), List.of(state));
                    context.setProfileCarry(stateCarry);
                    Vec3 stuck = player.boatData.adjustStuckSpeedMultiplierForCurrentTick(
                            player, context, state.stuckSpeed());
                    context.setRequiredCurrentMoveStuckSpeed(stuck);
                    context.handleLastRequiredStuckSpeed(stuck);
                    if (contexts != null) {
                        contexts.add(context);
                    } else if (singleContext == null) {
                        singleContext = context;
                    } else {
                        contexts = new ArrayList<>(4);
                        contexts.add(singleContext);
                        contexts.add(context);
                    }
                    blocked = open && !blocked;
                } while (blocked);
            }
            return contexts != null ? contexts : List.of(singleContext);
        }
        boolean carryLastRequiredStuckSpeed = movementProfile.usesJavaEntityMoveStuckSpeed(player)
                && this.shouldCarryLastRequiredStuckSpeed(lastPrediction);
        SimulationContext primary = this.createSimulationContext(
                player,
                lastPrediction,
                target,
                start,
                end,
                lastTickSkip,
                testing,
                xRot,
                yRot,
                authoredMovementFrame,
                movementProfile,
                carryLastRequiredStuckSpeed);
        if (!movementProfile.usesJavaEntityMoveStuckSpeed(player)) return List.of(primary);
        Set<Vec3> stuckSpeeds = this.stuckSpeedsBeforeMount(this.currentPredictionVehicle(), lastPrediction);
        if (this.rideTicksSinceLastPrediction) {
            // The first move after a dismount consumes no multiplier or one the last ride tick's blocks can have given.
            stuckSpeeds = new LinkedHashSet<>(stuckSpeeds);
            for (int i = 0; i < Collisions.PLAYER_STUCK_SPEEDS.size(); i++) {
                if ((this.dismountStuckSpeeds & (1 << i)) != 0) stuckSpeeds.add(Collisions.PLAYER_STUCK_SPEEDS.get(i));
            }
        }
        if (stuckSpeeds.isEmpty()) return List.of(primary);
        List<SimulationContext> contexts = new ArrayList<>(1 + stuckSpeeds.size());
        contexts.add(primary);
        CarryWorld world = CarryWorld.of(primary);
        for (Vec3 stuckSpeed : stuckSpeeds) {
            SimulationContext context = this.createSimulationContext(
                    player,
                    lastPrediction,
                    target,
                    start,
                    end,
                    lastTickSkip,
                    testing,
                    xRot,
                    yRot,
                    authoredMovementFrame,
                    movementProfile,
                    false,
                    this.currentPredictionVehicle(),
                    world);
            Vec3 stuck = player.boatData.adjustStuckSpeedMultiplierForCurrentTick(player, context, stuckSpeed);
            context.setRequiredCurrentMoveStuckSpeed(stuck);
            context.handleLastRequiredStuckSpeed(stuck);
            contexts.add(context);
        }
        return contexts;
    }

    /**
     * A client tick under another camera the engine left unpredicted: unless Player#tick made it noPhysics, its
     * Entity#move applied and cleared the stuck multiplier, and Player#makeStuckInBlock set one again unless the tick
     * flew.
     */
    private void consumeStuckSpeedUnpredicted() {
        if (this.isClientSpectator()) return;
        this.cameraTickClearedStuckSpeed = this.player.isFlying;
        if (!(this.profileCarry instanceof JavaPredictionCarry carry)) return;
        this.profileCarry = this.player.isFlying
                ? carry.withoutStuckSpeed()
                : carry.withOrWithoutStuckSpeed(this.lastRequiredStuckSpeed());
    }

    /**
     * A tick without a position that the engine does not judge still ran Entity#move, which applied and cleared the
     * stuck multiplier, and its inside-block pass set the multiplier of the blocks its box rests in, unless
     * Player#makeStuckInBlock ran while the tick flew.
     */
    private void settleStuckSpeedOfUnjudgedTick(PredictionResult result, boolean flewThroughTravel) {
        if (this.isClientSpectator()) return;
        if (!(this.profileCarry instanceof JavaPredictionCarry carry)) return;
        if (flewThroughTravel || this.player.isFlying) {
            this.profileCarry = carry.withoutStuckSpeed();
            return;
        }
        // While a correction waits, the position the tick rests at is a claim the server never held.
        SetbackTeleportUtil setbacks = this.player.getSetbackTeleportUtil();
        if (setbacks.isPendingSetback() || setbacks.shouldBlockMovement()) return;
        SimulationContext context = result.getSimulationContext();
        if (context == null
                || context.getVehicle() != null
                || carry.actor() != this.player.compensatedEntities.getSelf()
                || !JavaMovementEngine.contextUsesExactEffects(context)) return;
        var states = new ArrayList<JavaPredictionCarry.State>(carry.states().size());
        for (var state : carry.states()) {
            var effects = JavaInsideBlockEffects.atRest(this.player, result, state.fallDistance(), state.velocity());
            var set = new JavaPredictionCarry.State(state.velocity(), effects.fallDistance(), effects.stuckSpeed());
            if (!states.contains(set)) states.add(set);
        }
        if (states.isEmpty()) return;
        this.profileCarry = new JavaPredictionCarry(carry.actor(), states.getFirst().fallDistance(), states);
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
        var info = this.player.compensatedEntities.clientPlayerModes.get(this.player.playerUUID);
        return info != null && info.mode() == GameMode.SPECTATOR;
    }

    /**
     * Whether the eye of the last predicted tick, or of the ride tick the player got off after, was in water at its
     * end; a new LocalPlayer's is not.
     */
    public boolean lastTickLeftEyeInWater(@Nullable PredictionResult lastPrediction) {
        if (this.rideTicksSinceLastPrediction && !this.lastPredictionOfReplacedPlayer) return this.rideTickEyeInWater;
        return lastPrediction != null
                && !this.lastPredictionOfReplacedPlayer
                && lastPrediction.getSimulationContext().getWorldData().isEyeLeftInWater();
    }

    /** Whether the eye {@link #lastTickLeftEyeInWater} finds in water may have been out of it. */
    public boolean lastTickLeftEyeOpen(@Nullable PredictionResult lastPrediction) {
        return lastPrediction != null
                && !this.rideTicksSinceLastPrediction
                && !this.lastPredictionOfReplacedPlayer
                && lastPrediction.getSimulationContext().getWorldData().isEyeOpen();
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
            LastInstance lastTickSkip,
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
                lastTickSkip,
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
            LastInstance lastTickSkip,
            boolean testing,
            float xRot,
            float yRot,
            AuthoredMovementFrame authoredMovementFrame,
            MovementProfile movementProfile,
            boolean applyLastRequiredStuckSpeed,
            @Nullable PacketEntity riding,
            @Nullable CarryWorld world) {
        Vec3 vehicleInputs = vehicleInputs(player.boatData.vehicleHoriz, player.boatData.vehicleForward);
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
                riding == null ? player.isGliding : !player.isBedrockMovement() && fallFlying(riding),
                player.compensatedEntities.getPotionLevelForPlayer(MovementEffect.JUMP_BOOST),
                this.getDepthStriderLevel(),
                this.getSwiftSneakLevel(),
                this.sprintingAtTravel(player, riding),
                player.minPlayerAttackSlow,
                player.maxPlayerAttackSlow,
                player.packetStateData.riptideLevel,
                lastTickSkip,
                testing,
                vehicleInputs,
                player.packetStateData.clientMovementInputKnown,
                player.packetStateData.clientMovementInput,
                lastTickSupport == null ? new MainSupportingBlockData(null, false) : lastTickSupport,
                player.pose,
                player.dimensionScale);
        if (player.usesModernJavaItemUse()) {
            context.setItemUse(ac.cult.cultac.utils.data.ItemUseInventory.prepare(player));
            context.setServerUseTracked(player.itemUseBurst.tracking());
            if (riding != null) context.setRiderInputItemUse(this.lastInputItemUse);
        }
        if (riding != null) context.setRiderInputSlow(this.lastRideInputSlow);
        context.setSprintModifier(this.sprintModifierAtTravel(player, riding));
        context.setSlowFallingAmplifier(player.compensatedEntities.getSlowFallingAmplifier());
        if (riding instanceof PacketEntityStrider strider)
            context.setStriderInLavaBeforeTick(
                    strider.inLavaBeforeTick(player.packetStateData.acceptedClientTick));
        context.setLevitationAmplifier(player.compensatedEntities.getLevitationAmplifier());
        PacketEntity travelling = player.compensatedEntities.getEntityInControl();
        context.setGravity(travelling.hasGravity ? travelling.gravity : 0.0D);
        DesyncStatus contextLastOnGround = riding == null
                ? ExternalMovementUncertainty.groundAfterShove(
                        player, context, this.lastOnGround, this.groundBeforePistonPass, this.validPlayerStartingVels)
                : (player.packetStateData.vehicleMovementOnGroundPresent
                        ? DesyncStatus.fromBoolean(player.packetStateData.vehicleMovementStartOnGround)
                        : this.lastOnGround);
        if (riding != null && !player.isBedrockMovement()) {
            ExternalMovementUncertainty.startTravelAfterShoveUp(player, context, this.validPlayerStartingVels);
        }
        if (riding == null) {
            context.setMovementEfficiency((float) player.compensatedEntities.getSelf().movementEfficiency);
        }
        PacketEntity traveller = riding == null ? player.compensatedEntities.getSelf() : riding;
        context.setWaterMovementEfficiency(getWaterMovementEfficiency(traveller, contextLastOnGround));
        context.setBoatInputs(player.boatData.vehicleKeys);
        context.setKeys(player.packetStateData.knownInput);
        context.setUnreportedSprintHit(player.unreportedSprintHit);
        context.setSprintAllowed(player.unreportedSprintHit && SprintKeyStart.allowed(player));
        context.setPoseMayBeOutOfSwim(!player.isBedrockMovement() && player.swimState.mayHaveEnded());
        context.setPoseOutOfSwim(player.isBedrockMovement() ? null : player.swimState.poseOutOfSwim());
        context.setRiptideReleaseCertain(player.packetStateData.riptideReleaseCertain);
        context.setProfileCarry(this.profileCarry);
        context.setNoPhysics(!player.isBedrockMovement() && riding == null && this.isClientSpectator());
        context.setBedrockTeleport(player.isBedrockMovement() ? this.bedrockTeleport : null);
        context = movementProfile.createContext(player, context, authoredMovementFrame);
        if (world == null) {
            MovementEngine engine = MovementEngines.requireForProfile(movementProfile);
            context.setWorldData(
                    engine.buildWorld(this.worldStageBuilder, player, context, lastPrediction, contextLastOnGround));
            this.lastWorldEyeInWater = context.getWorldData().isEyeInWater();
        } else {
            world.attachTo(context);
        }
        if (context.getWorldData().isSpinAttackPlayer()) {
            context.setIsSprinting(DesyncStatus.UNKNOWN);
            context.setSprintModifier(true);
        }
        if (this.certainSpinHit && riding == null) context.setSpinRebound(SpinRebound.ONLY);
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

    /** LivingEntity#travel's isFallFlying branch for a ridden root: its shared flag 7. HappyGhast#travel never glides. */
    private static boolean fallFlying(PacketEntity vehicle) {
        return vehicle.isLivingEntity()
                && !(vehicle instanceof PacketEntityHappyGhast)
                && (vehicle.actionSharedFlags & 0x80) != 0;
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

    private int getSwiftSneakLevel() {
        SimItemStack leggings = this.player.getInventory().getLeggings();
        return !leggings.isEmpty() && !leggings.getEnchantments().isEmpty()
                ? ac.cult.cultac.utils.inventory.ItemUtil.enchantmentLevel(leggings, "minecraft:swift_sneak")
                : 0;
    }

    private static float getWaterMovementEfficiency(PacketEntity traveller, DesyncStatus onGround) {
        // The nautilus and happy ghast override travel and never reach LivingEntity#travelInWater
        if (traveller instanceof PacketEntityNautilus || traveller instanceof PacketEntityHappyGhast) return 0.0F;
        float efficiency = (float) traveller.waterMovementEfficiency;
        return onGround == DesyncStatus.FALSE ? efficiency * 0.5F : efficiency;
    }

    private float getDepthStriderLevel() {
        SimItemStack boots = this.player.getInventory().getBoots();
        if (!boots.isEmpty() && !boots.getEnchantments().isEmpty()) {
            float level = ac.cult.cultac.utils.inventory.ItemUtil.enchantmentLevel(boots, "minecraft:depth_strider");
            if (level > 3.0F) {
                level = 3.0F;
            }

            if (this.lastOnGround == DesyncStatus.FALSE) {
                level *= 0.5F;
            }

            return level;
        } else {
            return 0.0F;
        }
    }

    public void handleBlockChange(BlockPos pos, int to) {
        if (this.lastPrediction != null) {
            if (!this.player.compensatedEntities.getSelf().inVehicle()) {
                SimulationContext context = this.lastPrediction.getSimulationContext();
                if (context != null) {
                    SimpleCollisionBox blockCollisionBox = changedBlockScratch.set(
                            pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1);
                    SimpleCollisionBox playerMaxExtent = context.getToMaximumExtent(changedBlockReachScratch);
                    playerMaxExtent.expand(1.0);
                    if (blockCollisionBox.isIntersected(playerMaxExtent)) {
                        if (ClientFluidQueries.modelFluid(to)
                                .isSame(ClientFluidQueries.modelFluid(BlockIds.WATER.defaultState()))) {
                            this.lastPrediction
                                    .getSimulationContext()
                                    .getWorldData()
                                    .setInWater(DesyncStatus.UNKNOWN);
                            this.lastPrediction
                                    .getSimulationContext()
                                    .getWorldData()
                                    .setInFlowingLiquid(DesyncStatus.UNKNOWN);
                        }

                        if (BlockIds.is(to, BlockIds.LAVA)) {
                            this.lastPrediction
                                    .getSimulationContext()
                                    .getWorldData()
                                    .setInLava(DesyncStatus.UNKNOWN);
                            this.lastPrediction
                                    .getSimulationContext()
                                    .getWorldData()
                                    .setInFlowingLiquid(DesyncStatus.UNKNOWN);
                        }

                        if (BlockTags.CLIMBABLE.test(to)
                                || BlockIds.is(to, BlockIds.POWDER_SNOW)
                                        && this.player.getInventory().getBoots().getItem()
                                                == ac.cult.cultac.utils.inventory.ItemTypes.LEATHER_BOOTS) {
                            this.lastPrediction
                                    .getSimulationContext()
                                    .getWorldData()
                                    .setClimbing(DesyncStatus.UNKNOWN);
                        }

                        Vec3 stuckSpeed = Collisions.getStuckSpeedForBlock(
                                this.player, to, this.changedBlockCanApplyPowderSnowStuckSpeed(context, pos, to));
                        if (stuckSpeed != null && this.couldChangedStuckSpeedBlockAffectLastMovement(context, pos)) {
                            // LivingEntity#aiStep resolves the next move's multiplier in applyEffectsFromBlocks before
                            // LocalPlayer#sendPosition, and Minecraft#runTick handles packets only between ticks: a
                            // change answered after the last tick's move reaches no tick that has ended.
                            if (this.clientEndsEveryTick()) {
                                this.stuckSpeedChangedAfterTick = stuckSpeed;
                                this.stuckSpeedChangedAfterPrediction = this.lastPrediction;
                            } else {
                                this.applyChangedStuckSpeed(stuckSpeed);
                            }
                        }
                    }
                }
            }
        }
    }

    private void applyChangedStuckSpeed(Vec3 stuckSpeed) {
        // Entity#isAffectedByBlocks is false with noPhysics.
        if (this.isClientSpectator()) return;
        SimulationContext context = this.lastPrediction.getSimulationContext();
        context.getWorldData().setStuckSpeed(new StuckSpeedData(null, stuckSpeed));
        this.validPlayerStartingVels.add(Vec3.ZERO);
        if (JavaMovementEngine.contextUsesExactEffects(context)
                && !this.player.isBedrockMovement()
                && this.profileCarry instanceof JavaPredictionCarry carry
                && carry.actor() == this.player.compensatedEntities.getSelf()) {
            this.carryWithChangedStuckBlock = carry;
        }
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
        if (this.isClientSpectator()) return;
        if (this.player.isBedrockMovement() || this.player.compensatedEntities.getSelf().inVehicle()) return;
        SimulationContext context = last.getSimulationContext();
        if (context == null || !JavaMovementEngine.contextUsesExactEffects(context)) return;
        SimpleCollisionBox reach = context.getToMaximumExtent(changedBlockReachScratch);
        reach.expand(1.0);
        int minX = chunkX << 4;
        int minZ = chunkZ << 4;
        if (reach.maxX < minX || reach.minX > minX + 16 || reach.maxZ < minZ || reach.minZ > minZ + 16) return;
        if (this.profileCarry instanceof JavaPredictionCarry carry
                && carry.actor() == this.player.compensatedEntities.getSelf()) {
            JavaPredictionCarry carried = JavaMovementEngine.withStuckStatesFromCurrentWorld(this.player, last, carry);
            if (carried == carry) return;
            if (this.carryWithChangedStuckBlock == carry) this.carryWithChangedStuckBlock = carried;
            this.profileCarry = carried;
        }
    }

    /**
     * Whether the client is one known to handle packets only between its ticks (Minecraft#runTick), to send a tick's
     * movement after LivingEntity#aiStep's applyEffectsFromBlocks, and to end every tick with
     * ServerboundClientTickEndPacket.
     */
    private boolean clientEndsEveryTick() {
        ClientVersion version = this.player.getClientVersion();
        return !this.player.isBedrockMovement()
                && (version == ClientVersion.V_1_21_11 || version.isNewerThanOrEquals(ClientVersion.V_26_1))
                && CultAPI.INSTANCE
                        .getNetworkManager()
                        .dispatcher()
                        .runtime()
                        .supports(ServerboundPackets.CLIENT_TICK_END);
    }

    /**
     * A client tick that ran LivingEntity#aiStep and committed no prediction ran applyEffectsFromBlocks in the world
     * holding the held change, and a tick that committed one resolved it from that world itself.
     */
    private void endTickForChangedStuckSpeed(boolean aiStepSkipped) {
        if (aiStepSkipped && this.stuckSpeedChangedAfterPrediction == this.lastPrediction) return;
        Vec3 stuckSpeed = this.stuckSpeedChangedAfterTick;
        PredictionResult changedAfter = this.stuckSpeedChangedAfterPrediction;
        this.stuckSpeedChangedAfterTick = null;
        this.stuckSpeedChangedAfterPrediction = null;
        if (stuckSpeed != null && changedAfter != null && changedAfter == this.lastPrediction) {
            this.applyChangedStuckSpeed(stuckSpeed);
        }
    }

    private boolean changedBlockCanApplyPowderSnowStuckSpeed(SimulationContext context, BlockPos pos, int to) {
        if (!BlockIds.is(to, BlockIds.POWDER_SNOW)) {
            return true;
        }

        BlockPos rootBlockPosition = new BlockPos(
                CultMath.floor(context.getEnd().x),
                CultMath.floor(context.getEnd().y),
                CultMath.floor(context.getEnd().z));
        return rootBlockPosition.equals(pos);
    }

    private boolean couldChangedStuckSpeedBlockAffectLastMovement(SimulationContext context, BlockPos pos) {
        return Collisions.canFullBlockAffectInsideBlockMovement(
                        context.getFromMinimumExtent(), context.getToMinimumExtent(), context.getTarget(), pos)
                || Collisions.canFullBlockAffectInsideBlockMovement(
                        context.getFromMaximumExtent(), context.getToMaximumExtent(), context.getTarget(), pos);
    }

    @Generated
    public static long getComputeTimeNS() {
        return computeTimeNS;
    }

    @Generated
    public LastInstance getLastTickSkip() {
        return this.lastTickSkip;
    }

    @Generated
    public LastInstance getLastOnGroundSkip() {
        return this.lastOnGroundSkip;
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

    /**
     * Whether the last client tick left the player's eye in water. A movement whose prediction was not committed counts
     * with the eye at its start.
     */
    public boolean isLastWorldEyeInWater() {
        return this.lastWorldEyeInWater;
    }

    public CarriedPush getCarriedPush() {
        return this.carriedPush;
    }

    /** The delta movement that carried the last travel's pushes is gone. */
    public void dropCarriedPush() {
        this.carriedPush = CarriedPush.NONE;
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

    /** Whether the prediction running now is judged against a position the client sent. */
    public boolean isPredictingReportedMove() {
        return this.predictingReportedMove;
    }

    public void setLastOnGround(DesyncStatus lastOnGround) {
        this.lastOnGround = lastOnGround;
    }

    /** The vector {@code (horiz, 0.0, forward)}; a shared one when both are +0.0F, 1.0F or -1.0F. */
    static Vec3 vehicleInputs(float horiz, float forward) {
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
