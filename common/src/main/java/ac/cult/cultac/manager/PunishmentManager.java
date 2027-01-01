package ac.cult.cultac.manager;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.Feeds;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.cloud.CloudModule;
import ac.cult.cultac.manager.AlertManagerImpl.Recipients;
import ac.cult.cultac.manager.ManagedPunishments.AlertLevels;
import ac.cult.cultac.manager.ManagedPunishments.CloudText;
import ac.cult.cultac.manager.PunishmentLedger.GroupState;
import ac.cult.cultac.manager.PunishmentLedger.NamedGroup;
import ac.cult.cultac.manager.ViolationWindow.Toward;
import ac.cult.cultac.manager.alerts.AlertSubject;
import ac.cult.cultac.manager.config.EnglishDefaults;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.routing.NetSettings;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import ac.grim.grimac.api.AbstractCheck;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.config.ConfigReloadable;
import ac.grim.grimac.api.event.events.CommandExecuteEvent;
import io.netty.channel.Channel;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.function.ObjIntConsumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

public class PunishmentManager implements ConfigReloadable {
    private static final CommandExecuteEvent.Channel COMMAND_CHANNEL =
            CultAPI.INSTANCE.getEventBus().get(CommandExecuteEvent.class);
    /** The most categories an alert line shows. */
    private static final int SHOWN_CATEGORIES = 4;

    private static final Pattern PLACEHOLDER = Pattern.compile("%[a-zA-Z0-9_]+%");
    /** The placeholders of a ban command that are known of a player who left. */
    private static final Set<String> AWAY = Set.of(
            "%player%",
            "%uuid%",
            "%group_flags%",
            "%check_name%",
            "%experimental%",
            "%vl%",
            "%description%",
            "%stable_key%",
            "%categories%",
            "%verbose%");
    /** How often a ban of a player who is online nowhere is tried, {@link #BAN_AGAIN_TICKS} apart. */
    static final int BAN_ATTEMPTS = 10;

    private static final long BAN_AGAIN_TICKS = 30 * 20;
    /** How long a ban waits between two looks at whether the server its player is on can run it. */
    private static final long BAN_WAIT_TICKS = 5 * 20;
    /** The bans that wait for another try. */
    private static final Set<Ban> AGAIN = ConcurrentHashMap.newKeySet();
    /** The bans on their way to a server or waiting for one: a player has each command there once. */
    private static final Set<Underway> UNDERWAY = ConcurrentHashMap.newKeySet();

    private record Underway(UUID player, String command) {}

    /** How many configs this instance loaded. */
    private static final AtomicInteger CONFIGS = new AtomicInteger();

    private final CultPlayer player;
    private final LongSupplier clock;
    private final PunishmentLedger ledger;
    private final List<PunishGroup> groups = new ArrayList<>();
    /** Groups allowed to run commands. A reload that keeps a group's counts keeps its state too. */
    private volatile Set<GroupState> loaded = Set.of();
    private volatile @Nullable UUID ledgerId;
    private volatile boolean released;
    // config.yml's skip-unheld-checks as the last reload applied it.
    private boolean skipsUnheld;
    private String experimentalSymbol = "*";
    private String alertString;
    private boolean testMode;
    private String proxyAlertString = "";
    // The message of each [alert] and [alert:<key>] the groups run, by command. It is this connection's own: a group's
    // counts may outlast the messages they started with.
    private final Map<String, String> alertFormats = new HashMap<>();
    // The checks a managed config lets alert by their own flags, or null.
    private volatile @Nullable AlertLevels levels;
    // What a managed config calls exact cloud checks.
    private Map<String, CloudText> cloudTexts = Map.of();
    private Set<String> cloudOff = Set.of();
    private boolean goesByCloudChecks;

    public PunishmentManager(CultPlayer player) {
        this(player, System::currentTimeMillis, PunishmentLedger.INSTANCE);
    }

    /**
     * @param clock the wall clock in milliseconds that ages the groups' flags
     * @param ledger the state the player's connections share
     */
    PunishmentManager(CultPlayer player, LongSupplier clock, PunishmentLedger ledger) {
        this.player = player;
        this.clock = clock;
        this.ledger = ledger;
    }

    /** Drops the punishment state kept for players who left, for a reload of {@code config} that starts all over. */
    public static void forgetPlayersWhoLeft(ConfigManager config) {
        PunishmentLedger.INSTANCE.clear(namedGroups(config));
    }

    /**
     * Prepares a reload that keeps every player's counts, before any player can load {@code config}: each group that is
     * the same in it keeps the flags, used commands and waiting commands of every player, connected or not, and a new or
     * changed one starts empty. Each connection takes the groups with {@link #reloadKeepingCounts}.
     */
    public static void keepCounts(ConfigManager config) {
        PunishmentLedger.INSTANCE.change(namedGroups(config));
    }

    /** Takes back the {@link #keepCounts} that replaced {@code config}; each connection reloads as after that. */
    public static void undoKeepCounts(ConfigManager config) {
        PunishmentLedger.INSTANCE.undo(namedGroups(config));
    }

    static List<NamedGroup> namedGroups(ConfigManager config) {
        ManagedPunishments managed = ManagedPunishments.of(config);
        List<?> punish = written(config, managed);
        int nameVersion = CheckNames.version(config, CheckNames.PUNISHMENTS_KEY);
        List<PunishmentRules.Group> rules =
                PunishmentRules.parse(punish, nameVersion).groups();
        return namedGroups(writtenGroups(config), punish, rules, nameVersion, managed);
    }

    /** The groups of punishments.yml as its file has them, none where a managed config runs in their place. */
    private static List<?> written(ConfigManager config, @Nullable ManagedPunishments managed) {
        return managed == null || managed.files()
                ? config.getStringListElse("Punishments", new ArrayList<>())
                : List.of();
    }

    /** Every group a player's flags count in: those of punishments.yml, then what a managed config adds. */
    private static List<NamedGroup> namedGroups(
            List<Map.Entry<?, ?>> written,
            List<?> punish,
            List<PunishmentRules.Group> rules,
            int nameVersion,
            @Nullable ManagedPunishments managed) {
        List<NamedGroup> groups = new ArrayList<>();
        for (int g = 0; g < rules.size(); g++) {
            groups.add(new NamedGroup(
                    PunishGroup.writtenName(written, g, punish.get(g)),
                    nameVersion,
                    rules.get(g),
                    managed == null || !managed.changed().contains(g)));
        }
        if (managed == null) return groups;
        for (ManagedPunishments.Group group : managed.groups())
            groups.add(new NamedGroup(group.id(), CheckNames.LATEST, group.rule(), true));
        if (!managed.levels().none()) groups.add(new NamedGroup(null, CheckNames.LATEST, managed.levels(), true));
        return groups;
    }

    /** The groups by the names the file gives them; empty where it has only a list of them. */
    private static List<Map.Entry<?, ?>> writtenGroups(ConfigManager config) {
        return CheckNames.written(config, "Punishments") instanceof Map<?, ?> named
                ? new ArrayList<>(named.entrySet())
                : List.of();
    }

    /**
     * The state the groups count in: the first load of a connection joins the player's shared state, a later load
     * starts it over, or goes on in it when {@code keepCounts}.
     */
    private List<GroupState> counted(List<NamedGroup> named, List<GroupState> fresh, boolean keepCounts) {
        UUID id = player.getUniqueId();
        if (id == null || released) return fresh;
        if (ledgerId == null) {
            ledgerId = id;
            return ledger.attach(id, this, named, fresh, clock.getAsLong());
        }
        return keepCounts ? ledger.keep(id, this, named, fresh) : ledger.restart(id, this, named, fresh);
    }

    /** Ends this connection's share of the player's punishment state. */
    public void release() {
        if (released) return;
        released = true;
        if (left()) {
            CloudModule.left(player);
            deliverWaiting();
        }
        if (ledgerId != null) ledger.detach(ledgerId, this, clock.getAsLong());
    }

    @Override
    public void reload(ConfigManager config) {
        reload(config, false);
    }

