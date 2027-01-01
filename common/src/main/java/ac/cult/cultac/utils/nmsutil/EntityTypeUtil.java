package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.network.protocol.ClientVersion;
import java.util.List;

/** Queries immutable generated facts using a model entity ID. */
public final class EntityTypeUtil {
    private static final EntityKey UNKNOWN = new EntityKey("minecraft", "unknown");
    private static final List<EntityKey> KEYS = EntityTypes.defaults().types().stream()
            .map(type -> EntityKey.parse(type.key()))
            .toList();

    private EntityTypeUtil() {}

    public static EntityKey getKey(int handle) {
        return handle < 0 ? UNKNOWN : KEYS.get(handle);
    }

    public static EntityTypes.Type modelType(int type) {
        return EntityTypes.defaults().byId(type);
    }

    public static boolean isType(int type, String path) {
        EntityKey key = getKey(type);
        return "minecraft".equals(key.getNamespace()) && path.equals(key.getPath());
    }

    private static boolean hasFamily(int type, int family) {
        return type >= 0 && modelType(type).has(family);
    }

    public static boolean isHappyGhast(int type) {
        return isType(type, "happy_ghast");
    }

    public static boolean isLiving(int type) {
        return hasFamily(type, EntityTypes.LIVING);
    }

    public static boolean isAnimal(int type) {
        return hasFamily(type, EntityTypes.ANIMAL);
    }

    public static boolean isAgeable(int type) {
        return hasFamily(type, EntityTypes.AGEABLE);
    }

    public static boolean isHorseFamily(int type) {
        return hasFamily(type, EntityTypes.HORSE);
    }

    public static boolean isChestedHorseFamily(int type) {
        return hasFamily(type, EntityTypes.CHESTED_HORSE);
    }

    public static boolean isBoat(int type) {
        return hasFamily(type, EntityTypes.BOAT);
    }

    public static boolean isMinecart(int type) {
        return hasFamily(type, EntityTypes.MINECART);
    }

    /**
     * Entity#isPickable by type, which Minecraft#pick requires of an attacked entity. The ender dragon is picked through
     * its EnderDragonParts. Removal, marker armor stands, spectators and arrows in ground depend on state, not type.
     */
    public static boolean isPickable(int type) {
        return (isLiving(type) && type != EntityTypeIds.ENDER_DRAGON)
                || isBoat(type)
                || isMinecart(type)
                || type == EntityTypeIds.END_CRYSTAL
                || type == EntityTypeIds.INTERACTION
                || type == EntityTypeIds.FALLING_BLOCK
                || type == EntityTypeIds.TNT
                || type == EntityTypeIds.FIREBALL
                || type == EntityTypeIds.WIND_CHARGE
                || type == EntityTypeIds.BREEZE_WIND_CHARGE
                || isType(type, "shulker_bullet")
                || isType(type, "item_frame")
                || isType(type, "glow_item_frame")
                || isType(type, "painting")
                || isType(type, "leash_knot")
                || isType(type, "cushion");
    }

    /**
     * Whether Entity#couldAcceptPassenger may fail for this vehicle, which Entity#startRiding then refuses, the
     * client's forced mount too: a marker, an ominous item spawner, a creaking transient, and from 1.21.4 through
     * 1.21.10 a creaking, which refuses while its home position makes it heart bound. That position is not tracked.
     */
    public static boolean mayRefusePassengers(int type, ClientVersion version) {
        return isType(type, "marker")
                || isType(type, "ominous_item_spawner")
                || isType(type, "creaking_transient")
                || isType(type, "creaking")
                        && version.isNewerThanOrEquals(ClientVersion.V_1_21_4)
                        && version.isOlderThan(ClientVersion.V_1_21_11);
    }

    public static boolean canFloatWhileRidden(int type) {
        return type == EntityTypeIds.HORSE
                || type == EntityTypeIds.ZOMBIE_HORSE
                || type == EntityTypeIds.MULE
                || type == EntityTypeIds.DONKEY
                || type == EntityTypeIds.CAMEL
                || isType(type, "camel_husk");
    }

    public static boolean isCamelFamily(int type) {
        return type == EntityTypeIds.CAMEL || isType(type, "camel_husk");
    }

    /** The AbstractCubeMob subclasses, whose getDefaultDimensions scales the type by ID_SIZE and not by age. */
    public static boolean isCubeMob(int type) {
        return type == EntityTypeIds.SLIME || type == EntityTypeIds.MAGMA_CUBE || isType(type, "sulfur_cube");
    }

    public static boolean isNautilusFamily(int type) {
        return isType(type, "nautilus") || isType(type, "zombie_nautilus");
    }

    public record EntityKey(String namespace, String path) {
        private static EntityKey parse(String value) {
            int separator = value.indexOf(':');
            return separator < 0
                    ? new EntityKey("minecraft", value)
                    : new EntityKey(value.substring(0, separator), value.substring(separator + 1));
        }

        public String getNamespace() {
            return namespace;
        }

        public String getPath() {
            return path;
        }

        @Override
        public String toString() {
            return namespace + ':' + path;
        }
    }
}
