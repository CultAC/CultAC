package ac.cult.cultac.cloud;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.cloud.CaptureFixture.FakeUplink;
import ac.cult.cultac.cloud.CaptureFixture.Host;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Join;
import ac.cult.cultac.cloud.intake.v3.Profile;
import ac.cult.cultac.cloud.transport.CloudConnection;
import ac.cult.cultac.cloud.wire.IntakeWire;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundLogin;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/** What a JOIN says about where its segment starts and what the client was sent. */
class CloudCaptureJoinTest {
    private static final Map<String, List<String>> DAMAGE_TYPES =
            Map.of("minecraft:damage_type", List.of("minecraft:arrow", "minecraft:magic"));
    private static final Map<String, List<String>> SENT_REGISTRIES = Map.of(
            "minecraft:damage_type", List.of("minecraft:arrow", "minecraft:magic"),
            "minecraft:trim_material", List.of("minecraft:diamond", "example:glow"));

    @AfterEach
    void restore() {
        CloudCapture.segmentBinder(SegmentBinder.NONE);
    }

    /** Installed while configuring, so the segment starts at the backend's login. */
    private static CaptureFixture atLogin() {
        CaptureFixture fixture = new CaptureFixture(Host.PROXY, false);
        CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
        fixture.phase(ConnectionPhase.CONFIGURATION);
        fixture.install();
        fixture.phase(ConnectionPhase.PLAY);
        fixture.capture.loginSent(
                new ClientboundLogin(7, false, new PlayerSpawnInfo(0, "minecraft:overworld", GameMode.SURVIVAL)));
        fixture.clientbound("login", (byte) 1);
        fixture.channel.runPendingTasks();
        return fixture;
    }

    private static List<Join> joins(FakeUplink socket) {
        return socket.of(IntakeMessage.KindCase.JOIN).stream()
                .map(IntakeMessage::getJoin)
                .toList();
    }

    @Test
    void aSegmentStartedAtALoginIsNotResumed() {
        try (CaptureFixture fixture = atLogin()) {
            Join join = joins(fixture.uplinks.socket("a")).get(0);
            assertFalse(join.getResumed());
            assertEquals(7, join.getEntityId());
        }
    }

