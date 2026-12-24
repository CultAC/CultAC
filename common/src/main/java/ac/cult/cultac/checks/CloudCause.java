package ac.cult.cultac.checks;

import org.jetbrains.annotations.Nullable;

/**
 * What the cloud service told of a flag beside its category.
 *
 * @param check the name the service shows the exact cloud check behind it by, or null when this server goes by the
 *     category alone
 * @param key what a config of the website names that check by, or null where {@code check} spells it
 * @param broad whether a punishment group that names the category may punish for it, else only one that names the check
 */
public record CloudCause(@Nullable String check, @Nullable String key, boolean broad) {
    public CloudCause(@Nullable String check, boolean broad) {
        this(check, null, broad);
    }

    /** The exact cloud check behind a flag with {@code cause}, or null for one without. */
    public static @Nullable String check(@Nullable CloudCause cause) {
        return cause == null ? null : cause.check;
    }

    /** Whether a group that names the category may punish for a flag with {@code cause}, null for one without. */
    public static boolean broad(@Nullable CloudCause cause) {
        return cause == null || cause.broad;
    }
}
