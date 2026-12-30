package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.network.routing.NetworkPlatform;
import java.util.Collection;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.api.GeyserApi;

/** The Bedrock players of this Geyser, for the network service. */
final class GeyserNetwork implements NetworkPlatform {
    @Override
    public Collection<OnlinePlayer> onlinePlayers() {
        return GeyserApi.api().onlineConnections().stream()
                .filter(connection -> connection.javaUuid() != null)
                .map(connection -> new OnlinePlayer(connection.javaUuid(), connection.javaUsername(), null))
                .toList();
    }

    @Override
    public String address() {
        var bedrock = GeyserImpl.getInstance().config().bedrock();
        return NetworkPlatform.address(bedrock.address(), bedrock.port());
    }
}
