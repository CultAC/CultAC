package ac.cult.cultac.cloud;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.CloudVerboseOnly;
import ac.cult.cultac.checks.impl.chat.ChatB;
import ac.cult.cultac.checks.impl.chat.ChatC;
import ac.cult.cultac.checks.impl.chat.ChatD;
import ac.cult.cultac.checks.impl.chat.ChatE;
import ac.cult.cultac.checks.impl.crash.CrashE;
import ac.cult.cultac.checks.impl.exploit.ExploitA;
import ac.cult.cultac.checks.impl.exploit.ExploitB;
import ac.cult.cultac.checks.impl.exploit.ExploitC;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.movement.timer.ItemUseBurst;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.FlagCaller;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.RecordedInput;
import ac.cult.cultac.checks.impl.prediction.SuperDebug;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Speed;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Strafe;
import ac.cult.cultac.cloud.CaptureFixture.FakeUplink;
import ac.cult.cultac.cloud.CaptureFixture.Host;
import ac.cult.cultac.cloud.diag.Cut;
import ac.cult.cultac.cloud.diag.DiagWatch;
import ac.cult.cultac.cloud.diag.Limits;
import ac.cult.cultac.cloud.intake.v3.DiagCoverage;
import ac.cult.cultac.cloud.intake.v3.DiagPart;
import ac.cult.cultac.cloud.intake.v3.Flag;
import ac.cult.cultac.cloud.intake.v3.Intake;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Record;
import ac.cult.cultac.cloud.intake.v3.Setback;
import ac.cult.cultac.cloud.intake.v3.SetbackKind;
import ac.cult.cultac.cloud.intake.v3.Verdict;
import ac.cult.cultac.cloud.wire.IntakeWire;
import ac.cult.cultac.manager.datastore.DataStoreLifecycle;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.manager.player.setback.SetbackReason;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommandSigned;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.ChatVisibility;
import ac.cult.cultac.protocol.value.ClientInformation;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.MainHand;
import ac.cult.cultac.protocol.value.ParticleStatus;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.channel.Channel;
import io.netty.channel.DefaultEventLoop;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/** What the capture adds to a player's checks never stops them, and costs nothing while the upload is off. */
class CloudCaptureIsolationTest {
    @AfterEach
    void restore() {
        CloudCapture.segmentBinder(SegmentBinder.NONE);
    }

    /** A player already in play when the capture installs, joined on socket {@code a}, every packet wanted. */
    private static CaptureFixture joined(Host host) {
        CaptureFixture fixture = new CaptureFixture(host, false);
        CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
        fixture.install();
        fixture.uplinks.socket("a").captureAll(fixture.player.getUniqueId());
        return fixture;
    }

