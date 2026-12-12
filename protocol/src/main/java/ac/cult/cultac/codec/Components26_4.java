package ac.cult.cultac.codec;

import ac.cult.shaded.vialib.api.data.MappingData;
import ac.cult.shaded.vialib.api.minecraft.Holder;
import ac.cult.shaded.vialib.api.minecraft.HolderSet;
import ac.cult.shaded.vialib.api.minecraft.SoundEvent;
import ac.cult.shaded.vialib.api.minecraft.codec.Ops;
import ac.cult.shaded.vialib.api.minecraft.item.data.EnumTypes;
import ac.cult.shaded.vialib.api.minecraft.item.data.Equippable;
import ac.cult.shaded.vialib.api.minecraft.item.data.consumable.Consumable1_21_2;
import ac.cult.shaded.vialib.api.minecraft.item.data.consumable.ConsumeEffect;
import ac.cult.shaded.vialib.api.type.Type;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.api.type.types.misc.HolderSetType;
import ac.cult.shaded.vialib.util.Key;
import io.netty.buffer.ByteBuf;
import java.util.Arrays;

/**
 * The item component formats 26.4 changed. The sound of a consumable and both sounds of an equippable may be absent:
 * a flag precedes each on the wire, and a persistent value without the field has no sound, where 26.3 named a default
 * one. A tooltip display starts with whether its lines are split.
 */
final class Components26_4 {
    private Components26_4() {}

    /** {@code Consumable.STREAM_CODEC} and {@code Consumable.CODEC}; a null sound is an absent one. */
    static final Type<Consumable1_21_2> CONSUMABLE = new Type<>(Consumable1_21_2.class) {
        @Override
        public Consumable1_21_2 read(ByteBuf buffer) {
            float consumeSeconds = buffer.readFloat();
            int animation = Types.VAR_INT.readPrimitive(buffer);
            Holder<SoundEvent> sound = Types.OPTIONAL_SOUND_EVENT.read(buffer);
            boolean particles = buffer.readBoolean();
            return new Consumable1_21_2(
                    consumeSeconds, animation, sound, particles, ConsumeEffect.ARRAY_TYPE26_3.read(buffer));
        }

        @Override
        public void write(ByteBuf buffer, Consumable1_21_2 value) {
            buffer.writeFloat(value.consumeSeconds());
            Types.VAR_INT.writePrimitive(buffer, value.animationType());
            Types.OPTIONAL_SOUND_EVENT.write(buffer, value.sound());
            buffer.writeBoolean(value.hasConsumeParticles());
            ConsumeEffect.ARRAY_TYPE26_3.write(buffer, value.consumeEffects());
        }

        @Override
        public void write(Ops ops, Consumable1_21_2 value) {
            ops.writeMap(map -> map.writeOptional("consume_seconds", Types.FLOAT, value.consumeSeconds(), 1.6F)
                    .writeOptional("animation", EnumTypes.ITEM_USE_ANIMATION, value.animationType(), 1)
                    .writeOptional("sound", Types.SOUND_EVENT, value.sound())
                    .writeOptional("has_consume_particles", Types.BOOLEAN, value.hasConsumeParticles(), true)
                    .writeOptional(
                            "on_consume_effects",
                            ConsumeEffect.ARRAY_TYPE26_3,
                            value.consumeEffects(),
                            new ConsumeEffect<?>[0]));
        }
    };

