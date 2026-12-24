package ac.cult.cultac.manager;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.command.commands.CheckListing;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.ConfigFolders;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.PlatformLoader;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.manager.MessagePlaceHolderManager;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.AbstractCheck;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.event.events.CommandExecuteEvent;
import ac.grim.grimac.api.plugin.GrimPlugin;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;

/**
 * What the build that loaded this class does with a config folder, as text. {@link ConfigFolderParityTest} loads it into
 * an earlier build as well, so it calls only what both builds have and hands back only JDK types.
 */
public final class ConfigFolderProbe implements AutoCloseable {
    private static final String[] COMMANDS = {"kick", "ban", "say"};
    private static final UUID PLAYER = UUID.fromString("21833cb0-cf90-4011-a73b-a0e645f22054");

    // The platform and the config this build ran on before.
    private final Object originalLoader;
    private final Object originalConfig;

    private final ConfigFolders.Recorded config;
    private final EmbeddedChannel channel = new EmbeddedChannel();
    private final CultPlayer player;
    private final Map<String, Check> checks = new TreeMap<>();

    private final GrimPlugin plugin = proxy(GrimPlugin.class, (method, args) -> null);

    // What the flags ran, and the step, the clock and the server they ran on.
    private final List<String> ran = new ArrayList<>();
    private String step;
    private long now;
    private boolean reachable;
    private PunishmentLedger ledger;

    public ConfigFolderProbe(String folder) throws Exception {
        this(() -> ConfigFolders.load(Path.of(folder)));
    }

    /** @param load what loads the config to look at once the platform is there */
    ConfigFolderProbe(Callable<ConfigFolders.Recorded> load) throws Exception {
        OfflineCultTestBootstrap.installConfig();
        originalLoader = field(CultAPI.class, "loader").get(CultAPI.INSTANCE);
        originalConfig = field(CultAPI.class, "configManager").get(CultAPI.INSTANCE);
        installPlatform();
        BaseConfigManager base = new BaseConfigManager();
        try {
            config = load.call();
            base.load(config);
        } catch (Exception refused) {
            removePlatform();
            throw refused;
        }
        field(CultAPI.class, "configManager").set(CultAPI.INSTANCE, base);
        CultAPI.INSTANCE.getExternalAPI().onReload(config);
        player = new CultPlayer(TestUsers.create(new User.Profile(PLAYER, "Parity"), channel));
        for (AbstractCheck check : player.getChecks()) {
            // The engine's own helpers have no name, so no group and no setting reaches them.
            if (!check.getStableKey().isEmpty()) checks.put(check.getStableKey(), (Check) check);
        }
    }

    /** Every value the config's getters answered, as {@code getter key (default)}. */
    public Map<String, String> reads() {
        return new TreeMap<>(config.reads);
    }

    /** The stable keys of the checks each punishment group holds. */
    public Map<String, String> held() throws ReflectiveOperationException {
        Map<String, String> held = new TreeMap<>();
        // One build keeps them as a set, another as a list.
        Field checks = field(PunishGroup.class, "checks");
        for (PunishGroup group : groups(player.punishmentManager)) {
            Set<String> keys = new TreeSet<>();
            for (Object check : (Collection<?>) checks.get(group)) keys.add(((AbstractCheck) check).getStableKey());
            held.put(group.name, String.join(" ", keys));
        }
        return held;
    }

    /** What {@code /cult info checks} lists, and where the name of each check in an alert leads. */
    public List<String> listing() {
        List<String> lines = new ArrayList<>(CheckListing.lines(proxy(Sender.class, (method, args) -> null), config));
        for (Map.Entry<String, Check> check : checks.entrySet()) {
            Component name = Component.text(check.getValue().getDisplayName());
            lines.add(check.getKey() + " " + CheckListing.text(CheckNameLink.link(name, check.getValue())));
        }
        return lines;
    }

    /** The stable keys of the checks each of {@code names} would switch off in {@code checks-off}. */
    public Map<String, String> switchedOff(List<String> names) {
        int version = CheckNames.version(config, CheckNames.CONFIG_KEY);
        Map<String, String> switchedOff = new TreeMap<>();
        for (String name : names) {
            List<String> keys = BaseConfigManager.checkKeys(List.of(name), version, "The probe");
            switchedOff.put(name, String.join(" ", new TreeSet<>(keys)));
        }
        return switchedOff;
    }