    /** {@link #reload} after a {@link #keepCounts}: each group that stayed the same goes on counting where it was. */
    public void reloadKeepingCounts(ConfigManager config) {
        reload(config, true);
    }

    private void reload(ConfigManager config, boolean keepCounts) {
        ManagedPunishments managed = ManagedPunishments.of(config);
        List<?> punish = written(config, managed);
        experimentalSymbol = config.getStringElse("experimental-symbol", "*");

        alertString = config.getStringElse("alerts-format", EnglishDefaults.string("messages", "alerts-format"));

        testMode = config.getBooleanElse("test-mode", false);

        proxyAlertString =
                config.getStringElse("alerts-format-proxy", EnglishDefaults.string("messages", "alerts-format-proxy"));

        // The groups name checks as the name version of punishments.yml has them.
        int nameVersion = CheckNames.version(config, CheckNames.PUNISHMENTS_KEY);
        PunishmentRules rules = PunishmentRules.parse(punish, nameVersion);
        groups.clear();
        alertFormats.clear();
        levels = managed == null || managed.levels().none() ? null : managed.levels();
        cloudTexts = managed == null ? Map.of() : managed.texts();
        cloudOff = ManagedPunishments.cloudOff(config);
        goesByCloudChecks = managed != null && managed.cloudChecks()
                || rules.groups().stream().anyMatch(PunishmentRules.Group::holdsExactCloudChecks);

        AbstractCheck[] known = player.getChecks().toArray(new AbstractCheck[0]);
        // Each check is set once, after the groups are read: a held check's handlers keep running through the reload.
        boolean[] held = new boolean[known.length];
        boolean read = false;
        try {
            String[] names = new String[known.length];
            String[] alternativeNames = new String[known.length];
            for (int i = 0; i < known.length; i++) {
                names[i] = lowerCase(
                        known[i] instanceof Check check ? check.nameIn(nameVersion) : known[i].getCheckName());
                alternativeNames[i] = lowerCase(known[i].getAlternativeName());
            }
            List<CloudFlagCheck> cloudCategories = new ArrayList<>();
            for (AbstractCheck check : known) {
                if (check instanceof CloudFlagCheck category) cloudCategories.add(category);
            }
            List<GroupState> fresh = new ArrayList<>();
            List<Set<AbstractCheck>> matches = new ArrayList<>();
            for (PunishmentRules.Group rule : rules.groups()) {
                Set<AbstractCheck> checks = new HashSet<>();
                boolean includesAlertsOnly = false;
                for (int i = 0; i < known.length; i++) {
                    if (rule.holds(names[i], alternativeNames[i])) {
                        checks.add(known[i]);
                        held[i] = true;
                        includesAlertsOnly |= alertsOnly(known[i]);
                    }
                }
                if (rule.holdsExactCloudChecks()) {
                    // Only the service knows which category a cloud check flags under, and it may be any of them.
                    for (int i = 0; i < known.length; i++) held[i] |= known[i] instanceof CloudFlagCheck;
                    includesAlertsOnly = true;
                }
                matches.add(checks);
                List<ParsedCommand> parsed = new ArrayList<>();
                for (PunishmentRules.Command command : rule.commands()) {
                    parsed.add(new ParsedCommand(command.threshold(), command.interval(), command.command()));
                    String alertFormat = alertFormat(config, command.command());
                    if (alertFormat != null) alertFormats.put(command.command(), alertFormat);
                }
                fresh.add(GroupState.create(parsed, rule.removeViolationsAfter() * 1000, includesAlertsOnly));
            }
            if (managed != null) {
                for (ManagedPunishments.Group group : managed.groups()) fresh.add(ManagedGroup.state(group.rule()));
                if (levels != null) fresh.add(GroupState.eachCheck());
            }
            List<Map.Entry<?, ?>> written = writtenGroups(config);
            List<GroupState> states =
                    counted(namedGroups(written, punish, rules.groups(), nameVersion, managed), fresh, keepCounts);
            if (managed != null) {
                if (levels != null) {
                    groups.add(new LevelGroup(levels, states.getLast(), known));
                    alertFormats.put("[alert]", alertString);
                    for (String format : levels.formats()) {
                        String action = LevelGroup.alert(format);
                        alertFormats.put(action, alertFormat(config, action));
                    }
                }
                for (int i = 0; i < known.length; i++)
                    held[i] |= known[i] instanceof Check check && managed.holds(check);
            }
            for (int g = 0; g < rules.groups().size(); g++) {
                String groupName = PunishGroup.name(written, g, punish.get(g));
                if (managed != null) groupName = managed.titles().getOrDefault(g, groupName);
                boolean punishes = managed == null || !managed.changed().contains(g);
                PunishmentRules.Group rule = rules.groups().get(g);
                Set<AbstractCheck> checks = matches.get(g);
                GroupState state = states.get(g);
                if (state.notifications() != null) {
                    groups.add(new PunishGroup(
                            rule,
                            nameVersion,
                            new HashSet<>(checks),
                            cloudCategories,
                            state.notifications(),
                            groupName,
                            levels,
                            punishes));
                }
                List<CloudFlagCheck> categories = cloudCategories;
                if (state.runsConsoleCommands()) {
                    checks.removeIf(PunishmentManager::alertsOnly);
                    categories = cloudCategories.stream()
                            .filter(category -> !alertsOnly(category))
                            .toList();
                }
                groups.add(new PunishGroup(rule, nameVersion, checks, categories, state, groupName, levels, punishes));
                if (managed != null)
                    addManaged(
                            managed,
                            g,
                            known,
                            held,
                            cloudCategories,
                            states,
                            rules.groups().size());
            }
            if (managed != null)
                addManaged(
                        managed,
                        -1,
                        known,
                        held,
                        cloudCategories,
                        states,
                        rules.groups().size());
            for (int i = 0; i < known.length; i++) {
                if (PunishmentRules.holds(rules.unreadGroupSelectors(), names[i], alternativeNames[i], nameVersion))
                    held[i] = true;
            }
            read = true;
            loaded = groups.stream()
                    .filter(group -> group.punishes)
                    .map(PunishGroup::commandGroup)
                    .collect(Collectors.toUnmodifiableSet());
        } finally {
            // While some group cannot be read no check stops for want of one.
            if (!read) Arrays.fill(held, false);
            boolean readAll = read && rules.failure() == null;
            hold(known, held, readAll && config.getBooleanElse(Check.SKIP_UNHELD_KEY, false));
        }
        if (rules.failure() != null) {
            LogUtil.error("Error while loading punishments.yml! This is likely your fault!", rules.failure());
        }
    }

    /** Adds the managed groups that stand behind the group of punishments.yml at {@code after}, -1 for its end. */
    private void addManaged(
            ManagedPunishments managed,
            int after,
            AbstractCheck[] known,
            boolean[] held,
            List<CloudFlagCheck> cloudCategories,
            List<GroupState> states,
            int first) {
        List<CloudFlagCheck> categories = cloudCategories.stream()
                .filter(category -> !alertsOnly(category))
                .toList();
        for (int m = 0; m < managed.groups().size(); m++) {
            ManagedPunishments.Group group = managed.groups().get(m);
            if (group.after() != after) continue;
            Set<AbstractCheck> checks = new HashSet<>();
            for (int i = 0; i < known.length; i++) {
                if (!(known[i] instanceof Check check) || alertsOnly(check)) continue;
                boolean cloud = check instanceof CloudFlagCheck && group.rule().namesCloudChecks();
                if (group.rule().holds(check, null)) checks.add(check);
                held[i] |= cloud || checks.contains(check);
            }
            groups.add(new ManagedGroup(group, checks, categories, states.get(first + m)));
        }
    }

    private static boolean alertsOnly(AbstractCheck check) {
        return check instanceof CloudFlagCheck cloud && cloud.alertsOnly();
    }

