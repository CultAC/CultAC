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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class PredictionDiagnosticsHeaderTest {
    private static final String SERVER_FIELDS =
            "server Paper 1.21.11-123-main@abc1234 (MC: 1.21.11), plugins ViaVersion 5.5.1, GrimAC 2.3.70";

    private static String header(String serverFields) {
        return header(Map.of(), serverFields);
    }

    private static String header(Map<String, String> context, String serverFields) {
        return PredictionDiagnostics.header(
                "0.1.0-HEAD-5611f5f", "1.21.11", "vanilla", 114, "SURVIVAL", context, serverFields);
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
    void theContextGoesAfterTheGameModeWithItsKeysSorted() {
        Map<String, String> context = new LinkedHashMap<>();
        context.put("scenario", "flower-power");
        context.put("mode", "br-solo");
        context.put("map", "highland");
        assertEquals(
                "agent 0.1.0-HEAD-5611f5f, client 1.21.11, brand vanilla, ping 114 ms, gamemode SURVIVAL,"
                        + " context map=highland mode=br-solo scenario=flower-power, " + SERVER_FIELDS,
                header(context, SERVER_FIELDS));
    }

    @Test
    void theContextIsCutAtAPairBoundaryWithin96Bytes() {
        Map<String, String> context = new LinkedHashMap<>();
        context.put("aaaaaaaaaaaaaaaa", "x".repeat(32));
        context.put("bbbbbbbbbbbbbbbb", "y".repeat(29));
        context.put("cccccccccccccccc", "z".repeat(32));
        String pairs = PredictionDiagnostics.contextPairs(context);
        assertEquals("aaaaaaaaaaaaaaaa=" + "x".repeat(32) + " bbbbbbbbbbbbbbbb=" + "y".repeat(29), pairs);
        assertEquals(PredictionDiagnostics.MAX_CONTEXT_BYTES, pairs.length());
        context.put("bbbbbbbbbbbbbbbb", "y".repeat(30));
        assertEquals("aaaaaaaaaaaaaaaa=" + "x".repeat(32), PredictionDiagnostics.contextPairs(context));
    }

    @Test
    void theFirstLineStaysWithin256BytesWithTheServerFieldsLast() {
        Map<String, String> context = new LinkedHashMap<>();
        for (char key = 'a'; key < 'g'; key++) context.put(String.valueOf(key).repeat(16), "v".repeat(32));
        String line = DiagCuts.boundHeader(PredictionDiagnostics.withState(header(context, SERVER_FIELDS), "state"))
                .split("\n")[0];
        assertTrue(line.getBytes(StandardCharsets.UTF_8).length <= DiagCuts.MAX_HEADER_BYTES);
        assertTrue(line.indexOf(", context ") < line.indexOf(", server "), line);
    }

    @Test
    void aLongBrandWithCommasNeitherForgesFieldsNorPushesOutTheServerFields() {
        String brand = "x, gamemode CREATIVE, context mode=duels, server fake, plugins none, pad-to-63";
        brand = brand.substring(0, 63);
        Map<String, String> context = new LinkedHashMap<>();
        for (char key = 'a'; key < 'g'; key++) context.put(String.valueOf(key).repeat(16), "v".repeat(32));
        for (String serverFields : List.of(SERVER_FIELDS, "server Paper, plugins none")) {
            String header = PredictionDiagnostics.header(
                    "0.1.0-HEAD-5611f5f", "1.21.11", brand, 114, "SPECTATOR/ADVENTURE", context, serverFields);
            assertTrue(header.getBytes(StandardCharsets.UTF_8).length <= DiagCuts.MAX_HEADER_BYTES, header);
            assertEquals(header, DiagCuts.boundHeader(header));
            assertTrue(header.endsWith(", " + serverFields), header);
            List<String> fields = Arrays.asList(header.split(", "));
            assertEquals("brand " + brand.replace(',', ';').strip(), fields.get(2));
            assertEquals("gamemode SPECTATOR/ADVENTURE", fields.get(4));
            String afterGameMode = serverFields.equals(SERVER_FIELDS)
                    ? "server Paper 1.21.11-123-main@abc1234 (MC: 1.21.11)"
                    : "context " + "a".repeat(16) + "=" + "v".repeat(32);
            assertEquals(afterGameMode, fields.get(5));
        }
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
