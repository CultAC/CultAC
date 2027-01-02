package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.engine.shapes.VoxelShape;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPositionWorlds;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.PistonData;
import ac.cult.cultac.utils.data.PistonPushes;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.ClientShapeBoxes;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

public final class CompensatedWorldPistons {
    private static final int AIR_STATE = BlockIds.AIR.defaultState();
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    public static final double MAX_PISTON_MOVEMENT_PER_TICK = 0.51D;
    private static final double PISTON_PROGRESS_PER_CLIENT_TICK = 0.5D;
    private static final double PISTON_ENTITY_PUSH_EPSILON = 0.01D;

    private final CultPlayer player;
    private final CompensatedWorld world;
    private final Set<PistonData> activePistons;
    // In creation order, the order Level#tickBlockEntities runs them in.
    private final Long2ObjectLinkedOpenHashMap<MovingPistonState> movingPistonStates =
            new Long2ObjectLinkedOpenHashMap<>();
    // PistonMovingBlockEntity#NOCLIP while a piston shove collides.
    private Direction noClip;
    // The last block-entity pass's shoves of the local player; null when it had none or the position was set since.
    private UnreportedShove unreportedShove;
    // Entity#getBlockSpeedFactor of every shove of the last pass, multiplied; 1 without one.
    private float shoveSpeedFactor = 1.0F;
    // Whether an entity may have ended a shove of that pass elsewhere.
    private boolean shoveSpeedFactorOpen;
    // The unreportedShove of the pass before the one that ended this client tick.
    private UnreportedShove shoveBeforeTick;
    private boolean judgesEndedTravel;
    // Until settleShovedEntities; null when no moving block of the pass that ended this client tick was near the player.
    private PoseFits fitsBeforePass;
    // The last pass's remote entities, until settleShovedEntities.
    private List<EntityPass> shovedEntities = List.of();

    // Entity#pistonDeltas and pistonDeltasGameTime of the local player
    private final double[] pistonDeltas = new double[3];
    private long pistonDeltasGameTime;

    CompensatedWorldPistons(CultPlayer player, CompensatedWorld world) {
        this.player = player;
        this.world = world;
        // Java Level#tickBlockEntities visits new tickers in registration order. An earlier
        // block event can shove the player into a later sweep during the same pass.
        this.activePistons = player.isBedrockMovement() ? new HashSet<>() : new LinkedHashSet<>();
    }

    public Set<PistonData> activePistons() {
        return activePistons;
    }

    public void handleBlockEvent(BlockPos pos, int blockId, int triggerType, int triggerData, int transaction) {
        if (triggerType != 0 && triggerType != 1 && triggerType != 2) {
            return;
        }

        Direction eventDirection = Direction.from3DDataValue(triggerData & 7);

        int pistonState = world.getBlockStateIdAt(pos);
        if (!isPistonBlock(pistonState) || !BlockProps.FACING.has(pistonState)) {
            if (blockId < 0
                    || blockId >= REGISTRY.blocks().size()
                    || !isPistonBlock(REGISTRY.blocks().get(blockId).defaultState())) {
                return;
            }

            // MCP-Reborn ClientPacketListener#handleBlockEvent queues Level#blockEvent
            // with the packet block, but Level#blockEvent dispatches through the
            // client's current block state at the position. When Cult's compensated
            // state is stale around packet/transaction ordering, the only possible
            // vanilla effect is still the piston state identified by this server
            // packet and its encoded direction.
            pistonState = REGISTRY.blocks().get(blockId).defaultState();
            if (BlockProps.FACING.has(pistonState)) {
                pistonState = BlockProps.FACING.with(pistonState, eventDirection.get3DDataValue());
            }
            if (BlockProps.EXTENDED.has(pistonState)) {
                pistonState = BlockProps.EXTENDED.with(pistonState, triggerType != 0);
            }
        }
        Direction direction = Direction.from3DDataValue(BlockProps.FACING.value(pistonState));

        boolean extending = triggerType == 0;
        boolean sticky = BlockIds.is(pistonState, BlockIds.STICKY_PISTON);
        boolean pistonPiece = false;
        if (!extending && finishesMovingBlocksOnRetract()) {
            // PistonBaseBlock#triggerEvent finishes the head's PistonMovingBlockEntity, then a sticky
            // piston finishes an extending block two ahead moving its way and leaves it there.
            finalTickMovingPiston(pos.relative(direction));
            if (sticky) {
                BlockPos twoPos = pos.relative(direction, 2);
                MovingPistonState two = movingPistonStates.get(twoPos.asLong());
                if (two != null
                        && two.extending
                        && two.direction == direction
                        && BlockIds.is(world.getBlockStateIdAt(twoPos), BlockIds.MOVING_PISTON)) {
                    finalTickMovingPiston(twoPos);
                    pistonPiece = true;
                }
            }
        }
        PistonStructure structure = PistonStructure.unresolved();
        if (extending) {
            structure = resolvePistonStructure(pos, direction, true);
            if (!structure.resolved()) {
                return;
            }
        } else if (sticky && triggerType == 1 && !pistonPiece) {
            BlockPos pullPos = pos.relative(direction, 2);
            int pullState = world.getBlockStateIdAt(pullPos);
            if (canStickyPistonPull(pullState, pullPos, direction)) {
                structure = resolvePistonStructure(pos, direction, false);
            }
        }

        List<SimpleCollisionBox> boxes = new ArrayList<>();
        List<BlockPos> movingPositions = new ArrayList<>();
        boolean hasSlimeBlock = false;
        if (structure.resolved()) {
            for (BlockPos pushed : structure.toPush()) {
                int pushedState = world.getBlockStateIdAt(pushed);
                hasSlimeBlock |= BlockIds.is(pushedState, BlockIds.SLIME_BLOCK);
            }
        }

        applyClientPistonBlockEvent(pos, pistonState, direction, triggerType, triggerData, structure, pistonPiece);

        Direction movementDirection = extending ? direction : direction.getOpposite();

        List<SimpleCollisionBox> retractingSourceFixBoxes = Collections.emptyList();
        if (!extending) {
            addTrackedMovingPistonMovementBoxes(pos, boxes, movingPositions);
            retractingSourceFixBoxes = retractingSourceFixBoxes(pos, direction);
        }

        if (structure.resolved()) {
            for (BlockPos pushed : structure.toPush()) {
                BlockPos movingPos = pushed.relative(movementDirection);
                addTrackedMovingPistonMovementBoxes(movingPos, boxes, movingPositions);

                if (!movingPistonStates.containsKey(movingPos.asLong())) {
                    SimpleCollisionBox pushedBox = blockBox(pushed);
                    if (extending) {
                        boxes.add(pushedBox);
                        boxes.add(blockBox(pushed.relative(direction)));
                    } else {
                        boxes.add(pushedBox.expandToCoordinate(
                                movementDirection.getModX(), movementDirection.getModY(), movementDirection.getModZ()));
                    }
                }
            }

            if (extending) {
                BlockPos headPos = pos.relative(direction);
                addTrackedMovingPistonMovementBoxes(headPos, boxes, movingPositions);
                if (!movingPistonStates.containsKey(headPos.asLong())) {
                    boxes.add(blockBox(headPos));
                }
            }
        }

        if (!boxes.isEmpty() || !movingPositions.isEmpty() || !retractingSourceFixBoxes.isEmpty()) {
            // MCP-Reborn ClientPacketListener#handleBlockEvent runs Level#blockEvent
            // on the client thread. PistonBaseBlock#triggerEvent creates
            // PistonMovingBlockEntity instances immediately. On 1.21.5+,
            // ServerboundClientTickEndPacket proves when Level#tickBlockEntities
            // has run after LocalPlayer#sendPosition, so the shove boxes are captured
            // after tick-end and applied to the following movement packet.
            boolean phaseWithClientTickEnd = usesClientTickEndPistonPhase();
            activePistons.add(new PistonData(
                    direction,
                    movingPositions,
                    phaseWithClientTickEnd ? Collections.emptyList() : boxes,
                    retractingSourceFixBoxes,
                    transaction,
                    extending,
                    hasSlimeBlock,
                    phaseWithClientTickEnd));
        }
    }

    private void applyClientPistonBlockEvent(
            BlockPos pos,
            int sourcePistonState,
            Direction direction,
            int triggerType,
            int triggerData,
            PistonStructure structure,
            boolean pistonPiece) {
        boolean extending = triggerType == 0;
        boolean sticky = BlockIds.is(sourcePistonState, BlockIds.STICKY_PISTON);

        if (extending) {
            applyClientPistonMoveBlocks(pos, direction, true, structure);
            int pistonState = world.getBlockStateIdAt(pos);
            if (isPistonBlock(pistonState) && BlockProps.EXTENDED.has(pistonState)) {
                world.updateClientLevelBlock(
                        pos.getX(), pos.getY(), pos.getZ(), BlockProps.EXTENDED.with(pistonState, true));
            }
            return;
        }

        // MCP-Reborn PistonBaseBlock#triggerEvent sets the source piston to a
        // MOVING_PISTON block entity before optionally pulling a sticky block.
        // MovingPistonBlock#getCollisionShape is empty without that block entity.
        int movingSourceState = BlockProps.PISTON_TYPE.with(
                BlockProps.FACING.with(BlockIds.MOVING_PISTON.defaultState(), direction.get3DDataValue()),
                sticky ? 1 : 0);
        int movedSourceState = BlockProps.FACING.with(
                (sticky ? BlockIds.STICKY_PISTON : BlockIds.PISTON).defaultState(),
                Direction.from3DDataValue(triggerData & 7).get3DDataValue());
        trackMovingPiston(pos, movedSourceState, direction, false, true);
        world.updateClientLevelBlock(pos.getX(), pos.getY(), pos.getZ(), movingSourceState);

        if (pistonPiece) {
            return;
        }
        if (sticky && triggerType == 1 && structure.resolved()) {
            applyClientPistonMoveBlocks(pos, direction, false, structure);
        } else {
            BlockPos headPos = pos.relative(direction);
            world.updateClientLevelBlock(headPos.getX(), headPos.getY(), headPos.getZ(), AIR_STATE);
        }
    }

