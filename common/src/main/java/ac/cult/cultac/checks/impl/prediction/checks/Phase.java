package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.BedrockSupported;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.impl.movement.GhostBlockMitigator;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBoxPool;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorldPistons;
import ac.cult.cultac.utils.latency.UnsentSlotStart;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientBlockProperties;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import java.util.List;
import java.util.Map;

@BedrockSupported
@ReadsRide
public class Phase extends Check implements PostPredictionListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("Phase")
            .stableKey("cult.prediction.phase")
            .description("Moved into a solid block during movement prediction")
            .setback(1)
            .decay(0.005)
            .build();
    // Temporary Bedrock penetration approximation, inset on every face.
    private static final double BEDROCK_PENETRATION_INSET = 0.001D;

    public Phase(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }

    // The moves in between went by unchecked: the next one starts from the position the server last accepted.
    @Override
    protected void onResume() {
        boolean bedrock = player.isBedrockMovement();
        oldBox = bedrock ? null : boxAt(new Vec3(player.x, player.y, player.z), 1.8f, false);
        travelScale = Float.NaN;
        travelActor = null;
        if (!bedrock) seatTaken = player.compensatedEntities.currentSeat();
    }

    SimpleCollisionBox oldBox = null;
    // Read only within one checkMovement call; never stored outside oldBox's resized view.
    private final SimpleCollisionBox newBoxScratch = new SimpleCollisionBox();
    private final SimpleCollisionBox oldBoxResizedScratch = new SimpleCollisionBox();
    // The ride-tick seat oldBox last started from or a teleport replaced; each seat is a fresh Vec3.
    private Vec3 seatTaken;
    // LivingEntity#tick refreshes a scale attribute's dimensions after travel; the prediction travels with the box.
    float travelScale = Float.NaN;
    // The entity state the last predicted travel collided with; null when no prediction owns the next move.
    private JavaCollisionState travelActor;

    private void handleMovePlayer(ServerboundMovePlayer packet, boolean teleport) {
        // Geyser projections must neither check movement nor replace auth-input history.
        if (player.isBedrockMovement()) return;
        // Entity#positionRider seats a rider with setPos and client-side stopRiding leaves it there, so the first
        // move off a vehicle starts on the seat it was last given, whatever blocks that seat overlaps.
        // An accepted teleport moves the client off that seat.
        Vec3 seat = player.compensatedEntities.currentSeat();
        boolean riding = player.inVehicle();
        if (seat != null && seat != seatTaken && !teleport && !riding) oldBox = boxAt(seat, 1.8f, false);
        if (teleport || !riding) seatTaken = seat;
        ServerboundMovePlayer flying = packet;
        if (!flying.hasPosition()) return;

        checkMovement(new Vec3(flying.x(), flying.y(), flying.z()), false, teleport);
    }

    @Override
    public void onPredictionComplete(PredictionComplete complete) {
        var result = complete.getPredictionResult();
        if (result == null) return;
        if (!player.isBedrockMovement() && result.getSimulationContext() != null) {
            travelScale = result.getSimulationContext().getScale();
        }
        travelActor = travelActor(result);
        if (result.isTeleport()) {
            if (result.getSetBackData() != null) {
                oldBox = boxAt(result.getSetBackData().getLocation(), 1.8f, player.isBedrockMovement());
            }
            return;
        }
        if (!player.isBedrockMovement()) {
            // LocalPlayer#sendPosition withholds a position within 2.0E-4 of xLast, which
            // ClientPacketListener#handleMovePlayer leaves where the last tick sent it: such a tick still moves the box.
            Vec3 withheld = complete.getWithheldPosition();
            if (withheld != null) checkMovement(withheld, false, complete.isExempt());
            return;
        }
        var context = result.getSimulationContext();
        if (context == null || !context.hasTrustedAuthoredInput() || context.getBedrockInput() == null) return;

        checkMovement(
                context.getEnd(),
                true,
                complete.isTeleport() || context.isBedrockTeleportTick() || complete.isExempt());
    }

    /**
     * PowderSnowBlock#getCollisionShape reads Entity#fallDistance, which Entity#move adds the travel to only after
     * Entity#collide.
     */
    private JavaCollisionState travelActor(PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        if (player.isBedrockMovement()
                || result.isTeleport()
                || context == null
                || context.getVehicle() != null
                || result.getInitialStartingVel() == null) return null;
        return JavaFallDistance.beforeMove(player, context, result.getInitialStartingVel());
    }

    private void checkMovement(Vec3 location, boolean bedrock, boolean teleportOrExempt) {
        SimpleCollisionBox historyBox = boxAt(location, 1.8f, bedrock);
        if (bedrock && oldBox == null) {
            oldBox = historyBox;
            return;
        }
        if (player.inVehicle()
                || teleportOrExempt
                || player.getSetbackTeleportUtil().shouldBlockMovement()
                || player.checkManager.getSimulationProcessor().isExempt()
                || player.getSetbackTeleportUtil().isPendingSetback()) {
            oldBox = historyBox;
            return;
        }

        // Entity.refreshDimensions resizes the client box in place before travel.
        // Compare movement against that resized history, including after shrinking.
        if (!bedrock && oldBox != null) {
            double cx = (oldBox.minX + oldBox.maxX) / 2.0;
            double cy = oldBox.minY;
            double cz = (oldBox.minZ + oldBox.maxZ) / 2.0;
            oldBox = boxAt(oldBoxResizedScratch, cx, cy, cz, 1.8f, false);
        }
        SimpleCollisionBox newBox = boxAt(newBoxScratch, location, 0.6f, bedrock);

        CollisionBoxPool pool = CollisionBoxPool.current();
        int mark = pool.mark();
        int listMark = pool.markLists();
        SimpleCollisionBox savedBox = player.boundingBox;
        try {
            List<SimpleCollisionBox> boxes = pool.list();
            // Bedrock callbacks run before position commit; query dynamic shapes at the destination.
            if (bedrock) player.boundingBox = boxAt(location, 1.8f, false);
            try {
                double bottom = bedrock ? location.y : player.y;
                if (travelActor == null) {
                    Collisions.getCollisionBoxes(player, newBox, boxes, false, bottom, pool);
                } else {
                    Collisions.getCollisionBoxes(player, newBox, boxes, false, bottom, travelActor, pool);
                }
            } finally {
                player.boundingBox = savedBox;
            }

            Map<BlockPos, GhostBlockMitigator.GhostData> ghostDataMap = player.getGhostBlockMitigator().unknownStuff;
            boolean hasGhostBlocks = !ghostDataMap.isEmpty();

            for (int i = 0, size = boxes.size(); i < size; i++) {
                SimpleCollisionBox box = boxes.get(i);
                if (intersects(newBox, box, bedrock) && !intersects(oldBox, box, bedrock)) {
                    if (box.minY == Double.NEGATIVE_INFINITY
                            && !player.checkManager.getWorldBorder().everyBorderHasWall(box)) continue;
                    BlockPos blockPos = BlockPos.containing(
                            (box.minX + box.maxX) / 2, (box.minY + box.maxY) / 2, (box.minZ + box.maxZ) / 2);
                    int state = player.compensatedWorld.getBlockStateIdAt(blockPos);
                    // We don't attempt to calculate the many ways a block can be updated
                    if (ClientBlockProperties.isConnectingBlock(state)) {
                        continue;
                    }
                    if (!bedrock
                            && (BlockIds.is(state, BlockIds.MOVING_PISTON)
                                    || player.compensatedWorld.pistons.movedOnLastClientTick(blockPos))
                            && wasShovedInto(newBox, box, blockPos)) continue;

                    // Simply resync if the player has ghost blocks.
                    if (!bedrock && entersNothingInClientLevel(newBox, location)) {
                        player.getSetbackTeleportUtil().executeForceResync("client blocks");
                    } else if (hasGhostBlocks) {
                        final SetbackTeleportUtil setbackUtil = player.getSetbackTeleportUtil();
                        setbackUtil.executeForceResync("phase");
                    } else if (flagWithSetback()) {
                        final String playerName = player.getName();
                        LogUtil.info(playerName + "'s box is " + newBox);
                        LogUtil.info(playerName + "'s box was " + oldBox);
                        LogUtil.info(playerName + " | Block box is " + box);
                    }
                    return;
                }
            }
        } finally {
            pool.releaseLists(listMark);
            pool.release(mark);
        }

        oldBox = historyBox;
    }

    /**
     * Whether the move enters no block in the ClientLevel, with the states only the client holds and the break of a
     * START dug with a slot the client has yet to send ({@link UnsentSlotStart#holdBroken}). Such a move rests on a
     * state the server does not have, so it is asked only where the client is resynced.
     */
    private boolean entersNothingInClientLevel(SimpleCollisionBox newBox, Vec3 location) {
        CompensatedWorld world = player.compensatedWorld;
        if (!player.getSetbackTeleportUtil().resyncsClient()) return false;
        Vec3 from = new Vec3((oldBox.minX + oldBox.maxX) / 2.0, oldBox.minY, (oldBox.minZ + oldBox.maxZ) / 2.0);
        boolean broken = world.unsentSlotStart().holdBroken(from, location);
        if (!broken && !world.holdsClientOnlyMeeting(from, location)) return false;
        CollisionBoxPool pool = CollisionBoxPool.current();
        int mark = pool.mark();
        int listMark = pool.markLists();
        world.setClientOnlyView(true);
        try {
            List<SimpleCollisionBox> boxes = pool.list();
            Collisions.getCollisionBoxes(player, newBox, boxes, false, player.y, pool);
            for (int i = 0, size = boxes.size(); i < size; i++) {
                SimpleCollisionBox box = boxes.get(i);
                if (!intersects(newBox, box, false) || intersects(oldBox, box, false)) continue;
                if (broken) world.unsentSlotStart().releaseBroken();
                return false;
            }
            return true;
        } finally {
            world.setClientOnlyView(false);
            pool.releaseLists(listMark);
            pool.release(mark);
        }
    }

    /**
     * Whether a push of PistonMovingBlockEntity#moveCollidedEntities or #fixEntityWithinPistonBase may have left the
     * player inside {@code moving}: before the travel, or from 26.3 after it, at {@code newBox}. The push ignores the
     * moving blocks that move its way, which the server may have put down before the travel.
     */
    private boolean wasShovedInto(SimpleCollisionBox newBox, SimpleCollisionBox moving, BlockPos pos) {
        CompensatedWorldPistons pistons = player.compensatedWorld.pistons;
        // From 26.3 the query leaves out an overlap within the epsilon, which AABB#intersects counts.
        SimpleCollisionBox push = pistons.pushOnLastClientTick(
                pistons.reportsAfterBlockEntities()
                        ? oldBox.copy().expand(SimpleCollisionBox.COLLISION_EPSILON)
                        : oldBox);
        SimpleCollisionBox reached = new SimpleCollisionBox(
                oldBox.minX + Math.min(push.minX, 0.0),
                oldBox.minY + Math.min(push.minY, 0.0),
                oldBox.minZ + Math.min(push.minZ, 0.0),
                oldBox.maxX + Math.max(push.maxX, 0.0),
                oldBox.maxY + Math.max(push.maxY, 0.0),
                oldBox.maxZ + Math.max(push.maxZ, 0.0),
                false);
        if (reached.isIntersected(moving)) return true;
        if (!pistons.reportsAfterBlockEntities()) return false;
        // PistonMovingBlockEntity.NOCLIP: a shove passes only the blocks that move its way.
        Direction way = pistons.movementOnLastClientTick(pos);
        if (way == null) return false;
        double x = way.getStepX() < 0 ? push.minX : way.getStepX() > 0 ? push.maxX : 0.0;
        double y = way.getStepY() < 0 ? push.minY : way.getStepY() > 0 ? push.maxY : 0.0;
        double z = way.getStepZ() < 0 ? push.minZ : way.getStepZ() > 0 ? push.maxZ : 0.0;
        return !newBox.copy().offset(-x, -y, -z).isIntersected(moving);
    }

    private SimpleCollisionBox boxAt(Vec3 location, float height, boolean bedrock) {
        return boxAt(new SimpleCollisionBox(), location.x, location.y, location.z, height, bedrock);
    }

    private SimpleCollisionBox boxAt(SimpleCollisionBox out, Vec3 location, float height, boolean bedrock) {
        return boxAt(out, location.x, location.y, location.z, height, bedrock);
    }

    private SimpleCollisionBox boxAt(
            SimpleCollisionBox out, double x, double y, double z, float height, boolean bedrock) {
        float scale = player.isBedrockMovement()
                ? 1.0f
                : Float.isNaN(travelScale) ? player.dimensionScale : travelScale;
        SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                out, x, y, z, 0.6f * scale, height * scale);
        return bedrock ? box.expand(-BEDROCK_PENETRATION_INSET) : box;
    }

    private static boolean intersects(SimpleCollisionBox first, SimpleCollisionBox second, boolean bedrock) {
        if (!bedrock) return first.isIntersected(second);
        // The inset supplies the entire threshold; do not add COLLISION_EPSILON.
        return first.maxX > second.minX
                && first.minX < second.maxX
                && first.maxY > second.minY
                && first.minY < second.maxY
                && first.maxZ > second.minZ
                && first.minZ < second.maxZ;
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        handleMovePlayer(packet, event.answersTeleport());
    }
}
