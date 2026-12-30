package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.platform.api.player.AbstractPlatformPlayerFactory;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.session.GeyserSession;
import org.jetbrains.annotations.NotNull;

/** Bedrock sessions with a Java identity, as CultAC's players. */
final class GeyserPlayers extends AbstractPlatformPlayerFactory<GeyserSession> {
    private final GeyserPermissions permissions;
    private final Map<GeyserSession, GeyserPlayer> players = new ConcurrentHashMap<>();

    GeyserPlayers(GeyserPermissions permissions) {
        this.permissions = permissions;
    }

    GeyserPlayer attach(GeyserSession session, CultConnection connection) {
        var player = players.computeIfAbsent(session, ignored -> new GeyserPlayer(session, permissions));
        player.attach(connection);
        return player;
    }

    void forget(GeyserSession session) {
        players.remove(session);
    }

    @Override
    protected GeyserSession getNativePlayer(@NotNull UUID uuid) {
        return GeyserApi.api().connectionByUuid(uuid) instanceof GeyserSession session ? session : null;
    }

    @Override
    protected GeyserSession getNativePlayer(@NotNull String name) {
        for (var connection : GeyserApi.api().onlineConnections()) {
            if (connection instanceof GeyserSession session
                    && (name.equalsIgnoreCase(session.javaUsername())
                            || name.equalsIgnoreCase(session.bedrockUsername()))) return session;
        }
        return null;
    }

    @Override
    protected PlatformPlayer createPlatformPlayer(@NotNull GeyserSession session) {
        return players.computeIfAbsent(session, ignored -> new GeyserPlayer(session, permissions));
    }

    @Override
    protected UUID getPlayerUUID(@NotNull GeyserSession session) {
        return session.javaUuid();
    }

    @Override
    protected Collection<GeyserSession> getNativeOnlinePlayers() {
        var sessions = new ArrayList<GeyserSession>();
        for (var connection : GeyserApi.api().onlineConnections()) {
            if (connection instanceof GeyserSession session && session.javaUuid() != null) sessions.add(session);
        }
        return sessions;
    }
}
