package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.BridgeMessage.BackendName;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CloudFacts;
import ac.cult.cultac.bridge.protocol.BridgeMessage.PlayerFacts;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Ready;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/** Server access the bridge core needs; the player is the server's own player type. */
public interface BridgePlatform {
    /** Runs the task on the main thread, inline when already there. */
    void runMain(Runnable task);

    /**
     * Runs the task on the thread that owns {@code player}, inline when already there, or on the main thread when the
     * player is gone; a server with one main thread runs it there, as {@link #runMain} does. Any thread.
     */
    default void runOnPlayerThread(UUID player, Runnable task) {
        runMain(task);
    }

    /** On the player's thread (see {@link #runOnPlayerThread}). */
    @Nullable
    Object player(UUID player);

    /** The READY body for an online player, or null when the player is gone. Main thread only. */
    @Nullable
    Ready ready(UUID player, byte[] hmac, long capabilities, int listeners);

    /** The server's facts for the cloud upload, read once at enable; null when it has none. */
    @Nullable
    CloudFacts cloudFacts();

    /**
     * The facts of {@code session}'s player when they differ from those it last sent, recorded on the session; null
     * when unchanged or unreadable. Main thread only.
     */
    @Nullable
    PlayerFacts playerFactsChanged(BridgeSession session);

    /**
     * The profile name of {@code session}'s player when it differs from the one it last sent, recorded on the session;
     * null when unchanged or unreadable. Main thread only.
     */
    @Nullable
    BackendName backendNameChanged(BridgeSession session);
}
