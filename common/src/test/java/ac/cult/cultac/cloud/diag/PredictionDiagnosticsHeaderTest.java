package ac.cult.cultac.cloud.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.platform.api.PlatformPlugin;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.ServerFacts;
import ac.cult.cultac.platform.api.manager.PlatformPluginManager;
import ac.cult.cultac.protocol.value.GameMode;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class PredictionDiagnosticsHeaderTest {
    private static final String SERVER_FIELDS =
            "server Paper 1.21.11-123-main@abc1234 (MC: 1.21.11), plugins ViaVersion 5.5.1, GrimAC 2.3.70";

    private static String header(String serverFields) {
        return PredictionDiagnostics.header("0.1.0-HEAD-5611f5f", "1.21.11", "vanilla", 114, "SURVIVAL", serverFields);
    }

    @Test
    void withoutServerFieldsTheHeaderEndsWithTheGameMode() {
        assertEquals(
                "agent 0.1.0-HEAD-5611f5f, client 1.21.11, brand vanilla, ping 114 ms, gamemode SURVIVAL",
                header(null));
    }

    @Test
    void theSentGameModeFollowsOnlyWhenItDiffers() {
        assertEquals("SURVIVAL", PredictionDiagnostics.gamemode(GameMode.SURVIVAL, GameMode.SURVIVAL));
        assertEquals("SURVIVAL", PredictionDiagnostics.gamemode(GameMode.SURVIVAL, null));
        assertEquals("SURVIVAL/CREATIVE", PredictionDiagnostics.gamemode(GameMode.SURVIVAL, GameMode.CREATIVE));
        assertEquals("unknown", PredictionDiagnostics.gamemode(null, null));
    }

    @Test
    void aLongBrandWithCommasNeitherForgesFieldsNorPushesOutTheServerFields() {
        String brand = "x, gamemode CREATIVE, server fake, plugins none, pad-to-63-pad-to-63-pad-to-63";
        brand = brand.substring(0, 63);
        String header = PredictionDiagnostics.header(
                "0.1.0-HEAD-5611f5f", "1.21.11", brand, 114, "SPECTATOR/ADVENTURE", SERVER_FIELDS);
        assertTrue(header.getBytes(StandardCharsets.UTF_8).length <= DiagCuts.MAX_HEADER_BYTES, header);
        assertEquals(header, DiagCuts.boundHeader(header));
        assertTrue(header.endsWith(", " + SERVER_FIELDS), header);
        List<String> fields = Arrays.asList(header.split(", "));
        assertEquals("brand " + brand.replace(',', ';').strip(), fields.get(2));
        assertEquals("gamemode SPECTATOR/ADVENTURE", fields.get(4));
        assertEquals("server Paper 1.21.11-123-main@abc1234 (MC: 1.21.11)", fields.get(5));
    }

    @Test
    void serverFieldsGoAfterTheGameMode() {
        String header = header(SERVER_FIELDS);
        assertEquals(
                "agent 0.1.0-HEAD-5611f5f, client 1.21.11, brand vanilla, ping 114 ms, gamemode SURVIVAL, "
                        + SERVER_FIELDS,
                header);
        assertEquals(
                List.of(
                        "agent 0.1.0-HEAD-5611f5f",
                        "client 1.21.11",
                        "brand vanilla",
                        "ping 114 ms",
                        "gamemode SURVIVAL",
                        "server Paper 1.21.11-123-main@abc1234 (MC: 1.21.11)",
                        "plugins ViaVersion 5.5.1",
                        "GrimAC 2.3.70"),
                Arrays.asList(header.split(", ")));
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
