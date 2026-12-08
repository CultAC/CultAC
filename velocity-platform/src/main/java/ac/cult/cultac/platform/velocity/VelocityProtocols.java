package ac.cult.cultac.platform.velocity;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.kyori.adventure.text.Component;

/** The native codec format and the original handshake belong to one physical client channel. */
final class VelocityProtocols {
    record Versions(ProtocolVersion observed, ProtocolVersion client) {}

    static final ProtocolVersion NEWEST = ProtocolVersion.values()[ProtocolVersion.values().length - 1];

    private VelocityProtocols() {}

    static boolean disconnectUnsupportedClient(Player player, Channel channel) {
        // Check the client's original protocol before resolving Cult's supported wire formats.
        var pipeline = channel.pipeline();
        ChannelHandler viaDecoder = pipeline.get("via-decoder");
        ChannelHandler viaEncoder = pipeline.get("via-encoder");
        int protocol = viaDecoder != null && viaEncoder != null
                ? originalVersion(viaDecoder, viaEncoder, channel)
                : player.getProtocolVersion().getProtocol();
        if (ProtocolVersion.canonical(protocol) > NEWEST.protocol()) {
            VelocityTransport.refuse(
                    player,
                    VelocityTransport.REFUSED,
                    "client protocol " + protocol + " is newer than CultAC supports (" + NEWEST.protocol() + ")",
                    null);
            return true;
        }
        if (protocol >= ClientVersion.V_1_21_2.getProtocolVersion()) return false;
        VelocityTransport.refuse(
                player,
                Component.text("Outdated client! Please use Minecraft 1.21.2 or newer."),
                "client protocol " + protocol + " is older than 1.21.2",
                null);
        return true;
    }

    static Versions read(Player player, Channel channel) {
        var pipeline = channel.pipeline();
        ProtocolVersion decoded = codecVersion(pipeline.get("minecraft-decoder"));
        ProtocolVersion encoded = codecVersion(pipeline.get("minecraft-encoder"));
        if (decoded != encoded) {
            throw new IllegalStateException("Velocity client codec formats disagree: " + decoded + " / " + encoded);
        }
        // A Velocity that knows 26.4 by its second number gives that number for the player and for its codecs.
        if (player.getProtocolVersion() == null
                || ProtocolVersion.canonical(player.getProtocolVersion().getProtocol()) != decoded.protocol()) {
            throw new IllegalStateException("Velocity player protocol differs from its physical codecs");
        }
        ChannelHandler viaDecoder = pipeline.get("via-decoder");
        ChannelHandler viaEncoder = pipeline.get("via-encoder");
        if (viaDecoder == null && viaEncoder == null) return new Versions(decoded, decoded);
        if (viaDecoder == null || viaEncoder == null) {
            throw new IllegalStateException("Incomplete Velocity Via codec pair");
        }
        return new Versions(decoded, ProtocolVersion.of(originalVersion(viaDecoder, viaEncoder, channel)));
    }

    private static int originalVersion(ChannelHandler viaDecoder, ChannelHandler viaEncoder, Channel channel) {
        try {
            Object decoderConnection = invoke(viaDecoder, "connection");
            Object encoderConnection = invoke(viaEncoder, "connection");
            if (decoderConnection != encoderConnection || invoke(decoderConnection, "getChannel") != channel) {
                throw new IllegalStateException("Velocity Via codecs do not own this exact client channel");
            }
            if (!Boolean.FALSE.equals(invoke(decoderConnection, "isClientSide"))) {
                throw new IllegalStateException("Backend Via connection on a Velocity client pipeline");
            }
            Object info = invoke(decoderConnection, "getProtocolInfo");
            Object original = invoke(info, "protocolVersion");
            return (int) invoke(original, "getOriginalVersion");
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Unsupported physical Velocity Via protocol identity", failure);
        }
    }

    private static ProtocolVersion codecVersion(ChannelHandler codec) {
        if (codec == null) throw new IllegalStateException("Missing Velocity Minecraft codec");
        try {
            // Velocity's MinecraftConnection.setProtocolVersion updates both registry.version fields.
            // Read the format actually used by each codec rather than a backend/server version hint.
            Field registryField = codec.getClass().getDeclaredField("registry");
            registryField.setAccessible(true);
            Object registry = registryField.get(codec);
            Field versionField = registry.getClass().getField("version");
            Object version = versionField.get(registry);
            return ProtocolVersion.of((int) invoke(version, "getProtocol"));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Unsupported Velocity Minecraft codec protocol boundary", failure);
        }
    }

    private static Object invoke(Object target, String name) throws ReflectiveOperationException {
        Method method = target.getClass().getMethod(name);
        return method.invoke(target);
    }
}
