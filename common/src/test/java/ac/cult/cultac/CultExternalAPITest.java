package ac.cult.cultac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.StampedConfig;
import ac.cult.cultac.checks.impl.sprint.SprintD;
import ac.cult.cultac.manager.CommandRecorder;
import ac.cult.cultac.manager.PunishmentManager;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.runtime.EngineRuntime;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.PlayerDataManager;
import ac.cult.reload.api.HostContext;
import ac.cult.reload.api.RuntimeInstance;
import ac.grim.grimac.api.config.ConfigManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Both kinds of reload, from the API down to the punishment groups of connected and departed players. */
class CultExternalAPITest {
    private final UUID id = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final List<Connection> connections = new ArrayList<>();
    // How those who joined in earnest leave.
    private final List<Runnable> joined = new ArrayList<>();
    // What the configuration files say; a reload reads them again.
    private final Map<String, Object> files = new HashMap<>();
    private final Map<String, Object> groups = new LinkedHashMap<>();
    // The engine as the reload host calls it.
    private final RuntimeInstance runtime = mock(EngineRuntime.class, CALLS_REAL_METHODS);
    private CultExternalAPI api;
    private BaseConfigManager before;
    private CommandRecorder platform;

    /** A loader's host API from before a reload could keep counts. */
    interface OlderHost {
        String build();
    }

    @BeforeEach
    void start() throws ReflectiveOperationException {
        OfflineCultTestBootstrap.installConfig();
        api = CultAPI.INSTANCE.getExternalAPI();
        before = CultAPI.INSTANCE.getConfigManager();
        platform = new CommandRecorder();
        set(CultAPI.class, CultAPI.INSTANCE, "configManager", new BaseConfigManager());
        group("Movement", "SprintD", "3:0 ban movement");
        load(StampedConfig.of(files));
    }

    /** The load before the engine starts. */
    private void load(ConfigManager config) throws ReflectiveOperationException {
        set(CultExternalAPI.class, api, "started", false);
        api.reload(config);
        set(CultExternalAPI.class, api, "started", true);
    }

    @AfterEach
    void stop() throws ReflectiveOperationException {
        for (Connection connection : List.copyOf(connections)) connection.leave();
        joined.forEach(Runnable::run);
        set(CultExternalAPI.class, api, "started", false);
        set(CultAPI.class, CultAPI.INSTANCE, "configManager", before);
        api.onReload(before.getConfig());
        platform.close();
    }

    @Test
    void settingsFromElsewhereKeepTheCountsOfEveryGroupTheyLeaveAsItIs() {
        group("Speed", "SprintD", "3:0 kick speed");
        assertTrue(api.reloadAsync().join());
        Connection connected = new Connection(id);
        connected.flag(2);
        Connection leaving = new Connection(other);
        leaving.flag(2);
        leaving.leave();

        group("Speed", "SprintD", "2:0 kick speeding");
        assertTrue(api.reloadKeepingCounts().join());
        connected.flag(1);
        assertEquals(List.of("ban movement"), platform.ran);
        new Connection(other).flag(1);
        assertEquals(List.of("ban movement", "ban movement"), platform.ran);
        connected.flag(1);
        assertEquals(List.of("ban movement", "ban movement", "kick speeding"), platform.ran);
    }

