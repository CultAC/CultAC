package ac.cult.cultac.network;

import ac.cult.cultac.checks.RunsInLobby;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.utils.anticheat.LogUtil;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the companion of a connection's server turns off for the player, as it says over the authenticated bridge:
 *
 * <ul>
 *   <li>Server and cloud checks, a lobby server: while {@link #active()}, play packets take the
 *       {@linkplain PacketRouteBuilder.Scope#LOBBY lobby routes}: the checks against crash and exploit packets, plugin
 *       channels, pongs and staff hiding. Nothing simulates, tracks, pings or records the player.
 *   <li>Server checks: the same where the cloud does not capture the player. Where it does, its records need the model,
 *       which runs on while {@link #checksOff()}: only {@link RunsInLobby} checks flag or change anything.
 *   <li>Cloud checks, {@link #cloudOff()}: nothing is captured, and every other check runs.
 * </ul>
 *
 * <p>A companion speaks for the level the client is in: a play login and any reconfiguration turn everything on, the
 * latter before the acknowledgement reaches the proxy, so every login starts with all checks on. Checks go off at a
 * point where CultAC owes the client nothing. Bedrock players keep their checks. Written on the packet owner.
 */
public final class LobbyMode {
    private static final Set<String> TOLD = ConcurrentHashMap.newKeySet();

    private final CultConnection connection;
    private volatile boolean wanted;
    private volatile boolean active;
    private volatile boolean serverOff;
    private volatile boolean checksOff;
    private volatile boolean cloudOff;
    private boolean entryQueued;

    LobbyMode(CultConnection connection) {
        this.connection = connection;
    }

    /** Whether the player is on a lobby server and only the lobby routes run. Any thread. */
    public boolean active() {
        return active;
    }

    /** Whether only the cloud's record of the player keeps the model running: CultAC's checks are off. Any thread. */
    public boolean checksOff() {
        return checksOff && !active;
    }

    /** Whether the server turns more off for the player than is off yet. Any thread. */
    public boolean waiting() {
        if (active) return false;
        return wanted || serverOff && !(checksOff && captured());
    }

    private boolean captured() {
        CultPlayer player = connection.player();
        return player != null && CloudModule.captures(player);
    }

    /** Whether the server's companion turned only the cloud capture off for the player. Any thread. */
    public boolean cloudOff() {
        return cloudOff;
    }

    /** The companion of the backend whose level the client is in turns CultAC's checks and the cloud capture off. */
    public void announced() {
        if (wanted || !connection.clientHasLevel()) return;
        wanted = true;
        tell("server and cloud checks are off there (its companion's config): players are not simulated, checked or"
                + " recorded, except for crash and exploit packets");
        enterAfterClientTick();
    }

    /** The companion of the backend whose level the client is in turns only CultAC's own checks off. */
    public void serverChecksOffAnnounced() {
        if (serverOff || !connection.clientHasLevel()) return;
        serverOff = true;
        tell("server checks are off there (its companion's config): CultAC flags and sets back nobody there, except for"
                + " crash and exploit packets; players the cloud records are still simulated for it");
        enterAfterClientTick();
    }

    /** The companion of the backend whose level the client is in turns only the cloud capture off. */
    public void cloudOffAnnounced() {
        if (cloudOff || !connection.clientHasLevel()) return;
        cloudOff = true;
        tell("cloud checks are off there (its companion's config): players are not recorded for the cloud");
        CultPlayer player = connection.player();
        if (player != null) CloudModule.captureOff(player);
    }

    private void tell(String what) {
        var platform = connection.platform();
        String line = (platform == null ? null : platform.backendName()) + ": " + what;
        if (TOLD.add(line)) LogUtil.info(line);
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

    /** Turns off what the server asks for when CultAC owes the client nothing. */
    private void enter() {
        CultPlayer player = connection.player();
        if (!waiting() || player == null || !quiet(player)) return;
        if (!wanted && captured()) {
            player.getSetbackTeleportUtil().policy().observeOnlyStarted();
            checksOff = true;
            return;
        }
        active = true;
        player.lobbyEntered();
        var platform = connection.platform();
        if (platform != null) platform.lobbyEntered();
        CloudModule.captureOff(player);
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

    /** Turns everything on: the client leaves the server's level, or is sent another. */
    public void leave() {
        boolean modelStopped = active;
        boolean checksStopped = checksOff;
        wanted = serverOff = cloudOff = checksOff = active = false;
        CultPlayer player = connection.player();
        if (player == null) return;
        if (modelStopped) {
            player.lobbyLeft(connection.configurationTerminalNanos(ClientboundPackets.START_CONFIGURATION));
        } else if (checksStopped) {
            player.serverChecksOffLeft();
        }
    }
}
