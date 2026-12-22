package ac.cult.cultac.bridge.proxy;

import ac.cult.cultac.bridge.protocol.BridgeMessage;

/** Bridge session callbacks; all run on the player's channel event loop. */
public interface BridgeMessageListener {
    default void onReady(BridgeSession session) {}

    default void onMessage(BridgeSession session, BridgeMessage message) {}

    /** Only for a session that reached READY. */
    default void onClosed(BridgeSession session) {}

    /** {@code session} did not reach READY in time and closes. */
    default void onNoCompanion(BridgeSession session) {}
}