    /** {@code Equippable.STREAM_CODEC} and {@code Equippable.CODEC}; a null sound is an absent one. */
    static final Type<Equippable> EQUIPPABLE = new Type<>(Equippable.class) {
        @Override
        public Equippable read(ByteBuf buffer) {
            int slot = Types.VAR_INT.readPrimitive(buffer);
            Holder<SoundEvent> equipSound = Types.OPTIONAL_SOUND_EVENT.read(buffer);
            String asset = Types.OPTIONAL_STRING.read(buffer);
            String cameraOverlay = Types.OPTIONAL_STRING.read(buffer);
            HolderSet allowedEntities = Types.OPTIONAL_HOLDER_SET.read(buffer);
            boolean dispensable = buffer.readBoolean();
            boolean swappable = buffer.readBoolean();
            boolean damageOnHurt = buffer.readBoolean();
            boolean equipOnInteract = buffer.readBoolean();
            boolean canBeSheared = buffer.readBoolean();
            return new Equippable(
                    slot,
                    equipSound,
                    asset,
                    cameraOverlay,
                    allowedEntities,
                    dispensable,
                    swappable,
                    damageOnHurt,
                    equipOnInteract,
                    canBeSheared,
                    Types.OPTIONAL_SOUND_EVENT.read(buffer));
        }

        @Override
        public void write(ByteBuf buffer, Equippable value) {
            Types.VAR_INT.writePrimitive(buffer, value.equipmentSlot());
            Types.OPTIONAL_SOUND_EVENT.write(buffer, value.soundEvent());
            Types.OPTIONAL_STRING.write(buffer, value.model());
            Types.OPTIONAL_STRING.write(buffer, value.cameraOverlay());
            Types.OPTIONAL_HOLDER_SET.write(buffer, value.allowedEntities());
            buffer.writeBoolean(value.dispensable());
            buffer.writeBoolean(value.swappable());
            buffer.writeBoolean(value.damageOnHurt());
            buffer.writeBoolean(value.equipOnInteract());
            buffer.writeBoolean(value.canBeSheared());
            Types.OPTIONAL_SOUND_EVENT.write(buffer, value.shearingSound());
        }

        @Override
        public void write(Ops ops, Equippable value) {
            ops.writeMap(map -> map.write("slot", EnumTypes.EQUIPMENT_SLOT, value.equipmentSlot())
                    .writeOptional("equip_sound", Types.SOUND_EVENT, value.soundEvent())
                    .writeOptional("asset_id", Types.IDENTIFIER, value.model() != null ? Key.of(value.model()) : null)
                    .writeOptional(
                            "camera_overlay",
                            Types.IDENTIFIER,
                            value.cameraOverlay() != null ? Key.of(value.cameraOverlay()) : null)
                    .writeOptional(
                            "allowed_entities",
                            new HolderSetType(MappingData.MappingType.ENTITY_TYPE),
                            value.allowedEntities())
                    .writeOptional("dispensable", Types.BOOLEAN, value.dispensable(), true)
                    .writeOptional("swappable", Types.BOOLEAN, value.swappable(), true)
                    .writeOptional("damage_on_hurt", Types.BOOLEAN, value.damageOnHurt(), true)
                    .writeOptional("equip_on_interact", Types.BOOLEAN, value.equipOnInteract(), false)
                    .writeOptional("can_be_sheared", Types.BOOLEAN, value.canBeSheared(), false)
                    .writeOptional("shearing_sound", Types.SOUND_EVENT, value.shearingSound()));
        }
    };

    /** {@code TooltipDisplay} with its hidden component types as their wire IDs, in the order sent. */
    record TooltipDisplay(boolean splitLines, boolean hideTooltip, int[] hiddenComponents) {
        @Override
        public boolean equals(Object other) {
            return other instanceof TooltipDisplay display
                    && splitLines == display.splitLines
                    && hideTooltip == display.hideTooltip
                    && Arrays.equals(hiddenComponents, display.hiddenComponents);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * Boolean.hashCode(splitLines) + Boolean.hashCode(hideTooltip))
                    + Arrays.hashCode(hiddenComponents);
        }
    }

    /** {@code TooltipDisplay.STREAM_CODEC} and {@code TooltipDisplay.CODEC}. */
    static final Type<TooltipDisplay> TOOLTIP_DISPLAY = new Type<>(TooltipDisplay.class) {
        @Override
        public TooltipDisplay read(ByteBuf buffer) {
            boolean splitLines = buffer.readBoolean();
            boolean hideTooltip = buffer.readBoolean();
            int count = Types.VAR_INT.readPrimitive(buffer);
            // Each type takes a byte or more.
            if (count < 0 || count > buffer.readableBytes())
                throw new IllegalArgumentException("Invalid hidden component count " + count);
            var hidden = new int[count];
            for (int index = 0; index < count; index++) hidden[index] = Types.VAR_INT.readPrimitive(buffer);
            return new TooltipDisplay(splitLines, hideTooltip, hidden);
        }

        @Override
        public void write(ByteBuf buffer, TooltipDisplay value) {
            buffer.writeBoolean(value.splitLines());
            buffer.writeBoolean(value.hideTooltip());
            Types.VAR_INT_ARRAY_PRIMITIVE.write(buffer, value.hiddenComponents());
        }

        @Override
        public void write(Ops ops, TooltipDisplay value) {
            // The persistent value is a set.
            Key[] hidden = Arrays.stream(value.hiddenComponents())
                    .distinct()
                    .mapToObj(id -> ops.context().registryAccess().dataComponentType(id))
                    .toArray(Key[]::new);
            ops.writeMap(map -> map.writeOptional("split_lines", Types.BOOLEAN, value.splitLines(), true)
                    .writeOptional("hide_tooltip", Types.BOOLEAN, value.hideTooltip(), false)
                    .writeOptional("hidden_components", Types.IDENTIFIER_ARRAY, hidden, new Key[0]));
        }
    };
}
