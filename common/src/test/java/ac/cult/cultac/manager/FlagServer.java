package ac.cult.cultac.manager;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.manager.MessagePlaceHolderManager;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.AbstractCheck;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.event.events.CommandExecuteEvent;
import ac.grim.grimac.api.plugin.GrimPlugin;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/**
 * One player on a server that runs a given config: raises flags of the player's checks and keeps what the punishments
 * made of them, built-in actions included. Time stands still until {@link #pass}.
 */
public final class FlagServer implements AutoCloseable {
    /** What ran: {@code due} and the command as rendered, or {@code ran} for a console command a server took. */
    public final List<String> events = new ArrayList<>();
    /** Whether a server can run commands. */
    public boolean reachable = true;

    private static final UUID ID = UUID.fromString("0b1c8f0e-6a5d-4d0f-9f7e-3c2b1a098765");

    private final Object originalLoader;
    private final Object originalConfig;
    private final GrimPlugin plugin = proxy(GrimPlugin.class, (method, args) -> null);
    private final EmbeddedChannel channel = new EmbeddedChannel();
    private final PunishmentLedger ledger = new PunishmentLedger(1000);
    private final Map<String, Check> checks = new LinkedHashMap<>();
    public final CultPlayer player;
    private ConfigManager config;
    private long now = 1_800_000_000_000L;

    public FlagServer(ConfigManager config) throws ReflectiveOperationException {
        OfflineCultTestBootstrap.installConfig();
        originalLoader = field(CultAPI.class, "loader").get(CultAPI.INSTANCE);
        originalConfig = field(CultAPI.class, "configManager").get(CultAPI.INSTANCE);
        installPlatform();
        install(config);
        player = new CultPlayer(TestUsers.create(new User.Profile(ID, "Flagged"), channel));
        for (AbstractCheck check : player.getChecks())
            if (!check.getStableKey().isEmpty()) checks.put(check.getStableKey(), (Check) check);
        connect();
    }

    private void install(ConfigManager config) throws ReflectiveOperationException {
        this.config = config;
        BaseConfigManager base = new BaseConfigManager();
        base.load(config);
        field(CultAPI.class, "configManager").set(CultAPI.INSTANCE, base);
        CultAPI.INSTANCE.getExternalAPI().onReload(config);
    }

    /** The player's checks by their stable keys. */
    public Map<String, Check> checks() {
        return checks;
    }

    public PunishmentManager punishments() {
        return player.punishmentManager;
    }

    /** Runs {@code config} from here on, as staff's reload does or with {@code keepCounts} as a managed config does. */
    public void reload(ConfigManager config, boolean keepCounts) throws ReflectiveOperationException {
        if (keepCounts) ledger.change(PunishmentManager.namedGroups(config));
        else ledger.clear(PunishmentManager.namedGroups(config));
        run(config, keepCounts);
    }

    /** Takes back the last {@link #reload} that kept the counts, which replaced {@code before}. */
    public void undo(ConfigManager before) throws ReflectiveOperationException {
        ledger.undo(PunishmentManager.namedGroups(before));
        run(before, true);
    }

    private void run(ConfigManager config, boolean keepCounts) throws ReflectiveOperationException {
        install(config);
        player.applyNetworkSettings();
        for (Check check : checks.values()) check.reload(config);
        if (keepCounts) player.punishmentManager.reloadKeepingCounts(config);
        else player.punishmentManager.reload(config);
    }

    private void connect() throws ReflectiveOperationException {
        PunishmentManager connection = new PunishmentManager(player, () -> now, ledger);
        connection.reload(config);
        field(CultPlayer.class, "punishmentManager").set(player, connection);
    }

    /** Leaves and joins again. */
    public void reconnect() throws ReflectiveOperationException {
        player.punishmentManager.release();
        connect();
    }

    public void pass(long millis) {
        now += millis;
    }

    /** One flag of the check with {@code stableKey}. */
    public void flag(String stableKey) {
        checks.get(stableKey).flag();
    }

