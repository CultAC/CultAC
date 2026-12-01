package ac.cult.blocksim.behavior;

import ac.cult.blocksim.engine.BlockSimClientVersion;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.blocksim.interaction.UseContext;

/** The entity a boat or minecart item creates. */
final class PlacedEntityType {
    private PlacedEntityType() { }

    /**
     * Before 26.4 the item names its own entity type. From 26.4 TypedEntityData#getType reads the stack's
     * entity_data component, and an entity outside {@code family} is not created. Null is no entity.
     */
    static EntityTypes.Type of(UseContext context, EntityTypes types, int family) {
        if (context.level().clientVersion().before(BlockSimClientVersion.V26_4)) return types.byKey(context.usedItem().key());
        var data = context.stack().components().get("minecraft:entity_data");
        if (data == null) return null;
        var type = types.byKey(data.getAsJsonObject().get("id").getAsString());
        return type != null && type.has(family) ? type : null;
    }
}
