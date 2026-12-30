package ac.cult.cultac.utils.anticheat;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.dialog.Dialogs;
import ac.cult.cultac.events.packets.PlayerLoginHooks;
import ac.cult.cultac.manager.datastore.SessionTracker;
import ac.cult.cultac.network.DormancyController;
import ac.cult.cultac.network.netty.channel.ChannelHelper;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.player.PlatformPlayerCache;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.floodgate.FloodgateUtil;
import ac.cult.cultac.utils.floodgate.GeyserUtil;
import ac.grim.grimac.api.event.events.GrimJoinEvent;
import ac.grim.grimac.api.event.events.GrimQuitEvent;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import org.jetbrains.annotations.Nullable;

public class PlayerDataManager {
    private static final class Channels {
        private static final GrimJoinEvent.Channel JOIN =
                CultAPI.INSTANCE.getEventBus().get(GrimJoinEvent.class);
        private static final GrimQuitEvent.Channel QUIT =
                CultAPI.INSTANCE.getEventBus().get(GrimQuitEvent.class);
    }

    // Enumeration only; each session owns its sole player attachment.
    private final Set<CultPlayer> activePlayers = ConcurrentHashMap.newKeySet();
    private final Set<CultPlayer> entries = Collections.unmodifiableSet(activePlayers);
    // How often the config changed for the players; read and raised under the lock of activePlayers.
    private int configChanges;
    // Exemption belongs to one connection, not to an identity. Two simultaneous
    // connections may legitimately present the same UUID; carrying an exemption
    // across them would let the replacement connection evade the anticheat.
    private final Set<User> exemptUsers = new CopyOnWriteArraySet<>();
    private volatile boolean permissionChangesAnnounced;

    /** Whether a permission change reaches {@link CultPlayer#updatePermissions}, as LuckPerms' events do. */
    public void permissionChangesAnnounced(boolean announced) {
        permissionChangesAnnounced = announced;
    }

    public boolean isExemptUser(@Nullable User user) {
        return user != null && exemptUsers.contains(user);
    }

    public void exemptUser(@Nullable User user) {
        if (user != null) {
            exemptUsers.add(user);
        }
    }

    public boolean clearExemptions(@Nullable User user) {
        return user != null && exemptUsers.remove(user);
    }

    public CultPlayer getPlayer(final PlatformPlayer player) {
        if (player == null) {
            return null;
        }
        User user = CultAPI.INSTANCE.getNetworkManager().getUser(player);
        return getPlayer(user);
    }

    @Nullable
    public CultPlayer getPlayer(final UUID uuid) {
        if (uuid == null) {
            return null;
        }
        return getPlayer(CultAPI.INSTANCE.getNetworkManager().getUser(uuid));
    }

    public boolean shouldCheck(User user) {
        // assume to check until we can prove otherwise
        if (user.getUUID() == null) return true;

        if (isExemptUser(user)) return false;
        if (!ChannelHelper.isOpen(user.getChannel())) return false;

        CultPlayer cultPlayer = getPlayer(user);
        if (isPlatformExempt(user, cultPlayer)) {
            exemptUser(user);
            return false;
        }

        // Match CultAC: permission state belongs to the exact Cult connection.
        if (cultPlayer != null && cultPlayer.hasExemptPermission(permissionChangesAnnounced)) {
            exemptUser(user);
            return false;
        }

        return true;
    }

    /** Whether the server operator turned checking off for this connection's edition. */
    private boolean isPlatformExempt(User user, @Nullable CultPlayer cultPlayer) {
        var config = CultAPI.INSTANCE.getConfigManager();
        if (config == null || !(config.isExemptBedrockPlayers() || config.isExemptJavaPlayers())) return false;
        boolean bedrock = cultPlayer != null ? cultPlayer.isBedrockMovement() : isBedrock(user);
        return bedrock ? config.isExemptBedrockPlayers() : config.isExemptJavaPlayers();
    }

    @Nullable
    public CultPlayer getPlayer(final User user) {
        if (user == null) {
            return null;
        }
        return user.getCultPlayer();
    }

    @Nullable
    public User getUser(final PlatformPlayer player) {
        return CultAPI.INSTANCE.getNetworkManager().getUser(player);
    }

    public void addUser(final User user) {
        if (!shouldCheck(user)) {
            remove(user);
            return;
        }
        var session = user.getCultConnection();
        DormancyController.wake(session);
        CultPlayer created = null;
        boolean configChanged = false;
        synchronized (session) {
            if (session.disconnected() || session.player() != null) return;
            if (session.dormant() == null) {
                int before = configChanges();
                created = createPlayer(user);
                session.player(created);
                synchronized (activePlayers) {
                    activePlayers.add(created);
                    configChanged = configChanges != before;
                }
            }
        }

        if (created != null) {
            if (configChanged) readAgain(created);
            var host = RuntimeEnvironment.host();
            if (host != null)
                host.bindUser(
                        user.getChannel(),
                        user.getUUID(),
                        user.getPlayer() == null ? null : user.getPlayer().getNative(),
                        created);
            Channels.JOIN.fire(RuntimeEnvironment.outwardUser(created));
            CloudModule.playerRegistered(created);
        }
        UUID uuid = user.getUUID();
        if (uuid != null && CultAPI.INSTANCE.getDataStoreLifecycle() != null) {
            CultAPI.INSTANCE.getDataStoreLifecycle().holdToggles(uuid, user.getConnectionId());
        }
    }

