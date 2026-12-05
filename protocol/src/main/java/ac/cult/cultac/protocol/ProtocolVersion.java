package ac.cult.cultac.protocol;

/**
 * Supported release wire formats, named after their pinned registry-report version.
 * Protocol 768 also covers 1.21.2; 772 covers 1.21.8; 773 covers 1.21.10;
 * 775 covers 26.1.1 and 26.1.2. 26.4 has two numbers: 778 and {@link #V26_4_SECOND_PROTOCOL}.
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
    V26_4(778, "26.4");

    /** The version every observed wire is projected to; block, item and entity IDs are this version's. */
    public static final ProtocolVersion MODEL = V26_4;

    /** A 26.4 client's handshake carries 778 or this number; both are {@link #V26_4}. */
    public static final int V26_4_SECOND_PROTOCOL = 1073742176;

    private static final ProtocolVersion[] LOOKUP = values();
    private final int protocol;
    private final String minecraftVersion;

    ProtocolVersion(int protocol, String minecraftVersion) {
        this.protocol = protocol;
        this.minecraftVersion = minecraftVersion;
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

    /** The number CultAC knows {@code protocol}'s version by: 26.4's second number is 778. */
    public static int canonical(int protocol) {
        return protocol == V26_4_SECOND_PROTOCOL ? V26_4.protocol : protocol;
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
