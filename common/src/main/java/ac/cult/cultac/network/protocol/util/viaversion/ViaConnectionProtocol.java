package ac.cult.cultac.network.protocol.util.viaversion;

import com.viaversion.viaversion.api.platform.ViaChannelHandler;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInboundHandler;
import io.netty.channel.ChannelOutboundHandler;
import java.util.Map;

/** Reads the original handshake from Via on this physical connection, never a UUID lookup. */
public final class ViaConnectionProtocol {
    private ViaConnectionProtocol() {}

    /** -1 means no translator; 0 means its original handshake is not known yet. */
    public static int originalProtocol(Channel channel) {
        // Plugins such as ProtocolLib hand out channel wrappers; Via keys its connection on the pipeline owner.
        channel = channel.pipeline().channel();
        // Match Via's codecs by its handler interface: platforms bring their own codec classes (ViaSponge's encoder
        // is a SpongeEncodeHandler, not a ViaEncodeHandler).
        ViaChannelHandler decoder = null;
        ViaChannelHandler encoder = null;
        for (Map.Entry<String, ChannelHandler> entry : channel.pipeline()) {
            if (!(entry.getValue() instanceof ViaChannelHandler via)) continue;
            if (decoder == null && via instanceof ChannelInboundHandler) decoder = via;
            if (encoder == null && via instanceof ChannelOutboundHandler) encoder = via;
        }
        if (decoder == null && encoder == null) return -1;
        if (decoder == null
                || encoder == null
                || decoder.connection() != encoder.connection()
                || decoder.connection().getChannel() != channel) {
            throw new IllegalStateException("Via codecs do not belong to this physical connection");
        }
        var original = decoder.connection().getProtocolInfo().protocolVersion();
        return original == null || original.getOriginalVersion() <= 0 ? 0 : original.getOriginalVersion();
    }
}
