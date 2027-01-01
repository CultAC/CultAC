package ac.cult.cultac.companion.bridge;

import static ac.cult.cultac.bridge.protocol.ServerCapability.CLOUD_CHECKS_OFF;
import static ac.cult.cultac.bridge.protocol.ServerCapability.LOBBY;
import static ac.cult.cultac.bridge.protocol.ServerCapability.SERVER_CHECKS_OFF;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import ac.cult.cultac.bridge.protocol.ServerCapability;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class BridgeModuleTest {
    @Test
    void aProxyThatKnowsOnlyTheLobbyBitNeverHearsMoreThanTheConfigSays() throws Exception {
        for (Boolean lobby : new Boolean[] {null, false, true}) {
            for (boolean server : new boolean[] {false, true}) {
                for (boolean cloud : new boolean[] {false, true}) {
                    var config = new YamlConfiguration();
                    config.set("lobby", lobby);
                    config.set("disable-server-checks", server);
                    config.set("disable-cloud-checks", cloud);
                    boolean both = Boolean.TRUE.equals(lobby);
                    Set<ServerCapability> sent = EnumSet.noneOf(ServerCapability.class);
                    if (both || server) sent.add(SERVER_CHECKS_OFF);
                    if (both || cloud) sent.add(CLOUD_CHECKS_OFF);
                    if (sent.size() == 2) sent.add(LOBBY);
                    assertEquals(
                            ServerCapability.mask(sent),
                            BridgeModule.switches(config),
                            lobby + " " + server + " " + cloud);
                }
            }
        }
    }

    @Test
    void theShippedConfigTurnsNothingOff() throws Exception {
        try (var file = BridgeModule.class.getResourceAsStream("/config.yml")) {
            assertNotNull(file);
            var config = YamlConfiguration.loadConfiguration(new InputStreamReader(file, StandardCharsets.UTF_8));
            assertEquals(false, config.get("disable-server-checks"));
            assertEquals(false, config.get("disable-cloud-checks"));
            assertEquals(0, BridgeModule.switches(config));
        }
    }
}
