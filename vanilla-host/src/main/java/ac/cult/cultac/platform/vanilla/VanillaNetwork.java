package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.network.routing.NetworkPlatform;
import java.util.Collection;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** The server's side of the network service: its online players and its address. */
public final class VanillaNetwork implements NetworkPlatform {
    private final VanillaSenderFactory senders;

    public VanillaNetwork(VanillaSenderFactory senders) {
        this.senders = senders;
    }

    @Override
    public Collection<OnlinePlayer> onlinePlayers() {
        var players = VanillaServer.get().getPlayerList();
        if (players == null) return List.of();
        return players.getPlayers().stream()
                .map(player -> new OnlinePlayer(player.getUUID(), player.getGameProfile().name(), null, null))
                .toList();
    }

    @Override
    public @Nullable Object remoteSenderBase() {
        return VanillaServer.get().createCommandSourceStack();
    }

    @Override
    public String address() {
        var server = VanillaServer.get();
        return NetworkPlatform.address(server.getLocalIp(), server.getPort());
    }
}
