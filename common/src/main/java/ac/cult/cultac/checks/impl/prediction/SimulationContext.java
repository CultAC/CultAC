package ac.cult.cultac.checks.impl.prediction;

import ac.cult.blocksim.data.BlockTags;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.bedrock.protocol.BedrockProtocolVersion;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.LastInstance;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.SprintingState;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.data.packetentity.*;
import ac.cult.cultac.utils.debug.DebugText;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.TrigHandler;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.Friction;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.SprintKeyStart;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.jetbrains.annotations.Nullable;

@Getter
public class SimulationContext implements DebugText.Recordable {
    /**
     * Whether this tick starts from LivingEntity#checkAutoSpinAttack's -0.2 rebound: a hit scales deltaMovement and
     * sets autoSpinAttackTicks to 0, while a spin that hit nothing leaves deltaMovement as it was.
     */
    public enum SpinRebound {
        /** The last tick may have hit. */
        OPTIONAL,
        /** The last tick hit nothing. */
        NONE,
        /** The last tick hit. */
        ONLY
    }

    private static final Vec3 NO_STUCK_SPEED = new Vec3(1, 1, 1);

    @Setter
    ClientItemUseState.Snapshot itemUse = ClientItemUseState.Snapshot.NONE;

    /**
     * The item use LocalPlayer#modifyInput slowed the xxa and zza a ridden root reads by. A root ticks before its rider,
     * so a ride's first root tick reads the rider's last tick on foot; no aiStep of a passenger slows them.
     */
    @Setter
    ClientItemUseState.Snapshot riderInputItemUse = ClientItemUseState.Snapshot.NONE;

    /** The factor LocalPlayer#isMovingSlowly may have slowed those xxa and zza by, 1 when it did not. */
    @Setter
    float riderInputSlow = 1.0F;

    // Residual input is recorded for the server-view item-use balance; evidence only.
    @Setter
    boolean serverUseTracked;

    Vec3 start;

    @Setter
    Vec3 end;

    @Setter
    Vec3 target;

    @Getter(AccessLevel.NONE)
    private Vec3 packetMovement;

    @Getter(AccessLevel.NONE)
    private Vec3 packetMovementEnd;

    ClientVersion version;

    TrigHandler trig;

    CompensatedEntities entities;

    PacketEntity vehicle;
    float xRot, lastXRot;
    float yRot, lastYRot;
    boolean onGround;
    boolean sneaking, lastSneaking;
    boolean gliding;
    // Index at 0, null = none
    Integer jumpAmplifier;
    /** The slow falling amplifier of the entity in control while this tick travels, or null. */
    @Setter
    Integer slowFallingAmplifier;

    /** The lava contact a ridden strider's last tick left; UNKNOWN when that tick was not simulated. */
    @Setter
    DesyncStatus striderInLavaBeforeTick = DesyncStatus.UNKNOWN;

    /** The levitation amplifier of the entity in control while this tick travels, or null. */
    @Setter
    Integer levitationAmplifier;
    float depthStriderLevel;
    int swiftSneakLevel;

    @Setter
    DesyncStatus isSprinting;
    // Whether movement_speed may carry minecraft:sprinting during travel
    @Setter
    boolean sprintModifier = true;
    private float[][] groundMoveRelativeSpeeds;
    private Vec3 pistonShoveBeforeTravel;
    // The movement_efficiency attribute during travel; LivingEntity#getBlockSpeedFactor lerps the block's factor to 1
    @Setter
    float movementEfficiency;
    // The water_movement_efficiency attribute as LivingEntity#travelInWater reads it, halved off the ground
    @Setter
    float waterMovementEfficiency;

    int minAttackSlow, maxAttackSlow;
    // WorldData must be generated based on movement state...
    // I don't want to give access to the world to everything - bad for performance and an antipattern
    @Setter
    WorldData worldData;

    @Setter
    int riptideLevel;

    /** TridentItem#releaseUsing spins this tick: it pushes, and lifts a player on ground. */
    @Setter
    boolean riptideReleaseCertain;

    /** The rise of TridentItem#releaseUsing's Entity#move for a release on ground this tick. */
    @Setter
    double riptideGroundLift;

    /**
     * The Entity#stuckSpeedMultiplier a release on ground consumes this tick, or null: TridentItem#releaseUsing's
     * Entity#move scales the lift by it, clears it and zeroes deltaMovement, so the tick's travel is not scaled.
     */
    @Setter
    Vec3 riptideLiftStuck;

    /** The starts the last tick's LivingEntity#checkAutoSpinAttack leaves this tick. */
    @Setter
    SpinRebound spinRebound = SpinRebound.OPTIONAL;

    LastInstance lastTickSkip;
    boolean isTestingPointThree;

    /** The self motion proven before travel. The knockback listener clears its receipt before the Java carry is built. */
    @Setter
    TransactionVel confirmedSelfMotion;

    Vec3 lastStuckSpeed = NO_STUCK_SPEED;
    Vec3 horseInputs;

    @Setter
    KnownInput boatInputs = KnownInput.DEFAULT;

    /** The keys of the last PLAYER_INPUT the client sent before this tick's movement. */
    @Setter
    KnownInput keys = KnownInput.DEFAULT;

