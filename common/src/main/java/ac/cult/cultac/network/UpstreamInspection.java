package ac.cult.cultac.network;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.platform.api.Platform;
import ac.cult.cultac.utils.anticheat.LogUtil;
import io.netty.buffer.ByteBuf;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jetbrains.annotations.Nullable;

/**
 * A Java connection that a CultAC Geyser extension already inspects as a Bedrock session, announced to the CultAC on
 * the server or proxy behind it so the player is not inspected twice from Geyser's Java projection.
 *
 * <p>The extension appends a marker to its handshake's server address: a time, a random nonce and an HMAC-SHA256 over
 * both and the rest of the handshake, keyed with {@code network.secret}. The receiver strips any marker before the
 * server reads the handshake, and leaves the connection uninspected only for a valid one: same explicit secret,
 * within {@link #WINDOW_MILLIS}, nonce never seen before. Without an explicit secret on either side nothing is marked
 * or accepted. The secret is the only thing standing between a client and an uninspected session, so it must stay as
 * private as a proxy forwarding secret.
 */
public final class UpstreamInspection {
    static final String MARKER = "\u0000cultac-inspected\u0000";
    private static final long WINDOW_MILLIS = 30_000;
    private static final int NONCE_BYTES = 12, MAC_BYTES = 16, MAX_HOST = 255;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, Long> SEEN = new LinkedHashMap<>();
    private static volatile boolean warnedTooLong;
    private static volatile @Nullable Consumer<CultConnection> inspected;

    private UpstreamInspection() {}

    /**
     * Calls {@code listener} for each connection left to a Geyser extension, on that connection's thread while its
     * handshake is read; null stops the calls.
     */
    public static void onInspected(@Nullable Consumer<CultConnection> listener) {
        inspected = listener;
    }

    /**
     * The handshake frame to process in place of {@code frame} (packet ID then payload, as CultAC's decoder reads
     * it): marked by a Geyser extension for a Bedrock session, stripped (and the connection left uninspected when
     * valid) elsewhere. Returns {@code frame} unchanged when there is nothing to do.
     */
    public static ByteBuf handshake(CultConnection connection, ByteBuf frame) {
        Handshake handshake = Handshake.read(frame);
        if (handshake == null) return frame;
        byte[] key = secret();
        if (CultAPI.INSTANCE.getPlatform() == Platform.GEYSER) {
            if (key == null || connection.bedrockBridge() == null || handshake.intent < 2) return frame;
            return mark(frame, handshake, key);
        }
        return unmark(connection, frame, handshake, key);
    }

    /** The extension's side: the handshake with its server address marked. */
    static ByteBuf mark(ByteBuf frame, Handshake handshake, byte[] key) {
        String marked = handshake.host + MARKER + token(key, handshake, handshake.host, System.currentTimeMillis());
        if (marked.length() > MAX_HOST) {
            if (!warnedTooLong)
                LogUtil.warn("Not marking Bedrock sessions as inspected: the server address is too long");
            warnedTooLong = true;
            return frame;
        }
        return handshake.rewrite(frame, marked);
    }

    /** The receiving side: the handshake with any mark stripped, the connection left to the extension when valid. */
    static ByteBuf unmark(CultConnection connection, ByteBuf frame, Handshake handshake, byte @Nullable [] key) {
        int marker = handshake.host.indexOf(MARKER);
        if (marker < 0) return frame;
        String host = handshake.host.substring(0, marker);
        String token = handshake.host.substring(marker + MARKER.length());
        if (key != null && valid(key, handshake, host, token)) {
            connection.excludeInspectedUpstream();
            LogUtil.info("Leaving " + connection.channel().remoteAddress()
                    + " to the CultAC Geyser extension that inspects its Bedrock session");
            Consumer<CultConnection> listener = inspected;
            if (listener != null) {
                try {
                    listener.accept(connection);
                } catch (RuntimeException failure) {
                    LogUtil.error(
                            "Could not serve the companion bridge to "
                                    + connection.channel().remoteAddress(),
                            failure);
                }
            }
        } else {
            LogUtil.warn("Inspecting " + connection.channel().remoteAddress()
                    + ", whose handshake claims an inspected Bedrock session without a valid mark");
        }
        return handshake.rewrite(frame, host);
    }