    private void applyClientPistonMoveBlocks(
            BlockPos pistonPos, Direction direction, boolean extending, PistonStructure structure) {
        // MCP-Reborn PistonBaseBlock#moveBlocks stores each pushed block as a
        // MOVING_PISTON at its destination, with the original moved state stored
        // in the PistonMovingBlockEntity. The original positions are then set to
        // air unless they were overwritten by another moving piston destination.
        if (!extending) {
            BlockPos headPos = pistonPos.relative(direction);
            if (BlockIds.is(world.getBlockStateIdAt(headPos), BlockIds.PISTON_HEAD)) {
                world.updateClientLevelBlock(headPos.getX(), headPos.getY(), headPos.getZ(), AIR_STATE);
            }
        }

        Map<BlockPos, Integer> originals = new HashMap<>();
        List<BlockPos> toPush = structure.toPush();
        List<Integer> movedStates = new ArrayList<>(toPush.size());
        for (BlockPos pushed : toPush) {
            int pushedState = world.getBlockStateIdAt(pushed);
            movedStates.add(pushedState);
            originals.put(pushed, pushedState);
        }

        Direction movementDirection = extending ? direction : direction.getOpposite();
        for (int i = toPush.size() - 1; i >= 0; i--) {
            BlockPos destination = toPush.get(i).relative(movementDirection);
            originals.remove(destination);
            int movingState = BlockProps.FACING.with(BlockIds.MOVING_PISTON.defaultState(), direction.get3DDataValue());
            trackMovingPiston(destination, movedStates.get(i), direction, extending, false);
            world.updateClientLevelBlock(destination.getX(), destination.getY(), destination.getZ(), movingState);
        }

        if (extending) {
            int pistonType = BlockIds.is(world.getBlockStateIdAt(pistonPos), BlockIds.STICKY_PISTON) ? 1 : 0;
            int pistonHeadState = BlockProps.PISTON_TYPE.with(
                    BlockProps.FACING.with(BlockIds.PISTON_HEAD.defaultState(), direction.get3DDataValue()),
                    pistonType);
            int movingHeadState = BlockProps.PISTON_TYPE.with(
                    BlockProps.FACING.with(BlockIds.MOVING_PISTON.defaultState(), direction.get3DDataValue()),
                    pistonType);
            BlockPos headPos = pistonPos.relative(direction);
            originals.remove(headPos);
            trackMovingPiston(headPos, pistonHeadState, direction, true, true);
            world.updateClientLevelBlock(headPos.getX(), headPos.getY(), headPos.getZ(), movingHeadState);
        }

        for (BlockPos original : originals.keySet()) {
            world.updateClientLevelBlock(original.getX(), original.getY(), original.getZ(), AIR_STATE);
        }
    }

    private void trackMovingPiston(
            BlockPos pos, int movedState, Direction direction, boolean extending, boolean source) {
        MovingPistonState state = new MovingPistonState(pos, movedState, direction, extending, source);
        movingPistonStates.putAndMoveToLast(pos.asLong(), state);
        world.markRecentClientCollisionChange(pos);
    }

    void receiveBlockEntityData(WorldPackets.BlockEntityUpdate packet) {
        if (player.isBedrockMovement() || !packet.type().equals("minecraft:piston") || packet.tag() == null) return;
        var state = movingPistonStates.get(packet.position().asLong());
        // MovingPistonBlock.newBlockEntity returns null. Updates and chunk tags
        // cannot create one; ClientPacketListener only loads an existing entity.
        if (state == null || !BlockIds.is(world.getBlockStateIdAt(packet.position()), BlockIds.MOVING_PISTON)) return;
        var fields = ClientPistonFields.load(player, packet.tag());
        state.movedState = fields.movedState();
        state.direction = fields.direction();
        state.extending = fields.extending();
        state.source = fields.source();
        state.progress = fields.progress();
        state.progressBeforeTick = fields.progress();
        // Vanilla loadAdditional does not reset deathTicks.
        world.markRecentClientCollisionChange(packet.position());
    }

    public void addDynamicBlockCollisionUncertaintyBoxes(SimpleCollisionBox queryBox, List<SimpleCollisionBox> boxes) {
        if (movingPistonStates.isEmpty()) return;
        CollisionSweep sweep = new CollisionSweep(queryBox, boxes);
        for (long key : movingPistonStates.keySet()) {
            movingPistonStates.get(key).addCollisionUncertaintyBoxes(world, BlockPos.of(key), sweep);
        }
    }

    /** A query owns both endpoints. Only intersecting unions escape, in the shape's box order. */
    private static final class CollisionSweep implements VoxelShape.BoxConsumer {
        private final SimpleCollisionBox query;
        private final List<SimpleCollisionBox> boxes;
        private final SimpleCollisionBox start = new SimpleCollisionBox();
        private final SimpleCollisionBox end = new SimpleCollisionBox();
        private double startX, startY, startZ, endX, endY, endZ;

        private CollisionSweep(SimpleCollisionBox query, List<SimpleCollisionBox> boxes) {
            this.query = query;
            this.boxes = boxes;
        }

        private void at(VoxelShape shape, double x, double y, double z, double toX, double toY, double toZ) {
            startX = x;
            startY = y;
            startZ = z;
            endX = toX;
            endY = toY;
            endZ = toZ;
            ClientShapeBoxes.forEach(shape, this);
        }

        @Override
        public void accept(double x1, double y1, double z1, double x2, double y2, double z2) {
            double minX = Math.min(x1, x2), minY = Math.min(y1, y2), minZ = Math.min(z1, z2);
            double maxX = Math.max(x1, x2), maxY = Math.max(y1, y2), maxZ = Math.max(z1, z2);
            start.set(minX + startX, minY + startY, minZ + startZ, maxX + startX, maxY + startY, maxZ + startZ);
            end.set(minX + endX, minY + endY, minZ + endZ, maxX + endX, maxY + endY, maxZ + endZ);
            if (start.union(end).isIntersected(query)) boxes.add(start.copy());
        }
    }

    /**
     * Whether a moving piston's collision shape that reaches {@code query} can stop {@code moving} along {@code axis},
     * within {@code reach} toward its positive end when {@code positive}, at any progress.
     * VoxelShape#collideX stops a move only at a solid cell starting past the leading face less 1.0E-7.
     * Each coordinate of the shape can split its boxes into cells.
     */
    public boolean mayStopMove(
            SimpleCollisionBox query, SimpleCollisionBox moving, Collisions.Axis axis, boolean positive, double reach) {
        if (movingPistonStates.isEmpty()) return false;
        for (MovingPistonState movingPiston : movingPistonStates.values()) {
            if (movingPiston.mayStopMove(world, query, moving, axis, positive, reach)) return true;
        }
        return false;
    }

    void handleBlockStateApplied(BlockPos pos, int state) {
        if (!BlockIds.is(state, BlockIds.MOVING_PISTON)) {
            movingPistonStates.remove(pos.asLong());
        }
    }

    void forgetChunk(int x, int z) {
        // ClientLevel.unload and LevelChunk.replaceWithPacketData clear live
        // block entities immediately. Completed movement passes keep their
        // existing tick owner; unloading does not undo a previous shove.
        if (movingPistonStates.isEmpty()) return;
        movingPistonStates
                .values()
                .removeIf(state -> state.pos().getX() >> 4 == x && state.pos().getZ() >> 4 == z);
    }

    void removeSentBefore(int transactionId) {
        if (!activePistons.isEmpty()) activePistons.removeIf(data -> data.getTransaction() < transactionId);
    }

    /**
     * What the pass that ended this client tick multiplies the x and z of the player's deltaMovement by: Entity#move
     * ends with Entity#getBlockSpeedFactor for MoverType.PISTON too. 1 where the pass is not modeled for the client.
     */
    public float shoveSpeedFactor() {
        return shoveSpeedFactor;
    }

    /** Whether an entity may have ended a shove elsewhere, on a block with another factor. */
    public boolean isShoveSpeedFactorOpen() {
        return shoveSpeedFactorOpen;
    }

    void tickClientTickEnd() {
        shoveSpeedFactor = 1.0F;
        shoveSpeedFactorOpen = false;
        shoveBeforeTick = unreportedShove;
        unreportedShove = null;
        fitsBeforePass = null;
        shovedEntities = List.of();
        if (!activePistons.isEmpty()) {
            captureClientTickPistonMovement();
            activePistons.removeIf(PistonData::tickIfGuaranteedFinished);
        }
        tickMovingPistonStates();
    }

    void clear() {
        activePistons.clear();
        movingPistonStates.clear();
        shovedEntities = List.of();
        newLocalPlayer();
    }

    /** A new LocalPlayer starts with empty Entity#pistonDeltas where the server places it. */
    public void newLocalPlayer() {
        unreportedShove = null;
        shoveBeforeTick = null;
        fitsBeforePass = null;
        Arrays.fill(pistonDeltas, 0.0D);
        pistonDeltasGameTime = 0L;
    }

    /** Whether no piston can push the player, so every push this pass is the empty box. */
    boolean hasNoPushSources() {
        return activePistons.isEmpty();
    }

    SimpleCollisionBox createPistonQueryBox(SimulationContext context) {
        SimpleCollisionBox playerBox = context.getFromMaximumExtent();
        if (reportsAfterBlockEntities()) {
            // 26.3 Minecraft#tick sends changes after travel and block entities.
            // Keep the existing envelope query, including where travel can end.
            playerBox.union(context.getToMaximumExtent());
        } else if (!usesClientTickEndPistonPhase()) {
            playerBox.union(context.getToMaximumExtent());
            playerBox.expand(0.2);
        }
        return playerBox;
    }

    /**
     * The box {@link #tickPlayerInPistonPushingArea} tests: {@code queryBox}, or for 26.3 the travel's exact end, where
     * the client ticks block entities before LocalPlayer#sendPosition. PistonMovingBlockEntity#moveCollidedEntities
     * shoves only a box that strictly intersects the moving area, and every shove moves at least 0.01, so a box that
     * only touches the area is never shoved.
     */
    SimpleCollisionBox createPistonShoveQueryBox(SimulationContext context, SimpleCollisionBox queryBox) {
        if (!reportsAfterBlockEntities()) return queryBox;
        return context.getFromMaximumExtent().union(context.getToMaxPose());
    }

    /**
     * The box a moving slime block launches, in the tallest pose the client may hold: from 26.3 where the move ends,
     * else where the last one did, as Player#updatePlayerPose runs before Level#tickBlockEntities. Null without a
     * moving slime block.
     */
    SimpleCollisionBox createLaunchedBox(SimulationContext context) {
        boolean slime = false;
        for (PistonData data : activePistons) slime |= data.hasSlimeBlock;
        if (!slime) return null;
        boolean atEnd = reportsAfterBlockEntities();
        if (context.getVehicle() != null) return atEnd ? context.getToMaxPose() : context.getFromMaximumExtent();
        Pose tallest = taller(context.getPose(), context.getOtherPose());
        if (!atEnd) {
            Vec3 start = context.getStart();
            return GetBoundingBox.getBoundingBoxFromPosAndSize(
                    start.x,
                    start.y,
                    start.z,
                    tallest.width * context.getScale(),
                    tallest.height * context.getScale());
        }
        Vec3 end = context.getEnd();
        tallest = taller(tallest, player.updatedPose(player.swimState.swimming(), end.x, end.y, end.z));
        if (player.swimState.swimming()) tallest = taller(tallest, player.updatedPose(false, end.x, end.y, end.z));
        return context.getToPose(new SimpleCollisionBox(), tallest);
    }

    private static Pose taller(Pose first, Pose second) {
        return second != null && second.height > first.height ? second : first;
    }

    /** Whether {@link #pushOnLastClientTick} has any active tick-end pistons to test. */
    public boolean hasTickEndPistons() {
        return !activePistons.isEmpty() && usesClientTickEndPistonPhase();
    }

    /** Every push the pass that ended this client tick may have given {@code playerBox}; empty when none. */
    public SimpleCollisionBox pushOnLastClientTick(SimpleCollisionBox playerBox) {
        // These boxes describe the block-entity phase captured at tick-end.
        // Query before a later position correction replaces the player's box;
        // that correction preserves Entity#onGround even when it removes the shove.
        return activePistons.isEmpty() || !usesClientTickEndPistonPhase()
                ? new SimpleCollisionBox()
                : tickPlayerInPistonPushingArea(playerBox.copy()).getPistonPush();
    }