    /**
     * What each check made of the config, by its stable key: its names, the permission nodes it asks for and every plain
     * value it keeps.
     */
    public Map<String, Map<String, String>> checks() throws ReflectiveOperationException {
        List<String> nodes = new ArrayList<>();
        player.platformPlayer = proxy(PlatformPlayer.class, (method, args) -> {
            if (method.equals("hasPermission")) nodes.add((String) args[0]);
            return null;
        });
        Map<String, Map<String, String>> all = new TreeMap<>();
        for (Map.Entry<String, Check> entry : checks.entrySet()) {
            Check check = entry.getValue();
            Map<String, String> values = new TreeMap<>();
            nodes.clear();
            check.updatePermissions();
            values.put("permission nodes", nodes.toString());
            values.put("enabled", "" + check.isEnabled());
            values.put("runs", "" + check.runs());
            values.put("records flags", "" + check.canRecordFlags());
            for (Class<?> type = check.getClass(); type != Object.class; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    field.setAccessible(true);
                    Object value = field.get(check);
                    if (plain(value)) values.put(type.getSimpleName() + "." + field.getName(), "" + value);
                }
            }
            all.put(entry.getKey(), values);
        }
        player.platformPlayer = null;
        return all;
    }

    private static boolean plain(Object value) {
        return value == null
                || value instanceof Number
                || value instanceof Boolean
                || value instanceof String
                || value instanceof Pattern
                || value instanceof Enum<?>
                || value instanceof Collection<?> many && many.stream().allMatch(ConfigFolderProbe::plain);
    }

    /**
     * What random flags of the checks {@code keys} names run: every command as rendered, built-in actions included,
     * with the step it ran at. The steps are the same for the same arguments: flags at random times over one or two
     * connections, reconnects, both ways a reload starts the counts over, reloads of one connection with settings of its
     * own, paused punishments, and a server that cannot run commands for a while.
     */
    public List<String> commands(List<String> keys, int sequences) throws ReflectiveOperationException {
        ran.clear();
        List<ConfigManager> settings = List.of(config, unnamed(0), unnamed(1));
        for (int s = 0; s < sequences; s++) {
            SplittableRandom random = new SplittableRandom(20_261_222L + s);
            ledger = new PunishmentLedger(4);
            now = 1_800_000_000_000L;
            reachable = true;
            field(CultPlayer.class, "punishmentsPaused").set(player, false);
            List<PunishmentManager> connections = new ArrayList<>(List.of(connect()));
            List<Check> flagging = new ArrayList<>();
            for (int i = 1 + random.nextInt(6); i > 0; i--)
                flagging.add(checks.get(keys.get(random.nextInt(keys.size()))));
            for (int i = 0; i < 60; i++) {
                step = s + "." + i + " ";
                now += gap(random);
                int at = random.nextInt(connections.size());
                switch (random.nextInt(100)) {
                    case 0, 1 -> {
                        connections.remove(at).release();
                        connections.add(connect());
                    }
                    case 2 -> {
                        if (connections.size() == 1) connections.add(connect());
                        else connections.remove(at).release();
                    }
                    case 3 -> {
                        ledger.clear();
                        for (PunishmentManager connection : connections) connection.reload(config);
                    }
                    case 4 -> connections.get(at).reload(settings.get(random.nextInt(settings.size())));
                    case 5, 6 -> field(CultPlayer.class, "punishmentsPaused").set(player, random.nextBoolean());
                    case 7, 8 -> reachable = random.nextBoolean();
                    case 9, 10 -> connections.get(at).deliverWaiting();
                    default -> {
                        field(CultPlayer.class, "punishmentManager").set(player, connections.get(at));
                        flagging.get(random.nextInt(flagging.size())).flag();
                    }
                }
            }
            for (PunishmentManager connection : connections) connection.release();
        }
        return List.copyOf(ran);
    }

    /** The config from a provider that lists the punishment groups without their names, the first {@code left} out. */
    private ConfigManager unnamed(int left) {
        List<String> groups = config.getStringListElse("Punishments", List.of());
        List<String> listed = groups.subList(left, groups.size());
        return (ConfigManager) Proxy.newProxyInstance(
                ConfigManager.class.getClassLoader(), new Class<?>[] {ConfigManager.class}, (self, method, args) -> {
                    boolean asked = args != null && args[0].equals("Punishments");
                    if (asked) return method.getName().equals("getStringListElse") ? listed : null;
                    // A getter answers a missing stamp with the one its own build ships.
                    if (args != null && args[0].equals(CheckNames.PUNISHMENTS_KEY))
                        return CheckNames.written(config, CheckNames.PUNISHMENTS_KEY);
                    return method.invoke(config, args);
                });
    }

    private PunishmentManager connect() {
        PunishmentManager connection = new PunishmentManager(player, () -> now, ledger);
        connection.reload(config);
        return connection;
    }

    private static long gap(SplittableRandom random) {
        return switch (random.nextInt(10)) {
            case 0, 1, 2, 3 -> 0;
            case 4, 5, 6 -> random.nextLong(1_000);
            case 7, 8 -> random.nextLong(60_000);
            default -> random.nextLong(400_000);
        };
    }

    /** Runs global tasks at once and keeps every command; built-in actions go no further than the command event. */
    private void installPlatform() throws ReflectiveOperationException {
        PlatformServer server = proxy(PlatformServer.class, (method, args) -> switch (method) {
            case "dispatchCommand" -> {
                if (reachable) ran.add(step + "ran " + args[1] + " at violation " + args[4]);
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
                            ran.add(step + "due " + command);
                            for (String word : COMMANDS) if (command.startsWith(word + " ")) return cancelled;
                            return true;
                        },
                        0,
                        false);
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

    @SuppressWarnings("unchecked")
    private static List<PunishGroup> groups(PunishmentManager manager) throws ReflectiveOperationException {
        return (List<PunishGroup>) field(PunishmentManager.class, "groups").get(manager);
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private void removePlatform() throws ReflectiveOperationException {
        CultAPI.INSTANCE.getEventBus().unregisterAllListeners(plugin);
        field(CultAPI.class, "loader").set(CultAPI.INSTANCE, originalLoader);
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
