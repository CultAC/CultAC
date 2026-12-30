package ac.cult.cultac.command.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.command.IsolatedCommandManager;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.network.routing.PlainPlaceholders;
import ac.cult.cultac.network.routing.TestNetworks;
import ac.cult.cultac.network.routing.TestNetworks.Players;
import ac.cult.cultac.platform.api.sender.Sender;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.incendo.cloud.CommandManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CultFindPlayerTest {
    private final CommandManager<Sender> manager = new IsolatedCommandManager();
    private final Sender sender = mock(Sender.class);
    private final List<Component> sent = new ArrayList<>();
    private final TestNetworks networks = new TestNetworks();
    private final Players here = new Players()
            .with(UUID.randomUUID(), "bob", null, "vanilla")
            .with(UUID.randomUUID(), "Adam", null, "lunarclient:1.8.9");
    private final Players onP7 = new Players()
            .with(UUID.randomUUID(), "Alice", "lobby", "vanilla")
            .with(UUID.randomUUID(), "Carl", "survival", "Fabric Loader")
            .with(UUID.randomUUID(), "Dana", "lobby", null);
    private PlainPlaceholders placeholders;

    @BeforeAll
    static void config() {
        OfflineCultTestBootstrap.installConfig();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        placeholders = new PlainPlaceholders();
        when(sender.hasPermission(anyString())).thenReturn(true);
        doAnswer(invocation -> sent.add(invocation.getArgument(0))).when(sender).sendMessage(any(Component.class));
        new CultFindPlayer().register(manager, null);
    }

    @AfterEach
    void tearDown() throws ReflectiveOperationException {
        NetworkModule.stop();
        placeholders.close();
    }

    /** This instance, p3, as the current routing, with p7 heard from. */
    private void networked() {
        TestNetworks.install(networks.service("p3").platform(here).start());
        networks.service("p7").platform(onP7).start();
    }

    private List<String> run(String line) {
        sent.clear();
        manager.commandExecutor()
                .executeCommand(sender, line)
                .handle((ran, failure) -> null)
                .join();
        return sent.stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .toList();
    }

    @Test
    void combinedFiltersShowTheValuesReturnedByTheOtherProxy() {
        TestNetworks.install(networks.service("p3").platform(here).start());
        var peer = networks.service("p7").platform(onP7).start();
        peer.searchDetails(
                uuid -> Map.of("mod", List.of("Replay Mod"), "sens", List.of("50"), "platform", List.of("java")));
        try {
            List<String> lines = run("cult findplayer mod=Replay sens=50 server=survival");
            assertEquals(2, lines.size());
            assertTrue(lines.getFirst().contains("Players matching mod=Replay sens=50 server=survival"));
            assertTrue(lines.get(1).contains("Carl on survival"));
            assertTrue(lines.get(1).contains("mod=Replay Mod; sens=50; server=survival"));
        } finally {
            networks.stop(peer);
        }
    }

    @Test
    void atMostAHundredPlayersAreListed() {
        for (int i = 0; i < 105; i++) here.with(UUID.randomUUID(), String.format("P%03d", i), null, "forge");
        networked();
        List<String> lines = run("cult findplayer brand=forge");
        assertEquals(102, lines.size());
        assertEquals("Cult » Players whose brand contains forge · 105 online", lines.getFirst());
        assertEquals("» P000 on p3 · forge", lines.get(1));
        assertEquals("» P099 on p3 · forge", lines.get(100));
        assertEquals("...and 5 more. Type more of the brand name to narrow it down.", lines.getLast());
    }

    @Test
    void theCommandNeedsItsPermission() {
        networked();
        when(sender.hasPermission(anyString())).thenReturn(false);
        assertEquals(List.of(), run("cult findplayer"));
        when(sender.hasPermission(CultFindPlayer.PERMISSION)).thenReturn(true);
        assertEquals(5, run("cult findplayer").size());
    }

    @Test
    void repeatedSearchAsksSenderToWait() {
        networked();
        run("cult findplayer brand=vanilla");
        assertTrue(run("cult findplayer brand=vanilla").getFirst().contains("wait a moment"));
    }

    @Test
    void summaryLinksPreserveQuotedBrands() {
        here.with(UUID.randomUUID(), "Quoted", null, "Client bogus=test \"quoted\" \\ path");
        networked();
        run("cult findplayer");
        String command = sent.stream()
                .map(Component::clickEvent)
                .filter(Objects::nonNull)
                .map(event -> ((ClickEvent.Payload.Text) event.payload()).value())
                .filter(value -> value.contains("bogus"))
                .findFirst()
                .orElseThrow();
        assertTrue(run(command.substring(1)).stream().anyMatch(line -> line.contains("Quoted")));
    }
}
