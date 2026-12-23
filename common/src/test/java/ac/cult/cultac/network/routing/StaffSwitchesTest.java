package ac.cult.cultac.network.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.command.commands.TestObserve;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.manager.config.managed.ManagedConfig;
import ac.cult.cultac.manager.config.managed.Revision;
import ac.cult.cultac.manager.config.managed.RevisionStore;
import ac.cult.cultac.manager.config.managed.ServerFiles;
import ac.cult.cultac.manager.config.managed.TestRevisions;
import ac.cult.cultac.network.routing.NetSettings.Baseline;
import ac.cult.cultac.platform.api.sender.Sender;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/** Of the switches both the website and staff set on a server, the newest word decides. */
class StaffSwitchesTest {
    private static final String DORMANT = BaseConfigManager.DORMANT_KEY;
    private static final String OBSERVE = BaseConfigManager.OBSERVE_ONLY_KEY;
    private static final String PAUSE = BaseConfigManager.PAUSE_PUNISHMENTS_KEY;
    private static final String CHECK = "on:Speed";
    private static final List<String> SWITCHES = List.of(DORMANT, OBSERVE, PAUSE, CHECK);

    private final AtomicLong clock = new AtomicLong(1_793_140_000_000L);
    private final TestNetworks networks = new TestNetworks(new FakeBroker(), clock);
    private final Sender staff = mock(Sender.class);

    @TempDir
    Path folder;

    private PlainPlaceholders placeholders;

