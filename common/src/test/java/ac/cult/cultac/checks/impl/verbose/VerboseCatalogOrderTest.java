package ac.cult.cultac.checks.impl.verbose;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.IdTable;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Stored {@code {block}}, {@code {item}} and {@code {entity}} values index a catalog. Rows written under one model are
 * read under the next, and by the cloud's own build, so a name keeps its index when the model moves on.
 */
class VerboseCatalogOrderTest {
    private static final Map<String, String> REGISTRIES =
            Map.of("block", "minecraft:block", "item", "minecraft:item", "entity", "minecraft:entity_type");

    @Test
    void theCatalogsStartWithTheRegistryOrderOf26_3() {
        REGISTRIES.forEach((tag, registry) -> {
            IdTable first = ModelRegistryData.load(ProtocolVersion.V26_3).registry(registry);
            List<String> catalog = VerboseCodecs.catalog(tag);
            assertTrue(catalog.size() >= first.size(), tag);
            for (int id = 0; id < first.size(); id++) assertEquals(first.name(id), catalog.get(id), tag + " " + id);
        });
    }

    @Test
    void whatALaterModelAddsFollowsEveryNameOf26_3() {
        REGISTRIES.forEach((tag, registry) -> {
            IdTable first = ModelRegistryData.load(ProtocolVersion.V26_3).registry(registry);
            IdTable model = ModelRegistryData.load(ProtocolVersion.MODEL).registry(registry);
            List<String> catalog = VerboseCodecs.catalog(tag);
            for (int id = 0; id < model.size(); id++) {
                int stored = catalog.indexOf(model.name(id));
                assertTrue(stored >= 0, model.name(id));
                assertEquals(first.id(model.name(id)) < 0, stored >= first.size(), model.name(id));
            }
            if (catalog.size() > first.size()) assertEquals(first.size(), firstAdded(tag, registry), tag);
        });
    }

    /** The lowest catalog index of a name 26.3 lacks. */
    private static int firstAdded(String tag, String registry) {
        IdTable first = ModelRegistryData.load(ProtocolVersion.V26_3).registry(registry);
        List<String> catalog = VerboseCodecs.catalog(tag);
        for (int index = 0; index < catalog.size(); index++) if (first.id(catalog.get(index)) < 0) return index;
        return -1;
    }

    @Test
    void aModelValueIsStoredAtItsOwnName() {
        var blocks = DataTables.defaults().registry();
        IdTable modelBlocks = ModelRegistryData.load(ProtocolVersion.MODEL).registry("minecraft:block");
        // The engine's block index is the model's block registry ID.
        assertEquals(modelBlocks.size(), blocks.blocks().size());
        for (int state = 0; state < blocks.stateCount(); state++) {
            String key = blocks.blocks().get(blocks.blockIndex(state)).key();
            assertEquals(modelBlocks.name(blocks.blockIndex(state)), key);
            assertEquals(key, VerboseCodecs.catalog("block").get(VerboseCodecs.block(state)));
        }
        IdTable items = ModelRegistryData.load(ProtocolVersion.MODEL).registry("minecraft:item");
        for (int id = 0; id < items.size(); id++)
            assertEquals(items.name(id), VerboseCodecs.catalog("item").get(VerboseCodecs.item(id)));
        var entities = EntityTypes.defaults();
        IdTable modelEntities = ModelRegistryData.load(ProtocolVersion.MODEL).registry("minecraft:entity_type");
        assertEquals(modelEntities.size(), entities.types().size());
        for (int id = 0; id < modelEntities.size(); id++) {
            assertEquals(modelEntities.name(id), entities.byId(id).key());
            assertEquals(modelEntities.name(id), VerboseCodecs.catalog("entity").get(VerboseCodecs.entity(id)));
        }
    }
}
