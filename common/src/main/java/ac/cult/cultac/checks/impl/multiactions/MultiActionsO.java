package ac.cult.cultac.checks.impl.multiactions;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.FormerName;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.RejectedTickListener;
import ac.cult.cultac.checks.type.RotationListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.update.RotationUpdate;
import ac.cult.cultac.utils.data.HeadRotation;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.CultMath;
import org.jetbrains.annotations.NotNull;

// cinematic camera doesn't apply in inventories.
@CheckData(
        name = "InventoryG",
        formerNames = @FormerName(name = "MultiActionsO", until = 2),
        stableKey = "cult.multiactions.inventory_rotation",
        description = "Rotating while in an inventory")
public class MultiActionsO extends Check
        implements RotationListener, ClientTickEndListener, RejectedTickListener {
    private static final float MAX_YAW_ROUNDING = 0.01F;

    // The look LocalPlayer#sendPosition last sent.
    private HeadRotation sentLook;
    // The answer to the last teleport, where it names the look the teleport gave, until the client's ticks send one.
    private HeadRotation answeredLook;
    // The last sent look, where the engine put it back over answeredLook with a screen open. The server still holds
    // answeredLook then, so sending any other look is a turn, this one included.
    private HeadRotation restoredLook;
    // CultPlayer#serverTurns at the last teleport answer.
    private int turnsAtAnswer;
    // From 26.3, a boat rider's Rot awaiting the tick end: the client sends it before the vehicle move that carries the
    // turn AbstractBoat#positionRider gave it this tick.
    private boolean boatLookPending;
    private float yawBefore;
    private float pitchBefore;
    private float sentYaw;
    private float sentPitch;
    // Before 26.3 LocalPlayer#tick sends the Rot from Entity#rideTick, before AbstractBoat#positionRider turns the
    // rider, so a tick's Rot carries the turn of the tick before: the boat ridden at the last tick end, the yaw held
    // then and the yaw positionRider left.
    private boolean boatLookSeen;
    private PacketEntity rideTickBoat;
    private float rideTickFromYaw;
    private float rideTickYaw;
    // False until a tick end records the ride tick, after tick ends went by unseen.
    private boolean rideTickKnown = true;

    public MultiActionsO(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        sentLook = null;
        answeredLook = null;
        restoredLook = null;
        boatLookPending = false;
        boatLookSeen = false;
        rideTickBoat = null;
        rideTickKnown = false;
    }

    @Override
    public void process(@NotNull RotationUpdate rotationUpdate) {
        HeadRotation from = rotationUpdate.getFrom();
        HeadRotation to = rotationUpdate.getTo();
        if (rotationUpdate.isTeleport()) {
            answeredLook = from.equals(to) || dropsWholeTurns(rotationUpdate.getGiven(), from, to) ? to : null;
            restoredLook = null;
            turnsAtAnswer = player.serverTurns;
            return;
        }
        boolean screenOpen = player.openWindow.mustBeOpen() && player.openWindow.getLocalPlayerTicksOpen() != 0;
        boolean riding = player.compensatedEntities.getSelf().inVehicle();
        // A look the server gave the client after the answer replaces the answer's.
        boolean turnedByServer = player.serverTurns != turnsAtAnswer;
        boolean restored = false;
        float pitchFrom = from.pitch();
        if (rotationUpdate.isSent()) {
            HeadRotation answered = answeredLook;
            restored = from.equals(restoredLook);
            answeredLook = null;
            restoredLook = null;
            if (!riding) sentLook = to;
            if (restored && !turnedByServer) {
                if (screenOpen && !to.equals(answered)) flagRotation();
                return;
            }
            if (!riding && !turnedByServer && from.equals(answered) && sameDirection(answered, to)) return;
            // A boat mount turns only the yaw, so the client still holds the answer's pitch.
            if (restored) pitchFrom = answered.pitch();
        } else if (!turnedByServer && !riding && from.equals(answeredLook) && to.equals(sentLook)) {
            // A move after the answer can carry no look, which is no turn. A passenger sends its look on
            // every tick.
            if (screenOpen && !from.equals(to)) restoredLook = to;
            return;
        }
        // LocalPlayer#sendChanges sends a passenger's Rot every tick, changed or not, where sendPosition only sends a
        // Rot that changed. A look that did not change is not a rotation, except the restored one: a turn from the look
        // the server gave.
        if (!screenOpen || from.equals(to) && !restored) return;
        // positionRider runs once per client tick, so only a tick's first Rot can carry a boat's turn.
        if (!boatLookSeen && ridesBoat()) {
            boatLookSeen = true;
            if (player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) {
                if (rideTickKnown
                        && (rotationUpdate.getTo().yaw() != rideTurnedYaw()
                                || rotationUpdate.getTo().pitch() != pitchFrom)) {
                    flagRotation();
                }
                return;
            }
            boatLookPending = true;
            yawBefore = player.yawBeforeLook;
            pitchBefore = pitchFrom;
            sentYaw = rotationUpdate.getTo().yaw();
            sentPitch = rotationUpdate.getTo().pitch();
            return;
        }
        flagRotation();
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        endTick();
    }

    private void endTick() {
        boatLookSeen = false;
        if (boatLookPending) {
            boatLookPending = false;
            if (!player.boatYawFollowsTurn()
                    || sentYaw != player.yawWithoutLook(yawBefore)
                    || sentPitch != pitchBefore) {
                flagRotation();
            }
        }
        rideTickBoat = ridesBoat() ? player.compensatedEntities.getSelf().getRiding() : null;
        rideTickFromYaw = player.xRot;
        rideTickYaw = rideTickBoat == null ? Float.NaN : player.yawAfterRideTick();
        rideTickKnown = true;
    }

    @Override
    public void onRejectedTickMovement() {}

    @Override
    public void onRejectedTickEnd(boolean movementArrived) {
        if (player.boatYawFollowsTurn()) {
            endTick();
            return;
        }
        // The boat's move was rejected too, which leaves the turn it gave the rider unknown.
        boatLookSeen = false;
        boatLookPending = false;
        rideTickKnown = false;
    }

    // The yaw a Rot before 26.3 sends without a mouse turn. ClientPacketListener#handleSetEntityPassengersPacket
    // turns a player newly aboard a boat to the boat's yaw, which no positionRider turns before the Rot.
    private float rideTurnedYaw() {
        if (player.compensatedEntities.getSelf().getRiding() == rideTickBoat
                && player.yawBeforeLook == rideTickFromYaw) {
            return rideTickYaw;
        }
        return player.yawBeforeLook;
    }

    // Some clients hold their yaw within half a turn of 0 and can count the whole turns into the looks they send. Their
    // answer names the given yaw without its whole turns, a float rounding of the larger yaw apart.
    private static boolean dropsWholeTurns(HeadRotation given, HeadRotation held, HeadRotation answer) {
        float rounding = Math.ulp(Math.max(Math.abs(given.yaw()), Math.abs(held.yaw())));
        return given.pitch() == answer.pitch()
                && Math.abs(answer.yaw()) <= 180.0F
                && Math.abs(CultMath.wrapDegrees((double) given.yaw() - answer.yaw()))
                        <= Math.min(rounding, MAX_YAW_ROUNDING);
    }

    // Yaws whole turns apart are one direction.
    private static boolean sameDirection(HeadRotation answered, HeadRotation sent) {
        boolean sentIsLarger = Math.abs(sent.yaw()) > Math.abs(answered.yaw());
        return answered.pitch() == sent.pitch()
                && (sentIsLarger
                        ? BadPacketsJ.sameYaw(answered.yaw(), sent.yaw())
                        : BadPacketsJ.sameYaw(sent.yaw(), answered.yaw()));
    }

    private boolean ridesBoat() {
        PacketEntity vehicle = player.compensatedEntities.getSelf().getRiding();
        return vehicle != null && vehicle.isBoat();
    }

    private void flagRotation() {
        if (flag() && shouldModifyPackets()) {
            player.closeInventorySafely();
        }
    }
}