    /** See {@link CultPlayer#unreportedSprintHit}. */
    @Setter
    boolean unreportedSprintHit;

    /** With {@link #unreportedSprintHit}: see {@link SprintKeyStart#allowed}. */
    @Setter
    boolean sprintAllowed;

    MainSupportingBlockData lastTickMainSupportingBlockData;
    Pose pose;
    float scale;

    /** The minecraft:gravity of the entity that travels, zero without gravity. */
    @Setter
    double gravity;

    /**
     * Whether the client may hold, beside {@link #pose}, the pose Player#updatePlayerPose leaves out of the swim: the
     * last Entity#updateSwimming may have ended the swim that pose was taken from.
     */
    @Setter
    boolean poseMayBeOutOfSwim;

    /** The pose of {@link #poseMayBeOutOfSwim}, or null when the client certainly holds {@link #pose}. */
    @Setter
    @Nullable
    Pose poseOutOfSwim;

    @Setter
    Vec3 rootClientVelocityAtPrediction;

    @Setter
    Vec3 normalizedRootClientVelocityAtPrediction;

    @Setter
    boolean rootClientVelocityPendingAtPrediction;

    @Setter
    Vec3 requiredCurrentMoveStuckSpeed;

    /** Whether an entity blocks AbstractBoat#floatBoat's landing in this context; UNKNOWN where nothing was assumed. */
    @Setter
    DesyncStatus boatEntryBlocked = DesyncStatus.UNKNOWN;

    /** Entity#noPhysics, which Player#tick sets for a client that is a spectator. */
    @Setter
    boolean noPhysics;

    @Setter
    PredictionCarry profileCarry;

    AuthoredMovementFrame authoredInput;
    BedrockAuthInputFrame bedrockInput;
    BedrockProtocolVersion bedrockVersion = BedrockProtocolVersion.UNKNOWN;
    long bedrockInputTick = -1L;
    boolean hasTrustedAuthoredInput;

    @Setter
    TeleportData bedrockTeleport;

    List<SimpleCollisionBox> entityCollisionBoxesForMovementTick;

    List<HardCollidingEntityCollision> hardCollidingEntityCollisionsForMovementTick;

    public SimulationContext(
            Vec3 start,
            Vec3 end,
            Vec3 target,
            ClientVersion version,
            TrigHandler trig,
            CompensatedEntities entities,
            PacketEntity vehicle,
            float xRot,
            float lastXRot,
            float yRot,
            float lastYRot,
            boolean onGround,
            boolean sneaking,
            boolean lastSneaking,
            boolean gliding,
            Integer jumpAmplifier,
            float depthStriderLevel,
            int swiftSneakLevel,
            DesyncStatus isSprinting,
            int minAttackSlow,
            int maxAttackSlow,
            int riptideLevel,
            LastInstance lastTickSkip,
            boolean isTestingPointThree,
            Vec3 horseInputs,
            boolean clientMovementInputKnown,
            Vec3 clientMovementInput,
            MainSupportingBlockData lastTickMainSupportingBlockData,
            Pose pose,
            float scale) {
        this.start = start;
        this.end = end;
        this.target = target;
        this.version = version;
        this.trig = trig;
        this.entities = entities;
        this.vehicle = vehicle;
        this.xRot = xRot;
        this.lastXRot = lastXRot;
        this.yRot = yRot;
        this.lastYRot = lastYRot;
        this.onGround = onGround;
        this.sneaking = sneaking;
        this.lastSneaking = lastSneaking;
        this.gliding = gliding;
        this.jumpAmplifier = jumpAmplifier;
        this.depthStriderLevel = depthStriderLevel;
        this.swiftSneakLevel = swiftSneakLevel;
        this.isSprinting = isSprinting;
        this.minAttackSlow = minAttackSlow;
        this.maxAttackSlow = maxAttackSlow;
        this.riptideLevel = riptideLevel;
        this.lastTickSkip = lastTickSkip;
        this.isTestingPointThree = isTestingPointThree;
        this.horseInputs = horseInputs;
        this.lastTickMainSupportingBlockData = lastTickMainSupportingBlockData;
        this.pose = pose;
        this.scale = scale;
    }

    public void handleLastRequiredStuckSpeed(Vec3 stuckSpeedRequired) {
        // Entity#move's noPhysics branch returns before it reads the stuck multiplier.
        if (noPhysics) return;
        if (stuckSpeedRequired != null) {
            lastStuckSpeed = stuckSpeedRequired;
        }
        // Dividing by an exact 1 keeps every component's bits.
        if (lastStuckSpeed.x == 1.0D && lastStuckSpeed.y == 1.0D && lastStuckSpeed.z == 1.0D) {
            return;
        }
        setTarget(target.multiply(1 / lastStuckSpeed.x, 1 / lastStuckSpeed.y, 1 / lastStuckSpeed.z));
    }

