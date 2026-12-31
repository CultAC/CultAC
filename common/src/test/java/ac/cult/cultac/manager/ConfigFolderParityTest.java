package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.cloud.config.UnmanagedServer;
import ac.cult.cultac.command.commands.CheckListing;
import ac.cult.cultac.manager.RandomPunishments.Kind;
import ac.cult.cultac.manager.config.ConfigFolders;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

/**
 * Gives the same config folders to this build and to an earlier one and compares what they do with them: the checks each
 * punishment group holds and each name switches off, what every check makes of every option it reads, and the commands
 * and alerts the same flags run. One folder is made for each check name version, with a group for every name and every
 * option set.
 *
 * <p>The system property {@code cultac.earlierBuild} names the earlier build: the root of another checkout in which
 * {@code ./gradlew :common:testClasses} ran. Without it the test is skipped.
 *
 * <pre>./gradlew :common:test --tests '*ConfigFolderParityTest' -Dcultac.earlierBuild=/path/to/checkout</pre>
 *
 * <p>{@code -Dcultac.configFolders=<folder>} compares each folder in it as well, such as copies of servers' {@code
 * CultAC} folders. Keep them outside this repository.
 */
class ConfigFolderParityTest {
    private static final int SEQUENCES = 500;
    /** Sixty steps each, nine in ten of them a flag. */
    private static final int THOUSAND_FLAGS = 20;

    private static final int RANDOM_FILES = Integer.getInteger("cultac.randomFiles", 240);
    /** An answer {@link ConfigFolders.Recorded} kept: its getter, key and default. */
    private static final Pattern READ = Pattern.compile("(\\w+) (\\S+) \\((.*)\\)", Pattern.DOTALL);

    private static EarlierBuild earlier;
    /** The files the earlier build ships. */
    private static Path shipped;
    /** The newest check name version the earlier build reads. */
    private static int earlierLatest;

    @TempDir
    Path made;

    /** What a build does with a folder. */
    private record Seen(
            Map<String, String> held,
            Map<String, String> switchedOff,
            Map<String, Map<String, String>> checks,
            Map<String, String> options,
            List<String> commands) {}

    @BeforeAll
    static void loadTheEarlierBuild() throws Exception {
        String checkout = System.getProperty("cultac.earlierBuild");
        assumeTrue(checkout != null, "no -Dcultac.earlierBuild to compare with");
        earlier = new EarlierBuild(Path.of(checkout));
        shipped = Path.of(checkout).resolve("common/src/main/resources");
        Class<?> names = earlier.loadClass(CheckNames.class.getName());
        earlierLatest = names.getField("LATEST").getInt(null);
    }

    /**
     * A version the earlier build does not know is compared with the newest it does, leaving out the checks named
     * otherwise since.
     */
    @Test
    void aFileOfEveryCheckNameVersionMeansWhatItMeant() throws Exception {
        for (int version = CheckNames.FIRST; version <= CheckNames.LATEST; version++) {
            int before = Math.min(version, earlierLatest);
            Set<String> renamed = new TreeSet<>();
            for (CheckCatalog.Entry check : CheckCatalog.ENTRIES) {
                if (!check.name(before).equals(check.name(version))) renamed.add(check.stableKey());
            }
            Map<String, Object> options = changed(look(null, folder(before, Map.of()), renamed).options);
            Map<String, Object> moved = moved(options, before, version);

            Seen then = look(earlier, folder(before, options), renamed);
            Seen now = look(null, folder(version, moved), renamed);

            assertEquals(CheckCatalog.ENTRIES.size() - renamed.size(), now.checks.size());
            Map<String, String> taken = new TreeMap<>();
            now.options.forEach((read, value) -> taken.put(key(read), value));
            Map<String, String> set = new TreeMap<>();
            moved.forEach((key, value) -> set.put(key, String.valueOf(value)));
            if (!renamed.isEmpty()) set.keySet().retainAll(taken.keySet());
            assertEquals(lines(set), lines(taken), "version " + version + ": the options the checks take");
            compare("version " + version, then, now);
            System.out.println("Check name version " + version + ": " + now.checks.size() + " checks, "
                    + now.options.size() + " options, " + now.held.size() + " groups and " + now.commands.size()
                    + " commands and alerts alike"
                    + (version == before ? "" : ", compared with version " + before + " without " + renamed));
        }
    }

