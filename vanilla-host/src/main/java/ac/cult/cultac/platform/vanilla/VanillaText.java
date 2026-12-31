package ac.cult.cultac.platform.vanilla;

import com.mojang.serialization.JsonOps;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minecraft.network.chat.ComponentSerialization;

/** Adventure text as the game's own components, through their shared JSON form. */
public final class VanillaText {
    private VanillaText() {}

    public static net.minecraft.network.chat.Component toNative(Component component) {
        var json = GsonComponentSerializer.gson().serializeToTree(component);
        try {
            var ops = VanillaServer.get().registryAccess().createSerializationContext(JsonOps.INSTANCE);
            return ComponentSerialization.CODEC.parse(ops, json).getOrThrow();
        } catch (RuntimeException unreadable) {
            return net.minecraft.network.chat.Component.literal(
                    PlainTextComponentSerializer.plainText().serialize(component));
        }
    }

    /** A legacy section-coded string, as Bukkit's and Velocity's string messages take it. */
    public static net.minecraft.network.chat.Component toNative(String legacy) {
        return toNative(LegacyComponentSerializer.legacySection().deserialize(legacy));
    }
}
