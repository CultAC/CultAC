package ac.cult.loader.geyser;

import java.nio.charset.StandardCharsets;
import java.util.function.UnaryOperator;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

/**
 * Geyser-Fabric relocates the Bedrock protocol and RakNet libraries the runtime links, so each runtime class is
 * rewritten to the relocated names as it loads. ASM comes from Fabric Loader; this class loads only on Fabric.
 */
final class GeyserFabricRelocation implements UnaryOperator<byte[]> {
    private static final String[] RELOCATED = {"org/cloudburstmc/protocol/", "org/cloudburstmc/netty/"};
    private static final String PREFIX = "org/geysermc/geyser/shaded/";
    private static final byte[] MARK = "org/cloudburstmc/".getBytes(StandardCharsets.US_ASCII);

    private final Remapper remapper = new Remapper() {
        @Override
        public String map(String internalName) {
            for (String relocated : RELOCATED) if (internalName.startsWith(relocated)) return PREFIX + internalName;
            return internalName;
        }
    };

    @Override
    public byte[] apply(byte[] type) {
        if (!mentionsCloudburst(type)) return type;
        var reader = new ClassReader(type);
        var writer = new ClassWriter(0);
        reader.accept(new ClassRemapper(writer, remapper), 0);
        return writer.toByteArray();
    }

    private static boolean mentionsCloudburst(byte[] type) {
        outer:
        for (int i = 0, last = type.length - MARK.length; i <= last; i++) {
            for (int j = 0; j < MARK.length; j++) if (type[i + j] != MARK[j]) continue outer;
            return true;
        }
        return false;
    }
}
