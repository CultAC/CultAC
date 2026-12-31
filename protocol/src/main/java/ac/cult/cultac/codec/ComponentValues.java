package ac.cult.cultac.codec;

import ac.cult.cultac.protocol.WireValueDecoder;
import ac.cult.shaded.vialib.api.minecraft.codec.CodecContext;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredData;
import ac.cult.shaded.vialib.api.minecraft.item.Item;
import ac.cult.shaded.vialib.api.minecraft.item.data.*;
import ac.cult.shaded.vialib.api.minecraft.item.data.consumable.Consumable1_21_2;
import ac.cult.shaded.vialib.api.type.Type;
import ac.cult.shaded.vialib.api.type.types.version.VersionedTypes;
import ac.cult.shaded.vialib.codec.nbt.NbtOps;
import ac.cult.shaded.vialib.nbt.tag.*;
import ac.cult.shaded.vialib.util.Key;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Complete component patches; uninspected values retain their version-specific codec encoding. */
final class ComponentValues {
    private static final int MAX_SCRATCH_CAPACITY = 65536;
    private static final ThreadLocal<WeakReference<ByteBuf>> SCRATCH = new ThreadLocal<>();
    // Reviewed client records and their nested numeric records, rather than arbitrary NBT payloads.
    private static final Set<String> RECORD_NUMBERS = Set.of(
            "minimum_attack_charge",
            "potion_duration_scale",
            "food",
            "consumable",
            "use_cooldown",
            "tool",
            "attack_range",
            "custom_model_data",
            "attribute_modifiers",
            "blocks_attacks",
            "kinetic_weapon",
            "weapon",
            "use_effects",
            "mob_visibility",
            "death_protection",
            "brewing_fuel",
            "break_sound",
            "equippable");

    private ComponentValues() {}

    static CompoundTag stack(Item item, CodecContext context) {
        var result = new CompoundTag();
        if (item == null || (!item.isTemplate() && item.isEmpty())) {
            result.putString("id", "minecraft:air");
            result.putInt("count", 0);
            return result;
        }
        result.putString("id", context.registryAccess().item(item.identifier()).toString());
        if (!item.isTemplate() || item.amount() != 1) result.putInt("count", item.amount());
        var patch = patch(item, context);
        if (!patch.isEmpty()) result.put("components", patch);
        return result;
    }

    static CompoundTag patch(Item item, CodecContext context) {
        var values = item.dataContainer().data().values();
        if (values.isEmpty()) return new CompoundTag();
        var patch = new CompoundTag(LinkedHashMap.newLinkedHashMap(values.size()));
        for (var data : values) {
            String key = ValueContext.qualified(data.key().identifier());
            patch.put(
                    data.isEmpty() ? "!" + key : key,
                    data.isEmpty() ? new CompoundTag() : component(data, context));
        }
        return patch;
    }

    /**
     * As {@link #patch} and {@link #layouts} with a {@link #wireEncoding} per present component; each component's value
     * and layout are built once, in the context its encoding's references come from.
     */
    static final class ItemComponents {
        private final Item item;
        private final ValueContext context;
        private final CompoundTag patch;
        private CompoundTag layouts;
        private final ArrayList<ValueContext> forks;
        /** The namespaced key of each present component, in the order of {@link #forks}. */
        private final ArrayList<String> keys;

        private ItemComponents(Item item, ValueContext context) {
            this.item = item;
            this.context = context;
            var values = item.dataContainer().data().values();
            this.patch = values.isEmpty()
                    ? new CompoundTag()
                    : new CompoundTag(LinkedHashMap.newLinkedHashMap(values.size()));
            forks = new ArrayList<>(values.size());
            keys = new ArrayList<>(values.size());
            for (var data : values) {
                String key = ValueContext.qualified(data.key().identifier());
                if (data.isEmpty()) {
                    patch.put("!" + key, new CompoundTag());
                    continue;
                }
                var fork = context.fork();
                patch.put(key, component(data, fork));
                forks.add(fork);
                keys.add(key);
            }
            int next = 0;
            for (var data : values) {
                if (data.isEmpty()) continue;
                String key = keys.get(next);
                var detail = valueLayout(data, patch.get(key), forks.get(next++));
                if (detail != null) {
                    if (layouts == null) layouts = new CompoundTag();
                    layouts.put(key, detail);
                }
            }
            for (var fork : forks) context.include(fork);
        }