    /** One flag the cloud service raised under {@code category} for the check it shows as {@code name}, or null. */
    public void cloud(String category, @Nullable String name) {
        player.checkManager.getCheck(CloudFlagCheck.of(category)).raise(name);
    }

    /** One flag as {@code /cloud-flags} hands it out, with its exact check and whether its category may punish. */
    public boolean told(String category, @Nullable String name, boolean broad) {
        return told(category, new CloudCause(name, broad));
    }

    public boolean told(String category, CloudCause cause) {
        return player.checkManager.getCheck(CloudFlagCheck.of(category)).raise(cause, List.of());
    }

    /** The events so far, which are forgotten. */
    public List<String> take() {
        List<String> taken = List.copyOf(events);
        events.clear();
        return taken;
    }

    private void installPlatform() throws ReflectiveOperationException {
        PlatformServer server = proxy(PlatformServer.class, (method, args) -> switch (method) {
            case "dispatchCommand" -> {
                if (reachable) events.add("ran " + args[1]);
                yield reachable;
            }
            case "getPlatformImplementationString" -> "test";
            default -> null;
        });
        GlobalRegionScheduler global = proxy(GlobalRegionScheduler.class, (method, args) -> {
            if (method.equals("run")) ((Runnable) args[1]).run();
            return null;
        });
        PlatformScheduler scheduler = proxy(
                PlatformScheduler.class, (method, args) -> method.equals("getGlobalRegionScheduler") ? global : null);
        MessagePlaceHolderManager placeholders = (subject, text) -> text;
        Object loader = Proxy.newProxyInstance(
                PlatformLoader.class.getClassLoader(),
                new Class<?>[] {PlatformLoader.class},
                (self, method, args) -> switch (method.getName()) {
                    case "getPlatformServer" -> server;
                    case "getScheduler" -> scheduler;
                    case "getMessagePlaceHolderManager" -> placeholders;
                    default -> method.invoke(originalLoader, args);
                });
        field(CultAPI.class, "loader").set(CultAPI.INSTANCE, loader);
        CultAPI.INSTANCE
                .getEventBus()
                .get(CommandExecuteEvent.class)
                .onCommandExecuteSupplier(
                        plugin,
                        (user, flagged, verbose, command, cancelled) -> {
                            events.add("due " + command);
                            // A built-in action goes no further than here.
                            return cancelled || ParsedCommandText.builtin(command);
                        },
                        0,
                        false);
    }

    /** Tells a rendered built-in action by the marks the tests' message formats start with. */
    public static final class ParsedCommandText {
        public static final String ALERT = "ALERT ";
        public static final String SUSPECT = "SUSPECT ";
        public static final String PROXY = "PROXY ";

        static boolean builtin(String command) {
            return command.startsWith(ALERT)
                    || command.startsWith(SUSPECT)
                    || command.startsWith(PROXY)
                    || command.equals("[webhook]")
                    || command.equals("[log]");
        }
    }

    private interface Answer {
        Object to(String method, Object[] args);
    }

    /** A {@code type} that does nothing but answer; an answer of null is the return type's zero. */
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            if (method.getName().equals("equals")) return self == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(self);
            Object given = answer.to(method.getName(), args);
            Class<?> wanted = method.getReturnType();
            if (given != null || !wanted.isPrimitive() || wanted == void.class) return given;
            return Array.get(Array.newInstance(wanted, 1), 0);
        }));
    }

    static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @Override
    public void close() throws ReflectiveOperationException {
        CultAPI.INSTANCE.getEventBus().unregisterAllListeners(plugin);
        player.onRemove();
        channel.finishAndReleaseAll();
        field(CultAPI.class, "configManager").set(CultAPI.INSTANCE, originalConfig);
        CultAPI.INSTANCE
                .getExternalAPI()
                .onReload(CultAPI.INSTANCE.getConfigManager().getConfig());
        field(CultAPI.class, "loader").set(CultAPI.INSTANCE, originalLoader);
    }
}
