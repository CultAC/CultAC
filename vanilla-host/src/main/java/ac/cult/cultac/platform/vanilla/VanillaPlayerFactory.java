package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.player.AbstractPlatformPlayerFactory;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;

public final class VanillaPlayerFactory extends AbstractPlatformPlayerFactory<ServerPlayer> {
    private final VanillaPermissions permissions;

    public VanillaPlayerFactory(VanillaPermissions permissions) {
        this.permissions = permissions;
    }

    @Override
    protected ServerPlayer getNativePlayer(@NotNull UUID uuid) {
        var players = VanillaServer.get().getPlayerList();
        return players == null ? null : players.getPlayer(uuid);
    }

    @Override
    protected ServerPlayer getNativePlayer(@NotNull String name) {
        var players = VanillaServer.get().getPlayerList();
        return players == null ? null : players.getPlayerByName(name);
    }

    @Override
    protected PlatformPlayer createPlatformPlayer(@NotNull ServerPlayer nativePlayer) {
        return new VanillaPlayer(nativePlayer, permissions);
    }

    @Override
    protected boolean wraps(PlatformPlayer player, ServerPlayer nativePlayer) {
        return player.getNative() instanceof ServerPlayer known && VanillaPlayer.sameLogin(known, nativePlayer);
    }

    @Override
    protected UUID getPlayerUUID(@NotNull ServerPlayer nativePlayer) {
        return nativePlayer.getUUID();
    }

    @Override
    protected Collection<ServerPlayer> getNativeOnlinePlayers() {
        var players = VanillaServer.get().getPlayerList();
        return players == null ? List.of() : List.copyOf(players.getPlayers());
    }
}
