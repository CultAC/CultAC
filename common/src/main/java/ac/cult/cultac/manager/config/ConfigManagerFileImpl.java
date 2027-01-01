package ac.cult.cultac.manager.config;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.manager.ManagedPunishments;
import ac.cult.cultac.manager.config.managed.ManagedConfig;
import ac.cult.cultac.manager.config.managed.RevisionStore;
import ac.cult.cultac.manager.config.managed.ServerFiles;
import ac.cult.cultac.manager.config.update.ConfigPatcher;
import ac.cult.cultac.manager.config.update.ConfigPatcher.PendingChange;
import ac.cult.cultac.manager.config.update.ConfigUpdater;
import ac.cult.cultac.manager.config.update.CultConfigSpecs;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.grim.grimac.api.common.BasicReloadable;
import ac.grim.grimac.api.config.ConfigManager;
import alexh.weak.Dynamic;
import github.scarsz.configuralize.DynamicConfig;
import github.scarsz.configuralize.Language;
import github.scarsz.configuralize.Source;
import github.scarsz.configuralize.Provider;
import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Logger;
import org.jetbrains.annotations.Nullable;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;

public class ConfigManagerFileImpl implements ConfigManager, BasicReloadable {

    private final DynamicConfig config;
    private boolean initialized = false;
    private final File snapshotDirectory;
    private final Path canonicalDirectory;
    /** Each file of the server's folder as the snapshot took it; staff can save a newer one at any time. */
    private final Map<String, byte[]> taken = new HashMap<>();
    private @Nullable Source legacyCultSource;
    private volatile ServerFiles serverFiles = new ServerFiles(List.of(), List.of());
    private volatile @Nullable ManagedConfig managed;
    private volatile boolean raised;

    // reload() replaces this; a lookup stores into the cache it read first, so one racing a reload is discarded.
    private volatile Lookups lookups = new Lookups();

    private static final class Lookups {
        final Map<String, StringLookup> strings = new ConcurrentHashMap<>();
        final Map<String, IntLookup> ints = new ConcurrentHashMap<>();
        final Map<String, LongLookup> longs = new ConcurrentHashMap<>();
        final Map<String, DoubleLookup> doubles = new ConcurrentHashMap<>();
        final Map<String, BooleanLookup> booleans = new ConcurrentHashMap<>();
        final Map<String, Optional<Object>> written = new ConcurrentHashMap<>();
    }

    private record StringLookup(String otherwise, String value) {}

    private record IntLookup(int otherwise, int value) {}

    private record LongLookup(long otherwise, long value) {}

    private record DoubleLookup(long otherwiseBits, double value) {}

    private record BooleanLookup(boolean otherwise, boolean value) {}

    public ConfigManagerFileImpl() {
        this(
                RuntimeEnvironment.host() == null
                        ? null
                        : RuntimeEnvironment.host()
                                .directory()
                                .resolve("runtime/generations")
                                .resolve(RuntimeEnvironment.host().generationId())
                                .resolve("config")
                                .toFile());
    }

    public ConfigManagerFileImpl(File snapshotDirectory) {
        this(snapshotDirectory, snapshotDirectory == null ? null : RuntimeEnvironment.host().directory());
    }

    ConfigManagerFileImpl(File snapshotDirectory, Path canonicalDirectory) {
        this.snapshotDirectory = snapshotDirectory;
        this.canonicalDirectory = canonicalDirectory;
        config = new DynamicConfig();
    }

    File getDataFolder() {
        return snapshotDirectory == null ? CultAPI.INSTANCE.getGrimPlugin().getDataFolder() : snapshotDirectory;
    }

    private File getConfigFile(String path) {
        return new File(getDataFolder(), path);
    }

    /** Backend ids whose per-backend yml gets loaded + auto-updated alongside the user-facing files. */
    static final List<String> BACKEND_IDS = List.of("sqlite", "mysql", "postgres", "mongo", "redis");