    /** Whether the pass of {@link #pushOnLastClientTick} moved the block now at {@code pos}. */
    public boolean movedOnLastClientTick(BlockPos pos) {
        return movementOnLastClientTick(pos) != null;
    }

    /** Where the pass of {@link #pushOnLastClientTick} moved the block now at {@code pos}, null when it did not. */
    public @Nullable Direction movementOnLastClientTick(BlockPos pos) {
        for (PistonData data : activePistons) {
            if (data.getMovingPositions().contains(pos)) return data.getMovementDirection();
        }
        return null;
    }

    /**
     * Whether the travel judged next is the one of the client tick whose pass has run already, as at a tick end without
     * a movement packet: it started from the pass before.
     */
    public void judgeEndedTravel(boolean ended) {
        judgesEndedTravel = ended;
    }

    /** Whether the travel being judged is the one of the client tick this world has ended already. */
    public boolean judgesEndedTravel() {
        return judgesEndedTravel;
    }

    private UnreportedShove shoveBeforeTravel() {
        return judgesEndedTravel ? shoveBeforeTick : unreportedShove;
    }

    /**
     * Whether the pass that ended this client tick left the player higher than it reported and off the ground: an
     * Entity#move with MoverType.PISTON that goes up clears Entity#onGround.
     */
    public boolean shovedUp() {
        UnreportedShove shove = shoveBeforeTravel();
        return shove != null && shove.to().y > shove.from().y && !shove.onGround();
    }

    /** Whether the pass that ended this client tick moved the player and its last Entity#move met nothing below. */
    public boolean clearedGround() {
        UnreportedShove shove = shoveBeforeTravel();
        return shove != null && !shove.onGround();
    }

    /**
     * Whether a block cut a shove up or down of the pass after the client reported {@code reported}, or an entity may
     * have: Entity#move then zeroes the y of deltaMovement, also where the shove moves nothing.
     */
    public boolean endedFall(Vec3 reported) {
        UnreportedShove shove = shoveBeforeTravel();
        return shove != null && shove.cutVertically() && shove.from().equals(reported);
    }

    /**
     * Whether an entity the client collides with stood by the way of the pass after the client reported
     * {@code reported}. Entity#collide ends the pass at the bounding box of such an entity.
     */
    public boolean mayHaveMetEntity(Vec3 reported) {
        UnreportedShove shove = shoveBeforeTravel();
        return shove != null && shove.mayMeetEntity() && shove.from().equals(reported);
    }

    /**
     * What the pass after the client reported {@code reported} moved it, which the next position carries beside its
     * travel; null when none did or the pass is not modeled for the client.
     */
    public Vec3 unreportedMovement(Vec3 reported) {
        UnreportedShove shove = shoveBeforeTravel();
        return shove != null && shove.from().equals(reported) ? shove.to().subtract(reported) : null;
    }

    /**
     * Whether this pass's PistonMovingBlockEntity#moveCollidedEntities shoves {@code box} along a direction other
     * than down, or it or #moveStuckEntities can have left the reported {@code end} of the move from {@code start}
     * where it is, and none shoves it down: each shove is an Entity#move with MoverType.PISTON, which sets Entity#onGround from verticalCollisionBelow,
     * false without a downward move. Only for clients that report after block entities.
     */
    public boolean shovesWithoutDownwardMove(
            SimpleCollisionBox start, SimpleCollisionBox box, SimpleCollisionBox end) {
        if (!reportsAfterBlockEntities() || activePistons.isEmpty()) return false;
        boolean shoved = false;
        for (PistonData data : activePistons) {
            Direction direction = data.getMovementDirection();
            if (!data.retractingSourceFixBoxes.isEmpty()
                    && direction.getOppositeFace() == Direction.DOWN
                    && intersectsAny(box, data.retractingSourceFixBoxes)) {
                return false;
            }
            shoved |= movesHoneySideways(data) && (mayHaveCarried(data, start, end) || mayHaveCarriedUp(data, start, end));
            for (SimpleCollisionBox area : collectCurrentMovingPistonMovementBoxes(data.getMovingPositions())) {
                boolean reached = box.isIntersected(area);
                if (reached && direction == Direction.DOWN) return false;
                shoved |= reached || direction != Direction.DOWN && landedPastSweep(area, direction, end);
            }
        }
        return shoved;
    }

    /**
     * This pass's PistonMovingBlockEntity#moveCollidedEntities for the local player whose travel left {@code box} and
     * {@code onGround}: min(getMovement, the progress step) + 0.01 along the moving block's movement, an
     * Entity#move(MoverType.PISTON) that Entity#collide steps from {@code onGround} against the moving blocks' shapes
     * as PistonMovingBlockEntity#NOCLIP leaves them, and the Entity#onGround its verticalCollisionBelow sets. A full
     * shove leaves Entity#limitPistonMovement nothing for the other blocks of its direction, whichever the client
     * ticks first. Where no block reaches the box, moveStuckEntities carries a player on a honey block the progress
     * step. Null when a shove that is not full may meet a second block, blocks of two directions reach the box, a honey
     * block carries the player too, or fixEntityWithinPistonBase follows. Only for clients that report after block
     * entities.
     */
    public Shove shoveAfterTravel(SimpleCollisionBox box, Vec3 travel, boolean onGround) {
        if (!reportsAfterBlockEntities() || activePistons.isEmpty()) return null;
        MovingPistonState shover = null;
        double movement = 0.0D;
        boolean several = false;
        for (PistonData data : activePistons) {
            for (BlockPos pos : data.getMovingPositions()) {
                MovingPistonState state = movingPistonStates.get(pos.asLong());
                if (state == null || state.progress() >= 1.0F) continue;
                List<SimpleCollisionBox> areas = state.getCurrentMovementCollisionBoxes(world, pos);
                if (!intersectsAny(box, areas)) continue;
                double needed = 0.0D;
                for (SimpleCollisionBox area : areas) {
                    if (box.isIntersected(area))
                        needed = Math.max(needed, movementNeededToExit(area, state.movementDirection(), box));
                }
                if (shover != null && shover != state) {
                    if (shover.movementDirection() != state.movementDirection()) return null;
                    several = true;
                    if (needed <= movement) continue;
                }
                shover = state;
                movement = needed;
            }
        }
        Direction carried = null;
        MovingPistonState carrier = null;
        if (onGround) {
            for (PistonData data : activePistons) {
                MovingPistonState honey = movesHoneySideways(data) ? carrier(data, box, travel) : null;
                if (honey == null) continue;
                if (shover != null || carried != null && carried != data.getMovementDirection()) return null;
                carried = data.getMovementDirection();
                carrier = honey;
            }
        }
        if (shover == null && carried == null) return null;

        Direction direction = carried != null ? carried : shover.movementDirection();
        if (carried == null && movement <= 0.0D) return null;
        boolean full = carried == null && movement >= PISTON_PROGRESS_PER_CLIENT_TICK;
        if (several && !full) return null;
        double amount = carried != null
                ? PISTON_PROGRESS_PER_CLIENT_TICK
                : Math.min(movement, PISTON_PROGRESS_PER_CLIENT_TICK) + PISTON_ENTITY_PUSH_EPSILON;
        double dx = amount * direction.getStepX(), dy = amount * direction.getStepY(), dz = amount * direction.getStepZ();

        Vec3 collided;
        noClip = direction;
        try {
            collided = Collisions.collide(player, box, dx, dy, dz, onGround);
        } finally {
            noClip = null;
        }
        Vec3 moved = Collisions.appliedMove(new Vec3(dx, dy, dz), collided);
        SimpleCollisionBox shoved = box.copy().offset(moved.x, moved.y, moved.z);

        for (PistonData data : activePistons) {
            for (BlockPos pos : data.getMovingPositions()) {
                MovingPistonState state = movingPistonStates.get(pos.asLong());
                // A block entity carries after it shoves.
                if (state == null || state == shover || state == carrier || state.progress() >= 1.0F) continue;
                if (full && state.movementDirection() == direction) continue;
                if (intersectsAny(shoved, state.getCurrentMovementCollisionBoxes(world, pos))) return null;
            }
        }
        if (shover != null
                && !shover.extending
                && shover.source
                && shoved.isIntersected(blockBox(shover.pos()))) return null;
        return new Shove(moved, dy != collided.y && dy < 0.0D, dy != collided.y);
    }

    /**
     * One Entity#move(MoverType.PISTON): its collided movement, the Entity#onGround it leaves, and whether a block cut
     * it up or down, which zeroes the y of deltaMovement.
     */
    public record Shove(Vec3 movement, boolean onGround, boolean cutVertically) {}

    /**
     * Whether a block cut a shove up or down that ended at {@code end}, the reported box: a moving block still reaches
     * it there, and Entity#collide leaves none of its shove. Only for clients that report after block entities.
     */
    public boolean endedFallAfterTravel(SimpleCollisionBox end) {
        if (!reportsAfterBlockEntities()) return false;
        for (PistonData data : activePistons) {
            Direction direction = data.getMovementDirection();
            if (direction.getStepY() == 0) continue;
            for (SimpleCollisionBox area : collectCurrentMovingPistonMovementBoxes(data.getMovingPositions())) {
                if (!end.isIntersected(area)) continue;
                double amount =
                        Math.min(movementNeededToExit(area, direction, end), PISTON_PROGRESS_PER_CLIENT_TICK)
                                + PISTON_ENTITY_PUSH_EPSILON;
                noClip = direction;
                try {
                    if (Collisions.collide(player, end, 0.0D, amount * direction.getStepY(), 0.0D, false).y == 0.0D) {
                        return true;
                    }
                } finally {
                    noClip = null;
                }
            }
        }
        for (MovingPistonState state : movingPistonStates.values()) {
            if (cutBeforeLeavingBase(state, end)) return true;
        }
        return false;
    }

    /**
     * Whether PistonMovingBlockEntity#fixEntityWithinPistonBase put {@code end} past a retracting piston's block and the
     * full shove before it ran into that piston's extended base.
     */
    private boolean cutBeforeLeavingBase(MovingPistonState state, SimpleCollisionBox end) {
        Direction direction = state.movementDirection();
        if (state.extending || !state.source || state.progress() >= 1.0F || direction.getStepY() == 0) return false;
        SimpleCollisionBox base = blockBox(state.pos());
        if (end.minX >= base.maxX || end.maxX <= base.minX || end.minZ >= base.maxZ || end.maxZ <= base.minZ) {
            return false;
        }
        double past = -movementNeededToExit(base, direction.getOpposite(), end);
        if (Math.abs(past - 2.0D * PISTON_ENTITY_PUSH_EPSILON) > SimpleCollisionBox.COLLISION_EPSILON) return false;
        double needed = 0.0D;
        for (SimpleCollisionBox area : state.getCurrentMovementCollisionBoxes(world, state.pos())) {
            if (end.isIntersected(area)) needed = Math.max(needed, movementNeededToExit(area, direction, end));
        }
        if (needed < PISTON_PROGRESS_PER_CLIENT_TICK) return false;
        double shove = MAX_PISTON_MOVEMENT_PER_TICK * direction.getStepY();
        noClip = direction;
        try {
            return Collisions.collide(player, end, 0.0D, shove, 0.0D, false).y != shove;
        } finally {
            noClip = null;
        }
    }

    public PistonPushes tickPlayerInPistonPushingArea(SimpleCollisionBox playerBox) {
        return tickPlayerInPistonPushingArea(playerBox, null, playerBox.copy());
    }

