package ac.cult.cultac.cloud.capture;

import ac.cult.cultac.checks.impl.prediction.RecordedInput;
import ac.cult.cultac.cloud.wire.IntakeWire;
import java.util.ArrayList;
import java.util.List;

/**
 * The check flags and setbacks since the last tick end, for that tick's VERDICT: at most {@link IntakeWire#MAX_FLAGS}
 * flags, {@link IntakeWire#MAX_VERBOSE_FLAGS} of them with a verbose, and {@link IntakeWire#MAX_SETBACKS} setbacks.
 * Safe to use from any thread, since a flag may come from another one.
 *
 * <p>A verbose equal to one the tick already carries is dropped, a packet check's only when the same check wrote it.
 * Movement verbose takes at most {@link #MAX_MOVEMENT_VERBOSE} slots, and a packet check's verbose takes the slot of
 * the latest movement verbose when the tick has no other.
 */
public final class TickFlags {
    public static final int MAX_MOVEMENT_VERBOSE = 2;

    private final List<IntakeWire.Flag> flags = new ArrayList<>();
    private final List<Boolean> movement = new ArrayList<>();
    private List<IntakeWire.Setback> setbacks;
    private int verboseCount;
    private int movementVerboseCount;

    public void add(String check, double violations) {
        add(check, violations, null, false);
    }

    /** {@code verbose} is kept while the tick has room for another verbose; null carries none. */
    public void add(String check, double violations, String verbose) {
        add(check, violations, verbose, false);
    }

    /** As {@link #add(String, double, String)}, with {@code movingCheck} true for a movement check's verbose. */
    public void add(String check, double violations, String verbose, boolean movingCheck) {
        synchronized (flags) {
            if (flags.size() >= IntakeWire.MAX_FLAGS) return;
            IntakeWire.Flag flag = IntakeWire.Flag.of(check, violations, verbose);
            if (flag.verbose() != null && (carries(check, flag.verbose(), movingCheck) || !makeRoom(movingCheck))) {
                flag = new IntakeWire.Flag(flag.check(), flag.hundredths());
            }
            if (flag.verbose() != null) {
                verboseCount++;
                if (movingCheck) movementVerboseCount++;
            }
            flags.add(flag);
            movement.add(movingCheck);
        }
    }

    /** Whether a flag added now could still carry its verbose. */
    public boolean verboseRoom() {
        return verboseRoom(false);
    }

    /** Whether a flag added now, of a movement check when {@code movingCheck}, could still carry its verbose. */
    public boolean verboseRoom(boolean movingCheck) {
        synchronized (flags) {
            if (flags.size() >= IntakeWire.MAX_FLAGS) return false;
            if (movingCheck)
                return movementVerboseCount < MAX_MOVEMENT_VERBOSE && verboseCount < IntakeWire.MAX_VERBOSE_FLAGS;
            return verboseCount < IntakeWire.MAX_VERBOSE_FLAGS || movementVerboseCount > 0;
        }
    }

    /** Frees a verbose slot for a new verbose if one is due, taking a movement verbose's slot for a packet check. */
    private boolean makeRoom(boolean movingCheck) {
        if (!verboseRoom(movingCheck)) return false;
        if (verboseCount < IntakeWire.MAX_VERBOSE_FLAGS) return true;
        for (int i = flags.size() - 1; i >= 0; i--) {
            IntakeWire.Flag flag = flags.get(i);
            if (!movement.get(i) || flag.verbose() == null) continue;
            flags.set(i, new IntakeWire.Flag(flag.check(), flag.hundredths()));
            verboseCount--;
            movementVerboseCount--;
            return true;
        }
        return false;
    }

    private boolean carries(String check, String verbose, boolean movingCheck) {
        for (IntakeWire.Flag flag : flags) {
            if (verbose.equals(flag.verbose()) && (movingCheck || check.equals(flag.check()))) return true;
            if ("InputKeys".equals(check) && check.equals(flag.check()) && flag.verbose() != null
                    && RecordedInput.samePrefix(verbose, flag.verbose())) return true;
        }
        return false;
    }

    /** A setback of {@code kind} went out, for {@code cause} and naming {@code check}, either null. */
    public void setback(int kind, String cause, String check) {
        synchronized (flags) {
            if (setbacks == null) setbacks = new ArrayList<>(2);
            if (setbacks.size() >= IntakeWire.MAX_SETBACKS) return;
            setbacks.add(new IntakeWire.Setback(kind, cause, check));
        }
    }

    /** The flags since the last drain, oldest first. */
    public List<IntakeWire.Flag> drain() {
        synchronized (flags) {
            verboseCount = 0;
            movementVerboseCount = 0;
            if (flags.isEmpty()) return List.of();
            List<IntakeWire.Flag> drained = List.copyOf(flags);
            flags.clear();
            movement.clear();
            return drained;
        }
    }

    /** The setbacks since the last call, oldest first. */
    public List<IntakeWire.Setback> drainSetbacks() {
        synchronized (flags) {
            if (setbacks == null || setbacks.isEmpty()) return List.of();
            List<IntakeWire.Setback> drained = List.copyOf(setbacks);
            setbacks.clear();
            return drained;
        }
    }
}
