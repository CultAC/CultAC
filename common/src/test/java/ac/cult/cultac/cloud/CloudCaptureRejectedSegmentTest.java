package ac.cult.cultac.cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.cultac.cloud.CaptureFixture.FakeUplink;
import ac.cult.cultac.cloud.RejectedCaptureProbe.Decoded;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Verdict;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundLogin;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Rejected tick ends across segment switches and late binds: every frame's verdict is its own, at its own seq. */
class CloudCaptureRejectedSegmentTest {
    private final Binder binder = new Binder();

    private static final class Binder implements SegmentBinder {
        final List<Consumer<String>> started = new ArrayList<>();

        @Override
        public void started(CultPlayer player, Consumer<String> bind, boolean playing) {
            started.add(bind);
        }

        void bind(int segment, String server) {
            started.get(segment).accept(server);
        }
    }

    @AfterEach
    void restore() {
        CloudCapture.segmentBinder(SegmentBinder.NONE);
        CloudCapture.uplinks(CloudCapture.Uplinks.NONE);
    }

    CaptureFixture fixture() {
        CaptureFixture fixture = new CaptureFixture(CaptureFixture.Host.PROXY, false);
        CloudCapture.segmentBinder(binder);
        fixture.phase(ConnectionPhase.CONFIGURATION);
        fixture.install();
        fixture.phase(ConnectionPhase.PLAY);
        return fixture;
    }

    private static void login(CaptureFixture fixture, int entityId) {
        fixture.capture.loginSent(new ClientboundLogin(
                entityId, false, new PlayerSpawnInfo(0, "minecraft:overworld", GameMode.SURVIVAL)));
        fixture.clientbound("login", (byte) 1);
    }

    private static void startConfiguration(CaptureFixture fixture) {
        fixture.capture.configurationStarted();
        fixture.clientbound("start_configuration");
        fixture.phase(ConnectionPhase.CONFIGURATION);
    }

    /** {@code pattern}'s ticks: 'A' a tick end the listeners ran for, 'R' one the timer rejected. */
    private static void ticks(CaptureFixture fixture, String pattern) {
        for (char kind : pattern.toCharArray()) {
            fixture.serverbound("set_carried_item", (byte) 0, (byte) 1);
            if (kind == 'A') {
                fixture.tickEnd();
            } else {
                long before = fixture.player.clientTickEnds.get();
                fixture.serverbound("client_tick_end");
                if (fixture.player.clientTickEnds.get() == before) fixture.player.clientTickEnds.incrementAndGet();
                rejected(fixture.capture);
                fixture.channel.runPendingTasks();
            }
        }
    }

    /** The listener's call for a tick end the timer rejected; reflective, so this class compiles without it. */
    private static void rejected(CloudCapture capture) {
        try {
            CloudCapture.class.getMethod("tickRejected").invoke(capture);
        } catch (ReflectiveOperationException missing) {
            throw new AssertionError("CloudCapture has no tickRejected", missing);
        }
    }

    private static List<Decoded> frames(FakeUplink socket) {
        return RejectedCaptureProbe.decode(socket.of(IntakeMessage.KindCase.FRAME));
    }

    private static void check(String name, FakeUplink socket, String pattern) {
        List<Decoded> frames = frames(socket);
        assertEquals(pattern.length(), frames.size(), name + " frames");
        for (int i = 0; i < frames.size(); i++) {
            Decoded frame = frames.get(i);
            Verdict verdict = frame.verdict();
            assertEquals(i, frame.seq(), name + " seq");
            assertFalse(verdict.getMissing(), name + " frame " + i + " missing");
            assertEquals(frame.seq(), verdict.getTickEndSeq(), name + " frame " + i + " tick_end_seq");
            if (pattern.charAt(i) == 'R') assertEquals(1, verdict.getEngineTick(), name + " frame " + i + " engine");
        }
    }

    @Test
    void rejectionsOnBothSidesOfASegmentSwitch() throws Exception {
        try (CaptureFixture fixture = fixture()) {
            login(fixture, 7);
            binder.bind(0, "a");
            fixture.channel.runPendingTasks();
            FakeUplink a = fixture.uplinks.socket("a");
            a.captureAll(fixture.player.getUniqueId());
            ticks(fixture, "ARRA");

            startConfiguration(fixture);
            fixture.phase(ConnectionPhase.PLAY);
            login(fixture, 9);
            binder.bind(1, "b");
            fixture.channel.runPendingTasks();
            FakeUplink b = fixture.uplinks.socket("b");
            b.captureAll(fixture.player.getUniqueId());
            ticks(fixture, "RARA");

            check("segment-switch", a, "ARRA");
            check("segment-switch", b, "RARA");
        }
    }

    @Test
    void rejectionsHeldBeforeALateBind() throws Exception {
        try (CaptureFixture fixture = fixture()) {
            login(fixture, 7);
            ticks(fixture, "RAR");
            binder.bind(0, "a");
            fixture.channel.runPendingTasks();
            FakeUplink a = fixture.uplinks.socket("a");
            a.captureAll(fixture.player.getUniqueId());
            ticks(fixture, "RA");
            check("late-bind", a, "RARRA");
        }
    }

    @Test
    void rejectionsAcrossAReconfigurationOnTheSameBackend() throws Exception {
        try (CaptureFixture fixture = fixture()) {
            login(fixture, 7);
            binder.bind(0, "a");
            fixture.channel.runPendingTasks();
            FakeUplink a = fixture.uplinks.socket("a");
            a.captureAll(fixture.player.getUniqueId());
            ticks(fixture, "AR");
            startConfiguration(fixture);
            fixture.phase(ConnectionPhase.PLAY);
            login(fixture, 7);
            binder.bind(1, "a");
            fixture.channel.runPendingTasks();
            a.captureAll(fixture.player.getUniqueId());
            ticks(fixture, "RRA");
            List<Decoded> frames = frames(a);
            assertEquals(
                    List.of(0L, 1L, 0L, 1L, 2L),
                    frames.stream().map(Decoded::seq).toList());
            for (Decoded frame : frames) {
                assertFalse(frame.verdict().getMissing());
                assertEquals(frame.seq(), frame.verdict().getTickEndSeq());
            }
        }
    }
}
