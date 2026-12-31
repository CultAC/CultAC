package ac.cult.cultac.network;

import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.utils.anticheat.LogUtil;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Whether a connection's player is on a lobby server, one whose companion says {@code lobby: true} over the
 * authenticated bridge. While {@link #active()}, play packets take the
 * {@linkplain PacketRouteBuilder.Scope#LOBBY lobby routes}: the checks against crash and exploit packets, plugin
 * channels, pongs and staff hiding. Nothing simulates, tracks, pings or records the player.
 *
 * <p>A companion speaks for the level the client is in: a play login and any reconfiguration end the mode, the latter
 * before the acknowledgement reaches the proxy, so every login starts with all checks on. The mode starts at a point
 * where CultAC owes the client nothing. Bedrock players keep their checks. Written on the packet owner.
 */
public final class LobbyMode {
    private static final Set<String> TOLD = ConcurrentHashMap.newKeySet();

    private final CultConnection connection;
    private volatile boolean wanted;
    private volatile boolean active;
    private boolean entryQueued;

    LobbyMode(CultConnection connection) {
        this.connection = connection;
    }

    /** Whether the player is on a lobby server and only the lobby routes run. Any thread. */
    public boolean active() {
        return active;
    }

    /** Whether the player is on a lobby server and still fully checked. Any thread. */
    public boolean waiting() {
        return wanted && !active;
    }

    /** The companion of the backend whose level the client is in says that it is a lobby. */
    public void announced() {
        if (wanted || !connection.clientHasLevel()) return;
        wanted = true;
        var platform = connection.platform();
        String name = String.valueOf(platform == null ? null : platform.backendName());
        if (TOLD.add(name)) {
            LogUtil.info(name + " is a lobby server (its companion's config): players there are not simulated, checked"
                    + " or recorded, except for crash and exploit packets");
        }
        enterAfterClientTick();
    }

    /** Tries {@link #enter} once the client's tick has ended, when no check holds part of a tick. */
    public void enterAfterClientTick() {
        if (entryQueued || !waiting()) return;
        entryQueued = true;
        connection.afterClientTick(() -> {
            entryQueued = false;
            enter();
        });
    }

    /** Starts the mode when the player is on a lobby server and CultAC owes the client nothing. */
    private void enter() {
        CultPlayer player = connection.player();
        if (!waiting() || player == null || !quiet(player)) return;
        active = true;
        player.lobbyEntered();
        var platform = connection.platform();
        if (platform != null) platform.lobbyEntered();
        CloudModule.lobbyEntered(player);
    }

    private boolean quiet(CultPlayer player) {
        return connection.bedrockBridge() == null
                && !player.isBedrockMovement()
                && connection.clientHasLevel()
                && !connection.isPreparingWrites()
                && !connection.midClientTick()
                && !connection.forwardHold().keepsAny()
                && !player.getSetbackTeleportUtil().awaitsClient()
                && player.blockActionReconciler.idle();
    }

    /** Ends the mode: the client leaves the server's level, or is sent another. */
    public void leave() {
        wanted = false;
        if (!active) return;
        active = false;
        CultPlayer player = connection.player();
        if (player != null) {
            player.lobbyLeft(connection.configurationTerminalNanos(ClientboundPackets.START_CONFIGURATION));
        }
    }
}
