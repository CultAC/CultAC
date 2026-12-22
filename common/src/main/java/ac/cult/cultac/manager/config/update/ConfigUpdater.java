package ac.cult.cultac.manager.config.update;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.yaml.snakeyaml.Yaml;

/**
 * Cross-version YAML config updater.
 *
 * <h2>What it does</h2>
 * <ol>
 *   <li>Reads the user's current on-disk config (if it exists).</li>
 *   <li>Backs that file up to {@code <name>.v<oldVersion>.bak} and starts
 *       from the bundled default's text. The file itself is replaced once,
 *       by the finished result.</li>
 *   <li>Auto-lifts any user-customised value whose key path also exists in
 *       the new bundled default (the "diff path").</li>
 *   <li>Runs version-gated {@link Migration} steps in order. Each step gets
 *       a {@link MigrationContext} with typed map views over the OLD user
 *       file ({@code input()}) and the NEW file ({@code output()}).</li>
 *   <li>Stamps the file with the latest {@link Spec#latestVersion} +
 *       {@link Spec#flavor} so subsequent boots are no-ops.</li>
 * </ol>
 *
 * <h2>Cross-file writes</h2>
 * Use {@link #updateAll(java.util.Map)} when migrations need to push values
 * between sibling files (e.g. config.yml → discord.yml). The single-file
 * {@link #update(File, Spec)} entry point disables {@code otherFile()}
 * writes — only reads remain valid.
 *
 * <h2>What this preserves</h2>
 * The bundled default's structure + comments. User-edited comments in the
 * OLD file are dropped (the bundled default's commentary always wins);
 * user-edited values are auto-lifted unless a migration overrides them.
 */
public final class ConfigUpdater {

    /** V2 vs V3 plugin lineage marker — fail-fast on flavor mismatch. */
    public enum ConfigFlavor {
        V2,
        V3;

