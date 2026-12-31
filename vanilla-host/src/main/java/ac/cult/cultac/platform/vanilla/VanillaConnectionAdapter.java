package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.network.PlatformConnection;
import ac.cult.cultac.network.codec.ConnectionModelValues;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.protocol.util.viaversion.ViaConnectionProtocol;
import ac.cult.cultac.network.protocol.util.viaversion.ViaVersionUtil;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.LogUtil;
import com.mojang.authlib.GameProfile;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import java.lang.reflect.Method;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jetbrains.annotations.Nullable;

/** One vanilla server connection: its profile, player and native protocol, read from the game itself. */
public final class VanillaConnectionAdapter implements PlatformConnection {
    private static final ProtocolVersion NATIVE_PROTOCOL = ProtocolVersion.of(SharedConstants.getProtocolVersion());
    private static final Method CONFIGURATION_PROFILE = configurationProfile();
    private static final String OUTDATED_CLIENT = "Outdated client! Please use Minecraft 1.21.2 or newer.";
    private final Connection connection;
    private final Channel channel;
    private final ConnectionModelValues model = new ConnectionModelValues(ProtocolCodecs.decoder());

    /** {@code channel} is the pipeline channel that holds the connection, never a field another mod may replace. */
    public VanillaConnectionAdapter(Connection connection, Channel channel) {
        this.connection = Objects.requireNonNull(connection);
        this.channel = Objects.requireNonNull(channel);
    }

    @Override
    public ConnectionModelValues modelValues() {
        return model;
    }

    @Override
    public ProtocolVersion getObservedProtocol() {
        return NATIVE_PROTOCOL;
    }

    @Override
    public ProtocolVersion getClientProtocol() {
        if (authenticatedProfile() == null) return null;
        int protocol = ViaVersionUtil.isAvailable() ? ViaConnectionProtocol.originalProtocol(channel) : -1;
        if (protocol == -1) protocol = SharedConstants.getProtocolVersion();
        protocol = ProtocolVersion.canonical(protocol);
        if (protocol < 768 || protocol > ProtocolVersion.NEWEST.protocol()) return null;
        return ProtocolVersion.of(protocol);
    }

    @Override
    public boolean disconnectOutdatedClient() {
        if (!ViaVersionUtil.isAvailable()) return false;
        int protocol = ViaConnectionProtocol.originalProtocol(channel);
        if (protocol <= 0 || protocol >= ClientVersion.V_1_21_2.getProtocolVersion()) return false;
        if (CultAPI.INSTANCE.getConfigManager().failsOpen()) {
            User.Profile profile = authenticatedProfile();
            LogUtil.warn("Not inspecting " + (profile == null ? "a client" : profile.getName()) + "; protocol "
                    + protocol + " is older than 1.21.2");
            return true;
        }
        disconnect(Component.text(OUTDATED_CLIENT));
        return true;
    }

    @Override
    public User.Profile authenticatedProfile() {
        if (connection.getPacketListener() instanceof ServerGamePacketListenerImpl listener
                && listener.player != null) {
            GameProfile profile = listener.player.getGameProfile();
            return new User.Profile(listener.player.getUUID(), profile.name());
        }
        if (connection.getPacketListener() instanceof ServerConfigurationPacketListenerImpl listener) {
            try {
                var profile = (GameProfile) CONFIGURATION_PROFILE.invoke(listener);
                return profile == null ? null : new User.Profile(profile.id(), profile.name());
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot read the authenticated profile", failure);
            }
        }
        return null;
    }

    @Override
    public PlayerBinding playerBinding() {
        if (!(connection.getPacketListener() instanceof ServerGamePacketListenerImpl listener)
                || listener.player == null) return null;
        ServerPlayer player = listener.player;
        return new PlayerBinding() {
            @Override
            public PlatformPlayer player() {
                return CultAPI.INSTANCE.getPlatformPlayerFactory().getFromNativePlayerType(player);
            }

            @Override
            public boolean isCurrent() {
                return connection(player) == connection;
            }

            @Override
            public boolean matches(Object candidate) {
                return candidate instanceof ServerPlayer other && VanillaPlayer.sameLogin(other, player);
            }

            @Override
            public void initialize(CultPlayer target) {
                initializePlayer(target, player);
            }
        };
    }

    @Override
    public void disconnect(Component reason) {
        var nativeReason = VanillaText.toNative(reason);
        var listener = connection.getPacketListener();
        // Connection.disconnect only closes the channel; the packet listeners send the reason first.
        if (listener instanceof ServerGamePacketListenerImpl game) {
            VanillaServer.get().execute(() -> game.disconnect(nativeReason));
        } else if (listener instanceof ServerConfigurationPacketListenerImpl configuration) {
            VanillaServer.get().execute(() -> configuration.disconnect(nativeReason));
        } else {
            connection.disconnect(nativeReason);
        }
    }

    @Override
    public void sendMessage(Component message) {
        if (connection.getPacketListener() instanceof ServerGamePacketListenerImpl listener
                && listener.player != null
                && connection(listener.player) == connection) {
            listener.player.sendSystemMessage(VanillaText.toNative(message));
        }
    }

    /** The pipeline channel that owns {@code connection}'s handler, which a proxying mod cannot replace. */
    public static @Nullable Channel channel(Connection connection) {
        Channel advertised = VanillaReflection.channel(connection);
        ChannelHandlerContext context = advertised == null ? null : advertised.pipeline().context(connection);
        return context == null ? null : context.channel();
    }

    public static @Nullable Connection connection(ServerPlayer player) {
        return VanillaReflection.connection(player);
    }

    private static void initializePlayer(CultPlayer target, ServerPlayer player) {
        target.entityID = player.getId();
        ServerLevel level = player.level();
        target.gamemode = GameMode.valueOf(player.gameMode.getGameModeForPlayer().name());
        target.dimension = VanillaIdentifiers.resourceKey(level.dimension());
        target.world = target.dimension;
        var dimensions = level.getServer().registryAccess().lookupOrThrow(Registries.DIMENSION_TYPE);
        var dimension = target.getWorldRegistries().dimension(dimensions.getId(level.dimensionType()));
        target.compensatedWorld.setLastClientboundDimension(target.world, dimension.dimension());
        target.compensatedWorld.setDimension(target.world, dimension);
    }

    private static Method configurationProfile() {
        try {
            Method method = ServerConfigurationPacketListenerImpl.class.getDeclaredMethod("playerProfile");
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot resolve the configuration profile", failure);
        }
    }
}
