package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.manager.tick.BackendTickEstimator;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.PlatformConnection;
import ac.cult.cultac.network.codec.ConnectionModelValues;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import io.netty.channel.Channel;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.util.PlatformType;
import org.geysermc.geyser.session.GeyserSession;
import org.jetbrains.annotations.Nullable;

/** One Bedrock session's Java connection, seen from the server's side; Geyser speaks one Java protocol. */
final class GeyserConnectionAdapter implements PlatformConnection {
    private final GeyserSession session;
    private final GeyserPlayers players;
    private final Channel view;
    private final ConnectionModelValues model = new ConnectionModelValues(ProtocolCodecs.decoder());
    private CultConnection connection;
    private BackendTickEstimator backendTicks;
    /**
     * Whether the server has placed the player. Inside a server or proxy, Geyser reads the player's permissions from
     * that host, which knows the player only from then on, so the player is bound then, as a native plugin binds it on
     * join. Geyser-Standalone answers from its own permissions at once.
     */
    private volatile boolean placed = GeyserApi.api().platformType() == PlatformType.STANDALONE;

    GeyserConnectionAdapter(GeyserSession session, GeyserPlayers players, Channel view) {
        this.session = session;
        this.players = players;
        this.view = view;
    }

    GeyserSession session() {
        return session;
    }

    void attach(CultConnection connection) {
        this.connection = connection;
        backendTicks = new BackendTickEstimator(this::serverTickEnd, this::schedule, this::tickPeriodNanos);
        Channel downstream = view.parent();
        downstream.eventLoop().execute(() -> {
            var sizer = downstream.pipeline().context("sizer");
            if (sizer == null || downstream.pipeline().get(GeyserTickObserver.NAME) != null) return;
            downstream.pipeline().addAfter("sizer", GeyserTickObserver.NAME, new GeyserTickObserver(sizer, partial -> {
                long now = System.nanoTime();
                connection.execute(() -> backendTicks.onBurstEnd(partial, now));
            }));
        });
    }

    void close() {
        if (backendTicks != null) backendTicks.close();
    }

    /** The server sent the play login: it has placed the player. Returns whether this is the first time. */
    boolean placed() {
        if (placed) return false;
        placed = true;
        return true;
    }

    @Override
    public BackendTickEstimator backendTicks() {
        return backendTicks;
    }

    private void serverTickEnd() {
        CultPlayer target = connection.player();
        if (target != null && !target.isDisabled()) target.onServerTickEnd();
    }

    private AutoCloseable schedule(Runnable task, long delayNanos) {
        var future = connection
                .owner()
                .schedule(
                        () -> {
                            if (!connection.disconnected()) connection.execute(task);
                        },
                        delayNanos,
                        TimeUnit.NANOSECONDS);
        return () -> future.cancel(false);
    }

    private long tickPeriodNanos() {
        CultPlayer target = connection.player();
        if (target == null) return 50_000_000L;
        var state = target.packetStateData;
        if (state.serverTicksFrozen && state.serverFrozenTickStepsRemaining == 0) return 0;
        return (long) (1_000_000_000L / Math.max(1F, state.serverTickRate));
    }

    @Override
    public ConnectionModelValues modelValues() {
        return model;
    }

    @Override
    public @Nullable ProtocolVersion getObservedProtocol() {
        int protocol = GeyserProtocol.javaProtocol();
        return protocol < 768 || protocol > ProtocolVersion.NEWEST.protocol() ? null : ProtocolVersion.of(protocol);
    }

    @Override
    public @Nullable ProtocolVersion getClientProtocol() {
        return getObservedProtocol();
    }

    @Override
    public @Nullable User.Profile authenticatedProfile() {
        var id = session.javaUuid();
        var name = session.javaUsername();
        return id == null || name == null ? null : new User.Profile(id, name);
    }

    @Override
    public @Nullable PlayerBinding playerBinding() {
        if (!placed || session.javaUuid() == null || session.isClosed()) return null;
        GeyserPlayer player = players.attach(session, connection);
        return new PlayerBinding() {
            @Override
            public GeyserPlayer player() {
                return player;
            }

            @Override
            public boolean isCurrent() {
                return !session.isClosed();
            }

            @Override
            public boolean matches(Object candidate) {
                return candidate == session;
            }

            @Override
            public void initialize(CultPlayer target) {
                // Join and respawn packets supply the entity, dimension and game mode; there is no server to read.
            }
        };
    }

    @Override
    public void disconnect(Component reason) {
        session.disconnect(PlainTextComponentSerializer.plainText().serialize(reason));
    }

    @Override
    public void sendMessage(Component message) {
        session.sendMessage(LegacyComponentSerializer.legacySection().serialize(message));
    }
}