    @Test
    void aSegmentStartedMidPlayIsResumed() {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            assertTrue(joins(fixture.uplinks.socket("a")).get(0).getResumed());
        }
    }

    @Test
    void aReconnectResumesASegmentThatStartedAtALogin() {
        try (CaptureFixture fixture = atLogin()) {
            FakeUplink a = fixture.uplinks.socket("a");
            UUID player = fixture.player.getUniqueId();
            a.captureAll(player);
            fixture.tickEnd();
            a.streams.get(player).disconnected(a.generation);
            a.generation++;
            a.streams.get(player).connected(a.generation);
            fixture.channel.runPendingTasks();
            List<Join> joins = joins(a);
            assertEquals(2, joins.size());
            assertFalse(joins.get(0).getResumed());
            assertTrue(joins.get(1).getResumed());
            assertEquals(7, joins.get(1).getEntityId(), "the login's facts still go");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {774, 777})
    void aClientGetsTheRegistriesAsItsOwnWireSentThem(int protocol) {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            Mockito.when(fixture.platform.getClientProtocol()).thenReturn(ProtocolVersion.of(protocol));
            fixture.receivedRegistries(ProtocolVersion.of(protocol), SENT_REGISTRIES);
            fixture.uplinks.terms = CloudConnection.Terms.sections(2, 2);
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            Join join = joins(fixture.uplinks.socket("a")).get(0);
            assertEquals(protocol, join.getClientProtocol());
            SENT_REGISTRIES.forEach((registry, names) ->
                    assertEquals(names, join.getRegistriesMap().get(registry).getEntriesList(), registry));
        }
    }

    @Test
    void aRegistryPastTheNameBudgetIsLeftOutWhole() {
        List<String> songs = new ArrayList<>();
        for (int i = 0; songs.size() * 40 <= CloudCapture.REGISTRY_NAME_BYTES; i++)
            songs.add("example:song_" + "x".repeat(24) + i);
        Map<String, List<String>> sent = new LinkedHashMap<>(SENT_REGISTRIES);
        sent.put("minecraft:jukebox_song", songs);
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            Mockito.when(fixture.platform.getClientProtocol()).thenReturn(ProtocolVersion.V26_3);
            fixture.receivedRegistries(ProtocolVersion.V26_3, sent);
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            Join join = joins(fixture.uplinks.socket("a")).get(0);
            assertEquals(SENT_REGISTRIES.keySet(), join.getRegistriesMap().keySet());
        }
    }

    @Test
    void aClientBehindATranslatorGetsNoRegistries() {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            Mockito.when(fixture.platform.getClientProtocol()).thenReturn(ProtocolVersion.of(769));
            fixture.receivedRegistries(ProtocolVersion.V26_3, DAMAGE_TYPES);
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            Join join = joins(fixture.uplinks.socket("a")).get(0);
            assertEquals(769, join.getClientProtocol());
            assertTrue(join.getRegistriesMap().isEmpty());
        }
    }

    @Test
    void noRegistriesAreSentBeforeTheClientReceivedAny() {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            assertTrue(
                    joins(fixture.uplinks.socket("a")).get(0).getRegistriesMap().isEmpty());
        }
    }

    @Test
    void theClientProfileFollowsTheJoinOnASocketThatTakesIt() {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            assertFalse(fixture.uplinks.socket("a").kinds().contains(IntakeMessage.KindCase.PROFILE));
        }
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.uplinks.profiles = true;
            fixture.install();
            FakeUplink socket = fixture.uplinks.socket("a");
            List<IntakeMessage.KindCase> kinds = socket.kinds();
            assertTrue(kinds.indexOf(IntakeMessage.KindCase.PROFILE) > kinds.indexOf(IntakeMessage.KindCase.JOIN));
            Profile profile = socket.of(IntakeMessage.KindCase.PROFILE).get(0).getProfile();
            assertArrayEquals(
                    IntakeWire.uuid(fixture.player.getUniqueId()),
                    profile.getPlayer().toByteArray());
            assertEquals(fixture.player.getVersionName(), profile.getVersion());
            assertFalse(profile.hasHorizontalSensitivity());
        }
    }

    @Test
    void theProfileCarriesChannelsOnlyOnCaptureExtension1() {
        for (int capture : new int[] {0, IntakeWire.CAPTURE_VERSION}) {
            try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
                CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
                fixture.uplinks.profiles = true;
                fixture.uplinks.terms = fixture.uplinks.terms.capture(capture);
                fixture.player.pluginChannelManager.handleChannelRegistered("example:b");
                fixture.player.pluginChannelManager.handleChannelRegistered("example:a");
                fixture.install();
                Profile profile = fixture.uplinks
                        .socket("a")
                        .of(IntakeMessage.KindCase.PROFILE)
                        .get(0)
                        .getProfile();
                assertEquals(capture == 0 ? List.of() : List.of("example:a", "example:b"), profile.getChannelsList());
                assertEquals(List.of(), profile.getModsList());
            }
        }
    }

    @Test
    void theProfileChecksStopWhenTheSegmentEndsOrLosesItsSocket() throws ReflectiveOperationException {
        for (boolean socketLost : new boolean[] {false, true}) {
            try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
                CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
                fixture.uplinks.profiles = true;
                fixture.install();
                Future<?> checks = profileChecks(fixture);
                assertNotNull(checks);
                assertFalse(checks.isDone());
                if (socketLost) {
                    fixture.uplinks.opens = false;
                    fixture.install();
                } else {
                    fixture.capture.configurationStarted();
                    fixture.channel.runPendingTasks();
                }
                assertTrue(checks.isCancelled(), "socket lost: " + socketLost);
            }
        }
    }

    /** The open segment's scheduled profile checks. */
    private static Future<?> profileChecks(CaptureFixture fixture) throws ReflectiveOperationException {
        Field segment = CloudCapture.class.getDeclaredField("segment");
        segment.setAccessible(true);
        Object open = segment.get(fixture.capture);
        Field checks = open.getClass().getDeclaredField("profileChecks");
        checks.setAccessible(true);
        return (Future<?>) checks.get(open);
    }
}
