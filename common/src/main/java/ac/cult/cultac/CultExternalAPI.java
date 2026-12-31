package ac.cult.cultac;

import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.info.CheckNameAudit;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.command.commands.CultReload;
import ac.cult.cultac.manager.PunishmentManager;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.player.ClientClassification;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.AlertDetails;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import ac.cult.cultac.utils.common.ConfigReloadObserver;
import ac.cult.cultac.utils.common.PropertiesUtil;
import ac.cult.reload.api.HostContext;
import ac.grim.grimac.api.GrimAbstractAPI;
import ac.grim.grimac.api.GrimUser;
import ac.grim.grimac.api.alerts.AlertManager;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.event.EventBus;
import ac.grim.grimac.api.event.events.GrimReloadEvent;
import ac.grim.grimac.api.plugin.GrimPlugin;
import ac.grim.grimac.api.storage.backend.BackendRegistry;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import lombok.Getter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class CultExternalAPI implements GrimAbstractAPI, ConfigReloadObserver, StartableInitable {
    /** The host-shared {@link AtomicBoolean} of {@link #goesBack}, and the one of an engine without a host. */
    private static final String GOES_BACK_KEY = "cultac.config.goes-back";

    private static final AtomicBoolean GOES_BACK = new AtomicBoolean();

    // Holder class — CultExternalAPI is constructed inside CultAPI's ctor,
    // so a plain static-final would see a null CultAPI.INSTANCE. Holder
    // init runs on first fire, after CultAPI is fully built.
    private static final class Channels {
        static final GrimReloadEvent.Channel RELOAD =
                CultAPI.INSTANCE.getEventBus().get(GrimReloadEvent.class);
    }

    private final CultAPI api;

    @Getter
    private final Map<String, Function<GrimUser, String>> variableReplacements = new ConcurrentHashMap<>();

    @Getter
    private final Map<String, String> staticReplacements = new ConcurrentHashMap<>();

    private final Map<String, Function<Object, Object>> functions = new ConcurrentHashMap<>();
    private final ConfigManagerFileImpl configManagerFile = new ConfigManagerFileImpl();
    private final String grimVersion;
    private ConfigManager configManager = null;
    private boolean started = false;

    public CultExternalAPI(CultAPI api) {
        this.api = api;
        this.grimVersion = resolveCultVersion(api);
    }

    @Override
    public @NotNull EventBus getEventBus() {
        return api.getEventBus();
    }

    @Deprecated
    @Override
    public @Nullable GrimUser getGrimUser(Player player) {
        return getGrimUser(player.getUniqueId());
    }

    @Override
    public @Nullable GrimUser getGrimUser(UUID uuid) {
        return api.getPlayerDataManager().getPlayer(uuid);
    }

    @Override
    public void registerVariable(String string, Function<GrimUser, String> replacement) {
        if (replacement == null) {
            variableReplacements.remove(string);
        } else {
            variableReplacements.put(string, replacement);
        }
    }

    @Override
    public void registerVariable(String variable, String replacement) {
        if (replacement == null) {
            staticReplacements.remove(variable);
        } else {
            staticReplacements.put(variable, replacement);
        }
    }

    @Override
    public String getGrimVersion() {
        return grimVersion;
    }

    private static String resolveCultVersion(CultAPI api) {
        if (RuntimeEnvironment.host() != null) return RuntimeEnvironment.host().build();
        try {
            Properties properties = PropertiesUtil.readProperties(CultExternalAPI.class, "cultac.properties");
            String buildVersion = properties.getProperty("build.version");
            if (buildVersion != null && !buildVersion.isBlank() && !buildVersion.startsWith("${")) {
                return buildVersion;
            }
        } catch (RuntimeException ignored) {
        }

        try {
            return api.getGrimPlugin().getDescription().getVersion();
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    @Override
    public void registerFunction(String key, Function<Object, Object> function) {
        if (function == null) {
            functions.remove(key);
        } else {
            functions.put(key, function);
        }
    }

    @Override
    public Function<Object, Object> getFunction(String key) {
        return functions.get(key);
    }

    @Override
    public AlertManager getAlertManager() {
        return CultAPI.INSTANCE.getAlertManager();
    }

    @Override
    public ConfigManager getConfigManager() {
        return configManager;
    }

    @Override
    public boolean hasStarted() {
        return started;
    }

    @Override
    public int getCurrentTick() {
        return CultAPI.INSTANCE.getTickManager().currentTick;
    }

    @Override
    public @NotNull GrimPlugin getGrimPlugin(@NotNull Object o) {
        return this.api.getExtensionManager().getPlugin(o);
    }

    @Override
    public @NotNull BackendRegistry getBackendRegistry() {
        return api.getBackendRegistry();
    }

    // on load, load the config & register the service
    public void load() {
        if (!successfulReload(configManagerFile) && RuntimeEnvironment.host() != null)
            throw new IllegalStateException("Runtime configuration rejected");
        api.getLoader().registerAPIService();
    }

    @Override
    public void start() {
        started = true;
    }

    @Override
    public void reload(ConfigManager config) {
        if (config.isLoadedAsync() && started) {
            CultAPI.INSTANCE
                    .getScheduler()
                    .getAsyncScheduler()
                    .runNow(CultAPI.INSTANCE.getGrimPlugin(), () -> successfulReload(config));
        } else {
            successfulReload(config);
        }
    }

    @Override
    public CompletableFuture<Boolean> reloadAsync(ConfigManager config) {
        return reloadAsync(config, Counts.START_OVER);
    }

    private CompletableFuture<Boolean> reloadAsync(ConfigManager config, Counts counts) {
        if (config.isLoadedAsync() && started) {
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            CultAPI.INSTANCE
                    .getScheduler()
                    .getAsyncScheduler()
                    .runNow(
                            CultAPI.INSTANCE.getGrimPlugin(),
                            () -> future.complete(successfulReload(config, true, counts)));
            return future;
        }
        return CompletableFuture.completedFuture(successfulReload(config, true, counts));
    }

    /**
     * Re-reads the configuration into every live engine generation as {@link #reloadAsync()} does, for settings that
     * changed without staff asking for a reload. Only the punishment counts differ: a group that is the same before and
     * after, by its entries, commands, window and minimum of checks, keeps the flags, used commands and waiting commands
     * of every player, connected or not, while a new or changed one starts empty. Completes with whether every
     * generation took the settings; when one refuses them, each is back on its old settings with its counts.
     *
     * <p>Where the loader or a draining generation is from a build before this method, every count starts over there.
     */
    public CompletableFuture<Boolean> reloadKeepingCounts() {
        HostContext host = RuntimeEnvironment.host();
        if (host != null) {
            if (keepsCounts(HostContext.class))
                return host.reloadKeepingCounts().toCompletableFuture();
            LogUtil.warn(
                    "This reload starts every punishment count over: CultAC's loader is from an older build until the"
                            + " server restarts");
            return CultReload.reloadAsync();
        }
        return reloadAsync(configManager, Counts.KEEP);
    }

    /**
     * {@link #reloadKeepingCounts} for settings that give way to the ones the last such reload replaced: every count is
     * where it was before that one. Settings that are not those come in as any other change.
     */
    public CompletableFuture<Boolean> reloadBack() {
        AtomicBoolean back = goesBack();
        back.set(true);
        try {
            return reloadKeepingCounts().whenComplete((ok, failure) -> back.set(false));
        } catch (RuntimeException failure) {
            back.set(false);
            throw failure;
        }
    }

    /** Whether the reload under way is a {@link #reloadBack}, for every live engine generation. */
    private static AtomicBoolean goesBack() {
        HostContext host = RuntimeEnvironment.host();
        return host == null ? GOES_BACK : (AtomicBoolean) host.shared(GOES_BACK_KEY, AtomicBoolean::new);
    }

    /**
     * Whether {@code api}, the {@link HostContext} of the loader, declares {@link HostContext#reloadKeepingCounts}.
     * TODO(cultLoaderVersion>7): loaders of version 7 built before that method lack it, so it is looked up first.
     */
    static boolean keepsCounts(Class<?> api) {
        try {
            api.getMethod("reloadKeepingCounts");
            return true;
        } catch (NoSuchMethodException older) {
            return false;
        }
    }

    /** What a reload does with the punishment counts. */
    private enum Counts {
        START_OVER,
        KEEP,
        PUT_BACK
    }

    private boolean successfulReload(ConfigManager config) {
        return successfulReload(config, true, Counts.START_OVER);
    }

    public boolean applyPrepared(ConfigManager config) {
        return successfulReload(config, false, Counts.START_OVER);
    }

    /**
     * {@link #applyPrepared} for {@link #reloadKeepingCounts}. With {@code undo}, {@code config} is the one the last such
     * call replaced, and every count goes back to where it was before that call.
     */
    public boolean applyPreparedKeepingCounts(ConfigManager config, boolean undo) {
        return successfulReload(config, false, undo ? Counts.PUT_BACK : Counts.KEEP);
    }

    private boolean successfulReload(ConfigManager config, boolean read, Counts counts) {
        try {
            if (read) config.reload();
            if (counts != Counts.START_OVER) {
                // The counts move first: a player who joins once the config is out has to find them moved.
                CheckNames.validate(config);
                if (counts == Counts.KEEP && !goesBack().get()) PunishmentManager.keepCounts(config);
                else PunishmentManager.undoKeepCounts(config);
            }
            CultAPI.INSTANCE.getConfigManager().load(config);
            PunishmentManager.configChanged();
            onReload(config, counts != Counts.START_OVER);
            if (started) CloudModule.configReloaded();
            if (started) NetworkModule.configReloaded();
            if (started && RuntimeEnvironment.host() == null)
                CultAPI.INSTANCE
                        .getScheduler()
                        .getAsyncScheduler()
                        .runNow(CultAPI.INSTANCE.getGrimPlugin(), () -> Channels.RELOAD.fire(true));
            return true;
        } catch (Exception e) {
            LogUtil.error("Failed to reload config", e);
        }
        if (started && RuntimeEnvironment.host() == null)
            CultAPI.INSTANCE
                    .getScheduler()
                    .getAsyncScheduler()
                    .runNow(CultAPI.INSTANCE.getGrimPlugin(), () -> Channels.RELOAD.fire(false));
        return false;
    }

    @Override
    public void onReload(ConfigManager newConfig) {
        onReload(newConfig, false);
    }

    private void onReload(ConfigManager newConfig, boolean keepCounts) {
        if (newConfig == null) {
            LogUtil.warn("ConfigManager not set. Using default config file manager.");
            configManager = configManagerFile;
        } else {
            configManager = newConfig;
        }
        updateVariables();
        for (String warning : PunishmentManager.unknownAlertFormats(configManager)) LogUtil.warn(warning);
        for (String warning : CheckNameAudit.warnings(configManager)) LogUtil.warn(warning);
        CultAPI.INSTANCE.getAlertManager().reload(configManager);
        CultAPI.INSTANCE.getDiscordManager().reload();
        CultAPI.INSTANCE.getSpectateManager().reload();
        // First-load guard: load() calls reload() before start() runs, so this fires once with started=false before the
        // datastore exists. Subsequent /cult reload calls see started=true and proceed (including disabled→enabled
        // flips — DataStoreLifecycle.reload() re-evaluates builder.enabled() each time).
        if (!started) {
            // A reload that keeps counts has to know the groups before it even when nobody joined yet.
            PunishmentManager.forgetPlayersWhoLeft(configManager);
            return;
        }
        // Hot-reload picks up backend swaps + routing + connection-pool edits without a server restart. Drains
        // in-flight writes for shutdown-drain-timeout-ms then drops; brief mid-reload unavailability is the tradeoff.
        if (CultAPI.INSTANCE.getDataStoreLifecycle() != null) {
            CultAPI.INSTANCE.getDataStoreLifecycle().reload();
        }
        if (!keepCounts) PunishmentManager.forgetPlayersWhoLeft(configManager);
        for (CultPlayer player : CultAPI.INSTANCE.getPlayerDataManager().configChanged()) {
            player.runSafely(() -> {
                if (keepCounts) player.reloadKeepingCounts(configManager);
                else player.reload(configManager);
            });
        }
    }

    private void updateVariables() {
        variableReplacements.putIfAbsent("%player%", GrimUser::getName);
        variableReplacements.putIfAbsent("%uuid%", user -> user.getUniqueId().toString());
        variableReplacements.putIfAbsent("%ping%", user -> user.getTransactionPing() + "");
        variableReplacements.putIfAbsent("%keepalive_ping%", user -> user.getKeepAlivePing() + "");
        variableReplacements.putIfAbsent("%brand%", GrimUser::getBrand);
        variableReplacements.putIfAbsent(
                "%brandtype%",
                user -> user instanceof CultPlayer p
                        ? p.getClientClassification().brandType().label()
                        : ClientClassification.Type.UNKNOWN.label());
        variableReplacements.putIfAbsent(
                "%channeltype%",
                user -> user instanceof CultPlayer p
                        ? p.getClientClassification().channelLabel()
                        : ClientClassification.Type.UNSET.label());
        variableReplacements.putIfAbsent(
                "%modtype%",
                user -> user instanceof CultPlayer p
                        ? p.getClientClassification().modType().label()
                        : ClientClassification.Type.UNSET.label());
        variableReplacements.putIfAbsent(
                "%client_classification%",
                user -> user instanceof CultPlayer p
                        ? p.getClientClassification().summary()
                        : "");
        variableReplacements.putIfAbsent(
                "%h_sensitivity%", user -> AlertDetails.sensitivity(user.getHorizontalSensitivity(), false));
        variableReplacements.putIfAbsent(
                "%v_sensitivity%", user -> AlertDetails.sensitivity(user.getVerticalSensitivity(), false));
        variableReplacements.putIfAbsent(
                "%h_sensitivity_raw%", user -> AlertDetails.sensitivity(user.getHorizontalSensitivity(), true));
        variableReplacements.putIfAbsent(
                "%v_sensitivity_raw%", user -> AlertDetails.sensitivity(user.getVerticalSensitivity(), true));
        variableReplacements.putIfAbsent("%fast_math%", user -> !user.isVanillaMath() + "");
        variableReplacements.putIfAbsent(
                "%tps%",
                user -> String.format(
                        "%.2f", CultAPI.INSTANCE.getPlatformServer().getTPS(user.getUniqueId())));
        variableReplacements.putIfAbsent("%version%", GrimUser::getVersionName);
        variableReplacements.putIfAbsent(
                "%server%", user -> user instanceof CultPlayer player ? AlertDetails.server(player) : "unknown");
        variableReplacements.putIfAbsent(
                "%world%", user -> user instanceof CultPlayer player ? AlertDetails.world(player) : "unknown");
        variableReplacements.putIfAbsent(
                "%world_type%", user -> user instanceof CultPlayer player ? AlertDetails.worldType(player) : "unknown");
        variableReplacements.putIfAbsent(
                "%gamemode%", user -> user instanceof CultPlayer player ? AlertDetails.gamemode(player) : "unknown");
        variableReplacements.putIfAbsent(
                "%location%", user -> user instanceof CultPlayer player ? AlertDetails.location(player) : "unknown");
        variableReplacements.putIfAbsent(
                "%clock_behind%",
                user -> user instanceof CultPlayer player ? player.getClockBehindInMs() + "" : "unknown");
        variableReplacements.putIfAbsent(
                "%session_time%",
                user -> user instanceof CultPlayer player ? AlertDetails.sessionTime(player) : "unknown");
        variableReplacements.putIfAbsent(
                "%state%", user -> user instanceof CultPlayer player ? AlertDetails.notableState(player) : "unknown");
        variableReplacements.putIfAbsent(
                "%checks%", user -> user instanceof CultPlayer player ? AlertDetails.checks(player) : "unknown");
        staticReplacements.put(
                "%prefix%",
                MessageUtil.translateAlternateColorCodes(
                        '&', CultAPI.INSTANCE.getConfigManager().getPrefix()));
        staticReplacements.putIfAbsent("%cult_version%", getGrimVersion());
    }
}
