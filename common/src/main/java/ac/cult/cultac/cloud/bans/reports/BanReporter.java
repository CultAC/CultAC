package ac.cult.cultac.cloud.bans.reports;

import ac.cult.cultac.cloud.CloudHttp;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.cloud.Generation;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

/**
 * Reports the bans and unbans of the network's own ban plugin to the cloud service, once its console asks for them. A
 * report only informs the network's staff there: nothing here bans or unbans anyone. The key goes only into the
 * {@code Authorization} header.
 */
public final class BanReporter {
    /** The wait each reported row costs, so a long first report is spread out. */
    static final long ROW_MILLIS = 24;

    private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);
    private static final long LONGEST_WAIT = 10 * MINUTE;
    /** How long to leave a service alone that has no ban reports yet. */
    private static final long UNKNOWN_WAIT = 60 * MINUTE;
    /** Batches between two asks whether to go on. */
    private static final int BATCHES_A_ROUND = 5;

    private static final Generation GENERATION = new Generation();
    private static final LogThrottle LOG = new LogThrottle();

    private static volatile Supplier<@Nullable BanSource> plugins = () -> null;
    private static volatile String status = "";
    private static @Nullable Running running;
    private static boolean superseded;

    /** The reporter at work. A wait ends through {@code stopped}: an interrupt would close an H2 ban database it reads. */
    private record Running(CloudSettings settings, String server, CountDownLatch stopped) {}

    /** How long a wait takes: a test's clock. */
    interface Sleep {
        void millis(long millis) throws InterruptedException;
    }

    /** What the service said to an ask. */
    private record Asked(boolean on, boolean reads, long waitMillis) {}

    /** A reply's status, 0 for none, and how long it asks to be left alone. */
    private record Reply(int status, String body, long retryMillis) {
        boolean taken() {
            return status / 100 == 2;
        }
    }

    private final CloudSettings settings;
    private final String server;
    private final Supplier<@Nullable BanSource> source;
    private final LongSupplier clock;
    private final Sleep sleep;
    private final BooleanSupplier latest;
    private final Consumer<String> says;

    private @Nullable BanSource open;
    private @Nullable BanSource.Reader reader;
    private int failures;

    BanReporter(
            CloudSettings settings,
            String server,
            Supplier<@Nullable BanSource> source,
            LongSupplier clock,
            Sleep sleep,
            BooleanSupplier latest,
            Consumer<String> says) {
        this.settings = settings;
        this.server = server;
        this.source = source;
        this.clock = clock;
        this.sleep = sleep;
        this.latest = latest;
        this.says = says;
    }

    /**
     * The platform's look for a ban plugin: the same source while the same one runs, null for none. Called off the
     * server's threads.
     */
    public static void plugins(Supplier<@Nullable BanSource> look) {
        plugins = look;
    }

    /** Applies a configure: while the upload is on and this instance has a {@code serverId}, it asks and reports. */
    public static synchronized void configure(CloudSettings settings, @Nullable String serverId) {
        if (running != null && settings.equals(running.settings()) && running.server().equals(serverId)) return;
        stop();
        if (superseded || !settings.enabled() || serverId == null) return;
        long generation = GENERATION.current();
        CountDownLatch stopped = new CountDownLatch(1);
        BanReporter reporter = new BanReporter(
                settings,
                serverId,
                () -> plugins.get(),
                System::currentTimeMillis,
                millis -> stopped.await(millis, TimeUnit.MILLISECONDS),
                () -> GENERATION.latest(generation),
                BanReporter::show);
        running = new Running(settings, serverId, stopped);
        Thread.ofPlatform()
                .daemon()
                .name("cult-cloud-ban-reports")
                .start(() -> reporter.run(ThreadLocalRandom.current().nextLong(5_000, 45_000)));
    }

    /** Stops reporting; a request on its way still ends. Does not block. */
    public static synchronized void stop() {
        GENERATION.next();
        status = "";
        if (running != null) running.stopped().countDown();
        running = null;
    }

    /** A newer runtime took over and reports from here on. */
    public static synchronized void supersede() {
        superseded = true;
        stop();
    }

    /** One line for the upload's status; empty while there is nothing to say. */
    public static String status() {
        return status;
    }

    void run(long firstWait) {
        try {
            sleep.millis(firstWait);
            while (latest.getAsBoolean()) {
                long wait;
                try {
                    wait = round();
                } catch (InterruptedException stopped) {
                    throw stopped;
                } catch (Exception | LinkageError failure) {
                    if (!latest.getAsBoolean()) return;
                    LOG.warn("round", "Could not report bans to the cloud", failure);
                    wait = backoff();
                }
                sleep.millis(wait);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /** Asks whether to report and reports a round of changes; the wait until the next. */
    long round() throws Exception {
        BanSource plugin = source.get();
        if (plugin != open) {
            open = plugin;
            reader = null;
        }
        // Until the service wants the bans, their database is left alone.
        Reply reply = ask(plugin, reader == null ? null : plugin.store());
        if (!latest.getAsBoolean()) return 0;
        if (reply.status() == 404) {
            reader = null;
            say("");
            return UNKNOWN_WAIT;
        }
        if (!reply.taken()) return retry(reply);
        Asked asked = asked(reply.body());
        if (plugin == null || !asked.on()) {
            failures = 0;
            reader = null;
            say("");
            return plugin == null ? Math.max(asked.waitMillis(), 5 * MINUTE) : asked.waitMillis();
        }
        if (reader == null) {
            reader = plugin.open();
            // The next ask names the database, which another server may already read.
            return 0;
        }
        if (!asked.reads()) {
            say(plugin.plugin() + " bans are reported by another server");
            reader.follow(clock.getAsLong());
            failures = 0;
            return asked.waitMillis();
        }
        for (int batch = 0; batch < BATCHES_A_ROUND && latest.getAsBoolean(); batch++) {
            BanSource.Changes changes = reader.next(clock.getAsLong());
            if (changes.isEmpty()) {
                say(plugin.plugin() + " bans are reported");
                failures = 0;
                return asked.waitMillis();
            }
            Reply refused = post("bans", changes.bans().stream().map(ReportedBan::json).toList());
            if (refused == null) {
                refused = post("unbans", changes.unbans().stream().map(ReportedUnban::json).toList());
            }
            if (!latest.getAsBoolean()) return 0;
            if (refused != null) return retry(refused);
            reader.delivered();
            say(plugin.plugin() + " bans are reported");
            failures = 0;
            sleep.millis(changes.size() * ROW_MILLIS);
        }
        return 0;
    }

    private long retry(Reply reply) {
        say("Ban reports are waiting for the cloud ("
                + (reply.status() == 0 ? "no response" : "HTTP " + reply.status()) + ")");
        return Math.max(reply.retryMillis(), backoff());
    }

    private Reply ask(@Nullable BanSource plugin, @Nullable String store) throws InterruptedException {
        return send(
                "GET",
                "/api/v1/bans/reporting?server=" + url(server) + "&plugin="
                        + url(plugin == null ? "" : plugin.plugin()) + "&store=" + url(store),
                null);
    }

    /**
     * Posts {@code rows} to {@code /api/v1/<list>}; null once taken or stopped, else the refusal. A batch refused as
     * wrong goes again in halves, so one row it can't take costs that row alone.
     */
    private @Nullable Reply post(String list, List<JsonObject> rows) throws InterruptedException {
        if (rows.isEmpty() || !latest.getAsBoolean()) return null;
        JsonArray array = new JsonArray(rows.size());
        rows.forEach(array::add);
        JsonObject body = new JsonObject();
        body.add(list, array);
        Reply reply = send("POST", "/api/v1/" + list, body.toString());
        if (reply.taken() || !latest.getAsBoolean()) return null;
        if (reply.status() != 400 && reply.status() != 413) {
            LOG.warn("post", "The cloud did not take the " + list + " reported: " + reply.status(), null);
            return reply;
        }
        if (rows.size() == 1) {
            LOG.warn("row", "The cloud takes no such report, so it is left out: " + rows.getFirst().get("id"), null);
            return null;
        }
        int half = rows.size() / 2;
        Reply first = post(list, rows.subList(0, half));
        return first != null ? first : post(list, rows.subList(half, rows.size()));
    }

    private Reply send(String method, String path, @Nullable String body) throws InterruptedException {
        HttpRequest.Builder request = CloudHttp.request(settings.url(), path, settings.apiKey())
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response;
        try {
            response = CloudHttp.send(CloudHttp.HTTP, CloudHttp.CALLS, request, 4096).get();
        } catch (ExecutionException unreachable) {
            return new Reply(0, "", 0);
        }
        long retry = response.headers().firstValue("Retry-After").map(BanReporter::seconds).orElse(0L);
        return new Reply(response.statusCode(), response.body(), Math.min(LONGEST_WAIT, retry * 1000));
    }

    private static long seconds(String text) {
        try {
            return Math.max(0, Long.parseLong(text.strip()));
        } catch (NumberFormatException dated) {
            return 0;
        }
    }

    private static Asked asked(String body) {
        JsonObject answer = JsonParser.parseString(body).getAsJsonObject();
        long poll = answer.has("pollSeconds") ? answer.get("pollSeconds").getAsLong() * 1000 : MINUTE;
        return new Asked(
                answer.has("on") && answer.get("on").getAsBoolean(),
                !answer.has("reads") || answer.get("reads").getAsBoolean(),
                Math.clamp(poll, 10_000, LONGEST_WAIT));
    }

    private long backoff() {
        failures = Math.min(failures + 1, 8);
        return Math.min(LONGEST_WAIT, MINUTE << (failures - 1));
    }

    private void say(String line) {
        if (latest.getAsBoolean()) says.accept(line);
    }

    private static void show(String line) {
        if (!line.isEmpty() && !line.equals(status)) LogUtil.info("Cloud: " + line);
        status = line;
    }

    private static String url(@Nullable String value) {
        return value == null ? "" : URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
