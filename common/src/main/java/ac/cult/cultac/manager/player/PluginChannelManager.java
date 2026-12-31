package ac.cult.cultac.manager.player;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.exploit.ExploitC;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.ClientClassification;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import ac.cult.cultac.utils.data.ClientCrystalOptimizer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.Getter;

/**
 * The plugin channels a client declared with minecraft:register (removed again by minecraft:unregister), and the
 * channels it actually sent payloads on.
 */
@Getter
public class PluginChannelManager extends CultProcessor implements CheckListener {
    /** Distinct channels a client may send payloads on before ExploitC flags it. */
    static final int MAX_PAYLOAD_CHANNELS = 96;
    /** Declared channels kept; Velocity accepts up to 1024 from one client, and declaring many is legitimate. */
    static final int MAX_REGISTERED_CHANNELS = 1024;
    /** Longest declared channel name kept, so declared names hold at most a bounded amount of memory. */
    static final int MAX_REGISTERED_CHANNEL_LENGTH = 256;
    /** Vanilla's {@code DiscardedPayload} bound; a larger payload on a channel it covers flags ExploitC. */
    static final int MAX_PAYLOAD_BYTES = 32767;
    /** Largest channel list forwarded to the backend; a larger one is recorded but withheld. */
    static final int MAX_FORWARDED_CHANNEL_LIST_BYTES = 8192;

    private static final int MAX_VERBOSE_CHANNEL_LENGTH = 64;
    /** A namespaced identifier in the characters vanilla allows. */
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public PluginChannelManager(CultPlayer cultPlayer) {
        super(cultPlayer);
    }

    private final Set<String> registeredChannels = ConcurrentHashMap.newKeySet();
    private final Set<String> payloadChannels = ConcurrentHashMap.newKeySet();

    @Getter(AccessLevel.NONE)
    private final int[] channelTypeCounts = new int[ClientClassification.Type.values().length];
    @Getter(AccessLevel.NONE)
    private final int[] channelFamilyCounts = new int[ClientClassification.Type.values().length];

    private String brand = null;
    private volatile ClientClassification.Type channelType = ClientClassification.Type.UNSET;
    private volatile List<ClientClassification.Type> channelTypes = List.of();

    @CultPacketHandler
    public void onCustomPayload(
            PacketReceiveEvent<ServerboundCustomPayload> event, CultPlayer player, ServerboundCustomPayload packet) {
        if (event.isCancelled()) {
            return;
        }
        String channel = packet.channel();
        handle(channel, event.getPacket().data(), event);
    }

    @CultPacketHandler("serverbound.configuration_acknowledged")
    public void onConfigurationAcknowledged(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        player.interpolationOptIn.configurationAcknowledged();
    }

    public void handle(String channelName, byte[] payload, PacketReceiveEvent event) {
        if (SmoketestControlBridge.enabled()) {
            if (SmoketestControlBridge.handle(player, channelName, payload)) {
                return;
            }
            if (SmoketestSnapshotBridge.handle(player, channelName, payload)) {
                return;
            }
            if (SmoketestBlockEvidenceBridge.handle(player, channelName, payload)) {
                return;
            }
        }

        boolean channelList = isRegister(channelName) || isUnregister(channelName);
        if (!isModList(channelName) && payload.length > MAX_PAYLOAD_BYTES) {
            player.checkManager
                    .getListener(ExploitC.class)
                    .flag(() -> oversizedVerbose(channelName, payload, channelList));
            event.setCancelled(true);
            player.onPacketCancel();
            return;
        }
        boolean play = event != null && event.getPhase() == ConnectionPhase.PLAY;
        if (isRegister(channelName)) {
            for (String channel : channelList(payload)) {
                if (play && player.interpolationOptIn.channelChanged(channel, true)) {
                    player.compensatedEntities.useLinearInterpolationHandlers();
                }
                handleChannelRegistered(channel);
            }
            withholdLargeChannelList(payload, event);
            return;
        }
        if (isUnregister(channelName)) {
            for (String channel : channelList(payload)) {
                if (play) player.interpolationOptIn.channelChanged(channel, false);
                handleChannelUnregistered(channel);
            }
            withholdLargeChannelList(payload, event);
            return;
        }
        if (!isBrand(channelName) && !handlePayloadChannel(channelName, payload.length)) {
            return;
        }
        if (ClientCrystalOptimizer.VERSION_CHANNEL.equals(channelName)) {
            player.crystalOptimizer.onVersion(payload);
        } else if (ClientCrystalOptimizer.OPT_OUT_ACK_CHANNEL.equals(channelName)) {
            player.crystalOptimizer.onOptOutAck();
        }
        // handle the brand
        if (isBrand(channelName) && payload.length > 0) {
            if (this.brand != null) {
                // TODO: Brand spoof check again
                // player.checkManager.getListener(BrandSpoofA.class).flag("Sent multiple brands");
                return;
            }
            updateBrand(readBrandPayload(payload));
        }
    }

    /**
     * A channel list over the forwarding cap is recorded here but not forwarded: a backend limits how many channels
     * one client may register and disconnects past that limit, and lists of this size can exceed it.
     */
    private void withholdLargeChannelList(byte[] payload, PacketReceiveEvent event) {
        if (event == null || payload.length <= MAX_FORWARDED_CHANNEL_LIST_BYTES) return;
        event.setCancelled(true);
        player.onPacketCancel();
    }

