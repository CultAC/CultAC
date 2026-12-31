package ac.cult.cultac.bedrock.bridge;

import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.geysermc.geyser.session.GeyserSession;
import org.geysermc.geyser.session.UpstreamSession;

/**
 * An UpstreamSession to extend on either side of Geyser 2.13, which gave the constructor its GeyserSession. A compiled
 * super call links against one Geyser only, so each constructor here calls one of the two and a subclass calls the one
 * the running Geyser has; the other is never linked. Compiled against the geyserSignatures source set, which declares
 * both.
 */
abstract class GeyserUpstream extends UpstreamSession {
    /** Whether the running Geyser's UpstreamSession takes its GeyserSession. */
    static final boolean TAKES_SESSION = takesSession();

    /** Before Geyser 2.13. */
    GeyserUpstream(BedrockServerSession transport) {
        super(transport);
    }

    /** Since Geyser 2.13. */
    GeyserUpstream(GeyserSession session, BedrockServerSession transport) {
        super(session, transport);
    }

    private static boolean takesSession() {
        try {
            UpstreamSession.class.getConstructor(GeyserSession.class, BedrockServerSession.class);
            return true;
        } catch (NoSuchMethodException before) {
            return false;
        }
    }
}
