package ac.cult.cultac.manager;

import ac.cult.cultac.checks.Check;
import org.jetbrains.annotations.Nullable;

/**
 * What a flag counts as in a punishment group's window: the stable key of its check and, where the cloud service told
 * the exact cloud check behind it, that check's name, which makes it a check of its own.
 */
final class FlagKey {
    // No stable key holds it.
    private static final char CLOUD_CHECK = ':';

    private FlagKey() {}

    static String of(Check check, @Nullable String cloudCheck) {
        String checkKey = check.getStableKey();
        return cloudCheck == null ? checkKey : checkKey + CLOUD_CHECK + cloudCheck;
    }

    /** The stable key of the check in {@code key}. */
    static String checkKey(String key) {
        int end = key.indexOf(CLOUD_CHECK);
        return end < 0 ? key : key.substring(0, end);
    }

    /** The exact cloud check in {@code key}, or null for a flag that has none. */
    static @Nullable String cloudCheck(String key) {
        int end = key.indexOf(CLOUD_CHECK);
        return end < 0 ? null : key.substring(end + 1);
    }
}
