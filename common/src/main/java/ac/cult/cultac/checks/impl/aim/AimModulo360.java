package ac.cult.cultac.checks.impl.aim;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.RotationListener;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.update.RotationUpdate;

// Based on Kauri AimA,
// I also discovered this flaw before open source Kauri, but did not want to open source its detection.
// It works on clients who % 360 their rotation.
//
// Entity#turn adds the mouse to the yaw without a limit, so a hand can turn as far in one tick as a wrapped yaw
// snaps. A wrapped yaw snaps against a turn that carries on in the next tick; a hand that swung back does not
// resume the turn it swung against.
@CheckData(
        name = "AimModulo360",
        stableKey = "cult.aim.modulo_360",
        description = "Sent a large yaw snap",
        decay = 0.005)
public class AimModulo360 extends Check implements RotationListener, ClientTickEndListener {
    private static final float SNAP = 320;
    private static final float TURN = 30;

    // The last client tick's yaw change; 0 when that tick sent no rotation.
    private float lastDeltaYaw;
    // The turn a snap went against, until the next client tick resumes it or drops it; 0 when none.
    private float turnBeforeSnap;
    private boolean rotatedThisTick;

    public AimModulo360(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        lastDeltaYaw = Float.NaN;
    }

    @Override
    public void process(final RotationUpdate rotationUpdate) {
        // Exempt for teleport or entering a vehicle due to rotation reset
        if (rotationUpdate.isTeleport() || player.vehicleData.wasVehicleSwitch) {
            lastDeltaYaw = 0;
            turnBeforeSnap = 0;
            return;
        }

        rotatedThisTick = true;
        float deltaYaw = rotationUpdate.getDeltaXRot();

        boolean resumed = turnBeforeSnap != 0 && isTurn(deltaYaw) && sameWay(deltaYaw, turnBeforeSnap);
        turnBeforeSnap = 0;
        if (resumed) {
            flag();
        } else {
            reward();
        }

        float toYaw = rotationUpdate.getTo().yaw();
        if (toYaw < 360
                && toYaw > -360
                && Math.abs(deltaYaw) > SNAP
                && isTurn(lastDeltaYaw)
                && !sameWay(deltaYaw, lastDeltaYaw)) {
            turnBeforeSnap = lastDeltaYaw;
        }
        lastDeltaYaw = deltaYaw;
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        // LocalPlayer#sendPosition sends no rotation on a tick that did not turn.
        if (!rotatedThisTick) {
            lastDeltaYaw = 0;
            turnBeforeSnap = 0;
        }
        rotatedThisTick = false;
    }

    private static boolean isTurn(float deltaYaw) {
        return deltaYaw != 0 && Math.abs(deltaYaw) < TURN;
    }

    private static boolean sameWay(float a, float b) {
        return (a > 0) == (b > 0);
    }
}
