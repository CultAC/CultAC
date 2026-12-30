package ac.cult.cultac.cloud;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.cloud.CaptureFixture.Host;
import ac.cult.cultac.cloud.transport.ConnectionFixture.Receiver;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** The upload's lifecycle as the service drives it: a service that turns it off takes every capture out. */
class CloudServiceLifecycleTest {
    @AfterEach
    void restore() {
        CloudService.configure(config(Map.of()), false);
        CloudCapture.uplinks(CloudCapture.Uplinks.NONE);
        CloudCapture.segmentBinder(SegmentBinder.NONE);
    }

    private static ConfigManager config(Map<String, String> strings) {
        ConfigManager config = Mockito.mock(ConfigManager.class);
        Mockito.when(config.getStringElse(Mockito.anyString(), Mockito.any()))
                .thenAnswer(invocation -> strings.getOrDefault(invocation.getArgument(0), invocation.getArgument(1)));
        Mockito.when(config.getBooleanElse(Mockito.eq("cloud.enabled"), Mockito.anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        return config;
    }

    @Test
    void aRefusedOfferTurnsTheUploadOff() throws Exception {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false);
                Receiver receiver = new Receiver()) {
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            CloudService.configure(
                    config(Map.of("cloud.url", receiver.url(), "cloud.api-key", "test-key", "cloud.proxy-id", "a")),
                    false);
            awaitOnLoop(fixture, () -> fixture.channel.pipeline().get(CloudCapture.INBOUND) != null);
            assertTrue(CloudService.status().get(0).startsWith("Cloud upload on"));
            assertTrue(CloudService.enabled());

            receiver.refuseConnect();
            awaitOnLoop(fixture, () -> fixture.channel.pipeline().get(CloudCapture.INBOUND) == null);
            assertEquals("Cloud upload off", CloudService.status().get(0));
            assertFalse(CloudService.enabled());
        }
    }

    @Test
    void aSupersededGenerationStreamsItsPlayersUnderDrainIdsUntilTheyMove() throws Exception {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false);
                Receiver receiver = new Receiver()) {
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            Map<String, String> on =
                    Map.of("cloud.url", receiver.url(), "cloud.api-key", "test-key", "cloud.proxy-id", "a");
            CloudService.configure(config(on), false);
            awaitOnLoop(
                    fixture,
                    () -> receiver.connectBodies.stream().anyMatch(body -> body.contains("\"serverId\":\"a\"")));

            CloudService.superseded("-drain-1a2b3c4d");
            awaitOnLoop(
                    fixture,
                    () -> receiver.connectBodies.stream()
                            .anyMatch(body -> body.contains("\"serverId\":\"a-drain-1a2b3c4d\"")));
            assertNotNull(fixture.channel.pipeline().get(CloudCapture.INBOUND), "the player still streams");
            assertTrue(CloudService.status()
                    .get(0)
                    .startsWith("Cloud upload on for draining players under server ids ending -drain-1a2b3c4d"));

            fixture.channel.eventLoop().execute(() -> CloudCapture.release(fixture.player));
            awaitOnLoop(fixture, () -> fixture.channel.pipeline().get(CloudCapture.INBOUND) == null);
            assertTrue(CloudService.enabled(), "a hand-off moves one player and leaves the upload on");

            CloudService.configure(config(Map.of()), false);
            assertEquals("Cloud upload off", CloudService.status().get(0), "a reload still turns it off");
        } finally {
            CloudService.superseded("");
        }
    }

    @Test
    void aReloadReachesADrainingGeneration() throws Exception {
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false);
                Receiver receiver = new Receiver()) {
            CloudCapture.segmentBinder((player, bind, playing) -> bind.accept("a"));
            Map<String, String> on =
                    Map.of("cloud.url", receiver.url(), "cloud.api-key", "test-key", "cloud.proxy-id", "a");
            CloudService.configure(config(on), false);
            awaitOnLoop(fixture, () -> fixture.channel.pipeline().get(CloudCapture.INBOUND) != null);
            CloudService.superseded("-drain-1a2b3c4d");
            CloudService.configure(config(Map.of()), false);
            awaitOnLoop(fixture, () -> fixture.channel.pipeline().get(CloudCapture.INBOUND) == null);
            assertFalse(CloudService.enabled());
        } finally {
            CloudService.superseded("");
        }
    }

    @Test
    void aTurnOffThatArrivesAfterAReloadTurnedItOffRunsNoSecondHook() throws Exception {
        int[] ons = {0};
        int[] offs = {0};
        CloudModule.platformHooks(() -> ons[0]++, () -> offs[0]++);
        try (CaptureFixture fixture = new CaptureFixture(Host.SERVER, false)) {
            CloudService.configure(
                    config(Map.of(
                            "cloud.url", "http://127.0.0.1:1", "cloud.api-key", "test-key", "cloud.proxy-id", "a")),
                    false);

            turnOffDuringConfigure(Map.of());

            assertFalse(CloudService.enabled());
            assertEquals(1, ons[0]);
            assertEquals(1, offs[0]);
        } finally {
            CloudModule.platformHooks(() -> {}, () -> {});
        }
    }

    /**
     * Holds a configure to {@code strings} inside the service's configure lock while a turn-off notice from the
     * connections arrives on another thread, then lets the configure finish and waits for both.
     */
    private static void turnOffDuringConfigure(Map<String, String> strings) throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ConfigManager held = Mockito.mock(ConfigManager.class);
        Mockito.when(held.getStringElse(Mockito.anyString(), Mockito.any())).thenAnswer(invocation -> {
            if (invocation.getArgument(0).equals("cloud.server-id")) {
                reading.countDown();
                release.await();
            }
            return strings.getOrDefault(invocation.getArgument(0), invocation.getArgument(1));
        });
        Mockito.when(held.getBooleanElse(Mockito.eq("cloud.enabled"), Mockito.anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        Thread configuring = new Thread(() -> CloudService.configure(held, false), "configure-held");
        Thread notice = new Thread(CloudService::turnedOff, "turned-off");
        for (Thread thread : List.of(configuring, notice)) {
            thread.setUncaughtExceptionHandler((failed, error) -> failures.add(error));
        }
        configuring.start();
        assertTrue(reading.await(10, TimeUnit.SECONDS));
        notice.start();
        while (notice.getState() != Thread.State.TERMINATED && notice.getState() != Thread.State.BLOCKED) {
            Thread.onSpinWait();
        }
        release.countDown();
        configuring.join();
        notice.join();
        assertEquals(List.of(), failures);
    }

    /** Runs the channel's queued tasks until {@code condition} holds. */
    private static void awaitOnLoop(CaptureFixture fixture, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            fixture.channel.runPendingTasks();
            if (condition.getAsBoolean()) return;
            assertTrue(System.nanoTime() < deadline, "timed out");
            Thread.sleep(10);
        }
    }
}
