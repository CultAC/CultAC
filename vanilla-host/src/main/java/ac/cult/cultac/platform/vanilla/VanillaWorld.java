package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.world.PlatformWorld;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.NotNull;

/** A server level, named by its dimension key; vanilla gives levels no UUID, so one is derived from that key. */
public record VanillaWorld(@NotNull ServerLevel level) implements PlatformWorld {
    @Override
    public String getName() {
        return VanillaIdentifiers.resourceKey(level.dimension());
    }

    @Override
    public UUID getUID() {
        return UUID.nameUUIDFromBytes(getName().getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public boolean isLoaded() {
        return VanillaServer.get().getLevel(level.dimension()) == level;
    }
}
