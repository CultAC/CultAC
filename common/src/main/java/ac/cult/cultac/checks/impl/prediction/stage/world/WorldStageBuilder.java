package ac.cult.cultac.checks.impl.prediction.stage.world;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.SimulationContext.HardCollidingEntityCollision;
import ac.cult.cultac.checks.impl.prediction.runner.PredictionScratch;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.CarriedPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPush;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ExternalMovementUncertainty;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Riptide;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.ClientClassification;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import ac.cult.cultac.utils.data.*;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityArmorStand;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.data.packetentity.RiderInterpolation;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.latency.CompensatedWorldPistons;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.ClientShapeBoxes;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.FluidTypeFlowing;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import ac.cult.cultac.utils.nmsutil.RiptideUtil;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntPredicate;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.jetbrains.annotations.Nullable;

public class WorldStageBuilder {
    /** The ticks a swim that only Forge 26.1 holds may last, more than most round trips. */
    private static final int FORGE_DRY_SWIM_TICKS = 10;

    private static final BlockRegistry BLOCKS = DataTables.defaults().registry();
    private static final Direction[] HORIZONTAL_ESCAPES = {
        Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH
    };
    private static final List<Direction.Axis> Y_Z_X = List.of(Direction.Axis.Y, Direction.Axis.Z, Direction.Axis.X);
    private static final List<Direction.Axis> Y_X_Z = List.of(Direction.Axis.Y, Direction.Axis.X, Direction.Axis.Z);
    /** Never written: StuckEdgeData has no mutating caller. */
    private static final StuckEdgeData NOT_ON_EDGE = new StuckEdgeData(false, false, false, false, false, false);
    /** Never written: BubbleColumnData has no mutating caller. */
    private static final BubbleColumnData NO_BUBBLE_COLUMN = new BubbleColumnData(0, 0, 0, 0);
    private static final IntPredicate IS_BUBBLE_COLUMN = state -> BlockIds.is(state, BlockIds.BUBBLE_COLUMN);

    private final SupportScan supportScan = new SupportScan();
    // Box scratch: each holds a box for one query on the owning player's thread and is never stored or returned.
    private final SimpleCollisionBox minFluidBox = new SimpleCollisionBox();
    private final SimpleCollisionBox maxFluidBox = new SimpleCollisionBox();
    private final SimpleCollisionBox extentBox = new SimpleCollisionBox();
    private final SimpleCollisionBox poseFluidBox = new SimpleCollisionBox();
    /** A vehicle's travel in one tick at most, with the two boxes. */
    private static final double RIDER_SEARCH = 6.0D;

    private final SimpleCollisionBox sweepFromBox = new SimpleCollisionBox();
    private final SimpleCollisionBox sweepToBox = new SimpleCollisionBox();
    private final SimpleCollisionBox sweptBox = new SimpleCollisionBox();
    private final SimpleCollisionBox portalReachBox = new SimpleCollisionBox();
    private final SimpleCollisionBox pusherContactBox = new SimpleCollisionBox();
    private final SimpleCollisionBox entityBoundsBox = new SimpleCollisionBox();
    private final SimpleCollisionBox entityScratchBox = new SimpleCollisionBox();
    private final SimpleCollisionBox spinStartBox = new SimpleCollisionBox();
    private final SimpleCollisionBox spinSweepBox = new SimpleCollisionBox();
    private final SimpleCollisionBox spinExtentBox = new SimpleCollisionBox();
    // One computeBubbleColumns call's sweep and counts, which bubbleColumnVisitor reads and writes.
    private final Collisions.StatePredicate bubbleColumnVisitor = this::visitBubbleColumn;
    private CultPlayer bubblePlayer;
    private SimpleCollisionBox bubbleFromBox, bubbleToBox;
    private boolean bubbleLongMove;
    private @Nullable LongOpenHashSet bubbleVisited;
    private int bubblePushUpwards, bubblePushDownwards, bubbleAirUpwards, bubbleAirDownwards;
    private int collidingTickingBeforePlayer;
    private int pushingTickingAfterPlayer;
    private int ridersTickingAfterPlayer;
    private SimpleCollisionBox pushesBeforePlayer;
    private SimpleCollisionBox riderPushesAfterPlayer;
    private int closestSpaceStepX;
    private int closestSpaceStepZ;
    private int closestSpaceEscapes;
    private double closestSpaceMinY;
    private double closestSpaceMaxY;

