package ac.cult.cultac.checks.impl.breaking;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.EyePositions;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.checks.type.BlockBreakListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.visibility.CameraEyeHeight;
import ac.cult.cultac.utils.visibility.ClientVisibility;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseTags;
import java.util.List;

@CheckData(
        name = "PositionBreakA",
        stableKey = "cult.breaking.position_break_a",
        description = "Tried to break a block face from an impossible eye position")
public class PositionBreakA extends Check implements BlockBreakListener {
    private static final Verbose V = Verbose.of("action={digging}, face={face}");

    private final ClientVisibilityProcessor visibility;
    private boolean didLastMovementIncludePosition;

    public PositionBreakA(CultPlayer player, ClientVisibilityProcessor visibility) {
        super(player);
        this.visibility = visibility;
    }

    @Override
    protected void onResume() {
        didLastMovementIncludePosition = false;
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        didLastMovementIncludePosition = packet.hasPosition();
    }

    public void onBlockBreak(BlockBreak blockBreak) {
        if (player.inVehicle()
                || blockBreak.action == PlayerAction.ABORT_DESTROY_BLOCK
                || BlockIds.is(blockBreak.block, BlockIds.REDSTONE_WIRE)) return;

        List<SimpleCollisionBox> boxes = blockBreak.getBoxes();
        // No ray hits a block without an outline. AirLiquidBreak judges a dig of what an instant break left.
        if (boxes.isEmpty()) return;
        SimpleCollisionBox combined = blockBreak.getCombinedBox(boxes);

        // VoxelShape#clip returns an inside hit, on any face, when eye + 0.001 * (rayEnd - eye) lies in any box of the
        // outline. The pick ray is a unit view vector times the pick range, so that point is within
        // 0.001 * range of the eye.
        double insideSample = 0.001 * visibility.maxPickRange();
        // GameRenderer#pick casts from the camera. A change pending its trailing proof can leave either camera.
        if (!player.cameraEntity.isSelf()) {
            for (var camera : player.cameraEntity.getPossibilities()) {
                if (camera == player.compensatedEntities.getSelf()) continue;
                if (player.compensatedEntities.isUntrackedRider(camera)) return;
                for (var box : camera.getPossibleMovementCollisionBoxCandidates()) {
                    var eye = CameraEyeHeight.eye(camera, player.getClientVersion(), box);
                    var point = new SimpleCollisionBox(eye.x, eye.y, eye.z, eye.x, eye.y, eye.z);
                    if (!impossible(blockBreak, point, boxes, combined, insideSample)
                            || ClientVisibility.insideInteractionHit(player, blockBreak, boxes, eye, insideSample)) return;
                }
            }
        }

        var position = player.pickPosition();
        var heights = player.getPossibleEyeHeights();
        SimpleCollisionBox eyePositions = EyePositions.box(position, heights);
        if (!didLastMovementIncludePosition) {
            eyePositions.expand(player.getMovementThreshold());
        }

        if (!impossible(blockBreak, eyePositions, boxes, combined, insideSample)) return;
        for (double height : heights) {
            if (ClientVisibility.insideInteractionHit(player, blockBreak, boxes, position.add(0, height, 0), insideSample))
                return;
        }
        reject(blockBreak);
    }

    private static boolean impossible(
            BlockBreak blockBreak, SimpleCollisionBox eyePositions, List<SimpleCollisionBox> boxes,
            SimpleCollisionBox combined, double insideSample) {
        SimpleCollisionBox samples = eyePositions.copy().expand(Math.nextUp(insideSample));
        if (boxes.stream().anyMatch(samples::isIntersected)) {
            return false;
        }

        // Compare the player's possible eye positions against the clicked face
        return switch (blockBreak.face) {
            case NORTH -> eyePositions.minZ > combined.minZ; // Z- face
            case SOUTH -> eyePositions.maxZ < combined.maxZ; // Z+ face
            case EAST -> eyePositions.maxX < combined.maxX; // X+ face
            case WEST -> eyePositions.minX > combined.minX; // X- face
            case UP -> eyePositions.maxY < combined.maxY; // Y+ face
            case DOWN -> eyePositions.minY > combined.minY; // Y- face
            default -> false;
        };
    }

    private void reject(BlockBreak blockBreak) {
        if (flag(V.write(verbose())
                        .uint(VerboseCodecs.digging(blockBreak.action))
                        .uint(VerboseTags.enumId(blockBreak.face)))
                && shouldModifyPackets()) {
            blockBreak.cancel();
        }
    }
}
