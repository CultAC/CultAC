package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/**
 * The compensated client view of one session in one dimension, named after the server's world when the CultAC
 * companion on the server behind Geyser reports it.
 */
record GeyserWorld(GeyserPlayer player, @Nullable String dimension) implements PlatformWorld {
    @Override
    public String getName() {
        var session = player.bridge(ServerCapability.WORLD_INFO);
        String bridged = session == null ? null : session.worldName();
        if (bridged != null) return bridged;
        return dimension == null ? "unknown" : dimension;
    }

    @Override
    public @Nullable UUID getUID() {
        var session = player.bridge(ServerCapability.WORLD_INFO);
        return session == null ? null : session.worldUid();
    }

    @Override
    public boolean isLoaded() {
        return player.isOnline();
    }
}
