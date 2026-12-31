package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * The turn a player_position with Relative#ROTATE_DELTA gives a kept velocity. PositionMoveRotation#calculateAbsolute
 * turns it by the difference between the look the client holds when it handles the packet and the packet's absolute
 * look. MouseHandler turns the player every frame and LocalPlayer#sendPosition reports a look once a tick, so no packet
 * shows that look: any pitch and yaw may be the source. Only the travel after the teleport moves by the turned velocity.
 */
public final class KeptVelocityTurn {
    /** The radians one entry of Mth's sine table spans. */
    private static final double MTH_STEP = Math.PI / 32768.0D;
    // Mth truncates the sine's and the cosine's index apart for a negative angle, which scales a turned length by this
    // much at most.
    private static final double MTH_SCALE = 1.0E-4D;
    // The table steps by which that scale can move the pitch solved from a length.
    private static final int MTH_SEARCH = 160;

    private final TeleportData teleport;

    private KeptVelocityTurn(TeleportData teleport) {
        this.teleport = teleport;
    }

    /** The turn {@code teleport} gives the velocity it keeps, or null when the packets show it or keep no velocity. */
    @Nullable
    static KeptVelocityTurn of(TeleportData teleport) {
        return teleport.turnsKeptVelocityFromLiveLook() ? new KeptVelocityTurn(teleport) : null;
    }

    /**
     * Adds to {@code start} the turns of {@code velocity}, a kept velocity turned from the last reported look, that move
     * nearest the reported position with the reported keys.
     */
    public void addStarts(CultPlayer player, List<PredVector> start, PredVector velocity, SimulationContext context) {
        Vec3 change = teleport.getDeltaMovement();
        Vec3 kept = teleport.keptVelocity(velocity);
        Vec3 target = context.getTarget().subtract(change);
        for (Vec3 input : SneakEdgeBackoff.travelInputs(player, context, velocity)) {
            for (Vec3 turned : turns(kept, target.x - input.x, target.z - input.z)) {
                start.add(velocity.withXYZ(
                        turned.x + change.x, turned.y + change.y, turned.z + change.z, "kept velocity turn"));
            }
        }
    }

    /**
     * {@code kept} after the Vec3#xRot and Vec3#yRot of every source look the packet leaves open whose x and z come
     * nearest {@code x}, {@code z}: solved for a continuous look, and for the entry of Mth's table next to it.
     */
    private List<Vec3> turns(Vec3 kept, double x, double z) {
        List<Vec3> turns = new ArrayList<>(8);
        double length = Math.hypot(x, z);
        for (Vec3 pitched : pitchTurns(kept, x, z)) {
            if (teleport.isRelativeYaw()) {
                turns.add(yaw(pitched, teleport.yawTurn()));
                continue;
            }
            double scale = length == 0.0D ? 0.0D : Math.hypot(pitched.x, pitched.z) / length;
            turns.add(length == 0.0D ? pitched : new Vec3(x * scale, pitched.y, z * scale));
            Vec3 tabled = tabledTurn(kept, pitched, x, z);
            if (tabled != null) turns.add(tabled);
        }
        return turns;
    }

    /** Vec3#xRot keeps x and the length of y and z; Vec3#yRot after it keeps y and the length of x and z. */
    private List<Vec3> pitchTurns(Vec3 kept, double x, double z) {
        if (teleport.isRelativePitch()) return List.of(pitch(kept, teleport.pitchTurn()));
        double length = Math.hypot(kept.y, kept.z);
        double side = teleport.isRelativeYaw()
                ? Math.clamp(yaw(new Vec3(x, 0.0D, z), -teleport.yawTurn()).z, -length, length)
                : Math.sqrt(Math.clamp(x * x + z * z - kept.x * kept.x, 0.0D, length * length));
        double height = Math.sqrt(Math.max(0.0D, length * length - side * side));
        List<Vec3> turns = new ArrayList<>(4);
        for (double y : new double[] {height, -height}) {
            for (double pitchedZ : new double[] {side, -side}) {
                Vec3 pitched = new Vec3(kept.x, y, pitchedZ);
                if (teleport.isRelativeYaw() && pitchedZ != side || !sourcePitchAllows(pitchTurn(kept, pitched))) continue;
                turns.add(pitched);
            }
        }
        return turns;
    }

    /** The turn through Mth's table nearest {@code x}, {@code z} next to {@code solved}; null when none comes near. */
    @Nullable
    private Vec3 tabledTurn(Vec3 kept, Vec3 solved, double x, double z) {
        double length = Math.hypot(x, z);
        int search = teleport.isRelativePitch() ? 0 : MTH_SEARCH;
        double pitchTurn = teleport.isRelativePitch() ? teleport.pitchTurn() : pitchTurn(kept, solved);
        Vec3 nearest = null;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (int step = -search; step <= search; step++) {
            double turn = search == 0 ? pitchTurn : entry(pitchTurn, step);
            if (search != 0 && !sourcePitchAllows(turn)) continue;
            Vec3 pitched = pitch(kept, (float) turn);
            if (Math.abs(Math.hypot(pitched.x, pitched.z) - length) > MTH_SCALE * length) continue;
            double yawTurn = Math.atan2(x * pitched.z - z * pitched.x, x * pitched.x + z * pitched.z);
            // The index of an angle depends on its full turns: the source yaw has those of the last reported one.
            yawTurn = teleport.yawTurn() + Math.IEEEremainder(yawTurn - teleport.yawTurn(), 2.0D * Math.PI);
            for (int yawStep = -2; yawStep <= 2; yawStep++) {
                Vec3 turned = yaw(pitched, (float) entry(yawTurn, yawStep));
                double distance = Math.hypot(turned.x - x, turned.z - z);
                if (distance >= nearestDistance) continue;
                nearest = turned;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    /** An angle in the middle of the table entry {@code step} after that of {@code angle}. */
    private double entry(double angle, int step) {
        return teleport.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4)
                ? (Math.rint(angle / MTH_STEP) + step) * MTH_STEP
                : (Math.floor(angle / MTH_STEP) + step + 0.5D) * MTH_STEP;
    }

    private Vec3 pitch(Vec3 vector, float turn) {
        return vector.xRot(teleport.getClientVersion(), turn);
    }

    private Vec3 yaw(Vec3 vector, float turn) {
        return vector.yRot(teleport.getClientVersion(), turn);
    }

    /** The angle of the Vec3#xRot that takes {@code kept} to {@code pitched}. */
    private static double pitchTurn(Vec3 kept, Vec3 pitched) {
        return Math.atan2(pitched.y, pitched.z) - Math.atan2(kept.y, kept.z);
    }

    /** Whether a look, whose pitch lies within -90 to 90, can give the Vec3#xRot of {@code turn}. */
    private boolean sourcePitchAllows(double turn) {
        double source = Math.IEEEremainder(teleport.getVelocityPitch() + Math.toDegrees(turn), 360.0D);
        return Math.abs(source) <= 90.0D + Math.toDegrees(MTH_STEP);
    }
}
