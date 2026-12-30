package ac.cult.cultac.platform.velocity.bridge;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/** Bridge sessions by player. */
public interface BridgeSessions {
    BridgeSessions NONE = new BridgeSessions() {
        @Override
        public @Nullable BridgeSession current(UUID player) {
            return null;
        }

        @Override
        public void addListener(BridgeMessageListener listener) {}

        @Override
        public void removeListener(BridgeMessageListener listener) {}
    };

    /** The READY or HANDSHAKE session for the player's current backend. */
    @Nullable
    BridgeSession current(UUID player);

    void addListener(BridgeMessageListener listener);

    void removeListener(BridgeMessageListener listener);

    /** The READY sessions of every player here. */
    default Collection<? extends BridgeSession> ready() {
        return List.of();
    }

    /** The backend {@code player}'s last READY session here led to; null when not known. */
    default @Nullable String lastServer(UUID player) {
        return null;
    }

    /**
     * Whether no backend of this proxy runs a companion, as far as it can tell: sessions are off, or a while after the
     * start every backend a player joined was without one.
     */
    default boolean absent() {
        return false;
    }
}