    /** The whole of {@code /cult info checks} and every alert's link, for a file of each version both builds read. */
    @Test
    void aFileListsItsChecksAsItDid() throws Exception {
        for (int version = CheckNames.FIRST; version <= earlierLatest; version++) {
            Path folder = folder(version, Map.of());
            List<String> then = listing(earlier.loadClass(ConfigFolderProbe.class.getName()), earlier, folder);
            List<String> now = listing(ConfigFolderProbe.class, getClass().getClassLoader(), folder);
            assertEquals(String.join("\n", then), String.join("\n", now), "version " + version);
            System.out.println("Check name version " + version + ": " + now.size() + " lines about checks alike");
        }
    }

    /**
     * A build from before {@code !=Name} and {@code minimum-checks} takes no file stamped with the version that has them,
     * at a start or at a reload, and in an older file neither build knows of them.
     */
    @Test
    void anEarlierBuildReadsAFileWithNewerEntriesAlikeOrNotAtAll() throws Exception {
        Class<?> type = earlier.loadClass(ConfigFolderProbe.class.getName());
        assumeTrue(earlierLatest < PunishmentRules.EXACT_SINCE, "the earlier build knows them");
        for (int version = earlierLatest; version <= CheckNames.LATEST; version++) {
            Path folder = folder(earlierLatest, Map.of());
            Files.writeString(
                    folder.resolve("punishments.yml"),
                    "Punishments:\n  Reach:\n    checks: [Reach, '!=PlayerReach', '=Timer']\n    minimum-checks: 2\n"
                            + "    commands: ['1:0 ban %player%']\n" + CheckNames.PUNISHMENTS_KEY + ": " + version
                            + "\ncult-config-version: 7\n");
            if (version <= earlierLatest) {
                List<String> excluded = List.of(CheckCatalog.find("PlayerReach").stableKey());
                String then;
                Thread thread = Thread.currentThread();
                ClassLoader previous = thread.getContextClassLoader();
                thread.setContextClassLoader(earlier);
                try (AutoCloseable probe = probe(type, folder)) {
                    then = call(probe, "held") + "\n" + call(probe, "commands", excluded, 5);
                } finally {
                    thread.setContextClassLoader(previous);
                }
                assertTrue(then.contains("ran ban Parity"), then);
                try (ConfigFolderProbe probe = new ConfigFolderProbe(folder.toString())) {
                    assertEquals(then, probe.held() + "\n" + probe.commands(excluded, 5));
                }
                continue;
            }
            Throwable refused = assertThrows(InvocationTargetException.class, () -> probe(type, folder))
                    .getCause();
            assertTrue(refused.getMessage().contains("reads check names of versions 1 to 4"), refused.toString());
        }
    }