    public WorldData generateWorldData(
            CultPlayer player,
            SimulationContext simulationContext,
            PredictionResult lastPrediction,
            DesyncStatus lastOnGround) {
        Vec3 to = simulationContext.getEnd();
        Vec3 start = simulationContext.getStart();
        Vec3 from = simulationContext.getTravelStart();
        double deltaX = to.x - start.x;
        double deltaZ = to.z - start.z;

        // -0.001 is mojang's magic value, not ours.
        double expandAmount = 0.001;
        double shoveX = from.x - start.x;
        double shoveY = from.y - start.y;
        double shoveZ = from.z - start.z;
        SimpleCollisionBox minFluid = simulationContext
                .getFromMinimumExtent(minFluidBox)
                .offset(shoveX, shoveY, shoveZ)
                .expand(-expandAmount);
        SimpleCollisionBox maxFluid = simulationContext
                .getFromMaximumExtent(maxFluidBox)
                .offset(shoveX, shoveY, shoveZ)
                .expand(-expandAmount);

        double minFluidReferenceY = simulationContext.getFromMinimumExtent(extentBox).minY + shoveY;
        double maxFluidReferenceY = simulationContext.getVehicle() != null
                ? minFluidReferenceY
                : simulationContext.getFromMaximumExtent(extentBox).minY + shoveY;

        FluidState minFluidState = getFluidState(player, minFluid, minFluidReferenceY);
        // Vehicles have the same thing as the fluid state as before.
        FluidState maxFluidState = simulationContext.getVehicle() != null
                ? minFluidState
                : getFluidState(player, maxFluid, maxFluidReferenceY);

        DesyncStatus isInWater = DesyncStatus.fromBooleans(minFluidState.isInWater(), maxFluidState.isInWater());
        DesyncStatus isInLava = DesyncStatus.fromBooleans(minFluidState.isInLava(), maxFluidState.isInLava());
        DesyncStatus touchingLava = isInLava;
        DesyncStatus isInFlowingFluid =
                DesyncStatus.fromBooleans(minFluidState.isInFlowingFluid(), maxFluidState.isInFlowingFluid());

        boolean poseBandOnly = isInWater == DesyncStatus.UNKNOWN && player.packetStateData.riptideLevel <= 0;
        if (minFluidState.isWaterTimingUncertain() || maxFluidState.isWaterTimingUncertain()) {
            isInFlowingFluid = DesyncStatus.UNKNOWN;
        }
        if (minFluidState.leavesInWaterOpen() || maxFluidState.leavesInWaterOpen()) {
            poseBandOnly = player.packetStateData.riptideLevel <= 0
                    && !minFluidState.isWaterUntimed()
                    && !maxFluidState.isWaterUntimed();
            isInWater = poseInSettledWater(player, simulationContext) ? DesyncStatus.TRUE : DesyncStatus.UNKNOWN;
        }
        if (minFluidState.isLavaTimingUncertain() || maxFluidState.isLavaTimingUncertain()) {
            isInLava = DesyncStatus.UNKNOWN;
            touchingLava = DesyncStatus.UNKNOWN;
            isInFlowingFluid = DesyncStatus.UNKNOWN;
        }

        DesyncStatus waterAtStart = isInWater;
        if (player.packetStateData.riptideLevel > 0) {
            isInWater = DesyncStatus.UNKNOWN;
            isInLava = DesyncStatus.UNKNOWN;
            isInFlowingFluid = DesyncStatus.UNKNOWN;
        }

        boolean canFluidHop = false;

        if (lastPrediction != null) {
            WorldData oldWorldData = lastPrediction.getSimulationContext().getWorldData();
            boolean wasInWaterOrLava = oldWorldData.getInWater().determineOptimistically()
                    || oldWorldData.getInLava().determineOptimistically();
            boolean didCollide = lastPrediction.getCollideAxisData().couldCollideHorizontally();
            canFluidHop = wasInWaterOrLava
                    && didCollide
                    && (simulationContext.getVehicle() == null
                            || !ac.cult.cultac.utils.nmsutil.EntityTypeUtil.isBoat(
                                    simulationContext.getVehicle().type));
        }

        // MCP-Reborn Entity#baseTick refreshes wasTouchingWater/fluid heights
        // before travel, and LivingEntity#floatInWaterWhileRidden later reads
        // that cached state inside the same tick. Keep the current tick's
        // pre-move deep-water state so the next tick can carry the exact +0.04.
        DesyncStatus riddenFloat = ClientFluidQueries.floatWhileRidden(
                player,
                simulationContext,
                minFluidState.isInWater(),
                minFluidState.getMaxWaterHeight(),
                minFluidState.isWaterTimingUncertain());
        boolean canFloatWhileRidden = riddenFloat.determinePessimistically();
        boolean couldFloatWhileRidden = riddenFloat.determineOptimistically();

        // LivingEntity#travelFallFlying samples the starting block, before movement.
        DesyncStatus climbingAtStart = sampleClimbingAtStart(player, simulationContext);

        DesyncStatus climbing = DesyncStatus.fromBoolean(Collisions.onClimbable(player, to.x, to.y, to.z));

        int toState = player.compensatedWorld.getBlockStateIdAt(BlockPos.containing(to.x, to.y, to.z));
        // LivingEntity#handleRelativeFrictionAndCalculateMovement climbs on Entity#wasInPowderSnow, the contact the
        // previous tick's Entity#applyEffectsFromBlocks found in the blocks it held then.
        boolean wasInPowderSnow = lastPrediction != null
                && lastPrediction.getSimulationContext().getWorldData().isInPowderSnow();
        if ((BlockIds.is(toState, BlockIds.POWDER_SNOW) || wasInPowderSnow)
                && player.getInventory().getBoots().getItem()
                        == ac.cult.cultac.utils.inventory.ItemTypes.LEATHER_BOOTS) {
            climbing = DesyncStatus.UNKNOWN;
        }

        // Pigs, striders and nautiluses keep LivingEntity#onClimbable; AbstractHorse and HappyGhast return false
        if (simulationContext.getVehicle() != null
                && !(simulationContext.getVehicle() instanceof PacketEntityStrider
                        || simulationContext.getVehicle() instanceof PacketEntityNautilus
                        || simulationContext.getVehicle().type == EntityTypeIds.PIG)) {
            climbingAtStart = DesyncStatus.FALSE;
            climbing = DesyncStatus.FALSE;
        }
        // Player#onClimbable is false in flight. LivingEntity#handleRelativeFrictionAndCalculateMovement climbs out of
        // powder snow without asking it.
        if (player.isFlying && simulationContext.getVehicle() == null && !player.isBedrockMovement()) {
            climbingAtStart = DesyncStatus.FALSE;
            if (climbing == DesyncStatus.TRUE) climbing = DesyncStatus.FALSE;
        }

        MainSupportingBlockData mainSupportingBlockData = findMainSupportingBlockPos(
                player,
                player.checkManager.getSimulationProcessor().lastTickSupport(lastPrediction),
                deltaX,
                deltaZ,
                simulationContext.getToMaxPose(),
                player.onGround);

        boolean isSuffocating = mightBeSuffocating(player, simulationContext);
        int numColliding = getNumEntitiesCollidingWith(player, simulationContext);
        SpinTarget spinTarget = spinTarget(player, simulationContext);
        CarriedPush carriedPush = player.checkManager.getSimulationProcessor().getCarriedPush();
        SimulationProcessor.RiderPushes riderPushes =
                simulationContext.getVehicle() != null || carriedPush.isZero()
                        ? null
                        : player.checkManager.getSimulationProcessor().getRiderPushes();
        int numCarriedPushing = riderPushes != null
                ? riderPushes.pushers()
                : pushersFromLastTick(simulationContext, lastPrediction, !carriedPush.isZero());
        boolean pushable =
                player.isBedrockMovement() || !simulationContext.getEntities().selfCertainlyUnpushable();
        int numPushing = (pushable ? collidingTickingBeforePlayer : 0) + numCarriedPushing;
        SimpleCollisionBox entityPushes = pushable ? pushesBeforePlayer : null;
        if (numCarriedPushing > 0) {
            entityPushes = sum(
                    entityPushes,
                    riderPushes != null
                            ? riderPushes.pushes()
                            : lastPrediction
                                    .getSimulationContext()
                                    .getWorldData()
                                    .getEntityPushesAfterPlayer());
        }
        int onBlock = BlockProperties.getOnPos(player, mainSupportingBlockData, to);

        SimpleCollisionBox minExtent = simulationContext.getFromMinimumExtent(extentBox);
        StuckEdgeData stuckEdgeData = couldBeOnStuckEdge(
                player, simulationContext.getTarget(), lastOnGround.determineOptimistically(), minExtent);
        // If the player isn't in water, then they aren't in a bubble column
        final BubbleColumnData bubble = computeBubbleColumns(player, to, simulationContext);

        PistonPushes push = player.compensatedWorld.tickPlayerInPistonPushingArea(
                simulationContext,
                lastOnGround.determineOptimistically(),
                lastPrediction == null
                        ? null
                        : lastPrediction.getSimulationContext().getWorldData().getPistonPushes());
        // Java 1.21.2+ sends tick-end after the block-entity pass. Its piston,
        // shulker and recent world state already advance in CheckManager at that
        // boundary, including idle ticks; prediction must not advance them again.
        StuckSpeedData stuckSpeedData = calculateStuckSpeed(player, simulationContext, push);

        // Entity#baseTick samples the eye at the movement start, at the pose Player#updatePlayerPose left last tick.
        boolean eyeInWater = eyeInWater(player, simulationContext, player.pose, extentBox);
        // LocalPlayer#isUnderWater is the eye Player#updateIsUnderwater read before this tick's Entity#baseTick, as the
        // last tick left it.
        boolean underwater = player.checkManager.getSimulationProcessor().lastTickLeftEyeInWater(lastPrediction);
        boolean eyeOpen = eyeOpenOutOfSwim(player, simulationContext, eyeInWater);
        boolean underwaterOpen = player.checkManager.getSimulationProcessor().lastTickLeftEyeOpen(lastPrediction);
        // From 26.4 a swim starts on isEyeInFluid, the eye this Entity#baseTick just sampled, where LocalPlayer's
        // isUnderWater is the eye the previous one left.
        boolean startsOnSampledEye =
                !player.isBedrockMovement() && simulationContext.getVersion().isNewerThanOrEquals(ClientVersion.V_26_4);
        boolean swimStartEye = startsOnSampledEye ? eyeInWater || eyeOpen : underwater;
        boolean swimHeld = player.swimState.swimming() && player.gamemode != GameMode.SPECTATOR;
        DesyncStatus waterAtRelease =
                swimHeld && !player.isBedrockMovement() && player.packetStateData.riptideLevel > 0
                        ? waterAtStart
                        : null;
        DesyncStatus swimWater =
                waterAtRelease == null ? isInWater : waterAfterRelease(player, from, waterAtRelease, lastOnGround);
        boolean swimStart =
                !swimHeld && swimStartEye && player.compensatedWorld.getWaterFluidLevelAt(from.x, from.y, from.z) > 0;
        boolean loaderSwimStart = swimStart;
        if (!swimHeld
                && player.sprintState.flagBeforeAiStep()
                && (swimStartEye || eyeInWater || eyeOpen)
                && !player.isBedrockMovement()) {
            // The Entity#updateSwimming of Forge and NeoForge asks canStartSwimming, the eye this Entity#baseTick just
            // sampled, and no water at the feet. Forge keeps LocalPlayer#isUnderWater beside it.
            ClientClassification.Type brand = ClientClassification.brandType(player.getBrand());
            if (brand == ClientClassification.Type.FORGE) loaderSwimStart = true;
            else if (brand == ClientClassification.Type.NEOFORGE) loaderSwimStart = eyeInWater || eyeOpen && !swimStart;
        }
        boolean swimStays = swimHeld && swimInWater(player, simulationContext, swimWater, poseBandOnly);
        // The isInFluidType(BiPredicate) of Forge 26.1 and 26.1.1 asks no height, so their Entity#updateSwimming keeps a
        // sprinter's swim out of the water until the server's flag ends it, about a round trip later.
        boolean loaderSwimStays = swimHeld
                && !swimStays
                && player.swimState.ticksOutOfWater() < FORGE_DRY_SWIM_TICKS
                && simulationContext.getVersion() == ClientVersion.V_26_1
                && ClientClassification.brandType(player.getBrand()) == ClientClassification.Type.FORGE;
        // Entity#updateSwimming runs in Entity#baseTick, before LocalPlayer#aiStep updates the sprint and flying
        // flags; Player#updateSwimming clears it while flying, which only a flight kept since last tick proves.
        boolean swimming = simulationContext.getVehicle() == null
                && !(player.isFlying && player.swimState.flewLastTick())
                && player.sprintState.flagBeforeAiStep()
                && (swimStays || loaderSwimStays || swimStart || loaderSwimStart);
        // A swim kept only on an open Entity#isInWater, or on a sprint flag this tick's Player#causeExtraKnockback may
        // have cleared, may have ended in the client's Entity#updateSwimming. An eye that only one of two poses holds
        // in water may start none, and a brand proves no mod loader.
        boolean swimEndOpen = swimming
                && (!player.sprintState.flagBeforeAiStepKnown()
                        || loaderSwimStays
                        || !swimHeld
                                && (swimStart != loaderSwimStart || (startsOnSampledEye ? eyeOpen : underwaterOpen))
                        || swimHeld
                                && swimWater == DesyncStatus.UNKNOWN
                                && (!poseBoxDecidesSwim(player, simulationContext, poseBandOnly)
                                        || poseMayHoldSwim(player, from) && !swimsIn(player, from, player.pose)));
        // A client out of the swim starts a new one only with its eye in water.
        boolean swimStartCertain = swimStartEye
                && !(startsOnSampledEye ? eyeOpen : underwaterOpen)
                && player.compensatedWorld.getWaterFluidLevelAt(from.x, from.y, from.z) > 0;
        // LocalPlayer#aiStep stops the sprint of a client in water with a dry LocalPlayer#isUnderWater and no swim.
        WorldData lastWorld = lastPrediction == null
                ? null
                : lastPrediction.getSimulationContext().getWorldData();
        boolean sprintProvesSwim = lastWorld != null
                && !player.swimState.flewLastTick()
                && (lastWorld.getDryTicksOutOfSwim() > 1
                        || lastWorld.getInWater().determinePessimistically() && !lastWorld.isUnderwater());
        boolean swimMayHaveEnded = swimEndOpen
                || swimming
                        && player.swimState.mayHaveEnded()
                        && !player.swimState.swumByServer()
                        && !swimStartCertain
                        && !sprintProvesSwim;
        int dryTicksOutOfSwim = 0;
        if (swimMayHaveEnded && !swimEndOpen && !player.isFlying) {
            if (lastWorld != null && lastWorld.getDryTicksOutOfSwim() == 1 && isInWater == DesyncStatus.TRUE) {
                dryTicksOutOfSwim = 2;
            } else if (simulationContext.getPoseOutOfSwim() != null && eyeInWater == eyeOpen) {
                dryTicksOutOfSwim = 1;
            }
        }
        // Portal contact uses the swept inside-block volume.
        player.intersectedWithNetherPortal = player.isBedrockMovement()
                ? Collisions.hasState(
                        player,
                        simulationContext
                                .getFromMinimumExtent(sweepFromBox)
                                .union(simulationContext.getToMinimumExtent(sweepToBox)),
                        block -> BlockIds.is(block, BlockIds.NETHER_PORTAL),
                        (block, pos) -> true)
                : javaNetherPortalContact(player, simulationContext);

        DesyncStatus honeySlide = isSlidingDown(player, simulationContext);
        // MCP-Reborn Entity#checkSupportingBlock stores mainSupportingBlockPos
        // during the previous Entity#move. The next tick's
        // Entity#getBlockJumpFactor reads that stored support position through
        // getBlockPosBelowThatAffectsMyMovement(), so use this context's
        // previous-tick support data rather than the previous context's older
        // support snapshot.
        DesyncStatus onHoney = DesyncStatus.fromBoolean(
                BlockProperties.onHoneyBlock(player, simulationContext.getLastTickMainSupportingBlockData(), from));

        DesyncStatus desyncLastOnGround = lastOnGround;

        Boolean groundAfterShove = push.onGroundAfterShoveBeforeTravel();
        if (simulationContext.isRiptideReleaseCertain()) {
            // Entity#move of TridentItem#releaseUsing's upward lift leaves onGround false before LivingEntity#aiStep.
            desyncLastOnGround = DesyncStatus.FALSE;
        } else if (groundAfterShove != null) {
            desyncLastOnGround = DesyncStatus.fromBoolean(groundAfterShove);
        } else if (!push.getPush().isEmpty() && !ExternalMovementUncertainty.pushesFollowTravel(player, push)) {
            desyncLastOnGround = ExternalMovementUncertainty.groundAfterPush(
                    player, simulationContext, lastOnGround, push.getPush());
        }
        if (simulationContext.getVehicle() != null
                && !desyncLastOnGround.determineOptimistically()
                && simulationContext.getLastTickMainSupportingBlockData().isOnGround()) {
            // Entity#setOnGroundWithMovement updates mainSupportingBlockPos only
            // from an on-ground move. For mounted roots, packet-handler vehicle
            // teleports and echoes can leave Cult's boolean boundary stale while
            // the stored support snapshot still proves the next ridden travel
            // can read grounded friction.
            desyncLastOnGround = DesyncStatus.UNKNOWN;
        }

        SimpleCollisionBox fishingRodPulls = findFishingRodPullsBox(player, simulationContext.getVehicle());

        // Negative jump boost breaks onGround optimization
        boolean hasNegativeJumpBoost =
                player.compensatedEntities.getPotionLevelForPlayer(MovementEffect.JUMP_BOOST) != null
                        && player.compensatedEntities.getPotionLevelForPlayer(MovementEffect.JUMP_BOOST) < 0;
        boolean canJump = desyncLastOnGround.determineOptimistically()
                && (!simulationContext.isOnGround()
                        || hasNegativeJumpBoost
                        || canGroundJumpInShallowFluid(player, simulationContext, minFluidState, maxFluidState))
                && (simulationContext.getVehicle() == null
                        || simulationContext.getVehicle() instanceof PacketEntityHorse);

        return new WorldData(
                desyncLastOnGround,
                isInWater,
                isInLava,
                touchingLava,
                isInFlowingFluid,
                isSuffocating,
                closestSpaceStepX,
                closestSpaceStepZ,
                closestSpaceEscapes,
                canJump,
                canFluidHop,
                canFloatWhileRidden,
                couldFloatWhileRidden,
                climbingAtStart,
                climbing,
                numColliding,
                pushable ? pushingTickingAfterPlayer : 0,
                pushable ? ridersTickingAfterPlayer : 0,
                numPushing,
                numCarriedPushing,
                carriedPush,
                entityPushes,
                pushable ? riderPushesAfterPlayer : null,
                pushable ? riderPushesAfterPlayer : null,
                pushable,
                onBlock,
                stuckEdgeData,
                bubble,
                push,
                stuckSpeedData,
                honeySlide,
                onHoney,
                mainSupportingBlockData,
                fishingRodPulls,
                pushesWhileLoadingLevel(player, simulationContext),
                lastOnGround,
                eyeInWater,
                eyeInWater || eyeOpen,
                eyeOpen,
                underwater,
                swimming,
                swimMayHaveEnded,
                dryTicksOutOfSwim,
                waterAtRelease,
                simulationContext.getVehicle() != null && minFluidState.isInWater(),
                spinTarget != SpinTarget.NONE,
                spinTarget == SpinTarget.PLAYER,
                javaPowderSnowContact(player, simulationContext),
                isInWater == DesyncStatus.TRUE
                        && minFluidState.getMaxWaterHeight() > 0.4D
                        && maxFluidState.getMaxWaterHeight() > 0.4D,
                standsOnStartFluid(player, simulationContext));
    }

    /** Strider#canStandOnFluid accepts lava, flowing or still, also with the strider submerged in it. */
    private static boolean standsOnStartFluid(CultPlayer player, SimulationContext context) {
        if (player.isBedrockMovement() || !(context.getVehicle() instanceof PacketEntityStrider)) return false;
        Vec3 start = context.getStart();
        return ClientFluidQueries.is(
                player,
                ClientFluidQueries.fluidAt(player.compensatedWorld, BlockPos.containing(start.x, start.y, start.z)),
                FluidTags.LAVA);
    }

    /**
     * Whether Entity#checkInsideBlocks of this travel may meet powder snow, whose PowderSnowBlock#entityInside applies
     * InsideBlockEffectType.FREEZE for any living entity; its entity-inside shape is at most the full block.
     */
    private boolean javaPowderSnowContact(CultPlayer player, SimulationContext context) {
        if (player.isBedrockMovement() || context.getVehicle() != null || player.gamemode == GameMode.SPECTATOR)
            return false;
        SimpleCollisionBox from = context.getFromActualPose(sweepFromBox);
        SimpleCollisionBox to = context.getToActualPose(sweepToBox);
        Vec3 movement = context.getPacketMovement();
        return Collisions.hasState(
                player,
                portalReachBox.set(from).union(to),
                block -> BlockIds.is(block, BlockIds.POWDER_SNOW),
                (block, pos) -> Collisions.canFullBlockAffectInsideBlockMovement(from, to, movement, pos));
    }

