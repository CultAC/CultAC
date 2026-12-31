package ac.cult.cultac.protocol;

/**
 * Supported release wire formats, named after their pinned registry-report version.
 * Protocol 768 also covers 1.21.2; 772 covers 1.21.8; 773 covers 1.21.10;
 * 775 covers 26.1.1 and 26.1.2. 26.4 has two numbers: 778 and {@link #V26_4_SECOND_PROTOCOL}.
 *
 * <p>A version that only renumbered the protocol has no tables of its own: it names the version whose packet IDs,
 * registries and block states it has, and reads that version's tables ({@link #tables()}).
 */
public enum ProtocolVersion {
    V1_21_3(768, "1.21.3"),
    V1_21_4(769, "1.21.4"),
    V1_21_5(770, "1.21.5"),
    V1_21_6(771, "1.21.6"),
    V1_21_7(772, "1.21.7"),
    V1_21_9(773, "1.21.9"),
    V1_21_11(774, "1.21.11"),
    V26_1(775, "26.1"),
    V26_2(776, "26.2"),
    V26_3(777, "26.3"),
    V26_4(778, "26.4"),
    V26_4_1(779, "26.4.1", V26_4);

    /** The version every observed wire is projected to; block, item and entity IDs are this version's. */
    public static final ProtocolVersion MODEL = V26_4;

    /** A 26.4 client's handshake carries 778 or this number; both are {@link #V26_4}. */
    public static final int V26_4_SECOND_PROTOCOL = 1073742177;

    /** A 26.4.1 client's handshake carries 779 or this number; both are {@link #V26_4_1}. */
    public static final int V26_4_1_SECOND_PROTOCOL = 1073742181;

    private static final ProtocolVersion[] LOOKUP = values();

    /** The newest version CultAC reads. */
    public static final ProtocolVersion NEWEST = LOOKUP[LOOKUP.length - 1];

    private final int protocol;
    private final String minecraftVersion;
    private final ProtocolVersion tables;

    ProtocolVersion(int protocol, String minecraftVersion) {
        this.protocol = protocol;
        this.minecraftVersion = minecraftVersion;
        this.tables = this;
    }

    /** A version with {@code tables}' packet IDs, registries and block states under another protocol number. */
    ProtocolVersion(int protocol, String minecraftVersion, ProtocolVersion tables) {
        this.protocol = protocol;
        this.minecraftVersion = minecraftVersion;
        this.tables = tables.tables;
    }

    public int protocol() {
        return protocol;
    }

    public String minecraftVersion() {
        return minecraftVersion;
    }

    public boolean atLeast(ProtocolVersion other) {
        return protocol >= other.protocol;
    }

    /**
     * The version whose checked-in tables this one reads: itself, or the version it shares every packet ID,
     * registry entry and block state with. Two versions with the same tables need no projection between them.
     */
    public ProtocolVersion tables() {
        return tables;
    }

    /** Whether this version's IDs are the model's, so nothing on its wire is projected. */
    public boolean isModel() {
        return tables == MODEL.tables;
    }

    /** The number CultAC knows {@code protocol}'s version by: 26.4's second number is 778. */
    public static int canonical(int protocol) {
        if (protocol == V26_4_SECOND_PROTOCOL) return V26_4.protocol;
        if (protocol == V26_4_1_SECOND_PROTOCOL) return V26_4_1.protocol;
        return protocol;
    }

    public static ProtocolVersion of(int protocol) {
        int canonical = canonical(protocol);
        for (ProtocolVersion version : LOOKUP) {
            if (version.protocol == canonical) {
                return version;
            }
        }
        throw new ProtocolResolutionException("Unsupported Minecraft protocol " + protocol);
    }
}
