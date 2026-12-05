package ac.cult.cultac.bedrock.prediction.geometry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelBlockStates;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import org.junit.jupiter.api.Test;

/** The bundled Bedrock collision catalog indexes Java 26.3 block states; the model's states must reach them. */
class BedrockServerStateMappingsTest {
    @Test
    void everyCatalogStateIsReachedFromTheModelStateOfTheSameName() {
        OfflineCultTestBootstrap.installConfig();
        var catalog = BedrockCollisionOverrideCatalog.bundled();
        ProtocolVersion catalogVersion = ProtocolVersion.of(catalog.javaProtocol());
        assertEquals(ProtocolVersion.V26_3, catalogVersion);
        int modelStates = DataTables.defaults().registry().stateCount();
        int[] toCatalog = BedrockServerStateMappings.create(
                ProtocolVersion.MODEL.protocol(), modelStates, catalog.javaProtocol(), catalog.javaStateCount());
        assertEquals(modelStates, toCatalog.length);

        var catalogNames = ModelRegistryData.load(catalogVersion);
        var modelNames = ModelRegistryData.load(ProtocolVersion.MODEL);
        assertEquals(catalog.javaStateCount(), catalogNames.blockStates().size());
        var forward = ModelBlockStates.load(catalogVersion, ProtocolVersion.MODEL);
        int sameName = 0;
        for (int catalogState = 0; catalogState < catalog.javaStateCount(); catalogState++) {
            int modelState = forward.toModel(catalogState);
            assertEquals(catalogState, toCatalog[modelState], catalogNames.blockStateName(catalogState));
            if (catalogNames.blockStateName(catalogState).equals(modelNames.blockStateName(modelState))) sameName++;
        }
        // Only the jukebox gained a property in 26.4; every other 26.3 state keeps its name.
        assertEquals(catalog.javaStateCount() - 2, sameName);

        // A block 26.4 added has no catalog state of its own and takes a 26.3 state's entry.
        int brittleIce =
                DataTables.defaults().registry().block("minecraft:brittle_ice").defaultState();
        assertTrue(toCatalog[brittleIce] >= 0 && toCatalog[brittleIce] < catalog.javaStateCount());
        var rekeyed = catalog.forServerStates(toCatalog);
        int stairs =
                DataTables.defaults().registry().block("minecraft:oak_stairs").defaultState();
        assertEquals(
                catalog.override(forward.toHost(stairs)).isPresent(),
                rekeyed.override(stairs).isPresent());
    }

    @Test
    void aHostWithoutViaVersionTranslatesNothing() {
        OfflineCultTestBootstrap.installConfig();
        assertFalse(BedrockServerStateMappings.hostTranslates(
                ProtocolVersion.MODEL.protocol(), ProtocolVersion.V26_3.protocol()));
    }
}