    /** A channel the client declared it listens on. */
    public void handleChannelRegistered(String channel) {
        if (channel == null
                || channel.isBlank()
                || channel.length() > MAX_REGISTERED_CHANNEL_LENGTH
                || registeredChannels.size() >= MAX_REGISTERED_CHANNELS) {
            return;
        }
        if (registeredChannels.add(channel)) updateChannelType(channel, 1);
    }

    public void handleChannelUnregistered(String channel) {
        if (channel == null || channel.isBlank()) {
            return;
        }
        if (registeredChannels.remove(channel)) updateChannelType(channel, -1);
    }

    private void updateChannelType(String channel, int delta) {
        ClientClassification.Type family = ClientClassification.channelFamily(channel);
        if (family != ClientClassification.Type.UNSET) {
            channelFamilyCounts[family.ordinal()] += delta;
            List<ClientClassification.Type> families = new ArrayList<>();
            for (ClientClassification.Type candidate : ClientClassification.Type.values()) {
                if (channelFamilyCounts[candidate.ordinal()] != 0) families.add(candidate);
            }
            channelTypes = List.copyOf(families);
        }
        ClientClassification.Type type = ClientClassification.channelType(channel);
        if (type == ClientClassification.Type.UNSET) return;
        channelTypeCounts[type.ordinal()] += delta;
        ClientClassification.Type result = ClientClassification.Type.UNSET;
        for (ClientClassification.Type candidate : ClientClassification.Type.values()) {
            if (channelTypeCounts[candidate.ordinal()] == 0) continue;
            if (result != ClientClassification.Type.UNSET) {
                result = ClientClassification.Type.UNKNOWN;
                break;
            }
            result = candidate;
        }
        channelType = result;
    }

    /** Records a channel the client sent a payload on; false when ExploitC flagged it instead. */
    private boolean handlePayloadChannel(String channel, int length) {
        if (channel.isBlank() || payloadChannels.contains(channel)) {
            return true;
        }
        int total = payloadChannels.size() + 1;
        if (total > MAX_PAYLOAD_CHANNELS) {
            player.checkManager
                    .getListener(ExploitC.class)
                    .flag(() -> "Too many plugin channels used: " + total + ", " + verboseChannel(channel) + ", "
                            + length + " bytes");
            return false;
        }
        payloadChannels.add(channel);
        return true;
    }

    /** Every channel the client declared or used, sorted. */
    public SortedSet<String> channels() {
        SortedSet<String> channels = new TreeSet<>(registeredChannels);
        channels.addAll(payloadChannels);
        return channels;
    }

    private static boolean isBrand(String channel) {
        return "minecraft:brand".equals(channel);
    }

    /** Vanilla bounds a mod list by its mod and property counts, which the codec applies, not by bytes. */
    private static boolean isModList(String channel) {
        return "minecraft:mod_list".equals(channel);
    }

    private static boolean isRegister(String channel) {
        return "minecraft:register".equals(channel) || "REGISTER".equals(channel);
    }

    private static boolean isUnregister(String channel) {
        return "minecraft:unregister".equals(channel) || "UNREGISTER".equals(channel);
    }

    /** The NUL-separated channel ids of a register or unregister payload. */
    static List<String> channelList(byte[] payload) {
        List<String> channels = new ArrayList<>();
        for (String channel : new String(payload, StandardCharsets.UTF_8).split("\0")) {
            if (!channel.isBlank()) channels.add(channel);
        }
        return channels;
    }

    static String oversizedVerbose(String channel, byte[] payload, boolean channelList) {
        StringBuilder verbose = new StringBuilder("Plugin message data too large: ")
                .append(payload.length)
                .append(" bytes");
        if (channelList) verbose.append(", ").append(channelCount(payload)).append(" channels");
        return verbose.append(", ").append(channelList ? channel : verboseChannel(channel)).toString();
    }

    /** The channel as a verbose shows it: a well-formed identifier, cut to a bounded length. */
    private static String verboseChannel(String channel) {
        if (!IDENTIFIER.matcher(channel).matches()) return "malformed channel";
        return channel.length() <= MAX_VERBOSE_CHANNEL_LENGTH
                ? channel
                : channel.substring(0, MAX_VERBOSE_CHANNEL_LENGTH) + "...";
    }

    /** The non-empty NUL-separated entries of a register or unregister payload. */
    static int channelCount(byte[] payload) {
        int count = 0;
        boolean inEntry = false;
        for (byte b : payload) {
            if (b == 0) {
                inEntry = false;
            } else if (!inEntry) {
                inEntry = true;
                count++;
            }
        }
        return count;
    }

    private void updateBrand(String brand) {
        if (brand == null || brand.isBlank() || this.brand != null) {
            return;
        }
        this.brand = CultAPI.INSTANCE.getConfigManager().simplifyBrand(brand);
    }

    private String readBrandPayload(byte[] data) {
        byte[] minusLength = new byte[data.length - 1];
        System.arraycopy(data, 1, minusLength, 0, minusLength.length);
        return new String(minusLength);
    }
}