    /**
     * {@code reportedEnd}, for 26.3, is the box the movement packet reports, after this pass's shoves: a shove leaves
     * the travel's end 0.01 past the sweep it intersected, so a reported box whose trailing face sits there may have
     * been shoved from anywhere up to a full shove behind it. A moving slime block launches {@code launchedBox}.
     */
    public PistonPushes tickPlayerInPistonPushingArea(
            SimpleCollisionBox playerBox, SimpleCollisionBox reportedEnd, SimpleCollisionBox launchedBox) {
        Set<Direction> launches = null;
        SimpleCollisionBox pistonPushes = new SimpleCollisionBox();
        boolean currentPass = reportsAfterBlockEntities();
        SimpleCollisionBox travelled = currentPass ? playerBox.copy() : null;

        for (PistonData data : activePistons) {
            if (!currentPass && !data.canAffectMovement()) {
                continue;
            }

            // Read the current pass for 26.3 without advancing it. Older clients
            // report before block entities and consume the last completed pass.
            // In both cases tick-end is the sole owner of piston clock advancement.
            List<SimpleCollisionBox> movementBoxes =
                    currentPass ? collectCurrentMovingPistonMovementBoxes(data.getMovingPositions()) : data.boxes;
            if (currentPass && movementBoxes.isEmpty()) continue;
            double movementAmount = 0.0D;
            for (SimpleCollisionBox box : movementBoxes) {
                // The box a client reports after block entities is computed from its travel, not reported.
                if (currentPass ? playerBox.isIntersected(box) : overlaps(playerBox, box)) {
                    movementAmount =
                            Math.max(movementAmount, movementNeededToExit(box, data.getMovementDirection(), playerBox));
                } else if (currentPass
                        && reportedEnd != null
                        && landedPastSweep(box, data.getMovementDirection(), reportedEnd)) {
                    movementAmount = Math.max(movementAmount, PISTON_PROGRESS_PER_CLIENT_TICK);
                }
            }

            Direction direction = data.getMovementDirection();
            boolean movementIntersects = movementAmount > 0.0D;
            if (overlapsAny(launchedBox, currentPass ? currentSlimeBoxes(data) : data.slimeBoxes)) {
                if (launches == null) launches = new HashSet<>();
                launches.add(direction);
            }
            boolean sourceFixIntersects = !data.retractingSourceFixBoxes.isEmpty()
                    && (!currentPass || hasCurrentRetractingSource(data))
                    && (currentPass
                            ? intersectsAny(playerBox, data.retractingSourceFixBoxes)
                            : overlapsAny(playerBox, data.retractingSourceFixBoxes));

            if (currentPass ? carriesTravelled(data, travelled, reportedEnd) : data.carriedPlayer) {
                unionSignedAxis(pistonPushes, direction, PISTON_PROGRESS_PER_CLIENT_TICK);
            }

            if (!movementIntersects && !sourceFixIntersects) {
                continue;
            }

            if (movementIntersects) {
                double shove = Math.min(movementAmount, PISTON_PROGRESS_PER_CLIENT_TICK) + PISTON_ENTITY_PUSH_EPSILON;
                shove = Math.min(shove, MAX_PISTON_MOVEMENT_PER_TICK);
                playerBox.expand(
                        Math.abs(direction.getModX()) * shove,
                        Math.abs(direction.getModY()) * shove,
                        Math.abs(direction.getModZ()) * shove);
                // MCP-Reborn PistonMovingBlockEntity#moveCollidedEntities computes
                // getMovement(...) against the swept piston area, adds 0.01, and
                // Entity#limitPistonMovement caps the total axis delta to +/-0.51.
                // With ServerboundClientTickEndPacket, the start AABB is the exact
                // entity box before the client block-entity tick that can shove it.
                unionSignedAxis(pistonPushes, direction, shove);
            }

            if (movementIntersects
                    && data.hasSlimeBlock
                    && (!currentPass || reportedEnd == null || endsAtSweep(movementBoxes, direction, reportedEnd))) {
                if (launches == null) launches = new HashSet<>();
                launches.add(direction);
            }

            if (sourceFixIntersects) {
                Direction sourceFixDirection = direction.getOppositeFace();
                playerBox.expand(
                        Math.abs(sourceFixDirection.getModX()),
                        Math.abs(sourceFixDirection.getModY()),
                        Math.abs(sourceFixDirection.getModZ()));
                unionSignedAxis(pistonPushes, sourceFixDirection, MAX_PISTON_MOVEMENT_PER_TICK);
            }
        }

        return new PistonPushes(
                pistonPushes,
                pistonPushes,
                new SimpleCollisionBox(),
                launches == null ? Collections.emptySet() : launches);
    }

    private boolean hasCurrentRetractingSource(PistonData data) {
        // A surviving pulled block does not run its removed source's
        // fixEntityWithinPistonBase callback (PistonMovingBlockEntity#tick).
        for (BlockPos pos : data.getMovingPositions()) {
            MovingPistonState state = movingPistonStates.get(pos.asLong());
            if (state != null && state.source && !state.extending && state.progress() < 1.0F) return true;
        }
        return false;
    }

    public boolean reportsAfterBlockEntities() {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
    }

    private static void unionSignedAxis(SimpleCollisionBox box, Direction direction, double limit) {
        if (direction.getModX() != 0) {
            box.unionX(direction.getModX() * limit);
        }
        if (direction.getModY() != 0) {
            box.unionY(direction.getModY() * limit);
        }
        if (direction.getModZ() != 0) {
            box.unionZ(direction.getModZ() * limit);
        }
    }

    private static double movementNeededToExit(
            SimpleCollisionBox area, Direction direction, SimpleCollisionBox entityBox) {
        return switch (direction) {
            case EAST -> area.maxX - entityBox.minX;
            case WEST -> entityBox.maxX - area.minX;
            case UP -> area.maxY - entityBox.minY;
            case DOWN -> entityBox.maxY - area.minY;
            case SOUTH -> area.maxZ - entityBox.minZ;
            case NORTH -> entityBox.maxZ - area.minZ;
            default -> 0.0D;
        };
    }

    /**
     * Whether PistonMovingBlockEntity#moveCollidedEntities can have left {@code end} where it is: the box strictly
     * overlaps {@code area} across the movement and its trailing face is getMovement's 0.01 past the area's far face.
     */
    private static boolean landedPastSweep(SimpleCollisionBox area, Direction direction, SimpleCollisionBox end) {
        double eps = SimpleCollisionBox.COLLISION_EPSILON;
        boolean x = direction.getModX() != 0, y = direction.getModY() != 0, z = direction.getModZ() != 0;
        if (!x && (end.maxX - eps <= area.minX || end.minX + eps >= area.maxX)) return false;
        if (!y && (end.maxY - eps <= area.minY || end.minY + eps >= area.maxY)) return false;
        if (!z && (end.maxZ - eps <= area.minZ || end.minZ + eps >= area.maxZ)) return false;
        double past = -movementNeededToExit(area, direction, end);
        return Math.abs(past - PISTON_ENTITY_PUSH_EPSILON) <= eps;
    }

    /**
     * Whether {@code end} is no farther along the movement than a shove out of one of {@code areas} leaves a box: past
     * that, PistonMovingBlockEntity#moveCollidedEntities did not reach the box where its travel ended.
     */
    private static boolean endsAtSweep(
            List<SimpleCollisionBox> areas, Direction direction, SimpleCollisionBox end) {
        for (SimpleCollisionBox area : areas) {
            if (movementNeededToExit(area, direction, end)
                    >= -PISTON_ENTITY_PUSH_EPSILON - SimpleCollisionBox.COLLISION_EPSILON) return true;
        }
        return false;
    }

    /** AABB#intersects, by which PistonMovingBlockEntity finds the entities it moves: any overlap counts. */
    private static boolean overlaps(SimpleCollisionBox box, SimpleCollisionBox other) {
        return box.minX < other.maxX
                && box.maxX > other.minX
                && box.minY < other.maxY
                && box.maxY > other.minY
                && box.minZ < other.maxZ
                && box.maxZ > other.minZ;
    }

    private static boolean overlapsAny(SimpleCollisionBox box, List<SimpleCollisionBox> others) {
        for (SimpleCollisionBox other : others) if (overlaps(box, other)) return true;
        return false;
    }

    private static boolean intersectsAny(SimpleCollisionBox playerBox, List<SimpleCollisionBox> boxes) {
        for (SimpleCollisionBox box : boxes) {
            if (playerBox.isIntersected(box)) {
                return true;
            }
        }
        return false;
    }

