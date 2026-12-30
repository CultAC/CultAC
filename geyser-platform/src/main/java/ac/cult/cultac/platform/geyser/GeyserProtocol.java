package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.protocol.ProtocolVersion;

/** The Java protocol this Geyser speaks, from either location of its protocol table, as CultAC numbers it. */
final class GeyserProtocol {
    private static final int JAVA = read();

    private GeyserProtocol() {}

    static int javaProtocol() {
        return JAVA;
    }

    private static int read() {
        for (String type : new String[] {
            "org.geysermc.geyser.network.bedrock.GameProtocol", "org.geysermc.geyser.network.GameProtocol"
        }) {
            try {
                return ProtocolVersion.canonical(
                        (Integer) Class.forName(type).getMethod("getJavaProtocolVersion").invoke(null));
            } catch (ReflectiveOperationException | LinkageError absent) {
                // The other Geyser generation's location.
            }
        }
        return -1;
    }
}