        CompoundTag patch() {
            return patch;
        }

        CompoundTag layouts() {
            return layouts;
        }

        /**
         * The present components' encodings, keyed by namespaced component name; {@code capacity} sizes the scratch
         * buffer, which grows past it as needed.
         */
        Map<String, WireValueDecoder.ComponentEncoding> encodings(int capacity) {
            if (keys.isEmpty()) return Map.of();
            var encodings = HashMap.<String, WireValueDecoder.ComponentEncoding>newHashMap(keys.size());
            WeakReference<ByteBuf> ref = SCRATCH.get();
            ByteBuf scratch = ref == null ? null : ref.get();
            if (scratch != null && scratch.refCnt() > 0) {
                SCRATCH.remove();
                scratch.clear();
            } else {
                if (ref != null) SCRATCH.remove();
                scratch = Unpooled.buffer(Math.max(256, Math.min(capacity, MAX_SCRATCH_CAPACITY)));
                ref = new WeakReference<>(scratch);
            }
            try {
                int next = 0;
                for (var data : item.dataContainer().data().values()) {
                    if (!data.isEmpty()) {
                        String key = keys.get(next);
                        encodings.put(key, wireEncoding(data, context, forks.get(next++), scratch));
                    }
                }
            } finally {
                if (scratch.refCnt() > 0 && scratch.capacity() <= MAX_SCRATCH_CAPACITY) {
                    scratch.clear();
                    SCRATCH.set(ref);
                } else if (scratch.refCnt() > 0) {
                    scratch.release();
                }
            }
            return encodings;
        }
    }

    static ItemComponents components(Item item, ValueContext context) {
        return new ItemComponents(item, context);
    }

    private static WireValueDecoder.ComponentEncoding wireEncoding(
            StructuredData<?> data, ValueContext parent, ByteBuf scratch) {
        var context = parent.fork();
        var value = component(data, context);
        valueLayout(data, value, context);
        return wireEncoding(data, parent, context, scratch);
    }

    /** {@code context} already holds the references of {@code data}'s value and layout. */
    private static WireValueDecoder.ComponentEncoding wireEncoding(
            StructuredData<?> data, ValueContext parent, ValueContext context, ByteBuf scratch) {
        scratch.clear();
        data.write(scratch);
        byte[] bytes = ByteBufUtil.getBytes(scratch);
        return WireValueDecoder.ComponentEncoding.adopting(
                parent.version().protocol(), bytes, context.references(), itemEncodings(data.value(), parent, scratch));
    }

    private static java.util.Map<String, java.util.Map<String, WireValueDecoder.ComponentEncoding>> itemEncodings(
            Object value, ValueContext context, ByteBuf scratch) {
        if (!(value instanceof Item) && !(value instanceof Item[]) && !(value instanceof PotDecorations26_3))
            return Map.of();
        var result = new java.util.HashMap<String, java.util.Map<String, WireValueDecoder.ComponentEncoding>>();
        if (value instanceof Item item) itemEncodings(result, "0", item, context, scratch);
        else if (value instanceof Item[] items)
            for (int index = 0; index < items.length; index++)
                itemEncodings(result, Integer.toString(index), items[index], context, scratch);
        else if (value instanceof PotDecorations26_3 pot) {
            itemEncodings(result, "back", pot.back(), context, scratch);
            itemEncodings(result, "left", pot.left(), context, scratch);
            itemEncodings(result, "right", pot.right(), context, scratch);
            itemEncodings(result, "front", pot.front(), context, scratch);
        }
        return java.util.Map.copyOf(result);
    }