    public void attachAuthoredInput(AuthoredMovementFrame authoredInput) {
        this.authoredInput = authoredInput;
        this.bedrockInput = authoredInput instanceof BedrockAuthInputFrame frame ? frame : null;
        this.hasTrustedAuthoredInput = authoredInput != null;
        this.bedrockInputTick = -1L;
        if (bedrockInput != null) {
            this.bedrockVersion = bedrockInput.getProtocolVersion();
        }
    }

    public void setBedrockAuthoritativeInputTick(long bedrockInputTick) {
        this.bedrockInputTick = Math.max(0L, bedrockInputTick);
    }

    public boolean hasTrustedAuthoredInput() {
        return hasTrustedAuthoredInput;
    }

    public void cacheEntityCollisionBoxesForMovementTick(List<SimpleCollisionBox> entityCollisionBoxesForMovementTick) {
        this.entityCollisionBoxesForMovementTick = entityCollisionBoxesForMovementTick;
    }

    public void cacheHardCollidingEntityCollisionsForMovementTick(
            List<HardCollidingEntityCollision> hardCollidingEntityCollisionsForMovementTick) {
        this.hardCollidingEntityCollisionsForMovementTick = hardCollidingEntityCollisionsForMovementTick;
    }

    /** Whether the tick's first Entity#move consumes an Entity#stuckSpeedMultiplier. */
    public boolean consumesStuckSpeed() {
        return !NO_STUCK_SPEED.equals(lastStuckSpeed);
    }

    public double getTargetScalarHoriz() {
        return 1 / lastStuckSpeed.x;
    }

    public double getTargetScalarVert() {
        return 1 / lastStuckSpeed.y;
    }

    /** The computed piston pass this move holds, which moved the player before its travel; null when none. */
    public Vec3 getPistonShoveBeforeTravel() {
        return pistonShoveBeforeTravel;
    }

    public void setPistonShoveBeforeTravel(Vec3 shove) {
        pistonShoveBeforeTravel = shove;
    }

    /**
     * Where this tick's Entity#baseTick finds the client: Level#tickBlockEntities of the tick before follows its
     * LocalPlayer#sendPosition before 26.3, so a shove of that pass moved it from the place it reported.
     */
    public Vec3 getTravelStart() {
        return pistonShoveBeforeTravel == null ? start : start.add(pistonShoveBeforeTravel);
    }

    public DesyncStatus getLastOnGround() {
        return worldData.getLastOnGround();
    }

    public boolean usesFallFlyingMovement() {
        return usesFallFlyingMovement(
                version, gliding, worldData == null ? DesyncStatus.FALSE : worldData.getClimbingAtStart());
    }

    public static boolean usesFallFlyingMovement(ClientVersion version, boolean gliding, DesyncStatus climbingAtStart) {
        // Added in 25w02a / 1.21.5: travelFallFlying calls travelInAir and then
        // stopFallFlying when already on a climbable.
        return gliding && (version.isOlderThan(ClientVersion.V_1_21_5) || !climbingAtStart.determinePessimistically());
    }

    public boolean stopsFallFlyingAfterTravel() {
        // LivingEntity#travel prioritizes fluids. In dry travelFallFlying,
        // stopFallFlying runs AFTER travelInAir, even if the move leaves the climbable.
        return gliding
                && version.isNewerThanOrEquals(ClientVersion.V_1_21_5)
                && worldData.getClimbingAtStart().determinePessimistically()
                && !worldData.maybeInLiquid();
    }

    private double getMovementThreshold() {
        return 0.0002;
    }

    public SimpleCollisionBox getToMaxPose() {
        return getToMaxPose(new SimpleCollisionBox());
    }

    /** {@link #getToMaxPose()} written into {@code out}. */
    public SimpleCollisionBox getToMaxPose(SimpleCollisionBox out) {
        return GetBoundingBox.getBoundingBoxFromPosAndSize(out, end.x, end.y, end.z, getMaxWidth(), getMaxHeight());
    }

    public SimpleCollisionBox getToMaximumExtent() {
        return getToMaximumExtent(new SimpleCollisionBox());
    }

    /** {@link #getToMaximumExtent()} written into {@code out}. */
    public SimpleCollisionBox getToMaximumExtent(SimpleCollisionBox out) {
        if (getVehicle() != null) {
            return GetBoundingBox.getBoundingBoxFromPosAndSize(out, end.x, end.y, end.z, getMaxWidth(), getMaxHeight());
        }
        return getToMaximumExtent(out, scale);
    }

    /** {@link #getToMaximumExtent(SimpleCollisionBox)} of a player outside a vehicle at {@code scale}. */
    public SimpleCollisionBox getToMaximumExtent(SimpleCollisionBox out, float scale) {
        return GetBoundingBox.getBoundingBoxFromPosAndSize(out, end.x, end.y, end.z, 0.6f * scale, 1.8f * scale)
                .expand(getMovementThreshold());
    }

    public SimpleCollisionBox getToMinimumExtent() {
        return getToMinimumExtent(new SimpleCollisionBox());
    }

    /** {@link #getToMinimumExtent()} written into {@code out}. */
    public SimpleCollisionBox getToMinimumExtent(SimpleCollisionBox out) {
        if (getVehicle() != null) {
            return GetBoundingBox.getBoundingBoxFromPosAndSize(out, end.x, end.y, end.z, getMaxWidth(), 0.6f);
        }
        return GetBoundingBox.getBoundingBoxFromPosAndSize(out, end.x, end.y, end.z, getMaxWidth(), getMinHeight())
                .expand(-getMovementThreshold());
    }

