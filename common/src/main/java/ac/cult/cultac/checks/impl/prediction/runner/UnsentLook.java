package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.utils.anticheat.StringReturner;
import ac.cult.cultac.utils.data.TeleportData;
import java.util.ArrayList;
import java.util.List;

/**
 * A look the client turned to without sending it, and the verdict of the ticks it moved with that look.
 *
 * <p>A teleport answer turns the client while LocalPlayer#sendPosition still compares its look with the last one it
 * sent, so a position-only move after it is judged with that last sent look. Only the first tick movement after a
 * teleport answer starts a turn. A look the engine holds for any other reason starts no turn. While the turn is unsent,
 * a tick the last sent look flags is also predicted with the turned look.
 *
 * <p>A look the teleport itself states has reached the server in the client's answer. The first move that only that
 * look leaves without a flag takes it for every tick until the client sends a rotation or answers another teleport,
 * whichever look those ticks fit. That rotation, however late, settles the flags the first of them held back. A teleport
 * that leaves the client's look alone leaves a stated look stated.
 *
 * <p>A relative rotation leaves the client a look it chose itself. Such a turn starts only once the LocalPlayer's ticks
 * have sent a look: a new LocalPlayer's last sent look is its field default, not one the client sent. A client that
 * moves with it and sends it some ticks later proves the look it moved with by that later rotation. When the turned
 * look leaves fewer flags, the tick takes that prediction and the flags only the last sent look raised wait for the
 * client's next rotation.
 *
 * <p>The next rotation proves the turned look when it lies nearer the turned yaw than the last sent one: the waiting
 * flags are dropped. Any other rotation raises the waiting flags on the tick that settles them, unless the teleport
 * stated a look within {@link #MOUSE_TURN} of the last sent one: a mouse moved from either look reaches the other. A new
 * turn or teleport before any rotation raises those of a relative turn and drops those of a stated one. A relative turn
 * left unsent for {@link #MAX_TICKS} predicted ticks proves nothing: its waiting flags are raised and later ticks are
 * judged with the last sent look. Flags due on an exempt tick are raised on the next tick that is not exempt.
 */
public final class UnsentLook {
    /** Predicted client ticks a turn waits for the rotation that proves it. */
    public static final int MAX_TICKS = 20;
    /** Degrees an ordinary mouse move turns the client within one tick. */
    static final double MOUSE_TURN = 15.0D;
    /** Java clients move in doubles, so a look that explains a move leaves no offset above this. */
    private static final double EXACT_OFFSET = 1.0E-5D;

    private float yaw = Float.NaN;
    private float pitch = Float.NaN;
    private float sentYaw = Float.NaN;
    private float rotationSent = Float.NaN;
    private int ticksHeld;
    private boolean teleportAnswered;
    /** The last answered teleport that states both rotations itself, while the client has sent no look since. */
    private TeleportData stating;
    /** Whether the turned look is the one the teleport stated. */
    private boolean stated;
    /** Whether a move took the stated look. */
    private boolean taken;
    private boolean lookSent;
    private final List<Waiting> waiting = new ArrayList<>(4);
    private final List<Waiting> due = new ArrayList<>(4);

    private record Waiting(Check check, StringReturner verbose, double severity) {}

    /**
     * A tick movement without a rotation, which the engine judges with the last sent look {@code sentYaw} while the
     * client was turned to {@code yaw}/{@code pitch}.
     */
    public void turnedWithoutSending(float yaw, float pitch, float sentYaw) {
        if (!this.teleportAnswered) return;
        boolean stated = this.states(yaw, pitch);
        if (!stated && !this.lookSent) return;
        this.leave();
        this.stated = stated;
        this.taken = false;
        this.yaw = yaw;
        this.pitch = pitch;
        this.sentYaw = sentYaw;
        this.rotationSent = Float.NaN;
        this.ticksHeld = 0;
    }

    /** A tick movement carrying the client's look; the first one of a turn settles it. */
    public void rotationSent(float yaw) {
        this.lookSent = true;
        this.stating = null;
        if (this.holds()) this.rotationSent = yaw;
    }

    /** A tick movement, after {@link #rotationSent} or {@link #turnedWithoutSending} saw it. */
    public void tickMovementSent() {
        this.teleportAnswered = false;
    }

    /**
     * The acceptance of {@code teleport}: the turn the waiting flags wait on is over, and the answer may turn the
     * client.
     */
    public void teleportAnswered(TeleportData teleport) {
        this.interrupted();
        this.teleportAnswered = true;
        if (teleport != null && !teleport.isPositionOnly() && statesRotation(teleport.getFlags())) {
            this.stating = teleport;
        }
    }

