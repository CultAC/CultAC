package ac.cult.cultac.manager;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.checks.info.CheckCatalog;
import ac.cult.cultac.checks.info.CheckNameAudit;
import ac.cult.cultac.manager.AlertLevel.Every;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.config.managed.ManagedConfig;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jetbrains.annotations.Nullable;

/**
 * What a managed config makes of a server's punishments: punishment groups of its own, and checks that alert by their own
 * flags. A name of a check is its newest, and an exact cloud check is {@code c:} and its lower-cased name without spaces.
 *
 * @param files whether the groups of punishments.yml run as well
 * @param changed the places of the groups of punishments.yml whose console commands do not run, since {@code groups} says
 *     what these groups punish
 * @param titles other names for groups of punishments.yml, by their places
 * @param groups the punishment groups
 * @param levels which checks alert by their own flags, and when
 * @param texts other names and words for exact cloud checks
 * @param held the checks that run whatever group holds them; null for every check
 * @param cloudChecks whether something here is set for exact cloud checks
 */
public record ManagedPunishments(
        boolean files,
        Set<Integer> changed,
        Map<Integer, String> titles,
        List<Group> groups,
        AlertLevels levels,
        Map<String, CloudText> texts,
        @Nullable Set<String> held,
        boolean cloudChecks) {

    /**
     * A punishment group.
     *
     * @param title what people call it; another title leaves the group what it is
     * @param after the place of the group of punishments.yml it stands behind, or -1 for the end
     */
    public record Group(String id, String title, int after, Rule rule) {}

    /**
     * What a punishment group does; two groups with the same rule count alike.
     *
     * @param window how many seconds a flag counts
     * @param each whether the flags of each check count by themselves, else those of all checks together
     * @param minimumChecks how many different checks the flags a step counts have to come from
     * @param checks whether each check named here is in the group
     * @param entries the group of punishments.yml that holds the checks not named here, or null
     * @param nameVersion the version of the check names {@code entries} are written in
     */
    public record Rule(
            int window,
            boolean each,
            int minimumChecks,
            List<Step> steps,
            Map<String, Boolean> checks,
            @Nullable PunishmentRules.Group entries,
            int nameVersion) {

        /** Whether the group counts a flag of {@code check}, whose exact cloud check, if any, is {@code cloudCheck}. */
        boolean holds(Check check, @Nullable String cloudCheck) {
            if (cloudCheck != null) {
                Boolean named = checks.get(cloudKey(cloudCheck));
                if (named != null) return named;
            }
            String name = check.getLatestName();
            Boolean named = name == null ? null : checks.get(name);
            if (named != null) return named;
            return entries != null
                    && entries.holds(
                            PunishmentManager.lowerCase(check.nameIn(nameVersion)),
                            PunishmentManager.lowerCase(check.getAlternativeName()),
                            PunishmentManager.lowerCase(cloudCheck));
        }

        /** Whether the exact cloud check {@code cloudCheck} is in the group by its own name. */
        boolean names(String cloudCheck) {
            Boolean named = checks.get(cloudKey(cloudCheck));
            if (named != null) return named;
            return entries != null && entries.namesCloudCheck(PunishmentManager.lowerCase(cloudCheck));
        }

        /** Whether the group holds {@code check} for flags no exact cloud check is behind. */
        public boolean holds(CheckCatalog.Entry check) {
            Boolean named = checks.get(check.name());
            if (named != null) return named;
            return entries != null && CheckNameAudit.holds(entries.selectors(), check, nameVersion);
        }

        /** Whether some cloud check is in the group by its own name. */
        boolean namesCloudChecks() {
            for (Map.Entry<String, Boolean> check : checks.entrySet())
                if (check.getValue() && check.getKey().startsWith(CLOUD)) return true;
            return entries != null && entries.holdsExactCloudChecks();
        }
    }

    /** A console command that runs at {@code at} flags and again every {@code every} more, 0 for once in a window. */
    public record Step(int at, int every, String command, boolean bans) {
        /** One that runs {@code command} as punishments.yml has it, which says itself whether it bans. */
        public static Step of(int at, int every, String command) {
            BanCommand ban = BanCommand.parse(command);
            return new Step(at, every, ban.command(), ban.ban());
        }
    }

    /** What an alert calls an exact cloud check, and its words; a null part stays what the service calls it. */
    public record CloudText(@Nullable String name, @Nullable String description) {
        public static final CloudText NONE = new CloudText(null, null);
    }

    private static final String CLOUD = "c:";
    /** The keys of cloud checks whose names spell another, by the key the name spells. */
    private static final Map<String, String> TOLD_KEYS = new ConcurrentHashMap<>();

    private static final int MAX_TOLD_KEYS = 100;

    /** How a managed config names the cloud check the service shows as {@code name}, whatever its case. */
    public static String cloudKey(String name) {
        String spelled = spelled(name);
        return TOLD_KEYS.isEmpty() ? spelled : TOLD_KEYS.getOrDefault(spelled, spelled);
    }

    /** Takes {@code key} as what the service told a config names its check {@code name} by; null for what it spells. */
    public static void tellCloudKey(String name, @Nullable String key) {
        String spelled = spelled(name);
        String told = key == null ? spelled : key.toLowerCase(Locale.ROOT);
        if (told.equals(spelled)) TOLD_KEYS.remove(spelled);
        else if (TOLD_KEYS.size() < MAX_TOLD_KEYS) TOLD_KEYS.put(spelled, told);
    }

    private static String spelled(String name) {
        return CLOUD + name.replace(" ", "").toLowerCase(Locale.ROOT);
    }

    /** The punishments a managed config gives the server that runs {@code config}; null when its files alone decide. */
    public static @Nullable ManagedPunishments of(ConfigManager config) {
        return config instanceof ConfigManagerFileImpl files ? files.managedPunishments() : null;
    }

    /** The cloud checks a managed config turns off for the server that runs {@code config}, by {@link #cloudKey}. */
    static Set<String> cloudOff(ConfigManager config) {
        ManagedConfig managed = config instanceof ConfigManagerFileImpl files ? files.managed() : null;
        return managed == null ? Set.of() : managed.cloudOff();
    }

    /** Whether {@code check} runs though no group holds it. */
    boolean holds(Check check) {
        String name = check.getLatestName();
        return name != null && (held == null || held.contains(name) || levels.of(check, null) != null);
    }

    /**
     * Which checks alert by their own flags.
     *
     * @param checks the level of each such check of the server
     * @param cloud what sets an exact cloud check apart from its category
     * @param categories what a cloud flag alerts by its category, for what {@code cloud} leaves out
     */
    public record AlertLevels(Map<String, AlertLevel> checks, Map<String, OwnLevel> cloud, Categories categories) {

        public boolean none() {
            return checks.isEmpty() && cloud.isEmpty();
        }

        /** Whether some flag alerts by {@code level}, which one did under {@code before}. */
        boolean gives(AlertLevel level, AlertLevels before) {
            AlertLevel named = checks.get(level.check());
            if (named != null) return named.equals(level);
            OwnLevel own = cloud.get(level.check());
            return own != null
                    && categories.equals(before.categories)
                    && own.over(level.check(), level).equals(level);
        }

        /** The level a flag alerts by, or null when the groups of punishments.yml say what it alerts. */
        @Nullable
        AlertLevel of(Check check, @Nullable String cloudCheck) {
            if (cloudCheck != null && check instanceof CloudFlagCheck && !cloud.isEmpty()) {
                String key = cloudKey(cloudCheck);
                OwnLevel own = cloud.get(key);
                if (own != null) return own.over(key, categories.level(check, cloudCheck));
            }
            String name = check.getLatestName();
            return name == null ? null : checks.get(name);
        }

        /** The keys of the messages some level alerts with. */
        Set<String> formats() {
            Set<String> formats = new HashSet<>();
            for (AlertLevel level : checks.values()) formats.add(level.format());
            for (OwnLevel level : cloud.values()) if (level.format() != null) formats.add(level.format());
            for (PunishmentRules.Group group : categories.groups()) {
                for (PunishmentRules.Command command : group.commands()) {
                    String key = PunishmentRules.alertKey(command.command());
                    if (key != null) formats.add(key);
                }
            }
            return formats;
        }
    }

    /**
     * What is set of when a check alerts; a null part stays what it is without.
     *
     * @param alertAt and {@code alertEvery}: when staff hear of it, and the other servers of the proxy with them
     */
    public record OwnLevel(
            @Nullable Integer alertAt,
            @Nullable Integer alertEvery,
            @Nullable Integer discordAt,
            @Nullable Integer discordEvery,
            @Nullable Integer window,
            @Nullable Boolean history,
            @Nullable String format) {

        /** {@code level} for {@code check} with what is set here in place of its own. */
        public AlertLevel over(String check, AlertLevel level) {
            Every alert = over(level.alert(), alertAt, alertEvery);
            return new AlertLevel(
                    check,
                    window != null ? window : level.window(),
                    alert,
                    over(level.discord(), discordAt, discordEvery),
                    alertAt != null || alertEvery != null ? alert : level.proxy(),
                    history == null ? level.log() : history ? Every.FLAG : Every.NEVER,
                    history == null || history,
                    format != null ? format : level.format());
        }

        private static Every over(Every every, @Nullable Integer at, @Nullable Integer again) {
            if (at == null && again == null) return every;
            // A check that never alerted has no repeat of its own.
            int repeat = again != null ? again : every.never() ? 1 : every.every();
            return new Every(at != null ? at : every.at(), repeat);
        }
    }

    /** The groups that say what a cloud flag alerts where nothing sets its check apart, and their name version. */
    public record Categories(List<PunishmentRules.Group> groups, int nameVersion) {
        AlertLevel level(Check category, String cloudCheck) {
            String name = PunishmentManager.lowerCase(category.nameIn(nameVersion));
            String altName = PunishmentManager.lowerCase(category.getAlternativeName());
            String exact = PunishmentManager.lowerCase(cloudCheck);
            return FirstAlerts.of(cloudKey(cloudCheck), groups, group -> group.holds(name, altName, exact))
                    .level();
        }
    }
}
