package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.BedrockSupported;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.ReadsRide;
import ac.cult.cultac.checks.impl.movement.GhostBlockMitigator;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.UnsentSlotStart;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientBlockProperties;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import java.util.ArrayList;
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
        if (!bedrock) seatTaken = player.compensatedEntities.lastRideTickSeat();
    }

    SimpleCollisionBox oldBox = null;
    /** The scale of the box the last Java prediction travelled with; NaN once its move is checked. */
    float travelScale = Float.NaN;
    /** The entity state that prediction collided with, held as long; null where none owns the next move. */
    private JavaCollisionState travelActor;
    // Read only within one checkMovement call; never stored.
    private final SimpleCollisionBox newBoxScratch = new SimpleCollisionBox();
    // The ride-tick seat oldBox last started from or an accepted teleport replaced; each seat is a fresh Vec3.
    private Vec3 seatTaken;

    private void handleMovePlayer(ServerboundMovePlayer packet, boolean teleport) {
        // Geyser projections must neither check movement nor replace auth-input history.
        if (player.isBedrockMovement()) return;
        // Entity#positionRider seats a rider with setPos and client-side stopRiding leaves it there, so the first
        // move off a vehicle starts on the seat the last ride tick gave it, whatever blocks that seat overlaps.
        // An accepted teleport moves the client off that seat.
        Vec3 seat = player.compensatedEntities.lastRideTickSeat();
        boolean riding = player.inVehicle();
        if (seat != null && seat != seatTaken && !teleport && !riding) oldBox = boxAt(seat, 1.8f, false);
        if (teleport || !riding) seatTaken = seat;
        ServerboundMovePlayer flying = packet;
        if (!flying.hasPosition()) return;

        checkMovement(new Vec3(flying.x(), flying.y(), flying.z()), false, teleport);
    }

    @Override
    public void onPredictionComplete(PredictionComplete complete) {
        travelScale = Float.NaN;
        travelActor = null;
        var result = complete.getPredictionResult();
        if (result == null) return;
        if (result.isTeleport()) {
            // ClientPacketListener#handleMovePlayer moves the client off the seat its last ride tick gave it. From
            // 26.3 the answer is ServerboundAcceptTeleportationPacket, which reaches no move handler.
            if (!player.isBedrockMovement()) seatTaken = player.compensatedEntities.lastRideTickSeat();
            if (result.getSetBackData() != null) {
                oldBox = boxAt(result.getSetBackData().getLocation(), 1.8f, player.isBedrockMovement());
            }
            return;
        }
        var context = result.getSimulationContext();
        if (!player.isBedrockMovement()) {
            // Before 26.3, pistons and later-ticking shulkers move the player after its report.
            // The runner carries those moves into this travel's physical start. The previous
            // report can still be outside a block the player already overlaps after that pass.
            // LivingEntity#tick runs aiStep before refreshDirtyAttributes: a changed scale attribute resizes the box
            // only after this travel, which moved the box of the scale before it.
            if (context != null) {
                travelScale = context.getScale();
                // PowderSnowBlock#getCollisionShape reads Entity#fallDistance, which Entity#move adds the travel to only
                // after Entity#collide.
                if (context.getVehicle() == null && result.getInitialStartingVel() != null)
                    travelActor = JavaFallDistance.beforeMove(player, context, result.getInitialStartingVel());
                oldBox = boxAt(new SimpleCollisionBox(), context.getStart(), 1.8f, false, travelScale);
            }
            // LocalPlayer#sendPosition withholds a position within 2.0E-4 of xLast, which
            // ClientPacketListener#handleMovePlayer leaves where the last tick sent it: such a tick still moves the box.
            Vec3 withheld = complete.getWithheldPosition();
            if (withheld != null) checkMovement(withheld, false, complete.isExempt());
            return;
        }
        if (context == null || !context.hasTrustedAuthoredInput() || context.getBedrockInput() == null) return;

        checkMovement(
                context.getEnd(),
                true,
                complete.isTeleport() || context.isBedrockTeleportTick() || complete.isExempt());
    }

    private void checkMovement(Vec3 location, boolean bedrock, boolean teleportOrExempt) {
        SimpleCollisionBox historyBox = boxAt(location, 1.8f, bedrock);
        float travelled = travelScale;
        JavaCollisionState actor = travelActor;
        travelScale = Float.NaN;
        travelActor = null;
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

        // A prediction already left the box its travel started with. Without one, the client has resized the last
        // checked box in place, Entity#refreshDimensions on Java and a received scale on Bedrock: compare against
        // that resized history, including after shrinking.
        boolean predicted = !Float.isNaN(travelled);
        if (!predicted && oldBox != null) {
            double feetY = bedrock ? oldBox.minY + BEDROCK_PENETRATION_INSET : oldBox.minY;
            oldBox = boxAt(
                    new Vec3((oldBox.minX + oldBox.maxX) / 2.0, feetY, (oldBox.minZ + oldBox.maxZ) / 2.0),
                    1.8f,
                    bedrock);
        }
        SimpleCollisionBox newBox = predicted
                ? boxAt(newBoxScratch, location, 0.6f, false, travelled)
                : boxAt(newBoxScratch, location, 0.6f, bedrock);

        List<SimpleCollisionBox> boxes = new ArrayList<>();
        SimpleCollisionBox savedBox = player.boundingBox;
        try {
            // Bedrock callbacks run before position commit; query dynamic shapes at the destination.
            if (bedrock) player.boundingBox = boxAt(location, 1.8f, false);
            double bottom = bedrock ? location.y : player.y;
            if (actor == null) Collisions.getCollisionBoxes(player, newBox, boxes, false, bottom);
            else Collisions.getCollisionBoxes(player, newBox, boxes, false, bottom, actor);
        } finally {
            player.boundingBox = savedBox;
        }

        Map<BlockPos, GhostBlockMitigator.GhostData> ghostDataMap = player.getGhostBlockMitigator().unknownStuff;
        boolean hasGhostBlocks = !ghostDataMap.isEmpty();

        for (int i = 0, size = boxes.size(); i < size; i++) {
            SimpleCollisionBox box = boxes.get(i);
            if (intersects(newBox, box, bedrock) && !intersects(oldBox, box, bedrock)) {
                if (!bedrock && isMovingBlock(player, box)) continue;
                BlockPos blockPos = BlockPos.containing(
                        (box.minX + box.maxX) / 2, (box.minY + box.maxY) / 2, (box.minZ + box.maxZ) / 2);
                int state = player.compensatedWorld.getBlockStateIdAt(blockPos);
                // We don't attempt to calculate the many ways a block can be updated
                if (ClientBlockProperties.isConnectingBlock(state)) {
                    continue;
                }

                // Simply resync if the player has ghost blocks.
                if (!bedrock && entersNothingInClientLevel(newBox, location)) {
                    player.getSetbackTeleportUtil().executeForceResync("client blocks");
                } else if (hasGhostBlocks) {
                    final SetbackTeleportUtil setbackUtil = player.getSetbackTeleportUtil();
                    setbackUtil.executeForceResync("phase");
                } else if (flagWithSetback()
                        && player.getSetbackTeleportUtil().isDebug()) {
                    final String playerName = player.getName();
                    LogUtil.info(playerName + "'s box is " + newBox);
                    LogUtil.info(playerName + "'s box was " + oldBox);
                    LogUtil.info(playerName + " | Block box is " + box);
                }
                return;
            }
        }

        oldBox = historyBox;
    }

    /**
     * Whether {@code box} is the collision of a block a piston is moving: the block the scan took it from is a
     * MOVING_PISTON. PistonMovingBlockEntity#moveEntityByPiston moves entities with NOCLIP for blocks moving the same way,
     * as fixEntityWithinPistonBase does pushing an entity out of a retracting base into the blocks it pulls, so a piston
     * can leave the player inside one. Simulation checks movement against them; every other block stays Phase's.
     */
    public static boolean isMovingBlock(CultPlayer player, SimpleCollisionBox box) {
        if (!(box instanceof VoxelShapeCollisionBox collider) || !collider.isTranslated()) return false;
        BlockPos source = new BlockPos((int) collider.offsetX(), (int) collider.offsetY(), (int) collider.offsetZ());
        return BlockIds.is(player.compensatedWorld.getBlockStateIdAt(source), BlockIds.MOVING_PISTON);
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
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        world.setClientOnlyView(true);
        try {
            Collisions.getCollisionBoxes(player, newBox, boxes, false, player.y);
        } finally {
            world.setClientOnlyView(false);
        }
        for (int i = 0, size = boxes.size(); i < size; i++) {
            SimpleCollisionBox box = boxes.get(i);
            if (!intersects(newBox, box, false) || intersects(oldBox, box, false)) continue;
            if (broken) world.unsentSlotStart().releaseBroken();
            return false;
        }
        return true;
    }

    private SimpleCollisionBox boxAt(Vec3 location, float height, boolean bedrock) {
        return boxAt(new SimpleCollisionBox(), location, height, bedrock);
    }

    private SimpleCollisionBox boxAt(SimpleCollisionBox out, Vec3 location, float height, boolean bedrock) {
        return boxAt(out, location, height, bedrock, player.dimensionScale);
    }

    private SimpleCollisionBox boxAt(
            SimpleCollisionBox out, Vec3 location, float height, boolean bedrock, float scale) {
        SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                out, location.x, location.y, location.z, 0.6f * scale, height * scale);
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
