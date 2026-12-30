package ac.cult.cultac.utils.anticheat.update;

import ac.cult.cultac.checks.impl.aim.processor.AimProcessor;
import ac.cult.cultac.utils.data.HeadRotation;
import lombok.Getter;
import lombok.Setter;

@Getter
public final class RotationUpdate {
    private HeadRotation from, to;

    @Setter
    private AimProcessor processor;

    private float deltaYRot, deltaXRot;
    // The look a teleport gave the client, of the teleport this rotation answers; null for one the player turned to.
    private final HeadRotation given;
    // False for the last sent look the engine holds a client to when its movement carries none.
    private final boolean sent;
    private double sensitivityX, sensitivityY;

    public RotationUpdate(HeadRotation from, HeadRotation to, float deltaXRot, float deltaYRot) {
        this(from, to, deltaXRot, deltaYRot, null, true);
    }

    public RotationUpdate(
            HeadRotation from, HeadRotation to, float deltaXRot, float deltaYRot, HeadRotation given, boolean sent) {
        this.from = from;
        this.given = given;
        this.sent = sent;
        this.to = to;
        // Two finite wire rotations can still overflow when subtracted as floats.
        this.deltaXRot = Float.isFinite(deltaXRot) ? deltaXRot : finiteDifference(to.yaw(), from.yaw());
        this.deltaYRot = Float.isFinite(deltaYRot) ? deltaYRot : finiteDifference(to.pitch(), from.pitch());
    }

    /** A teleport answer set this rotation. */
    public boolean isTeleport() {
        return given != null;
    }

    public static float finiteDifference(float end, float start) {
        float difference = end - start;
        return Float.isFinite(difference) ? difference : finiteFloat((double) end - start);
    }

    public static float finiteFloat(double value) {
        if (Double.isNaN(value)) return 0;
        if (value > Float.MAX_VALUE) return Float.MAX_VALUE;
        if (value < -Float.MAX_VALUE) return -Float.MAX_VALUE;
        return (float) value;
    }

    public float getDeltaXRotABS() {
        return Math.abs(deltaXRot);
    }

    public float getDeltaYRotABS() {
        return Math.abs(deltaYRot);
    }
}