    /**
     * Java portal contact: Entity#checkInsideBlocks replays the travel in the box of its pose, axis by axis in the
     * Direction#axisStepOrder of the move, and NetherPortalBlock keeps the full-block entity-inside shape, so a box
     * whose face only lies on a portal block's face meets none.
     */
    private boolean javaNetherPortalContact(CultPlayer player, SimulationContext context) {
        SimpleCollisionBox from = context.getFromActualPose(sweepFromBox);
        SimpleCollisionBox to = context.getToActualPose(sweepToBox);
        Vec3 movement = context.getPacketMovement();
        return Collisions.hasState(
                player,
                portalReachBox.set(from).union(to),
                block -> BlockIds.is(block, BlockIds.NETHER_PORTAL),
                (block, pos) -> Collisions.canFullBlockAffectInsideBlockMovement(from, to, movement, pos));
    }

    /**
     * Entity#updateSwimming keeps a swim on Entity#isInWater, which this Entity#baseTick read from the box of the pose
     * Player#updatePlayerPose left last tick. Where only the pose band or a block change the client made for its own
     * action leaves the in-water state open, that box decides.
     * A last tick that may have ended the swim leaves two poses, and the server's flag can swim either.
     * The pose box decides for 1.21.11 and from 26.3, whose Entity#getFluidInteractionBox is that box deflated 0.001.
     */
    private boolean swimInWater(
            CultPlayer player, SimulationContext context, DesyncStatus isInWater, boolean poseBandOnly) {
        if (!poseBoxDecidesSwim(player, context, poseBandOnly)) {
            return isInWater.determineOptimistically();
        }
        Vec3 from = context.getTravelStart();
        return swimsIn(player, from, player.pose) || poseMayHoldSwim(player, from);
    }

    /**
     * Whether the server's flag swims a client again whose last tick ended the swim the engine kept open, and the pose
     * that tick left is in water.
     */
    private boolean poseMayHoldSwim(CultPlayer player, Vec3 from) {
        Pose outOfSwim = player.swimState.poseOutOfSwim();
        return outOfSwim != null && player.swimState.swumByServer() && swimsIn(player, from, outOfSwim);
    }

    private boolean swimsIn(CultPlayer player, Vec3 from, Pose pose) {
        FluidState state = bodyFluid(player, from, pose);
        return state.isWaterUntimed() || state.isInWater();
    }

    /** Whether the box Entity#baseTick samples, that of the pose the player ended the last tick in, is in settled water. */
    private boolean poseInSettledWater(CultPlayer player, SimulationContext context) {
        return context.getVehicle() == null
                && !context.isPoseMayBeOutOfSwim()
                && samplesPoseBox(player, context.getVersion())
                && bodyFluid(player, context.getStart(), player.pose).isInSettledWater();
    }