    private static List<String> listing(Class<?> type, ClassLoader build, Path folder) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(build);
        try (AutoCloseable probe = probe(type, folder)) {
            return call(probe, "listing");
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test
    void theGivenFoldersMeanWhatTheyMeant() throws Exception {
        String folders = System.getProperty("cultac.configFolders");
        assumeTrue(folders != null, "no -Dcultac.configFolders to compare");
        try (var each = Files.list(Path.of(folders))) {
            for (Path folder : each.filter(Files::isDirectory).sorted().toList())
                compare(folder.toString(), look(earlier, folder, Set.of()), look(null, folder, Set.of()));
        }
    }

    /**
     * The files the earlier build ships in every language, on a server the cloud service asked for its files and gave a
     * config without a value.
     */
    @Test
    void theShippedFilesOfAServerNobodySetAnythingForMeanWhatTheyMeant() throws Exception {
        String before = System.getProperty("user.language");
        int commands = 0;
        try {
            List<String> languages = languages();
            assertEquals(14, languages.size());
            for (String language : languages) {
                System.setProperty("user.language", language);
                Path folder = shippedFolder(language);
                Seen then = look(earlier, folder, Set.of(), THOUSAND_FLAGS);
                Seen now = look(() -> visited(folder), Set.of(), THOUSAND_FLAGS);
                compare("the shipped files in " + language, then, now);
                commands += now.commands.size();
            }
        } finally {
            System.setProperty("user.language", before);
        }
        System.out.println("The shipped files of 14 languages: " + commands + " commands and alerts alike");
    }

    /** {@link #theShippedFilesOfAServerNobodySetAnythingForMeanWhatTheyMeant} for punishments people wrote. */
    @Test
    void randomPunishmentsOfAServerNobodySetAnythingForRunWhatTheyRan() throws Exception {
        int commands = 0;
        int silent = 0;
        for (int seed = 0; seed < RANDOM_FILES; seed++) {
            int version = CheckNames.FIRST + seed % CheckNames.LATEST;
            int known = Math.min(version, earlierLatest);
            Map<String, Object> file = new RandomPunishments(
                            new SplittableRandom(seed),
                            version > earlierLatest ? Kind.WITHOUT_EXACT_ENTRIES : Kind.ANYTHING)
                    .file(version);
            Path folder = shippedFolder("en");
            Files.writeString(folder.resolve("punishments.yml"), new Yaml().dump(file));
            Path theirs = shippedFolder("en");
            if (file.containsKey(CheckNames.PUNISHMENTS_KEY)) file.put(CheckNames.PUNISHMENTS_KEY, known);
            Files.writeString(theirs.resolve("punishments.yml"), new Yaml().dump(file));
            Set<String> held = new TreeSet<>();
            List<String> now;
            try (ConfigFolderProbe probe = new ConfigFolderProbe(() -> visited(folder))) {
                for (String checks : probe.held().values()) held.addAll(List.of(checks.split(" ")));
                for (CheckCatalog.Entry check : CheckCatalog.ENTRIES)
                    if (!check.name(known).equals(check.name(version))) held.remove(check.stableKey());
                held.remove("");
                if (held.isEmpty()) {
                    silent++;
                    continue;
                }
                now = probe.commands(List.copyOf(held), THOUSAND_FLAGS);
            }
            List<String> then;
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            thread.setContextClassLoader(earlier);
            try (AutoCloseable probe = probe(earlier.loadClass(ConfigFolderProbe.class.getName()), theirs)) {
                then = call(probe, "commands", List.copyOf(held), THOUSAND_FLAGS);
            } finally {
                thread.setContextClassLoader(previous);
            }
            assertEquals(
                    String.join("\n", then), String.join("\n", now), "file " + seed + "\n" + new Yaml().dump(file));
            commands += now.size();
        }
        assertTrue(silent < RANDOM_FILES / 10, silent + " files hold no check");
        System.out.println(RANDOM_FILES - silent + " random files: " + commands + " commands and alerts alike");
    }

    private static List<String> languages() throws IOException {
        try (var files = Files.list(shipped.resolve("config"))) {
            return files.map(file -> file.getFileName().toString().replace(".yml", ""))
                    .sorted()
                    .toList();
        }
    }

    /** The files the earlier build writes at a first start of a server that speaks {@code language}, on its cloud service. */
    private Path shippedFolder(String language) throws IOException {
        Path folder = Files.createTempDirectory(made, "shipped-" + language + "-");
        try (var files = Files.walk(shipped)) {
            for (Path file :
                    files.filter(each -> each.endsWith(language + ".yml")).toList()) {
                Path target = folder.resolve(shipped.relativize(file.getParent()) + ".yml");
                Files.createDirectories(target.getParent());
                Files.copy(file, target);
            }
        }
        Path config = folder.resolve("config.yml");
        String text = Files.readString(config).replace("\r\n", "\n");
        String on =
                text.replace("  url: \"\"\n  api-key: \"\"", "  url: \"https://cloud.example\"\n  api-key: \"key\"");
        assertNotEquals(text, on);
        Files.writeString(config, on);
        return folder;
    }

    /** What a server with the files in {@code folder} runs once the cloud service spoke with it. */
    private static ConfigFolders.Recorded visited(Path folder) throws IOException {
        return UnmanagedServer.visited(folder, () -> ConfigFolders.open(folder));
    }

    private static void compare(String what, Seen then, Seen now) {
        now.held.keySet().retainAll(then.held.keySet());
        then.held.keySet().retainAll(now.held.keySet());
        assertFalse(now.held.isEmpty());
        assertEquals(lines(then.held), lines(now.held), what + ": the checks each group holds");
        assertEquals(lines(then.switchedOff), lines(now.switchedOff), what + ": the checks a name switches off");
        assertEquals(then.checks.keySet(), now.checks.keySet(), what);
        for (String check : now.checks.keySet()) {
            Map<String, String> values = now.checks.get(check);
            // A build may keep a value in another field than the other does.
            values.keySet().retainAll(then.checks.get(check).keySet());
            then.checks.get(check).keySet().retainAll(values.keySet());
            assertEquals(lines(then.checks.get(check)), lines(values), what + ": " + check);
        }
        assertFalse(now.commands.isEmpty());
        assertEquals(String.join("\n", then.commands), String.join("\n", now.commands), what + ": what the flags run");
    }

    private static String lines(Map<String, String> values) {
        List<String> lines = new ArrayList<>();
        values.forEach((key, value) -> lines.add(key + ": " + value));
        return String.join("\n", lines);
    }

    /** What {@code build}, or this one for null, does with {@code folder}, without the checks {@code left} out. */
    private static Seen look(EarlierBuild build, Path folder, Set<String> left) throws Exception {
        return look(build, folder, left, SEQUENCES);
    }

    private static Seen look(EarlierBuild build, Path folder, Set<String> left, int sequences) throws Exception {
        Class<?> type = build == null ? ConfigFolderProbe.class : build.loadClass(ConfigFolderProbe.class.getName());
        return look(build, () -> probe(type, folder), left, sequences);
    }

    /** What this build does with the config {@code load} gives. */
    private static Seen look(Callable<ConfigFolders.Recorded> load, Set<String> left, int sequences) throws Exception {
        return look(null, () -> new ConfigFolderProbe(load), left, sequences);
    }

    private static Seen look(EarlierBuild build, Callable<AutoCloseable> open, Set<String> left, int sequences)
            throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        if (build != null) thread.setContextClassLoader(build);
        try {
            Map<String, Map<String, String>> again;
            try (AutoCloseable probe = open.call()) {
                again = call(probe, "checks");
            }
            try (AutoCloseable probe = open.call()) {
                Map<String, Map<String, String>> checks = call(probe, "checks");
                checks.keySet().removeAll(left);
                // A value that differs between two loads of one folder does not come from the folder.
                checks.forEach((check, values) ->
                        values.entrySet().retainAll(again.get(check).entrySet()));
                return seen(probe, checks, left, sequences);
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static Seen seen(Object probe, Map<String, Map<String, String>> checks, Set<String> left, int sequences)
            throws ReflectiveOperationException {
        Map<String, String> held = call(probe, "held");
        Map<String, String> switchedOff = call(probe, "switchedOff", names());
        for (Map<String, String> keys : List.of(held, switchedOff)) {
            keys.replaceAll((name, checked) -> {
                Set<String> rest = new TreeSet<>(List.of(checked.split(" ")));
                rest.removeAll(left);
                return String.join(" ", rest);
            });
        }
        Set<String> prefixes = new TreeSet<>();
        for (Map<String, String> values : checks.values()) prefixes.add(values.get("Check.configName") + ".");
        Map<String, String> options = call(probe, "reads");
        options.keySet().removeIf(read -> prefixes.stream().noneMatch(key(read)::startsWith));
        List<String> keys = List.copyOf(checks.keySet());
        return new Seen(held, switchedOff, checks, options, call(probe, "commands", keys, sequences));
    }

    /** Every name a check has in a version the earlier build knows. */
    private static List<String> names() {
        Set<String> names = new TreeSet<>();
        for (CheckCatalog.Entry check : CheckCatalog.ENTRIES) {
            names.add(check.stableKey());
            if (check.altName() != null) names.add(check.altName());
            for (int version = CheckNames.FIRST; version <= earlierLatest; version++) {
                names.add(check.name(version));
                names.add(check.configName(version));
            }
        }
        return List.copyOf(names);
    }

    private static AutoCloseable probe(Class<?> type, Path folder) throws ReflectiveOperationException {
        return (AutoCloseable) type.getConstructor(String.class).newInstance(folder.toString());
    }

    @SuppressWarnings("unchecked")
    private static <T> T call(Object probe, String method, Object... arguments) throws ReflectiveOperationException {
        for (var each : probe.getClass().getMethods()) {
            if (each.getName().equals(method)) return (T) each.invoke(probe, arguments);
        }
        throw new NoSuchMethodException(method);
    }

    // ---------------------------------------------------------------- the folders

    private static String key(String read) {
        Matcher parts = READ.matcher(read);
        if (!parts.matches()) throw new IllegalArgumentException(read);
        return parts.group(2);
    }

    /** Every option {@code read} from its default, by key, with another value than that. */
    private static Map<String, Object> changed(Map<String, String> read) {
        Map<String, Object> options = new TreeMap<>();
        for (String each : read.keySet()) {
            Matcher parts = READ.matcher(each);
            if (!parts.matches()) throw new IllegalArgumentException(each);
            String key = parts.group(2);
            String otherwise = parts.group(3);
            // Another value for each key, so no check passes for one with the settings of another.
            int more = 1 + options.size() % 97;
            options.put(
                    key,
                    switch (parts.group(1)) {
                        case "boolean" -> !Boolean.parseBoolean(otherwise);
                        case "double" -> Double.parseDouble(otherwise) + more + 0.5;
                        case "int" -> Integer.parseInt(otherwise) + more;
                        case "long" -> Long.parseLong(otherwise) + more;
                        case "string" -> "set " + more;
                        case "strings" -> List.of("set " + more);
                        default -> throw new IllegalArgumentException(each);
                    });
        }
        return options;
    }

    /** {@code options}, keyed as name version {@code from} names the checks, as {@code to} names them. */
    private static Map<String, Object> moved(Map<String, Object> options, int from, int to) {
        Map<String, Object> moved = new TreeMap<>();
        options.forEach((key, value) -> {
            String name = key.substring(0, key.indexOf('.'));
            for (CheckCatalog.Entry check : CheckCatalog.ENTRIES) {
                if (check.configName(from).equals(name))
                    moved.put(check.configName(to) + key.substring(name.length()), value);
            }
        });
        return moved;
    }

    /** The bundled files, written in {@code version} with {@code options} and a group for every check name. */
    private Path folder(int version, Map<String, Object> options) throws IOException {
        Path folder = Files.createTempDirectory(made, "version-" + version + "-");
        Map<String, Object> config = bundled("config");
        config.put(CheckNames.CONFIG_KEY, version);
        config.put("experimental-checks", true);
        options.forEach((key, value) -> {
            int dot = key.indexOf('.');
            Map<String, Object> section = new LinkedHashMap<>();
            if (config.get(key.substring(0, dot)) instanceof Map<?, ?> written)
                written.forEach((option, set) -> section.put((String) option, set));
            section.put(key.substring(dot + 1), value);
            config.put(key.substring(0, dot), section);
        });
        Files.writeString(folder.resolve("config.yml"), new Yaml().dump(config));

        Map<String, Object> punishments = bundled("punishments");
        punishments.put(CheckNames.PUNISHMENTS_KEY, version);
        @SuppressWarnings("unchecked")
        Map<String, Object> groups = (Map<String, Object>) punishments.get("Punishments");
        for (Object group : groups.values()) {
            @SuppressWarnings("unchecked")
            List<String> commands = (List<String>) ((Map<String, Object>) group).get("commands");
            commands.add("2:2 [alert]");
            commands.add("3:0 kick %player% %check_name% %vl%");
            commands.add("3:4 say %group_flags% %description%");
            commands.add("6:0 ban %player% %stable_key%");
        }
        for (CheckCatalog.Entry check : CheckCatalog.ENTRIES) {
            String name = check.name(version);
            groups.put("only " + name, holding(name));
            groups.put("all but " + name, holding(name.substring(0, 2), "!" + name));
            if (check.altName() != null && !check.altName().equals(CheckData.NO_ALTERNATIVE_NAME))
                groups.put("by " + check.altName(), holding(check.altName()));
        }
        Files.writeString(folder.resolve("punishments.yml"), new Yaml().dump(punishments));
        return folder;
    }

    private static Map<String, Object> holding(String... checks) {
        // The writer makes an alias of a list it meets twice, and the loader takes only a few aliases.
        return new LinkedHashMap<>(Map.of("checks", List.of(checks), "commands", new ArrayList<>()));
    }

    private static Map<String, Object> bundled(String file) throws IOException {
        try (InputStream source = ConfigFolderParityTest.class.getResourceAsStream("/" + file + "/en.yml")) {
            return new Yaml().load(source);
        }
    }

    // ---------------------------------------------------------------- the earlier build

    /** The classes and resources another checkout built, with the libraries and the probe of this one. */
    private static final class EarlierBuild extends URLClassLoader {
        private EarlierBuild(Path checkout) throws IOException {
            super(outputs(checkout), ConfigFolderParityTest.class.getClassLoader());
        }

        private static URL[] outputs(Path checkout) throws IOException {
            List<URL> outputs = new ArrayList<>();
            List<Path> modules = new ArrayList<>(List.of(checkout.resolve("common")));
            try (var others = Files.list(checkout)) {
                others.filter(Files::isDirectory).sorted().forEach(modules::add);
            }
            for (Path module : modules) {
                for (String output : List.of("classes/java/test", "classes/java/main", "resources/main")) {
                    Path built = module.resolve("build").resolve(output);
                    if (Files.isDirectory(built)) outputs.add(built.toUri().toURL());
                }
            }
            return outputs.toArray(URL[]::new);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("ac.cult.")) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                return loaded != null ? loaded : findClass(name);
            }
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            boolean ofThisBuild = name.startsWith(ConfigFolderProbe.class.getName())
                    || name.startsWith(ConfigFolders.class.getName())
                    || name.startsWith(CheckListing.class.getName());
            if (!ofThisBuild) return super.findClass(name);
            String file = "/" + name.replace('.', '/') + ".class";
            try (InputStream source = ConfigFolderParityTest.class.getResourceAsStream(file)) {
                byte[] type = source.readAllBytes();
                return defineClass(name, type, 0, type.length);
            } catch (IOException unreadable) {
                throw new ClassNotFoundException(name, unreadable);
            }
        }

        @Override
        public URL getResource(String name) {
            URL own = findResource(name);
            return own != null ? own : super.getResource(name);
        }
    }
}
