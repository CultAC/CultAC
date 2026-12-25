package ac.cult.cultac.checks.impl.breaking;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.EyePositions;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.checks.type.BlockBreakListener;
import ac.cult.cultac.checks.type.PostFlyingBlockBreakListener;
import ac.cult.cultac.checks.type.RejectedTickListener;
import ac.cult.cultac.network.ForwardHold;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.nmsutil.Ray;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import ac.grim.grimac.api.storage.verbose.Verbose;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@CheckData(
        name = "RotationBreak",
        stableKey = "cult.breaking.rotation_break",
        description = "Tried to break a block without looking at it",
        experimental = true)
public class RotationBreak extends Check
        implements BlockBreakListener, PostFlyingBlockBreakListener, RejectedTickListener {
    private static final Verbose V = Verbose.of("[pre-flying|post-flying], action={digging}");

    // Once the player has flagged, its digs wait for the look they were made with and reach the server only if it hits.
    private double flagBuffer = 0;
    private final ClientVisibilityProcessor visibility;
    private int unreportedPickTick;
    private BlockPos unreportedPick;

    public RotationBreak(CultPlayer player, ClientVisibilityProcessor visibility) {
        super(player);
        this.visibility = visibility;
    }

    @Override
    protected void onResume() {
        flagBuffer = 0;
        unreportedPick = null;
    }

    // Minecraft#tick sends a dig from handleKeybinds, before LocalPlayer#sendPosition sends the look Minecraft#pick
    // made it with: no look held when the dig arrives can judge it.
    public void onBlockBreak(BlockBreak blockBreak) {
        if (!player.cameraEntity.isSelf()) return; // you don't send flying packets when spectating entities
        if (player.inVehicle()) return; // falses
        if (blockBreak.action == PlayerAction.ABORT_DESTROY_BLOCK) return; // falses

        if (flagBuffer > 0 && holdsDigs()) hold().gate(blockBreak);
    }

    public void onPostFlyingBlockBreak(BlockBreak blockBreak) {
        boolean held = hold().gating(blockBreak);
        if (!player.cameraEntity.isSelf() // you don't send flying packets when spectating entities
                || player.inVehicle() // falses
                || blockBreak.action == PlayerAction.ABORT_DESTROY_BLOCK) {
            if (held) hold().settle(blockBreak, true);
            return;
        }

        if (didRayTraceHit(blockBreak)) {
            flagBuffer = Math.max(0, flagBuffer - 0.1);
            hold().settle(blockBreak, true);
            return;
        }
        flagBuffer = 1;
        boolean drop = flag(V.write(verbose()).bool(held).uint(VerboseCodecs.digging(blockBreak.action)))
                && shouldModifyPackets();
        if (!held) return;
        hold().settle(blockBreak, !drop);
        if (drop) player.onPacketCancel();
    }

    @Override
    public void onRejectedTickMovement() {}

    /** The next tick picks again, with acceptedClientTick still this one's. */
    @Override
    public void onRejectedTickEnd(boolean movementArrived) {
        unreportedPick = null;
    }

    // Minecraft#tick ends every client tick with ServerboundClientTickEndPacket, which bounds the hold
    private boolean holdsDigs() {
        return shouldModifyPackets()
                && !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && player.user.getCultConnection().packets().observed().supports(ServerboundPackets.CLIENT_TICK_END);
    }

    private ForwardHold hold() {
        return player.user.getCultConnection().forwardHold();
    }

    private boolean didRayTraceHit(BlockBreak blockBreak) {
        boolean lookUnreported = player.lookUnreported();
        if (lookUnreported && !sharesUnreportedPick(blockBreak.position)) return false;
        SimpleCollisionBox box = new SimpleCollisionBox(blockBreak.position);

        // Start checking if player is in the block
        SimpleCollisionBox eyePositions = EyePositions.box(player, player.getPossibleEyeHeights());
        eyePositions.expand(player.getMovementThreshold());

        // If the player is inside a block, then they can ray trace through the block and hit the other side of the
        // block
        if (eyePositions.isIntersected(box)) {
            return true;
        }
        // End checking if the player is in the block

        // {yaw, pitch} pairs; the merged pipeline stores yaw in xRot and pitch in yRot
        List<float[]> possibleLookDirs = new ArrayList<>(
                Arrays.asList(new float[] {player.lastTickXRot, player.yRot}, new float[] {player.xRot, player.yRot}));

        // 1.9+ players could be a tick behind because we don't get skipped ticks
        possibleLookDirs.add(new float[] {player.lastTickXRot, player.lastTickYRot});

        List<SimpleCollisionBox> outline = visibility.outlineBoxes(blockBreak.position);
        if (lookUnreported) return anyLookHits(outline);
        for (double d : player.getPossibleEyeHeights()) {
            for (float[] lookDir : possibleLookDirs) {
                Ray trace = new Ray(player, player.x, player.y + d, player.z, lookDir[0], lookDir[1]);
                if (ReachUtils.pickHits(player, blockBreak.position, outline, trace)) return true;
            }
        }

        return false;
    }

    // Minecraft#tick runs pick(1.0F) once before handleKeybinds, so every dig of one client tick names its block
    private boolean sharesUnreportedPick(BlockPos position) {
        int tick = player.packetStateData.acceptedClientTick;
        if (unreportedPick != null && unreportedPickTick == tick) return unreportedPick.equals(position);
        unreportedPickTick = tick;
        unreportedPick = position;
        return true;
    }

    // LocalPlayer#pick hits the outline within blockInteractionRange along some look from the eye
    private boolean anyLookHits(List<SimpleCollisionBox> outline) {
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        for (double d : player.getPossibleEyeHeights()) {
            double eyeY = player.y + d;
            for (SimpleCollisionBox box : outline) {
                double dx = Math.max(0, Math.max(box.minX - player.x, player.x - box.maxX));
                double dy = Math.max(0, Math.max(box.minY - eyeY, eyeY - box.maxY));
                double dz = Math.max(0, Math.max(box.minZ - player.z, player.z - box.maxZ));
                if (dx * dx + dy * dy + dz * dz < range * range) return true;
            }
        }
        return false;
    }
}
