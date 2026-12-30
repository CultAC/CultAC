package ac.cult.cultac.bridge.proxy;

import java.util.Objects;

/** Process-wide access to the installed bridge sessions. */
public final class ProxyBridge {
    private static volatile BridgeSessions sessions = BridgeSessions.NONE;

    private ProxyBridge() {}

    /** Never null; {@link BridgeSessions#NONE} until installed. */
    public static BridgeSessions sessions() {
        return sessions;
    }

    public static void install(BridgeSessions sessions) {
        ProxyBridge.sessions = Objects.requireNonNull(sessions);
    }
}
