package ac.cult.cultac.codec;

import ac.cult.shaded.vialib.api.data.MappingData;
import ac.cult.shaded.vialib.api.minecraft.Particle;
import ac.cult.shaded.vialib.api.minecraft.data.StructuredDataKey;
import ac.cult.shaded.vialib.api.minecraft.entitydata.types.EntityDataTypes26_3;
import ac.cult.shaded.vialib.api.protocol.version.ProtocolVersion;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.api.type.types.misc.DynamicType.DataReader;
import ac.cult.shaded.vialib.api.type.types.misc.ParticleType.Readers;
import ac.cult.shaded.vialib.api.type.types.version.Types26_1;
import ac.cult.shaded.vialib.api.type.types.version.VersionedTypes;
import ac.cult.shaded.vialib.api.type.types.version.VersionedTypesHolder;
import ac.cult.shaded.vialib.protocol.AbstractSimpleProtocol;

/**
 * 26.3 values as 26.4 values: registry IDs, tags, and the item, entity data and particle types of 26.4. The pinned
 * ViaVersion ends at 26.3, so Cult supplies this one hop and its inverse {@link Protocol26_4To26_3} itself; neither
 * translates packets. Both go when the pinned Via carries 26.4.
 */
final class Protocol26_3To26_4 extends AbstractSimpleProtocol {
    private static final int SNAPSHOT = 1 << 30;

    /**
     * Cult's 26.4 as a Via version: the pre-release number without its snapshot bit, ordered after 26.3 by the next
     * release number.
     */
    static final ProtocolVersion VERSION = ProtocolVersion.register(
            ac.cult.cultac.protocol.ProtocolVersion.V26_3.protocol() + 1,
            ac.cult.cultac.protocol.ProtocolVersion.V26_4.protocol() & ~SNAPSHOT,
            ac.cult.cultac.protocol.ProtocolVersion.V26_4.minecraftVersion());

    /** Entity data serializers keep their 26.3 IDs; item components and particles are filled once mappings load. */
    static final Types26_1<StructuredDataKeys26_4, EntityDataTypes26_3> TYPES =
            new Types26_1<>(StructuredDataKeys26_4::new, EntityDataTypes26_3::new);

    /** {@code WaterCurrentDownParticleOptions} and {@code BubbleColumnUpParticleOptions} are one float each. */
    private static final DataReader<Particle> FLOAT =
            (buffer, particle) -> particle.add(Types.FLOAT, Types.FLOAT.readPrimitive(buffer));

    private final MappingData26_4 mappings = new MappingData26_4(true);
    private final TagRewriter26_4 tags = new TagRewriter26_4(this, mappings, true);

    /** Via's shared packet registrations need the packet types and rewriters this hop does not have. */
    @Override
    protected void applySharedRegistrations() {}