    /** The explicitly configured network secret; a derived one never marks or accepts a session. */
    static byte @Nullable [] secret() {
        String environment = System.getenv("CULTAC_NETWORK_SECRET");
        String configured = environment != null && !environment.isBlank()
                ? environment
                : CultAPI.INSTANCE.getConfigManager().getConfig().getStringElse("network.secret", "");
        configured = configured == null ? "" : configured.strip();
        return configured.length() < 16 ? null : configured.getBytes(StandardCharsets.UTF_8);
    }

    private static String token(byte[] key, Handshake handshake, String host, long time) {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        ByteBuffer token = ByteBuffer.allocate(8 + NONCE_BYTES + MAC_BYTES);
        token.putLong(time).put(nonce).put(mac(key, handshake, host, time, nonce));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token.array());
    }

    private static boolean valid(byte[] key, Handshake handshake, String host, String encoded) {
        byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(encoded);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        if (bytes.length != 8 + NONCE_BYTES + MAC_BYTES) return false;
        ByteBuffer token = ByteBuffer.wrap(bytes);
        long time = token.getLong();
        byte[] nonce = new byte[NONCE_BYTES];
        token.get(nonce);
        byte[] mac = new byte[MAC_BYTES];
        token.get(mac);
        long now = System.currentTimeMillis();
        if (Math.abs(now - time) > WINDOW_MILLIS) return false;
        if (!MessageDigest.isEqual(mac, mac(key, handshake, host, time, nonce))) return false;
        String id = Base64.getEncoder().encodeToString(nonce);
        synchronized (SEEN) {
            for (Iterator<Long> times = SEEN.values().iterator(); times.hasNext(); ) {
                if (now - times.next() > 2 * WINDOW_MILLIS) times.remove();
                else break;
            }
            return SEEN.putIfAbsent(id, now) == null;
        }
    }

    private static byte[] mac(byte[] key, Handshake handshake, String host, long time, byte[] nonce) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update("cultac-inspected/1".getBytes(StandardCharsets.UTF_8));
            mac.update(ByteBuffer.allocate(16)
                    .putInt(handshake.protocol)
                    .putInt(handshake.port)
                    .putInt(handshake.intent)
                    .putInt(host.length())
                    .array());
            mac.update(host.getBytes(StandardCharsets.UTF_8));
            mac.update(ByteBuffer.allocate(8).putLong(time).array());
            mac.update(nonce);
            byte[] full = mac.doFinal();
            byte[] truncated = new byte[MAC_BYTES];
            System.arraycopy(full, 0, truncated, 0, MAC_BYTES);
            return truncated;
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HmacSHA256 is unavailable", unavailable);
        }
    }

    /** The handshake's fields, read without moving the frame's indices. */
    record Handshake(int protocol, String host, int port, int intent, int end) {
        static @Nullable Handshake read(ByteBuf frame) {
            try {
                int index = frame.readerIndex();
                int[] cursor = {index};
                if (varInt(frame, cursor) != 0) return null;
                int protocol = varInt(frame, cursor);
                int length = varInt(frame, cursor);
                if (length < 0 || length > 32767 * 3 || cursor[0] + length > frame.writerIndex()) return null;
                String host = frame.toString(cursor[0], length, StandardCharsets.UTF_8);
                cursor[0] += length;
                if (cursor[0] + 2 > frame.writerIndex()) return null;
                int port = frame.getUnsignedShort(cursor[0]);
                cursor[0] += 2;
                int intent = varInt(frame, cursor);
                return new Handshake(protocol, host, port, intent, cursor[0]);
            } catch (RuntimeException malformed) {
                return null;
            }
        }

        ByteBuf rewrite(ByteBuf frame, String newHost) {
            ByteBuf output = frame.alloc().buffer(frame.readableBytes() + newHost.length() * 3);
            writeVarInt(output, 0);
            writeVarInt(output, protocol);
            byte[] host = newHost.getBytes(StandardCharsets.UTF_8);
            writeVarInt(output, host.length);
            output.writeBytes(host);
            output.writeShort(port);
            writeVarInt(output, intent);
            output.writeBytes(frame, end, frame.writerIndex() - end);
            frame.release();
            return output;
        }

        private static int varInt(ByteBuf frame, int[] cursor) {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                byte next = frame.getByte(cursor[0]++);
                value |= (next & 0x7F) << shift;
                if ((next & 0x80) == 0) return value;
            }
            throw new IllegalArgumentException("VarInt too long");
        }

        private static void writeVarInt(ByteBuf output, int value) {
            while ((value & ~0x7F) != 0) {
                output.writeByte((value & 0x7F) | 0x80);
                value >>>= 7;
            }
            output.writeByte(value);
        }
    }
}
