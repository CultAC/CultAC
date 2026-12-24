package ac.cult.cultac.checks.impl.breaking;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.EyePositions;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.checks.type.BlockBreakListener;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.PostFlyingBlockBreakListener;
import ac.cult.cultac.checks.type.RejectedTickListener;
import ac.cult.cultac.network.ForwardHold;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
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
        implements BlockBreakListener, PostFlyingBlockBreakListener, ClientTickEndListener, RejectedTickListener {
    private static final Verbose V = Verbose.of("[pre-flying|post-flying], action={digging}");

    // Once the player has flagged, its digs wait for the look they were made with and reach the server only if it hits.
    private double flagBuffer = 0;
    private final ClientVisibilityProcessor visibility;
    // From 26.3, a boat rider's breaks of this client tick and where its pick saw it from.
    private final List<TurnedBreak> turnedBreaks = new ArrayList<>();
    private final List<BlockBreak> heldDigs = new ArrayList<>();
    private int unreportedPickTick;
    private BlockPos unreportedPick;

    public RotationBreak(CultPlayer player, ClientVisibilityProcessor visibility) {
        super(player);
        this.visibility = visibility;
    }

    // No handler of this check would judge the digs it holds; unjudged, each reaches the server.
    @Override
    protected void onStop() {
        for (BlockBreak dig : heldDigs) hold().settle(dig, true);
        heldDigs.clear();
        turnedBreaks.clear();
    }

    @Override
    protected void onResume() {
        flagBuffer = 0;
        turnedBreaks.clear();
        unreportedPick = null;
    }

    // Minecraft#tick sends a dig from handleKeybinds, before LocalPlayer#sendPosition sends the look Minecraft#pick
    // made it with: no look held when the dig arrives can judge it.
    public void onBlockBreak(BlockBreak blockBreak) {
        if (!player.cameraEntity.isSelf()) return; // you don't send flying packets when spectating entities
        if (blockBreak.action == PlayerAction.ABORT_DESTROY_BLOCK) return; // falses

        if (flagBuffer > 0 && holdsDigs() && hold().gate(blockBreak) && mayStop()) heldDigs.add(blockBreak);
    }

    public void onPostFlyingBlockBreak(BlockBreak blockBreak) {
        if (!player.cameraEntity.isSelf()) return; // you don't send flying packets when spectating entities
        if (blockBreak.action == PlayerAction.ABORT_DESTROY_BLOCK) return; // falses

        List<Vec3> origins = player.compensatedEntities.pickPositions();
        if (player.rotationTurnedAfterPick()) {
            turnedBreaks.add(new TurnedBreak(blockBreak, origins));
            return;
        }
        judge(blockBreak, origins, player.xRot);
    }

    // After the tick's vehicle move and the riding tree's interpolation, which give the boat's turn and yaw.
    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        if (!heldDigs.isEmpty()) heldDigs.removeIf(dig -> !hold().gating(dig));
        if (turnedBreaks.isEmpty()) return;
        float yaw = player.yawBeforeRideTurn(player.xRot);
        if (!Float.isNaN(yaw)) {
            for (TurnedBreak turned : turnedBreaks) judge(turned.blockBreak(), turned.origins(), yaw);
        }
        turnedBreaks.clear();
    }

    @Override
    public void onRejectedTickMovement() {}

    /** The next tick picks again, with acceptedClientTick still this one's. */
    @Override
    public void onRejectedTickEnd(boolean movementArrived) {
        unreportedPick = null;
    }

    private void judge(BlockBreak blockBreak, List<Vec3> origins, float yaw) {
        boolean held = hold().gating(blockBreak);
        if (!heldDigs.isEmpty()) heldDigs.remove(blockBreak);
        if (didRayTraceHit(blockBreak, origins, blockBreak.eyeHeights, yaw)) {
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

    private boolean didRayTraceHit(BlockBreak blockBreak, List<Vec3> origins, List<Double> eyeHeights, float yaw) {
        boolean lookUnreported = player.lookUnreported();
        if (lookUnreported && !sharesUnreportedPick(blockBreak.position)) return false;
        SimpleCollisionBox box = new SimpleCollisionBox(blockBreak.position);

        // Start checking if player is in the block
        SimpleCollisionBox eyePositions = EyePositions.box(origins, eyeHeights);
        eyePositions.expand(player.getMovementThreshold());

        // If the player is inside a block, then they can ray trace through the block and hit the other side of the
        // block
        if (eyePositions.isIntersected(box)) {
            return true;
        }
        // End checking if the player is in the block

        // {yaw, pitch} pairs; the merged pipeline stores yaw in xRot and pitch in yRot
        List<float[]> possibleLookDirs = new ArrayList<>(
                Arrays.asList(new float[] {player.lastTickXRot, player.yRot}, new float[] {yaw, player.yRot}));

        // 1.9+ players could be a tick behind because we don't get skipped ticks
        possibleLookDirs.add(new float[] {player.lastTickXRot, player.lastTickYRot});

        List<SimpleCollisionBox> outline = visibility.outlineBoxes(blockBreak.position);
        if (lookUnreported) return anyLookHits(outline, origins, eyeHeights);
        for (Vec3 origin : origins) {
            for (double d : eyeHeights) {
                for (float[] lookDir : possibleLookDirs) {
                    Ray trace = new Ray(player, origin.x, origin.y + d, origin.z, lookDir[0], lookDir[1]);
                    if (ReachUtils.pickHits(player, blockBreak.position, outline, trace)) return true;
                }
            }
        }

        return false;
    }

    // Minecraft#tick runs pick(1.0F) once before handleKeybinds, so every dig of one client tick names its block.
    private boolean sharesUnreportedPick(BlockPos position) {
        int tick = player.packetStateData.acceptedClientTick;
        if (unreportedPick != null && unreportedPickTick == tick) return unreportedPick.equals(position);
        unreportedPickTick = tick;
        unreportedPick = position;
        return true;
    }

    // LocalPlayer#pick hits the outline within blockInteractionRange along some look from the eye.
    private boolean anyLookHits(List<SimpleCollisionBox> outline, List<Vec3> origins, List<Double> eyeHeights) {
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        for (Vec3 origin : origins) {
            for (double d : eyeHeights) {
                double eyeY = origin.y + d;
                for (SimpleCollisionBox box : outline) {
                    double dx = Math.max(0, Math.max(box.minX - origin.x, origin.x - box.maxX));
                    double dy = Math.max(0, Math.max(box.minY - eyeY, eyeY - box.maxY));
                    double dz = Math.max(0, Math.max(box.minZ - origin.z, origin.z - box.maxZ));
                    if (dx * dx + dy * dy + dz * dz < range * range) return true;
                }
            }
        }
        return false;
    }

    private record TurnedBreak(BlockBreak blockBreak, List<Vec3> origins) {}
}