    @Override
    protected void onMappingDataLoaded() {
        TYPES.particle()
                .filler(this)
                .reader("item", Readers.item(TYPES.itemTemplate()))
                .reader("block", Readers.BLOCK)
                .reader("block_marker", Readers.BLOCK)
                .reader("dust_pillar", Readers.BLOCK)
                .reader("falling_dust", Readers.BLOCK)
                .reader("block_crumble", Readers.BLOCK)
                .reader("dust", Readers.DUST1_21_2)
                .reader("dust_color_transition", Readers.DUST_TRANSITION1_21_2)
                .reader("vibration", Readers.VIBRATION1_20_3)
                .reader("sculk_charge", Readers.SCULK_CHARGE)
                .reader("shriek", Readers.SHRIEK)
                .reader("entity_effect", Readers.COLOR)
                .reader("trail", Readers.TRAIL1_21_4)
                .reader("tinted_leaves", Readers.COLOR)
                .reader("dragon_breath", Readers.POWER)
                .reader("effect", Readers.SPELL)
                .reader("instant_effect", Readers.SPELL)
                .reader("flash", Readers.COLOR)
                .reader("geyser", Readers.GEYSER)
                .reader("geyser_base", Readers.GEYSER_BASE)
                .reader("geyser_poof", Readers.GEYSER_BASE)
                .reader("geyser_plume", Readers.GEYSER)
                .reader("current_down", FLOAT)
                .reader("bubble_column_up", FLOAT);
        // The filler takes the components of StructuredDataKeys26_4 itself; the rest keep their 26.3 formats.
        TYPES.structuredData()
                .filler(this)
                .add(
                        StructuredDataKey.CUSTOM_DATA,
                        StructuredDataKey.MAX_STACK_SIZE,
                        StructuredDataKey.MAX_DAMAGE,
                        StructuredDataKey.UNBREAKABLE1_21_5,
                        StructuredDataKey.RARITY,
                        StructuredDataKey.DAMAGE_RESISTANT26_1,
                        StructuredDataKey.CUSTOM_NAME,
                        StructuredDataKey.LORE,
                        StructuredDataKey.ENCHANTMENTS1_21_5,
                        StructuredDataKey.CUSTOM_MODEL_DATA1_21_4,
                        StructuredDataKey.BLOCKS_ATTACKS26_1,
                        StructuredDataKey.PROVIDES_BANNER_PATTERNS26_1,
                        StructuredDataKey.REPAIR_COST,
                        StructuredDataKey.CREATIVE_SLOT_LOCK,
                        StructuredDataKey.ENCHANTMENT_GLINT_OVERRIDE,
                        StructuredDataKey.INTANGIBLE_PROJECTILE,
                        StructuredDataKey.STORED_ENCHANTMENTS1_21_5,
                        StructuredDataKey.DYED_COLOR1_21_5,
                        StructuredDataKey.MAP_ID,
                        StructuredDataKey.MAP_DECORATIONS,
                        StructuredDataKey.MAP_POST_PROCESSING,
                        StructuredDataKey.POTION_CONTENTS1_21_2,
                        StructuredDataKey.SUSPICIOUS_STEW_EFFECTS,
                        StructuredDataKey.WRITABLE_BOOK_CONTENT,
                        StructuredDataKey.WRITTEN_BOOK_CONTENT,
                        StructuredDataKey.TRIM26_3,
                        StructuredDataKey.DEBUG_STICK_STATE,
                        StructuredDataKey.ENTITY_DATA1_21_9,
                        StructuredDataKey.BUCKET_ENTITY_DATA,
                        StructuredDataKey.BLOCK_ENTITY_DATA1_21_9,
                        StructuredDataKey.INSTRUMENT26_3,
                        StructuredDataKey.RECIPES,
                        StructuredDataKey.LODESTONE_TRACKER,
                        StructuredDataKey.FIREWORK_EXPLOSION,
                        StructuredDataKey.FIREWORKS,
                        StructuredDataKey.PROFILE1_21_9,
                        StructuredDataKey.NOTE_BLOCK_SOUND,
                        StructuredDataKey.BANNER_PATTERNS,
                        StructuredDataKey.BASE_COLOR,
                        StructuredDataKey.BLOCK_STATE,
                        StructuredDataKey.BEES1_21_9,
                        StructuredDataKey.LOCK1_21_2,
                        StructuredDataKey.CONTAINER_LOOT,
                        StructuredDataKey.TOOL1_21_5,
                        StructuredDataKey.ITEM_NAME,
                        StructuredDataKey.OMINOUS_BOTTLE_AMPLIFIER,
                        StructuredDataKey.FOOD1_21_2,
                        StructuredDataKey.JUKEBOX_PLAYABLE26_1,
                        StructuredDataKey.ATTRIBUTE_MODIFIERS1_21_6,
                        StructuredDataKey.REPAIRABLE,
                        StructuredDataKey.ENCHANTABLE,
                        StructuredDataKey.ATTACK_RANGE,
                        StructuredDataKey.USE_COOLDOWN,
                        StructuredDataKey.DAMAGE,
                        StructuredDataKey.ITEM_MODEL,
                        StructuredDataKey.GLIDER,
                        StructuredDataKey.TOOLTIP_STYLE,
                        StructuredDataKey.DEATH_PROTECTION26_3,
                        StructuredDataKey.WEAPON,
                        StructuredDataKey.POTION_DURATION_SCALE,
                        StructuredDataKey.VILLAGER_VARIANT,
                        StructuredDataKey.WOLF_VARIANT,
                        StructuredDataKey.WOLF_COLLAR,
                        StructuredDataKey.FOX_VARIANT,
                        StructuredDataKey.SALMON_SIZE,
                        StructuredDataKey.PARROT_VARIANT,
                        StructuredDataKey.TROPICAL_FISH_PATTERN,
                        StructuredDataKey.TROPICAL_FISH_BASE_COLOR,
                        StructuredDataKey.TROPICAL_FISH_PATTERN_COLOR,
                        StructuredDataKey.MOOSHROOM_VARIANT,
                        StructuredDataKey.RABBIT_VARIANT,
                        StructuredDataKey.PIG_VARIANT,
                        StructuredDataKey.FROG_VARIANT,
                        StructuredDataKey.HORSE_VARIANT,
                        StructuredDataKey.PAINTING_VARIANT,
                        StructuredDataKey.LLAMA_VARIANT,
                        StructuredDataKey.AXOLOTL_VARIANT,
                        StructuredDataKey.CAT_VARIANT,
                        StructuredDataKey.CAT_COLLAR,
                        StructuredDataKey.SHEEP_COLOR,
                        StructuredDataKey.SHULKER_COLOR,
                        StructuredDataKey.PROVIDES_TRIM_MATERIAL26_3,
                        StructuredDataKey.BREAK_SOUND,
                        StructuredDataKey.COW_VARIANT,
                        StructuredDataKey.CHICKEN_VARIANT26_1,
                        StructuredDataKey.WOLF_SOUND_VARIANT,
                        StructuredDataKey.USE_EFFECTS,
                        StructuredDataKey.MINIMUM_ATTACK_CHARGE,
                        StructuredDataKey.DAMAGE_TYPE26_1,
                        StructuredDataKey.PIERCING_WEAPON,
                        StructuredDataKey.KINETIC_WEAPON,
                        StructuredDataKey.ZOMBIE_NAUTILUS_VARIANT26_1,
                        StructuredDataKey.ADDITIONAL_TRADE_COST,
                        StructuredDataKey.DYE,
                        StructuredDataKey.PIG_SOUND_VARIANT,
                        StructuredDataKey.COW_SOUND_VARIANT,
                        StructuredDataKey.CHICKEN_SOUND_VARIANT,
                        StructuredDataKey.CAT_SOUND_VARIANT,
                        StructuredDataKey.PROVIDES_POTTERY_PATTERN,
                        StructuredDataKey.BLOCK_TRANSFORMER,
                        StructuredDataKey.COMPOSTABLE,
                        StructuredDataKey.VILLAGER_FOOD,
                        StructuredDataKey.COOKING_FUEL,
                        StructuredDataKey.BREWING_FUEL,
                        StructuredDataKey.MOB_VISIBILITY,
                        StructuredDataKey.SIGN_TEXT_BACK,
                        StructuredDataKey.SIGN_TEXT_FRONT,
                        StructuredDataKey.WAXED,
                        StructuredDataKey.CUSHION_COLOR,
                        StructuredDataKey.ATTACK_ANIMATION,
                        StructuredDataKey.INTERACT_ANIMATION);
        super.onMappingDataLoaded();
    }

    @Override
    public MappingData getMappingData() {
        return mappings;
    }

    @Override
    public TagRewriter26_4 getTagRewriter() {
        return tags;
    }

    @Override
    public VersionedTypesHolder types() {
        return VersionedTypes.V26_3;
    }

    @Override
    public VersionedTypesHolder mappedTypes() {
        return TYPES;
    }
}
