package ac.cult.cultac.codec;

import static ac.cult.cultac.codec.ComponentWrites.id;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.WireValueDecoder;
import ac.cult.shaded.vialib.api.data.MappingData;
import ac.cult.shaded.vialib.api.minecraft.Holder;
import ac.cult.shaded.vialib.api.minecraft.SoundEvent;
import ac.cult.shaded.vialib.nbt.tag.CompoundTag;
import ac.cult.shaded.vialib.nbt.tag.StringTag;
import ac.cult.shaded.vialib.nbt.tag.Tag;
import ac.cult.shaded.vialib.util.Key;

/**
 * The sound of a consumable and the two sounds of an equippable, between a wire and the model's persistent value.
 *
 * <p>26.4 lets each be absent: {@code Consumable.CODEC} and {@code Equippable.CODEC} read a value without the field as
 * one without a sound, and their stream codecs send a flag first. Through 26.3 the sound is always sent, a value
 * without the field has the component's default sound, and silence is the registered {@code intentionally_empty}
 * event, which 26.4 no longer has. A null holder is an absent sound.
 */
final class ModelSounds {
    private static final String EMPTY = "minecraft:intentionally_empty";

    private ModelSounds() {}

    private static boolean optional(ProtocolVersion version) {
        return version.atLeast(ProtocolVersion.V26_4);
    }

    /** Whether the model's persistent value leaves the field out for no sound, not for the default one. */
    static boolean optional() {
        return optional(ProtocolVersion.MODEL);
    }

    /** {@code sound} from {@code source}'s wire as the model spells it: null where the model leaves the field out. */
    static Holder<SoundEvent> modelled(Holder<SoundEvent> sound, ValueContext source) {
        if (!optional() || sound == null || !sound.hasId()) return sound;
        return sound.id() == source.id(MappingData.MappingType.SOUND, EMPTY) ? null : sound;
    }

    /** Names the silent event in a model value that cannot leave {@code field} out for the absent {@code sound}. */
    static void silence(Tag value, String field, Holder<SoundEvent> sound) {
        if (sound == null && !optional() && value instanceof CompoundTag fields) fields.putString(field, EMPTY);
    }

    /**
     * {@code field} of a model value for a {@code version} wire, {@code fallback} being the component's default sound
     * through 26.3: null where that wire sends no sound.
     */
    static Holder<SoundEvent> wire(
            CompoundTag fields,
            String field,
            String fallback,
            ProtocolVersion version,
            WireValueDecoder.Registries registries) {
        Tag sound = fields.get(field);
        if (sound == null && !optional()) return Holder.of(id(registries, "sound_event", fallback));
        // The silent event is registered through 26.3 only; an inline event of its name is sent as it is.
        boolean silent = sound == null
                || optional(version)
                        && sound instanceof StringTag name
                        && Key.namespaced(name.getValue()).equals(EMPTY);
        if (!silent) return ComponentSimpleWrites.sound(sound, registries);
        return optional(version) ? null : Holder.of(id(registries, "sound_event", EMPTY));
    }
}
