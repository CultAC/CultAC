package ac.cult.cultac.protocol.packet.clientbound;

import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import java.util.Objects;

public record ClientboundLogin(int playerId, boolean showDeathScreen, int chunkRadius, PlayerSpawnInfo spawnInfo)
        implements ClientboundPacket {
    public ClientboundLogin(int playerId, boolean showDeathScreen, PlayerSpawnInfo spawnInfo) {
        this(playerId, showDeathScreen, 3, spawnInfo);
    }

    public ClientboundLogin {
        Objects.requireNonNull(spawnInfo);
    }
}
