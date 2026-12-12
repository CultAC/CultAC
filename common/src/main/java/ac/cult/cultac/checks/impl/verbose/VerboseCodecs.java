package ac.cult.cultac.checks.impl.verbose;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.manager.datastore.SharedVerboseTags;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.IdTable;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * Cult's verbose template tags plus the write-side value encoders that pair
 * with them. Registered once; checks declare templates referencing these tag
 * names and write values through the matching {@code VerboseCodecs.x(...)}
 * encoder.
 */
public final class VerboseCodecs {
    private static final Catalog BLOCKS = Catalog.of("minecraft:block");
    private static final Catalog ITEMS = Catalog.of("minecraft:item");
    private static final Catalog ENTITIES = Catalog.of("minecraft:entity_type");

    /**
     * A registry's names in the order stored values index. Violation rows outlive a model version, and the cloud
     * decodes them with the catalog of another CultAC build, so an entry never moves: the order is 26.3's registry, the
     * model the first stored rows were written under, followed by what each later model added.
     */
    private record Catalog(List<String> names, int[] indexOfModelId) {
        static Catalog of(String registry) {
            var names = new ArrayList<String>();
            var indices = new HashMap<String, Integer>();
            for (ProtocolVersion version : ProtocolVersion.values()) {
                if (!version.atLeast(ProtocolVersion.V26_3)) continue;
                IdTable table = ModelRegistryData.load(version).registry(registry);
                for (int id = 0; id < table.size(); id++) {
                    String name = table.name(id);
                    if (indices.putIfAbsent(name, names.size()) == null) names.add(name);
                }
                if (version == ProtocolVersion.MODEL) break;
            }
            IdTable model = ModelRegistryData.load(ProtocolVersion.MODEL).registry(registry);
            int[] indexOfModelId = new int[model.size()];
            for (int id = 0; id < indexOfModelId.length; id++) indexOfModelId[id] = indices.get(model.name(id));
            return new Catalog(List.copyOf(names), indexOfModelId);
        }
    }

    static {
        SharedVerboseTags.registerEnum("face", Direction.values(), false);
        var digging = PlayerAction.values();
        SharedVerboseTags.registerEnum("digging", digging, false);
        SharedVerboseTags.registerEnum("digging_lower", digging, true);
        SharedVerboseTags.registerEnum("clicktype", WindowClickType.values(), false);
        SharedVerboseTags.registerEnum("clicktype_lower", WindowClickType.values(), true);
        SharedVerboseTags.registerEnum("entityaction", PlayerCommandAction.values(), false);
        SharedVerboseTags.registerEnum("hand", Hand.values(), false);
        SharedVerboseTags.register("block", BLOCKS.names(), false, "unknown", BlockIds.AIR.key());
        SharedVerboseTags.register("item", ITEMS.names(), false, "", null);
        SharedVerboseTags.register("entity", ENTITIES.names(), true, "unknown", "unknown");
        SharedVerboseTags.register("packet", SharedVerboseTags.Primitive.PACKET);
        SharedVerboseTags.register("offset", SharedVerboseTags.Primitive.OFFSET);
        SharedVerboseTags.register("stdnum", SharedVerboseTags.Primitive.NUMBER);
    }

    private VerboseCodecs() {}

    /**
     * Force tag registration. Call before templates parse and before history
     * rows render; class initialization performs the actual work once.
     */
    public static void ensureRegistered() {
        // Static initializer has run by the time this returns.
    }

    /** The names a stored {@code {block}}, {@code {item}} or {@code {entity}} value indexes. */
    static List<String> catalog(String tag) {
        return switch (tag) {
            case "block" -> BLOCKS.names();
            case "item" -> ITEMS.names();
            case "entity" -> ENTITIES.names();
            default -> throw new IllegalArgumentException(tag);
        };
    }

    /** The stored {@code {block}} value of a model block state. */
    public static int block(int state) {
        return BLOCKS.indexOfModelId()[DataTables.defaults().registry().blockIndex(state)];
    }

    /** The stored {@code {item}} value of a model item ID. */
    public static int item(int item) {
        return ITEMS.indexOfModelId()[item];
    }

    /** The stored {@code {entity}} value of a model entity type ID. */
    public static int entity(int type) {
        return ENTITIES.indexOfModelId()[type];
    }

    /**
     * Keep stored action IDs aligned with the server's existing verbose decoder: 26.3 wire IDs, then 10 for the cancel
     * 26.4 added, which that wire lacks.
     */
    public static int digging(@Nullable PlayerAction action) {
        if (action == null) return 0;
        return action == PlayerAction.CANCEL_USE_ITEM ? 10 : action.wireId(ProtocolVersion.V26_3) + 1;
    }
}
