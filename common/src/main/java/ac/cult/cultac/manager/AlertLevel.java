package ac.cult.cultac.manager;

/**
 * When one check alerts by its own flags, whatever punishments.yml says about it.
 *
 * @param check the check as a config names it: its newest name, or {@code c:} and the name of a cloud check
 * @param window how many seconds a flag counts
 * @param alert when staff hear of it
 * @param discord when the Discord webhook does
 * @param proxy when the other servers of the proxy do
 * @param log when a flag is written to the player's history
 * @param history whether any flag of the check is saved there; false also stops the rows flags store themselves
 * @param format the key of the message staff get
 */
public record AlertLevel(
        String check, int window, Every alert, Every discord, Every proxy, Every log, boolean history, String format) {
    /** The keys of the two alert texts the website offers. */
    public static final String DETECTED = "alerts-format";

    public static final String SUSPECTED = "alerts-format-suspected";

    /** The first flag at {@code at}, 0 for never, and then again every {@code every} more, 0 for once. */
    public record Every(int at, int every) {
        public static final Every NEVER = new Every(0, 0);
        public static final Every FLAG = new Every(1, 1);

        public boolean never() {
            return at == 0;
        }

        /** Whether this comes before {@code other}: at fewer flags, or as early and again sooner. */
        public boolean before(Every other) {
            if (never() || other.never()) return !never();
            if (at != other.at) return at < other.at;
            return every != 0 && (other.every == 0 || every < other.every);
        }
    }
}