    private static boolean statesRotation(RelativeFlag flags) {
        return !flags.isSet(RelativeFlag.Y_ROT.getMask()) && !flags.isSet(RelativeFlag.X_ROT.getMask());
    }

    /** A new LocalPlayer, which has sent no look yet: the turn the waiting flags wait on is over. */
    public void localPlayerCreated() {
        this.interrupted();
        this.lookSent = false;
        this.stating = null;
    }

    /** The turn the waiting flags wait on is over. */
    public void interrupted() {
        this.teleportAnswered = false;
        this.leave();
        this.yaw = Float.NaN;
        this.rotationSent = Float.NaN;
    }

    /** Whether this tick movement carries no rotation while the client's turn is unsent. */
    public boolean holds() {
        return !Float.isNaN(this.yaw) && Float.isNaN(this.rotationSent);
    }

    /** Whether the client, which has sent no look since, holds the look its last answered teleport stated. */
    public boolean states(float yaw, float pitch) {
        return this.stating != null && yaw == this.stating.getFinalYaw() && pitch == this.stating.getFinalPitch();
    }

    /** Whether the turn {@link #holds} is to a look the teleport stated. */
    boolean holdsStated() {
        return this.stated && this.holds();
    }

    /** Whether an earlier move of the turn took the look the teleport stated. */
    boolean taken() {
        return this.taken;
    }

    float yaw() {
        return this.yaw;
    }

    float pitch() {
        return this.pitch;
    }

    /**
     * Whether {@code turned}, the tick predicted with the turned look, leaves fewer flags than {@code sent}, the tick
     * predicted with the last sent look: it raises no flag {@code sent} does not and no larger offset.
     */
    static boolean explains(PredictionResult sent, PredictionResult turned) {
        if (sent.isExempt() || turned.isExempt()) return false;
        if (turned.getOffset() > Math.max(sent.getOffset(), EXACT_OFFSET)) return false;
        for (PredictionResult.Flag flag : turned.getFlags()) {
            if (!sent.hasFlag(flag.getCheck().getClass())) return false;
        }
        for (PredictionResult.Flag flag : sent.getFlags()) {
            if (!turned.hasFlag(flag.getCheck().getClass())) return true;
        }
        return false;
    }

    /**
     * The tick takes {@code turned}, and a look the teleport stated that leaves it no flag is taken for the rest of the
     * turn. The flags {@code sent} raises that {@code turned} does not wait, each check's most severe one.
     */
    void withhold(PredictionResult sent, PredictionResult turned) {
        if (this.stated && turned.getFlags().isEmpty()) this.taken = true;
        for (PredictionResult.Flag flag : sent.getFlags()) {
            if (turned.hasFlag(flag.getCheck().getClass())) continue;
            keepMostSevere(this.waiting, new Waiting(flag.getCheck(), flag.getVerbose(), flag.getSeverity()));
        }
    }

    private static void keepMostSevere(List<Waiting> flags, Waiting flag) {
        for (int i = 0; i < flags.size(); i++) {
            if (flags.get(i).check() != flag.check()) continue;
            if (flags.get(i).severity() < flag.severity()) flags.set(i, flag);
            return;
        }
        flags.add(flag);
    }

    /** The waiting flags lose their proof and fall due. */
    private void fail() {
        for (Waiting flag : this.waiting) keepMostSevere(this.due, flag);
        this.waiting.clear();
    }

    /** The turn ends before any rotation: only a look the client chose itself needed one to be proven. */
    private void leave() {
        if (this.stated) {
            this.waiting.clear();
        } else {
            this.fail();
        }
    }

    /** Settles the waiting flags on {@code result}, the tick just predicted; an exempt tick leaves due flags due. */
    void settle(PredictionResult result) {
        if (!Float.isNaN(this.rotationSent)) {
            if (proves(this.rotationSent)) {
                this.waiting.clear();
            } else {
                this.fail();
            }
            this.yaw = Float.NaN;
            this.rotationSent = Float.NaN;
        } else if (!Float.isNaN(this.yaw) && !this.stated && ++this.ticksHeld >= MAX_TICKS) {
            this.fail();
            this.yaw = Float.NaN;
        }
        if (result.isExempt() || this.due.isEmpty()) return;
        for (Waiting flag : this.due) {
            result.addFlag(flag.check(), flag.verbose(), flag.severity());
        }
        this.due.clear();
    }

    private boolean proves(float sent) {
        if (this.stated && yawGap(this.yaw, this.sentYaw) < MOUSE_TURN) return true;
        return yawGap(sent, this.yaw) < yawGap(sent, this.sentYaw);
    }

    private static double yawGap(float a, float b) {
        double gap = ((double) a - b) % 360.0D;
        if (gap < 0) gap += 360.0D;
        return Math.min(gap, 360.0D - gap);
    }
}
