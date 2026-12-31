package ac.cult.cultac.network.codec;

import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.function.Consumer;

/**
 * A 1.21.11 golden apple with added components, in ItemStack's packet framing, and container clicks claiming it as
 * HashedStack writes them: the item, the count and the patch's added and removed component types.
 */
public final class GoldenAppleWire {
    private static final int GOLDEN_APPLE = 986;
    private static final int CUSTOM_NAME = 6;
    private static final int ITEM_NAME = 9;
    private static final int ITEM_MODEL = 10;
    private static final int FOOD = 23;
    private static final int CONSUMABLE = 24;
    private static final int USE_COOLDOWN = 26;
    private static final int PROFILE = 68;
    /** The added types of {@link #stack} with its names. */
    private static final int[] NAMED = {CONSUMABLE, FOOD, CUSTOM_NAME, PROFILE, ITEM_NAME, USE_COOLDOWN, ITEM_MODEL};

    private GoldenAppleWire() {}

    /** Two apples with a profile, a use cooldown, a consumable, a model and food, and with names when {@code named}. */
    public static String stack(boolean named) {
        return hex(out -> {
            Wire.writeVarInt(out, 2);
            Wire.writeVarInt(out, GOLDEN_APPLE);
            Wire.writeVarInt(out, named ? NAMED.length : NAMED.length - 2);
            Wire.writeVarInt(out, 0);
            // A profile with no name, id, property or skin patch.
            Wire.writeVarInt(out, PROFILE);
            out.writeZero(8);
            Wire.writeVarInt(out, USE_COOLDOWN);
            out.writeFloat(5.0F);
            out.writeBoolean(true);
            Wire.writeString(out, "example:golden_head", 32767);
            // Consume time, eat animation, sound, particles and no effect.
            Wire.writeVarInt(out, CONSUMABLE);
            out.writeFloat(1.5F);
            Wire.writeVarInt(out, 1);
            Wire.writeVarInt(out, 668);
            out.writeBoolean(true);
            Wire.writeVarInt(out, 0);
            Wire.writeVarInt(out, ITEM_MODEL);
            Wire.writeString(out, "minecraft:player_head", 32767);
            Wire.writeVarInt(out, FOOD);
            Wire.writeVarInt(out, 4);
            out.writeFloat(2.0F);
            out.writeBoolean(true);
            if (!named) return;
            for (int type : new int[] {CUSTOM_NAME, ITEM_NAME}) {
                Wire.writeVarInt(out, type);
                // An NBT string tag.
                out.writeByte(8);
                out.writeShort("Test Head".length());
                out.writeCharSequence("Test Head", java.nio.charset.StandardCharsets.UTF_8);
            }
        });
    }

    /** A HashedStack of plain golden apples. */
    public static String plain(int count) {
        return claim(count);
    }

    /** A HashedStack of the two apples of {@link #stack} with its names. */
    public static String named() {
        return claim(2, NAMED);
    }

    /** A HashedStack of two golden apples that names no component type. */
    public static String untyped() {
        return claim(2);
    }

    /** A HashedStack that adds no component and removes {@code removed}. */
    public static String removing(int count, int removed) {
        return hex(out -> {
            out.writeBoolean(true);
            Wire.writeVarInt(out, GOLDEN_APPLE);
            Wire.writeVarInt(out, count);
            Wire.writeVarInt(out, 0);
            Wire.writeVarInt(out, 1);
            Wire.writeVarInt(out, removed);
        });
    }

    /** No stack. */
    public static final String NONE = "00";

    /**
     * A PICKUP on {@code slot} with the left button: {@code changed} is the HashedStack the slot holds afterwards, or
     * null when the click changes no slot, and {@code carried} the cursor's.
     */
    public static String click(int stateId, int slot, String changed, String carried) {
        return hex(out -> {
            Wire.writeVarInt(out, 0);
            Wire.writeVarInt(out, stateId);
            out.writeShort(slot);
            out.writeByte(0);
            Wire.writeVarInt(out, 0);
            Wire.writeVarInt(out, changed == null ? 0 : 1);
            if (changed != null) {
                out.writeShort(slot);
                out.writeBytes(ByteBufUtil.decodeHexDump(changed));
            }
            out.writeBytes(ByteBufUtil.decodeHexDump(carried));
        });
    }

    private static String claim(int count, int... added) {
        return hex(out -> {
            out.writeBoolean(true);
            Wire.writeVarInt(out, GOLDEN_APPLE);
            Wire.writeVarInt(out, count);
            Wire.writeVarInt(out, added.length);
            for (int type : added) {
                Wire.writeVarInt(out, type);
                // The component's hash, which only the server compares.
                out.writeInt(type);
            }
            Wire.writeVarInt(out, 0);
        });
    }

    private static String hex(Consumer<ByteBuf> writer) {
        ByteBuf out = Unpooled.buffer();
        try {
            writer.accept(out);
            return ByteBufUtil.hexDump(out);
        } finally {
            out.release();
        }
    }
}