        public static @Nullable ConfigFlavor parse(@Nullable Object raw) {
            if (raw == null) return null;
            String s = raw.toString().trim().toUpperCase();
            try {
                return valueOf(s);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** A single migration step — runs when {@code oldVersion < toVersion}. */
    @FunctionalInterface
    public interface Migration {
        void apply(@NotNull MigrationContext ctx);
    }

    /** Configuration for one logical file. Build with {@link Spec#builder}. */
    public static final class Spec {
        /**
         * Resource directory holding the per-language bundled defaults
         * ({@code <dir>/en.yml}, {@code <dir>/zh.yml}, …). Must end with
         * {@code /}. The updater resolves the active language at update
         * time and falls back to {@code en.yml} if the language file isn't
         * bundled — same shape Configuralize uses for runtime loading.
         */
        public final String resourceDirectory;

        public final int latestVersion;
        public final String versionKey;
        public final boolean inPlace;
        /** Whether keys the operator added, absent from the bundled default, survive an upgrade. */
        public final boolean keepsOperatorKeys;
        /** Keys only the operator moves, each with the value a file without the key stands for. */
        public final @NotNull Map<String, Object> operatorStamps;
        /** Keyed by the version whose step moves or drops these key paths; operator keys never carry them across it. */
        public final @NotNull Map<Integer, List<List<String>>> retiredKeys;

        public final @NotNull ConfigFlavor flavor;
        /** Keyed by the version this migration upgrades TO. */
        public final @NotNull Map<Integer, Migration> migrations;

        Spec(
                @NotNull String resourceDirectory,
                int latestVersion,
                @NotNull ConfigFlavor flavor,
                @NotNull Map<Integer, Migration> migrations,
                String versionKey,
                boolean inPlace,
                boolean keepsOperatorKeys,
                @NotNull Map<String, Object> operatorStamps,
                @NotNull Map<Integer, List<List<String>>> retiredKeys) {
            Objects.requireNonNull(resourceDirectory, "resourceDirectory");
            this.resourceDirectory = resourceDirectory.endsWith("/") ? resourceDirectory : resourceDirectory + "/";
            this.latestVersion = latestVersion;
            this.versionKey = versionKey;
            this.inPlace = inPlace;
            this.keepsOperatorKeys = keepsOperatorKeys;
            this.operatorStamps = Map.copyOf(operatorStamps);
            this.retiredKeys = Map.copyOf(retiredKeys);
            this.flavor = Objects.requireNonNull(flavor, "flavor");
            this.migrations = Map.copyOf(migrations);
        }

        public static @NotNull Builder builder(
                @NotNull String resourceDirectory, int latestVersion, @NotNull ConfigFlavor flavor) {
            return new Builder(resourceDirectory, latestVersion, flavor);
        }

        public static final class Builder {
            private final String resourceDirectory;
            private final int latestVersion;
            private final ConfigFlavor flavor;
            private final Map<Integer, Migration> migrations = new LinkedHashMap<>();
            private String versionKey = "config-version";
            private boolean inPlace;
            private boolean keepsOperatorKeys;
            private final Map<String, Object> operatorStamps = new LinkedHashMap<>();
            private final Map<Integer, List<List<String>>> retiredKeys = new LinkedHashMap<>();

            private Builder(String resourceDirectory, int latestVersion, ConfigFlavor flavor) {
                this.resourceDirectory = resourceDirectory;
                this.latestVersion = latestVersion;
                this.flavor = flavor;
            }

            /** Register a migration that runs when upgrading TO {@code toVersion}. */
            public @NotNull Builder migration(int toVersion, @NotNull Migration m) {
                migrations.put(toVersion, m);
                return this;
            }

            /** Independent Cult revisions patch the operator's file without replacing its schema. */
            public @NotNull Builder cultVersioning() {
                versionKey = "cult-config-version";
                inPlace = true;
                return this;
            }

            /** Keys the operator added that the bundled default lacks survive an upgrade, at any depth. */
            public @NotNull Builder keepOperatorKeys() {
                keepsOperatorKeys = true;
                return this;
            }

            /**
             * The step to {@code toVersion} moves or drops these dotted key paths, so {@link #keepOperatorKeys} does
             * not carry them, or anything under them, from a file older than {@code toVersion}.
             */
            public @NotNull Builder retires(int toVersion, @NotNull String... dottedPaths) {
                List<List<String>> paths = retiredKeys.computeIfAbsent(toVersion, v -> new ArrayList<>());
                for (String path : dottedPaths) paths.add(YamlMap.keys(path));
                return this;
            }

            /**
             * {@code key} stamps the file with something only its operator moves. A file without the key stands for
             * {@code absent}, so an upgrade that copies the bundled default writes {@code absent}, not the default's
             * value.
             */
            public @NotNull Builder operatorStamp(@NotNull String key, @NotNull Object absent) {
                operatorStamps.put(key, absent);
                return this;
            }

            public @NotNull Spec build() {
                return new Spec(
                        resourceDirectory,
                        latestVersion,
                        flavor,
                        migrations,
                        versionKey,
                        inPlace,
                        keepsOperatorKeys,
                        operatorStamps,
                        retiredKeys);
            }
        }
    }

    public static final class Result {
        public final boolean migrated;
        public final int oldVersion;
        public final int newVersion;
        public final @Nullable String warning;
        /** Why the upgrade stopped; the file is as the operator left it. */
        public final @Nullable IOException failure;

        Result(boolean migrated, int oldVersion, int newVersion, @Nullable String warning) {
            this(migrated, oldVersion, newVersion, warning, null);
        }

        private Result(
                boolean migrated,
                int oldVersion,
                int newVersion,
                @Nullable String warning,
                @Nullable IOException failure) {
            this.migrated = migrated;
            this.oldVersion = oldVersion;
            this.newVersion = newVersion;
            this.warning = warning;
            this.failure = failure;
        }

        static Result failed(@NotNull String warning, int newVersion, @NotNull IOException failure) {
            return new Result(false, -1, newVersion, warning, failure);
        }
    }

    /** The file whose {@code cult} section {@link #foldLegacyCultFile} moves into config.yml. */
    public static final String LEGACY_CULT_FILE = "cult.yml";

    /** config.yml as it was before {@link #foldLegacyCultFile} wrote to it; it also marks that a fold completed. */
    public static final String CULT_MERGE_BACKUP = "config.yml.pre-cult-merge.bak";

    private final Class<?> resourceAnchor;
    private final Logger logger;

    public ConfigUpdater(@NotNull Class<?> resourceAnchor, @NotNull Logger logger) {
        this.resourceAnchor = Objects.requireNonNull(resourceAnchor, "resourceAnchor");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Single-file update. Migrations may read sibling files via
     * {@link MigrationContext#otherFile(String)} but writes to siblings are
     * dropped with a warning — use {@link #updateAll(Map, String)} for
     * cross-file write support.
     */
    public @NotNull Result update(@NotNull File configFile, @NotNull Spec spec) throws IOException {
        Map<File, Spec> single = new LinkedHashMap<>();
        single.put(configFile, spec);
        Result result = updateAll(single, "en").get(configFile);
        if (result.failure != null) throw result.failure;
        return result;
    }

    /**
     * Multi-file update. Migrations on file A may push values into file B
     * via {@code ctx.otherFile("B.yml").put(...)}; queued cross-file writes
     * apply at the end (after every file's own migration chain has run), and
     * file A is replaced only once they are on disk.
     * A file that cannot be upgraded, or whose queued writes cannot be
     * applied, stays as it is and reports a {@link Result#failure}; the
     * other files still upgrade.
     *
     * @param langCode lowercase 2-letter language code (e.g. {@code "en"},
     *                 {@code "zh"}). Each Spec's bundled default is loaded
     *                 from {@code <resourceDirectory>/<langCode>.yml} with
     *                 fall-back to {@code en.yml}. Pass the same code
     *                 Configuralize resolved at runtime so the migrated
     *                 on-disk file's comments end up in the matching
     *                 language.
     */
    public @NotNull Map<File, Result> updateAll(@NotNull Map<File, Spec> specs, @NotNull String langCode) {
        // Upgrades that queued cross-file writes, saved after those writes.
        Map<Upgrade, Map<String, List<WriteLog.Entry>>> waiting = new LinkedHashMap<>();
        // For sibling-file READS — load each on-disk parsed view lazily.
        Map<File, Map<String, Object>> siblingReadViews = new LinkedHashMap<>();
        Map<File, Result> results = new LinkedHashMap<>();

        for (Map.Entry<File, Spec> entry : specs.entrySet()) {
            File configFile = entry.getKey();
            Spec spec = entry.getValue();
            // The next start repeats a failed file's migrations, so the writes it queued must not reach its siblings.
            Map<String, List<WriteLog.Entry>> queued = new LinkedHashMap<>();
            try {
                Upgrade upgrade =
                        updateSingle(configFile, spec, langCode, specs.keySet(), siblingReadViews, queued);
                results.put(configFile, upgrade.result());
                if (queued.isEmpty()) finish(upgrade);
                else waiting.put(upgrade, queued);
            } catch (IOException | RuntimeException e) {
                results.put(configFile, failed(configFile, spec, e));
            }
        }

        // Queued values are only in the source file until its siblings hold them, so the siblings are saved first.
        waiting.forEach((upgrade, queued) -> {
            try {
                writeSiblings(upgrade.file(), specs.keySet(), queued);
                finish(upgrade);
            } catch (IOException | RuntimeException e) {
                results.put(upgrade.file(), failed(upgrade.file(), specs.get(upgrade.file()), e));
            }
        });

        return results;
    }

    /** One file's finished upgrade, not yet on disk; {@code patcher} is null when there is nothing to write. */
    private record Upgrade(File file, @Nullable ConfigPatcher patcher, Result result, String summary) {
        static Upgrade none(File file, Result result) {
            return new Upgrade(file, null, result, "");
        }
    }

    private void finish(Upgrade upgrade) throws IOException {
        if (upgrade.patcher() == null) return;
        upgrade.patcher().save();
        logger.info("[cult-config-updater] " + upgrade.summary());
    }

    private Result failed(File configFile, Spec spec, Exception e) {
        String warning = "failed to upgrade " + configFile.getName() + "; the file stays as it is";
        logger.log(Level.WARNING, "[cult-config-updater] " + warning, e);
        return Result.failed(warning, spec.latestVersion, e instanceof IOException io ? io : new IOException(e));
    }

    private void writeSiblings(File source, Set<File> batch, Map<String, List<WriteLog.Entry>> queued)
            throws IOException {
        List<ConfigPatcher> patched = new ArrayList<>();
        for (Map.Entry<String, List<WriteLog.Entry>> q : queued.entrySet()) {
            File sibling = sibling(source, q.getKey());
            if (!batch.contains(sibling)) {
                logger.warning("[cult-config-updater] queued cross-file write to '"
                        + q.getKey() + "' has no resolvable file in this batch — dropping "
                        + q.getValue().size() + " op(s)");
                continue;
            }
            patched.add(patch(sibling, new ConfigPatcher(sibling), q.getValue()));
        }
        for (ConfigPatcher patcher : patched) patcher.save();
    }

    private static File sibling(File source, String name) {
        return new File(source.getParentFile(), name);
    }

    private @NotNull Upgrade updateSingle(
            @NotNull File configFile,
            @NotNull Spec spec,
            @NotNull String langCode,
            @NotNull Set<File> batch,
            @NotNull Map<File, Map<String, Object>> siblingReadViews,
            @NotNull Map<String, List<WriteLog.Entry>> pendingCrossFile)
            throws IOException {
        if (!configFile.exists()) {
            // Fresh install — let the loader (Configuralize) copy the
            // bundled default in place from the resource. No-op here.
            return Upgrade.none(configFile, new Result(false, -1, spec.latestVersion, null));
        }

        Map<String, Object> oldData = readYaml(configFile.toPath());
        if (oldData == null) {
            return Upgrade.none(
                    configFile,
                    new Result(false, -1, spec.latestVersion, "couldn't parse " + configFile.getName()));
        }

        ConfigFlavor onDiskFlavor = ConfigFlavor.parse(oldData.get("config-flavor"));
        if (onDiskFlavor != null && onDiskFlavor != spec.flavor) {
            String warning = configFile.getName() + " has config-flavor=" + onDiskFlavor
                    + " but this build is " + spec.flavor + "; refusing to migrate. "
                    + "Move/rename the file and let the bundled default be written fresh.";
            logger.log(Level.SEVERE, "[cult-config-updater] " + warning);
            return Upgrade.none(configFile, new Result(false, -1, spec.latestVersion, warning));
        }

        int oldVersion = parseVersion(oldData.get(spec.versionKey));
        if (oldVersion >= spec.latestVersion && (spec.inPlace || onDiskFlavor != null)) {
            return Upgrade.none(configFile, new Result(false, oldVersion, spec.latestVersion, null));
        }

        Path backup = configFile
                .toPath()
                .resolveSibling(configFile.getName() + (spec.inPlace ? ".cult-v" : ".v") + oldVersion + ".bak");
        if (!Files.exists(backup)) {
            Files.copy(configFile.toPath(), backup);
        }

        String resolvedResource = resolveBundledDefaultPath(spec, langCode);
        String bundled;
        try (InputStream defaultStream = openResource(resolvedResource)) {
            bundled = new String(defaultStream.readAllBytes(), StandardCharsets.UTF_8);
        }

        Map<String, Object> newData = spec.inPlace ? readYaml(configFile.toPath()) : parseYaml(bundled);
        if (newData == null) {
            String warning = "bundled default " + resolvedResource + " is unparseable; backup at " + backup;
            logger.log(Level.SEVERE, "[cult-config-updater] " + warning);
            return Upgrade.none(configFile, new Result(false, oldVersion, spec.latestVersion, warning));
        }

        Map<String, Object> defaultData = new Yaml().load(bundled);
        WriteLog ownLog = WriteLog.active();
        YamlMap inputView = new YamlMapImpl(oldData, WriteLog.noop());
        YamlMap defaultsView =
                new YamlMapImpl(defaultData == null ? new LinkedHashMap<>() : defaultData, WriteLog.noop());
        YamlMap outputView = new YamlMapImpl(newData, ownLog);

        // Auto-lift trivially-matching user values into outputView. The diff
        // walk records each lift in ownLog so it goes through the same
        // patcher pass as migration writes.
        autoLift(List.of(), oldData, newData, outputView);
        if (spec.keepsOperatorKeys) {
            List<List<String>> retired = new ArrayList<>();
            spec.retiredKeys.forEach((version, paths) -> {
                if (oldVersion < version) retired.addAll(paths);
            });
            keepOperatorKeys(List.of(), oldData, newData, outputView, retired);
        }

        // Run each version-gated migration in order.
        for (int v = oldVersion + 1; v <= spec.latestVersion; v++) {
            Migration m = spec.migrations.get(v);
            if (m == null) continue;
            MigrationContext ctx = new ContextImpl(
                    inputView,
                    outputView,
                    defaultsView,
                    configFile,
                    batch,
                    siblingReadViews,
                    pendingCrossFile);
            try {
                m.apply(ctx);
            } catch (RuntimeException e) {
                if (spec.inPlace)
                    throw new IOException(
                            "Cult migration to v" + v + " failed for " + configFile.getName()
                                    + "; version not advanced",
                            e);
                logger.log(
                        Level.WARNING,
                        "[cult-config-updater] migration to v" + v
                                + " failed for " + configFile.getName()
                                + " — partial state may have been applied",
                        e);
            }
        }

        // Always stamp version + flavor.
        outputView.put(spec.versionKey, spec.latestVersion);
        if (!spec.inPlace) {
            outputView.put("config-flavor", spec.flavor.name());
            // Copying today's defaults must not mark Cult migrations as already applied.
            if (newData.containsKey("cult-config-version")) {
                outputView.put("cult-config-version", parseVersion(oldData.get("cult-config-version")));
            }
        }
        // Copying today's defaults must not stamp a file its operator never stamped.
        for (Map.Entry<String, Object> stamp : spec.operatorStamps.entrySet()) {
            if (newData.containsKey(stamp.getKey()) && !oldData.containsKey(stamp.getKey())) {
                outputView.put(stamp.getKey(), stamp.getValue());
            }
        }

        ConfigPatcher patcher = patch(
                configFile,
                spec.inPlace
                        ? new ConfigPatcher(configFile)
                        : new ConfigPatcher(configFile, bundled.lines().toList()),
                ownLog.finalState().entrySet().stream()
                        .map(e -> new WriteLog.Entry(
                                e.getValue() == null ? WriteLog.Op.REMOVE : WriteLog.Op.PUT, e.getKey(), e.getValue()))
                        .toList());

        String summary = configFile.getName()
                + " migrated " + spec.versionKey + " v" + oldVersion + " → v" + spec.latestVersion
                + " (flavor " + spec.flavor + ", backup at " + backup.getFileName() + ")";
        return new Upgrade(configFile, patcher, new Result(true, oldVersion, spec.latestVersion, null), summary);
    }

    /**
     * Moves the settings of a {@code cult.yml} beside {@code configFile} into its {@code cult} section, then renames
     * cult.yml to {@code cult.yml.migrated}. Run it before {@link #updateAll}, which lifts the section into a newer
     * default. A section that {@link #ownsCultSection owns} its settings wins key by key and cult.yml fills the keys it
     * lacks; any other section takes cult.yml's values. When config.yml has no section, the bundled default's section,
     * comments included, is added first. {@code configFresh} marks a config.yml just written from the bundled default.
     * cult.yml stays when an owned section disagrees with it, and when a file cannot be read or patched.
     */
    public void foldLegacyCultFile(@NotNull File configFile, boolean configFresh, @NotNull String langCode)
            throws IOException {
        File legacy = new File(configFile.getParentFile(), LEGACY_CULT_FILE);
        if (!legacy.isFile()) return;
        Map<String, Object> legacyData = readYaml(legacy.toPath());
        Map<String, Object> configData = readYaml(configFile.toPath());
        if (legacyData == null || configData == null) {
            logger.warning("[cult-config-updater] " + (legacyData == null ? legacy : configFile).getName()
                    + " cannot be read, so cult.yml stays and its settings are not in config.yml yet");
            return;
        }
        boolean operatorSection = ownsCultSection(configFile.toPath(), configData, configFresh);
        Map<List<String>, Object> leaves = legacyLeaves(legacyData);
        List<WriteLog.Entry> writes = new ArrayList<>();
        List<String> differing = new ArrayList<>();
        for (Map.Entry<List<String>, Object> leaf : leaves.entrySet()) {
            if (operatorSection && holds(configData, leaf.getKey())) {
                if (!sameValue(valueAt(configData, leaf.getKey()), leaf.getValue())) {
                    differing.add(String.join(".", leaf.getKey()));
                }
                continue;
            }
            writes.add(new WriteLog.Entry(WriteLog.Op.PUT, leaf.getKey(), leaf.getValue()));
        }

        if (!writes.isEmpty() || !configData.containsKey("cult")) {
            List<String> lines = new ArrayList<>(Files.readAllLines(configFile.toPath(), StandardCharsets.UTF_8));
            if (!configData.containsKey("cult")) {
                List<String> section;
                try (InputStream in =
                        openResource(resolveBundledDefaultPath(CultConfigSpecs.mainConfig(), langCode))) {
                    String bundled = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    section = topLevelSection(bundled.lines().toList(), "cult");
                }
                if (!lines.isEmpty() && !lines.get(lines.size() - 1).isBlank()) lines.add("");
                lines.addAll(section);
            }
            Path target = configFile.toPath().toAbsolutePath();
            Path staged = Files.createTempFile(target.getParent(), ".cult-config-", ".tmp");
            try {
                Files.write(staged, lines, StandardCharsets.UTF_8);
                applyEntries(staged.toFile(), writes);
                Path backup = target.resolveSibling(CULT_MERGE_BACKUP);
                if (!Files.exists(backup)) Files.copy(target, backup);
                Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(staged);
            }
        }

        if (!differing.isEmpty()) {
            logger.warning("[cult-config-updater] config.yml's cult section and cult.yml disagree on "
                    + String.join(", ", differing) + "; config.yml's values are used and cult.yml stays. Copy the"
                    + " cult.yml values you want into config.yml, then delete cult.yml");
            return;
        }
        Path renamed = retire(legacy.toPath());
        logger.info("[cult-config-updater] moved " + writes.size() + " cult.yml setting(s) into config.yml's cult"
                + " section; cult.yml renamed to " + renamed.getFileName());
    }

    /**
     * Whether the {@code cult} section of {@code configFile} holds its operator's settings, so a cult.yml beside it
     * no longer counts: the section differs from the bundled default's, or a fold already completed beside it.
     * {@code configFresh} marks a config.yml just written from the bundled default, which holds none.
     */
    public boolean ownsCultSection(@NotNull File configFile, boolean configFresh) throws IOException {
        Map<String, Object> configData = readYaml(configFile.toPath());
        return configData != null && ownsCultSection(configFile.toPath(), configData, configFresh);
    }

    private boolean ownsCultSection(Path configFile, Map<String, Object> configData, boolean configFresh)
            throws IOException {
        if (configFresh || !(configData.get("cult") instanceof Map<?, ?> section)) return false;
        if (Files.exists(configFile.toAbsolutePath().resolveSibling(CULT_MERGE_BACKUP))) return true;
        Map<?, ?> bundled;
        try (InputStream in = openResource(resolveBundledDefaultPath(CultConfigSpecs.mainConfig(), "en"))) {
            bundled = new Yaml().load(in);
        }
        return !section.equals(bundled.get("cult"));
    }

    /** The leaves of a cult.yml's {@code cult} section under the paths config.yml holds them at. */
    @SuppressWarnings("unchecked")
    private static Map<List<String>, Object> legacyLeaves(Map<String, Object> legacyData) {
        Map<String, Object> settings = legacyData.get("cult") instanceof Map<?, ?> section
                ? new LinkedHashMap<>((Map<String, Object>) section)
                : new LinkedHashMap<>();
        if (parseVersion(legacyData.get("config-version")) < 3) liftMaxReach(settings);
        Map<List<String>, Object> leaves = new LinkedHashMap<>();
        collectLeaves(List.of("cult"), settings, leaves);
        return leaves;
    }

    private static Path retire(Path legacy) throws IOException {
        Path renamed = legacy.resolveSibling(LEGACY_CULT_FILE + ".migrated");
        for (int n = 1; Files.exists(renamed); n++) {
            renamed = legacy.resolveSibling(LEGACY_CULT_FILE + ".migrated." + n);
        }
        Files.move(legacy, renamed);
        return renamed;
    }

    private static boolean holds(Map<?, ?> map, List<String> path) {
        Object node = map;
        for (String key : path) {
            if (!(node instanceof Map<?, ?> level) || !level.containsKey(key)) return false;
            node = level.get(key);
        }
        return true;
    }

    private static @Nullable Object valueAt(Map<?, ?> map, List<String> path) {
        Object node = map;
        for (String key : path) {
            if (!(node instanceof Map<?, ?> level)) return null;
            node = level.get(key);
        }
        return node;
    }

    private static boolean sameValue(@Nullable Object a, @Nullable Object b) {
        if (a instanceof Number x && b instanceof Number y) return Double.compare(x.doubleValue(), y.doubleValue()) == 0;
        return Objects.equals(a, b);
    }

    /** A pre-v3 cult.yml's absolute FairReach {@code max-reach} as its distance past the 3-block default. */
    @SuppressWarnings("unchecked")
    private static void liftMaxReach(Map<String, Object> settings) {
        if (!(settings.get("checks") instanceof Map<?, ?> checks)
                || !(checks.get("fair-reach") instanceof Map<?, ?> fairReach)
                || !(fairReach.get("max-reach") instanceof Number maxReach)) return;
        Map<String, Object> lifted = new LinkedHashMap<>((Map<String, Object>) fairReach);
        lifted.remove("max-reach");
        lifted.put(
                "reach-leniency",
                new BigDecimal(maxReach.toString())
                        .subtract(BigDecimal.valueOf(3))
                        .doubleValue());
        Map<String, Object> liftedChecks = new LinkedHashMap<>((Map<String, Object>) checks);
        liftedChecks.put("fair-reach", lifted);
        settings.put("checks", liftedChecks);
    }

    @SuppressWarnings("unchecked")
    private static void collectLeaves(List<String> prefix, Map<String, Object> map, Map<List<String>, Object> out) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            List<String> path = new ArrayList<>(prefix);
            path.add(String.valueOf(entry.getKey()));
            if (entry.getValue() instanceof Map<?, ?> child && !child.isEmpty()) {
                collectLeaves(path, (Map<String, Object>) child, out);
            } else {
                out.put(List.copyOf(path), entry.getValue());
            }
        }
    }

    /** The lines of top-level {@code key}'s block, from the comment lines right above it to its last indented line. */
    private static List<String> topLevelSection(List<String> lines, String key) {
        int start = -1;
        for (int i = 0; i < lines.size() && start < 0; i++) {
            if (lines.get(i).startsWith(key + ":")) start = i;
        }
        if (start < 0) throw new IllegalStateException("bundled config has no " + key + " section");
        int first = start;
        while (first > 0 && lines.get(first - 1).startsWith("#")) first--;
        int last = start;
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) continue;
            if (!Character.isWhitespace(line.charAt(0))) break;
            last = i;
        }
        return lines.subList(first, last + 1);
    }

    @SuppressWarnings("unchecked")
    private static void keepOperatorKeys(
            List<String> pathPrefix,
            Map<String, Object> oldData,
            Map<String, Object> newData,
            YamlMap output,
            List<List<String>> retired) {
        for (Map.Entry<String, Object> entry : oldData.entrySet()) {
            List<String> currentPath = new ArrayList<>(pathPrefix);
            currentPath.add(String.valueOf(entry.getKey()));
            if (retired.contains(currentPath)) continue;
            Object newValue = newData.get(entry.getKey());
            if (!newData.containsKey(entry.getKey())) {
                output.put(currentPath, entry.getValue());
            } else if (entry.getValue() instanceof Map && newValue instanceof Map) {
                keepOperatorKeys(
                        currentPath,
                        (Map<String, Object>) entry.getValue(),
                        (Map<String, Object>) newValue,
                        output,
                        retired);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void autoLift(
            List<String> pathPrefix, Map<String, Object> oldData, Map<String, Object> newData, YamlMap output) {
        for (Map.Entry<String, Object> entry : oldData.entrySet()) {
            Object key = entry.getKey();
            if (!newData.containsKey(key)) continue;
            List<String> currentPath = new ArrayList<>(pathPrefix);
            currentPath.add(String.valueOf(key));
            Object oldValue = entry.getValue();
            Object newValue = newData.get(key);
            if (oldValue instanceof Map && newValue instanceof Map) {
                autoLift(currentPath, (Map<String, Object>) oldValue, (Map<String, Object>) newValue, output);
            } else if (!Objects.equals(oldValue, newValue)) {
                output.put(currentPath, oldValue);
            }
        }
    }

    private void applyEntries(File configFile, List<WriteLog.Entry> entries) throws IOException {
        if (entries.isEmpty()) return;
        // One write once every change applied: a failed one leaves the old file, version included, to retry.
        patch(configFile, new ConfigPatcher(configFile), entries).save();
    }

    private ConfigPatcher patch(File configFile, ConfigPatcher patcher, List<WriteLog.Entry> entries)
            throws IOException {
        List<ConfigPatcher.PendingChange> pending = new ArrayList<>();
        List<WriteLog.Entry> additions = new ArrayList<>();
        for (WriteLog.Entry e : entries) {
            if (e.op() == WriteLog.Op.REMOVE) {
                logger.log(
                        Level.FINE,
                        "[cult-config-updater] REMOVE op for '"
                                + String.join(".", e.path()) + "' on " + configFile.getName()
                                + " is not yet supported; expected the bundled default to drop the key");
                continue;
            }
            // A flow collection ({checks: [a]}) has no block lines to replace or insert below.
            ConfigPatcher.NodePosition pos =
                    patcher.inFlowCollection(e.path()) ? null : patcher.getNodePosition(e.path());
            if (pos == null) {
                additions.add(e);
                continue;
            }
            pending.add(new ConfigPatcher.PendingChange(pos, e.value()));
        }
        Collections.sort(pending);
        for (ConfigPatcher.PendingChange c : pending) {
            patcher.applyChange(c);
        }
        // List replacements can shift parents; rebuild positions before inserting new paths.
        if (!additions.isEmpty()) {
            patcher.remap();
            for (WriteLog.Entry addition : additions) {
                if (patcher.inFlowCollection(addition.path())) {
                    patcher.replaceInFlowCollection(addition.path(), addition.value());
                } else {
                    patcher.addMissingValue(addition.path(), addition.value());
                }
            }
        }
        patcher.requireParseable();
        return patcher;
    }

    private static @Nullable Map<String, Object> readYaml(Path file) {
        try {
            return parseYaml(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Map<String, Object> parseYaml(String text) {
        try {
            return new Yaml().load(text) instanceof Map<?, ?> loaded ? (Map<String, Object>) loaded : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private InputStream openResource(String resourcePath) throws IOException {
        InputStream in = resourceAnchor.getResourceAsStream(resourcePath);
        if (in == null) throw new IOException("bundled default not found at " + resourcePath);
        return in;
    }

    /**
     * Pick the bundled default to copy in for this update. Tries the
     * caller-supplied language first ({@code <dir>/<langCode>.yml}), then
     * falls back to {@code <dir>/en.yml}. Caller is expected to pass the
     * same language Configuralize resolved (after its own all-or-nothing
     * fallback check) so the migrated file's comments stay aligned with
     * what's read back at runtime.
     */
    private @NotNull String resolveBundledDefaultPath(@NotNull Spec spec, @NotNull String langCode) {
        String lang = langCode.toLowerCase();
        if (!lang.isEmpty() && !lang.equals("en")) {
            String langPath = spec.resourceDirectory + lang + ".yml";
            if (resourceAnchor.getResource(langPath) != null) return langPath;
        }
        return spec.resourceDirectory + "en.yml";
    }

    private static int parseVersion(@Nullable Object raw) {
        if (raw == null) return 0;
        if (raw instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(raw.toString().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Concrete {@link MigrationContext}. {@link #otherFile(String)} reads
     * always work; writes only land if the sibling is part of the same
     * {@link #updateAll(Map)} batch (else the queued ops get dropped with a
     * warning at flush time).
     */
    private record ContextImpl(
            @NotNull YamlMap input,
            @NotNull YamlMap output,
            @NotNull YamlMap defaults,
            File configFile,
            Set<File> batch,
            Map<File, Map<String, Object>> siblingReadViews,
            Map<String, List<WriteLog.Entry>> pendingCrossFile)
            implements MigrationContext {
        @Override
        public @NotNull YamlMap otherFile(@NotNull String fileName) {
            Map<String, Object> view = siblingReadViews.computeIfAbsent(sibling(configFile, fileName), f -> {
                if (!batch.contains(f) || !f.exists()) return new LinkedHashMap<>();
                Map<String, Object> parsed = readYaml(f.toPath());
                return parsed == null ? new LinkedHashMap<>() : parsed;
            });
            // Writes go into a per-file pending log that the updater flushes
            // at the end of updateAll(). For single-file update() calls the
            // log still accumulates but never gets flushed (sibling not in
            // the batch); writes get dropped with a warning at flush time.
            WriteLog log = WriteLog.sibling(fileName, pendingCrossFile);
            return new YamlMapImpl(view, log);
        }
    }
}