    private static void itemEncodings(
            java.util.Map<String, java.util.Map<String, WireValueDecoder.ComponentEncoding>> target,
            String slot,
            Item item,
            ValueContext context,
            ByteBuf scratch) {
        if (!present(item)) return;
        var components = new java.util.HashMap<String, WireValueDecoder.ComponentEncoding>();
        for (var data : item.dataContainer().data().values())
            if (!data.isEmpty())
                components.put(Key.namespaced(data.key().identifier()), wireEncoding(data, context, scratch));
        if (!components.isEmpty()) target.put(slot, java.util.Map.copyOf(components));
    }

    /** ItemContainerContents equality includes optional slots omitted by its persistent asSlots codec. */
    static CompoundTag layouts(Item item, CompoundTag patch, CodecContext context) {
        CompoundTag result = null;
        for (var data : item.dataContainer().data().values()) {
            if (data.isEmpty()) continue;
            String key = Key.namespaced(data.key().identifier());
            var detail = valueLayout(data, patch == null ? null : patch.get(key), context);
            if (detail != null) {
                if (result == null) result = new CompoundTag();
                result.put(key, detail);
            }
        }
        return result;
    }

    /** The same source-defined details apply inside an exact component matcher. Returns null when empty. */
    static CompoundTag valueLayout(StructuredData<?> data, Tag encoding, CodecContext context) {
        String name = Key.stripMinecraftNamespace(data.key().identifier());
        Object value = data.value();
        CompoundTag detail = value instanceof AdventureModePredicate predicate
                ? PredicateValues.layout(predicate, context)
                : null;
        if (detail != null && detail.isEmpty()) detail = null;
        if (RECORD_NUMBERS.contains(name)) {
            Tag signs = negativeZero(encoding);
            if (signs != null) {
                if (detail == null) detail = new CompoundTag();
                detail.put("negative_zero", signs);
            }
        }
        CompoundTag children = null;
        if (value instanceof Item child) {
            children = childLayout(children, "0", child, encoding, context);
        } else if (value instanceof Item[] items) {
            int last = -1;
            int encodedIndex = 0;
            boolean container = name.equals("container");
            for (int index = 0; index < items.length; index++) {
                if (present(items[index])) {
                    last = index;
                    Tag encodedItem = ((ListTag<?>) encoding).get(container ? encodedIndex++ : index);
                    if (container) encodedItem = ((CompoundTag) encodedItem).get("item");
                    children = childLayout(children, Integer.toString(index), items[index], encodedItem, context);
                }
            }
            if (container && items.length != last + 1) {
                if (detail == null) detail = new CompoundTag();
                detail.putInt("slots", items.length);
            }
        } else if (value instanceof PotDecorations26_3 pot) {
            var sides = (CompoundTag) encoding;
            children = childLayout(children, "back", pot.back(), sides.get("back"), context);
            children = childLayout(children, "left", pot.left(), sides.get("left"), context);
            children = childLayout(children, "right", pot.right(), sides.get("right"), context);
            children = childLayout(children, "front", pot.front(), sides.get("front"), context);
        }
        if (children != null) {
            if (detail == null) detail = new CompoundTag();
            detail.put("items", children);
        }
        return detail;
    }

    private static boolean present(Item item) {
        return item != null && (item.isTemplate() || !item.isEmpty());
    }

    private static CompoundTag childLayout(
            CompoundTag target, String key, Item item, Tag encoding, CodecContext context) {
        if (!present(item)) return target;
        var patch = ((CompoundTag) encoding).getCompoundTag("components");
        var layout = layouts(item, patch, context);
        if (layout != null) {
            if (target == null) target = new CompoundTag();
            target.put(key, layout);
        }
        return target;
    }