    private boolean usesClientTickEndPistonPhase() {
        // 1.21.2/1.21.3 ClientLevel#tickEntities ticks block entities after
        // LocalPlayer#tick sends movement, then Minecraft#tick sends tick-end.
        // Their next movement therefore reports the same completed piston sweep
        // as 1.21.5+. Preserve the existing Bedrock phase selection.
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5) || !player.isBedrockMovement();
    }

    private static List<SimpleCollisionBox> retractingSourceFixBoxes(BlockPos sourcePos, Direction pistonDirection) {
        // MCP-Reborn PistonBaseBlock#triggerEvent creates a retracting source
        // PistonMovingBlockEntity, and PistonMovingBlockEntity#moveCollidedEntities
        // calls fixEntityWithinPistonBase only after the source head has collided.
        // That fix tests the source base block and moves the entity in the
        // piston-facing direction, opposite the normal retract movement.
        return Collections.singletonList(blockBox(sourcePos)
                .expandToCoordinate(
                        pistonDirection.getStepX() * MAX_PISTON_MOVEMENT_PER_TICK,
                        pistonDirection.getStepY() * MAX_PISTON_MOVEMENT_PER_TICK,
                        pistonDirection.getStepZ() * MAX_PISTON_MOVEMENT_PER_TICK));
    }

    private void addTrackedMovingPistonMovementBoxes(
            BlockPos movingPos, List<SimpleCollisionBox> boxes, List<BlockPos> movingPositions) {
        MovingPistonState movingPiston = movingPistonStates.get(movingPos.asLong());
        if (movingPiston != null) {
            movingPositions.add(movingPos.immutable());
            boxes.addAll(movingPiston.getAllMovementCollisionBoxes(world, movingPos));
        }
    }

    private List<SimpleCollisionBox> collectCurrentMovingPistonMovementBoxes(List<BlockPos> movingPositions) {
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        for (BlockPos movingPos : movingPositions) {
            MovingPistonState movingPiston = movingPistonStates.get(movingPos.asLong());
            if (movingPiston == null) {
                continue;
            }

            boxes.addAll(movingPiston.getCurrentMovementCollisionBoxes(world, movingPos));
        }
        return boxes;
    }

    /** PistonMovingBlockEntity#moveStuckEntities for a client that reports before block entities. */
    private boolean carriesReportedStart(PistonData data) {
        if (!player.onGround || !movesHoneySideways(data)) return false;
        ShovePass pass = localPlayerPass();
        return carrier(data, pass.box, pass.support) != null;
    }

    /**
     * The same for one that reports after them: whether the travel over {@code travelled} ends on the honey, there
     * or, where it stood on a block, a full or a wholly cut carry behind {@code reportedEnd}.
     */
    private boolean carriesTravelled(PistonData data, SimpleCollisionBox travelled, SimpleCollisionBox reportedEnd) {
        if (!movesHoneySideways(data)) return false;
        if (reportedEnd == null) return carrier(data, travelled, Vec3.ZERO) != null;
        // A travel that ends higher than it stood left the ground.
        boolean lands = reportedEnd.minY <= travelled.minY + SimpleCollisionBox.COLLISION_EPSILON;
        return (lands && standsOnBlock(travelled) || standsOnBlock(beforeCarry(data, reportedEnd)))
                        && mayHaveCarried(data, travelled, reportedEnd)
                || mayHaveCarriedUp(data, travelled, reportedEnd);
    }

    private boolean mayHaveCarried(PistonData data, SimpleCollisionBox start, SimpleCollisionBox reportedEnd) {
        return carries(data, start, beforeCarry(data, reportedEnd)) || carries(data, start, reportedEnd);
    }

    private static SimpleCollisionBox beforeCarry(PistonData data, SimpleCollisionBox reportedEnd) {
        Direction direction = data.getMovementDirection();
        double step = -PISTON_PROGRESS_PER_CLIENT_TICK;
        return reportedEnd.copy().offset(direction.getStepX() * step, 0.0D, direction.getStepZ() * step);
    }

    /**
     * Whether a full carry may have stepped a travel from {@code start} up to {@code reportedEnd}: one that ended on
     * the honey, or landed on it and left its edge.
     */
    private boolean mayHaveCarriedUp(PistonData data, SimpleCollisionBox start, SimpleCollisionBox reportedEnd) {
        if (!standsOnBlock(reportedEnd)) return false;
        SimpleCollisionBox before = beforeCarry(data, reportedEnd);
        double step = player.getMaxUpStep();
        double fall = Collisions.collide(player, before, 0.0D, -step, 0.0D, false).y;
        if (fall > -step && carries(data, start, before.copy().offset(0.0D, fall, 0.0D))) return true;
        double landing = Collisions.collide(player, start, 0.0D, -step, 0.0D, false).y;
        double rise = reportedEnd.minY - (start.minY + landing);
        return landing > -step
                && rise >= 0.0D
                && rise <= step
                && carries(data, start, before.offset(0.0D, -rise, 0.0D));
    }

    private boolean standsOnBlock(SimpleCollisionBox box) {
        return Collisions.collide(player, box, 0.0D, -1.0E-5D, 0.0D, false).y == 0.0D;
    }

    private boolean movesHoneySideways(PistonData data) {
        if (player.isBedrockMovement()
                || player.compensatedEntities.getSelf().getRiding() != null
                || data.getMovementDirection().getStepY() != 0) return false;
        for (BlockPos pos : data.getMovingPositions()) {
            MovingPistonState state = movingPistonStates.get(pos.asLong());
            if (state != null && BlockIds.is(state.movedState, BlockIds.HONEY_BLOCK)) return true;
        }
        return false;
    }

    private boolean carries(PistonData data, SimpleCollisionBox start, SimpleCollisionBox end) {
        return carrier(data, end, new Vec3(end.minX - start.minX, 0.0D, end.minZ - start.minZ)) != null;
    }

    /** The honey block that carries a player whose grounded {@code travel} ended at {@code box}. */
    private MovingPistonState carrier(PistonData data, SimpleCollisionBox box, Vec3 travel) {
        return carrier(
                data,
                box,
                player.checkManager
                        .getSimulationProcessor()
                        .mainSupportingBlockAfter(box, travel, true)
                        .getBlockPos());
    }

    private MovingPistonState carrier(PistonData data, SimpleCollisionBox box, BlockPos support) {
        Vec3 position = new Vec3((box.minX + box.maxX) / 2.0D, box.minY, (box.minZ + box.maxZ) / 2.0D);
        for (BlockPos pos : data.getMovingPositions()) {
            MovingPistonState state = movingPistonStates.get(pos.asLong());
            if (state != null
                    && state.progress() < 1.0F
                    && BlockIds.is(state.movedState, BlockIds.HONEY_BLOCK)
                    && standsOnSticky(state, box, position, support)) return state;
        }
        return null;
    }

    /** PistonMovingBlockEntity#matchesStickyCritera, in the space above the honey block. */
    private boolean standsOnSticky(
            MovingPistonState state, SimpleCollisionBox box, Vec3 position, BlockPos support) {
        for (SimpleCollisionBox honey :
                NativeBlockCollisionHelper.toBoxes(world.geometry().collision(state.movedState, state.pos()))) {
            SimpleCollisionBox above = state.moveByPositionAndProgress(
                    state.pos(),
                    new SimpleCollisionBox(0.0D, honey.maxY, 0.0D, 1.0D, 1.5000010000000001D, 1.0D),
                    state.progress());
            if (overlaps(box, above)
                    && (state.pos().equals(support)
                            || position.x >= above.minX
                                    && position.x <= above.maxX
                                    && position.z >= above.minZ
                                    && position.z <= above.maxZ)) return true;
        }
        return false;
    }

    /**
     * PistonMovingBlockEntity#moveCollidedEntities sets the deltaMovement of each entity that intersects a moving slime
     * block or its movement area, also of one inside the block that the area, and with it the shove, does not reach.
     */
    private List<SimpleCollisionBox> currentSlimeBoxes(PistonData data) {
        if (!data.hasSlimeBlock || player.isBedrockMovement()) return List.of();
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        for (BlockPos pos : data.getMovingPositions()) {
            MovingPistonState state = movingPistonStates.get(pos.asLong());
            if (state == null || !BlockIds.is(state.movedState, BlockIds.SLIME_BLOCK)) continue;
            for (SimpleCollisionBox area : state.getCurrentMovementCollisionBoxes(world, pos)) {
                SimpleCollisionBox block = new SimpleCollisionBox(0, 0, 0, 1, 1, 1);
                boxes.add(state.moveByPositionAndProgress(pos, block, state.progress())
                        .union(area));
            }
        }
        return boxes;
    }

    /** Which poses fit the client where it stood, in the world Player#updatePlayerPose of the ended tick read. */
    private record PoseFits(Vec3 at, boolean swimming, boolean crouching, boolean standing) {}

    private PoseFits poseFits() {
        if (player.isBedrockMovement() || !nearMovingPiston(player.x, player.y, player.z)) return null;
        return new PoseFits(
                new Vec3(player.x, player.y, player.z),
                player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.SWIMMING, player.x, player.y, player.z),
                player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, player.x, player.y, player.z),
                player.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.STANDING, player.x, player.y, player.z));
    }

    /**
     * While the tick-end handlers simulate a client tick, whether {@code pose} fits at {@code (x, y, z)} in the world
     * before Level#tickBlockEntities, which follows Player#updatePlayerPose; null when the world now answers it.
     */
    public Boolean fitBeforePass(Pose pose, double x, double y, double z) {
        PoseFits fits = fitsBeforePass;
        if (fits == null || fits.at().x != x || fits.at().y != y || fits.at().z != z) return null;
        return switch (pose) {
            case SWIMMING, FALL_FLYING, SPIN_ATTACK -> fits.swimming();
            case CROUCHING -> fits.crouching();
            case STANDING -> fits.standing();
            default -> null;
        };
    }

    private void tickMovingPistonStates() {
        if (movingPistonStates.isEmpty()) return;
        fitsBeforePass = poseFits();
        ShovePass pass = shovesUnreported() ? localPlayerPass() : null;
        List<EntityPass> entityPasses = entityPasses();
        // PistonMovingBlockEntity#tick sets its finished block before the next block entity's tick.
        for (MovingPistonState state : new ArrayList<>(movingPistonStates.values())) {
            long key = state.pos().asLong();
            if (!BlockIds.is(world.getBlockStateIdAt(state.pos()), BlockIds.MOVING_PISTON)) {
                movingPistonStates.remove(key, state);
                continue;
            }
            if (pass != null) pass.shoveBy(state);
            for (EntityPass entityPass : entityPasses) entityPass.shoveBy(state);
            if (state.tickIfGuaranteedFinished()) {
                movingPistonStates.remove(key, state);
                finishMovingPistonState(state);
            }
        }
        if (pass != null) {
            shoveSpeedFactor = pass.speedFactor;
            shoveSpeedFactorOpen = pass.mayMeetEntity;
        }
        if (pass != null && (pass.moved || pass.cutVertically)) {
            unreportedShove = new UnreportedShove(
                    pass.from, pass.position, pass.onGround, pass.cutVertically, pass.mayMeetEntity);
        }
        shovedEntities = entityPasses;
    }

    /**
     * Places the entities this tick's pass shoved. Level#tickBlockEntities follows ClientLevel#tickEntities, where they
     * pushed from their old places, so it must run after the tick-end handlers.
     */
    void settleShovedEntities() {
        fitsBeforePass = null;
        List<EntityPass> shoved = shovedEntities;
        shovedEntities = List.of();
        for (EntityPass entityPass : shoved) entityPass.settle();
    }

    /**
     * Resting entities and interpolating players around the moving pistons: PistonMovingBlockEntity shoves every
     * entity on the client too, and one the server never moves stays where the shove left it. Only for the clients whose
     * look packets {@link PacketEntity} interpolates to the entity's own position. The vehicle the local player rides is
     * left to {@link #tickPlayerInPistonPushingArea}: its next travel takes the shove from the place it reported.
     */
    private List<EntityPass> entityPasses() {
        ClientVersion version = player.getClientVersion();
        if (player.isBedrockMovement()
                || version.isOlderThan(ClientVersion.V_1_21_11)
                || version.isNewerThanOrEquals(ClientVersion.V_26_3)
                || !world.clientRunsNormally()) {
            return List.of();
        }
        PacketEntity selfRoot = player.compensatedEntities.selfRidingRoot();
        PacketEntity serverRoot = player.compensatedEntities.serverVehicleRoot();
        List<EntityPass> passes = null;
        for (PacketEntity entity : player.compensatedEntities.pushOrCollideCandidates()) {
            if (!entity.isLivingEntity()
                    || entity.type == EntityTypeIds.SHULKER
                    || entity == selfRoot
                    || entity == serverRoot
                    || entity.getRiding() != null
                    || !nearMovingPiston(entity)) continue;
            SimpleCollisionBox box = entity.pistonBox(player);
            if (box == null) continue;
            if (passes == null) passes = new ArrayList<>();
            passes.add(new EntityPass(entity, box));
        }
        return passes == null ? List.of() : passes;
    }

    private boolean nearMovingPiston(PacketEntity entity) {
        Vec3 position = entity.clientPhysicalPosition;
        if (position != null && nearMovingPiston(position.x, position.y, position.z)) return true;
        // A long interpolation step may enter the sweep from outside the search area.
        if (!(entity instanceof PacketEntityPlayer) || !entity.hasActiveAiStepInterpolation()) return false;
        position = entity.exactPositionAfterClientTick(player);
        return position != null && nearMovingPiston(position.x, position.y, position.z);
    }

    private boolean nearMovingPiston(double x, double y, double z) {
        for (MovingPistonState state : movingPistonStates.values()) {
            BlockPos pos = state.pos();
            if (state.progress() < 1.0F
                    && Math.abs(x - pos.getX()) < 4.0D
                    && Math.abs(y - pos.getY()) < 6.0D
                    && Math.abs(z - pos.getZ()) < 4.0D) return true;
        }
        return false;
    }

    /**
     * Where the client that last reported {@code reported} picks from: Minecraft#tick runs Level#tickBlockEntities after
     * LocalPlayer#sendPosition, and the next tick's pick and handleKeybinds before it sends a position again.
     */
    public Vec3 pickPosition(Vec3 reported) {
        UnreportedShove shove = unreportedShove;
        return shove != null && shove.from().equals(reported) ? shove.to() : reported;
    }

    /** The client was placed at a position of the server's, which replaces the one a shove left. */
    void positionSet() {
        unreportedShove = null;
        shoveBeforeTick = null;
    }

    /**
     * Whether this tick's block-entity pass can shove the player after its movement packet, on the client versions
     * whose Minecraft#tick and PistonMovingBlockEntity this models: 1.21.11, 26.1 and 26.2. 26.3 reports after the pass.
     * The shove a rider's own box takes until its next Entity#positionRider is not modeled: it picks from its seat.
     */
    public boolean shovesUnreported() {
        ClientVersion version = player.getClientVersion();
        return !player.isBedrockMovement()
                && (version == ClientVersion.V_1_21_11
                        || version == ClientVersion.V_26_1
                        || version == ClientVersion.V_26_2)
                && player.gamemode != GameMode.SPECTATOR
                && player.compensatedEntities.getSelf().getRiding() == null
                && world.clientRunsNormally();
    }

    /**
     * Entity#limitPistonMovement: the shoves of one game time move the player at most 0.51 along an axis. A time packet
     * can give two client ticks the same game time.
     */
    private double limitMovement(int axis, double movement) {
        long gameTime = world.endedTickGameTime();
        if (gameTime != pistonDeltasGameTime) {
            Arrays.fill(pistonDeltas, 0.0D);
            pistonDeltasGameTime = gameTime;
        }
        double before = pistonDeltas[axis];
        pistonDeltas[axis] =
                Math.clamp(before + movement, -MAX_PISTON_MOVEMENT_PER_TICK, MAX_PISTON_MOVEMENT_PER_TICK);
        return pistonDeltas[axis] - before;
    }

    /** {@code from}: the last position reported; {@code to}: where the shoves after it left the player. */
    private record UnreportedShove(
            Vec3 from, Vec3 to, boolean onGround, boolean cutVertically, boolean mayMeetEntity) {}

    private ShovePass localPlayerPass() {
        return new ShovePass(
                new Vec3(player.x, player.y, player.z),
                GetBoundingBox.getPlayerBoundingBox(player, player.poseAtTickEnd(), player.x, player.y, player.z),
                player.onGround,
                true);
    }

    /** One entity through one Level#tickBlockEntities, moving piston by moving piston. */
    private class ShovePass {
        final Vec3 from;
        Vec3 position;
        private SimpleCollisionBox box;
        private boolean onGround;
        private final BlockPos support;
        private final boolean localPlayer;
        boolean moved;
        private boolean cutVertically;
        private boolean mayMeetEntity;
        private float speedFactor = 1.0F;

        private ShovePass(Vec3 from, SimpleCollisionBox box, boolean onGround, boolean localPlayer) {
            this.from = from;
            this.position = from;
            this.box = box;
            this.onGround = onGround;
            this.localPlayer = localPlayer;
            this.support = localPlayer && honeyMoves() ? supportAfterTravel() : null;
        }

        private boolean honeyMoves() {
            for (MovingPistonState state : movingPistonStates.values()) {
                if (BlockIds.is(state.movedState, BlockIds.HONEY_BLOCK) && near(state.pos())) return true;
            }
            return false;
        }

        // A moving block's shape and sweep stay within a block of its position, a shape's height added above.
        private boolean near(BlockPos pos) {
            return box.maxX >= pos.getX() - 2
                    && box.minX <= pos.getX() + 3
                    && box.maxY >= pos.getY() - 2
                    && box.minY <= pos.getY() + 4
                    && box.maxZ >= pos.getZ() - 2
                    && box.minZ <= pos.getZ() + 3;
        }

        // Entity#mainSupportingBlockPos, set by the travel before any of the pass's pistons progresses
        private BlockPos supportAfterTravel() {
            Vec3 travel = new Vec3(player.x - player.lastX, player.y - player.lastY, player.z - player.lastZ);
            return player.checkManager
                    .getSimulationProcessor()
                    .mainSupportingBlockAfter(box, travel, onGround)
                    .getBlockPos();
        }

        /** PistonMovingBlockEntity#tick's moveCollidedEntities, then its moveStuckEntities. */
        void shoveBy(MovingPistonState state) {
            if (state.progress() >= 1.0F || !near(state.pos())) return;
            Direction direction = state.movementDirection();
            double movement = 0.0D;
            for (SimpleCollisionBox area : state.getCurrentMovementCollisionBoxes(world, state.pos())) {
                if (overlaps(box, area)) movement = Math.max(movement, movementNeededToExit(area, direction, box));
            }
            if (movement > 0.0D) {
                move(direction, direction, pushFor(movement));
                if (!state.extending && state.source) fixWithinBase(state.pos(), direction);
            }
            if (BlockIds.is(state.movedState, BlockIds.HONEY_BLOCK)
                    && direction.getStepY() == 0
                    && onGround
                    && standsOnSticky(state, box, position, support)) {
                move(direction, direction, PISTON_PROGRESS_PER_CLIENT_TICK);
            }
        }

        // PistonMovingBlockEntity#fixEntityWithinPistonBase
        private void fixWithinBase(BlockPos pos, Direction direction) {
            SimpleCollisionBox base = blockBox(pos);
            if (!overlaps(box, base)) return;
            Direction out = direction.getOpposite();
            SimpleCollisionBox inside = new SimpleCollisionBox(
                    Math.max(box.minX, base.minX),
                    Math.max(box.minY, base.minY),
                    Math.max(box.minZ, base.minZ),
                    Math.min(box.maxX, base.maxX),
                    Math.min(box.maxY, base.maxY),
                    Math.min(box.maxZ, base.maxZ));
            double needed = movementNeededToExit(base, out, box) + PISTON_ENTITY_PUSH_EPSILON;
            double neededInside = movementNeededToExit(base, out, inside) + PISTON_ENTITY_PUSH_EPSILON;
            if (Math.abs(needed - neededInside) < 0.01D) move(direction, out, pushFor(needed));
        }

        double limit(int axis, double movement) {
            return limitMovement(axis, movement);
        }

        private double pushFor(double movement) {
            return Math.min(movement, PISTON_PROGRESS_PER_CLIENT_TICK) + PISTON_ENTITY_PUSH_EPSILON;
        }

        /** Entity#move with MoverType.PISTON while PistonMovingBlockEntity#NOCLIP is {@code clipped}. */
        private void move(Direction clipped, Direction direction, double amount) {
            int step = direction.getStepX() + direction.getStepY() + direction.getStepZ();
            int axis = direction.getStepX() != 0 ? 0 : direction.getStepY() != 0 ? 1 : 2;
            double delta = limit(axis, amount * step);
            if (Math.abs(delta) <= 1.0E-5F) return;

            Vec3 wanted = new Vec3(axis == 0 ? delta : 0.0D, axis == 1 ? delta : 0.0D, axis == 2 ? delta : 0.0D);
            boolean entity = localPlayer
                    && EntityPositionWorlds.mayMeetEntity(
                            player, position, box.copy().expandToCoordinate(wanted.x, wanted.y, wanted.z));
            mayMeetEntity |= entity;
            Vec3 collided;
            noClip = clipped;
            try {
                collided = Collisions.collide(player, box, wanted.x, wanted.y, wanted.z, onGround);
            } finally {
                noClip = null;
            }
            Vec3 applied = Collisions.appliedMove(wanted, collided);
            position = position.add(applied);
            box = box.copy().offset(applied.x, applied.y, applied.z);
            onGround = wanted.y < 0.0D && wanted.y != collided.y;
            moved |= applied.x != 0.0D || applied.y != 0.0D || applied.z != 0.0D;
            cutVertically |= wanted.y != 0.0D && (entity || wanted.y != collided.y);
            if (localPlayer) speedFactor *= blockSpeedFactor(applied);
        }

        /** LivingEntity#getBlockSpeedFactor where the shove {@code applied} left the player. */
        private float blockSpeedFactor(Vec3 applied) {
            // Entity#checkSupportingBlock clears the supporting block of an entity off the ground.
            MainSupportingBlockData support = onGround
                    ? player.checkManager.getSimulationProcessor().mainSupportingBlockAfter(box, applied, true)
                    : new MainSupportingBlockData(null, false);
            return CultMath.lerp(
                    (float) player.compensatedEntities.getSelf().movementEfficiency,
                    BlockProperties.getBlockSpeedFactor(player, support, position),
                    1.0F);
        }
    }

    /** A remote entity's pass; Entity#limitPistonMovement counts its own shoves. */
    private final class EntityPass extends ShovePass {
        private final PacketEntity entity;
        private final double[] deltas = new double[3];

        private EntityPass(PacketEntity entity, SimpleCollisionBox before) {
            super(
                    new Vec3(
                            (before.minX + before.maxX) / 2.0D,
                            before.minY,
                            (before.minZ + before.maxZ) / 2.0D),
                    entity.toBoundingBox(player, before),
                    entity.onGround,
                    false);
            this.entity = entity;
        }

        @Override
        double limit(int axis, double movement) {
            double before = deltas[axis];
            deltas[axis] = Math.clamp(before + movement, -MAX_PISTON_MOVEMENT_PER_TICK, MAX_PISTON_MOVEMENT_PER_TICK);
            return deltas[axis] - before;
        }

        private void settle() {
            if (!moved || entity.getRiding() != null) return;
            // Apply only the displacement to the position box the entity tick left, not the pose-sized sweep box.
            entity.moveByPiston(entity.getPossibleMovementCollisionBoxes()
                    .offset(position.x - from.x, position.y - from.y, position.z - from.z));
        }
    }

    private void finishMovingPistonState(MovingPistonState state) {
        BlockPos pos = state.pos();
        if (!BlockIds.is(world.getBlockStateIdAt(pos), BlockIds.MOVING_PISTON)) {
            return;
        }

        // Modern PistonMovingBlockEntity#tick removes the client block entity
        // after five death ticks, then replaces MOVING_PISTON with the moved
        // state after neighbor-shape resolution, or the raw movedState when that
        // resolution turns it to air. Cult does not expose a full LevelAccessor
        // here, but it must not keep an empty MOVING_PISTON collision shape after
        // the real client has restored the moved block.
        int finalState = state.movedState;
        if (BlockProps.WATERLOGGED.has(finalState) && BlockProps.WATERLOGGED.booleanValue(finalState)) {
            finalState = BlockProps.WATERLOGGED.with(finalState, false);
        }

        world.updateClientLevelBlock(pos.getX(), pos.getY(), pos.getZ(), finalState);
    }

    private void finalTickMovingPiston(BlockPos pos) {
        MovingPistonState state = movingPistonStates.remove(pos.asLong());
        if (state == null || !BlockIds.is(world.getBlockStateIdAt(pos), BlockIds.MOVING_PISTON)) {
            return;
        }

        // PistonMovingBlockEntity#finalTick runs on the client whatever its progress: a source piston
        // leaves air, any other block its moved state.
        int finalState = state.source ? AIR_STATE : state.movedState;
        world.updateClientLevelBlock(pos.getX(), pos.getY(), pos.getZ(), finalState);
    }

    private boolean finishesMovingBlocksOnRetract() {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    private void captureClientTickPistonMovement() {
        for (PistonData data : activePistons) {
            if (data.shouldCaptureMovementOnClientTickEnd()) {
                data.setBoxes(collectCurrentMovingPistonMovementBoxes(data.getMovingPositions()));
                data.slimeBoxes = currentSlimeBoxes(data);
                data.carriedPlayer = carriesReportedStart(data);
            }
        }
    }

    private PistonStructure resolvePistonStructure(BlockPos pistonPos, Direction pistonDirection, boolean extending) {
        List<BlockPos> toPush = new ArrayList<>();
        Direction pushDirection = extending ? pistonDirection : pistonDirection.getOpposite();
        BlockPos startPos = extending ? pistonPos.relative(pistonDirection) : pistonPos.relative(pistonDirection, 2);
        BlockPos retractingHeadPos = extending ? null : pistonPos.relative(pistonDirection);
        int startState = getPistonStructureStateAt(startPos, retractingHeadPos);

        if (!isPistonPushable(startState, startPos, pushDirection, false, pistonDirection)) {
            if (extending && REGISTRY.facts(startState).pushReaction() == StateFacts.PushReaction.POPPED) {
                return new PistonStructure(true, toPush);
            }
            return PistonStructure.unresolved();
        }

        if (!addPistonBlockLine(
                pistonPos, pushDirection, pistonDirection, startPos, pushDirection, retractingHeadPos, toPush)) {
            return PistonStructure.unresolved();
        }

        for (int i = 0; i < toPush.size(); i++) {
            BlockPos blockPos = toPush.get(i);
            if (isStickyPistonBlock(getPistonStructureStateAt(blockPos, retractingHeadPos))
                    && !addPistonBranchingBlocks(
                            pistonPos, pushDirection, pistonDirection, blockPos, retractingHeadPos, toPush)) {
                return PistonStructure.unresolved();
            }
        }

        return new PistonStructure(true, toPush);
    }

    private boolean addPistonBlockLine(
            BlockPos pistonPos,
            Direction pushDirection,
            Direction pistonDirection,
            BlockPos start,
            Direction direction,
            BlockPos retractingHeadPos,
            List<BlockPos> toPush) {
        int blockState = getPistonStructureStateAt(start, retractingHeadPos);
        if (REGISTRY.facts(blockState).has(StateFacts.AIR)) {
            return true;
        }
        if (!isPistonPushable(blockState, start, pushDirection, false, direction)) {
            return true;
        }
        if (start.equals(pistonPos) || toPush.contains(start)) {
            return true;
        }

        int blocksToAdd = 1;
        if (blocksToAdd + toPush.size() > 12) {
            return false;
        }

        while (isStickyPistonBlock(blockState)) {
            BlockPos behind = start.relative(pushDirection.getOpposite(), blocksToAdd);
            int previousState = blockState;
            blockState = getPistonStructureStateAt(behind, retractingHeadPos);
            if (REGISTRY.facts(blockState).has(StateFacts.AIR)
                    || !canPistonStickToEachOther(previousState, blockState)
                    || !isPistonPushable(blockState, behind, pushDirection, false, pushDirection.getOpposite())
                    || behind.equals(pistonPos)) {
                break;
            }

            if (++blocksToAdd + toPush.size() > 12) {
                return false;
            }
        }

        int added = 0;
        for (int i = blocksToAdd - 1; i >= 0; i--) {
            toPush.add(start.relative(pushDirection.getOpposite(), i));
            added++;
        }

        int forward = 1;
        while (true) {
            BlockPos ahead = start.relative(pushDirection, forward);
            int collisionIndex = toPush.indexOf(ahead);
            if (collisionIndex > -1) {
                reorderPistonListAtCollision(toPush, added, collisionIndex);

                for (int i = 0; i <= collisionIndex + added; i++) {
                    BlockPos blockPos = toPush.get(i);
                    if (isStickyPistonBlock(getPistonStructureStateAt(blockPos, retractingHeadPos))
                            && !addPistonBranchingBlocks(
                                    pistonPos, pushDirection, pistonDirection, blockPos, retractingHeadPos, toPush)) {
                        return false;
                    }
                }

                return true;
            }

            blockState = getPistonStructureStateAt(ahead, retractingHeadPos);
            if (REGISTRY.facts(blockState).has(StateFacts.AIR)) {
                return true;
            }

            if (!isPistonPushable(blockState, ahead, pushDirection, true, pushDirection) || ahead.equals(pistonPos)) {
                return false;
            }

            if (REGISTRY.facts(blockState).pushReaction() == StateFacts.PushReaction.POPPED) {
                return true;
            }

            if (toPush.size() >= 12) {
                return false;
            }

            toPush.add(ahead);
            added++;
            forward++;
        }
    }

    private boolean addPistonBranchingBlocks(
            BlockPos pistonPos,
            Direction pushDirection,
            Direction pistonDirection,
            BlockPos fromPos,
            BlockPos retractingHeadPos,
            List<BlockPos> toPush) {
        int blockState = getPistonStructureStateAt(fromPos, retractingHeadPos);

        for (Direction direction : Direction.values()) {
            if (direction.getAxis() == pushDirection.getAxis()) {
                continue;
            }

            BlockPos branch = fromPos.relative(direction);
            int branchState = getPistonStructureStateAt(branch, retractingHeadPos);
            if (canPistonStickToEachOther(branchState, blockState)
                    && !addPistonBlockLine(
                            pistonPos, pushDirection, pistonDirection, branch, direction, retractingHeadPos, toPush)) {
                return false;
            }
        }

        return true;
    }

    private int getPistonStructureStateAt(BlockPos pos, BlockPos retractingHeadPos) {
        int state = world.getBlockStateIdAt(pos);
        // MCP-Reborn PistonBaseBlock#moveBlocks removes the retracting piston
        // head before constructing PistonStructureResolver.
        if (retractingHeadPos != null && pos.equals(retractingHeadPos) && BlockIds.is(state, BlockIds.PISTON_HEAD)) {
            return AIR_STATE;
        }
        return state;
    }

    private boolean canStickyPistonPull(int state, BlockPos pos, Direction pistonDirection) {
        // MCP-Reborn PistonBaseBlock#triggerEvent only calls moveBlocks on sticky
        // retraction when the block two ahead is non-air, pushable backward, and
        // has NORMAL piston reaction or is itself a piston block.
        return !REGISTRY.facts(state).has(StateFacts.AIR)
                && isPistonPushable(state, pos, pistonDirection.getOpposite(), false, pistonDirection)
                && (REGISTRY.facts(state).pushReaction() == StateFacts.PushReaction.PUSH_PULL
                        || BlockIds.is(state, BlockIds.PISTON)
                        || BlockIds.is(state, BlockIds.STICKY_PISTON));
    }

    private boolean isPistonPushable(
            int state, BlockPos pos, Direction direction, boolean allowDestroyable, Direction connectionDirection) {
        // MCP-Reborn PistonBaseBlock#isPushable. World-border checks are server
        // world checks; for a tracked player near the arena, the dimension height
        // limit is the exact client-relevant bound Cult has locally.
        if (pos.getY() < world.getMinHeight() || pos.getY() > world.getMaxHeight()) {
            return false;
        }
        if (REGISTRY.facts(state).has(StateFacts.AIR)) {
            return true;
        }
        if (BlockIds.is(state, BlockIds.OBSIDIAN)
                || BlockIds.is(state, BlockIds.CRYING_OBSIDIAN)
                || BlockIds.is(state, BlockIds.RESPAWN_ANCHOR)
                || BlockIds.is(state, BlockIds.REINFORCED_DEEPSLATE)) {
            return false;
        }
        if (direction == Direction.DOWN && pos.getY() == world.getMinHeight()) {
            return false;
        }
        if (direction == Direction.UP && pos.getY() == world.getMaxHeight()) {
            return false;
        }

        if (!BlockIds.is(state, BlockIds.PISTON) && !BlockIds.is(state, BlockIds.STICKY_PISTON)) {
            if (REGISTRY.facts(state).destroyTime() == -1.0F) {
                return false;
            }

            return switch (REGISTRY.facts(state).pushReaction()) {
                case IMMOVEABLE -> false;
                case POPPED -> allowDestroyable;
                case PUSH -> direction == connectionDirection;
                default -> !REGISTRY.facts(state).has(StateFacts.BLOCK_ENTITY);
            };
        }

        return (!BlockProps.EXTENDED.has(state) || !BlockProps.EXTENDED.booleanValue(state))
                && !REGISTRY.facts(state).has(StateFacts.BLOCK_ENTITY);
    }

    private static void reorderPistonListAtCollision(List<BlockPos> toPush, int blocksAdded, int collisionPos) {
        List<BlockPos> beforeCollision = new ArrayList<>(toPush.subList(0, collisionPos));
        List<BlockPos> justAdded = new ArrayList<>(toPush.subList(toPush.size() - blocksAdded, toPush.size()));
        List<BlockPos> collided = new ArrayList<>(toPush.subList(collisionPos, toPush.size() - blocksAdded));
        toPush.clear();
        toPush.addAll(beforeCollision);
        toPush.addAll(justAdded);
        toPush.addAll(collided);
    }

    private static boolean isPistonBlock(int state) {
        return BlockIds.is(state, BlockIds.PISTON) || BlockIds.is(state, BlockIds.STICKY_PISTON);
    }

    private static boolean isStickyPistonBlock(int state) {
        return BlockIds.is(state, BlockIds.SLIME_BLOCK) || BlockIds.is(state, BlockIds.HONEY_BLOCK);
    }

    private static boolean canPistonStickToEachOther(int state1, int state2) {
        if (BlockIds.is(state1, BlockIds.HONEY_BLOCK) && BlockIds.is(state2, BlockIds.SLIME_BLOCK)) {
            return false;
        }
        if (BlockIds.is(state1, BlockIds.SLIME_BLOCK) && BlockIds.is(state2, BlockIds.HONEY_BLOCK)) {
            return false;
        }
        return isStickyPistonBlock(state1) || isStickyPistonBlock(state2);
    }

    private static SimpleCollisionBox blockBox(BlockPos pos) {
        return new SimpleCollisionBox(
                pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1, true);
    }

    private record PistonStructure(boolean resolved, List<BlockPos> toPush) {
        private static PistonStructure unresolved() {
            return new PistonStructure(false, Collections.emptyList());
        }
    }

    public VoxelShape getMovingPistonCollisionShape(BlockPos pos) {
        MovingPistonState movingPiston = movingPistonStates.get(pos.asLong());
        if (movingPiston == null) {
            return Shapes.empty();
        }
        return movingPiston.getCollisionShape(world, pos, noClip);
    }

    private final class MovingPistonState {
        private final BlockPos pos;
        private int movedState;
        private Direction direction;
        private boolean extending;
        private boolean source;
        private float progress;
        private float progressBeforeTick;
        private int deathTicks;

        private MovingPistonState(
                BlockPos pos, int movedState, Direction direction, boolean extending, boolean source) {
            this.pos = pos.immutable();
            this.movedState = movedState;
            this.direction = direction;
            this.extending = extending;
            this.source = source;
        }

        private BlockPos pos() {
            return pos;
        }

        private boolean tickIfGuaranteedFinished() {
            progressBeforeTick = progress;
            if (progress >= 1.0F) {
                // Client piston entities wait five additional ticks.
                if (deathTicks >= 5) return true;
                deathTicks++;
            } else {
                progress += 0.5F;
                if (progress >= 1.0F) progress = 1.0F;
            }
            return false;
        }

        /** The progress the pass after the judged travel starts from. */
        private float progress() {
            return judgesEndedTravel && reportsAfterBlockEntities() ? progressBeforeTick : progress;
        }

        private float extendedProgress(float progress) {
            return extending ? progress - 1.0F : 1.0F - progress;
        }

        private Direction movementDirection() {
            return extending ? direction : direction.getOpposite();
        }

        private List<SimpleCollisionBox> getAllMovementCollisionBoxes(CompensatedWorld level, BlockPos pos) {
            List<SimpleCollisionBox> boxes = new ArrayList<>();
            addMovementCollisionBoxes(level, pos, 0.0F, 0.5D, boxes);
            addMovementCollisionBoxes(level, pos, 0.5F, 0.5D, boxes);
            return boxes;
        }

        private List<SimpleCollisionBox> getCurrentMovementCollisionBoxes(CompensatedWorld level, BlockPos pos) {
            List<SimpleCollisionBox> boxes = new ArrayList<>();
            float progress = progress();
            if (progress < 1.0F) {
                // MCP-Reborn PistonMovingBlockEntity#tick calls
                // moveCollidedEntities with progress + 0.5 before storing that
                // progress. At ServerboundClientTickEndPacket, Cult has just
                // observed the end of that client tick, so this one sweep is the
                // only shove that can appear in the next movement packet.
                addMovementCollisionBoxes(level, pos, progress, 0.5D, boxes);
            }
            return boxes;
        }

        private void addCollisionUncertaintyBoxes(CompensatedWorld level, BlockPos pos, CollisionSweep sweep) {
            if (!extending && source && BlockFamilies.PISTON_BASE.test(movedState)) {
                VoxelShape base = level.geometry().collision(BlockProps.EXTENDED.with(movedState, true), pos);
                sweep.at(base, pos.getX(), pos.getY(), pos.getZ(), pos.getX(), pos.getY(), pos.getZ());
            }

            addCollisionShapeSweep(level, pos, 0.0F, sweep);
            if (source) addCollisionShapeSweep(level, pos, 0.5F, sweep);
        }

        /**
         * {@link CompensatedWorldPistons#mayStopMove} for the shapes {@link #addCollisionUncertaintyBoxes} sweeps.
         * PistonMovingBlockEntity#getCollisionShape joins a retracting base's extended shape and the moved shape into one
         * shape, so the cells of each split at the other's coordinates.
         */
        private boolean mayStopMove(
                CompensatedWorld level,
                SimpleCollisionBox query,
                SimpleCollisionBox moving,
                Collisions.Axis axis,
                boolean positive,
                double reach) {
            boolean alongX = axis == Collisions.Axis.X;
            boolean perpendicular = (alongX ? direction.getStepZ() : direction.getStepX()) != 0;
            if (perpendicular && (!source || extending)) {
                int state = source
                        ? BlockProps.FACING.with(BlockIds.PISTON_HEAD.defaultState(), direction.get3DDataValue())
                        : movedState;
                VoxelShape shape = level.geometry().collision(state, pos);
                if ((source || shape == Shapes.block()) && !hasReachableCell(shape, moving, axis, positive, reach)) {
                    return false;
                }
            }
            List<SimpleCollisionBox> base = new ArrayList<>();
            if (!extending && source && BlockFamilies.PISTON_BASE.test(movedState)) {
                for (SimpleCollisionBox box : NativeBlockCollisionHelper.toBoxes(
                        level.geometry().collision(BlockProps.EXTENDED.with(movedState, true), pos))) {
                    base.add(box.move(pos.getX(), pos.getY(), pos.getZ()));
                }
            }
            if (sweepMayStop(level, 0.0F, base, query, moving, axis, positive)) return true;
            return source && sweepMayStop(level, 0.5F, base, query, moving, axis, positive);
        }

        // VoxelShape#collideX begins beyond the cell holding the leading face. Across a horizontal
        // extending head the plate and rod keep the same cuts even when the rod shortens. A full
        // block keeps one cell. Vertical heads and retracting bases can add cuts during optimization.
        private boolean hasReachableCell(
                VoxelShape shape, SimpleCollisionBox moving, Collisions.Axis axis, boolean positive, double reach) {
            int grid = axis == Collisions.Axis.X ? 0 : 2;
            int origin = grid == 0 ? pos.getX() : pos.getZ();
            double face = positive ? max(moving, axis) : min(moving, axis);
            for (int i = 0; i < shape.coordinateCount(grid) - 1; i++) {
                double edge = origin + shape.coordinateAt(grid, positive ? i : i + 1);
                double distance = positive ? edge - face : face - edge;
                if (distance >= -1.0E-7 && distance <= reach + 1.0E-7) return true;
            }
            return false;
        }

        /**
         * A box of a voxel shape splits into cells at grid points as well as at the shape's coordinates
         * (CubeVoxelShape), so any box whose swept span reaches past {@code face} less 1.0E-7 toward the move (before
         * it plus 1.0E-7 for a negative move) may hold a cell that stops it.
         */
        private boolean sweepMayStop(
                CompensatedWorld level,
                float shapeProgress,
                List<SimpleCollisionBox> base,
                SimpleCollisionBox query,
                SimpleCollisionBox moving,
                Collisions.Axis axis,
                boolean positive) {
            List<SimpleCollisionBox> starts = new ArrayList<>();
            SimpleCollisionBox start = null, end = null;
            VoxelShape shape = level.geometry().collision(getCollisionRelatedBlockState(shapeProgress), pos);
            for (SimpleCollisionBox localBox : NativeBlockCollisionHelper.toBoxes(shape)) {
                start = moveByPositionAndProgress(pos, localBox, 0.0F);
                end = moveByPositionAndProgress(pos, localBox, 1.0F);
                starts.add(start);
            }
            double dx = start == null ? 0.0D : end.minX - start.minX;
            double dy = start == null ? 0.0D : end.minY - start.minY;
            double dz = start == null ? 0.0D : end.minZ - start.minZ;
            double face = positive ? max(moving, axis) : min(moving, axis);
            for (int b = 0, boxes = base.size() + starts.size(); b < boxes; b++) {
                boolean boxMoves = b >= base.size();
                SimpleCollisionBox box = boxMoves ? starts.get(b - base.size()) : base.get(b);
                SimpleCollisionBox span = box.move(boxMoves ? dx : 0.0D, boxMoves ? dy : 0.0D, boxMoves ? dz : 0.0D)
                        .union(box);
                if (!span.isIntersected(query)) continue;
                if (positive ? max(span, axis) > face - 1.0E-7 : min(span, axis) < face + 1.0E-7) return true;
            }
            return false;
        }

        private static double min(SimpleCollisionBox box, Collisions.Axis axis) {
            return switch (axis) {
                case X -> box.minX;
                case Y -> box.minY;
                case Z -> box.minZ;
            };
        }

        private static double max(SimpleCollisionBox box, Collisions.Axis axis) {
            return switch (axis) {
                case X -> box.maxX;
                case Y -> box.maxY;
                case Z -> box.maxZ;
            };
        }

        private void addCollisionShapeSweep(
                CompensatedWorld level, BlockPos pos, float shapeProgress, CollisionSweep sweep) {
            VoxelShape shape = level.geometry().collision(getCollisionRelatedBlockState(shapeProgress), pos);
            if (shape.isEmpty()) return;

            // Match moveByPositionAndProgress's float translations even at large world coordinates.
            float from = extendedProgress(0.0F);
            float to = extendedProgress(1.0F);
            sweep.at(
                    shape,
                    pos.getX() + direction.getStepX() * from,
                    pos.getY() + direction.getStepY() * from,
                    pos.getZ() + direction.getStepZ() * from,
                    pos.getX() + direction.getStepX() * to,
                    pos.getY() + direction.getStepY() * to,
                    pos.getZ() + direction.getStepZ() * to);
        }

        private void addMovementCollisionBoxes(
                CompensatedWorld level,
                BlockPos pos,
                float progress,
                double deltaProgress,
                List<SimpleCollisionBox> boxes) {
            int collisionState = getCollisionRelatedBlockState(progress);
            VoxelShape shape = level.geometry().collision(collisionState, pos);
            if (shape.isEmpty()) {
                return;
            }

            Direction movementDirection = movementDirection();
            for (SimpleCollisionBox localBox : NativeBlockCollisionHelper.toBoxes(shape)) {
                SimpleCollisionBox movedBox = moveByPositionAndProgress(pos, localBox, progress);
                boxes.add(getMovementArea(movedBox, movementDirection, deltaProgress));
            }
        }

        private int getCollisionRelatedBlockState(float progress) {
            if (!extending && source && BlockFamilies.PISTON_BASE.test(movedState)) {
                return BlockProps.FACING.with(
                        BlockProps.PISTON_TYPE.with(
                                BlockProps.SHORT.with(BlockIds.PISTON_HEAD.defaultState(), progress > 0.25F),
                                BlockIds.is(movedState, BlockIds.STICKY_PISTON) ? 1 : 0),
                        BlockProps.FACING.value(movedState));
            }
            return movedState;
        }

        private SimpleCollisionBox moveByPositionAndProgress(BlockPos pos, SimpleCollisionBox box, float progress) {
            float extendedProgress = extendedProgress(progress);
            return box.move(
                    pos.getX() + direction.getStepX() * extendedProgress,
                    pos.getY() + direction.getStepY() * extendedProgress,
                    pos.getZ() + direction.getStepZ() * extendedProgress);
        }

        private static SimpleCollisionBox getMovementArea(SimpleCollisionBox box, Direction direction, double amount) {
            double step = amount * direction.getAxisDirection().getStep();
            double min = Math.min(step, 0.0D);
            double max = Math.max(step, 0.0D);
            return switch (direction) {
                case WEST ->
                    SimpleCollisionBox.between(box.minX + min, box.minY, box.minZ, box.minX + max, box.maxY, box.maxZ);
                case EAST ->
                    SimpleCollisionBox.between(box.maxX + min, box.minY, box.minZ, box.maxX + max, box.maxY, box.maxZ);
                case DOWN ->
                    SimpleCollisionBox.between(box.minX, box.minY + min, box.minZ, box.maxX, box.minY + max, box.maxZ);
                case UP ->
                    SimpleCollisionBox.between(box.minX, box.maxY + min, box.minZ, box.maxX, box.maxY + max, box.maxZ);
                case NORTH ->
                    SimpleCollisionBox.between(box.minX, box.minY, box.minZ + min, box.maxX, box.maxY, box.minZ + max);
                case SOUTH ->
                    SimpleCollisionBox.between(box.minX, box.minY, box.maxZ + min, box.maxX, box.maxY, box.maxZ + max);
            };
        }

        private VoxelShape getCollisionShape(CompensatedWorld level, BlockPos pos, Direction noClip) {
            return level.geometry().movingPiston(movedState, pos, direction, extending, source, progress(), noClip);
        }
    }
}
