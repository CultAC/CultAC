package ac.cult.cultac.manager.config.managed;

import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.checks.info.CheckCatalog;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The checks a managed config can name: this build's by their newest names, but for those on trial, which alert and punish
 * nobody, and any cloud check.
 */
public final class ServerChecks {
    private static final Pattern CLOUD = Pattern.compile("c:[^\\s\\p{C}\\p{Zl}\\p{Zp}]{1,64}");

    /** The checks each newest name names, which are several where one name covers them. */
    private static final Map<String, List<CheckCatalog.Entry>> BY_NAME = byName();

    private static final Map<String, List<CheckCatalog.Entry>> BY_CONFIG_NAME = byConfigName();

    private ServerChecks() {}

    private static Map<String, List<CheckCatalog.Entry>> byName() {
        Map<String, List<CheckCatalog.Entry>> checks = new LinkedHashMap<>();
        for (CheckCatalog.Entry check : CheckCatalog.ENTRIES) {
            if (!check.onTrial())
                checks.computeIfAbsent(check.name(), name -> new ArrayList<>()).add(check);
        }
        return checks;
    }

    private static Map<String, List<CheckCatalog.Entry>> byConfigName() {
        Map<String, List<CheckCatalog.Entry>> checks = new LinkedHashMap<>();
        for (CheckCatalog.Entry check : CheckCatalog.ENTRIES)
            checks.computeIfAbsent(check.configName(), name -> new ArrayList<>())
                    .add(check);
        return checks;
    }

    /** The newest name of every check of this build, in the catalog's order. */
    public static Set<String> names() {
        return BY_NAME.keySet();
    }

    /** The checks of this build {@code name}, a newest name, names; empty for a cloud check or none. */
    public static List<CheckCatalog.Entry> named(String name) {
        return BY_NAME.getOrDefault(name, List.of());
    }

    /** Whether a config can name the check {@code name}: one of this build, or an exact cloud check. */
    static boolean known(String name) {
        return BY_NAME.containsKey(name) || cloud(name);
    }

    static boolean cloud(String name) {
        return CLOUD.matcher(name).matches();
    }

    /** Whether {@code name} is a category the cloud service flags under, whose flags only alert. */
    static boolean alertsOnly(String name) {
        Class<? extends CloudFlagCheck> type = CloudFlagCheck.of(name);
        return type != null && CloudFlagCheck.alertsOnly(type);
    }

    /**
     * The keys {@code config.yml} has the setting {@code key} under when it is written in {@code nameVersion}: the
     * settings of a check stand under the name that version gives it, and one name may have been several.
     */
    static List<String> settingKeys(String key, int nameVersion) {
        int dot = key.indexOf('.');
        List<CheckCatalog.Entry> checks = dot < 0 ? null : BY_CONFIG_NAME.get(key.substring(0, dot));
        if (checks == null || nameVersion == CheckNames.LATEST) return List.of(key);
        List<String> keys = new ArrayList<>();
        for (CheckCatalog.Entry check : checks) {
            String there = check.configName(nameVersion) + key.substring(dot);
            if (!keys.contains(there)) keys.add(there);
        }
        return keys;
    }

    /** The keys {@code config.yml}, written in {@code nameVersion}, has a check's own {@code option} under. */
    static List<String> optionKeys(String check, String option, int nameVersion) {
        List<String> keys = new ArrayList<>();
        for (CheckCatalog.Entry entry : named(check)) {
            String key = entry.configName(nameVersion) + "." + option;
            if (!keys.contains(key)) keys.add(key);
        }
        return keys;
    }
}