    public boolean remove(final User user) {
        if (detach(user) == null) {
            return false;
        }
        var host = RuntimeEnvironment.host();
        if (host != null) host.unbindUser(user.getChannel());
        return true;
    }

    /** Takes the player off its connection and returns it, still bound at the host; null when there was none. */
    @Nullable
    private CultPlayer detach(final User user) {
        if (user == null || user.getUUID() == null) {
            return null;
        }

        CultPlayer tracked;
        synchronized (user.getCultConnection()) {
            tracked = user.getCultPlayer();
            if (tracked != null) tracked.retirePings();
            user.getCultConnection().player(null);
            if (tracked != null) activePlayers.remove(tracked);
        }
        if (tracked == null) {
            return null;
        }
        tracked.onRemove();
        CloudModule.playerRemoved(tracked.getUniqueId());
        return tracked;
    }

    /**
     * Takes the player off a connection that stays open uninspected, on its packet owner: {@link #remove}, the quit
     * event and, for a connection that completed its login, the datastore quit. Alert subscriptions and toggles stay
     * with the native connection.
     */
    public void detachDormant(final User user, boolean loginNotified) {
        CultPlayer tracked = detach(user);
        if (tracked != null) {
            Channels.QUIT.fire(RuntimeEnvironment.outwardUser(tracked));
            var host = RuntimeEnvironment.host();
            if (host != null) host.unbindUser(user.getChannel());
        }
        Dialogs.forget(user.getUUID(), user);
        if (loginNotified && user.getUUID() != null && CultAPI.INSTANCE.getDataStoreLifecycle() != null) {
            CultAPI.INSTANCE
                    .getDataStoreLifecycle()
                    .liveWriteHooks()
                    .onQuitFromUserDisconnect(user, tracked, System.currentTimeMillis());
        }
    }

    /**
     * Another engine handed over a connection it inspected and this one watches it uninspected: closes the session row,
     * {@code connectionId}'s, that the handing engine kept open for it.
     */
    public void dormantAdopted(UUID uuid, UUID connectionId) {
        if (CultAPI.INSTANCE.getDataStoreLifecycle() == null) return;
        CultAPI.INSTANCE
                .getDataStoreLifecycle()
                .liveWriteHooks()
                .onQuit(
                        uuid,
                        System.currentTimeMillis(),
                        new SessionTracker.ClientMeta(null, null, -1, null, connectionId));
    }

    /**
     * {@code player} joins on a connection CultAC does not inspect, {@code connectionId}'s: holds their toggle slot for
     * it and runs the login steps that need no CultAC player. {@link #dormantQuit} with the same id releases both.
     */
    public void dormantJoin(PlatformPlayer player, UUID connectionId) {
        if (CultAPI.INSTANCE.getDataStoreLifecycle() != null)
            CultAPI.INSTANCE.getDataStoreLifecycle().holdToggles(player.getUniqueId(), connectionId);
        PlayerLoginHooks.joinedUninspected(player);
    }

    /**
     * A connection CultAC watched uninspected has closed: releases what the native connection held, as a
     * disconnect does. {@code player} is the platform player it last had, null when this generation never had one.
     */
    public void dormantQuit(UUID uuid, @Nullable UUID connectionId, @Nullable PlatformPlayer player) {
        if (connectionId != null && CultAPI.INSTANCE.getDataStoreLifecycle() != null)
            CultAPI.INSTANCE.getDataStoreLifecycle().releaseToggles(uuid, connectionId);
        CultAPI.INSTANCE.getAlertManager().handlePlayerQuit(player);
        if (CultAPI.INSTANCE.getSpectateManager() != null
                && CultAPI.INSTANCE.getNetworkManager().getUser(uuid) == null)
            CultAPI.INSTANCE.getSpectateManager().onQuit(uuid);
        if (player != null && CultAPI.INSTANCE.getPlatformPlayerFactory() != null)
            CultAPI.INSTANCE.getPlatformPlayerFactory().invalidatePlayer(player);
    }

    /**
     * Ends only this exact connection. Another User presenting the same UUID has
     * its own session attachment and cannot be removed by this path.
     */
    public boolean onDisconnect(final User user) {
        return onDisconnect(user, false);
    }

