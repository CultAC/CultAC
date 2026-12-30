package ac.cult.cultac.checks.impl.cloud;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CloudCause;
import ac.cult.cultac.checks.RunsInLobby;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.manager.ManagedPunishments;
import ac.cult.cultac.player.CultPlayer;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * A broad category the cloud service flags a player under, named as the service names it, so the punishment groups
 * that select it act on its flags like on any check. A flag is one violation with empty verbose: these checks never
 * set back or cancel.
 */
@RunsInLobby
public abstract class CloudFlagCheck extends Check implements CheckListener {
    private static final int MAX_CLOUD_CHECK = 64;
    private static final Pattern CLOUD_CHECK =
            Pattern.compile("(?=.*\\S)[^\\p{Cc}\\p{Zl}\\p{Zp}]{1," + MAX_CLOUD_CHECK + "}");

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
        return raiseFor(null, categories);
    }

    /**
     * {@link #raise()} for a flag whose exact cloud check the service told: {@code cloudCheck} is the name it shows that
     * check by, such as {@code AimAssist 1}. A punishment group that holds exactly that check counts the flag too, and
     * alerts and ban reports name it. A blank name, one over {@value #MAX_CLOUD_CHECK} characters and one that holds a
     * control character count as none, as null does.
     */
    public final boolean raise(@Nullable String cloudCheck) {
        String named = named(cloudCheck);
        return raiseFor(named == null ? null : new CloudCause(named, true), List.of());
    }

    /**
     * {@link #raise(String)} for a flag the service told all of, sent with the {@code categories} the player is
     * suspected of. The flag goes by its category alone where nothing is set for exact cloud checks. False for a check
     * the server has turned off.
     */
    public final boolean raise(CloudCause told, List<String> categories) {
        if (isOff(told)) return false;
        String check = named(told.check());
        String exact = player.punishmentManager.goesByCloudChecks() ? check : null;
        return raiseFor(exact == null && told.broad() ? null : new CloudCause(exact, told.broad()), categories);
    }

    /**
     * Whether a flag the service told {@code cause} of, null for nothing, concerns the player at all: the server has
     * switched off neither this check nor the one behind the flag, and they are not exempt.
     */
    public boolean applies(@Nullable CloudCause cause) {
        return flagsApply() && (cause == null || !isOff(cause));
    }

    /** Whether the server has turned off the exact check {@code told} names. */
    private boolean isOff(CloudCause told) {
        return isOff(told, player.punishmentManager::isCloudCheckOff);
    }

    /** Whether the server has turned off the exact check {@code told} names, going by {@code off}. */
    public static boolean isOff(CloudCause told, Predicate<String> off) {
        String check = named(told.check());
        if (check == null) return false;
        ManagedPunishments.tellCloudKey(check, told.key());
        return off.test(check);
    }

    /** Why this server bans the player for no cloud check now; null when it does. */
    public @Nullable String withheld() {
        return withheld(player.isPunishmentsPaused(), player.isImmune());
    }

    public static @Nullable String withheld(boolean paused, boolean immune) {
        if (paused) return "punishments are off";
        return immune ? "the player has cult.immune" : null;
    }

    private static @Nullable String named(@Nullable String cloudCheck) {
        return cloudCheck != null && CLOUD_CHECK.matcher(cloudCheck).matches() ? cloudCheck : null;
    }

    private boolean raiseFor(@Nullable CloudCause cause, List<String> categories) {
        if (mayStop() && !player.punishmentManager.holdsFor(this, cause)) return false;
        this.categories = categories;
        return cause == null ? flag() : flagFor(cause);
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
