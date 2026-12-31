package ac.cult.cultac.cloud.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.platform.api.PlatformPlugin;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.ServerFacts;
import ac.cult.cultac.platform.api.manager.PlatformPluginManager;
import ac.cult.cultac.protocol.value.GameMode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class PredictionDiagnosticsHeaderTest {
    @Test
    void theSentGameModeFollowsOnlyWhenItDiffers() {
        assertEquals("SURVIVAL", PredictionDiagnostics.gamemode(GameMode.SURVIVAL, GameMode.SURVIVAL));
        assertEquals("SURVIVAL", PredictionDiagnostics.gamemode(GameMode.SURVIVAL, null));
        assertEquals("SURVIVAL/CREATIVE", PredictionDiagnostics.gamemode(GameMode.SURVIVAL, GameMode.CREATIVE));
        assertEquals("unknown", PredictionDiagnostics.gamemode(null, null));
    }

    @Test
    void serverFieldsListTheEnabledKnownPluginsInFixedOrder() {
        PlatformPluginManager plugins = Mockito.mock(PlatformPluginManager.class);
        Mockito.when(plugins.getPlugins()).thenReturn(new PlatformPlugin[] {
            plugin("GrimAC", "2.3.70", true),
            plugin("Essentials", "2.21", true),
            plugin("viaversion", "5.5.1", true),
            plugin("ProtocolLib", "5.3.0", false),
            plugin("packetevents", "2.9.0,dev", true)
        });
        assertEquals(
                "server Paper 1.21.11-123-main@abc1234 (MC: 1.21.11), plugins viaversion 5.5.1, GrimAC 2.3.70,"
                        + " packetevents 2.9.0;dev",
                PredictionDiagnostics.serverFields(server("Paper 1.21.11-123-main@abc1234 (MC: 1.21.11)"), plugins));
    }

    private static PlatformServer server(String software) {
        PlatformServer server = Mockito.mock(PlatformServer.class);
        Mockito.when(server.cloudFacts()).thenReturn(new ServerFacts(50_000, software, Map.of()));
        return server;
    }

    private static PlatformPlugin plugin(String name, String version, boolean enabled) {
        return new PlatformPlugin() {
            @Override
            public boolean isEnabled() {
                return enabled;
            }

            @Override
            public String getName() {
                return name;
            }

            @Override
            public String getVersion() {
                return version;
            }
        };
    }
}
