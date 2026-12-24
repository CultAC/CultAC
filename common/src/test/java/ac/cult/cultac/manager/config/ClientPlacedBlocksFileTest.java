package ac.cult.cultac.manager.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.utils.latency.ClientPlacedBlock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientPlacedBlocksFileTest {
    private static final String CONFIG = "alerts:\n  print-to-console: false\nconfig-flavor: V2\nconfig-version: 23\n";
    private static final String ENTRY = """
            client-placed-blocks:
              - item: minecraft:bedrock
                components:
                  minecraft:custom_data:
                    PublicBukkitValues:
                      "network:id": "my_block"
                placed-as: minecraft:moss_block
            """;

    @TempDir
    Path directory;

    @BeforeAll
    static void bootstrap() {
        OfflineCultTestBootstrap.installConfig();
    }

    /** The file is of an older version, which the reload upgrades. */
    @Test
    void theEntryOfAnOperatorsFileIsRead() throws Exception {
        var entries = entries(CONFIG + ENTRY);
        assertEquals(1, entries.size());
        var item = OfflineCultTestBootstrap.item("minecraft:bedrock");
        assertEquals(ClientPlacedBlock.NONE, ClientPlacedBlock.stateOf(entries, item));
        item.setComponent(
                "minecraft:custom_data", CanonicalSnbt.parse("{PublicBukkitValues:{\"network:id\":\"my_block\"}}"));
        assertEquals(entries.getFirst().state(), ClientPlacedBlock.stateOf(entries, item));
    }

    @Test
    void aFileWithoutTheKeyListsNothing() throws Exception {
        assertTrue(entries(CONFIG).isEmpty());
    }

    private List<ClientPlacedBlock> entries(String config) throws Exception {
        Path canonical = Files.createDirectories(directory.resolve("canonical"));
        Files.writeString(canonical.resolve("config.yml"), config);
        var manager = new ConfigManagerFileImpl(directory.resolve("snapshot").toFile(), canonical);
        manager.reload();
        return ClientPlacedBlock.read(manager.getListElse(ClientPlacedBlock.KEY, List.of()), warning -> {
            throw new AssertionError(warning);
        });
    }
}