    @Test
    void aThrowingEngineLeavesTheVerdictMissing() throws Exception {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            Object entities = get(fixture.player, "compensatedEntities");
            set(fixture.player, "compensatedEntities", null);
            try {
                assertDoesNotThrow(fixture::tickEnd, "the engine's read throws");
            } finally {
                set(fixture.player, "compensatedEntities", entities);
            }
            fixture.tickEnd();

            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            assertEquals(2, verdicts.size());
            assertTrue(verdicts.get(0).getMissing());
            assertFalse(verdicts.get(1).getMissing());
        }
    }

    @Test
    void aSendHandlerThatThrowsReturnsNormally() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            CloudCapture capture = fixture.capture;
            assertDoesNotThrow(() -> capture.loginSent(null));
            assertDoesNotThrow(() -> capture.respawnSent(null));
            assertDoesNotThrow(() -> capture.gameModeSent(null));
            fixture.tickEnd();
            assertEquals(1, verdicts(fixture.uplinks.socket("a")).size(), "the segment keeps uploading");
        }
    }

    @Test
    void anAttackGoesOutWithItsGeometry() throws Exception {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            PlayerReach reach = attacked(fixture);
            assertTrue(fixture.capture.streaming());

            double before = reach.violations;
            reach.onPlayerTickEnd(null);
            assertTrue(reach.violations > before);
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            Verdict verdict = verdicts.get(verdicts.size() - 1);
            assertEquals(1, verdict.getGeometryCount());
            assertEquals(0, verdict.getGeometry(0).getAttack());
            assertEquals("minecraft:player", verdict.getGeometry(0).getType());
            assertTrue(verdict.getGeometry(0).hasReach());
            assertEquals(100, verdict.getTarget().getEntityId());
        }
    }

    @Test
    void aFlagRaisedAtATickEndIsInThatTicksVerdict() throws Exception {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            PlayerReach reach = attacked(fixture);
            fixture.serverbound("client_tick_end");
            fixture.player.clientTickEnds.incrementAndGet();
            fixture.player.checkManager.dispatchReceiveHandlers(new PacketReceiveEvent<>(
                    fixture.user,
                    ConnectionPhase.PLAY,
                    ServerboundPackets.CLIENT_TICK_END,
                    ServerboundPackets.CLIENT_TICK_END.opaqueValue()));
            fixture.channel.runPendingTasks();
            assertTrue(reach.violations > 0);
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            assertEquals(
                    List.of(Flag.newBuilder()
                            .setCheck("PlayerReach")
                            .setViolationsHundredths((int) Math.round(reach.violations * 100))
                            .build()),
                    verdicts.get(verdicts.size() - 1).getFlagsList());
        }
    }

    @Test
    void onlyAnAllowlistedCheckOfAStreamedPlayerHasItsVerboseRead() throws Exception {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            assertTrue(fixture.capture.streaming());
            TimerCheck timer = fixture.player.checkManager.getCheck(TimerCheck.class);
            Nameless other = new Nameless(fixture.player);
            assertTrue(fixture.capture.recordsVerbose(timer));
            assertFalse(fixture.capture.recordsVerbose(other));

            AtomicInteger reads = new AtomicInteger();
            Supplier<String> verbose = () -> "v" + reads.incrementAndGet();
            fixture.capture.flagged(other, 1, verbose);
            assertEquals(0, reads.get(), "a check off the allowlist had its verbose read");
            for (int i = 0; i < IntakeWire.MAX_VERBOSE_FLAGS + 2; i++) fixture.capture.flagged(timer, i, verbose);
            assertEquals(IntakeWire.MAX_VERBOSE_FLAGS, reads.get(), "a verbose was read past the tick's room");
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<Flag> flags = verdicts.get(verdicts.size() - 1).getFlagsList();
            assertEquals(IntakeWire.MAX_VERBOSE_FLAGS + 3, flags.size());
            assertEquals("", flags.get(0).getVerbose());
            assertEquals("v1", flags.get(1).getVerbose());
            assertEquals("", flags.get(flags.size() - 1).getVerbose());
        }
    }

    @Test
    void aPacketCheckWhoseVerboseIsItsEvidenceSendsItInPlay() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            CrashE crash = fixture.player.checkManager.getCheck(CrashE.class);
            ExploitC exploit = fixture.player.checkManager.getCheck(ExploitC.class);
            assertTrue(fixture.capture.recordsVerbose(crash));
            fixture.capture.flagged(crash, 1, () -> "viewDistance=-3");
            fixture.capture.flagged(exploit, 1, () -> "Too many plugin channels used: 200");
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<Flag> flags = verdicts.get(verdicts.size() - 1).getFlagsList();
            assertEquals(List.of("CrashE", "ExploitC"), flags.stream().map(Flag::getCheck).toList());
            assertEquals("viewDistance=-3", flags.get(0).getVerbose());
            assertEquals("Too many plugin channels used: 200", flags.get(1).getVerbose());
        }
    }

    @Test
    void anItemUseFlagSendsItsBalanceInPlay() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            ItemUseBurst burst = fixture.player.itemUseBurst;
            assertTrue(fixture.capture.recordsVerbose(burst));
            fixture.capture.flagged(burst, 1, () -> "expected=32.00,ticks=19,unslowed=13,debt=12.00,using");
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<Flag> flags = verdicts.get(verdicts.size() - 1).getFlagsList();
            assertEquals(List.of("ItemUseBurst"), flags.stream().map(Flag::getCheck).toList());
            assertEquals("expected=32.00,ticks=19,unslowed=13,debt=12.00,using", flags.get(0).getVerbose());
        }
    }

    @Test
    void movementVerboseGoesOnceATickAndYieldsToPacketChecks() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            OffsetHandler simulation = fixture.player.checkManager.getListener(OffsetHandler.class);
            Speed speed = fixture.player.checkManager.getListener(Speed.class);
            Strafe strafe = fixture.player.checkManager.getListener(Strafe.class);
            TimerCheck timer = fixture.player.checkManager.getCheck(TimerCheck.class);
            assertTrue(fixture.capture.recordsVerbose(simulation));
            assertTrue(fixture.capture.recordsVerbose(speed));
            fixture.capture.flagged(simulation, 1, () -> "0.0313 0.0313,0,0");
            fixture.capture.flagged(speed, 1, () -> "0.0313 0.0313,0,0");
            fixture.capture.flagged(strafe, 1, () -> "0.5 0,0,0.5");
            fixture.capture.flagged(speed, 2, () -> "0.7 0.7,0,0");
            for (int i = 0; i < 3; i++) {
                int index = i;
                fixture.capture.flagged(timer, i, () -> "t" + index);
            }
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<String> verbose = verdicts.get(verdicts.size() - 1).getFlagsList().stream()
                    .map(Flag::getVerbose)
                    .toList();
            assertEquals(List.of("0.0313 0.0313,0,0", "", "", "", "t0", "t1", "t2"), verbose);
        }
    }

    @Test
    void aMovementCheckBesideSimulationKeepsItsOwnVerbose() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            OffsetHandler simulation = fixture.player.checkManager.getListener(OffsetHandler.class);
            NoFallPseudo groundSpoof = fixture.player.checkManager.getListener(NoFallPseudo.class);
            PredictionResult result = new PredictionResult(fixture.player, null, null, Vec3.ZERO, null, null, null);
            result.setProfilePredictionVector(new Vec3(0.03125, 0, 0));
            result.addFlag(groundSpoof, () -> "manufactured_collision", 1);
            fixture.capture.flagged(simulation, 1, result::recordedVerbose);
            new FlagCaller(fixture.player).onPredictionComplete(new PredictionComplete(result));
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<Flag> flags = verdicts.get(verdicts.size() - 1).getFlagsList();
            assertEquals(List.of("Simulation", "GroundSpoof"), flags.stream().map(Flag::getCheck).toList());
            assertEquals(
                    List.of("0.0313 0.0313,0,0", "0.0313 0.0313,0,0 manufactured_collision"),
                    flags.stream().map(Flag::getVerbose).toList());
        }
    }

    @Test
    void onlyTheObserverReceivesCompactInputKeys() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            InputKeys check = fixture.player.checkManager.getListener(InputKeys.class);
            PredictionResult result = new PredictionResult(fixture.player, null, null, Vec3.ZERO, null, null, null);
            result.setProfilePredictionVector(Vec3.ZERO);
            KnownInput keys = new KnownInput(true, false, false, true, true, false, true);
            RecordedInput detail = new RecordedInput(0.049145, keys);
            result.addFlag(check, detail, 1);
            new FlagCaller(fixture.player).onPredictionComplete(new PredictionComplete(result));
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<Flag> flags = verdicts.get(verdicts.size() - 1).getFlagsList();
            assertEquals(1, flags.size());
            assertEquals("InputKeys", flags.get(0).getCheck());
            assertEquals("0 0,0,0 .049145 keys=F--RJ-S", flags.get(0).getVerbose());
            assertEquals(".049145 " + keys, detail.getString());
        }
    }

    @Test
    void aCheckOnTrialSendsItsVerboseThoughNoListNamesIt() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            OnTrial trial = new OnTrial(fixture.player);
            assertFalse(CloudCapture.VERBOSE_CHECKS.contains(trial.getLatestName()));
            assertTrue(fixture.capture.recordsVerbose(trial));

            assertFalse(trial.flag("reach=3.2"));
            assertFalse(trial.flag("reach=3.4"));
            assertEquals(0, trial.getViolations());
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<Flag> flags = verdicts.get(verdicts.size() - 1).getFlagsList();
            assertEquals(
                    List.of("OnTrialProbe", "OnTrialProbe"),
                    flags.stream().map(Flag::getCheck).toList());
            assertEquals(
                    List.of("reach=3.2", "reach=3.4"),
                    flags.stream().map(Flag::getVerbose).toList());
            assertEquals(
                    List.of(100, 200),
                    flags.stream().map(Flag::getViolationsHundredths).toList());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theStaffAlertStillShowsTheVerboseAndTheIdentifier() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            NoFallPseudo groundSpoof = Mockito.mock(NoFallPseudo.class);
            PredictionResult result = new PredictionResult(fixture.player, null, null, Vec3.ZERO, null, null, null);
            result.setProfilePredictionVector(new Vec3(0.03125, 0, 0));
            result.addFlag(groundSpoof, () -> "manufactured_collision", 1);
            new FlagCaller(fixture.player).onPredictionComplete(new PredictionComplete(result));
            ArgumentCaptor<Supplier<String>> verbose = ArgumentCaptor.forClass(Supplier.class);
            ArgumentCaptor<Supplier<String>> alert = ArgumentCaptor.forClass(Supplier.class);
            ArgumentCaptor<Supplier<String>> recorded = ArgumentCaptor.forClass(Supplier.class);
            Mockito.verify(groundSpoof).flag(verbose.capture(), alert.capture(), recorded.capture());
            assertEquals("manufactured_collision", verbose.getValue().get());
            assertEquals("manufactured_collision " + result.shownIdentifier(), alert.getValue().get());
            assertEquals("0.0313 0.0313,0,0 manufactured_collision", recorded.getValue().get());
        }
    }

    @Test
    void blockUpdatesGoOutRawOnlyWhileTheWatchHoldsItsLease() throws InterruptedException {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            fixture.uplinks.terms = fixture.uplinks.terms.capture(IntakeWire.CAPTURE_VERSION);
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            FakeUplink a = fixture.uplinks.socket("a");
            UUID player = fixture.player.getUniqueId();
            a.captureAll(player);
            int id = fixture.id(PacketDirection.CLIENTBOUND, "block_update");
            byte[] position = ByteBuffer.allocate(8).putLong(70).array();

            fixture.clientbound("block_update", position[0], position[1], position[2], position[3], position[4],
                    position[5], position[6], position[7], (byte) 9);
            fixture.tickEnd();
            assertEquals(0, clientbound(a, id));

            a.diagnostics.connected(a.generation, Limits.of(true, 0, 0, 0, 0, 0, 0, 0, 0));
            a.reply(player, new IntakeWire.DiagWatchReply(player, 1));
            fixture.channel.runPendingTasks();
            DiagWatch watch = (DiagWatch) fixture.player.checkManager.getListener(SuperDebug.class).watch();
            assertNotNull(watch);
            fixture.clientbound("block_update", position[0], position[1], position[2], position[3], position[4],
                    position[5], position[6], position[7], (byte) 9);
            fixture.tickEnd();
            assertEquals(1, clientbound(a, id));

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!watch.ended()) {
                if (System.nanoTime() > deadline) throw new AssertionError("the lease never ended");
                Thread.sleep(20);
            }
            fixture.clientbound("block_update", position[0], position[1], position[2], position[3], position[4],
                    position[5], position[6], position[7], (byte) 9);
            fixture.tickEnd();
            assertEquals(1, clientbound(a, id));
        }
    }

    /** The clientbound records of packet {@code id} the socket was sent. */
    private static long clientbound(FakeUplink socket, int id) {
        return socket.of(IntakeMessage.KindCase.FRAME).stream()
                .flatMap(message -> message.getFrame().getRecordsList().stream())
                .filter(record -> record.getBodyCase() == Record.BodyCase.CLIENTBOUND
                        && record.getClientbound().byteAt(0) == id)
                .count();
    }

    @Test
    void aCheckWhoseVerboseHoldsTextAPlayerWroteSendsNone() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            List<Check> checks = List.of(
                    fixture.player.checkManager.getCheck(ExploitA.class),
                    fixture.player.checkManager.getCheck(ExploitB.class));
            AtomicInteger reads = new AtomicInteger();
            for (Check check : checks) {
                assertFalse(fixture.capture.recordsVerbose(check), check.getCheckName());
                fixture.capture.flagged(check, 1, () -> "typed " + reads.incrementAndGet());
            }
            assertEquals(0, reads.get());
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<Flag> flags = verdicts.get(verdicts.size() - 1).getFlagsList();
            assertEquals(List.of("ExploitA", "ExploitB"), flags.stream().map(Flag::getCheck).toList());
            for (Flag flag : flags) assertEquals("", flag.getVerbose());
        }
    }

    @Test
    void aFlaggedMessageOrCommandIsUploadedWithoutItsPasswordAndNoOtherOneIs() throws Exception {
        Field dataStore = CultAPI.class.getDeclaredField("dataStoreLifecycle");
        dataStore.setAccessible(true);
        Object original = dataStore.get(CultAPI.INSTANCE);
        dataStore.set(
                CultAPI.INSTANCE,
                new DataStoreLifecycle(CultAPI.INSTANCE.getGrimPlugin(), CultAPI.INSTANCE.getBackendRegistry()));
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            CultPlayer player = fixture.player;
            player.setExperimentalChecks(true);
            player.openWindow.onClientOpenOrCloseWindow(true);
            player.isSprinting = true;
            player.packetStateData.playerLoadedIntoLevel = true;
            List<Check> checks = List.of(
                    player.checkManager.getCheck(ChatB.class),
                    player.checkManager.getCheck(ChatC.class),
                    player.checkManager.getCheck(ChatD.class),
                    player.checkManager.getCheck(ChatE.class));
            for (Check check : checks) {
                assertTrue(fixture.capture.recordsVerbose(check), check.getCheckName());
                check.setEnabled(true);
            }
            player.checkManager.getCheck(ChatD.class).observe(new ClientInformation(
                    "en_us", 2, ChatVisibility.HIDDEN, true, 0, MainHand.RIGHT, false, false, ParticleStatus.ALL));

            assertEquals(everyChatCheck("message=typed <b>text</b> "), uploaded(fixture, checks, "typed <b>text</b> "));
            assertEquals(everyChatCheck("message=login ***"), uploaded(fixture, checks, "login hunter2 "));
            assertEquals(everyChatCheck("message= /login ***"), uploaded(fixture, checks, " /login  hunter2 "));
            assertEquals(everyChatCheck("message=password ***"), uploaded(fixture, checks, "password hunter2 "));
            for (boolean signed : new boolean[] {false, true}) {
                assertEquals(
                        everyChatCheck("command=/msg Steve typedtext "),
                        uploaded(fixture, checks, "msg Steve typedtext ", signed));
                assertEquals(
                        everyChatCheck("command=/  login ***"),
                        uploaded(fixture, checks, "  login   hunter2  hunter2 ", signed));
                assertEquals(
                        everyChatCheck("command=/plugin:register ***"),
                        uploaded(fixture, checks, "plugin:register hunter2 hunter2 ", signed));
                assertEquals(everyChatCheck("command=***"), uploaded(fixture, checks, "login:hunter2 ", signed));
            }

            player.isSprinting = false;
            player.openWindow.onClientOpenOrCloseWindow(false);
            player.checkManager.getCheck(ChatD.class).observe(new ClientInformation(
                    "en_us", 2, ChatVisibility.FULL, true, 0, MainHand.RIGHT, false, false, ParticleStatus.ALL));
            assertEquals(List.of(), uploaded(fixture, checks, "unflaggedtext"));
            assertEquals(List.of(), uploaded(fixture, checks, "msg Steve unflaggedtext", false));
            assertEquals(List.of(), uploaded(fixture, checks, "msg Steve unflaggedtext", true));
            byte[] typed = "msg Steve unflaggedtext".getBytes(StandardCharsets.UTF_8);
            byte[] packet = new byte[typed.length + 1];
            packet[0] = (byte) typed.length;
            System.arraycopy(typed, 0, packet, 1, typed.length);
            fixture.serverbound("chat_command", packet);
            fixture.tickEnd();
            for (IntakeMessage upload : fixture.uplinks.socket("a").sent) {
                String bytes = new String(upload.toByteArray(), StandardCharsets.ISO_8859_1);
                assertFalse(bytes.contains("hunter2"), () -> upload.getKindCase().toString());
                assertFalse(bytes.contains("unflaggedtext"), () -> upload.getKindCase().toString());
            }
        } finally {
            dataStore.set(CultAPI.INSTANCE, original);
        }
    }

    private static List<String> everyChatCheck(String verbose) {
        return List.of("ChatB " + verbose, "ChatC " + verbose, "ChatD " + verbose, "ChatE " + verbose);
    }

    /** The flags of the tick in which every one of {@code checks} gets the chat {@code text}. */
    private static List<String> uploaded(CaptureFixture fixture, List<Check> checks, String text) {
        var message = new ServerboundChat(text);
        var event = new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT, message);
        ((ChatB) checks.get(0)).onChatMessage(event, fixture.player, message);
        ((ChatC) checks.get(1)).onChatMessage(event, fixture.player, message);
        ((ChatD) checks.get(2)).onChatMessage(event, fixture.player, message);
        ((ChatE) checks.get(3)).onChat(event, fixture.player, message);
        return tickFlags(fixture);
    }

    private static List<String> uploaded(CaptureFixture fixture, List<Check> checks, String text, boolean signed) {
        ChatB b = (ChatB) checks.get(0);
        ChatC c = (ChatC) checks.get(1);
        ChatD d = (ChatD) checks.get(2);
        ChatE e = (ChatE) checks.get(3);
        CultPlayer player = fixture.player;
        if (signed) {
            var command = new ServerboundChatCommandSigned(text);
            var event = new PacketReceiveEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT_COMMAND_SIGNED, command);
            b.onChatCommand(event, player, command);
            c.onChatCommandUnsigned(event, player, command);
            d.onChatCommandUnsigned(event, player, command);
            e.onSignedCommand(event, player, command);
        } else {
            var command = new ServerboundChatCommand(text);
            var event = new PacketReceiveEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT_COMMAND, command);
            b.onChatCommandUnsigned(event, player, command);
            c.onChatCommand(event, player, command);
            d.onChatCommand(event, player, command);
            e.onCommand(event, player, command);
        }
        return tickFlags(fixture);
    }

    private static List<String> tickFlags(CaptureFixture fixture) {
        fixture.tickEnd();
        List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
        return verdicts.get(verdicts.size() - 1).getFlagsList().stream()
                .map(flag -> flag.getCheck() + " " + flag.getVerbose())
                .toList();
    }

    @Test
    void anUnstreamedPlayersVerboseIsNeverRead() {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            fixture.player.movementPlatform = MovementPlatform.BEDROCK;
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            assertFalse(fixture.capture.streaming());
            TimerCheck timer = fixture.player.checkManager.getCheck(TimerCheck.class);
            assertFalse(fixture.capture.recordsVerbose(timer));
            AtomicInteger reads = new AtomicInteger();
            fixture.capture.flagged(timer, 1, () -> "v" + reads.incrementAndGet());
            fixture.capture.setbackSent(SetbackReason.RESYNC, "places", null);
            assertEquals(0, reads.get());
        }
    }

    @Test
    void aVerboseThatThrowsLeavesItsFlagWithoutOne() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            TimerCheck timer = fixture.player.checkManager.getCheck(TimerCheck.class);
            fixture.capture.flagged(timer, 1, () -> {
                throw new IllegalStateException("render");
            });
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            List<Flag> flags = verdicts.get(verdicts.size() - 1).getFlagsList();
            assertEquals(1, flags.size());
            assertEquals("Timer", flags.get(0).getCheck());
            assertEquals("", flags.get(0).getVerbose());
        }
    }

    @Test
    void aTicksSetbacksGoOutInItsVerdictAndAFailingReportStaysInside() {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            OffsetHandler simulation = fixture.player.checkManager.getCheck(OffsetHandler.class);
            fixture.capture.setbackSent(SetbackReason.VIOLATION, null, simulation);
            fixture.capture.setbackSent(SetbackReason.RESYNC, "places", null);
            assertDoesNotThrow(() -> fixture.capture.setbackSent(null, "broken", null));
            fixture.tickEnd();
            List<Verdict> verdicts = verdicts(fixture.uplinks.socket("a"));
            assertEquals(
                    List.of(
                            Setback.newBuilder()
                                    .setKind(SetbackKind.SETBACK_KIND_VIOLATION)
                                    .setCheck("Simulation")
                                    .build(),
                            Setback.newBuilder()
                                    .setKind(SetbackKind.SETBACK_KIND_RESYNC)
                                    .setCause("places")
                                    .build()),
                    verdicts.get(verdicts.size() - 1).getSetbacksList());
        }
    }

    @Test
    void everySetbackReasonHasTheWireKindOfItsName() {
        for (SetbackReason reason : SetbackReason.values()) {
            assertEquals(
                    SetbackKind.valueOf("SETBACK_KIND_" + reason.name()).getNumber(),
                    CloudCapture.setbackKind(reason),
                    reason.name());
        }
    }

    @Test
    void aPredictionDuringTickEndIsSeededAtTheCutFramesSeq() throws Exception {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            SuperDebug debug = fixture.player.checkManager.getListener(SuperDebug.class);
            Mockito.when(fixture.player.platformPlayer.getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            fixture.tickEnd();
            fixture.tickEnd();
            Method frameSeq = CloudCapture.class.getDeclaredMethod("frameSeq");
            frameSeq.setAccessible(true);
            long open = (long) frameSeq.invoke(fixture.capture);
            fixture.player.x = 1;
            debug.onPredictionComplete(new PredictionComplete((PredictionResult) null));
            fixture.player.clientTickEnds.incrementAndGet();
            set(fixture.player.checkManager, "dispatchingTickEnd", true);
            try {
                fixture.player.x = 2;
                debug.onPredictionComplete(new PredictionComplete((PredictionResult) null));
                assertEquals(open, (long) frameSeq.invoke(fixture.capture));
            } finally {
                set(fixture.player.checkManager, "dispatchingTickEnd", false);
            }
            List<SuperDebug.HistoryTick> ticks = debug.historyTicks((long) frameSeq.invoke(fixture.capture));
            assertEquals(2, ticks.size());
            assertEquals(open, ticks.get(0).seq());
            assertTrue(ticks.get(0).trace().startsWith("pos 1.0 "), ticks.get(0).trace());
            assertEquals(open, ticks.get(1).seq(), "a prediction during a tick end is the cut frame's");
            assertTrue(ticks.get(1).trace().startsWith("pos 2.0 "), ticks.get(1).trace());
            assertTrue(debug.historyTicks(-1).isEmpty());
        }
    }

    @Test
    void aBedrockPlayersDiagnosticsCutIsAnsweredWithNoCoverage() throws Exception {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            fixture.player.movementPlatform = MovementPlatform.BEDROCK;
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            fixture.install();
            FakeUplink a = fixture.uplinks.socket("a");
            a.diagnostics.connected(1, Limits.of(true, 0, 0, 0, 0, 0, 0, 0, 0));
            byte[] bundle = new byte[16];
            a.reply(
                    fixture.player.getUniqueId(),
                    new IntakeWire.DiagCutReply(fixture.player.getUniqueId(), new Cut(bundle, 0, 1, 0, 1)));
            fixture.channel.runPendingTasks();
            byte[] record = a.upload.poll(1, System.nanoTime() + TimeUnit.HOURS.toNanos(1));
            assertNotNull(record, "the cut is answered");
            DiagPart part = part(record);
            assertEquals(DiagCoverage.DIAG_COVERAGE_NONE, part.getCoverage());
            assertEquals("bedrock", part.getReason());
            assertTrue(part.getLast());
        }
    }

    @Test
    void aCaptureWhileTheUploadIsOffHoldsNoStream() throws Exception {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            assertNull(get(fixture.capture, "stream"));
            fixture.uplinks.enabled = false;
            fixture.install();
            assertNull(get(fixture.capture, "stream"));
            assertNull(get(fixture.capture, "engine"));
            assertNull(fixture.channel.pipeline().get(CloudCapture.INBOUND));
            fixture.uplinks.enabled = true;
            fixture.install();
            assertNotNull(get(fixture.capture, "stream"));
            assertNotNull(get(fixture.capture, "engine"));
        }
    }

    /** {@code fixture}'s player, every check but PlayerReach disabled, attacks a player 3.8 blocks away. */
    private static PlayerReach attacked(CaptureFixture fixture) {
        CultPlayer player = fixture.player;
        PlatformWorld platformWorld = Mockito.mock(PlatformWorld.class);
        Mockito.when(platformWorld.getName()).thenReturn("world");
        Mockito.when(player.platformPlayer.getWorld()).thenReturn(platformWorld);
        player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
        PlayerReach reach = player.checkManager.getCheck(PlayerReach.class);
        reach.setEnabled(true);
        player.gamemode = GameMode.SURVIVAL;
        player.x = .5;
        player.y = 64;
        player.z = -1.5;
        player.registryState = new ClientComponentRegistries();
        SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
        var world = player.compensatedWorld;
        var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
        world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
        world.setDimension("minecraft:overworld", dimension);
        world.ensureValidationChunkLoaded(0, 0);
        world.ensureValidationChunkLoaded(0, -1);
        player.compensatedEntities.addEntity(100, EntityTypeIds.PLAYER, new Vec3(.5, 64, 2.3), 0, 0, 0);
        fixture.tickEnd();
        var attack = new ServerboundInteract(100, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, attack);
        player.checkManager.dispatchReceiveHandlers(event);
        fixture.capture.received(attack, event.isCancelled());
        return reach;
    }

    @CloudVerboseOnly
    static final class OnTrial extends Check {
        OnTrial(CultPlayer player) {
            super(
                    player,
                    CheckInfo.builder()
                            .name("OnTrialProbe")
                            .stableKey("cult.test.on_trial_probe")
                            .build());
        }
    }

    /** A check that declares no name. */
    static final class Nameless extends Check {
        Nameless(CultPlayer player) {
            super(player);
        }
    }

    private static List<Verdict> verdicts(FakeUplink socket) {
        List<Verdict> verdicts = new ArrayList<>();
        for (IntakeMessage message : socket.of(IntakeMessage.KindCase.FRAME)) {
            for (Record record : message.getFrame().getRecordsList()) {
                if (record.getBodyCase() == Record.BodyCase.VERDICT) verdicts.add(record.getVerdict());
            }
        }
        return verdicts;
    }

    private static DiagPart part(byte[] record) throws InvalidProtocolBufferException {
        return Intake.parseFrom(record).getMessages(0).getDiag();
    }

    @Test
    void everyReplyWaitingForABusyLoopIsBounded() throws Exception {
        try (CaptureFixture fixture = joined(Host.SERVER)) {
            FakeUplink a = fixture.uplinks.socket("a");
            UUID player = fixture.player.getUniqueId();
            DefaultEventLoop loop = new DefaultEventLoop();
            CountDownLatch busy = new CountDownLatch(1);
            CountDownLatch running = new CountDownLatch(1);
            Object tapped = get(fixture.capture, "channel");
            Channel held = Mockito.mock(Channel.class);
            Mockito.when(held.eventLoop()).thenReturn(loop);
            long dropped = CloudCapture.cutsDropped.get();
            try {
                loop.execute(() -> {
                    running.countDown();
                    try {
                        busy.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
                running.await();
                set(fixture.capture, "channel", held);
                int[] ids = new int[16];
                for (int message = 0; message < 200; message++) {
                    for (int i = 0; i < 20; i++) {
                        a.reply(player, new IntakeWire.DiagWatchReply(player, 1));
                        a.reply(player, new IntakeWire.DiagCutReply(player, new Cut(new byte[16], 0, 1, 0, 1)));
                        a.reply(player, new IntakeWire.Capture(player, ids, ids, ids));
                    }
                    assertEquals(1, loop.pendingTasks());
                }
                assertEquals(200 * 20 - CloudCapture.MAX_WAITING_CUTS, CloudCapture.cutsDropped.get() - dropped);
                loop.execute(() -> {});
                assertEquals(2, loop.pendingTasks());
            } finally {
                busy.countDown();
                loop.submit(() -> {}).sync();
                set(fixture.capture, "channel", tapped);
                loop.shutdownGracefully(0, 0, TimeUnit.SECONDS).sync();
            }
            assertEquals(0, loop.pendingTasks());
        }
    }

    @Test
    void waitingWatchesKeepTheirPlaceAroundCutsAndStops() {
        UUID player = UUID.randomUUID();
        IntakeWire.Reply watch = new IntakeWire.DiagWatchReply(player, 60);
        IntakeWire.Reply cut = new IntakeWire.DiagCutReply(player, new Cut(new byte[16], 100, 102, 100, 102));
        IntakeWire.Reply renewal = new IntakeWire.DiagWatchReply(player, 61);
        assertEquals(List.of(watch, cut, renewal), waited(watch, cut, renewal));

        IntakeWire.Reply stop = new IntakeWire.DiagWatchReply(player, 0);
        assertEquals(List.of(stop, watch, cut), waited(stop, watch, cut));
        assertEquals(List.of(stop, renewal), waited(watch, stop, watch, renewal));
        assertEquals(List.of(stop), waited(watch, stop, renewal, stop));

        IntakeWire.Reply[] flapping = new IntakeWire.Reply[1000];
        for (int i = 0; i < flapping.length; i++) flapping[i] = i % 2 == 0 ? watch : stop;
        assertEquals(List.of(stop), waited(flapping));
    }

    private static List<IntakeWire.Reply> waited(IntakeWire.Reply... replies) {
        ArrayDeque<CloudCapture.Waiting> waiting = new ArrayDeque<>();
        for (IntakeWire.Reply reply : replies) {
            if (reply instanceof IntakeWire.DiagWatchReply watch) CloudCapture.supersede(waiting, watch);
            waiting.addLast(new CloudCapture.Waiting(0, reply));
        }
        return waiting.stream().map(CloudCapture.Waiting::reply).toList();
    }

    private static Object get(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static void set(Object owner, String name, Object value) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }
}
