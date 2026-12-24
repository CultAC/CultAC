package ac.cult.cultac.manager;

import ac.cult.cultac.manager.AlertLevel.Every;
import java.util.List;
import java.util.function.Predicate;

/**
 * What the first flags of a check alert when groups of punishments.yml hold it: of several alerts the one at the fewest
 * flags, with its repeat.
 *
 * @param alertGroup the place of the group whose alert staff get first, or -1 for none
 * @param discordGroup the same for the Discord webhook
 */
public record FirstAlerts(AlertLevel level, int alertGroup, int discordGroup) {
    /** How many seconds a flag counts where no group holds the check. */
    private static final int WINDOW = 300;

    public static FirstAlerts of(
            String check, List<PunishmentRules.Group> groups, Predicate<PunishmentRules.Group> holding) {
        Every alert = Every.NEVER;
        Every discord = Every.NEVER;
        Every proxy = Every.NEVER;
        Every log = Every.NEVER;
        String format = AlertLevel.DETECTED;
        int alertGroup = -1;
        int discordGroup = -1;
        int holder = -1;
        for (int g = 0; g < groups.size(); g++) {
            PunishmentRules.Group group = groups.get(g);
            if (!holding.test(group)) continue;
            if (holder < 0) holder = g;
            for (PunishmentRules.Command command : group.commands()) {
                Every when = when(command);
                if (PunishmentRules.isAlert(command.command())) {
                    if (!when.before(alert)) continue;
                    alert = when;
                    alertGroup = g;
                    String key = PunishmentRules.alertKey(command.command());
                    format = key == null ? AlertLevel.DETECTED : key;
                    continue;
                }
                switch (command.command()) {
                    case "[webhook]" -> {
                        if (!when.before(discord)) continue;
                        discord = when;
                        discordGroup = g;
                    }
                    case "[proxy]" -> proxy = when.before(proxy) ? when : proxy;
                    case "[log]" -> log = when.before(log) ? when : log;
                    default -> {}
                }
            }
        }
        if (alertGroup >= 0) holder = alertGroup;
        else if (discordGroup >= 0) holder = discordGroup;
        int window = holder < 0 ? 0 : groups.get(holder).removeViolationsAfter();
        return new FirstAlerts(
                new AlertLevel(check, window > 0 ? window : WINDOW, alert, discord, proxy, log, true, format),
                alertGroup,
                discordGroup);
    }

    /** When the command runs for flags that come one by one: the first reaches a threshold under one. */
    public static Every when(PunishmentRules.Command command) {
        return new Every(Math.max(1, command.threshold()), command.interval() < 0 ? 1 : command.interval());
    }
}
