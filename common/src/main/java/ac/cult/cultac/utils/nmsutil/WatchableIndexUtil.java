package ac.cult.cultac.utils.nmsutil;

import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.protocol.ProtocolVersion;
import java.util.List;

/** Metadata indices in the observed wire layout, independent of model values. */
public final class WatchableIndexUtil {
    public static final int ENTITY_SHARED_FLAGS = 0;
    public static final int ENTITY_NO_GRAVITY = 5;
    public static final int ENTITY_POSE = 6;
    public static final int ENTITY_TICKS_FROZEN = 7;
    public static final int LIVING_ENTITY_FLAGS = 8;
    public static final int LIVING_HEALTH = 9;
    public static final int LIVING_SLEEPING_POS = 14;
    public static final int MOB_FLAGS = 15;
    public static final int AGEABLE_BABY = 16;
    public static final int PHANTOM_SIZE = 16;
    public static final int ENDER_DRAGON_PHASE = 16;
    public static final int SHULKER_ATTACH_FACE = 16;
    public static final int SHULKER_PEEK = 17;
    public static final int SALMON_TYPE = 17;
    public static final int PUFFERFISH_PUFF_STATE = 17;
    public static final int FIREWORK_ATTACHED_TO_TARGET = 9;
    public static final int FISHING_HOOKED_ENTITY = 8;
    public static final int DISPLAY_POS_ROT_INTERPOLATION_DURATION = 10;

    private WatchableIndexUtil() {}

    /**
     * Fields whose native inheritance or representation changed within the supported protocols. 26.4 moves none of
     * them: its one new synced field, Zombie's DATA_FROSTBITE_CONVERSION_ID at 19, follows every Zombie field read here
     * and shifts only ZombieVillager's three fields, to 20..22.
     */
    public record Layout(
            int pigBoostTime,
            int striderBoostTime,
            int horseFlags,
            int camelDash,
            int happyGhastStaysStill,
            int nautilusDash,
            int slimeSize,
            int pigSaddle,
            int striderSaddle,
            boolean saddleEquipment) {}

    private static final Layout LEGACY = new Layout(18, 17, 17, 18, -1, -1, 16, 17, 19, false);
    private static final Layout EQUIPMENT = new Layout(17, 17, 17, 18, -1, -1, 16, -1, -1, true);
    private static final Layout HAPPY_GHAST = new Layout(17, 17, 17, 18, 18, -1, 16, -1, -1, true);
    private static final Layout NAUTILUS = new Layout(17, 17, 17, 18, 18, 19, 16, -1, -1, true);
    private static final Layout AGE_LOCKED = new Layout(18, 18, 18, 19, 19, 20, 16, -1, -1, true);
    private static final Layout CUBE_MOB = new Layout(18, 18, 18, 19, 19, 20, 18, -1, -1, true);

    public static Layout forModel(CultConnection connection) {
        return forModel(connection.getObservedProtocol());
    }

    public static Layout forModel(ProtocolVersion version) {
        return switch (version) {
            case V1_21_3, V1_21_4 -> LEGACY;
            case V1_21_5 -> EQUIPMENT;
            case V1_21_6, V1_21_7, V1_21_9 -> HAPPY_GHAST;
            case V1_21_11 -> NAUTILUS;
            case V26_1 -> AGE_LOCKED;
            case V26_2, V26_3, V26_4, V26_4_1 -> CUBE_MOB;
        };
    }
    /** AgeableMob adds AGE_LOCKED in 26.1 before TamableAnimal's flags. */
    public static int tameableFlags(ProtocolVersion version) {
        return afterAgeableMob(version);
    }

    /** HangingEntity adds DATA_DIRECTION in 1.21.6 before the painting variant and the frame's item and rotation. */
    public static int hangingData(ProtocolVersion version) {
        return version.atLeast(ProtocolVersion.V1_21_6) ? 9 : 8;
    }

    /** PolarBear's DATA_STANDING_ID follows AgeableMob's fields, which gain AGE_LOCKED in 26.1. */
    public static int polarBearStanding(ProtocolVersion version) {
        return afterAgeableMob(version);
    }

    /** Sniffer's DATA_STATE. */
    public static int snifferState(ProtocolVersion version) {
        return afterAgeableMob(version);
    }

    private static int afterAgeableMob(ProtocolVersion version) {
        return version.atLeast(ProtocolVersion.V26_1) ? 18 : 17;
    }

    /** The DATA_BABY_ID of a type that has one, or -1. Piglin's follows AbstractPiglin's one field. */
    public static int baby(int type) {
        if (EntityTypeUtil.isAgeable(type)) return AGEABLE_BABY;
        return switch (EntityTypeUtil.getKey(type).getPath()) {
            case "zombie", "husk", "drowned", "zombie_villager", "zombified_piglin", "frostbite", "zoglin" -> 16;
            case "piglin" -> 17;
            default -> -1;
        };
    }

    /** Whether {@link #getIndex} finds an entry. */
    public static boolean has(List<EntityMetadata.Entry> objects, int index) {
        if (objects instanceof EntityMetadata.Entries entries) return entries.has(index);
        return getIndex(objects, index) != null;
    }

    /** The value of the entry {@link #getIndex} finds; null when there is none. */
    public static Object value(List<EntityMetadata.Entry> objects, int index) {
        if (objects instanceof EntityMetadata.Entries entries) return entries.value(index);
        var entry = getIndex(objects, index);
        return entry == null ? null : entry.value();
    }

    public static EntityMetadata.Entry getIndex(List<EntityMetadata.Entry> objects, int index) {
        if (objects instanceof EntityMetadata.Entries entries) return entries.entry(index);
        for (int i = 0; i < objects.size(); i++) {
            EntityMetadata.Entry object = objects.get(i);
            if (object.id() == index) return object;
        }

        return null;
    }
}
