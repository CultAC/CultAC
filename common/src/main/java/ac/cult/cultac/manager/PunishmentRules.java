package ac.cult.cultac.manager;

import ac.cult.cultac.checks.CheckNames;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The {@code Punishments} groups of {@code punishments.yml}, read up to the first group that cannot be read.
 *
 * @param groups the groups read
 * @param unreadGroupSelectors the selectors of the group whose commands could not be read; its checks still run
 * @param failure why the rest of the groups could not be read, or {@code null}
 */
public record PunishmentRules(
        @NotNull List<Group> groups,
        @NotNull List<String> unreadGroupSelectors,
        @Nullable RuntimeException failure) {
    /**
     * The first name version whose files may name exactly one check, {@code =Name}, {@code !=Name} or {@code
     * =cloud:Name}, and ask for a minimum of checks. In an older file such an entry is a part of a name like any other,
     * and no name has one.
     */
    public static final int EXACT_SINCE = 5;

    private static final String MINIMUM_CHECKS = "minimum-checks";
    /** What an entry for exactly one cloud check starts with, before the name the cloud service shows the check by. */
    private static final String EXACT_CLOUD_CHECK = "=cloud:";

    /**
     * @param threshold the group's active flag count the command first runs at
     * @param interval how many more flags it runs again after, or 0 to run once
     * @param command the console command or built-in action, as written
     */
    public record Command(
            int threshold, int interval, @NotNull String command) {}

    /**
     * @param selectors the group's {@code checks} entries, lower-cased
     * @param removeViolationsAfter how many seconds a flag counts toward the group's thresholds
     * @param minimumChecks how many different checks the flags a console command counts have to come from
     * @param exact whether some entry names exactly one check
     */
    public record Group(
            @NotNull List<String> selectors,
            @NotNull List<Command> commands,
            int removeViolationsAfter,
            int minimumChecks,
            boolean exact) {
        /** Whether the group holds the check with these lower-cased names. */
        public boolean holds(@Nullable String name, @Nullable String altName) {
            return holds(name, altName, null);
        }

        /**
         * Whether the group counts a flag of the check with these lower-cased names whose exact cloud check, lower-cased
         * too, is {@code cloudCheck}; null for a flag without one.
         */
        public boolean holds(@Nullable String name, @Nullable String altName, @Nullable String cloudCheck) {
            return PunishmentRules.holds(selectors, name, altName, cloudCheck, exact);
        }

        /** Whether an entry holds exactly the cloud check with this lower-cased name. */
        boolean namesCloudCheck(@NotNull String cloudCheck) {
            return exact && selectors.contains(EXACT_CLOUD_CHECK + cloudCheck);
        }

        /** Whether an entry holds exactly one cloud check, whichever cloud category it flags under. */
        public boolean holdsExactCloudChecks() {
            for (String selector : selectors) {
                if (exact && selector.startsWith(EXACT_CLOUD_CHECK)) return true;
            }
            return false;
        }
    }

    /** {@link #parse(List, int)} for groups of the newest name version. */
    public static @NotNull PunishmentRules parse(@NotNull List<?> punishments) {
        return parse(punishments, CheckNames.LATEST);
    }

    /** @param nameVersion the version of the check names the file is stamped with */
    @SuppressWarnings("unchecked")
    public static @NotNull PunishmentRules parse(@NotNull List<?> punishments, int nameVersion) {
        List<Group> groups = new ArrayList<>();
        boolean exact = nameVersion >= EXACT_SINCE;
        List<String> unread = List.of();
        try {
            for (Object element : punishments) {
                LinkedHashMap<String, Object> map = (LinkedHashMap<String, Object>) element;
                List<String> checks = (List<String>) map.getOrDefault("checks", new ArrayList<>());
                List<String> commands = (List<String>) map.getOrDefault("commands", new ArrayList<>());
                int removeViolationsAfter = (int) map.getOrDefault("remove-violations-after", 300);

                List<String> selectors = new ArrayList<>();
                for (String check : checks) selectors.add(check.toLowerCase(Locale.ROOT));
                unread = List.copyOf(selectors);
                int minimumChecks = exact ? minimumChecks(map, unread) : 1;

                List<Command> parsed = new ArrayList<>();
                for (String command : commands) {
                    int threshold = Integer.parseInt(command.substring(0, command.indexOf(":")));
                    int interval = Integer.parseInt(command.substring(command.indexOf(":"), command.indexOf(" "))
                            .substring(1));
                    parsed.add(new Command(threshold, interval, command.substring(command.indexOf(" ") + 1)));
                }
                boolean one =
                        exact && unread.stream().anyMatch(entry -> entry.startsWith("=") || entry.startsWith("!="));
                groups.add(new Group(unread, List.copyOf(parsed), removeViolationsAfter, minimumChecks, one));
                unread = List.of();
            }
        } catch (RuntimeException unreadable) {
            return new PunishmentRules(List.copyOf(groups), unread, unreadable);
        }
        return new PunishmentRules(List.copyOf(groups), List.of(), null);
    }

    private static int minimumChecks(Map<String, Object> group, List<String> selectors) {
        Object written = group.getOrDefault(MINIMUM_CHECKS, 1);
        if (written instanceof Integer minimum && minimum >= 1) return minimum;
        throw new IllegalArgumentException(MINIMUM_CHECKS + " of the group with checks " + selectors + " is " + written
                + ", and it has to be a whole number of at least 1");
    }

    /** Whether {@code command} is an {@code [alert]} or an {@code [alert:<key>]}. */
    public static boolean isAlert(@NotNull String command) {
        return command.equals("[alert]") || alertKey(command) != null;
    }

    /**
     * The message key an {@code [alert:<key>]} command names, stripped and possibly empty; null for any other command.
     */
    public static @Nullable String alertKey(@NotNull String command) {
        if (!command.startsWith("[alert:") || !command.endsWith("]")) return null;
        return command.substring("[alert:".length(), command.length() - 1).strip();
    }

    /**
     * Whether selectors hold the check: each matching selector adds it once, and after every selector it is removed
     * once per matching exclusion so far. An exclusion of exactly this check, {@code !=name}, removes it for good. A
     * check without a name matches nothing.
     */
    public static boolean holds(@NotNull List<String> selectors, @Nullable String name, @Nullable String altName) {
        return holds(selectors, name, altName, CheckNames.LATEST);
    }

    /** @param nameVersion the version of the check names the file of the selectors is stamped with */
    public static boolean holds(
            @NotNull List<String> selectors, @Nullable String name, @Nullable String altName, int nameVersion) {
        return holds(selectors, name, altName, null, nameVersion >= EXACT_SINCE);
    }

    private static boolean holds(
            List<String> selectors,
            @Nullable String name,
            @Nullable String altName,
            @Nullable String cloudCheck,
            boolean exact) {
        if (name == null) return false;
        int added = 0;
        int excluded = 0;
        for (String selector : selectors) {
            boolean exclude = selector.startsWith("!");
            String match = exclude ? selector.substring(1) : selector;
            boolean matched = exact && match.startsWith(EXACT_CLOUD_CHECK)
                    ? match.substring(EXACT_CLOUD_CHECK.length()).equals(cloudCheck)
                    : matches(match, name, altName, exact);
            if (matched) {
                if (exclude && exact && isExact(match)) return false;
                if (exclude) excluded++;
                else added++;
            }
            added = Math.max(0, added - excluded);
        }
        return added > 0;
    }

    /**
     * Whether {@code entry}, without its exclusion mark, names the check with these names: {@code =name} by its whole
     * name where entries can be {@code exact}, any other entry by a part of either name. All are lower-cased.
     */
    public static boolean matches(
            @NotNull String entry, @NotNull String name, @Nullable String altName, boolean exact) {
        if (exact && isExact(entry)) return name.equals(entry.substring(1));
        return name.contains(entry) || (altName != null && altName.contains(entry));
    }

    /** Whether {@code entry}, without its exclusion mark, names exactly one check. */
    public static boolean isExact(@NotNull String entry) {
        return entry.startsWith("=");
    }
}