    @Test
    void aReloadByStaffStartsEveryCountOver() {
        Connection connected = new Connection(id);
        connected.flag(2);
        Connection leaving = new Connection(other);
        leaving.flag(2);
        leaving.leave();

        assertTrue(api.reloadAsync().join());
        connected.flag(2);
        new Connection(other).flag(2);
        assertEquals(List.of(), platform.ran);
        connected.flag(1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    @Test
    void aGenerationTakesSettingsBackWithTheCountsFromBefore() throws Exception {
        ConfigManager old = read();
        assertTrue(runtime.applyReloadKeepingCounts(old, false));
        Connection connected = new Connection(id);
        connected.flag(2);

        group("Movement", "SprintD", "2:0 kick movement");
        assertTrue(runtime.applyReloadKeepingCounts(read(), false));
        connected.flag(1);
        assertTrue(runtime.applyReloadKeepingCounts(old, true));
        connected.flag(1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    /** Settings that were taken and turned out wrong. */
    @Test
    void settingsThatGiveWayPutEveryCountBack() {
        assertTrue(api.reloadAsync().join());
        Connection connected = new Connection(id);
        connected.flag(2);
        Connection leaving = new Connection(other);
        leaving.flag(2);
        leaving.leave();

        group("Movement", "SprintD", "2:0 kick movement");
        assertTrue(api.reloadKeepingCounts().join());
        connected.flag(1);
        group("Movement", "SprintD", "3:0 ban movement");
        assertTrue(api.reloadBack().join());
        connected.flag(1);
        assertEquals(List.of("ban movement"), platform.ran);
        new Connection(other).flag(1);
        assertEquals(List.of("ban movement", "ban movement"), platform.ran);

        group("Movement", "SprintD", "9:0 kick movement");
        assertTrue(api.reloadKeepingCounts().join());
        group("Movement", "SprintD", "3:0 ban movement");
        assertTrue(api.reloadKeepingCounts().join());
        new Connection(UUID.randomUUID()).flag(2);
        connected.flag(2);
        assertEquals(List.of("ban movement", "ban movement"), platform.ran, "another change is no way back");
    }

    @Test
    void settingsThatCannotBeReadLeaveTheCountsAlone() throws Exception {
        Connection connected = new Connection(id);
        connected.flag(2);
        ConfigManager old = read();
        group("Movement", "SprintD", "2:0 kick movement");
        files.put(CheckNames.PUNISHMENTS_KEY, CheckNames.LATEST + 1);
        assertFalse(runtime.applyReloadKeepingCounts(read(), false));

        assertTrue(runtime.applyReloadKeepingCounts(old, false));
        connected.flag(1);
        assertEquals(List.of("ban movement"), platform.ran);
    }

    /** The first change since the start, and nobody had joined before it. */
    @Test
    void aPlayerWhoJoinsWhileTheFirstChangeComesInCountsOn() throws ReflectiveOperationException {
        // No other test loads these groups.
        groups.clear();
        group("First", "SprintD", "3:0 ban first");
        load(read());
        group("Speed", "SprintD", "9:0 kick speed");
        ConfigManager next = read();

        // The steps of the change up to where the connections reload.
        PunishmentManager.keepCounts(next);
        new Connection(id).flag(2);
        CultAPI.INSTANCE.getConfigManager().load(next);
        new Connection(id).flag(1);
        assertEquals(List.of("ban first"), platform.ran);
    }

    /** Files that are read where the engine runs them: a player who joins right then sees them before the counts move. */
    @Test
    void aPlayerWhoJoinsBeforeTheCountsMoveKeepsTheirs() throws ReflectiveOperationException {
        ReadInPlace config = new ReadInPlace();
        load(config);
        Connection connected = new Connection(id);
        connected.flag(2);
        Connection leaving = new Connection(other);
        leaving.flag(2);
        leaving.leave();

        group("Speed", "SprintD", "9:0 kick speed");
        List<Connection> joined = new ArrayList<>();
        config.onceRead = () -> {
            joined.add(new Connection(other));
            joined.add(new Connection(id));
        };
        assertTrue(api.reloadKeepingCounts().join());
        assertEquals(2, joined.size());
        joined.getFirst().flag(1);
        assertEquals(List.of("ban movement"), platform.ran);
        connected.flag(1);
        assertEquals(List.of("ban movement", "ban movement"), platform.ran);
        joined.getLast().flag(1);
        assertEquals(List.of("ban movement", "ban movement"), platform.ran, "both connections count together");
    }

    /** A player who read the config before a reload and is only known to the engine after it. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPlayerWhoJoinsWhileAReloadRunsGetsItsGroups(boolean keepCounts) throws ReflectiveOperationException {
        ReadInPlace config = new ReadInPlace();
        load(config);
        Connection leaving = new Connection(id);
        leaving.flag(2);
        leaving.leave();
        group("Speed", "SprintD", "1:0 kick speed");
        // The last thing a player who joins reads.
        config.onceJoined = () -> {
            CompletableFuture<Boolean> reload = keepCounts ? api.reloadKeepingCounts() : api.reloadAsync();
            assertTrue(reload.join());
        };
        CultPlayer late = join(id);
        assertNull(config.onceJoined);
        late.checkManager.getCheck(SprintD.class).flag();
        assertEquals(keepCounts ? List.of("ban movement", "kick speed") : List.of("kick speed"), platform.ran);
    }

    /** The other order: the player reads the new config, and the engine knows them before the reload gets to them. */
    @Test
    void aPlayerTheReloadStillReachesKeepsTheirCounts() throws ReflectiveOperationException {
        ReadInPlace config = new ReadInPlace();
        load(config);
        Connection leaving = new Connection(id);
        leaving.flag(2);
        leaving.leave();
        group("Speed", "SprintD", "1:0 kick speed");
        List<CultPlayer> joined = new ArrayList<>();
        config.onceRead = () -> joined.add(join(id));
        assertTrue(api.reloadKeepingCounts().join());
        joined.getFirst().checkManager.getCheck(SprintD.class).flag();
        assertEquals(List.of("ban movement", "kick speed"), platform.ran);
    }

    @Test
    void anEngineAsksItsLoaderToReloadEveryGeneration() throws ReflectiveOperationException {
        CompletableFuture<Boolean> reloaded = new CompletableFuture<>();
        HostContext host = mock(HostContext.class);
        when(host.reloadKeepingCounts()).thenReturn(reloaded);
        set(RuntimeEnvironment.class, null, "context", host);
        try {
            CompletableFuture<Boolean> asked = api.reloadKeepingCounts();
            assertFalse(asked.isDone());
            reloaded.complete(true);
            assertTrue(asked.join());
        } finally {
            set(RuntimeEnvironment.class, null, "context", null);
        }
    }

    @Test
    void aLoaderFromBeforeTheMethodIsToldApart() {
        assertTrue(CultExternalAPI.keepsCounts(HostContext.class));
        assertFalse(CultExternalAPI.keepsCounts(OlderHost.class));
    }

    private void group(String name, String check, String... commands) {
        groups.put(name, new LinkedHashMap<>(Map.of("checks", List.of(check), "commands", List.of(commands))));
        files.put("Punishments", new LinkedHashMap<>(groups));
    }

    /** A config whose reload changes what it answers at once, with somebody joining at the moments that matter. */
    private final class ReadInPlace implements InvocationHandler {
        private ConfigManager read = read();
        private final ConfigManager self = (ConfigManager)
                Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ConfigManager.class}, this);
        /** Runs once the files are read and before anything is made of them. */
        private Runnable onceRead;
        /** Runs when the next player who joins has read all of the config. */
        private Runnable onceJoined;

        @Override
        public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
            if (method.getName().equals("reload")) {
                read = read();
                Runnable then = onceRead;
                onceRead = null;
                if (then != null) then.run();
                return null;
            }
            Object answer = method.invoke(read, arguments);
            if (onceJoined != null && arguments != null && arguments[0].equals(Check.SKIP_UNHELD_KEY)) {
                Runnable then = onceJoined;
                onceJoined = null;
                then.run();
            }
            return answer;
        }
    }

    private void load(ReadInPlace config) throws ReflectiveOperationException {
        load(config.self);
    }

    /** A player who joins the way they do in earnest. */
    private CultPlayer join(UUID id) {
        EmbeddedChannel channel = new EmbeddedChannel();
        User user = TestUsers.create(new User.Profile(id, "Joining"), channel);
        PlayerDataManager players = CultAPI.INSTANCE.getPlayerDataManager();
        players.addUser(user);
        joined.add(() -> {
            players.remove(user);
            channel.finishAndReleaseAll();
        });
        return players.getPlayer(user);
    }

    /** The files as they are, whatever is written to them later. */
    private ConfigManager read() {
        return StampedConfig.of(new HashMap<>(files));
    }

    /** A connection the engine knows; it runs a task handed to its loop at once. */
    private final class Connection {
        private final EmbeddedChannel channel = new EmbeddedChannel();
        private final CultPlayer player;

        Connection(UUID id) {
            player = new CultPlayer(TestUsers.create(new User.Profile(id, "Flagged"), channel));
            tracked().add(player);
            connections.add(this);
        }

        void flag(int times) {
            Check check = player.checkManager.getCheck(SprintD.class);
            for (int i = 0; i < times; i++) check.flag();
        }

        void leave() {
            connections.remove(this);
            tracked().remove(player);
            player.onRemove();
            channel.finishAndReleaseAll();
        }
    }

    @SuppressWarnings("unchecked")
    private static Set<CultPlayer> tracked() {
        try {
            Field players = PlayerDataManager.class.getDeclaredField("activePlayers");
            players.setAccessible(true);
            return (Set<CultPlayer>) players.get(CultAPI.INSTANCE.getPlayerDataManager());
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void set(Class<?> type, Object of, String name, Object value) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(of, value);
    }
}
