package ac.cult.cultac.platform.api;

/**
 * What a platform reports about a command it was asked to run: {@code ok} when it ran or was handed on, {@code again}
 * when nothing took it, so that a later try is safe.
 */
public record CommandOutcome(boolean ok, String message, boolean again) {
    public static final CommandOutcome RAN = new CommandOutcome(true, "dispatched");
    public static final CommandOutcome UNKNOWN = new CommandOutcome(false, "unknown command", true);
    /** Dispatched on a platform that does not say whether the command ran. */
    public static final CommandOutcome SENT = new CommandOutcome(true, "sent");

    public CommandOutcome(boolean ok, String message) {
        this(ok, message, false);
    }

    /** {@link #RAN} when the platform found and ran the command, else {@link #UNKNOWN}. */
    public static CommandOutcome of(boolean ran) {
        return ran ? RAN : UNKNOWN;
    }
}
