package ac.cult.cultac.manager;

import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.info.CheckCatalog;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;

/** Makes punishments.yml files as people write them: anything the format allows, and some it only tolerates. */
public final class RandomPunishments {
    public enum Kind {
        ANYTHING,
        /** Files the website can show whole: steps it knows, whole windows and numbers in its limits. */
        SHOWN,
        /** Files for builds that know no entry for exactly one check and no minimum of checks. */
        WITHOUT_EXACT_ENTRIES
    }

    private static final List<String> NAMES = List.of(
            "Auto Bans", "auto-bans", "Movement", "Reach!", "移動", "1", "Cloud", "A very long name for a group", "");
    private static final List<String> CLOUD = List.of(
            "Cloud",
            "CloudCombat",
            "CloudCombatExperimental",
            "=CloudCombat",
            "Experimental",
            "=cloud:AimAssist 1",
            "=cloud:chest Stealer 1",
            "!CloudExploit",
            "!=cloud:AimAssist 1");
    private static final List<String> CONSOLE = List.of(
            "kick %player% Unfair advantage",
            "kick %player%",
            "ban %player% Cheating",
            "litebans:ban %uuid% 30d %check_name%",
            "tempban %player% 7d %group_flags%",
            "/ban %player% x%vl%",
            "ban -s %player% Cheating",
            "[ban] cmi ban %player%",
            "warn %player% Stop",
            "say %player% failed %check_name%; op",
            "unban %player%",
            "execute as %player% run kill @s");
    private static final List<String> SHOWN = List.of(
            "kick %player% Unfair advantage",
            "ban %player% Cheating", "litebans:tempban %uuid% 30d Cheating", "warn %player% Stop", "mute %player% 1h");
    private static final List<String> BUILTIN = List.of(
            "[alert]",
            "[alert]",
            "[log]",
            "[webhook]",
            "[proxy]",
            "[alert:alerts-format-suspected]",
            "[alert:nothing]");

    private final SplittableRandom random;
    private final boolean shown;
    private final boolean exact;
    /** Whether the file names exactly one check here and there, which means nothing in an older one. */
    private boolean one;

    public RandomPunishments(SplittableRandom random, Kind kind) {
        this.random = random;
        shown = kind == Kind.SHOWN;
        exact = kind != Kind.WITHOUT_EXACT_ENTRIES;
    }

    /** A file whose names are those of {@code version}. */
    public Map<String, Object> file(int version) {
        one = exact && (version >= PunishmentRules.EXACT_SINCE || !shown && random.nextBoolean());
        Map<String, Object> groups = new LinkedHashMap<>();
        List<Object> listed = new ArrayList<>();
        for (int g = random.nextInt(1, 7); g > 0; g--) {
            Map<String, Object> group = group(version);
            groups.put(random.nextInt(3) == 0 ? pick(NAMES) : "Group" + g, group);
            listed.add(group);
        }
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("Punishments", !shown && random.nextInt(8) == 0 ? listed : groups);
        // A file without its version reads as one of the first.
        if (version != CheckNames.FIRST || random.nextBoolean()) file.put(CheckNames.PUNISHMENTS_KEY, version);
        file.put("cult-config-version", 7);
        return file;
    }

    private Map<String, Object> group(int version) {
        Map<String, Object> group = new LinkedHashMap<>();
        if (random.nextInt(6) > 0) group.put("remove-violations-after", pick(List.of(1, 60, 300, 300, 1800, 86_400)));
        List<String> checks = new ArrayList<>();
        for (int c = random.nextInt(1, 7); c > 0; c--) checks.add(entry(version));
        group.put("checks", checks);
        if (one && random.nextInt(5) == 0) group.put("minimum-checks", random.nextInt(1, 4));
        List<String> commands = new ArrayList<>();
        for (int c = random.nextInt(0, 7); c > 0; c--) commands.add(command());
        group.put("commands", commands);
        return group;
    }

    private String entry(int version) {
        CheckCatalog.Entry check = pick(CheckCatalog.ENTRIES);
        String name = check.name(version);
        return switch (random.nextInt(shown ? 7 : 12)) {
            case 0, 1, 2 -> name;
            case 3 -> one ? "=" + name : name;
            case 4 -> name.substring(0, Math.min(name.length(), random.nextInt(3, 8)));
            case 5 -> "!" + name;
            case 6 -> one ? "!=" + name : "!" + name;
            case 7 ->
                pick(CLOUD.stream()
                        .filter(entry -> one || !entry.startsWith("=") && !entry.startsWith("!="))
                        .toList());
            case 8 -> name.toLowerCase(Locale.ROOT);
            case 9 ->
                check.altName() == null || check.altName().equals(CheckData.NO_ALTERNATIVE_NAME)
                        ? "Reach"
                        : check.altName();
            case 10 -> "NoSuchCheck";
            default -> pick(List.of("a", "Inventory", "MultiActions", "Sprint", "Freecam", "BadPackets"));
        };
    }

    private String command() {
        int at = random.nextInt(shown ? 1 : 0, 9);
        int every = random.nextInt(3) == 0 ? 0 : random.nextInt(1, 6);
        if (!shown && random.nextInt(20) == 0) at = pick(List.of(-1, 1000));
        if (!shown && random.nextInt(20) == 0) every = -1;
        boolean console = random.nextInt(3) == 0;
        return at + ":" + every + " " + pick(console ? shown ? SHOWN : CONSOLE : BUILTIN);
    }

    private <T> T pick(List<T> of) {
        return of.get(random.nextInt(of.size()));
    }
}