    /** Record/boxed-number equality retains the zero sign that FloatTag/DoubleTag.valueOf loses. */
    private static Tag negativeZero(Tag value) {
        if (value instanceof FloatTag number)
            return Float.floatToRawIntBits(number.asFloat()) == Integer.MIN_VALUE ? new IntTag(5) : null;
        if (value instanceof DoubleTag number)
            return Double.doubleToRawLongBits(number.asDouble()) == Long.MIN_VALUE ? new IntTag(6) : null;
        if (value instanceof CompoundTag object) {
            CompoundTag signs = null;
            for (var entry : object.getValue().entrySet()) {
                Tag sign = negativeZero(entry.getValue());
                if (sign != null) {
                    if (signs == null) signs = new CompoundTag();
                    signs.put(entry.getKey(), sign);
                }
            }
            return signs;
        }
        if (value instanceof ListTag<?> list) {
            CompoundTag signs = null;
            for (int index = 0; index < list.size(); index++) {
                Tag sign = negativeZero(list.get(index));
                if (sign != null) {
                    if (signs == null) signs = new CompoundTag();
                    signs.put(Integer.toString(index), sign);
                }
            }
            return signs;
        }
        return null;
    }

    private static CompoundTag typedEntity(CompoundTag payload, String type) {
        var result = payload.copy();
        result.putString("id", type);
        return result;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static Tag component(StructuredData<?> data, CodecContext context) {
        Object value = data.value();
        String name = Key.stripMinecraftNamespace(data.key().identifier());
        // This persistent Unit uses the generic NBT wire codec. The decoded tag,
        // including a null/end tag, is ignored by the client and represents Unit.
        if (name.equals("intangible_projectile")) return new CompoundTag();
        if (name.equals("container_loot")) return ComponentWrites.containerLoot((CompoundTag) value);
        var legacy = LegacyComponentValues.component(data, name, context);
        if (legacy != null) return legacy;
        // The modern writer accepts the same decoded records and emits their current persistent shape.
        if (value instanceof AdventureModePredicate predicate) return PredicateValues.adventure(predicate, context);
        // Via's generic item NBT writer omits nested removals. Keep complete patches,
        // including network-only values, for every item-bearing component instead.
        if (value instanceof Item item) return stack(item, context);
        if (value instanceof Item[] items && !name.equals("container")) {
            var contents = new java.util.ArrayList<CompoundTag>();
            for (var item : items) contents.add(stack(item, context));
            return new ListTag<>(contents);
        }
        if (name.equals("container")) {
            var contents = new java.util.ArrayList<CompoundTag>();
            var items = (Item[]) value;
            for (int slot = 0; slot < items.length; slot++) {
                var item = items[slot];
                if (item == null || (!item.isTemplate() && item.isEmpty())) continue;
                var entry = new CompoundTag();
                entry.putInt("slot", slot);
                entry.put("item", stack(item, context));
                contents.add(entry);
            }
            return new ListTag<>(contents);
        }
        if (name.equals("pot_decorations") && !(value instanceof PotDecorations26_3)) {
            var ordered =
                    (ListTag<?>) NbtOps.serialize(context, (Type) data.key().type(), value);
            var result = new CompoundTag();
            String[] sides = {"back", "left", "right", "front"};
            for (int index = 0; index < sides.length; index++) {
                // Older PotDecorations.ordered fills missing sides with the brick holder.
                var item = new CompoundTag();
                item.putString(
                        "id", index < ordered.size() ? ((StringTag) ordered.get(index)).getValue() : "minecraft:brick");
                result.put(sides[index], item);
            }
            return result;
        }
        if (value instanceof PotDecorations26_3 decorations) {
            var result = new CompoundTag();
            if (decorations.back() != null) result.put("back", stack(decorations.back(), context));
            if (decorations.left() != null) result.put("left", stack(decorations.left(), context));
            if (decorations.right() != null) result.put("right", stack(decorations.right(), context));
            if (decorations.front() != null) result.put("front", stack(decorations.front(), context));
            return result;
        }
        // TypedEntityData strips a payload's own id and retains the authoritative wire type.
        if (value instanceof EntityData entity)
            return typedEntity(
                    entity.tag(), context.registryAccess().entity(entity.type()).toString());
        if (value instanceof BlockEntityData entity)
            return typedEntity(
                    entity.tag(),
                    context.registryAccess().blockEntity(entity.type()).toString());
        // MobEffectInstance constructs each received effect with an amplifier clamped to 0..255.
        if (value instanceof PotionContents potion) {
            return NbtOps.serialize(
                    context,
                    PotionContents.TYPE1_21_2,
                    new PotionContents(
                            potion.potion(),
                            potion.customColor(),
                            ComponentConsumeValues.potions(potion.customEffects(), false),
                            potion.customName()));
        }
        if (value instanceof Consumable1_21_2 consumable) {
            var sound = context instanceof ValueContext source
                    ? ModelSounds.modelled(consumable.sound(), source)
                    : consumable.sound();
            Tag result = NbtOps.serialize(
                    context,
                    modelType(name),
                    new Consumable1_21_2(
                            consumable.consumeSeconds(),
                            consumable.animationType(),
                            sound,
                            consumable.hasConsumeParticles(),
                            ComponentConsumeValues.normalized(consumable.consumeEffects())));
            ModelSounds.silence(result, "sound", sound);
            return result;
        }
        if (value instanceof DeathProtection protection) {
            return NbtOps.serialize(
                    context,
                    (Type) data.key().type(),
                    new DeathProtection(ComponentConsumeValues.normalized(protection.deathEffects())));
        }
        if (value instanceof CompoundTag tag && (name.equals("entity_data") || name.equals("block_entity_data"))) {
            if (name.equals("entity_data")
                    && tag.get("id") instanceof StringTag id
                    && context instanceof ValueContext source) {
                var converted = tag.copy();
                converted.putString("id", source.modelName("minecraft:entity_type", id.getValue()));
                return converted;
            }
            return tag;
        }
        if (name.equals("map_post_processing")) return new StringTag(((Integer) value) == 1 ? "scale" : "lock");
        if (name.equals("block_transformer"))
            return new StringTag(context.registryAccess()
                    .registryKey("block_transformer", (Integer) value)
                    .toString());
        if (value instanceof Equippable equipment && context instanceof ValueContext source) {
            // Wire schemas before 1.21.6 have no shearing fields; their record's shearing sound is a placeholder.
            boolean shears = source.version().atLeast(ac.cult.cultac.protocol.ProtocolVersion.V1_21_6);
            var equip = ModelSounds.modelled(equipment.soundEvent(), source);
            var shearing = shears ? ModelSounds.modelled(equipment.shearingSound(), source) : null;
            Tag result = NbtOps.serialize(
                    context,
                    shears || ModelSounds.optional() ? modelType(name) : Equippable.TYPE1_21_5,
                    new Equippable(
                            equipment.equipmentSlot(),
                            equip,
                            equipment.model(),
                            equipment.cameraOverlay(),
                            equipment.allowedEntities(),
                            equipment.dispensable(),
                            equipment.swappable(),
                            equipment.damageOnHurt(),
                            equipment.equipOnInteract(),
                            equipment.canBeSheared(),
                            shearing));
            ModelSounds.silence(result, "equip_sound", equip);
            if (shears) ModelSounds.silence(result, "shearing_sound", shearing);
            return result;
        }
        // Opaque values must not be cast to a newer version's record type. Their
        // source reader/writer owns that schema, including components since removed.
        if (!WireValueDecoder.PROJECTED_COMPONENTS.contains(name))
            return TextValues.component(
                    name, NbtOps.serialize(context, (Type) data.key().type(), value));
        return NbtOps.serialize(context, modelType(name), value);
    }

    /** The model's type of component {@code name}, whose persistent form a projected value takes. */
    @SuppressWarnings("rawtypes")
    private static Type modelType(String name) {
        int id = ac.cult.cultac.protocol.data.ModelRegistryData.load(ac.cult.cultac.protocol.ProtocolVersion.MODEL)
                .registry("minecraft:data_component_type")
                .id(Key.namespaced(name));
        var key = PrivateCodecService.types(ac.cult.cultac.protocol.ProtocolVersion.MODEL)
                .structuredData()
                .key(id);
        if (key == null) throw new IllegalArgumentException("Missing model component " + name);
        return key.type();
    }
}