    /** {@code end.subtract(start)}, shared until {@code end} changes. */
    public Vec3 getPacketMovement() {
        if (packetMovementEnd != end) {
            packetMovement = end.subtract(start);
            packetMovementEnd = end;
        }
        return packetMovement;
    }

    public SimpleCollisionBox getFromMaximumExtent() {
        return getFromMaximumExtent(new SimpleCollisionBox());
    }

    /** {@link #getFromMaximumExtent()} written into {@code out}. */
    public SimpleCollisionBox getFromMaximumExtent(SimpleCollisionBox out) {
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out, start.x, start.y, start.z, getMaxWidth(), getMaxHeight());
    }

    public SimpleCollisionBox getFromMinimumExtent() {
        return getFromMinimumExtent(new SimpleCollisionBox());
    }

    /** {@link #getFromMinimumExtent()} written into {@code out}. */
    public SimpleCollisionBox getFromMinimumExtent(SimpleCollisionBox out) {
        if (getVehicle() != null) {
            return GetBoundingBox.getBoundingBoxFromPosAndSize(
                    out, start.x, start.y, start.z, getMaxWidth(), getMaxHeight());
        }
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out, start.x, start.y, start.z, getMaxWidth(), getMinHeight());
    }

    public SimpleCollisionBox getToCubeCollision() {
        if (getVehicle() != null) {
            return GetBoundingBox.getBoundingBoxFromPosAndSize(end.x, end.y, end.z, getMaxWidth(), getMaxHeight());
        }
        return GetBoundingBox.getBoundingBoxFromPosAndSize(end.x, end.y, end.z, getMaxWidth(), getMinHeight());
    }

    public SimpleCollisionBox getFromActualPose() {
        return getFromActualPose(new SimpleCollisionBox());
    }

    /** {@link #getFromActualPose()} written into {@code out}. */
    public SimpleCollisionBox getFromActualPose(SimpleCollisionBox out) {
        if (getVehicle() != null) {
            return getFromMaximumExtent(out);
        }
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out, start.x, start.y, start.z, pose.width * scale, pose.height * scale);
    }

    public SimpleCollisionBox getToActualPose() {
        return getToActualPose(new SimpleCollisionBox());
    }

    /** {@link #getToActualPose()} written into {@code out}. */
    public SimpleCollisionBox getToActualPose(SimpleCollisionBox out) {
        return getToPose(out, pose);
    }

    /** The box at the end of the move in {@code held}, a pose of the player, or the vehicle's, written into {@code out}. */
    public SimpleCollisionBox getToPose(SimpleCollisionBox out, Pose held) {
        if (getVehicle() != null) {
            return getToMaxPose(out);
        }
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out, end.x, end.y, end.z, held.width * scale, held.height * scale);
    }

    /** The pose the client may hold during the move beside {@link #pose}, or null. */
    @Nullable
    public Pose getOtherPose() {
        return poseOutOfSwim == pose || getVehicle() != null ? null : poseOutOfSwim;
    }

    public float getMaxSpeed(CultPlayer player) {
        float blockUnderPlayer = BlockProperties.getFriction(player, lastTickMainSupportingBlockData, start);
        return getFrictionInfluencedSpeed(blockUnderPlayer, player);
    }

    /** Radius of the circular horizontal input allowance around the input-free movement of {@code candidate}. */
    public double getHorizontalInputRadius(CultPlayer player, PredVector candidate) {
        if (getVehicle() == null) return getHorizontalInputAllowance(player, getSprintOutcome(player, candidate));
        // LivingEntity#travelFallFlying moves without moveRelative, so a dry glide takes no input.
        return usesFallFlyingMovement() && !worldData.maybeInLiquid() ? 0.0D : getMaxSpeed(player);
    }

    /**
     * The 1.3x allowance on each state's input speed, widened on the ground to every getSpeed() the client's sprint
     * modifier allows there in {@code outcome}.
     */
    public double getHorizontalInputAllowance(CultPlayer player, ClientSprintState.Outcome outcome) {
        float blockUnderPlayer = BlockProperties.getFriction(player, lastTickMainSupportingBlockData, start);
        double allowance = 0;
        for (boolean onGround : worldData.getLastOnGround().getStates()) {
            for (boolean water : worldData.getInWater().getStates()) {
                for (boolean lava : worldData.getInLava().getStates()) {
                    allowance = Math.max(
                            allowance,
                            getFrictionInfluencedSpeed(blockUnderPlayer, player, onGround, water, lava, outcome)
                                    * 1.3D);
                    if (groundSprintSpeed(player, onGround, water || lava)) {
                        for (float speed : getGroundMoveRelativeSpeeds(player, outcome)) {
                            allowance = Math.max(allowance, speed);
                        }
                    }
                }
            }
        }
        return allowance;
    }

    /** The sprint modifier outcome {@code candidate} moves with. */
    public ClientSprintState.Outcome getSprintOutcome(CultPlayer player, PredVector candidate) {
        return candidate == null || vehicle != null ? ClientSprintState.Outcome.ANY : candidate.getSprintOutcome();
    }

    /**
     * The largest moveRelative speed the client's sprint state permits. LivingEntity#getFrictionInfluencedSpeed
     * reads getSpeed(), which carries the minecraft:sprinting modifier, on the ground, and Player#getFlyingSpeed,
     * which reads the sprint flag, in the air.
     */
    public double getMaxSprintInputSpeed(CultPlayer player, PredVector candidate) {
        ClientSprintState.Outcome outcome = getSprintOutcome(player, candidate);
        float blockUnderPlayer = BlockProperties.getFriction(player, lastTickMainSupportingBlockData, start);
        double maxSpeed = 0;
        for (boolean onGround : worldData.getLastOnGround().getStates()) {
            for (boolean water : worldData.getInWater().getStates()) {
                for (boolean lava : worldData.getInLava().getStates()) {
                    if (groundSprintSpeed(player, onGround, water || lava)) {
                        for (float speed : getGroundMoveRelativeSpeeds(player, outcome)) {
                            maxSpeed = Math.max(maxSpeed, speed);
                        }
                    } else {
                        maxSpeed = Math.max(
                                maxSpeed,
                                getFrictionInfluencedSpeed(blockUnderPlayer, player, onGround, water, lava, outcome)
                                        * (float) sprintSpeedMultiplier(player, onGround, water || lava));
                    }
                }
            }
        }
        return maxSpeed;
    }

    /** LivingEntity#getSpeed on the ground carries the minecraft:sprinting modifier the client holds. */
    private boolean groundSprintSpeed(CultPlayer player, boolean onGround, boolean fluid) {
        return onGround && !fluid && vehicle == null && !player.isFlying && sprintModifier;
    }

    /**
     * LivingEntity#getFrictionInfluencedSpeed on the ground for each getSpeed() the client's sprint modifier allows in
     * {@code outcome}, with vanilla's modifier also allowed for a riptide spin's sprint.
     */
    public float[] getGroundMoveRelativeSpeeds(CultPlayer player, ClientSprintState.Outcome outcome) {
        if (groundMoveRelativeSpeeds == null) {
            groundMoveRelativeSpeeds = new float[ClientSprintState.Outcome.values().length][];
        }
        float[] cached = groundMoveRelativeSpeeds[outcome.ordinal()];
        if (cached == null) {
            float blockUnderPlayer = BlockProperties.getFriction(player, lastTickMainSupportingBlockData, start);
            double[] speeds = vehicle == null
                    ? entities.getPossiblePlayerMovementSpeeds(
                            sprintModifier && !player.sprintState.modifier(), outcome)
                    : new double[] {getPlayerMovementSpeed(player)};
            cached = new float[speeds.length];
            for (int i = 0; i < speeds.length; i++) {
                cached[i] = getFrictionInfluencedSpeed(
                        blockUnderPlayer, player, speeds[i], true, false, false, ClientSprintState.Outcome.ANY);
            }
            groundMoveRelativeSpeeds[outcome.ordinal()] = cached;
        }
        return cached;
    }

    /**
     * LivingEntity#travelInWater's moveRelative speed for a player in water, for each getSpeed() the client's sprint
     * modifier allows in {@code outcome} when water_movement_efficiency raises the speed toward it.
     */
    public float[] getWaterMoveRelativeSpeeds(CultPlayer player, ClientSprintState.Outcome outcome) {
        if (vehicle != null || player.isFlying || waterMovementEfficiency <= 0 || !sprintModifier) {
            return new float[] {getMoveRelativeSpeed(player, true, true, false)};
        }
        double[] speeds = entities.getPossiblePlayerMovementSpeeds(!player.sprintState.modifier(), outcome);
        float[] water = new float[speeds.length];
        for (int i = 0; i < speeds.length; i++) water[i] = waterSpeed(speeds[i]);
        return water;
    }

    /** LivingEntity#travelInWater's 0.02 raised toward getSpeed() by water_movement_efficiency. */
    private float waterSpeed(double livingSpeed) {
        float speed = 0.02f;
        speed += ((float) livingSpeed - speed) * waterMovementEfficiency;
        return speed;
    }

    /**
     * Whether the tick's input speed in a liquid takes no sprint multiplier. Player#isAffectedByFluids is false in
     * flight, so a flyer on the ground in a liquid moves at getSpeed(), which carries the minecraft:sprinting modifier.
     */
    public boolean isInputLimitedToFluidSpeed(CultPlayer player) {
        return worldData.mustBeInLiquid()
                && !(vehicle == null
                        && player.isFlying
                        && sprintModifier
                        && worldData.getLastOnGround().determineOptimistically());
    }

    private double sprintSpeedMultiplier(CultPlayer player, boolean onGround, boolean fluid) {
        // Creative flight and vehicle travel keep their existing allowance.
        if (vehicle != null || player.isFlying) return 1.3D;
        // LivingEntity#travelInFluid moves by a fluid speed that already includes any sprint modifier
        if (fluid || onGround) return 1.0D;
        return isSprinting.determineOptimistically() ? 1.3D : 1.0D;
    }

    public float getMoveRelativeSpeed(CultPlayer player, boolean onGround, boolean water, boolean lava) {
        float blockUnderPlayer = BlockProperties.getFriction(player, lastTickMainSupportingBlockData, start);
        return getFrictionInfluencedSpeed(blockUnderPlayer, player, onGround, water, lava);
    }

    /** The moveRelative speed of a ridden camel whose controller's sprint flag is {@code riderSprinting}. */
    public float getMoveRelativeSpeed(
            CultPlayer player, boolean onGround, boolean water, boolean lava, boolean riderSprinting) {
        float blockUnderPlayer = BlockProperties.getFriction(player, lastTickMainSupportingBlockData, start);
        return getFrictionInfluencedSpeed(
                blockUnderPlayer,
                player,
                getPlayerMovementSpeed(player, riderSprinting),
                onGround,
                water,
                lava,
                ClientSprintState.Outcome.ANY);
    }

    public float getMaxWidth() {
        if (getVehicle() != null) {
            return BoundingBoxSize.getWidth(getVehicle(), version, getBedrockInput() != null);
        }
        return 0.6f * scale;
    }

    public float getMaxHeight() {
        if (getVehicle() instanceof PacketEntityCamel camel && getBedrockInput() == null) {
            return BoundingBoxSize.getCamelPoseHeight(camel, version);
        }
        if (getVehicle() != null) {
            return BoundingBoxSize.getHeight(getVehicle(), version, getBedrockInput() != null);
        }
        return 1.8f * scale;
    }

    /** The smallest player pose height (swimming, gliding, crawling) at the player's scale. */
    public float getMinHeight() {
        return 0.6f * scale;
    }

    private float getFrictionInfluencedSpeed(float friction, CultPlayer player) {
        float maxSpeed = 0;
        for (boolean onGround : worldData.getLastOnGround().getStates()) {
            for (boolean water : worldData.getInWater().getStates()) {
                for (boolean lava : worldData.getInLava().getStates()) {
                    maxSpeed = Math.max(maxSpeed, getFrictionInfluencedSpeed(friction, player, onGround, water, lava));
                }
            }
        }
        return maxSpeed;
    }

    private float getFrictionInfluencedSpeed(
            float friction, CultPlayer player, boolean isOnGround, boolean water, boolean lava) {
        return getFrictionInfluencedSpeed(friction, player, isOnGround, water, lava, ClientSprintState.Outcome.ANY);
    }

    private float getFrictionInfluencedSpeed(
            float friction,
            CultPlayer player,
            boolean isOnGround,
            boolean water,
            boolean lava,
            ClientSprintState.Outcome outcome) {
        return getFrictionInfluencedSpeed(
                friction, player, getPlayerMovementSpeed(player), isOnGround, water, lava, outcome);
    }

    private float getFrictionInfluencedSpeed(
            float friction,
            CultPlayer player,
            double normalSpeed,
            boolean isOnGround,
            boolean water,
            boolean lava,
            ClientSprintState.Outcome outcome) {

        if (vehicle instanceof PacketEntityNautilus && water) {
            // AbstractNautilus#travelInWater bypasses LivingEntity's generic
            // 0.02 fluid acceleration and calls moveRelative(getSpeed(), input).
            // travelRidden sets getSpeed() to getRiddenSpeed immediately before
            // travel, which is 0.0325 * MOVEMENT_SPEED while in water.
            return (float) normalSpeed;
        }

        // Player#isAffectedByFluids is false in flight, so LivingEntity#travel takes travelInAir in water and lava.
        boolean fluidTravel =
                (water || lava) && (vehicle != null || !player.isFlying) && !worldData.isStandsOnStartFluid();
        if (water && fluidTravel) {
            if (waterMovementEfficiency <= 0) return 0.02f;
            // A player's getSpeed carries minecraft:sprinting only while applied; a vehicle's is getRiddenSpeed
            return waterSpeed(
                    vehicle == null && sprintModifier
                            ? entities.getMaxPlayerMovementSpeed(!player.sprintState.modifier(), outcome)
                            : normalSpeed);
        }

        if (lava && fluidTravel) {
            return 0.02f;
        }

        if (isOnGround) {
            return (float) (normalSpeed * Friction.getGroundSpeedFactor(player, friction));
        }

        // The game uses values known as flyingSpeed for some vehicles in the air
        if (vehicle != null) {
            if (vehicle.type == EntityTypeIds.PIG
                    || vehicle instanceof PacketEntityHorse
                    || vehicle instanceof PacketEntityStrider
                    || vehicle instanceof PacketEntityNautilus) {
                // MCP-Reborn LivingEntity#getFlyingSpeed uses this.getSpeed() * 0.1F for
                // player-controlled ridden living entities. normalSpeed already mirrors
                // getRiddenSpeed(...) for pigs, horses, and striders below.
                return (float) (normalSpeed * 0.1f);
            }
        }

        if (player.isFlying) {
            // TODO: Lunar support (FUCK LUNAR)
            return player.flySpeed * 20 * (player.isSprinting ? 0.1f : 0.05f);
        }

        return 0.02F;
    }

    /**
     * The most X/Z dampings a candidate from {@code start} may carry. Toggle-sprint mods call setSprinting(true) at the
     * start of a tick while forward is held, so Player#attack damps the movement and clears a sprint the client never
     * reported. A start with a server velocity or an explosion needs a sprint the client could have started.
     */
    public int getMostAttackSlows(PredVector start) {
        boolean unreported =
                unreportedSprintHit && keys.forward() && (sprintAllowed || start.packetModifiersLength() == 0);
        return maxAttackSlow == 0 && unreported ? 1 : maxAttackSlow;
    }

    /**
     * The controller's sprint flag when Camel#getRiddenSpeed reads it. Minecraft#tick handles the attack key before
     * the level tick, so Player#causeExtraKnockback's setSprinting(false) holds through the camel's travel; the
     * passenger's LocalPlayer#aiStep then re-sprints before sendIsSprintingIfNeeded, so no STOP_SPRINTING is sent.
     */
    public DesyncStatus getCamelRiderSprinting(CultPlayer player) {
        if (player.vehicleData.camelSprintingState == SprintingState.STOPPED
                || minAttackSlow > 0) {
            return DesyncStatus.FALSE;
        }
        return maxAttackSlow > 0 ? DesyncStatus.UNKNOWN : DesyncStatus.TRUE;
    }

    private double getPlayerMovementSpeed(CultPlayer player) {
        return getPlayerMovementSpeed(
                player,
                vehicle instanceof PacketEntityCamel
                        && getCamelRiderSprinting(player).determineOptimistically());
    }

    private double getPlayerMovementSpeed(CultPlayer player, boolean riderSprinting) {
        if (vehicle == null) {
            return entities.getPlayerMovementSpeed();
        }
        if (vehicle instanceof PacketEntityCamel camel) {
            final double sprintBonus = riderSprinting && camel.dashCooldown == 0 ? 0.1 : 0;
            return camel.movementSpeedAttribute + sprintBonus;
        }

        if (vehicle instanceof PacketEntityHorse) {
            return ((PacketEntityHorse) vehicle).movementSpeedAttribute;
        }
        if (vehicle instanceof PacketEntityNautilus nautilus) {
            boolean water = worldData != null && worldData.getInWater().determineOptimistically();
            return (water ? 0.0325F : 0.02F) * nautilus.movementSpeedAttribute;
        }
        // Must be rideable?
        if (vehicle instanceof PacketEntityRideable) {
            PacketEntityRideable rideable = (PacketEntityRideable) vehicle;
            double speed = rideable.movementSpeedAttribute;
            if (vehicle.type == EntityTypeIds.PIG) {
                speed *= 0.225D;
            } else if (vehicle instanceof PacketEntityStrider strider) {
                boolean suffocating = isMountedStriderSuffocating(player);
                if (!player.isBedrockMovement()) speed = strider.movementSpeed(suffocating);
                speed *= suffocating ? 0.35F : 0.55F;
            }
            return (float) (speed * rideable.boost.factor(player.getClientVersion()));
        }
        return 0; // ??? I guess riding a weird vehicle?
    }

    private boolean isMountedStriderSuffocating(CultPlayer player) {
        // MCP-Reborn Strider#tick recomputes this local state from the root
        // strider's exact start-of-tick position via blockPosition(),
        // getBlockStateOnLegacy(), and getFluidHeight(FluidTags.LAVA) before
        // super.tick() reaches LivingEntity#travelRidden/getRiddenSpeed.
        BlockPos blockPos =
                new BlockPos((int) Math.floor(start.x), (int) Math.floor(start.y), (int) Math.floor(start.z));
        int currentBlock = player.compensatedWorld.getBlockStateIdAt(blockPos);
        int legacyBlock = BlockProperties.getOnPos(player, lastTickMainSupportingBlockData, start);
        boolean warm = BlockTags.STRIDER_WARM_BLOCKS.test(currentBlock)
                || BlockTags.STRIDER_WARM_BLOCKS.test(legacyBlock)
                || touchedLavaBeforeTick(player, blockPos);
        return !warm;
    }

    private boolean touchedLavaBeforeTick(CultPlayer player, BlockPos at) {
        if (player.isBedrockMovement()) return player.compensatedWorld.getLavaFluidLevelAt(at) > 0.0D;
        if (!striderInLavaBeforeTick.isDesync()) return striderInLavaBeforeTick.determinePessimistically();
        return ClientFluidQueries.depth(player, getFromActualPose(), FluidTags.LAVA) > 0.0D;
    }

    public boolean isBedrockTeleportTick() {
        return bedrockTeleport != null;
    }

    /**
     * Every field but the engine handles and the per-tick caches, as the Cult Log prints them. A new field belongs here
     * too; CultLogContentTest checks.
     */
    @Override
    public void appendTo(DebugText.Builder sb) {
        sb.append("SimulationContext(itemUse=").append(itemUse);
        sb.append(", riderInputItemUse=").append(riderInputItemUse);
        sb.append(", riderInputSlow=").append(riderInputSlow);
        sb.append(", serverUseTracked=").append(serverUseTracked);
        sb.append(", start=").append(start);
        sb.append(", end=").append(end);
        sb.append(", target=").append(target);
        sb.append(", vehicle=").append(vehicle);
        sb.append(", xRot=").append(xRot);
        sb.append(", lastXRot=").append(lastXRot);
        sb.append(", yRot=").append(yRot);
        sb.append(", lastYRot=").append(lastYRot);
        sb.append(", onGround=").append(onGround);
        sb.append(", sneaking=").append(sneaking);
        sb.append(", lastSneaking=").append(lastSneaking);
        sb.append(", gliding=").append(gliding);
        sb.append(", jumpAmplifier=").append(jumpAmplifier);
        sb.append(", slowFallingAmplifier=").append(slowFallingAmplifier);
        sb.append(", striderInLavaBeforeTick=").append(striderInLavaBeforeTick);
        sb.append(", levitationAmplifier=").append(levitationAmplifier);
        sb.append(", depthStriderLevel=").append(depthStriderLevel);
        sb.append(", swiftSneakLevel=").append(swiftSneakLevel);
        sb.append(", isSprinting=").append(isSprinting);
        sb.append(", sprintModifier=").append(sprintModifier);
        appendSpeeds(sb.append(", groundMoveRelativeSpeeds="), groundMoveRelativeSpeeds);
        sb.append(", pistonShoveBeforeTravel=").append(pistonShoveBeforeTravel);
        sb.append(", movementEfficiency=").append(movementEfficiency);
        sb.append(", waterMovementEfficiency=").append(waterMovementEfficiency);
        sb.append(", minAttackSlow=").append(minAttackSlow);
        sb.append(", maxAttackSlow=").append(maxAttackSlow);
        sb.append(", worldData=").append(worldData);
        sb.append(", riptideLevel=").append(riptideLevel);
        sb.append(", riptideReleaseCertain=").append(riptideReleaseCertain);
        sb.append(", riptideGroundLift=").append(riptideGroundLift);
        sb.append(", riptideLiftStuck=").append(riptideLiftStuck);
        sb.append(", spinRebound=").append(spinRebound);
        sb.append(", lastTickSkip=").append(lastTickSkip);
        sb.append(", isTestingPointThree=").append(isTestingPointThree);
        sb.append(", confirmedSelfMotion=").append(confirmedSelfMotion);
        sb.append(", lastStuckSpeed=").append(lastStuckSpeed);
        sb.append(", horseInputs=").append(horseInputs);
        sb.append(", boatInputs=").append(boatInputs);
        sb.append(", keys=").append(keys);
        sb.append(", unreportedSprintHit=").append(unreportedSprintHit);
        sb.append(", sprintAllowed=").append(sprintAllowed);
        sb.append(", lastTickMainSupportingBlockData=").append(lastTickMainSupportingBlockData);
        sb.append(", pose=").append(pose);
        sb.append(", scale=").append(scale);
        sb.append(", gravity=").append(gravity);
        sb.append(", poseMayBeOutOfSwim=").append(poseMayBeOutOfSwim);
        sb.append(", poseOutOfSwim=").append(poseOutOfSwim);
        sb.append(", rootClientVelocityAtPrediction=").append(rootClientVelocityAtPrediction);
        sb.append(", normalizedRootClientVelocityAtPrediction=").append(normalizedRootClientVelocityAtPrediction);
        sb.append(", rootClientVelocityPendingAtPrediction=").append(rootClientVelocityPendingAtPrediction);
        sb.append(", requiredCurrentMoveStuckSpeed=").append(requiredCurrentMoveStuckSpeed);
        sb.append(", boatEntryBlocked=").append(boatEntryBlocked);
        sb.append(", noPhysics=").append(noPhysics);
        sb.append(", profileCarry=").append(profileCarry);
        sb.append(", authoredInput=").append(authoredInput);
        sb.append(", bedrockInput=").append(bedrockInput);
        sb.append(", bedrockVersion=").append(bedrockVersion);
        sb.append(", bedrockInputTick=").append(bedrockInputTick);
        sb.append(", hasTrustedAuthoredInput=").append(hasTrustedAuthoredInput);
        sb.append(", bedrockTeleport=").append(bedrockTeleport);
        sb.append(')');
    }

    /** {@link java.util.Arrays#deepToString} of the speeds. */
    private static void appendSpeeds(DebugText.Builder sb, float[][] speeds) {
        if (speeds == null) {
            sb.append("null");
            return;
        }
        sb.append('[');
        for (int i = 0; i < speeds.length; i++) {
            if (i > 0) sb.append(", ");
            float[] row = speeds[i];
            if (row == null) {
                sb.append("null");
                continue;
            }
            sb.append('[');
            for (int j = 0; j < row.length; j++) {
                if (j > 0) sb.append(", ");
                sb.append(row[j]);
            }
            sb.append(']');
        }
        sb.append(']');
    }

    @Override
    public String toString() {
        return DebugText.print(this);
    }

    public record HardCollidingEntityCollision(SimpleCollisionBox box, boolean boatLike, boolean minecartLike) {}
}
