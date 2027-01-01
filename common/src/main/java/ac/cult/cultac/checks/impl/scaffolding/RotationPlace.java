package ac.cult.cultac.checks.impl.scaffolding;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.EyePositions;
import ac.cult.cultac.checks.type.BlockPlaceCheck;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.network.ForwardHold;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Ray;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import ac.grim.grimac.api.storage.verbose.Verbose;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.joml.Vector3f;

@CheckData(
        name = "RotationPlace",
        stableKey = "cult.scaffolding.rotation_place",
        description = "Placed a block while not looking at it")
public class RotationPlace extends BlockPlaceCheck implements ClientTickEndListener {
    private static final Verbose V = Verbose.of("[pre-flying|post-flying]");

    // Once the player has flagged, its use-ons wait for the look they were made with and reach the server only if it
    // hits.
    private double flagBuffer = 0;
    private final ClientVisibilityProcessor visibility;
    // From 26.3, a boat rider's places of this client tick and where its pick saw it from.
    private final List<TurnedPlace> turnedPlaces = new ArrayList<>();
    private final List<BlockPlace> heldPlaces = new ArrayList<>();

    public RotationPlace(CultPlayer player, ClientVisibilityProcessor visibility) {
        super(player);
        this.visibility = visibility;
    }

    // No handler of this check would judge the use-ons it holds; unjudged, each reaches the server.
    @Override
    protected void onStop() {
        for (BlockPlace place : heldPlaces) hold().settle(place, true);
        heldPlaces.clear();
        turnedPlaces.clear();
    }

    @Override
    protected void onResume() {
        flagBuffer = 0;
        turnedPlaces.clear();
    }

    // Minecraft#tick sends a use-on from handleKeybinds, before LocalPlayer#sendPosition sends the look Minecraft#pick
    // made it with: no look held when the use-on arrives can judge it.
    @Override
    public void onBlockPlace(final BlockPlace place) {
        if (place.getMaterial() == BlockIds.SCAFFOLDING) return;
        if (!player.cameraEntity.isSelf()) return; // you don't send flying packets when spectating entities
        if (flagBuffer > 0 && holdsPlaces() && hold().gate(place) && mayStop()) heldPlaces.add(place);
    }

    // Use post flying because it has the correct rotation, and can't false easily.
    @Override
    public void onPostFlyingBlockPlace(BlockPlace place) {
        if (place.getMaterial() == BlockIds.SCAFFOLDING) return;
        if (!player.cameraEntity.isSelf()) return; // you don't send flying packets when spectating entities

        List<Vec3> origins = player.compensatedEntities.pickPositions();
        if (player.rotationTurnedAfterPick()) {
            turnedPlaces.add(new TurnedPlace(place, origins));
            return;
        }
        judge(place, origins, player.xRot);
    }

    // After the tick's vehicle move and the riding tree's interpolation, which give the boat's turn and yaw.
    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        if (!heldPlaces.isEmpty()) heldPlaces.removeIf(place -> !hold().gating(place));
        if (turnedPlaces.isEmpty()) return;
        float yaw = player.yawBeforeRideTurn(player.xRot);
        if (!Float.isNaN(yaw)) {
            for (TurnedPlace turned : turnedPlaces) judge(turned.place(), turned.origins(), yaw);
        }
        turnedPlaces.clear();
    }

    private void judge(BlockPlace place, List<Vec3> origins, float yaw) {
        boolean held = hold().gating(place);
        if (!heldPlaces.isEmpty()) heldPlaces.remove(place);
        // Ray trace to try and hit the target block.
        if (didRayTraceHit(place, origins, place.eyeHeights, yaw)) {
            flagBuffer = Math.max(0, flagBuffer - 0.1);
            hold().settle(place, true);
            return;
        }
        flagBuffer = 1;
        boolean drop = flag(V.write(verbose()).bool(held)) && shouldModifyPackets() && shouldCancel();
        if (!held) return;
        hold().settle(place, !drop);
        if (drop) player.onPacketCancel();
    }

    // Minecraft#tick ends every client tick with ServerboundClientTickEndPacket, which bounds the hold
    private boolean holdsPlaces() {
        return shouldModifyPackets()
                && cancelVL >= 0
                && !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && player.user.getCultConnection().packets().observed().supports(ServerboundPackets.CLIENT_TICK_END);
    }

    private ForwardHold hold() {
        return player.user.getCultConnection().forwardHold();
    }

    private boolean didRayTraceHit(
            BlockPlace place, List<Vec3> origins, List<Double> possibleEyeHeights, float yaw) {
        boolean lookUnreported = player.lookUnreported();
        if (lookUnreported && !visibility.sharesUnreportedPick(place.getPlacedAgainstBlockLocation())) return false;
        SimpleCollisionBox box = new SimpleCollisionBox(place.getPlacedAgainstBlockLocation());

        List<Vector3f> possibleLookDirs = new ArrayList<>(Arrays.asList(
                new Vector3f(yaw, player.yRot, 0), new Vector3f(player.lastTickXRot, player.yRot, 0)));

        // Start checking if player is in the block
        SimpleCollisionBox eyePositions = EyePositions.box(origins, possibleEyeHeights);
        eyePositions.expand(player.getMovementThreshold());

        // If the player is inside a block, then they can ray trace through the block and hit the other side of the
        // block
        if (eyePositions.isIntersected(box)) {
            return true;
        }
        // End checking if the player is in the block

        // 1.9+ players could be a tick behind because we don't get skipped ticks
        possibleLookDirs.add(new Vector3f(player.lastTickXRot, player.lastTickYRot, 0));

        List<SimpleCollisionBox> outline = visibility.outlineBoxes(place.getPlacedAgainstBlockLocation());
        if (lookUnreported) return visibility.anyLookHits(outline, origins, possibleEyeHeights);
        for (Vec3 origin : origins) {
            for (double d : possibleEyeHeights) {
                for (Vector3f lookDir : possibleLookDirs) {
                    Ray trace = new Ray(player, origin.x, origin.y + d, origin.z, lookDir.x, lookDir.y);
                    if (ReachUtils.pickHits(player, place.getPlacedAgainstBlockLocation(), outline, trace))
                        return true;
                }
            }
        }

        return visibility.headLookPicks(place.getPlacedAgainstBlockLocation(), outline, origins, possibleEyeHeights);
    }

    private record TurnedPlace(BlockPlace place, List<Vec3> origins) {}
}
