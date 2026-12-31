package ac.cult.cultac.utils.data;

import java.util.HashMap;
import java.util.Map;

/**
 * Marlow's Crystal Optimizer on this client: the version it announces on {@link #VERSION_CHANNEL} when it joins a
 * server, and the end crystals it stops showing after the player's attacks.
 *
 * <p>Each version acts once an attack it judges to break the crystal is sent (base attack damage, weapon, strength
 * and weakness above zero, see {@link #onCrystalAttack}):
 *
 * <ul>
 *   <li>before 1.1.0 it removes the crystal on the client only, and the rest of the tick keeps the same hit result;
 *   <li>from 1.1.0 ({@link Mode#REPICK}) it also replaces Minecraft#hitResult with Entity#pick among blocks, so the
 *       tick's later clicks use, place on or dig what is behind the crystal, or nothing;
 *   <li>from 2.0.0 ({@link Mode#KEPT}) it keeps the crystal under the crosshair for the tick of the attack and the 29
 *       after it: an attack then aims at an end crystal behind it, and Minecraft#startUseItem aims the hand holding an
 *       end crystal at obsidian or bedrock behind it with air above, while a hand without one still uses the crystal.
 * </ul>
 *
 * A server's {@code marlowcrystal:opt_out} switches the mod off until the client disconnects; the client confirms it
 * on {@link #OPT_OUT_ACK_CHANNEL}.
 */
public final class ClientCrystalOptimizer {
    public static final String VERSION_CHANNEL = "marlowcrystal:version";
    public static final String OPT_OUT_ACK_CHANNEL = "marlowcrystal:opt_out_ack";

    /** KeptCrystals#HIDDEN_TICKS. */
    static final long HIDDEN_TICKS = 30;
    /** Crystals the player attacked within {@link #HIDDEN_TICKS}; more than this many are forgotten oldest first. */
    static final int MAX_HIDDEN = 64;

    public enum Mode {
        NONE,
        REPICK,
        KEPT
    }

    private volatile Mode announced = Mode.NONE;
    private volatile boolean optedOut;
    private final Map<Integer, Long> hiddenAt = new HashMap<>();

    /** The optimizer behaviour this client runs. */
    public Mode mode() {
        return optedOut ? Mode.NONE : announced;
    }

    /** A payload on {@link #VERSION_CHANNEL}: VarInt major, minor and patch lead it in every version. */
    public void onVersion(byte[] payload) {
        int[] cursor = {0};
        int major = readVarInt(payload, cursor);
        int minor = readVarInt(payload, cursor);
        if (major < 0 || minor < 0) return;
        if (major >= 2) announced = Mode.KEPT;
        else if (major == 1 && minor >= 1) announced = Mode.REPICK;
        else announced = Mode.NONE;
    }

    /** A payload on {@link #OPT_OUT_ACK_CHANNEL}. */
    public void onOptOutAck() {
        optedOut = true;
    }

    /**
     * An attack on end crystal {@code entityId} in client tick {@code tick}. The optimizer hides only the crystals it
     * judges the attack breaks; CultAC tracks neither the held weapon's attack_damage modifiers nor Strength and Weakness,
     * so every attacked crystal counts as hidden.
     */
    public void onCrystalAttack(int entityId, long tick) {
        hiddenAt.values().removeIf(at -> tick - at >= HIDDEN_TICKS);
        if (hiddenAt.size() >= MAX_HIDDEN && !hiddenAt.containsKey(entityId)) return;
        hiddenAt.putIfAbsent(entityId, tick);
    }

    /** Whether the optimizer still hides end crystal {@code entityId} in client tick {@code tick}. */
    public boolean isHidden(int entityId, long tick) {
        Long at = hiddenAt.get(entityId);
        return at != null && tick - at < HIDDEN_TICKS;
    }

    /** FriendlyByteBuf#readVarInt over {@code bytes} from {@code cursor[0]}; -1 when it ends first or runs too long. */
    private static int readVarInt(byte[] bytes, int[] cursor) {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            if (cursor[0] >= bytes.length) return -1;
            byte b = bytes[cursor[0]++];
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
        }
        return -1;
    }
}