    @BeforeAll
    static void config() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        placeholders = new PlainPlaceholders();
        when(staff.getName()).thenReturn("Mod");
        when(staff.getUniqueId()).thenReturn(new UUID(0, 1));
        when(staff.hasPermission(anyString())).thenReturn(true);
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        placeholders.close();
        TestRevisions.stop(folder);
    }

    /** A server in {@link #folder}: its files, its save and its network settings are real, only a reload is short. */
    private final class Server implements NetCommands.Local {
        private NetCommands.Options options = NetCommands.Options.DEFAULT;
        private ServerFiles files = new ServerFiles(List.of(), List.of());
        private @Nullable ManagedConfig managed;
        private NetworkService service;
        private int revisions;
        private int reloads;
        /** Whether reloads fail, and whether they succeed without changing the loaded observe-only mode. */
        private boolean fails;

        private boolean stuck;
        private boolean observeOnly;

        Server start() {
            load();
            service = networks.service("p1").transport(null).net(this).start();
            heard();
            return this;
        }

        Server restart() {
            networks.stop(service);
            TestRevisions.stop(folder);
            return start();
        }

        private void load() {
            try {
                files = new ServerFiles(List.of(tree()), List.of());
                managed = store().over(files);
            } catch (ManagedConfig.Refused refused) {
                throw new AssertionError(refused);
            }
            if (!stuck) observeOnly = loaded(OBSERVE);
        }

        private void heard() {
            if (managed != null) store().heard(files);
            service.netSettings().configLoaded();
        }

        @Override
        public CompletableFuture<Boolean> reload() {
            if (++reloads > 50) throw new AssertionError("reloads without end");
            if (fails) return CompletableFuture.completedFuture(false);
            load();
            heard();
            return CompletableFuture.completedFuture(true);
        }

        /** The website sets {@code values}, none of its own for an empty map; whether the server took them. */
        boolean website(Map<String, Object> values) throws IOException {
            Revision wanted =
                    values.isEmpty() ? null : new Revision("%064x".formatted(++revisions), revisions, true, values);
            store().attempt(
                            wanted,
                            key -> Math.max(clock.get(), service.netSettings().lastSet(key) + 1));
            if (!reload().join()) {
                store().withdraw();
                return false;
            }
            store().keep(wanted);
            store().heard(files);
            return true;
        }

        /** Staff run {@code /cult net all <line>}. */
        void network(String command, String... args) {
            CompletableFuture<Void> done = service.netCommands().issue(staff, "all", command, List.of(args));
            service.netCommands().expireAll().join();
            done.join();
        }

        void network(String key, boolean value) {
            switch (key) {
                case DORMANT -> network("toggle", value ? "off" : "on");
                case OBSERVE -> network("observe", value ? "on" : "off");
                case PAUSE -> network("punish", value ? "off" : "on");
                default -> network("check", "Speed", value ? "on" : "off");
            }
        }

        /** Staff run {@code /cult observe}. */
        boolean observe(boolean value) {
            return TestObserve.switchTo(value, configFile(), () -> {
                edited();
                return reload();
            });
        }

        /** Staff write {@code value} into config.yml, which counts from the next reload on. */
        void edit(String key, boolean value) throws IOException {
            Map<String, Object> tree = new LinkedHashMap<>(tree());
            tree.put(BaseConfigManager.CHECKS_OFF_KEY, checksOff(tree));
            if (key.equals(CHECK)) tree.put(BaseConfigManager.CHECKS_OFF_KEY, value ? List.of() : List.of("Speed"));
            else tree.put(key, value);
            Files.writeString(configFile(), new Yaml().dumpAsMap(tree));
            edited();
        }

        private void edited() {
            try {
                Files.setLastModifiedTime(configFile(), FileTime.fromMillis(clock.get()));
            } catch (IOException unwritable) {
                throw new UncheckedIOException(unwritable);
            }
        }

        private Map<String, Object> tree() {
            try {
                return new Yaml().load(Files.readString(configFile()));
            } catch (IOException unreadable) {
                throw new UncheckedIOException(unreadable);
            }
        }

        private RevisionStore store() {
            return RevisionStore.at(folder);
        }

        private boolean loaded(String key) {
            Object value = managed == null ? null : managed.settings().get(key);
            return value == null ? Boolean.TRUE.equals(tree().get(key)) : value.equals(true);
        }

        private List<String> checksOff() {
            boolean website = managed != null && managed.settings().containsKey(BaseConfigManager.CHECKS_OFF_KEY);
            return checksOff(website ? managed.settings() : tree());
        }

        private static List<String> checksOff(Map<String, Object> config) {
            return config.get(BaseConfigManager.CHECKS_OFF_KEY) instanceof List<?> names
                    ? BaseConfigManager.checkKeys(names, CheckNames.LATEST, BaseConfigManager.CHECKS_OFF_KEY)
                    : List.of();
        }

        /** What is in force of the switch {@code key}, as the website has it. */
        boolean value(String key) {
            NetSettings settings = service.netSettings();
            return switch (key) {
                case DORMANT -> !settings.value(NetSettings.TOGGLE).on();
                case OBSERVE -> settings.value(NetSettings.OBSERVE).on();
                case PAUSE -> !settings.value(NetSettings.PUNISH).on();
                default -> settings.checksOff(null).isEmpty();
            };
        }

        /** The keys of the website's config this server tells it keeps. */
        List<String> kept() {
            if (managed == null) return List.of();
            Map<String, Boolean> switches = new HashMap<>();
            for (String key : List.of(DORMANT, OBSERVE, PAUSE)) switches.put(key, value(key));
            return managed.kept(switches, service.netSettings().checksOff(null));
        }

        @Override
        public String build() {
            return "test";
        }

        @Override
        public RosterCache.State state(NetworkPlatform platform) {
            return new RosterCache.State(true, false, List.of(), 0, 0, 0);
        }

        @Override
        public Map<String, String> details() {
            return Map.of();
        }

        @Override
        public NetCommands.Options options() {
            return options;
        }

        @Override
        public Baseline baseline() {
            return new Baseline(loaded(DORMANT), loaded(OBSERVE), loaded(PAUSE), checksOff());
        }

        @Override
        public Map<String, Long> since() {
            return NetSettings.since(managed);
        }

        @Override
        public boolean fromWebsite(String key) {
            return NetSettings.fromWebsite(managed, key);
        }

        @Override
        public Path stateFile() {
            return folder.resolve(NetSettings.FILE);
        }

        @Override
        public Path configFile() {
            return folder.resolve("config.yml");
        }

        @Override
        public boolean observesOnly() {
            return observeOnly;
        }

        @Override
        public CompletableFuture<Boolean> observeOnly(NetSettings.Value observe) {
            return NetCommands.observeOnly(observe, this::observesOnly, configFile(), this::reload);
        }
    }

    private Server server(String config) throws IOException {
        return server(config, true);
    }

    private Server server(String config, boolean commands) throws IOException {
        Files.writeString(
                folder.resolve("config.yml"), config + CheckNames.CONFIG_KEY + ": " + CheckNames.LATEST + "\n");
        Server server = new Server();
        if (!commands) server.options = new NetCommands.Options(true, Set.of("status"), NetCommands.Webhook.NONE);
        return server.start();
    }

    @Test
    void aNetworkCommandAfterTheWebsitesValueDecidesAfterOneReload() throws Exception {
        Server server = server("observe-only: false\n");
        assertTrue(server.website(Map.of(OBSERVE, true)));
        assertTrue(server.observeOnly);
        assertEquals(1, server.reloads);
        assertEquals(List.of(), server.kept());

        clock.addAndGet(1000);
        server.network("observe", "off");
        assertFalse(server.observeOnly);
        assertEquals(2, server.reloads);
        assertEquals(List.of(OBSERVE), server.kept());

        server.restart();
        assertFalse(server.observeOnly);
        assertEquals(2, server.reloads);
        assertEquals(List.of(OBSERVE), server.kept());

        clock.addAndGet(1000);
        assertTrue(server.website(Map.of(OBSERVE, true, PAUSE, true)));
        assertFalse(server.observeOnly, "another change of the website leaves staff's word");
        assertTrue(server.website(Map.of(PAUSE, true)));
        assertTrue(server.website(Map.of(OBSERVE, true, PAUSE, true)));
        assertTrue(server.observeOnly, "the website set it anew");
        assertEquals(List.of(), server.kept());
        assertEquals(5, server.reloads);
    }

    @Test
    void aNetworkCommandFromBeforeTheWebsitesValueDecidesNothing() throws Exception {
        Server server = server("observe-only: false\n");
        server.network("observe", "on");
        server.network("toggle", "off");
        server.network("check", "Speed", "off");
        assertTrue(server.observeOnly);
        assertEquals(1, server.reloads);

        assertTrue(server.website(Map.of(OBSERVE, false, DORMANT, false, CHECK, true)));
        assertFalse(server.observeOnly);
        assertFalse(server.value(OBSERVE));
        assertFalse(server.value(DORMANT));
        assertTrue(server.value(CHECK));
        assertEquals(2, server.reloads);
        assertEquals(List.of(), server.kept());
    }

    @Test
    void aNetworkCommandForWhatTheWebsiteSaysIsStaffsWordToo() throws Exception {
        Server server = server("observe-only: true\n");
        assertTrue(server.website(Map.of(OBSERVE, false)));
        clock.addAndGet(1000);
        server.network("observe", "off");
        assertFalse(server.observeOnly);
        assertEquals(1, server.reloads);
        clock.addAndGet(1000);
        server.edit(OBSERVE, true);
        assertTrue(server.reload().join());
        assertTrue(server.observeOnly);
        assertEquals(2, server.reloads, "the reload that read the file brought it");
        assertEquals(List.of(OBSERVE), server.kept());
    }

    @Test
    void aNetworkCommandThatComesLateDecidesNothingEither() throws Exception {
        Server server = server("observe-only: false\n");
        long before = clock.getAndAdd(1000);
        assertTrue(server.website(Map.of(OBSERVE, true)));
        NetSettings.Record late = NetSettings.Record.of(
                NetSettings.OBSERVE, NetSettings.OFF, "all", before, "Mod", new UUID(0, 2).toString());
        server.service.netSettings().merge(List.of(late));
        assertTrue(server.observeOnly);
        assertTrue(server.value(OBSERVE));
        assertEquals(1, server.reloads);

        // As a generation of the plugin acts that has yet to hear of the website's value.
        assertFalse(server.observeOnly(new NetSettings.Value(false, NetSettings.Source.RECORD, late))
                .join());
        assertTrue(server.observeOnly);
        assertEquals(List.of(), server.kept());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void whatStaffWriteIntoConfigYmlDecidesWithAndWithoutNetworkCommands(boolean commands) throws Exception {
        Server server = server("observe-only: false\ndormant: false\n", commands);
        assertTrue(server.website(Map.of(OBSERVE, true, DORMANT, true)));
        clock.addAndGet(1000);
        server.edit(OBSERVE, true);
        assertTrue(server.reload().join());
        assertTrue(server.observeOnly);
        clock.addAndGet(1000);
        server.edit(OBSERVE, false);
        assertTrue(server.reload().join());
        assertFalse(server.observeOnly);
        assertEquals(3, server.reloads);
        assertEquals(List.of(OBSERVE), server.kept());
        assertTrue(server.value(DORMANT));

        clock.addAndGet(1000);
        assertTrue(server.observe(true));
        assertTrue(server.observeOnly);
        clock.addAndGet(1000);
        assertTrue(server.observe(false));
        assertFalse(server.observeOnly);
        clock.addAndGet(1000);
        server.fails = true;
        assertFalse(server.observe(true));
        server.fails = false;
        assertTrue(server.reload().join());
        assertFalse(server.observeOnly);
    }

    @Test
    void aSwitchToWhatConfigYmlSaysAlreadyIsAWordToo() throws Exception {
        Server server = server("observe-only: false\n");
        assertTrue(server.website(Map.of(OBSERVE, true)));
        server.fails = true;
        assertFalse(server.observe(false));
        server.fails = false;
        assertTrue(server.reload().join());
        assertTrue(server.observeOnly, "a switch that failed is no word");
        assertTrue(server.observe(false));
        assertFalse(server.observeOnly);
        assertEquals(List.of(OBSERVE), server.kept());
        assertFalse(server.restart().observeOnly);
    }

    @Test
    void theAnswerOfANetworkCommandSaysWhoDecides() throws Exception {
        Server server = server("observe-only: false\n");
        assertEquals("enforcing (from config.yml)", observed(server));
        assertTrue(server.website(Map.of(OBSERVE, true)));
        assertEquals("observe-only (from the cloud portal)", observed(server));
        assertTrue(server.observe(false));
        assertEquals("enforcing (from config.yml)", observed(server));
        server.network("observe", "on");
        assertEquals("observe-only (set by Mod for all)", observed(server));
    }

    /** What {@code /cult net all observe} says of the mode. */
    private String observed(Server server) {
        List<String> heard = new ArrayList<>();
        doAnswer(said -> heard.add(PlainTextComponentSerializer.plainText().serialize(said.getArgument(0))))
                .when(staff)
                .sendMessage(any(Component.class));
        server.network("observe");
        return heard.stream()
                .flatMap(line -> Stream.of("observe-only (", "enforcing (")
                        .filter(line::contains)
                        .map(mode -> line.substring(line.indexOf(mode), line.indexOf(')') + 1)))
                .findFirst()
                .orElseThrow(() -> new AssertionError(heard));
    }

    @Test
    void aReloadThatDoesNotReachTheValueStartsNoOther() throws Exception {
        Server server = server("observe-only: false\n");
        server.stuck = true;
        server.network("observe", "on");
        assertFalse(server.observeOnly);
        assertEquals(1, server.reloads);
        assertTrue(server.reload().join());
        assertEquals(2, server.reloads);
        server.network("observe", "on");
        assertEquals(3, server.reloads);
        server.stuck = false;
        assertTrue(server.reload().join());
        assertTrue(server.observeOnly);
        server.network("observe", "off");
        assertFalse(server.observeOnly);
        assertEquals(5, server.reloads);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6})
    void theNewestWordDecidesWhoeverSaidIt(long seed) throws Exception {
        Random random = new Random(seed);
        boolean commands = seed % 2 == 0;
        Server server =
                server("observe-only: false\ndormant: false\npause-punishments: false\nchecks-off: []\n", commands);
        Map<String, Object> website = new HashMap<>();
        Map<String, Boolean> files = new HashMap<>(Map.of(DORMANT, false, OBSERVE, false, PAUSE, false, CHECK, true));
        Map<String, Boolean> newest = new HashMap<>(files);
        for (int step = 0; step < 1500; step++) {
            clock.addAndGet(1 + random.nextInt(5000));
            server.reloads = 0;
            server.fails = random.nextInt(8) == 0;
            String key = SWITCHES.get(random.nextInt(SWITCHES.size()));
            boolean value = random.nextBoolean();
            int allowed = 1;
            String did = key + " " + value + (server.fails ? ", a reload fails" : "") + ": ";
            switch (random.nextInt(8)) {
                case 0, 1 -> {
                    did += "the website";
                    Map<String, Object> next = new HashMap<>(website);
                    next.put(key, value);
                    if (server.website(next)) {
                        if (!Boolean.valueOf(value).equals(website.get(key))) newest.put(key, value);
                        website = next;
                    }
                }
                case 2 -> {
                    did += "the website takes it back";
                    Map<String, Object> next = new HashMap<>(website);
                    next.remove(key);
                    if (server.website(next)) {
                        if (website.containsKey(key)) newest.put(key, files.get(key));
                        website = next;
                    }
                }
                case 3, 4 -> {
                    did += "a network command";
                    server.fails = false;
                    if (!commands) continue;
                    server.network(key, value);
                    files.put(key, value);
                    newest.put(key, value);
                }
                case 5 -> {
                    did += "a hand edit";
                    server.fails = false;
                    server.edit(key, value);
                    assertTrue(server.reload().join());
                    if (files.put(key, value) != value) newest.put(key, value);
                }
                case 6 -> {
                    did += "/cult observe";
                    if (server.observe(value)) {
                        files.put(OBSERVE, value);
                        newest.put(OBSERVE, value);
                    }
                }
                default -> {
                    did += "a restart";
                    server.fails = false;
                    server.restart();
                    allowed = 0;
                }
            }
            String now = "seed " + seed + " step " + step + ", " + did;
            assertTrue(server.reloads <= allowed, now + ": " + server.reloads + " reloads");
            assertEquals(newest.get(OBSERVE), server.observeOnly, now + ": the loaded mode");
            for (String each : SWITCHES) {
                assertEquals(newest.get(each), server.value(each), now + ": " + each);
                boolean kept = website.containsKey(each) && !website.get(each).equals(newest.get(each));
                assertEquals(kept, server.kept().contains(each), now + ": what is kept of " + each);
            }
        }
    }
}