    /**
     * Sets each check's hold and {@value Check#SKIP_UNHELD_KEY} together. While the key is on the dispatch loops ask
     * each check whether it runs, so the flag is raised before any check stops and lowered after every check resumes.
     */
    private void hold(AbstractCheck[] known, boolean[] held, boolean skip) {
        if (skip && !skipsUnheld) player.checkManager.skipUnheld(true);
        Set<Class<?>> heldTypes = new HashSet<>();
        for (int i = 0; i < known.length; i++) {
            if (held[i]) heldTypes.add(known[i].getClass());
        }
        for (int i = 0; i < known.length; i++) {
            if (known[i] instanceof Check check) check.hold(held[i], skip, feedsHeld(check, heldTypes));
            else known[i].setEnabled(held[i]);
        }
        if (!skip && skipsUnheld) player.checkManager.skipUnheld(false);
        skipsUnheld = skip;
    }

    /** Whether a group holds a check {@code check} {@link Feeds}. */
    private static boolean feedsHeld(Check check, Set<Class<?>> heldTypes) {
        Feeds feeds = check.getClass().getAnnotation(Feeds.class);
        if (feeds == null) return false;
        for (Class<? extends Check> fed : feeds.value()) {
            if (heldTypes.contains(fed)) return true;
        }
        return false;
    }

    /** What {@code command} alerts with: {@code alerts-format}, or the message an {@code [alert:<key>]} names. */
    private @Nullable String alertFormat(ConfigManager config, String command) {
        if (command.equals("[alert]")) return alertString;
        String key = PunishmentRules.alertKey(command);
        if (key == null) return null;
        String named = namedAlertFormat(config, key);
        return named != null ? named : alertString;
    }

    /** The message {@code key} names, or null when it names none or a blank one. */
    static @Nullable String namedAlertFormat(ConfigManager config, String key) {
        if (key.isEmpty()) return null;
        String format;
        try {
            format = config.getStringElse(key, EnglishDefaults.stringOrNull("messages", key));
        } catch (RuntimeException notText) {
            return null;
        }
        return format == null || format.isBlank() ? null : format;
    }

    /**
     * One warning per group and key for each {@code [alert:<key>]} whose key names no message; such an alert sends
     * {@code alerts-format}.
     */
    public static List<String> unknownAlertFormats(ConfigManager config) {
        List<String> warnings = new ArrayList<>();
        List<?> punish = written(config, ManagedPunishments.of(config));
        int nameVersion = CheckNames.version(config, CheckNames.PUNISHMENTS_KEY);
        for (PunishmentRules.Group group :
                PunishmentRules.parse(punish, nameVersion).groups()) {
            Set<String> warned = new HashSet<>();
            for (PunishmentRules.Command command : group.commands()) {
                String key = PunishmentRules.alertKey(command.command());
                if (key == null || namedAlertFormat(config, key) != null || !warned.add(key)) continue;
                warnings.add("punishments.yml: the group with checks " + group.selectors() + " runs [alert:" + key
                        + "], but no message is named '" + key + "'; it sends alerts-format instead");
            }
        }
        return warnings;
    }

    static @Nullable String lowerCase(@Nullable String name) {
        return name == null ? null : name.toLowerCase(Locale.ROOT);
    }

    /**
     * {@code original} with its placeholders filled, client values and {@code verbose} as text for {@link
     * MessageUtil#miniMessage} when {@code asText}; {@code verbose} is rendered only for a %verbose% in it.
     */
    private String replaceAlertPlaceholders(
            PunishGroup group,
            ParsedCommand command,
            int vl,
            Check check,
            @Nullable String cloudCheck,
            Supplier<String> verbose,
            boolean asText) {
        String original = command.alert
                ? alertFormats.get(command.command)
                : command.command.replace("[alert]", alertString).replace("[proxy]", proxyAlertString);
        if (original.contains("%group_flags%"))
            original = original.replace("%group_flags%", groupFlags(group, !command.builtin(), asText));
        CloudText named = named(cloudCheck);
        String filled = original.replace(
                        "%check_name%", cloudCheck == null ? check.getDisplayName() : written(cloudCheck, asText))
                .replace("%experimental%", check.isExperimental() ? experimentalSymbol : "")
                .replace("%vl%", Integer.toString(vl))
                .replace("%description%", named.description() != null ? named.description() : check.getDescription())
                .replace("%stable_key%", check.getStableKey());
        String replaced = asText
                ? MessageUtil.replacePlaceholdersForMiniMessage(player, filled)
                : MessageUtil.replacePlaceholders(player, filled);
        if (replaced.contains("%categories%")) replaced = replaced.replace("%categories%", categories(check, asText));
        if (!replaced.contains("%verbose%")) return replaced;
        String text = safeGet(verbose);
        return replaced.replace("%verbose%", asText ? MessageUtil.plainText(text) : MessageUtil.miniMessageSafe(text));
    }

    /**
     * {@code template}, the server's ban command, for a ban the cloud service sends for {@code group}, its name for the
     * checks behind it: filled as in a punishment group whose one flag is of a check of that name.
     */
    public String cloudBan(String template, String group, Check check) {
        return MessageUtil.replacePlaceholders(
                player, cloudBan(template, group, check.getDescription(), check.getStableKey()));
    }

    private static String cloudBan(String template, String group, String description, String stableKey) {
        String name = MessageUtil.miniMessageSafe(group.replace("%", ""));
        return template.replace("%group_flags%", name + " x1")
                .replace("%check_name%", name)
                .replace("%experimental%", "")
                .replace("%vl%", "1")
                .replace("%description%", description)
                .replace("%stable_key%", stableKey)
                .replace("%categories%", "")
                .replace("%verbose%", "");
    }

    /** {@link #cloudBan(String, String, Check)} for a player who left; {@code template} {@link #runsAway}. */
    public static String cloudBan(
            String template, String group, String description, String stableKey, String name, UUID player) {
        return cloudBan(template, group, description, stableKey)
                .replace("%uuid%", player.toString())
                .replace("%player%", name);
    }

    /** Whether the ban command {@code template} asks no more of its player than their name and id. */
    public static boolean runsAway(String template) {
        return PLACEHOLDER.matcher(template).results().allMatch(found -> AWAY.contains(found.group()));
    }

    /** What a managed config calls {@code cloudCheck}, an exact cloud check or null. */
    private CloudText named(@Nullable String cloudCheck) {
        return cloudCheck == null || cloudTexts.isEmpty()
                ? CloudText.NONE
                : cloudTexts.getOrDefault(ManagedPunishments.cloudKey(cloudCheck), CloudText.NONE);
    }

    /** What alerts call {@code cloudCheck}, an exact cloud check or null. */
    private @Nullable String alertName(@Nullable String cloudCheck) {
        String name = named(cloudCheck).name();
        return name != null ? name : cloudCheck;
    }

    /** What a message calls an exact cloud check, as text for {@link MessageUtil#miniMessage} when {@code asText}. */
    private String written(String cloudCheck, boolean asText) {
        String name = named(cloudCheck).name();
        if (name != null) return name;
        return asText ? MessageUtil.plainText(cloudCheck) : MessageUtil.miniMessageSafe(cloudCheck);
    }

    /**
     * The categories a cloud flag of {@code check} names, as {@code " (Triggerbot, AimAssist)"}: the first {@value
     * #SHOWN_CATEGORIES}, then how many more, which {@code asText} shows on hover. Empty when it names none.
     */
    private static String categories(Check check, boolean asText) {
        List<String> all = check instanceof CloudFlagCheck cloud ? cloud.categories() : List.of();
        if (all.isEmpty()) return "";
        UnaryOperator<String> written = asText ? MessageUtil::plainText : MessageUtil::miniMessageSafe;
        int shown = Math.min(all.size(), SHOWN_CATEGORIES);
        StringBuilder text = new StringBuilder(" (").append(written.apply(String.join(", ", all.subList(0, shown))));
        if (shown < all.size()) {
            String more = "+" + (all.size() - shown) + " more";
            text.append(", ");
            if (asText) {
                String rest = written.apply(String.join("\n", all.subList(shown, all.size())));
                text.append("<hover:show_text:\"&f").append(rest).append("\">").append(more).append("</hover>");
            } else {
                text.append(more);
            }
        }
        return text.append(')').toString();
    }

