package org.geysermc.geyser.session;

import org.cloudburstmc.protocol.bedrock.BedrockServerSession;

/**
 * The constructors of Geyser's UpstreamSession on both sides of Geyser 2.13, for the geyserVersions source set to
 * compile against. Never packaged: the class that loads is the running Geyser's.
 */
public class UpstreamSession {
    /** Before Geyser 2.13. */
    public UpstreamSession(BedrockServerSession session) {}

    /** Since Geyser 2.13. */
    public UpstreamSession(GeyserSession geyserSession, BedrockServerSession session) {}
}