    /**
     * @param transferred another engine continues this connection: the player's session, alert subscriptions and
     *     toggles stay with the native connection
     */
    public boolean onDisconnect(final User user, boolean transferred) {
        if (user == null || user.getUUID() == null) {
            clearExemptions(user);
            return false;
        }

        CultPlayer tracked;
        synchronized (user.getCultConnection()) {
            tracked = user.getCultPlayer();
            user.getCultConnection().player(null);
            if (tracked != null) activePlayers.remove(tracked);
        }
        if (tracked == null) {
            clearExemptions(user);
            releaseConnection(user, null, transferred);
            return false;
        }

        cleanupOwnedSession(tracked, transferred);
        return true;
    }

    private void cleanupOwnedSession(CultPlayer tracked, boolean transferred) {
        User user = tracked.user;

        tracked.onRemove();
        clearExemptions(user);
        Channels.QUIT.fire(ac.cult.cultac.runtime.RuntimeEnvironment.outwardUser(tracked));
        if (ac.cult.cultac.runtime.RuntimeEnvironment.host() != null)
            ac.cult.cultac.runtime.RuntimeEnvironment.host().unbindUser(user.getChannel());
        releaseConnection(user, tracked, transferred);
    }

    /** Releases state owned by the connection rather than by its CultPlayer, which may already be gone. */
    private void releaseConnection(User user, @Nullable CultPlayer tracked, boolean transferred) {
        UUID uuid = user.getUUID();
        if (!transferred && CultAPI.INSTANCE.getDataStoreLifecycle() != null) {
            CultAPI.INSTANCE
                    .getDataStoreLifecycle()
                    .liveWriteHooks()
                    .onQuitFromUserDisconnect(user, tracked, System.currentTimeMillis());
            CultAPI.INSTANCE.getDataStoreLifecycle().releaseToggles(uuid, user.getConnectionId());
        }

        PlatformPlayer quittingPlayer = user.getPlayer();
        if (!transferred) {
            CultAPI.INSTANCE.getAlertManager().handlePlayerQuit(quittingPlayer);
            Dialogs.forget(uuid, user);
        }
        boolean currentPlayer = !transferred
                && quittingPlayer != null
                && PlatformPlayerCache.getInstance().getPlayer(uuid) == quittingPlayer;
        if (currentPlayer && CultAPI.INSTANCE.getSpectateManager() != null) {
            CultAPI.INSTANCE.getSpectateManager().onQuit(uuid);
        }
        if (quittingPlayer != null && CultAPI.INSTANCE.getPlatformPlayerFactory() != null) {
            CultAPI.INSTANCE.getPlatformPlayerFactory().invalidatePlayer(quittingPlayer);
        }
    }

    public Collection<CultPlayer> getEntries() {
        return entries;
    }

    /**
     * The players to hand the config that runs from here on. A player who read the one before it and is not among them
     * reads again once they are.
     */
    public List<CultPlayer> configChanged() {
        synchronized (activePlayers) {
            configChanges++;
            return List.copyOf(activePlayers);
        }
    }

    private int configChanges() {
        synchronized (activePlayers) {
            return configChanges;
        }
    }

    /** Gives a player the running config, whose counts of flags are theirs whichever kind of reload brought it. */
    private static void readAgain(CultPlayer player) {
        player.runSafely(() ->
                player.reloadKeepingCounts(CultAPI.INSTANCE.getConfigManager().getConfig()));
    }

    public int size() {
        return activePlayers.size();
    }

    private CultPlayer createPlayer(User user) {
        BedrockPlayerState bedrockState = initialBedrockState(user);
        if (bedrockState != null) {
            return new CultPlayer(user, MovementPlatform.BEDROCK, bedrockState);
        }
        return new CultPlayer(user);
    }

    private BedrockPlayerState initialBedrockState(User user) {
        return isBedrock(user) ? createBedrockState(user.getUUID()) : null;
    }

    private boolean isBedrock(User user) {
        // A bridge matched to this socket is authoritative even before Geyser registers its UUID.
        return user.getCultConnection().bedrockBridge() != null || isKnownBedrockPlayer(user.getUUID());
    }

    private BedrockPlayerState createBedrockState(UUID uuid) {
        BedrockPlayerState state = new BedrockPlayerState(uuid);
        if (CultAPI.INSTANCE.getConfigManager() != null) {
            state.setSetbacksEnabled(CultAPI.INSTANCE.getConfigManager().isBedrockMovementSetbacksEnabled());
        }
        return state;
    }

    public boolean isKnownBedrockPlayer(UUID uuid) {
        return FloodgateUtil.isFloodgatePlayer(uuid)
                || isGeyserFormattedUuid(uuid)
                || (ac.cult.cultac.utils.floodgate.GeyserPresence.enabled() && GeyserUtil.isGeyserPlayer(uuid));
    }

    private boolean isGeyserFormattedUuid(UUID uuid) {
        return uuid.toString().startsWith("00000000-0000-0000-0009");
    }
}