    /**
     * The flags in {@code group}'s window that count toward a console command, or toward a built-in action, as {@code
     * <check> x<count>} by check display name, or by the name of an exact cloud check, most flags first, joined by ", ".
     * A check the group does not hold shows by its stable key.
     */
    private String groupFlags(PunishGroup group, boolean console, boolean asText) {
        Map<String, Integer> byKey = new HashMap<>();
        synchronized (group.violations) {
            group.forEachCount(console, byKey::put);
        }
        Map<String, Integer> counts = new HashMap<>();
        for (Map.Entry<String, Integer> entry : byKey.entrySet()) {
            String cloudCheck = FlagKey.cloudCheck(entry.getKey());
            Check check = cloudCheck != null ? null : heldCheck(group, entry.getKey(), null);
            String name = check != null ? check.getDisplayName() : entry.getKey();
            counts.merge(cloudCheck != null ? written(cloudCheck, asText) : name, entry.getValue(), Integer::sum);
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        StringJoiner joined = new StringJoiner(", ");
        for (Map.Entry<String, Integer> entry : sorted) joined.add(entry.getKey() + " x" + entry.getValue());
        return joined.toString();
    }

    public boolean handleAlert(CultPlayer player, String verbose, Check check) {
        String value = verbose == null ? "" : verbose;
        return handleAlert(player, () -> value, check);
    }

    public boolean handleAlert(CultPlayer player, Supplier<String> verbose, Check check) {
        return handleAlert(player, verbose, verbose, check);
    }

    /**
     * Runs the commands a flag of {@code check} makes due. Alerts, webhooks, proxy forwards and console commands show
     * {@code verbose}; a [log] row stores {@code logVerbose}. Each is rendered only for a command that uses it, since
     * verbose that shows a Cult Log identifier builds the log when it is rendered.
     */
    public boolean handleAlert(CultPlayer player, Supplier<String> verbose, Supplier<String> logVerbose, Check check) {
        return handleAlert(player, verbose, logVerbose, check, null);
    }

    /**
     * {@link #handleAlert(CultPlayer, Supplier, Supplier, Check)} for a flag the cloud service raised: alerts, webhooks,
     * commands and ban reports name the exact cloud check behind it. A [log] row stays one of {@code check}'s.
     */
    public boolean handleAlert(
            CultPlayer player,
            Supplier<String> verbose,
            Supplier<String> logVerbose,
            Check check,
            @Nullable CloudCause cloud) {
        String cloudCheck = CloudCause.check(cloud);
        boolean sentDebug = false;

        // Check commands
        for (PunishGroup listed : groups) {
            Toward toward = listed.toward(check, cloud);
            if (toward != null) {
                PunishGroup group = listed.counting(check, cloudCheck);
                final int vl;
                final int actionFlags;
                final int commandFlags;
                synchronized (group.violations) {
                    vl = getViolations(group, check, cloudCheck);
                    actionFlags = group.violations.size(false);
                    commandFlags = group.commandFlags();
                }
                for (ParsedCommand command : group.commands) {
                    if (!toward.counts(!command.builtin())) continue;
                    @Nullable Recipients verboseListeners = null;
                    // Verbose that prints all flags: /cult verbose subscribers get EVERY flag, not just thresholded
                    // alerts. The verbose string is only rendered (safeGet) when there are listeners, so the flag
                    // path stays lazy when nobody is subscribed.
                    if (command.alert && CultAPI.INSTANCE.getAlertManager().hasVerboseListeners(player)) {
                        sentDebug = true;
                        try {
                            String listenerCmd =
                                    replaceAlertPlaceholders(group, command, vl, check, cloudCheck, verbose, true);
                            verboseListeners = CultAPI.INSTANCE
                                    .getAlertManager()
                                    .sendVerbose(
                                            player,
                                            CheckNameLink.link(
                                                    MessageUtil.miniMessage(listenerCmd), check, alertName(cloudCheck)),
                                            null);
                        } catch (RuntimeException | LinkageError e) {
                            logDeliveryFailure(command, check, e);
                        }
                    }
                    if (due(player, group, command, command.builtin() ? actionFlags : commandFlags)) {
                        Supplier<String> text = command.command.equals("[log]") ? logVerbose : verbose;
                        Supplier<String> shown = () -> safeGet(text);
                        if (withheld(player, command)) {
                            if (command.interval == 0) holdBack(group, command);
                            continue;
                        }
                        if (command.interval == 0 && !claim(group, command)) continue;
                        boolean handedOver = command.interval > 0;
                        boolean builtin = command.builtin();
                        // Only console commands can reach a backend's CommandExecuteEvent listeners;
                        // the built-in actions below are decided by this event alone.
                        // The configured line is for the event's listeners and a console command.
                        String cmd = null;
                        boolean canceled = false;
                        if (!builtin || !COMMAND_CHANNEL.isEmpty()) {
                            try {
                                cmd = replaceAlertPlaceholders(group, command, vl, check, cloudCheck, shown, false);
                                canceled = COMMAND_CHANNEL.fire(
                                        RuntimeEnvironment.outwardUser(player),
                                        RuntimeEnvironment.outwardCheck(check),
                                        shown,
                                        cmd);
                            } catch (RuntimeException | LinkageError e) {
                                if (!handedOver) unclaim(group, command);
                                logDeliveryFailure(command, check, e);
                                continue;
                            }
                        }
                        if (!handedOver && (canceled || builtin)) {
                            handedOver = true;
                            settle(group, command, null, true);
                        }
                        if (canceled) continue;

                        try {
                            switch (command.action()) {
                                case "[webhook]" ->
                                    CultAPI.INSTANCE
                                            .getDiscordManager()
                                            .sendAlert(
                                                    player,
                                                    safeGet(verbose),
                                                    cloudCheck != null ? alertName(cloudCheck) : check.getDisplayName(),
                                                    vl);
                                case "[log]" -> {
                                    // Binary flags already stored a row; avoid an extra legacy text row.
                                    if (!check.isLastFlagStoredBinaryVerbose()) {
                                        String verboseWithoutGl =
                                                safeGet(logVerbose).replaceAll(" /gl .*", "");
                                        CultAPI.INSTANCE
                                                .getDataStoreLifecycle()
                                                .liveWriteHooks()
                                                .recordFlagFromCheck(
                                                        player,
                                                        check,
                                                        check instanceof CloudFlagCheck
                                                                ? categoryViolations(group, check)
                                                                : vl,
                                                        verboseWithoutGl);
                                    }
                                }
                                // Every version of the receiving server reads the line as MiniMessage.
                                case "[proxy]" ->
                                    CultAPI.INSTANCE
                                            .getAlertManager()
                                            .forwardAlert(MessageUtil.relayed(
                                                    MessageUtil.miniMessage(replaceAlertPlaceholders(
                                                            group, command, vl, check, cloudCheck, shown, true))));
                                case "[alert]" -> {
                                    sentDebug = true;
                                    Component message = CheckNameLink.link(
                                            MessageUtil.miniMessage(replaceAlertPlaceholders(
                                                    group, command, vl, check, cloudCheck, shown, true)),
                                            check,
                                            alertName(cloudCheck));
                                    if (testMode) { // secret test mode
                                        if (verboseListeners == null
                                                || verboseListeners.players().contains(player.platformPlayer)) {
                                            player.sendMessage(message);
                                        }
                                    } else {
                                        CultAPI.INSTANCE.getAlertManager().sendAlert(player, message, verboseListeners);
                                    }
                                }
                                default -> {
                                    double violations = check.getViolations();
                                    // Only where the platform hands it on, such as to a backend plugin.
                                    String renderedVerbose = CultAPI.INSTANCE
                                                    .getPlatformServer()
                                                    .dispatchesVerbose(cmd, player.platformPlayer)
                                            ? safeGet(verbose)
                                            : "";
                                    handedOver = true;
                                    dispatch(
                                            group,
                                            command,
                                            new Delivery(
                                                    cmd, check.getStableKey(), cloudCheck, violations, renderedVerbose),
                                            check);
                                }
                            }
                        } catch (RuntimeException | LinkageError e) {
                            if (!handedOver) unclaim(group, command);
                            logDeliveryFailure(command, check, e);
                        }
                    }
                }
            }
        }

        return sentDebug;
    }

    /**
     * Runs the one-time console commands that wait for a server able to run them, such as a backend whose companion
     * was not ready yet, while the flags in the window still reach them. The bans of a player who left run on any
     * server that has their command. On the player's packet owner.
     */
    public void deliverWaiting() {
        for (PunishGroup listed : groups) {
            if (listed.punishes) for (PunishGroup group : listed.counting()) deliverWaiting(group);
        }
        for (Ban ban : AGAIN) if (ban.manager == this) runNow(ban);
    }

    private void runNow(Ban ban) {
        try {
            CultAPI.INSTANCE
                    .getScheduler()
                    .getGlobalRegionScheduler()
                    .run(CultAPI.INSTANCE.getGrimPlugin(), () -> again(ban, 1));
        } catch (RuntimeException | LinkageError e) {
            logDeliveryFailure(ban.command, ban.check, e);
        }
    }

    private void deliverWaiting(PunishGroup group) {
        long now = clock.getAsLong();
        for (ParsedCommand command : group.commands) {
            Delivery waiting;
            Check check;
            synchronized (group.violations) {
                waiting = command.waiting;
                if (waiting == null || command.claimed || command.executeCount > 0) continue;
                if (withheld(player, command)) {
                    command.withheldThrough = group.violations.added(true);
                    command.waiting = null;
                    continue;
                }
                group.violations.expire(now, group.removeViolationsAfter);
                check = heldCheck(group, waiting.checkKey(), waiting.cloudCheck());
                if (check == null
                        || group.violations.countAfter(command.withheldThrough, true) < command.threshold
                        || !fromEnoughChecks(group, command, null)) {
                    command.waiting = null;
                    continue;
                }
                command.claimed = true;
            }
            dispatch(group, command, waiting, check);
        }
    }

    /**
     * The flags in {@code group}'s window by the check it holds that raised them, by name and stable key; an exact cloud
     * check is named itself. A check the group no longer holds is left out.
     */
    static List<BanCause> causes(PunishGroup group) {
        Map<String, Integer> byKey = new HashMap<>();
        synchronized (group.violations) {
            group.forEachCount(true, byKey::put);
        }
        List<BanCause> causes = new ArrayList<>(byKey.size());
        for (Map.Entry<String, Integer> entry : byKey.entrySet()) {
            String checkKey = FlagKey.checkKey(entry.getKey());
            String cloudCheck = FlagKey.cloudCheck(entry.getKey());
            Check check = heldCheck(group, checkKey, cloudCheck);
            if (check == null) continue;
            causes.add(
                    new BanCause(cloudCheck != null ? cloudCheck : check.getCheckName(), checkKey, entry.getValue()));
        }
        return causes;
    }

    static @Nullable Check heldCheck(PunishGroup group, String checkKey, @Nullable String cloudCheck) {
        for (AbstractCheck held : cloudCheck == null ? group.checks : group.cloudCategories) {
            if (held instanceof Check check && check.getStableKey().equals(checkKey) && group.counts(check, cloudCheck))
                return check;
        }
        return null;
    }

    /** Whether punishments.yml commands other than the built-in actions are withheld for {@code player}. */
    private static boolean withheld(CultPlayer player, ParsedCommand command) {
        return (player.isPunishmentsPaused() || player.isImmune()) && !command.builtin();
    }

    /**
     * Whether {@code command} runs for the flag that brought what it counts in the group to {@code violationCount}. A
     * recurring command moves to its next boundary here; a one-time command counts only the flags after its window mark.
     * The flags that reach a command withheld for {@code player} are spent, also when they come from too few checks.
     */
    private static boolean due(CultPlayer player, PunishGroup group, ParsedCommand command, int violationCount) {
        synchronized (group.violations) {
            if (command.interval == 0) {
                if (command.executeCount > 0
                        || command.claimed
                        || group.violations.countAfter(command.withheldThrough, !command.builtin()) < command.threshold)
                    return false;
                if (fromEnoughChecks(group, command, null)) return true;
                if (withheld(player, command)) holdBack(group, command);
                return false;
            }
            long reached = group.reached(command, violationCount);
            if (reached < command.threshold) {
                // Interval commands re-arm after the active rolling count
                // cools below their threshold.
                command.nextBoundary = command.threshold;
                return false;
            }
            if (group.fellBack(command, violationCount)) {
                command.nextBoundary = command.threshold
                        + Math.ceilDiv(violationCount - command.threshold, command.interval) * command.interval;
            }
            command.executeCount++;
            if (reached < command.nextBoundary) return false;
            boolean enough = fromEnoughChecks(group, command, null);
            if (!enough && !withheld(player, command)) return false;
            command.nextBoundary = group.nextBoundary(command, reached);
            return enough;
        }
    }

    /**
     * Whether the flags that count toward {@code command}, with one more of {@code nextKey} unless null, come from as
     * many different checks as its group asks for; a built-in action never asks. The caller holds the window's lock.
     */
    private static boolean fromEnoughChecks(PunishGroup group, ParsedCommand command, @Nullable String nextKey) {
        if (group.minimumChecks <= 1 || command.builtin()) return true;
        Set<String> keys = group.violations.commandKeysAfter(command.withheldThrough);
        if (nextKey != null) keys.add(nextKey);
        return group.differentChecks(keys) >= group.minimumChecks;
    }

    /** Takes a due one-time command for this run; false when another run already took it. */
    private static boolean claim(PunishGroup group, ParsedCommand command) {
        synchronized (group.violations) {
            if (command.executeCount > 0 || command.claimed) return false;
            command.claimed = true;
            return true;
        }
    }

    /** Gives back a one-time command taken for a run that never reached the platform. */
    private static void unclaim(PunishGroup group, ParsedCommand command) {
        synchronized (group.violations) {
            command.claimed = false;
        }
    }

    /** A withheld one-time command stays unused; the flags that made it due no longer count toward it. */
    private static void holdBack(PunishGroup group, ParsedCommand command) {
        synchronized (group.violations) {
            command.withheldThrough = group.violations.added(true);
            command.waiting = null;
        }
    }

    /** Hands {@code delivery} to the platform on the thread its commands need. */
    private void dispatch(PunishGroup group, ParsedCommand command, Delivery delivery, Check check) {
        // A ban is caused by every check whose flags brought the group to it, as the window holds them now.
        List<BanCause> causes = command.bans ? causes(group) : List.of();
        int scheduled = CONFIGS.get();
        try {
            CultAPI.INSTANCE.getScheduler().getGlobalRegionScheduler().run(CultAPI.INSTANCE.getGrimPlugin(), () -> {
                // A released connection gets no reload, so its old groups stay loaded.
                if (!loaded.contains(group.commandGroup())
                        || released && scheduled != CONFIGS.get()
                        || withheldNow(command)) {
                    if (command.interval == 0) {
                        holdBack(group, command);
                        unclaim(group, command);
                    }
                    if (command.bans)
                        LogUtil.warn(
                                "A ban did not run: it is withheld now or the config changed: " + delivery.command());
                    return;
                }
                boolean delivered = true;
                try {
                    PlatformServer server = CultAPI.INSTANCE.getPlatformServer();
                    if (command.bans && server.routes(delivery.command())) {
                        if (!UNDERWAY.add(new Underway(player.getUniqueId(), command.command))) {
                            settle(group, command, delivery, true);
                        } else {
                            ban(
                                    new Ban(
                                            this,
                                            group,
                                            command,
                                            delivery,
                                            check,
                                            causes,
                                            new AtomicInteger(CONFIGS.get()),
                                            new AtomicInteger()),
                                    1);
                        }
                        return;
                    }
                    delivered = server.dispatchCommand(
                            server.getConsoleSender(),
                            delivery.command(),
                            player.platformPlayer,
                            check,
                            delivery.violations(),
                            delivery.verbose());
                    if (delivered && command.bans) {
                        CloudModule.banRan(player, check.getCheckName(), delivery.checkKey(), group.name, causes);
                    }
                } catch (RuntimeException | LinkageError e) {
                    logDeliveryFailure(command, check, e);
                }
                settle(group, command, delivery, delivered);
            });
        } catch (RuntimeException | LinkageError e) {
            settle(group, command, delivery, true);
            logDeliveryFailure(command, check, e);
        }
    }

    /** A ban on its way to a server, how many configs had been loaded when it was last due, and how often it waited. */
    private record Ban(
            PunishmentManager manager,
            PunishGroup group,
            ParsedCommand command,
            Delivery delivery,
            Check check,
            List<BanCause> causes,
            AtomicInteger configs,
            AtomicInteger waits) {}

    /**
     * Runs a ban on the server the platform picks. One that no server ran waits as long as its player is online, on
     * this instance or another; once they are on none it is tried again for a while. On the thread commands run on.
     */
    private void ban(Ban ban, int attempt) {
        try {
            route(ban, attempt);
        } catch (RuntimeException | LinkageError e) {
            end(ban, true);
            logDeliveryFailure(ban.command, ban.check, e);
        }
    }

    private void route(Ban ban, int attempt) {
        String line = ban.delivery.command();
        PlatformServer server = CultAPI.INSTANCE.getPlatformServer();
        if (!online() && NetworkModule.onlineElsewhere(player.getUniqueId())) {
            banAgain(ban, attempt, "they are online on another server");
            return;
        }
        if (!server.reaches(line, player.getUniqueId())) {
            banAgain(ban, attempt, "no server can take the command now");
            return;
        }
        CompletableFuture<CommandOutcome> ran = server.runCommand(
                server.getConsoleSender(),
                line,
                player.getUniqueId(),
                left() ? null : player.platformPlayer,
                ban.check,
                ban.delivery.violations(),
                ban.delivery.verbose());
        ran.whenComplete((outcome, failure) -> {
            if (failure != null) {
                logDeliveryFailure(ban.command, ban.check, failure);
            } else if (outcome.ok()) {
                LogUtil.info("Ran a ban (" + outcome.message() + "): " + line);
                CloudModule.banRan(
                        player, ban.check.getCheckName(), ban.delivery.checkKey(), ban.group.name, ban.causes);
            } else if (outcome.again()) {
                banAgain(ban, attempt, outcome.message());
                return;
            } else {
                LogUtil.warn("A ban did not run: " + outcome.message() + ": " + line);
            }
            end(ban, true);
        });
    }

    private void banAgain(Ban ban, int attempt, String why) {
        boolean waits = online() || NetworkModule.onlineElsewhere(player.getUniqueId());
        if (!waits && attempt == BAN_ATTEMPTS) {
            LogUtil.warn("A ban did not run: " + why + ": " + ban.delivery.command());
            end(ban, false);
            return;
        }
        int wait = ban.waits.incrementAndGet();
        if (wait == 1) {
            LogUtil.warn("A ban waits until a server can run it: " + why + ": " + ban.delivery.command());
        }
        AGAIN.add(ban);
        CultAPI.INSTANCE
                .getScheduler()
                .getGlobalRegionScheduler()
                .runDelayed(
                        CultAPI.INSTANCE.getGrimPlugin(),
                        () -> {
                            if (ban.waits.get() == wait) again(ban, waits ? attempt : attempt + 1);
                        },
                        waits ? BAN_WAIT_TICKS : BAN_AGAIN_TICKS);
    }

    /** Makes the {@code attempt} at a ban that waited, unless another try took it or it is held back by now. */
    private void again(Ban ban, int attempt) {
        if (!AGAIN.remove(ban)) return;
        CultPlayer now = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(player.getUniqueId());
        if (now != null && now.isPunishmentsUndecided()) {
            banAgain(ban, attempt, "the player's server is not known yet");
            return;
        }
        String held = heldBack(ban);
        if (held == null) {
            ban.configs.set(CONFIGS.get());
            ban(ban, attempt);
            return;
        }
        LogUtil.warn("A ban that waited did not run: " + held + ": " + ban.delivery.command());
        end(ban, false);
    }

    private void end(Ban ban, boolean delivered) {
        UNDERWAY.remove(new Underway(player.getUniqueId(), ban.command.command));
        settle(ban.group, ban.command, ban.delivery, delivered);
    }

    /** Whether the player is on this instance, on this connection or a later one. */
    private boolean online() {
        if (!left()) return true;
        var players = CultAPI.INSTANCE.getPlatformPlayerFactory();
        return players != null && players.getFromUUID(player.getUniqueId()) != null;
    }

    /** Why {@code ban}, which waited, must not be tried again; null when it may. */
    private @Nullable String heldBack(Ban ban) {
        if (ban.configs.get() != CONFIGS.get() && (left() || !loaded.contains(ban.group.commandGroup())))
            return "the config changed";
        return withheldNow(ban.command) ? "it is withheld now" : null;
    }

    /** A replacement connection has its own permissions and server. For an offline player consult their last server. */
    private boolean withheldNow(ParsedCommand command) {
        CultPlayer now = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(player.getUniqueId());
        if (now != null && now != player) return withheld(now, command);
        if (!left()) return withheld(player, command);
        AlertSubject last = AlertSubject.of(player);
        // A kick clears the connection's server before the ban of the same flag runs.
        String server = last.server() != null ? last.server() : player.lastServer();
        NetSettings.Value punish = NetworkModule.playerSetting(NetSettings.PUNISH, server);
        return punish == null || !punish.on() || player.isImmune();
    }

    /** A new config is loaded: a ban the one before made due is not tried again. */
    public static void configChanged() {
        CONFIGS.incrementAndGet();
    }

    /** CultAC stops here: names the bans that still waited for another try, which nothing runs any more. */
    public static void dropWaitingBans() {
        for (Ban ban : AGAIN) {
            if (AGAIN.remove(ban))
                LogUtil.warn("A ban that waited did not run: CultAC stopped or was updated: "
                        + ban.delivery.command());
        }
    }

    /** Whether the player's connection closed; one a plugin update takes over stays open. */
    private boolean left() {
        User user = player.user;
        return user != null && user.getChannel() instanceof Channel channel && !channel.isActive();
    }

    /**
     * A one-time command is used once it was handed to something that runs it, and waits for the next flag or a
     * ready server otherwise.
     */
    private void settle(PunishGroup group, ParsedCommand command, @Nullable Delivery delivery, boolean delivered) {
        if (command.interval > 0) {
            if (!delivered) {
                LogUtil.warn("Punishment command did not run: no server can run it now: " + delivery.command());
            }
            return;
        }
        boolean waitStarted;
        synchronized (group.violations) {
            command.claimed = false;
            if (delivered) {
                command.executeCount++;
                command.usedAt = clock.getAsLong();
                command.waiting = null;
                return;
            }
            waitStarted = command.waiting == null;
            command.waiting = delivery;
        }
        if (waitStarted) {
            LogUtil.warn("Punishment command waits for a server that can run it: " + delivery.command());
        }
    }

    /**
     * Whether committing {@code pending} more flags of {@code check} could make {@link #handleAlert} render a flag's
     * shown verbose: a verbose listener hears every flag an alerting group takes, and a command other than [log]
     * renders it once the group's violations reach it. Leans to true, since violations may expire before the flags
     * commit.
     */
    public boolean mayRenderVerbose(Check check, int pending) {
        return mayRenderVerbose(check, null, pending);
    }

    /** {@link #mayRenderVerbose(Check, int)} for flags the cloud service raised. */
    public boolean mayRenderVerbose(Check check, @Nullable CloudCause cloud, int pending) {
        String cloudCheck = CloudCause.check(cloud);
        boolean verboseListeners = CultAPI.INSTANCE.getAlertManager().hasVerboseListeners(player);
        long now = clock.getAsLong();
        for (PunishGroup listed : groups) {
            Toward toward = listed.toward(check, cloud);
            if (toward == null) continue;
            PunishGroup group = listed.counting(check, cloudCheck);
            synchronized (group.violations) {
                String key = key(group, check, cloudCheck);
                for (ParsedCommand command : group.commands) {
                    if (command.command.equals("[log]") || !toward.counts(!command.builtin())) continue;
                    if (verboseListeners && command.alert) return true;
                    int violationCount =
                            group.violations.countAfter(command.withheldThrough, !command.builtin()) + pending;
                    if ((command.interval == 0
                                    ? (command.executeCount == 0 || group.rearms(command, now))
                                            && !command.claimed
                                            && violationCount >= command.threshold
                                    : violationCount >= command.threshold
                                            && group.mayReach(command, violationCount, pending, now))
                            && fromEnoughChecks(group, command, key)) return true;
                }
            }
        }
        return false;
    }

    private static void logDeliveryFailure(ParsedCommand command, Check check, Throwable e) {
        LogUtil.error("Failed to run " + command.command + " for " + check.getCheckName(), e);
    }

    private static String safeGet(Supplier<String> supplier) {
        try {
            String value = supplier.get();
            return value == null ? "" : value;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    public void handleViolation(Check check) {
        handleViolation(check, null);
    }

    /**
     * Counts a flag of {@code check} in every group that takes it; {@code cloud} is what the cloud service told of it, or
     * null. The exact cloud check behind it counts as a check of its own.
     */
    public void handleViolation(Check check, @Nullable CloudCause cloud) {
        String cloudCheck = CloudCause.check(cloud);
        for (PunishGroup listed : groups) {
            Toward toward = listed.toward(check, cloud);
            if (toward != null) {
                PunishGroup group = listed.counting(check, cloudCheck);
                long currentTime = clock.getAsLong();
                synchronized (group.violations) {
                    group.rearm(currentTime);
                    group.violations.add(currentTime, key(group, check, cloudCheck), toward);
                    group.violations.expire(currentTime, group.removeViolationsAfter);
                }
            }
        }
    }

    /** Whether the flags of {@code check} are saved to the player's history at all. */
    public boolean savesFlags(Check check) {
        AlertLevels levels = this.levels;
        AlertLevel level = levels == null ? null : levels.of(check, null);
        return level == null || level.history();
    }

    /**
     * Whether {@code category} is held for flags the exact cloud check of {@code cloud}, which may be null, is behind. An
     * entry for exactly one cloud check holds every category, but only for the flags of that check.
     */
    public boolean holdsFor(CloudFlagCheck category, @Nullable CloudCause cloud) {
        boolean exact = false;
        for (PunishGroup group : groups) {
            if (group.holds(category, CloudCause.check(cloud))) return true;
            exact |= group.holdsExactCloudChecks();
        }
        return !exact && category.isEnabled();
    }

    /**
     * Whether something here is set for exact cloud checks, so a cloud flag has to say which one is behind it: an entry of
     * punishments.yml, or a managed config that stands in the files' place or names one.
     */
    public boolean goesByCloudChecks() {
        return goesByCloudChecks;
    }

    /** Whether a managed config turns the cloud check {@code name} off. */
    public boolean isCloudCheckOff(String name) {
        return !cloudOff.isEmpty() && cloudOff.contains(ManagedPunishments.cloudKey(name));
    }

    /** {@link #isCloudCheckOff(String)} by the config as it is now, for a player who left. */
    public static boolean isCloudCheckOffNow(String name) {
        ConfigManager config = CultAPI.INSTANCE.getConfigManager().getConfig();
        return ManagedPunishments.cloudOff(config).contains(ManagedPunishments.cloudKey(name));
    }

    /** What a flag counts as in {@code group}'s window, whose lock the caller holds. */
    private static String key(PunishGroup group, Check check, @Nullable String cloudCheck) {
        return cloudCheck == null ? check.getStableKey() : group.violations.known(FlagKey.of(check, cloudCheck));
    }

    private int getViolations(PunishGroup group, Check check, @Nullable String cloudCheck) {
        return group.violations.count(key(group, check, cloudCheck));
    }

    /** The flags of {@code check} in the window, whichever exact cloud checks were behind them. */
    private static int categoryViolations(PunishGroup group, Check check) {
        int[] flags = new int[1];
        synchronized (group.violations) {
            group.forEachCount(false, (key, count) -> {
                if (FlagKey.checkKey(key).equals(check.getStableKey())) flags[0] += count;
            });
        }
        return flags[0];
    }
}

class PunishGroup {
    private final PunishmentRules.Group rule;
    private final int nameVersion;
    public final String name;
    public final Set<AbstractCheck> checks;
    // The checks whose flags the group's commands may count by the exact cloud check behind each.
    final List<CloudFlagCheck> cloudCategories;
    public final List<ParsedCommand> commands;
    public final ViolationWindow violations;
    final GroupState state;
    public final int removeViolationsAfter; // time to remove violations after in milliseconds
    final int minimumChecks;
    // The checks whose flags reach none of the group's built-in actions, since they alert by themselves; or null.
    private final @Nullable AlertLevels levels;
    /** Whether the group's console commands run. */
    final boolean punishes;
    /** Whether the cloud's config made the group, and not punishments.yml. */
    private final boolean managed;
    // Whether some command is one: a flag that counts toward none is not kept.
    private final boolean hasActions;
    private final boolean hasCommands;

    // Some providers expose only a list. Never borrow a name from a different group.
    static @Nullable String writtenName(List<? extends Map.Entry<?, ?>> entries, int index, Object rule) {
        return index < entries.size()
                        && entries.get(index).getKey() instanceof String name
                        && Objects.equals(entries.get(index).getValue(), rule)
                ? name
                : null;
    }

    static String name(List<? extends Map.Entry<?, ?>> entries, int index, Object rule) {
        String written = writtenName(entries, index, rule);
        return written != null ? written : "Group " + (index + 1);
    }

    /** @param rule the group as written, naming checks as {@code nameVersion} does */
    PunishGroup(
            PunishmentRules.Group rule,
            int nameVersion,
            Set<AbstractCheck> checks,
            List<CloudFlagCheck> cloudCategories,
            GroupState state,
            String name,
            @Nullable AlertLevels levels,
            boolean punishes) {
        this(rule, nameVersion, checks, cloudCategories, state, name, rule.minimumChecks(), levels, punishes, false);
    }

    /** A group of a managed config, which finds what it holds by itself. */
    PunishGroup(
            Set<AbstractCheck> checks,
            List<CloudFlagCheck> cloudCategories,
            GroupState state,
            String name,
            int minimumChecks) {
        this(null, CheckNames.LATEST, checks, cloudCategories, state, name, minimumChecks, null, true, true);
    }

    private PunishGroup(
            PunishmentRules.@Nullable Group rule,
            int nameVersion,
            Set<AbstractCheck> checks,
            List<CloudFlagCheck> cloudCategories,
            GroupState state,
            String name,
            int minimumChecks,
            @Nullable AlertLevels levels,
            boolean punishes,
            boolean managed) {
        this.rule = rule;
        this.nameVersion = nameVersion;
        this.name = name;
        this.checks = checks;
        this.cloudCategories = cloudCategories;
        this.commands = state.commands();
        this.violations = state.violations();
        this.state = state;
        this.removeViolationsAfter = state.removeViolationsAfter();
        this.minimumChecks = minimumChecks;
        this.levels = levels;
        this.punishes = punishes;
        this.managed = managed;
        this.hasActions = commands.stream().anyMatch(ParsedCommand::builtin);
        this.hasCommands = commands.stream().anyMatch(command -> !command.builtin());
    }

    /** What a flag of {@code check}, with what the cloud service told of it or null, counts toward here; null for nothing. */
    @Nullable
    Toward toward(AbstractCheck check, @Nullable CloudCause cloud) {
        String cloudCheck = CloudCause.check(cloud);
        if (!counts(check, cloudCheck)) return null;
        // A category in a group stands for the checks of it that may punish on their own.
        boolean mayPunish = CloudCause.broad(cloud) || names(cloudCheck);
        if (levels == null && punishes && mayPunish) return Toward.BOTH;
        boolean actions = hasActions && (levels == null || levels.of((Check) check, cloudCheck) == null);
        boolean commands = hasCommands && punishes && mayPunish;
        if (actions && commands) return Toward.BOTH;
        return actions ? Toward.ACTIONS : commands ? Toward.COMMANDS : null;
    }

    /** The loaded group that owns the commands, including when each check counts by itself. */
    GroupState commandGroup() {
        return state;
    }

    /** The group such a flag counts in: this one, unless each check counts by itself. */
    PunishGroup counting(Check check, @Nullable String cloudCheck) {
        return this;
    }

    /** Every group that counts flags here. */
    Collection<PunishGroup> counting() {
        return List.of(this);
    }

    /**
     * Hands {@code action} each key in the window with the count of its flags that count toward the console commands, or
     * toward the built-in actions; the caller holds the window's lock.
     */
    void forEachCount(boolean console, ObjIntConsumer<String> action) {
        violations.forEachCount(console ? state.commandsFrom() : 0, console, action);
    }

    /** The flags in the window that count toward the console commands; the caller holds the window's lock. */
    int commandFlags() {
        return violations.countAfter(state.commandsFrom(), true);
    }

    /**
     * Whether the recurring {@code command} runs once for every so many flags, however many leave the window: each one
     * of a managed group but its [log].
     */
    private boolean countsOn(ParsedCommand command) {
        return managed && !command.command.equals("[log]");
    }

    /**
     * Whether flags left the window since a managed group's recurring [log] ran and took the group back to {@code
     * violationCount}, at or under a count it already ran at: it runs again from there. A command of punishments.yml
     * waits for its old high.
     */
    boolean fellBack(ParsedCommand command, int violationCount) {
        return managed && !countsOn(command) && violationCount <= command.nextBoundary - command.interval;
    }

    /**
     * The count the recurring {@code command} goes by for the flag that brought it to {@code violationCount} in the
     * window; the caller holds the window's lock. One that {@link #countsOn} goes up with every flag, and starts over at
     * the window's count once a flag finds the window empty or the count under the threshold.
     */
    long reached(ParsedCommand command, int violationCount) {
        if (!countsOn(command)) return violationCount;
        boolean console = !command.builtin();
        boolean emptied = violations.countAfter(command.countedThrough, console) == violations.size(console);
        if (emptied) command.nextBoundary = command.threshold;
        command.counted = emptied || violationCount < command.threshold ? violationCount : countedNow(command);
        command.countedThrough = violations.added(console);
        return command.counted;
    }

    /** The count of a {@code command} that {@link #countsOn} with the flags added since {@link #reached} gave it. */
    private long countedNow(ParsedCommand command) {
        return command.counted + violations.added(!command.builtin()) - command.countedThrough;
    }

    /**
     * The {@link #reached} count at which the recurring {@code command}, which runs at {@code reached}, runs again: for
     * one that {@link #countsOn} a whole interval on, also where it ran late for want of different checks.
     */
    long nextBoundary(ParsedCommand command, long reached) {
        if (countsOn(command)) return reached + command.interval;
        return command.nextBoundary
                + ((reached - command.nextBoundary) / command.interval + 1) * command.interval;
    }

    /** Whether {@code pending} more flags, which make it {@code violationCount} with those held, may run it. */
    boolean mayReach(ParsedCommand command, int violationCount, int pending, long now) {
        if (!countsOn(command)) return violationCount >= command.nextBoundary || fellBack(command, violationCount);
        return violationCount == pending
                || violations.expires(now, removeViolationsAfter)
                || countedNow(command) + pending >= command.nextBoundary;
    }

    /**
     * Lets each one-time command of a managed group that ran a window ago run again for the flags from here on, as it
     * does for a player who leaves and joins again; the caller holds the window's lock.
     */
    void rearm(long now) {
        if (!managed) return;
        for (ParsedCommand command : commands)
            if (rearms(command, now)) command.runAgain(violations.added(!command.builtin()));
    }

    /** Whether {@link #rearm} lets the command run again. */
    boolean rearms(ParsedCommand command, long now) {
        return managed
                && command.interval == 0
                && command.executeCount > 0
                && now - command.usedAt > removeViolationsAfter;
    }

    boolean holdsExactCloudChecks() {
        return rule.holdsExactCloudChecks();
    }

    /** Whether the entries hold a flag of {@code check} that {@code cloudCheck}, an exact cloud check or null, is behind. */
    boolean holds(Check check, @Nullable String cloudCheck) {
        return rule.holds(
                PunishmentManager.lowerCase(check.nameIn(nameVersion)),
                PunishmentManager.lowerCase(check.getAlternativeName()),
                PunishmentManager.lowerCase(cloudCheck));
    }

    /** Whether an entry holds {@code cloudCheck}, an exact cloud check or null, by its own name. */
    boolean names(@Nullable String cloudCheck) {
        return cloudCheck != null && rule.namesCloudCheck(PunishmentManager.lowerCase(cloudCheck));
    }

    /** Whether the group counts such a flag: its entries hold it, and its commands may run for {@code check}. */
    boolean counts(AbstractCheck check, @Nullable String cloudCheck) {
        if (cloudCheck == null) return checks.contains(check);
        return check instanceof CloudFlagCheck category
                && cloudCategories.contains(category)
                && holds(category, cloudCheck);
    }

    /**
     * How many different checks the flags with these window keys come from for certain: checks that share a name are one
     * check, and a cloud flag without its exact check may be from the same one as another flag of its category.
     */
    int differentChecks(Set<String> keys) {
        Set<String> names = new HashSet<>();
        Set<String> toldCategories = new HashSet<>();
        for (String key : keys) {
            String cloudCheck = FlagKey.cloudCheck(key);
            if (cloudCheck == null) continue;
            names.add("=cloud:" + PunishmentManager.lowerCase(cloudCheck));
            toldCategories.add(FlagKey.checkKey(key));
        }
        for (String key : keys) {
            if (FlagKey.cloudCheck(key) != null || toldCategories.contains(key)) continue;
            Check check = PunishmentManager.heldCheck(this, key, null);
            String name = check == null ? null : check.nameIn(nameVersion);
            names.add(name == null ? key : name);
        }
        return names.size();
    }
}

class ParsedCommand {
    private static final Set<String> BUILTIN_ACTIONS = Set.of("[webhook]", "[log]", "[proxy]", "[alert]");
    public final int threshold;
    public final int interval;
    public final String command;
    public final boolean bans;
    // Whether this is an [alert] or an [alert:<key>].
    public final boolean alert;
    // For M=0, a non-zero count keeps the command from running again in this loaded state.
    public int executeCount;
    // For M=0, when the command was used.
    public long usedAt;
    // For M=0, a run of this command is on its way to the platform.
    public boolean claimed;
    // Only the flags added after this window mark count toward it.
    public long withheldThrough;
    // For M=0, the run that waits for a server able to run it.
    public @Nullable Delivery waiting;
    // For M>0, the next active violation count that should run this command.
    public long nextBoundary;
    // For M>0 where PunishGroup#countsOn, the last PunishGroup#reached count, and the flags added to the window by then.
    long counted;
    long countedThrough;
    private final boolean builtin;

    public ParsedCommand(int threshold, int interval, String command) {
        this(threshold, interval, BanCommand.parse(command));
    }

    /** @param command the command without its marker, and whether it bans */
    ParsedCommand(int threshold, int interval, BanCommand command) {
        this.threshold = threshold;
        this.interval = interval;
        this.command = command.command();
        this.bans = command.ban();
        this.alert = PunishmentRules.isAlert(this.command);
        this.nextBoundary = threshold;
        this.builtin = BUILTIN_ACTIONS.contains(action());
    }

    boolean builtin() {
        return builtin;
    }

    /** Counts only the flags after the window mark {@code mark}, as a new command would. */
    void startOver(long mark) {
        runAgain(mark);
        waiting = null;
        nextBoundary = threshold;
        counted = 0;
        countedThrough = mark;
    }

    /** Lets a one-time command that ran run once more, for the flags after the window mark {@code mark}. */
    void runAgain(long mark) {
        executeCount = 0;
        withheldThrough = mark;
    }

    /** The built-in action or console command this runs; every alert runs as [alert]. */
    String action() {
        return alert ? "[alert]" : command;
    }
}

/** A console command as rendered for a flag of the check with {@code checkKey}, and of the exact cloud check behind it. */
record Delivery(String command, String checkKey, @Nullable String cloudCheck, double violations, String verbose) {}
