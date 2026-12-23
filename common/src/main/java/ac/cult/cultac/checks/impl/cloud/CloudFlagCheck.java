package ac.cult.cultac.checks.impl.cloud;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.player.CultPlayer;
import java.util.List;
import java.util.Map;
import org.jetbrains.annotations.Nullable;

/**
 * A broad category the cloud service flags a player under, named as the service names it, so the punishment groups
 * that select it act on its flags like on any check. A flag is one violation with empty verbose: these checks never
 * set back or cancel.
 */
public abstract class CloudFlagCheck extends Check implements CheckListener {
    private static final Map<String, Class<? extends CloudFlagCheck>> BY_FLAG = Map.of(
            "CloudCombat", CloudCombat.class,
            "CloudCombatExperimental", CloudCombatExperimental.class,
            "CloudAutomation", CloudAutomation.class,
            "CloudAutomationExperimental", CloudAutomationExperimental.class,
            "CloudClient", CloudClient.class,
            "CloudClientExperimental", CloudClientExperimental.class,
            "CloudExploit", CloudExploit.class,
            "CloudExploitExperimental", CloudExploitExperimental.class);

    private volatile List<String> categories = List.of();

    protected CloudFlagCheck(CultPlayer player) {
        super(player);
    }

    /** Only stable categories can contribute to console commands, regardless of configured names. */
    public final boolean alertsOnly() {
        return alertsOnly(getClass());
    }

    public static boolean alertsOnly(Class<? extends CloudFlagCheck> type) {
        return type != CloudCombat.class
                && type != CloudAutomation.class
                && type != CloudClient.class
                && type != CloudExploit.class;
    }

    /** One violation for a flag the service sent, on the player's packet thread. */
    public final boolean raise() {
        return raise(List.of());
    }

    /** As {@link #raise()}, for a flag sent with the {@code categories} the player is suspected of. */
    public final boolean raise(List<String> categories) {
        this.categories = categories;
        return flag();
    }

    /** The categories the service sent with the latest flag, the flag's own first; empty when it sent none. */
    public final List<String> categories() {
        return categories;
    }

    /** The check the service's flag id names; null for an id this version does not know. */
    public static @Nullable Class<? extends CloudFlagCheck> of(String flag) {
        return BY_FLAG.get(flag);
    }
}
