package ac.cult.cultac.platform.api;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.jetbrains.annotations.Nullable;

@AllArgsConstructor
public enum Platform {
    VELOCITY("velocity"),
    FABRIC("fabric"),
    BUKKIT("bukkit"),
    FOLIA("folia"),
    SPONGE("sponge"),
    /** A Geyser extension: Bedrock players only, with no Minecraft server or proxy in the same process. */
    GEYSER("geyser");

    @Getter
    private final String name;

    public static @Nullable Platform getByName(String name) {
        for (Platform platform : values()) {
            if (platform.getName().equalsIgnoreCase(name)) return platform;
        }
        return null;
    }
}