    private void runConfigUpdates(boolean configFresh) {
        Logger logger = Logger.getLogger("cult-config");
        ConfigUpdater updater = new ConfigUpdater(CultAPI.class, logger);
        // Use the multi-file API so cross-file migrations (e.g. config.yml
        // v9 → v10 lifting history.database.* into database.yml + the
        // matching databases/<id>.yml) can target sibling files via
        // ctx.otherFile(...). Open-ended punishments use only the Cult chain below.
        Map<File, ConfigUpdater.Spec> batch = new LinkedHashMap<>();
        batch.put(getConfigFile("config.yml"), CultConfigSpecs.mainConfig());
        batch.put(getConfigFile("discord.yml"), CultConfigSpecs.discord());
        batch.put(getConfigFile("messages.yml"), CultConfigSpecs.messages());
        batch.put(getConfigFile("database.yml"), CultConfigSpecs.database());
        for (String id : BACKEND_IDS) {
            batch.put(getConfigFile("databases/" + id + ".yml"), CultConfigSpecs.backend(id));
        }
        // Pass the same language Configuralize resolved (after its own
        // all-or-nothing availability check above) so a zh operator gets
        // ZH-comment bundled defaults stamped on disk to match.
        String langCode = config.getLanguage().getCode().toLowerCase();
        try {
            updater.foldLegacyCultFile(getConfigFile("config.yml"), configFresh, langCode);
        } catch (Exception e) {
            LogUtil.warn("Cannot move " + ConfigUpdater.LEGACY_CULT_FILE + " into config.yml, so it is read after"
                    + " config.yml: " + e);
        }
        try {
            Map<File, ConfigUpdater.Result> results = updater.updateAll(batch, langCode);
            // The Cult steps patch the current layout, which a file that failed its upgrade does not have.
            Map<File, ConfigUpdater.Spec> cultBatch = new LinkedHashMap<>();
            batch.forEach((file, spec) -> {
                if (results.get(file).failure == null) {
                    cultBatch.put(file, CultConfigSpecs.cultConfig(spec.resourceDirectory));
                }
            });
            cultBatch.put(getConfigFile("punishments.yml"), CultConfigSpecs.cultConfig("/punishments/"));
            updater.updateAll(cultBatch, langCode);
        } catch (Exception e) {
            LogUtil.warn("ConfigUpdater batch failed — loading on-disk files as-is: " + e);
        }
        if (snapshotDirectory != null) publishUpgradeBackups();
    }