    /** The fluid Entity#baseTick finds in the box of {@code pose} at {@code from}. */
    private FluidState bodyFluid(CultPlayer player, Vec3 from, Pose pose) {
        SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        poseFluidBox,
                        from.x,
                        from.y,
                        from.z,
                        pose.width * player.dimensionScale,
                        pose.height * player.dimensionScale)
                .expand(-0.001);
        return getFluidState(player, box, from.y);
    }

    /**
     * Entity#isInWater as the Entity#baseTick after a riptide release may sample it: {@code atRelease}, or for a spin
     * on the ground the box TridentItem#releaseUsing lifted. A spin off the ground pushes the client without moving it.
     * Contexts without the spin of an uncertain release are built before riptideReleaseCertain is set.
     */
    private DesyncStatus waterAfterRelease(
            CultPlayer player, Vec3 from, DesyncStatus atRelease, DesyncStatus lastOnGround) {
        if (!player.packetStateData.riptideReleaseCertain || !lastOnGround.determineOptimistically()) return atRelease;
        DesyncStatus water = lastOnGround.determinePessimistically() ? null : atRelease;
        SimpleCollisionBox start = GetBoundingBox.getPlayerBoundingBox(player, from.x, from.y, from.z);
        for (SimpleCollisionBox lifted : RiptideUtil.liftedBoxes(player, start)) {
            DesyncStatus there = waterAt(player, lifted);
            water = water == null || water == there ? there : DesyncStatus.UNKNOWN;
        }
        return water;
    }

    /**
     * Entity#isInWater as the Entity#baseTick after a riptide release sampled it for the client of the accepted move,
     * which says whether TridentItem#releaseUsing lifted it; null without a release that found a swimming player.
     */
    public DesyncStatus waterAfterRelease(CultPlayer player, PredictionResult accepted) {
        SimulationContext context = accepted.getSimulationContext();
        DesyncStatus atRelease = context.getWorldData().getWaterAtRelease();
        PredVector velocity = accepted.getInitialStartingVel();
        if (atRelease == null || velocity == null || !Riptide.lifted(context, velocity)) return atRelease;
        Vec3 from = context.getStart();
        return waterAt(
                player,
                GetBoundingBox.getPlayerBoundingBox(player, from.x, from.y, from.z)
                        .offset(0, context.getRiptideGroundLift(), 0));
    }

    private DesyncStatus waterAt(CultPlayer player, SimpleCollisionBox body) {
        FluidState fluid = getFluidState(player, body.expand(-0.001), body.minY);
        return fluid.leavesInWaterOpen() ? DesyncStatus.UNKNOWN : DesyncStatus.fromBoolean(fluid.isInWater());
    }

    private static boolean poseBoxDecidesSwim(CultPlayer player, SimulationContext context, boolean poseBandOnly) {
        return poseBandOnly && samplesPoseBox(player, context.getVersion());
    }

    private static boolean samplesPoseBox(CultPlayer player, ClientVersion version) {
        return !player.isBedrockMovement()
                && (version == ClientVersion.V_1_21_11 || version.isNewerThanOrEquals(ClientVersion.V_26_3));
    }

    // EntityFluidInteraction#update finds the eye only among the fluids inside Entity#getFluidInteractionBox.
    private static boolean eyeInWater(
            CultPlayer player, SimulationContext context, Pose pose, SimpleCollisionBox body) {
        Vec3 from = context.getTravelStart();
        if (context.getVehicle() != null) {
            if (player.isBedrockMovement()) {
                return ClientFluidQueries.eyesInWater(
                        player, context.getFromMinimumExtent(), from, from.y + pose.eyeHeight * player.dimensionScale);
            }
            return passengerEyeInWater(player);
        }
        return eyeInWater(player, from, pose, body);
    }

    /**
     * Entity#rideTick runs the passenger's Entity#baseTick where the previous Entity#positionRider seated it; on the
     * first ride tick that is where Entity#startRiding found it, standing.
     */
    public static boolean passengerEyeInWater(CultPlayer player) {
        Vec3 seat = player.compensatedEntities.lastRideTickSeat();
        Vec3 from = seat != null ? seat : new Vec3(player.x, player.y, player.z);
        return eyeInWater(player, from, seat != null ? player.pose : Pose.STANDING, new SimpleCollisionBox());
    }

    /**
     * The eye fluid {@code context}'s tick leaves with the player at {@code end}. In 26.1 to 26.3
     * LivingEntity#checkFallDamage samples it again after the move of a player its Entity#baseTick found out of water.
     */
    public boolean eyeInWaterAfterTravel(CultPlayer player, SimulationContext context, Vec3 end) {
        WorldData world = context.getWorldData();
        if (context.getVehicle() != null
                || world.isEyeInWater()
                || context.getVersion().isOlderThan(ClientVersion.V_26_1)
                || !context.getVersion().isOlderThanOrEquals(ClientVersion.V_26_3)
                || bodyFluid(player, context.getTravelStart(), context.getPose()).isInWater()) return world.isEyeInWater();
        return eyeInWater(player, end, context.getPose(), extentBox);
    }

    /**
     * Whether Entity#baseTick found another eye fluid in the pose the client may hold since its swim may have ended than
     * {@code tracked}, the one of the tracked pose.
     */
    private boolean eyeOpenOutOfSwim(CultPlayer player, SimulationContext context, boolean tracked) {
        Pose outOfSwim = context.getPoseOutOfSwim();
        return outOfSwim != null
                && context.getVehicle() == null
                && eyeInWater(player, context.getTravelStart(), outOfSwim, extentBox) != tracked;
    }

    private static boolean eyeInWater(CultPlayer player, Vec3 from, Pose pose, SimpleCollisionBox body) {
        GetBoundingBox.getBoundingBoxFromPosAndSize(
                body, from.x, from.y, from.z, pose.width * player.dimensionScale, pose.height * player.dimensionScale);
        return ClientFluidQueries.eyesInWater(player, body, from, from.y + pose.eyeHeight * player.dimensionScale);
    }

    private DesyncStatus sampleClimbingAtStart(CultPlayer player, SimulationContext context) {
        Vec3 position = context.getTravelStart();
        DesyncStatus climbingAtStart = DesyncStatus.fromBoolean(
                Collisions.onClimbable(player, position.x, position.y, position.z, context.isGliding()));
        return climbingAtStart;
    }

    private boolean canGroundJumpInShallowFluid(
            CultPlayer player,
            SimulationContext simulationContext,
            FluidState minFluidState,
            FluidState maxFluidState) {
        if (!simulationContext.isOnGround()) {
            return false;
        }

        // MCP-Reborn LivingEntity#aiStep calls jumpFromGround, not jumpInLiquid,
        // when this.onGround() is true and the current fluid height is at or
        // below Entity#getFluidJumpThreshold() (0.4 for normal players).
        // From 26.4 EntityFluidInteraction#getFluidsToJumpIn leaves the ground jump only where no touched fluid is
        // deeper than the threshold.
        boolean everyFluid =
                !player.isBedrockMovement() && simulationContext.getVersion().isNewerThanOrEquals(ClientVersion.V_26_4);
        return minFluidState.canGroundJumpFromFluid(everyFluid)
                || (simulationContext.getVehicle() == null && maxFluidState.canGroundJumpFromFluid(everyFluid));
    }

    @Data
    @AllArgsConstructor
    private static class FluidState {
        boolean inWater;
        boolean inLava;
        boolean inFlowingFluid;
        double maxWaterHeight;
        double maxLavaHeight;
        boolean waterTimingUncertain;
        boolean waterUntimed;
        boolean lavaTimingUncertain;
        /** Whether the box is in water of a block that did not change recently, below one that did not either. */
        boolean inSettledWater;

        /** Whether a recent water change leaves Entity#isInWater open: any one block's water in the box sets it. */
        private boolean leavesInWaterOpen() {
            return waterTimingUncertain && !inSettledWater;
        }

        /** Whether a shallow fluid leaves the ground jump; with {@code everyFluid}, only while no fluid is deep. */
        private boolean canGroundJumpFromFluid(boolean everyFluid) {
            boolean shallow = (inWater && maxWaterHeight > 0.0D && maxWaterHeight <= 0.4D)
                    || (inLava && maxLavaHeight > 0.0D && maxLavaHeight <= 0.4D);
            return shallow && !(everyFluid && (inWater && maxWaterHeight > 0.4D || inLava && maxLavaHeight > 0.4D));
        }
    }

    private FluidState getFluidState(CultPlayer player, SimpleCollisionBox box, double entityBoundingBoxMinY) {
        FluidState state = new FluidState(false, false, false, 0.0D, 0.0D, false, false, false, false);
        state.setWaterTimingUncertain(player.compensatedWorld.hasRecentClientWaterChanges(box));
        state.setWaterUntimed(
                state.isWaterTimingUncertain() && player.compensatedWorld.hasUntimedRecentClientWaterChanges(box));
        state.setLavaTimingUncertain(player.compensatedWorld.hasRecentClientLavaChanges(box));
        // Collisions#hasState visits floor(min) to floor(max) on each axis.
        if (!player.compensatedWorld.mayHaveFluid(
                (int) Math.floor(box.minX),
                (int) Math.floor(box.minY),
                (int) Math.floor(box.minZ),
                (int) Math.floor(box.maxX),
                (int) Math.floor(box.maxY),
                (int) Math.floor(box.maxZ))) return state;

        double depthMinY = ClientFluidQueries.usesLegacyFluidDepth(player) ? box.minY : entityBoundingBoxMinY;
        Collisions.hasState(player, box, (block, x, y, z) -> {
            ClientFluidQueries.Sample fluid = ClientFluidQueries.sample(player, block, x, y, z);
            if (!fluid.water() && !fluid.lava()) return false;
            BlockPos pos = new BlockPos(x, y, z);
            double fluidTop = ClientFluidQueries.fluidSurfaceY(player, y, fluid.height());
            boolean isInsideFluid = false;
            if (fluid.water()) {
                boolean status = calculateStatusForFluid(box, fluidTop, pos);
                state.setInWater(status || state.isInWater());
                if (status) {
                    state.setMaxWaterHeight(
                            Math.max(state.getMaxWaterHeight(), getFluidHeightAboveMinY(depthMinY, fluidTop)));
                    if (state.isWaterTimingUncertain()
                            && !state.isInSettledWater()
                            && !player.compensatedWorld.waterChangedRecently(pos)
                            && !player.compensatedWorld.waterChangedRecently(pos.above())) {
                        state.setInSettledWater(true);
                    }
                }
                isInsideFluid = status;
            }

            if (fluid.lava()) {
                boolean status = calculateStatusForFluid(box, fluidTop, pos);
                state.setInLava(status || state.isInLava());
                if (status) {
                    state.setMaxLavaHeight(
                            Math.max(state.getMaxLavaHeight(), getFluidHeightAboveMinY(depthMinY, fluidTop)));
                }
                isInsideFluid |= status;
            }

            // If the player isn't touching the fluid, then they aren't being pushed by the water
            if (!isInsideFluid) return false;

            Vector3dm flow = FluidTypeFlowing.getFlow(player, pos.getX(), pos.getY(), pos.getZ());
            if (flow.lengthSquared() > 0) {
                state.setInFlowingFluid(true);
            }
            return false;
        });

        if ((state.isInWater() || state.isInLava()) && player.compensatedWorld.mayMissFluidColumn(box)) {
            state.setWaterTimingUncertain(state.isWaterTimingUncertain() || state.isInWater());
            state.setWaterUntimed(state.isWaterUntimed() || state.isInWater());
            state.setInSettledWater(false);
            state.setLavaTimingUncertain(state.isLavaTimingUncertain() || state.isInLava());
        }
        return state;
    }

    private double getFluidHeightAboveMinY(double depthMinY, double fluidTop) {
        // MCP-Reborn EntityFluidInteraction#update measures tracker.height from entity.getBoundingBox().minY;
        // 1.21.2–1.21.11 Entity#updateFluidHeightAndDoFluidPushing measures it from the deflated box.
        return Math.max(0.0D, fluidTop - depthMinY);
    }

    private boolean mightBeSuffocating(CultPlayer player, SimulationContext context) {
        closestSpaceStepX = 0;
        closestSpaceStepZ = 0;
        closestSpaceEscapes = 0;
        if (player.compensatedEntities.getSelf().inVehicle()) return false;
        if (player.isBedrockMovement()) return false;
        // LocalPlayer#aiStep follows the last tick's Level#tickBlockEntities, whose shoves the client has not reported.
        Vec3 start = context.getStart();
        CompensatedWorldPistons pistons = player.compensatedWorld.pistons;
        Vec3 shove = pistons.unreportedMovement(start);
        if (shove == null) return pushedOutOfBlocks(player, context, start, 0.0D);
        boolean pushed = pushedOutOfBlocks(player, context, start.add(shove), shove.y);
        if (pistons.mayHaveMetEntity(start)) pushed |= pushedOutOfBlocks(player, context, start, 0.0D);
        return pushed;
    }

    /** The pushes out of a block for a box at {@code at}, {@code rise} above the reported one. */
    private boolean pushedOutOfBlocks(CultPlayer player, SimulationContext context, Vec3 at, double rise) {
        closestSpaceMinY = player.boundingBox.minY + rise;
        // TODO: Does 0.03 affect this and if so, how?
        float bbWidth = context.getPose().width * context.getScale();
        // A swim the last tick may have ended leaves the client in the taller box of its next pose.
        Pose outOfSwim = context.getPoseOutOfSwim();
        boolean pushed = outOfSwim != null
                && pushedOutOfBlocks(
                        player,
                        at,
                        bbWidth,
                        player.boundingBox.minY + outOfSwim.height * context.getScale() + rise);
        return pushedOutOfBlocks(player, at, bbWidth, player.boundingBox.maxY + rise) || pushed;
    }

    /** LocalPlayer#aiStep's four LocalPlayer#moveTowardsClosestSpace calls for a box that ends at {@code maxY}. */
    private boolean pushedOutOfBlocks(CultPlayer player, Vec3 from, float width, double maxY) {
        closestSpaceMaxY = maxY;
        boolean pushed = moveTowardsClosestSpace(player, from.x - width * 0.35D, from.z + width * 0.35D);
        pushed |= moveTowardsClosestSpace(player, from.x - width * 0.35D, from.z - width * 0.35D);
        pushed |= moveTowardsClosestSpace(player, from.x + width * 0.35D, from.z - width * 0.35D);
        pushed |= moveTowardsClosestSpace(player, from.x + width * 0.35D, from.z + width * 0.35D);
        return pushed;
    }

    /**
     * The horizontal direction that leaves the shapes the box overlaps, or null when nothing pushes it. Each axis
     * points away from their mean center, turns around when only the opposite corridor is free and is dropped when
     * neither is. A box centered on them leaves towards +x and +z. The boxes are in the float coordinates collision
     * uses, and a box no more than one float step inside a face only touches it.
     */
    public static Vec3 moveTowardsClosestSpaceBedrock(SimpleCollisionBox box, List<SimpleCollisionBox> shapes) {
        List<SimpleCollisionBox> surrounding = new ArrayList<>();
        SimpleCollisionBox search = box.copy().expand(1.0, 0.0, 1.0);
        float centerX = 0.0F;
        float centerZ = 0.0F;
        int overlaps = 0;
        for (SimpleCollisionBox shape : shapes) {
            if (!search.isIntersected(shape)) continue;
            if (overlapsPastContact(box, shape)) {
                centerX += (float) ((shape.minX + shape.maxX) * 0.5);
                centerZ += (float) ((shape.minZ + shape.maxZ) * 0.5);
                overlaps++;
            } else {
                surrounding.add(shape);
            }
        }
        if (overlaps == 0) return null;
        centerX *= 1.0F / overlaps;
        centerZ *= 1.0F / overlaps;
        float dx = (float) ((box.minX + box.maxX) * 0.5) - centerX;
        float dz = (float) ((box.minZ + box.maxZ) * 0.5) - centerZ;
        if (Math.abs(dx) < Math.ulp(1.0F) && Math.abs(dz) < Math.ulp(1.0F)) {
            dx = dz = 1.0F;
        }
        // Test escape corridors from the mean center of the overlapping shapes.
        // The shapes being escaped are excluded from the obstruction checks.
        // unlike java, anything with a collision box can push the player
        SimpleCollisionBox centered =
                box.copy().offset(centerX - (box.minX + box.maxX) * 0.5, 0.0, centerZ - (box.minZ + box.maxZ) * 0.5);
        float pushX = dx * freeCorridor(centered, surrounding, Math.signum(dx), 0.0F);
        float pushZ = dz * freeCorridor(centered, surrounding, 0.0F, Math.signum(dz));
        return pushX == 0.0F && pushZ == 0.0F ? null : new Vec3(pushX, 0.0, pushZ);
    }

    /**
     * Whether the box is more than one float step inside the shape through every face. A box carried from a reported
     * position can sit a step past a face it was left flush with, so an overlap that shallow is not one to leave.
     */
    private static boolean overlapsPastContact(SimpleCollisionBox box, SimpleCollisionBox shape) {
        return pastContact(shape.maxX - box.minX, shape.maxX)
                && pastContact(box.maxX - shape.minX, shape.minX)
                && pastContact(shape.maxY - box.minY, shape.maxY)
                && pastContact(box.maxY - shape.minY, shape.minY)
                && pastContact(shape.maxZ - box.minZ, shape.maxZ)
                && pastContact(box.maxZ - shape.minZ, shape.minZ);
    }

    private static boolean pastContact(double depth, double face) {
        return depth > Math.max(SimpleCollisionBox.COLLISION_EPSILON, Math.ulp((float) face));
    }

    /** 1 when the corridor along the direction is free, -1 when only the opposite one is, else 0. */
    private static float freeCorridor(
            SimpleCollisionBox centered, List<SimpleCollisionBox> surrounding, float x, float z) {
        if (x == 0.0F && z == 0.0F) return 0.0F;
        for (float side = 1.0F; side >= -1.0F; side -= 2.0F) {
            SimpleCollisionBox corridor = centered.copy().expandToCoordinate(x * side, 0.0, z * side);
            if (surrounding.stream().noneMatch(corridor::isIntersected)) return side;
        }
        return 0.0F;
    }

    // Does minY to maxY exist in a block?
    private boolean suffocatesAt(CultPlayer player, int x, int z) {
        SimpleCollisionBox axisAlignedBB = extentBox
                .set(x, closestSpaceMinY, z, x + 1.0, closestSpaceMaxY, z + 1.0, false)
                .expand(-1.0E-7);
        return Collisions.suffocatesAt(player, axisAlignedBB);
    }

    private boolean moveTowardsClosestSpace(CultPlayer player, double xPosition, double zPosition) {
        Direction direction = closestSpace(player, xPosition, zPosition);
        if (direction == null) return false;
        if (direction.getModX() != 0) {
            closestSpaceStepX = direction.getModX();
        } else {
            closestSpaceStepZ = direction.getModZ();
        }
        return true;
    }

    private Direction closestSpace(CultPlayer player, double xPosition, double zPosition) {
        int blockX = (int) Math.floor(xPosition);
        int blockZ = (int) Math.floor(zPosition);

        if (!this.suffocatesAt(player, blockX, blockZ)) {
            return null;
        }
        double relativeXMovement = xPosition - blockX;
        double relativeZMovement = zPosition - blockZ;
        Direction direction = null;
        double lowestValue = Double.MAX_VALUE;

        for (Direction direction2 : HORIZONTAL_ESCAPES) {
            double d6;
            double d7 = direction2 == Direction.WEST || direction2 == Direction.EAST
                    ? relativeXMovement
                    : relativeZMovement;
            d6 = direction2 == Direction.EAST || direction2 == Direction.SOUTH ? 1.0 - d7 : d7;
            // d7 and d6 flip the movement direction based on desired movement direction
            boolean doesSuffocate;
            switch (direction2) {
                case EAST:
                    doesSuffocate = this.suffocatesAt(player, blockX + 1, blockZ);
                    break;
                case WEST:
                    doesSuffocate = this.suffocatesAt(player, blockX - 1, blockZ);
                    break;
                case NORTH:
                    doesSuffocate = this.suffocatesAt(player, blockX, blockZ - 1);
                    break;
                default:
                case SOUTH:
                    doesSuffocate = this.suffocatesAt(player, blockX, blockZ + 1);
                    break;
            }

            if (doesSuffocate) continue;
            closestSpaceEscapes |= switch (direction2) {
                case WEST -> WorldData.ESCAPE_WEST;
                case EAST -> WorldData.ESCAPE_EAST;
                case NORTH -> WorldData.ESCAPE_NORTH;
                default -> WorldData.ESCAPE_SOUTH;
            };
            if (d6 >= lowestValue) continue;
            lowestValue = d6;
            direction = direction2;
        }
        return direction;
    }

    private boolean calculateStatusForFluid(SimpleCollisionBox box, double fluidTop, BlockPos fluidPos) {
        SimpleCollisionBox fluidCollision = new SimpleCollisionBox(fluidPos);
        fluidCollision.maxY = fluidTop;

        return box.isCollided(fluidCollision);
    }

    /** Contacts ticking after the player last tick, whose push lands in this travel on the axes a teleport kept. */
    private static int pushersFromLastTick(SimulationContext context, PredictionResult lastPrediction, boolean kept) {
        if (context.getVehicle() != null
                || lastPrediction == null
                || lastPrediction.getSimulationContext() == null
                || !kept) {
            return 0;
        }
        return lastPrediction.getSimulationContext().getWorldData().getNumCollidingTickingAfterPlayer();
    }

    private static SimpleCollisionBox pushesWhileLoadingLevel(CultPlayer player, SimulationContext context) {
        if (context.getVehicle() != null) return null;
        SimpleCollisionBox pushes = player.checkManager.getSimulationProcessor().getPushesWhileLoadingLevel();
        return pushes == null ? null : pushes.copy();
    }

    private int getNumEntitiesCollidingWith(CultPlayer player, SimulationContext context) {
        int numColliding = 0;
        collidingTickingBeforePlayer = 0;
        pushingTickingAfterPlayer = 0;
        ridersTickingAfterPlayer = 0;
        pushesBeforePlayer = null;
        riderPushesAfterPlayer = null;
        List<SimpleCollisionBox> entityCollisionBoxes = null;
        List<HardCollidingEntityCollision> hardCollidingEntityCollisions = null;

        // Players in vehicles do not have collisions
        if (context.getVehicle() == null) {
            SimpleCollisionBox sweep = playerSweep(context, context.getScale(), sweptBox, sweepToBox);
            SimpleCollisionBox playerBox = pusherContactBox(sweep, pusherContactBox);
            SimpleCollisionBox entityBounds = entityBoundsBox;
            SimpleCollisionBox entityScratch = entityScratchBox;
            CompensatedEntities entities = context.getEntities();
            PacketEntity rootOfSelf = entities.rootOfSelf();
            PacketEntity selfRidingRoot = entities.selfRidingRoot();
            PacketEntity serverVehicleRoot = entities.serverVehicleRoot();
            long playerTickOrder = entities.getSelf().getClientTickOrder();
            // PacketEntityReplication steps them ahead of the tick-end travel of a tick that sent no movement.
            boolean stepped = player.checkManager.isDispatchingTickEnd();

            List<PacketEntity> candidates = entities.pushOrCollideCandidates();
            for (int i = 0; i < candidates.size(); i++) {
                PacketEntity entity = candidates.get(i);
                boolean ticksBeforePlayer = entities.clientTickOrder(entity) < playerTickOrder;
                SimpleCollisionBox entityBox = collidingPusherBox(
                        player,
                        entities,
                        entity,
                        rootOfSelf,
                        selfRidingRoot,
                        serverVehicleRoot,
                        playerBox,
                        entityBounds,
                        entityScratch,
                        ticksBeforePlayer && !stepped);
                if (entityBox == null) continue;
                numColliding++;
                if (ticksBeforePlayer) {
                    if (pushesPlayer(entity, entityBox, sweep)) {
                        collidingTickingBeforePlayer++;
                        pushesBeforePlayer = addPush(player, entity, entityBox, context.getStart(), pushesBeforePlayer);
                    }
                } else {
                    if (pushesPlayer(entity, entityBox, sweep)) pushingTickingAfterPlayer++;
                    if (entities.isUntrackedRider(entity, selfRidingRoot, serverVehicleRoot)) {
                        ridersTickingAfterPlayer++;
                        riderPushesAfterPlayer =
                                addPush(player, entity, entityBox, context.getEnd(), riderPushesAfterPlayer);
                    }
                }
                boolean boatLike = entity.isBoat();
                boolean minecartLike = entity.isMinecart();
                if (boatLike || minecartLike || isBedrockHardCollidingEntity(entity)) {
                    if (hardCollidingEntityCollisions == null) hardCollidingEntityCollisions = new ArrayList<>();
                    hardCollidingEntityCollisions.add(
                            new HardCollidingEntityCollision(entityBox.copy(), boatLike, minecartLike));
                } else {
                    if (entityCollisionBoxes == null) entityCollisionBoxes = new ArrayList<>();
                    entityCollisionBoxes.add(entityBox.copy());
                }
            }
        }
        context.cacheEntityCollisionBoxesForMovementTick(
                entityCollisionBoxes == null ? List.of() : List.copyOf(entityCollisionBoxes));
        context.cacheHardCollidingEntityCollisionsForMovementTick(
                hardCollidingEntityCollisions == null ? List.of() : List.copyOf(hardCollidingEntityCollisions));

        return numColliding;
    }

    /** What LivingEntity#checkAutoSpinAttack may hit: no LivingEntity, any LivingEntity, or possibly a RemotePlayer. */
    private enum SpinTarget {
        NONE,
        LIVING,
        PLAYER
    }

    /**
     * The LivingEntity that may lie in the box LivingEntity#checkAutoSpinAttack searches while autoSpinAttackTicks is
     * positive: the player's boxes before and after the travel, the box before it lifted by a release on the ground.
     * Every LivingEntity but a spectator counts, armor stands included.
     */
    private SpinTarget spinTarget(CultPlayer player, SimulationContext context) {
        if (context.getVehicle() != null || player.riptideSpinAttackTicks <= 0) return SpinTarget.NONE;
        Vec3 from = context.getStart();
        SimpleCollisionBox start = GetBoundingBox.getPlayerBoundingBox(spinStartBox, player, from.x, from.y, from.z);
        SimpleCollisionBox sweep = spinSweepBox.set(start).union(context.getToMaximumExtent(spinExtentBox));
        if (RiptideUtil.releasedOnTheGround(player)) {
            for (SimpleCollisionBox lifted : RiptideUtil.liftedBoxes(player, start)) sweep.union(lifted);
        }
        SimpleCollisionBox entityBounds = entityBoundsBox;
        SimpleCollisionBox entityScratch = entityScratchBox;
        CompensatedEntities entities = context.getEntities();
        PacketEntity selfRidingRoot = entities.selfRidingRoot();
        PacketEntity serverVehicleRoot = entities.serverVehicleRoot();
        SpinTarget target = SpinTarget.NONE;
        for (PacketEntity entity : entities.entityMap.values()) {
            if (!entity.isLivingEntity() || isSpectator(entity, entities)) continue;
            SimpleCollisionBox entityBox;
            if (entities.isUntrackedRider(entity, selfRidingRoot, serverVehicleRoot)) {
                if (!entities.untrackedRiderMayReach(entity, sweep, entityBounds, entityScratch)) continue;
                entityBox = entities.untrackedRiderPushBox(entity);
                if (entityBox == null) continue;
                entityBox = entity.toBoundingBox(player, entityBox);
            } else {
                entityBox = entity.toBoundingBox(
                        player, entity.getPossibleMovementCollisionBoxes(entityBounds, entityScratch));
            }
            entity.atScale(player, entityBox, entities.scaleInSelfTick(entity));
            if (!intersects(entityBox, 0.0D, 0.0D, sweep)) continue;
            if (entity instanceof PacketEntityPlayer) return SpinTarget.PLAYER;
            target = SpinTarget.LIVING;
        }
        return target;
    }

    /**
     * Whether LivingEntity#checkAutoSpinAttack certainly finds a LivingEntity after the travel to the context's end: a
     * living entity at rest, in a box the client has applied, intersects the least box the player swept.
     */
    public static boolean certainlySpinAttacks(CultPlayer player, SimulationContext context) {
        if (context.getVehicle() != null
                || context.getRiptideLevel() != 0
                || context.isTestingPointThree()
                || !player.isTickingReliablyFor(1)) return false;
        int received = player.lastTransactionReceived.get();
        SimpleCollisionBox sweep = context.getFromMinimumExtent().union(context.getToMinimumExtent());
        for (PacketEntity entity : context.getEntities().entityMap.values()) {
            if (!entity.isLivingEntity()
                    || entity instanceof PacketEntityPlayer
                    || entity.type == EntityTypeIds.PUFFERFISH
                    || entity instanceof PacketEntityArmorStand stand && !stand.hasMovementSize()
                    || entity.isDead
                    || !entity.hasCertainBox(received)) continue;
            SimpleCollisionBox entityBox = entity.toBoundingBox(
                    player, entity.getExactMovementCollisionBox().copy());
            entity.atScale(player, entityBox, context.getEntities().scaleInSelfTick(entity));
            if (intersects(entityBox, 0.0D, 0.0D, sweep)) return true;
        }
        return false;
    }

    /** EntitySelector#NO_SPECTATORS, which Level#getEntities applies, for a remote player of known game mode. */
    private static boolean isSpectator(PacketEntity entity, CompensatedEntities entities) {
        return entity instanceof PacketEntityPlayer remote
                && remote.profile != null
                && remote.actionSpectator(entities.clientPlayerModes);
    }

    /**
     * The boxes the player's own box may hold through the context's movement at {@code scale}, written into
     * {@code out}, with {@code scratch} distinct from it.
     */
    private static SimpleCollisionBox playerSweep(
            SimulationContext context, float scale, SimpleCollisionBox out, SimpleCollisionBox scratch) {
        Vec3 from = context.getStart();
        SimpleCollisionBox playerBox = GetBoundingBox.getBoundingBoxFromPosAndSize(
                out, from.x, from.y, from.z, 0.6f * scale, 1.8f * scale);
        playerBox.union(context.getToMaximumExtent(scratch, scale));
        return playerBox;
    }

    /**
     * The box an entity must touch to push or collide with the player through the movement {@code sweep} holds,
     * written into {@code out}.
     */
    private static SimpleCollisionBox pusherContactBox(SimpleCollisionBox sweep, SimpleCollisionBox out) {
        SimpleCollisionBox playerBox = out.set(sweep);
        playerBox.expand(0.2); // bit more because why not
        return playerBox;
    }

    /**
     * Whether {@code entity}, colliding within {@code entityBox}, may push a player whose box lies within
     * {@code sweep}. A boat pushes the entities its box inflated by 0.2, -0.01, 0.2 intersects
     * (AbstractBoat#tick, AbstractBoat.java:325), and the player pushes the entities its own box intersects
     * (LivingEntity#pushEntities).
     */
    private static boolean pushesPlayer(PacketEntity entity, SimpleCollisionBox entityBox, SimpleCollisionBox sweep) {
        if (!entity.isBoat()) return true;
        return intersects(entityBox, 0.2F, -0.01F, sweep) || intersects(entityBox, 0.0D, 0.0D, sweep);
    }

    /** AABB#intersects of {@code box} inflated by {@code horizontal}, {@code vertical}, {@code horizontal}. */
    private static boolean intersects(
            SimpleCollisionBox box, double horizontal, double vertical, SimpleCollisionBox other) {
        return box.minX - horizontal < other.maxX
                && box.maxX + horizontal > other.minX
                && box.minY - vertical < other.maxY
                && box.maxY + vertical > other.minY
                && box.minZ - horizontal < other.maxZ
                && box.maxZ + horizontal > other.minZ;
    }

    /**
     * Recounts {@code prediction}'s colliding entities that tick after the player once the client tick has ended.
     * Each one's LivingEntity#pushEntities runs after its own move in ClientLevel#tickEntities, so it pushes the
     * player from where its interpolation step that tick left it, not from where it was when the player moved.
     */
    public static void recountCollidingTickingAfterPlayer(CultPlayer player, PredictionResult prediction) {
        recountTickingAfterPlayer(player, prediction, false);
    }

    /**
     * Recounts {@code prediction}'s riders that tick after the player in a client tick without a travel, which counts
     * them otherwise. Call it before that tick's entities step: a rider pushes from the seat the tick before gave it.
     */
    public static void recountRidersTickingAfterPlayer(CultPlayer player, PredictionResult prediction) {
        recountTickingAfterPlayer(player, prediction, true);
    }

    private static void recountTickingAfterPlayer(CultPlayer player, PredictionResult prediction, boolean riders) {
        SimulationContext context = prediction.getSimulationContext();
        if (context == null
                || context.getVehicle() != null
                || !context.getWorldData().isPushable()) return;
        PredictionScratch scratch = PredictionScratch.of(player);
        // LivingEntity#tick ends with refreshDirtyAttributes, which resizes the player to the scale it holds now.
        float scale = player.getScale();
        SimpleCollisionBox sweep = scratch == null
                ? playerSweep(context, scale, new SimpleCollisionBox(), new SimpleCollisionBox())
                : playerSweep(context, scale, scratch.recountSweep, scratch.recountSweepScratch);
        SimpleCollisionBox playerBox =
                pusherContactBox(sweep, scratch == null ? new SimpleCollisionBox() : scratch.recountContact);
        SimpleCollisionBox entityBounds = scratch == null ? new SimpleCollisionBox() : scratch.recountEntityBounds;
        SimpleCollisionBox entityScratch = scratch == null ? new SimpleCollisionBox() : scratch.recountEntityScratch;
        CompensatedEntities entities = context.getEntities();
        PacketEntity rootOfSelf = entities.rootOfSelf();
        PacketEntity selfRidingRoot = entities.selfRidingRoot();
        PacketEntity serverVehicleRoot = entities.serverVehicleRoot();
        long playerTickOrder = entities.getSelf().getClientTickOrder();
        int tickingAfterPlayer = 0;
        SimpleCollisionBox pushes = riders ? null : context.getWorldData().getRiderPushesAfterPlayer();
        List<PacketEntity> candidates = entities.pushOrCollideCandidates();
        for (int i = 0; i < candidates.size(); i++) {
            PacketEntity entity = candidates.get(i);
            if (!entity.mayPushOrCollide() || entities.clientTickOrder(entity) < playerTickOrder) continue;
            // A rider pushes from the seat its vehicle gave it before this tick: the movement's own count holds it.
            if (entities.isUntrackedRider(entity, selfRidingRoot, serverVehicleRoot) != riders) continue;
            SimpleCollisionBox entityBox = collidingPusherBox(
                    player,
                    entities,
                    entity,
                    rootOfSelf,
                    selfRidingRoot,
                    serverVehicleRoot,
                    playerBox,
                    entityBounds,
                    entityScratch,
                    false);
            if (entityBox != null && pushesPlayer(entity, entityBox, sweep)) {
                tickingAfterPlayer++;
                pushes = addPush(player, entity, entityBox, context.getEnd(), pushes);
            }
        }
        WorldData world = context.getWorldData();
        if (riders) {
            world.setNumRidersTickingAfterPlayer(tickingAfterPlayer);
            world.setRiderPushesAfterPlayer(pushes);
            return;
        }
        world.setNumCollidingTickingAfterPlayer(tickingAfterPlayer + world.getNumRidersTickingAfterPlayer());
        world.setEntityPushesAfterPlayer(pushes);
    }

    /**
     * {@code pushes}, null for none, with the Entity#push of {@code entity} within {@code box} on the player at
     * {@code at}. Only a sneaking edge keeps pushes out of the position, so without shift there are none to hold.
     */
    private static SimpleCollisionBox addPush(
            CultPlayer player, PacketEntity entity, SimpleCollisionBox box, Vec3 at, SimpleCollisionBox pushes) {
        if (!player.isSneaking || player.isBedrockMovement()) return pushes;
        SimpleCollisionBox sum = pushes == null ? new SimpleCollisionBox(0, 0, 0, 0, 0, 0) : pushes.copy();
        addPushRange(player, entity, box, at.x, at.z, sum);
        return sum;
    }

    private static SimpleCollisionBox sum(SimpleCollisionBox first, SimpleCollisionBox second) {
        if (first == null || second == null) return first == null ? second : first;
        return new SimpleCollisionBox(
                first.minX + second.minX,
                0,
                first.minZ + second.minZ,
                first.maxX + second.maxX,
                0,
                first.maxZ + second.maxZ);
    }

    /**
     * Adds the Entity#push impulses on the waiting player. Count untracked riders before the vehicles step and
     * all other pushers afterwards, as in {@link #recountTickingAfterPlayer}.
     */
    public void addPushesOnStandingPlayer(CultPlayer player, SimpleCollisionBox pushes, boolean riders) {
        if (player.compensatedEntities.getSelf().inVehicle()
                || !player.isBedrockMovement() && player.compensatedEntities.selfCertainlyUnpushable()) return;
        SimpleCollisionBox playerBox = GetBoundingBox.getBoundingBoxFromPosAndSize(
                pusherContactBox, player.x, player.y, player.z, 0.6f, 1.8f);
        // The boat ticks while the player waits. AbstractBoat#tick searches its inflated box, and AbstractBoat#push
        // requires the player's feet at or below the boat's base. The player does not run pushEntities.
        SimpleCollisionBox boatContact = sweepFromBox.set(playerBox).expand(0.2F, 0, 0.2F);
        CompensatedEntities entities = player.compensatedEntities;
        PacketEntity rootOfSelf = entities.rootOfSelf();
        PacketEntity selfRidingRoot = entities.selfRidingRoot();
        PacketEntity serverVehicleRoot = entities.serverVehicleRoot();
        List<PacketEntity> candidates = entities.pushOrCollideCandidates();
        for (int i = 0; i < candidates.size(); i++) {
            PacketEntity entity = candidates.get(i);
            if (entities.isUntrackedRider(entity, selfRidingRoot, serverVehicleRoot) != riders) continue;
            SimpleCollisionBox box = collidingPusherBox(
                    player,
                    entities,
                    entity,
                    rootOfSelf,
                    selfRidingRoot,
                    serverVehicleRoot,
                    entity.isBoat() ? boatContact : playerBox,
                    entityBoundsBox,
                    entityScratchBox,
                    false);
            if (box == null) continue;
            if (entity.isBoat()
                    && (!intersects(box, 0.2F, -0.01F, playerBox)
                            || playerBox.minY + BoundingBoxSize.getHeight(player, entity) > box.maxY)) continue;
            addPushRange(player, entity, box, player.x, player.z, pushes);
        }
    }

    /**
     * Collects in {@code riders} the boxes the untracked riders that tick after the player's vehicle push from this
     * tick. Call it before the entities step, as in {@link #recountTickingAfterPlayer}.
     */
    public void findRidersTickingAfterRide(CultPlayer player, List<PacketEntity> riders, List<SimpleCollisionBox> boxes) {
        CompensatedEntities entities = player.compensatedEntities;
        PacketEntity rootOfSelf = entities.rootOfSelf();
        PacketEntity selfRidingRoot = entities.selfRidingRoot();
        PacketEntity serverVehicleRoot = entities.serverVehicleRoot();
        long rideOrder = entities.clientTickOrder(entities.getSelf());
        SimpleCollisionBox near = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        pusherContactBox, player.x, player.y, player.z, 0.6f, 1.8f)
                .expand(RIDER_SEARCH);
        List<PacketEntity> candidates = entities.pushOrCollideCandidates();
        for (int i = 0; i < candidates.size(); i++) {
            PacketEntity entity = candidates.get(i);
            if (entities.clientTickOrder(entity) < rideOrder
                    || !entities.isUntrackedRider(entity, selfRidingRoot, serverVehicleRoot)) continue;
            SimpleCollisionBox box = collidingPusherBox(
                    player,
                    entities,
                    entity,
                    rootOfSelf,
                    selfRidingRoot,
                    serverVehicleRoot,
                    near,
                    entityBoundsBox,
                    entityScratchBox,
                    false);
            if (box == null) continue;
            riders.add(entity);
            boxes.add(box.copy());
        }
    }

    /**
     * The Entity#push calls of the entities that tick after the player's vehicle on the player in {@code seat}, where
     * Entity#positionRider put it. Entity#rideTick has zeroed the delta movement they add to, and LivingEntity#isPushable
     * does not ask for a vehicle.
     */
    public SimulationProcessor.RiderPushes pushesAfterRide(
            CultPlayer player, Vec3 seat, List<PacketEntity> riders, List<SimpleCollisionBox> riderBoxes) {
        CompensatedEntities entities = player.compensatedEntities;
        if (entities.selfCertainlyUnpushable()) return SimulationProcessor.RiderPushes.NONE;
        float scale = player.getScale();
        SimpleCollisionBox body = GetBoundingBox.getBoundingBoxFromPosAndSize(
                sweptBox, seat.x, seat.y, seat.z, 0.6f * scale, 1.8f * scale);
        SimpleCollisionBox contact = pusherContactBox(body, pusherContactBox);
        PacketEntity rootOfSelf = entities.rootOfSelf();
        PacketEntity selfRidingRoot = entities.selfRidingRoot();
        PacketEntity serverVehicleRoot = entities.serverVehicleRoot();
        long rideOrder = entities.clientTickOrder(entities.getSelf());
        int pushers = 0;
        SimpleCollisionBox pushes = new SimpleCollisionBox(0, 0, 0, 0, 0, 0);
        for (int i = 0; i < riders.size(); i++) {
            if (!contact.isCollided(riderBoxes.get(i))) continue;
            pushers++;
            addPushRange(player, riders.get(i), riderBoxes.get(i), seat.x, seat.z, pushes);
        }
        List<PacketEntity> candidates = entities.pushOrCollideCandidates();
        for (int i = 0; i < candidates.size(); i++) {
            PacketEntity entity = candidates.get(i);
            if (entities.clientTickOrder(entity) < rideOrder
                    || entities.isUntrackedRider(entity, selfRidingRoot, serverVehicleRoot)) continue;
            SimpleCollisionBox box = collidingPusherBox(
                    player,
                    entities,
                    entity,
                    rootOfSelf,
                    selfRidingRoot,
                    serverVehicleRoot,
                    contact,
                    entityBoundsBox,
                    entityScratchBox,
                    false);
            if (box == null || !pushesPlayer(entity, box, body)) continue;
            pushers++;
            addPushRange(player, entity, box, seat.x, seat.z, pushes);
        }
        return pushers == 0
                ? SimulationProcessor.RiderPushes.NONE
                : new SimulationProcessor.RiderPushes(pushers, pushes);
    }

    /** Adds the range of the Entity#push of {@code entity} within {@code box} on a player at {@code x}, {@code z}. */
    private static void addPushRange(
            CultPlayer player,
            PacketEntity entity,
            SimpleCollisionBox box,
            double x,
            double z,
            SimpleCollisionBox pushes) {
        double width = BoundingBoxSize.getWidth(player, entity);
        // The box holds every box the entity may have this tick; its centre spans the box less one size.
        double minCentreX = Math.min(box.minX + width / 2.0, (box.minX + box.maxX) / 2.0);
        double maxCentreX = Math.max(box.maxX - width / 2.0, (box.minX + box.maxX) / 2.0);
        double minCentreZ = Math.min(box.minZ + width / 2.0, (box.minZ + box.maxZ) / 2.0);
        double maxCentreZ = Math.max(box.maxZ - width / 2.0, (box.minZ + box.maxZ) / 2.0);
        EntityPush.addPushRange(pushes, minCentreX - x, maxCentreX - x, minCentreZ - z, maxCentreZ - z);
    }

    /**
     * The box of an entity that pushes or collides with the player when it touches {@code playerBox}, else null. A living
     * entity that ticks before the player runs its interpolation step and then LivingEntity#pushEntities ahead of the
     * player's travel, and a boat its step and then its push in AbstractBoat#tick, so while that step is still to come,
     * {@code stepsBeforePlayer}, its box is the one it leaves.
     */
    private static SimpleCollisionBox collidingPusherBox(
            CultPlayer player,
            CompensatedEntities entities,
            PacketEntity entity,
            PacketEntity rootOfSelf,
            PacketEntity selfRidingRoot,
            PacketEntity serverVehicleRoot,
            SimpleCollisionBox playerBox,
            SimpleCollisionBox entityBounds,
            SimpleCollisionBox entityScratch,
            boolean stepsBeforePlayer) {
        if (!entity.mayPushOrCollide()) return null;
        if (entities.sharesRootVehicleWithSelf(entity, rootOfSelf)) return null;

        SimpleCollisionBox entityBox;
        if (entities.isUntrackedRider(entity, selfRidingRoot, serverVehicleRoot)) {
            if (!mayPushAsUntrackedRider(player, entity) || entities.seatsNoPassengers(entity)) return null;
            RiderInterpolation interpolation = entity.riderInterpolation;
            if (interpolation != null && interpolation.knowsPushPlace()) {
                if (!interpolation.mayReach(player, entity, playerBox)) return null;
                SimpleCollisionBox place = interpolation.pushBox(player, entity);
                if (!entities.ticksRider(entity, place)) return null;
                entityBox = entity.toBoundingBox(player, place);
            } else if (pushesFromWhereItMounted(player, entity)) {
                entityBox = entity.toBoundingBox(
                        player, entity.getPossibleMovementCollisionBoxes(entityBounds, entityScratch));
            } else {
                if (!entities.untrackedRiderMayReach(entity, playerBox, entityBounds, entityScratch)) return null;
                entityBox = entities.untrackedRiderPushBox(entity);
                if (entityBox == null || !entities.ticksRider(entity, entityBox)) return null;
                entityBox = entity.toBoundingBox(player, entityBox);
            }
        } else {
            // MCP-Reborn push/collision checks use the entity's concrete
            // bounding box, not the reach-expanded uncertainty box.
            SimpleCollisionBox place = entity.getPossibleMovementCollisionBoxes(entityBounds, entityScratch);
            if (stepsBeforePlayer && (entity.isLivingEntity() || entity.isBoat()) && !player.isBedrockMovement()) {
                place = entity.stepForClientTick(player, place);
            }
            entityBox = entity.toBoundingBox(player, place);
        }
        return playerBox.isCollided(entityBox) ? entityBox : null;
    }

    /**
     * Whether a rider outside the player's riding trees pushes it: Entity#rideTick runs LivingEntity#tick, whose aiStep
     * pushes from the seat positionRider last gave the rider, or on the first ride tick after a mount from riding
     * nothing, from where Entity#startRiding found it. A rider without a rideTick pushes nobody:
     * ClientLevel#getPushableEntities gives the local player to other pushers only, so the player's own pushEntities
     * finds none. Hard-colliding riders stay out, as Bedrock contact skips them.
     */
    private static boolean mayPushAsUntrackedRider(CultPlayer player, PacketEntity entity) {
        return !player.isBedrockMovement()
                && entity.isLivingEntity()
                && !entity.isBoat()
                && !entity.isMinecart()
                && !isBedrockHardCollidingEntity(entity);
    }

    /** {@link PacketEntity#ridesFirstTickFromItsMount} this tick, for the client versions whose order was read. */
    private static boolean pushesFromWhereItMounted(CultPlayer player, PacketEntity rider) {
        ClientVersion version = player.getClientVersion();
        return (version == ClientVersion.V_1_21_11 || version.isNewerThanOrEquals(ClientVersion.V_26_2))
                && rider.ridesFirstTickFromItsMount(player.packetStateData.acceptedClientTick);
    }

    private static boolean isBedrockHardCollidingEntity(PacketEntity entity) {
        return entity.type == EntityTypeIds.STRIDER || entity.isHappyGhast();
    }

    private StuckEdgeData couldBeOnStuckEdge(
            CultPlayer player, Vec3 target, boolean lastOnGround, SimpleCollisionBox playerBB) {
        if (!player.isFlying
                && player.isSneaking
                && Collisions.isAboveGround(player, lastOnGround, playerBB)
                && !player.compensatedEntities.getSelf().inVehicle()) {
            // 16 - Magic number to stop people from crashing the server
            // 0.05 - Mojang's magic value that they use to calculate precision of sneaking
            // They move the position back by 0.05 blocks repeatedly until they are above ground
            // So by going forwards 0.05 blocks, we can determine if the player was influenced by this
            double posX = Math.max(0.05, CultMath.clamp(target.x, -16, 16) + 0.05);
            double posZ = Math.max(0.05, CultMath.clamp(target.z, -16, 16) + 0.05);
            double negX = Math.min(-0.05, CultMath.clamp(target.x, -16, 16) - 0.05);
            double negZ = Math.min(-0.05, CultMath.clamp(target.z, -16, 16) - 0.05);

            Vector3dm NE =
                    Collisions.maybeBackOffFromEdge(new Vector3dm(posX, 0, negZ), player, lastOnGround, playerBB, true);
            Vector3dm NW =
                    Collisions.maybeBackOffFromEdge(new Vector3dm(negX, 0, negZ), player, lastOnGround, playerBB, true);
            Vector3dm SE =
                    Collisions.maybeBackOffFromEdge(new Vector3dm(posX, 0, posZ), player, lastOnGround, playerBB, true);
            Vector3dm SW =
                    Collisions.maybeBackOffFromEdge(new Vector3dm(negX, 0, posZ), player, lastOnGround, playerBB, true);

            boolean isEast = NE.getX() != posX || SE.getX() != posX;
            boolean isWest = NW.getX() != negX || SW.getX() != negX;
            boolean isNorth = NE.getZ() != negZ || NW.getZ() != negZ;
            boolean isSouth = SE.getZ() != posZ || SW.getZ() != posZ;

            boolean zeroHorizBug = target.x == 0 && target.z == 0 && (isEast || isWest || isNorth || isSouth);

            boolean gap = !isEast
                    && !isWest
                    && !isNorth
                    && !isSouth
                    && (SneakEdgeBackoff.meetsGap(player, player.boundingBox, posX, true)
                            || SneakEdgeBackoff.meetsGap(player, player.boundingBox, negX, true)
                            || SneakEdgeBackoff.meetsGap(player, player.boundingBox, posZ, false)
                            || SneakEdgeBackoff.meetsGap(player, player.boundingBox, negZ, false));

            return new StuckEdgeData(isNorth, isSouth, isEast, isWest, zeroHorizBug, gap);
        }
        return NOT_ON_EDGE;
    }

    BubbleColumnData computeBubbleColumns(CultPlayer player, Vec3 to, SimulationContext context) {
        Vec3 from = context.getStart();

        bubblePlayer = player;
        bubblePushUpwards = bubblePushDownwards = bubbleAirUpwards = bubbleAirDownwards = 0;
        bubbleVisited = null;

        double movementX = to.x - from.x;
        double movementY = to.y - from.y;
        double movementZ = to.z - from.z;
        if (movementX * movementX + movementY * movementY + movementZ * movementZ > 0.0) {
            // MCP-Reborn Entity#move records the clipped movement plus the original axis order.
            // Entity#checkInsideBlocks then replays that movement one axis at a time before
            // BubbleColumnBlock#entityInside applies Entity#onAboveBubbleColumn/onInsideBubbleColumn.
            double stepX = from.x, stepY = from.y, stepZ = from.z;
            for (Direction.Axis axis : axisStepOrder(context.getTarget())) {
                double movementOnAxis = switch (axis) {
                    case X -> movementX;
                    case Y -> movementY;
                    case Z -> movementZ;
                };
                if (movementOnAxis == 0.0) {
                    continue;
                }

                Direction direction = positiveDirection(axis);
                double nextX = stepX + movementOnAxis * direction.getModX();
                double nextY = stepY + movementOnAxis * direction.getModY();
                double nextZ = stepZ + movementOnAxis * direction.getModZ();
                accumulateBubbleColumns(player, context, stepX, stepY, stepZ, nextX, nextY, nextZ);
                stepX = nextX;
                stepY = nextY;
                stepZ = nextZ;
            }
        } else {
            accumulateBubbleColumns(player, context, from.x, from.y, from.z, to.x, to.y, to.z);
        }

        if ((bubbleAirUpwards | bubblePushUpwards | bubbleAirDownwards | bubblePushDownwards) == 0) {
            return NO_BUBBLE_COLUMN;
        }
        return new BubbleColumnData(bubbleAirUpwards, bubblePushUpwards, bubbleAirDownwards, bubblePushDownwards);
    }

    private static List<Direction.Axis> axisStepOrder(Vec3 movement) {
        // MCP-Reborn 26.1 net.minecraft.core.Direction#axisStepOrder and the 1.21.1 client
        // Entity#collideWithShapes both resolve Y first, then the smaller
        // horizontal component before the larger one.
        return Math.abs(movement.x) < Math.abs(movement.z) ? Y_Z_X : Y_X_Z;
    }

    private static Direction positiveDirection(Direction.Axis axis) {
        return switch (axis) {
            case X -> Direction.EAST;
            case Y -> Direction.UP;
            case Z -> Direction.SOUTH;
        };
    }

    private void accumulateBubbleColumns(
            CultPlayer player,
            SimulationContext context,
            double fromX,
            double fromY,
            double fromZ,
            double toX,
            double toY,
            double toZ) {
        SimpleCollisionBox fromBox = bubbleColumnBoxAt(sweepFromBox, player, context, fromX, fromY, fromZ);
        SimpleCollisionBox toBox = bubbleColumnBoxAt(sweepToBox, player, context, toX, toY, toZ);
        SimpleCollisionBox sweptBox = this.sweptBox.set(fromBox).union(toBox);
        double dx = toX - fromX, dy = toY - fromY, dz = toZ - fromZ;
        bubbleFromBox = fromBox;
        bubbleToBox = toBox;
        bubbleLongMove = dx * dx + dy * dy + dz * dz > 0.9999900000002526D * 0.9999900000002526D;

        Collisions.hasState(player, sweptBox, IS_BUBBLE_COLUMN, bubbleColumnVisitor);
    }

    private boolean visitBubbleColumn(int state, BlockPos pos) {
        if (!BlockIds.is(state, BlockIds.BUBBLE_COLUMN)) {
            return false;
        }

        boolean preciseIntersection = bubbleLongMove || intersectsBlock(bubbleToBox, 1.0E-5F, pos);
        boolean pathTouches = preciseIntersection
                || Collisions.sweptFullBlockEntityInside(
                        bubbleFromBox, bubbleToBox, pos.getX(), pos.getY(), pos.getZ());
        if (!pathTouches || !preciseIntersection) {
            return false;
        }
        if (bubbleVisited == null) bubbleVisited = new LongOpenHashSet();
        if (!bubbleVisited.add(pos.asLong())) {
            return false;
        }

        CultPlayer player = bubblePlayer;
        int blockAbove = player.compensatedWorld.getBlockStateIdAt(pos.getX(), pos.getY() + 1, pos.getZ());
        boolean isDown = BlockProps.DRAG.has(state) && BlockProps.DRAG.booleanValue(state);
        boolean airAbove = player.compensatedWorld
                        .geometry()
                        .collision(blockAbove, pos)
                        .isEmpty()
                && ac.cult.cultac.utils.nmsutil.ClientFluidQueries.modelFluid(blockAbove)
                        .isEmpty();
        if (isDown) {
            if (airAbove) bubbleAirDownwards++;
            else bubblePushDownwards++;
        } else {
            if (airAbove) bubbleAirUpwards++;
            else bubblePushUpwards++;
        }
        return false;
    }

    static SimpleCollisionBox bubbleColumnBoxAt(
            SimpleCollisionBox out, CultPlayer player, SimulationContext context, double x, double y, double z) {
        if (context.getVehicle() == null) {
            if (!player.isBedrockMovement()) {
                // These counts bound possible callbacks; the estimated pose cannot bound all client boxes.
                return GetBoundingBox.getBoundingBoxFromPosAndSize(
                        out, x, y, z, context.getMaxWidth(), context.getMaxHeight());
            }
            return GetBoundingBox.getBoundingBoxFromPosAndSize(
                    out,
                    x,
                    y,
                    z,
                    context.getPose().width * context.getScale(),
                    context.getPose().height * context.getScale());
        }

        return GetBoundingBox.getBoundingBoxFromPosAndSize(out, x, y, z, context.getMaxWidth(), context.getMaxHeight());
    }

    private boolean intersectsBlock(SimpleCollisionBox box, double inset, BlockPos pos) {
        return box.minX + inset < pos.getX() + 1.0D
                && box.maxX - inset > pos.getX()
                && box.minY + inset < pos.getY() + 1.0D
                && box.maxY - inset > pos.getY()
                && box.minZ + inset < pos.getZ() + 1.0D
                && box.maxZ - inset > pos.getZ();
    }

    public DesyncStatus isSlidingDown(CultPlayer player, SimulationContext context) {
        // MCP-Reborn Entity#move records the movement path, and Entity#baseTick
        // later calls checkInsideBlocks(movements). HoneyBlock#entityInside can
        // therefore run while leaving the honey side even if the final AABB is
        // no longer inside the honey block.
        IntPredicate honey = block -> BlockIds.is(block, BlockIds.HONEY_BLOCK);
        Collisions.StatePredicate sliding =
                (block, pos) -> Collisions.isSlidingDown(player, pos.getX(), pos.getY(), pos.getZ(), context.getEnd());
        SimpleCollisionBox smallHoneySearch =
                context.getFromMinimumExtent(sweepFromBox).union(context.getToMinimumExtent(sweepToBox));
        boolean hasSmall = Collisions.hasState(player, smallHoneySearch, honey, sliding);
        SimpleCollisionBox largeHoneySearch =
                context.getFromMaximumExtent(sweepFromBox).union(context.getToMaximumExtent(sweepToBox));
        boolean hasLarge = Collisions.hasState(player, largeHoneySearch, honey, sliding);
        return DesyncStatus.fromBooleans(hasSmall, hasLarge);
    }

    public StuckSpeedData calculateStuckSpeed(CultPlayer player, SimulationContext context, PistonPushes push) {
        // Preserve the existing extent approximation. A vehicle uses its full body;
        // player minimum/maximum extents account for pose and movement-threshold uncertainty.
        boolean inVehicle = context.getVehicle() != null;
        SimpleCollisionBox primaryFrom =
                inVehicle ? context.getFromMaximumExtent(sweepFromBox) : context.getFromMinimumExtent(sweepFromBox);
        SimpleCollisionBox primaryTo =
                inVehicle ? context.getToMaximumExtent(sweepToBox) : context.getToMinimumExtent(sweepToBox);
        boolean powderSnowCanApply = powderSnowCanApplyToRootEntity(player, context);
        Vec3 required = resolveStuckSpeedForExtent(player, context, primaryFrom, primaryTo, powderSnowCanApply);
        Vec3 optional = inVehicle
                ? null
                : resolveStuckSpeedForExtent(
                        player,
                        context,
                        context.getFromMaximumExtent(sweepFromBox),
                        context.getToMaximumExtent(sweepToBox),
                        powderSnowCanApply);

        boolean hasPistonPush = push != null
                && push.getPistonPush() != null
                && !push.getPistonPush().isEmpty();
        if (hasPistonPush) {
            // MCP-Reborn LocalPlayer#tick sends movement during ClientLevel#tickEntities,
            // before Minecraft#tick runs piston block entities. A later
            // PistonMovingBlockEntity#moveEntityByPiston calls
            // Entity#move(MoverType.PISTON), which clears Entity#stuckSpeedMultiplier
            // without applying it to the piston shove, so piston-overlapped stuck
            // speed is optional rather than required for the next packet.
            return new StuckSpeedData(null, firstKnownStuckSpeed(required, optional));
        }

        // This two-result representation does not cover every intermediate-box outcome.
        if (optional != null && optional.equals(required)) optional = null;
        return new StuckSpeedData(required, optional);
    }

    private Vec3 resolveStuckSpeedForExtent(
            CultPlayer player,
            SimulationContext context,
            SimpleCollisionBox from,
            SimpleCollisionBox to,
            boolean powderSnowCanApply) {
        ClientVersion version = player.getClientVersion();
        if (player.bedrockState == null
                && version.isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && version.isOlderThan(ClientVersion.V_1_21_9)) {
            return Collisions.checkStuckSpeedAlongMovementBefore1Dot21Dot9(
                    player,
                    from,
                    to,
                    version.isNewerThanOrEquals(ClientVersion.V_1_21_5),
                    version.isOlderThan(ClientVersion.V_1_21_4),
                    powderSnowCanApply);
        }
        Vec3 endpoint = Collisions.checkStuckSpeed(player, to, powderSnowCanApply);
        boolean ordered =
                player.bedrockState == null && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_2);
        Vec3 path = ordered
                ? Collisions.checkStuckSpeedAlongMovement26Dot2(
                        player, from, to, context.getTarget(), powderSnowCanApply)
                : Collisions.checkStuckSpeedAlongMovement(player, from, to, context.getTarget(), powderSnowCanApply);
        // Keep the existing priorities: modern path order can override an endpoint effect.
        return ordered ? firstKnownStuckSpeed(path, endpoint) : firstKnownStuckSpeed(endpoint, path);
    }

    private boolean powderSnowCanApplyToRootEntity(CultPlayer player, SimulationContext context) {
        PacketEntity rootVehicle = context.getVehicle();
        if (rootVehicle != null && !rootVehicle.isLivingEntity()) {
            return true;
        }

        // PowderSnowBlock#entityInside only calls Entity#makeStuckInBlock for a
        // LivingEntity when entity.getInBlockState().is(this). Entity#getInBlockState
        // is the block at the root entity's current blockPosition, not every block
        // intersected by its body AABB during Entity#checkInsideBlocks.
        Vec3 end = context.getEnd();
        return BlockIds.is(
                player.compensatedWorld.getBlockStateIdAt(BlockPos.containing(end.x, end.y, end.z)),
                BlockIds.POWDER_SNOW);
    }

    private Vec3 firstKnownStuckSpeed(Vec3 primary, Vec3 swept) {
        return primary != null ? primary : swept;
    }

    private SimpleCollisionBox findFishingRodPullsBox(CultPlayer player, PacketEntity vehicle) {
        SimpleCollisionBox fishingRodPulls = null;
        for (FishingRodPull pull : player.compensatedEntities.fishingRodPulls) {
            if (pull.vehicle() != vehicle) continue;
            if (fishingRodPulls == null) fishingRodPulls = new SimpleCollisionBox();
            double height = vehicle == null ? 1.8D : BoundingBoxSize.getHeight(player, vehicle);
            SimpleCollisionBox pullTo = pull.owner();
            SimpleCollisionBox hook = pull.hookPositions();
            Vec3 hookedFeet = pull.hookedFeet() != null
                    ? pull.hookedFeet()
                    : new Vec3(player.lastX, player.lastY, player.lastZ);
            Vector3dm pullOrigin = new Vector3dm(hookedFeet.x, hookedFeet.y + 0.8 * height, hookedFeet.z);

            Vector3dm diff = new Vector3dm(pullTo.minX, pullTo.minY, pullTo.minZ)
                    .subtract(hook == null ? pullOrigin : new Vector3dm(hook.maxX, hook.maxY, hook.maxZ))
                    .multiply(0.1);
            fishingRodPulls.minX = Math.min(0, diff.getX());
            fishingRodPulls.minY = Math.min(0, diff.getY() - pull.heightReach());
            fishingRodPulls.minZ = Math.min(0, diff.getZ());

            diff = new Vector3dm(pullTo.maxX, pullTo.maxY, pullTo.maxZ)
                    .subtract(hook == null ? pullOrigin : new Vector3dm(hook.minX, hook.minY, hook.minZ))
                    .multiply(0.1);
            fishingRodPulls.maxX = Math.max(0, diff.getX());
            fishingRodPulls.maxY = Math.max(0, diff.getY() + pull.heightReach());
            fishingRodPulls.maxZ = Math.max(0, diff.getZ());
        }
        return fishingRodPulls;
    }

    /**
     * Entity#checkSupportingBlock. {@code lastSupport} is the supporting block the move started with, whose
     * onGroundNoBlocks stops the search behind the movement; null when there is none.
     */
    public MainSupportingBlockData findMainSupportingBlockPos(
            CultPlayer player,
            @Nullable MainSupportingBlockData lastSupport,
            double lastMovementX,
            double lastMovementZ,
            SimpleCollisionBox maxPose,
            boolean isOnGround) {
        if (!isOnGround) {
            return new MainSupportingBlockData(null, false);
        }

        double minX = maxPose.minX, minY = maxPose.minY - 1.0E-6D, minZ = maxPose.minZ;
        double maxX = maxPose.maxX, maxY = maxPose.minY, maxZ = maxPose.maxZ;

        BlockPos supportingBlock = findSupportingBlock(player, minX, minY, minZ, maxX, maxY, maxZ);
        if (supportingBlock == null && lastSupport != null && !lastSupport.lastOnGroundAndNoBlock()) {
            double offsetX = -lastMovementX, offsetZ = -lastMovementZ;
            return new MainSupportingBlockData(
                    findSupportingBlock(
                            player,
                            minX + offsetX,
                            minY + 0.0D,
                            minZ + offsetZ,
                            maxX + offsetX,
                            maxY + 0.0D,
                            maxZ + offsetZ),
                    true);
        }
        return new MainSupportingBlockData(supportingBlock, true);
    }

    /** The supporting block Entity#checkSupportingBlock picks inside the search box with these bounds, or null. */
    private BlockPos findSupportingBlock(
            CultPlayer player, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        SupportScan scan = supportScan.inUse ? new SupportScan() : supportScan;
        try {
            scan.start(player, minX, minY, minZ, maxX, maxY, maxZ);
            Collisions.hasState(player, scan.cells, scan);
            return scan.best();
        } finally {
            scan.clear();
        }
    }

    /** Exact equivalent of {@code new VoxelShapeCollisionBox(shape, false).offset(x, y, z).isIntersected(query)}. */
    private static boolean intersectsNonFullVoxel(
            VoxelShape shape, int x, int y, int z, SimpleCollisionBox query) {
        if (shape.hasFiniteCoordinates()) {
            List<Box> boxes = ClientShapeBoxes.cached(shape);
            if (boxes != null) {
                for (int i = 0; i < boxes.size(); i++) {
                    Box box = boxes.get(i);
                    double x1 = box.minX() + x, y1 = box.minY() + y, z1 = box.minZ() + z;
                    double x2 = box.maxX() + x, y2 = box.maxY() + y, z2 = box.maxZ() + z;
                    if (query.maxX - SimpleCollisionBox.COLLISION_EPSILON > Math.min(x1, x2)
                            && query.minX + SimpleCollisionBox.COLLISION_EPSILON < Math.max(x1, x2)
                            && query.maxY - SimpleCollisionBox.COLLISION_EPSILON > Math.min(y1, y2)
                            && query.minY + SimpleCollisionBox.COLLISION_EPSILON < Math.max(y1, y2)
                            && query.maxZ - SimpleCollisionBox.COLLISION_EPSILON > Math.min(z1, z2)
                            && query.minZ + SimpleCollisionBox.COLLISION_EPSILON < Math.max(z1, z2)) {
                        return true;
                    }
                }
                return false;
            }
        }
        return new VoxelShapeCollisionBox(shape, false).offset(x, y, z).isIntersected(query);
    }

    /** The per-block test of {@link #findSupportingBlock}: never matches, it keeps the closest supporting block. */
    private final class SupportScan implements Collisions.StateAtPredicate {
        // Written by start for each search, which this scan runs one at a time.
        private final SimpleCollisionBox searchBox = new SimpleCollisionBox();
        private final SimpleCollisionBox cells = new SimpleCollisionBox();
        private boolean inUse;
        private CultPlayer player;
        private boolean bedrock;
        private boolean resolvedDirect;
        private boolean direct;
        private double entityBottom;
        private double playerX, playerY, playerZ;
        private boolean hasBest;
        private int bestX, bestY, bestZ;
        private double bestDistance;

        private SupportScan start(
                CultPlayer player, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            inUse = true;
            this.player = player;
            bedrock = player.isBedrockMovement();
            resolvedDirect = false;
            direct = false;
            entityBottom = player.y;
            searchBox.set(minX, minY, minZ, maxX, maxY, maxZ);
            // The cells BlockCollisions visits: one layer past the search box on each axis.
            cells.set(
                    Math.floor(minX - 1.0E-7) - 1,
                    Math.floor(minY - 1.0E-7) - 1,
                    Math.floor(minZ - 1.0E-7) - 1,
                    Math.floor(maxX + 1.0E-7) + 1,
                    Math.floor(maxY + 1.0E-7) + 1,
                    Math.floor(maxZ + 1.0E-7) + 1);
            playerX = player.x;
            playerY = player.y;
            playerZ = player.z;
            hasBest = false;
            bestDistance = Double.MAX_VALUE;
            return this;
        }

        private BlockPos best() {
            return hasBest ? new BlockPos(bestX, bestY, bestZ) : null;
        }

        private void clear() {
            player = null;
            hasBest = false;
            inUse = false;
        }

        private boolean beatsBest(int x, int y, int z, double distance) {
            // CollisionGetter#findSupportingBlock keeps the greatest BlockPos#compareTo among equal distances.
            return distance < bestDistance
                    || (distance == bestDistance
                            && (!hasBest || (bestY != y ? bestY - y : bestZ != z ? bestZ - z : bestX - x) < 0));
        }

        @Override
        public boolean test(int block, int x, int y, int z) {
            var facts = BLOCKS.facts(block);
            if (facts.has(StateFacts.AIR)) return false;

            // BlockCollisions#computeNext: an outer cell on one axis holds only a block with a large collision
            // shape, on two axes only a moving piston, and on all three none.
            int outer = (x == cells.minX || x == cells.maxX ? 1 : 0)
                    + (y == cells.minY || y == cells.maxY ? 1 : 0)
                    + (z == cells.minZ || z == cells.maxZ ? 1 : 0);
            if (outer == 3
                    || outer == 1 && !facts.has(StateFacts.LARGE_COLLISION)
                    || outer == 2 && !BlockIds.is(block, BlockIds.MOVING_PISTON)) return false;

            double distanceX = x + 0.5 - playerX;
            double distanceY = y + 0.5 - playerY;
            double distanceZ = z + 0.5 - playerZ;
            double distance = distanceX * distanceX + distanceY * distanceY + distanceZ * distanceZ;
            if (!beatsBest(x, y, z, distance)) return false;

            boolean intersects;
            if (!bedrock) {
                if (!resolvedDirect) {
                    direct = !ClientBlockShapes.hasMovementAlternatives(player);
                    resolvedDirect = true;
                }
                Optional<CollisionBox> alternative = direct
                        ? Optional.empty()
                        : ClientBlockShapes.movementAlternative(player, block, x, y, z, entityBottom);
                if (alternative.isEmpty()) {
                    VoxelShape shape = NativeBlockCollisionHelper.getCollisionShape(
                            player,
                            block,
                            x,
                            y,
                            z,
                            entityBottom,
                            JavaCollisionState.readsActor(block) ? JavaCollisionState.current(player) : null);
                    if (shape.isEmpty()) return false;
                    intersects = shape == Shapes.block()
                            ? searchBox.maxX - SimpleCollisionBox.COLLISION_EPSILON > x
                                    && searchBox.minX + SimpleCollisionBox.COLLISION_EPSILON < x + 1.0
                                    && searchBox.maxY - SimpleCollisionBox.COLLISION_EPSILON > y
                                    && searchBox.minY + SimpleCollisionBox.COLLISION_EPSILON < y + 1.0
                                    && searchBox.maxZ - SimpleCollisionBox.COLLISION_EPSILON > z
                                    && searchBox.minZ + SimpleCollisionBox.COLLISION_EPSILON < z + 1.0
                            : intersectsNonFullVoxel(shape, x, y, z, searchBox);
                } else {
                    intersects = ClientBlockShapes.movement(
                                    player,
                                    block,
                                    x,
                                    y,
                                    z,
                                    entityBottom,
                                    JavaCollisionState.readsActor(block) ? JavaCollisionState.current(player) : null,
                                    alternative)
                            .isIntersected(searchBox);
                }
            } else {
                intersects = ClientBlockShapes.movement(player, block, x, y, z, entityBottom, null, false)
                        .isIntersected(searchBox);
            }
            if (!intersects) return false;

            bestX = x;
            bestY = y;
            bestZ = z;
            bestDistance = distance;
            hasBest = true;
            return false;
        }
    }
}
