package ac.cult.cultac.cloud;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.bans.PunishmentBans;
import ac.cult.cultac.cloud.diag.PredictionDiagnostics;
import ac.cult.cultac.cloud.flags.CloudFlags;
import ac.cult.cultac.cloud.settings.CloudStaffSettings;
import ac.cult.cultac.manager.BanCause;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.datastore.PlayerToggleStore;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The anticheat's only way into the cloud upload. Until {@code cloud.url}, {@code cloud.api-key} or
 * {@code CULTAC_CLOUD_API_KEY} is set, every call returns at once and no other cloud class is loaded.
 */
public final class CloudModule {
    /** A config has named the upload: calls reach {@link CloudService} from here on. */
    private static volatile boolean loaded;
    /** A newer runtime generation took over; an upload this one has not loaded stays unloaded. */
    private static volatile boolean superseded;

    private static volatile Runnable turnedOn = () -> {};
    private static volatile Runnable turnedOff = () -> {};

    private CloudModule() {}

    /** Applies the config's {@code cloud} section; at startup and after each reload. */
    public static void configReloaded() {
        if (!loaded) {
            if (superseded) return;
            ConfigManager config = CultAPI.INSTANCE.getConfigManager().getConfig();
            if (url(config).isEmpty() && apiKey(config, System::getenv).isEmpty()) return;
            CloudService.listenForTeam();
            loaded = true;
        }
        CloudService.configReloaded();
        PredictionDiagnostics.readServerFields();
    }

    /**
     * Whether {@code config}, the server's own files, lets the cloud portal set this server's config: also where they
     * do not have the option, but not where its value is no yes or no.
     */
    public static boolean remoteConfig(ConfigManager config) {
        boolean absent =
                !(config instanceof ConfigManagerFileImpl files) || files.written("cloud.remote-config") == null;
        return config.getBooleanElse("cloud.remote-config", absent);
    }

    /** Whether the cloud portal sets this server's config: its own files let it, and the upload is configured. */
    public static boolean manages(ConfigManager config) {
        return remoteConfig(config)
                && config.getBooleanElse("cloud.enabled", true)
                && !url(config).isEmpty()
                && !apiKey(config, System::getenv).isEmpty();
    }

    /** The service's address, {@code cloud.url}; empty is off. */
    static String url(ConfigManager config) {
        String value = config.getStringElse("cloud.url", "");
        return value == null ? "" : value.strip();
    }

    /** This server's intake key: {@code CULTAC_CLOUD_API_KEY}, else {@code cloud.api-key}; empty is off. */
    static String apiKey(ConfigManager config, Function<String, String> env) {
        return setting(config, env, "cloud.api-key", "CULTAC_CLOUD_API_KEY", "");
    }

    /** The environment variable when set and not blank, else the config value when not blank, else {@code fallback}. */
    static String setting(
            ConfigManager config, Function<String, String> env, String key, String envName, String fallback) {
        String value = env.apply(envName);
        if (value == null || value.isBlank()) value = config.getStringElse(key, fallback);
        if (value == null || value.isBlank()) return fallback;
        return value.strip();
    }

    /** {@code player} is tracked. Any thread. */
    public static void playerRegistered(CultPlayer player) {
        if (loaded) CloudService.playerRegistered(player);
    }

    /** {@code player} is no longer tracked. */
    public static void playerRemoved(UUID player) {
        if (loaded) CloudService.playerRemoved(player);
    }

    /** {@code player}'s connection moves to a newer runtime; on the connection's packet owner. */
    public static void released(CultPlayer player) {
        if (loaded) CloudCapture.release(player);
    }

    /**
     * {@code player} is on a server whose companion keeps them out of the cloud: nothing is captured until their next
     * play login. On the packet owner.
     */
    public static void captureOff(CultPlayer player) {
        if (loaded) CloudCapture.off(player);
    }

    /** Whether the cloud records {@code player} on the server they are on, as far as the config decides. Any thread. */
    public static boolean captures(CultPlayer player) {
        return loaded && CloudCapture.captures(player);
    }

    /** Staff member {@code player} joined: their staff settings in the cloud apply once read. */
    public static void staffJoined(PlatformPlayer player) {
        if (loaded) CloudStaffSettings.join(player);
    }

    /** Saves {@code changes} to staff member {@code player}'s settings in the cloud. Any thread. */
    public static void staffSettingsChanged(UUID player, Map<String, String> changes) {
        if (loaded) CloudStaffSettings.send(player, changes);
    }

    /** {@code local}, each user toggle also saved to the cloud. */
    public static PlayerToggleStore staffToggles(PlayerToggleStore local) {
        return staffToggles(local, CloudModule::staffSettingsChanged);
    }

    static PlayerToggleStore staffToggles(PlayerToggleStore local, BiConsumer<UUID, Map<String, String>> save) {
        return new PlayerToggleStore() {
            @Override
            public void prefetch(@NotNull UUID uuid, @NotNull UUID connectionId) {
                local.prefetch(uuid, connectionId);
            }

            @Override
            public @Nullable Boolean current(@NotNull UUID uuid, @NotNull String key) {
                return local.current(uuid, key);
            }

            @Override
            public void applyUserToggle(@NotNull UUID uuid, @NotNull String key, boolean value) {
                local.applyUserToggle(uuid, key, value);
                save.accept(uuid, Map.of(key, Boolean.toString(value)));
            }

            @Override
            public void evict(@NotNull UUID uuid, @NotNull UUID connectionId) {
                local.evict(uuid, connectionId);
            }

            @Override
            public void shutdown() {
                local.shutdown();
            }
        };
    }

    /** Plugin disable. */
    public static void shutdown() {
        if (loaded) CloudService.shutdown();
    }

    /**
     * A newer runtime generation took over: the players still here keep streaming under server ids ending in
     * {@code drainSuffix}, and a reload still applies. Does not block.
     */
    public static void superseded(String drainSuffix) {
        superseded = true;
        if (loaded) CloudService.superseded(drainSuffix);
    }

    /** {@code player} left this instance; a ban the cloud service sends for them later goes by what they were now. */
    public static void left(CultPlayer player) {
        if (loaded && CloudService.enabled()) CloudFlags.left(player);
    }

    /**
     * Reports to the cloud service that a punishment group ran a ban command, while the upload is on. Reporting must
     * never stop the command, so a failure here is dropped.
     */
    public static void banRan(
            CultPlayer player, @Nullable String check, String key, String group, List<BanCause> causes) {
        if (!loaded || !CloudService.enabled()) return;
        try {
            PunishmentBans.report(CloudService.settings(), player, check, key, group, causes);
        } catch (RuntimeException | LinkageError unavailable) {
            // The ban still ran; only its metric is lost.
        }
    }

    /** The upload's current settings; null until a config names the upload. Any thread. */
    public static @Nullable CloudSettings settings() {
        return loaded ? CloudService.settings() : null;
    }

    /** The upload's status, one line each. */
    public static List<String> status() {
        return loaded ? CloudService.status() : List.of("Cloud upload off");
    }

    /**
     * The platform's cloud glue: {@code on} runs, in place of any earlier hook, each time the upload turns on, before
     * any capture installs, and {@code off} each time it turns off. Neither runs while the upload is not configured.
     */
    public static void platformHooks(Runnable on, Runnable off) {
        turnedOn = on;
        turnedOff = off;
    }

    static Runnable turnedOn() {
        return turnedOn;
    }

    static Runnable turnedOff() {
        return turnedOff;
    }
}