    /** Only a missing file takes the shipped defaults. A link whose target is unavailable still belongs to staff. */
    private static boolean present(Path file) {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.isRegularFile(file)) throw new IllegalStateException("Cannot read configuration " + file.getFileName());
        return true;
    }

    @Override
    public void reload() {
        getDataFolder().mkdirs();
        if (!initialized) {
            if (snapshotDirectory != null) {
                var names = configurationNames();
                names.add(ConfigUpdater.CULT_MERGE_BACKUP);
                if (readsCanonicalCultFile()) names.add(ConfigUpdater.LEGACY_CULT_FILE);
                for (var name : names) {
                    var source = canonicalDirectory.resolve(name);
                    var target = snapshotDirectory.toPath().resolve(name);
                    try {
                        if (present(source)) {
                            Files.createDirectories(target.getParent());
                            // A copy has the mode of the file, which can hold keys and passwords.
                            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                            taken.put(name, Files.readAllBytes(target));
                        }
                    } catch (IOException failure) {
                        throw new IllegalStateException("Cannot snapshot configuration " + name, failure);
                    }
                }
            }
            initialized = true;
            config.addSource(CultAPI.class, "config", getConfigFile("config.yml"));
            config.addSource(CultAPI.class, "messages", getConfigFile("messages.yml"));
            config.addSource(CultAPI.class, "discord", getConfigFile("discord.yml"));
            config.addSource(CultAPI.class, "punishments", getConfigFile("punishments.yml"));
            // database.yml + per-backend files load through here too; their
            // keys are namespaced under `database:` / `<id>:` wrappers so
            // they don't collide with config.yml / discord.yml / each other
            // when Configuralize merges everything into one keyspace.
            config.addSource(CultAPI.class, "database", getConfigFile("database.yml"));
            for (String id : BACKEND_IDS) {
                config.addSource(CultAPI.class, "databases/" + id, getConfigFile("databases/" + id + ".yml"));
            }
        }

        String languageCode = System.getProperty("user.language").toUpperCase();

        try {
            config.setLanguage(Language.valueOf(languageCode));
        } catch (IllegalArgumentException ignored) { // not a valid language code
        }

        // Logic for system language
        if (!config.isLanguageAvailable(config.getLanguage())) {
            LogUtil.info("Unknown user language " + languageCode + ".");
            LogUtil.info("If you fluently speak " + languageCode
                    + " as well as English, see the GitHub repo to translate it!");
            config.setLanguage(Language.EN);
        }

        if (legacyCultSource != null) {
            config.removeSource(legacyCultSource);
            legacyCultSource = null;
        }
        boolean configFresh = !present(getConfigFile("config.yml").toPath());
        try {
            // Save bundled defaults BEFORE the updater runs so any cross-file
            // migration (e.g. config.yml v9 → v10 lifting history.database.*
            // into database.yml + databases/<id>.yml) can target files that
            // exist on disk. saveAllDefaults(false) is non-overwriting — the
            // operator's existing files keep their current content.
            config.saveAllDefaults(false);
        } catch (IOException e) {
            throw new RuntimeException("Failed to save default config files", e);
        }

        // Cross-version migrations run AFTER Configuralize creates any
        // missing files. Idempotent on already-current configs. Versioned
        // backups (<name>.v<oldVersion>.bak) preserve operator-rollback
        // evidence across stacked migration steps.
        boolean older = !configFresh && version() < CultConfigSpecs.APART;
        runConfigUpdates(configFresh);
        File legacyCult = getConfigFile(ConfigUpdater.LEGACY_CULT_FILE);
        if (legacyCult.isFile()) {
            // Registered last, it answers only the keys config.yml lacks; its defaults are config.yml's.
            legacyCultSource = new Source(config, CultAPI.class, "config", legacyCult);
            config.addSource(legacyCultSource);
        }

        try {
            config.loadAll();
        } catch (Exception e) {
            throw new RuntimeException("Failed to load config", e);
        } finally {
            lookups = new Lookups();
        }
        managed = null;
        serverFiles = new ServerFiles(trees(Provider::getValues), trees(Provider::getDefaults));
        if (CloudModule.manages(this)) manageAsBefore();
        else if (CloudModule.remoteConfig(this)) revisions().withdraw();
        else revisions().forget();
        // An unreadable saved revision may have made this server observe-only. Keep the pause across recovery.
        boolean unknown = managed != null && managed.revision() == null;
        if (older && (unknown || getBooleanElse(BaseConfigManager.OBSERVE_ONLY_KEY, false))
                && !getBooleanElse(BaseConfigManager.PAUSE_PUNISHMENTS_KEY, false)) {
            if (unknown)
                LogUtil.warn(
                        "Punishments are off on this server: its saved website settings could not be read, and they may"
                                + " have made it observe-only. Turn Punishments on again on the website, or set"
                                + " pause-punishments to false in config.yml");
            if (version() >= CultConfigSpecs.APART && pausePunishments()) {
                reload();
            } else {
                // The file cannot say it: observe-only still means there that nobody is punished.
                put(BaseConfigManager.PAUSE_PUNISHMENTS_KEY, true);
                lookups = new Lookups();
            }
        }
        raised = older;
    }

    /** Reads config.yml before any migration can replace a broken switch with a default. */
    private int version() {
        Object loaded;
        try {
            String text = Files.readString(getConfigFile("config.yml").toPath());
            loaded = new Yaml().load(text);
            // Only comments: every setting has its default. An empty file is one cut off while it was written.
            if (loaded == null && !text.isBlank()) return 0;
        } catch (IOException unreadable) {
            throw new IllegalStateException("Cannot read config.yml", unreadable);
        } catch (RuntimeException malformed) {
            // The parser's message quotes the file, which holds keys.
            String line = malformed instanceof MarkedYAMLException marked && marked.getProblemMark() != null
                    ? " at line " + (marked.getProblemMark().getLine() + 1)
                    : "";
            throw new IllegalStateException("Cannot parse config.yml" + line);
        }
        if (!(loaded instanceof Map<?, ?> values))
            throw new IllegalStateException("config.yml must contain a mapping of settings");
        int version = values.get("config-version") instanceof Integer number ? number : 0;
        ServerFiles.localSwitch(values, BaseConfigManager.PAUSE_PUNISHMENTS_KEY);
        if (version < CultConfigSpecs.APART) ServerFiles.localSwitch(values, BaseConfigManager.OBSERVE_ONLY_KEY);
        return version;
    }

    /** Turns the punishments off in config.yml; false when it cannot be written. */
    private boolean pausePunishments() {
        try {
            ConfigPatcher patcher = new ConfigPatcher(getConfigFile("config.yml"));
            patcher.applyChange(new PendingChange(
                    patcher.getNodePosition(List.of(BaseConfigManager.PAUSE_PUNISHMENTS_KEY)), true));
            patcher.save();
            return true;
        } catch (IOException | RuntimeException failure) {
            LogUtil.warn("Cannot turn punishments off in config.yml: " + failure);
            return false;
        }
    }

    /** Whether the last reload raised config.yml from a version whose observe-only withheld punishments too. */
    public boolean raised() {
        return raised;
    }

    private RevisionStore revisions() {
        return RevisionStore.at(canonicalDirectory == null ? getDataFolder().toPath() : canonicalDirectory);
    }

    /** Puts the config the website made for this server over the files just read. */
    private void manageAsBefore() {
        try {
            ManagedConfig config = revisions().over(serverFiles);
            if (config != null) manage(config);
        } catch (ManagedConfig.Refused refused) {
            throw new IllegalStateException("The config from the cloud does not fit this server's files", refused);
        }
    }

    /** The loaded files' trees, or their defaults', in the order they answer in. */
    private List<Map<?, ?>> trees(Function<Provider, Dynamic> of) {
        List<Map<?, ?>> trees = new ArrayList<>();
        for (Provider provider : config.getSources().values()) {
            Map<String, Object> tree = tree(of.apply(provider));
            if (tree != null) trees.add(new LinkedHashMap<>(tree));
        }
        return trees;
    }

    /**
     * Runs {@code config} over the files, as last read, until the next {@link #reload}: every getter answers its settings
     * as if the files on disk, which keep their own, had them.
     */
    public void manage(ManagedConfig config) {
        config.settings().forEach(this::put);
        managed = config;
        lookups = new Lookups();
    }

    /** What the website set over the files; null when they alone decide. */
    public @Nullable ManagedConfig managed() {
        return managed;
    }

    /** The punishments the website gives this server; null when punishments.yml alone decides. */
    public @Nullable ManagedPunishments managedPunishments() {
        ManagedConfig config = managed;
        return config == null ? null : config.punishments();
    }

    /**
     * The command a ban without one of its own runs: the website's, else the one of punishments.yml; null when this
     * server has none it can run.
     */
    public @Nullable String banCommand() {
        ManagedConfig config = managed;
        return config == null ? ManagedConfig.ban(serverFiles) : config.ban();
    }

    private void put(String key, Object value) {
        String[] path = key.split("\\.");
        Map<String, Object> section = holder(path[0]);
        for (int i = 0; i < path.length - 1; i++) {
            // YAML aliases share one map between keys, so each section on the way is copied before it changes.
            Map<String, Object> copy = new LinkedHashMap<>();
            if (section.get(path[i]) instanceof Map<?, ?> inner)
                inner.forEach((name, item) -> copy.put(String.valueOf(name), item));
            section.put(path[i], copy);
            section = copy;
        }
        section.put(path[path.length - 1], value);
    }

    /** The loaded file that answers {@code name}: the first that has it, else its default's, else the first of all. */
    private Map<String, Object> holder(String name) {
        Map<String, Object> first = null;
        Map<String, Object> shipped = null;
        for (Provider provider : config.getSources().values()) {
            Map<String, Object> values = tree(provider.getValues());
            if (values == null) continue;
            if (values.get(name) != null) return values;
            if (first == null) first = values;
            Map<String, Object> defaults = tree(provider.getDefaults());
            if (shipped == null && defaults != null && defaults.containsKey(name)) shipped = values;
        }
        if (shipped != null) return shipped;
        if (first == null) throw new IllegalStateException("No config file is loaded to hold " + name);
        return first;
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Map<String, Object> tree(@Nullable Dynamic loaded) {
        return loaded != null && loaded.isPresent() && loaded.asObject() instanceof Map<?, ?> tree
                ? (Map<String, Object>) tree
                : null;
    }

    /** What the files say by themselves, as the last {@link #reload} read them. */
    public ServerFiles serverFiles() {
        return serverFiles;
    }

    /**
     * Whether the canonical cult.yml still counts. Builds that predate the fold read only cult.yml, and staff can roll
     * back to one in place, so it stays on disk and is ignored once config.yml owns its cult section.
     */
    private boolean readsCanonicalCultFile() {
        if (!Files.isRegularFile(canonicalDirectory.resolve(ConfigUpdater.LEGACY_CULT_FILE))) return false;
        try {
            if (!new ConfigUpdater(CultAPI.class, Logger.getLogger("cult-config"))
                    .ownsCultSection(canonicalDirectory.resolve("config.yml").toFile(), false)) return true;
        } catch (IOException failure) {
            LogUtil.warn("Cannot compare config.yml's cult section with the bundled default, so "
                    + ConfigUpdater.LEGACY_CULT_FILE + " is read: " + failure);
            return true;
        }
        LogUtil.info(ConfigUpdater.LEGACY_CULT_FILE + " is no longer read, since config.yml holds its settings; it can"
                + " be deleted once no build older than this one will run");
        return false;
    }

    /** Copies the backups the updater wrote beside the snapshot, which is deleted with its generation. */
    private void publishUpgradeBackups() {
        for (var name : configurationNames()) {
            var file = snapshotDirectory.toPath().resolve(name);
            try (var backups = Files.newDirectoryStream(file.getParent(), file.getFileName() + ".{v,cult-v}*.bak")) {
                for (var backup : backups) {
                    publishBackup(snapshotDirectory.toPath().relativize(backup).toString());
                }
            } catch (IOException | DirectoryIteratorException failure) {
                LogUtil.warn("Cannot list the backups of " + name + ": " + failure);
            }
        }
    }

    private void publishBackup(String name) {
        var backup = getConfigFile(name).toPath();
        var published = canonicalDirectory.resolve(name);
        try {
            if (!Files.exists(backup) || Files.exists(published)) return;
            Files.createDirectories(published.getParent());
            Files.copy(backup, published);
        } catch (IOException failure) {
            LogUtil.warn("Cannot copy " + name + " to " + canonicalDirectory + ": " + failure);
        }
    }

    private static List<String> configurationNames() {
        var names = new ArrayList<>(
                List.of("config.yml", "messages.yml", "discord.yml", "punishments.yml", "database.yml"));
        for (var id : BACKEND_IDS) names.add("databases/" + id + ".yml");
        return names;
    }

    /**
     * The files this load made or changed, for the loader to write into the server's folder, by name. None once staff
     * saved one of those since: the next load makes the whole change again, on what they saved.
     */
    public Map<String, byte[]> publication() throws IOException {
        if (snapshotDirectory == null) return Map.of();
        var files = new LinkedHashMap<String, byte[]>();
        for (var name : configurationNames()) {
            var path = snapshotDirectory.toPath().resolve(name);
            if (!Files.exists(path)) continue;
            byte[] file = Files.readAllBytes(path);
            byte[] before = taken.get(name);
            if (Arrays.equals(file, before)) continue;
            var source = canonicalDirectory.resolve(name);
            if (!Arrays.equals(before, present(source) ? Files.readAllBytes(source) : null)) return Map.of();
            files.put(name, file);
        }
        // Where it exists, the next load leaves cult.yml out: it must not come without the merged config.yml.
        publishBackup(ConfigUpdater.CULT_MERGE_BACKUP);
        return files;
    }

    /**
     * The operator's own value of {@code key}, or null when no file has the key. Every getter answers a key the files
     * lack from the bundled default; this never does.
     */
    public @Nullable Object written(String key) {
        Map<String, Optional<Object>> cache = lookups.written;
        Optional<Object> cached = cache.get(key);
        if (cached != null) return cached.orElse(null);
        Object value = null;
        for (Provider provider : config.getSources().values()) {
            Dynamic values = provider.getValues();
            if (values == null) continue;
            Dynamic found = values.dget(key);
            if (found.isPresent()) {
                value = found.asObject();
                break;
            }
        }
        cache.put(key, Optional.ofNullable(value));
        return value;
    }

    @Override
    public String getStringElse(String key, String otherwise) {
        Map<String, StringLookup> cache = lookups.strings;
        StringLookup lookup = cache.get(key);
        if (lookup != null && Objects.equals(lookup.otherwise(), otherwise)) return lookup.value();
        String value = config.getStringElse(key, otherwise);
        cache.put(key, new StringLookup(otherwise, value));
        return value;
    }

    @Override
    public @Nullable String getString(String key) {
        return config.getString(key);
    }

    @Override
    public List<String> getStringList(String key) {
        return config.getStringList(key);
    }

    @Override
    public List<String> getStringListElse(String key, List<String> otherwise) {
        return config.getStringListElse(key, otherwise);
    }

    @Override
    public int getIntElse(String key, int other) {
        Map<String, IntLookup> cache = lookups.ints;
        IntLookup lookup = cache.get(key);
        if (lookup != null && lookup.otherwise() == other) return lookup.value();
        int value = config.getIntElse(key, other);
        cache.put(key, new IntLookup(other, value));
        return value;
    }

    @Override
    public long getLongElse(String key, long otherwise) {
        Map<String, LongLookup> cache = lookups.longs;
        LongLookup lookup = cache.get(key);
        if (lookup != null && lookup.otherwise() == otherwise) return lookup.value();
        long value = config.getLongElse(key, otherwise);
        cache.put(key, new LongLookup(otherwise, value));
        return value;
    }

    @Override
    public double getDoubleElse(String key, double otherwise) {
        long otherwiseBits = Double.doubleToRawLongBits(otherwise);
        Map<String, DoubleLookup> cache = lookups.doubles;
        DoubleLookup lookup = cache.get(key);
        if (lookup != null && lookup.otherwiseBits() == otherwiseBits) return lookup.value();
        double value = config.getDoubleElse(key, otherwise);
        cache.put(key, new DoubleLookup(otherwiseBits, value));
        return value;
    }

    @Override
    public boolean getBooleanElse(String key, boolean otherwise) {
        Map<String, BooleanLookup> cache = lookups.booleans;
        BooleanLookup lookup = cache.get(key);
        if (lookup != null && lookup.otherwise() == otherwise) return lookup.value();
        boolean value = config.getBooleanElse(key, otherwise);
        cache.put(key, new BooleanLookup(otherwise, value));
        return value;
    }

    @Override
    public <T> T get(String key) {
        return config.get(key);
    }

    @Override
    public <T> @Nullable T getElse(String key, T otherwise) {
        return config.getElse(key, otherwise);
    }

    @Override
    public <K, V> Map<K, V> getMap(String key) {
        return config.getMap(key);
    }

    @Override
    public @Nullable <K, V> Map<K, V> getMapElse(String s, Map<K, V> map) {
        return config.getMapElse(s, map);
    }

    @Override
    public @Nullable <T> List<T> getList(String path) {
        return config.getList(path);
    }

    @Override
    public @Nullable <T> List<T> getListElse(String path, List<T> otherwise) {
        return config.getListElse(path, otherwise);
    }

    @Override
    public boolean hasLoaded() {
        return initialized;
    }
}
