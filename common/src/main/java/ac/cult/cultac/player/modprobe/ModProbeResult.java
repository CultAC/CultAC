package ac.cult.cultac.player.modprobe;

import java.util.List;

/**
 * What the translation-key probe learned about a client's mods. {@code mods} are the catalog entries whose keys the
 * client resolved, each as {@code id name}, sorted; empty unless {@link State#ANSWERED}.
 */
public record ModProbeResult(State state, List<String> mods) {
    /** No probe ran, or the client answered none of it: nothing is known either way. */
    public static final ModProbeResult UNKNOWN = new ModProbeResult(State.UNKNOWN, List.of());
    /** The client answered, and its answers to the control keys rule its other answers out. */
    public static final ModProbeResult UNRELIABLE = new ModProbeResult(State.UNRELIABLE, List.of());

    public enum State {
        UNKNOWN,
        ANSWERED,
        UNRELIABLE
    }

    public ModProbeResult {
        mods = List.copyOf(mods);
    }
}
