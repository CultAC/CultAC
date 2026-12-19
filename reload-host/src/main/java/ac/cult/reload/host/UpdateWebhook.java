package ac.cult.reload.host;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Posts each update's result line as one Discord-style webhook message ({@code content}, no mentions). A post that gets
 * no answer, or HTTP 429 or 5xx, is made again, {@value #ATTEMPTS} times in all, after {@link #RETRY_BACKOFF} and then
 * three times that, or after a shorter {@code Retry-After}; only its last failure is reported. A post whose answer was
 * lost may so show twice.
 */
public final class UpdateWebhook {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    static final int ATTEMPTS = 3;
    static final Duration RETRY_BACKOFF = Duration.ofSeconds(1);
    static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(30);

    private final HttpClient http = HttpClients.create(Duration.ofSeconds(5));
    private final Duration timeout, backoff;

    public UpdateWebhook() {
        this(TIMEOUT, RETRY_BACKOFF);
    }

    UpdateWebhook(Duration timeout) {
        this(timeout, RETRY_BACKOFF);
    }

    UpdateWebhook(Duration timeout, Duration backoff) {
        this.timeout = timeout;
        this.backoff = backoff;
    }

    /** Posts {@code line} to {@code url}, completing once it was answered; does nothing when {@code url} is empty. */
    public CompletionStage<Void> post(String url, String line, Consumer<String> report) {
        if (url.isEmpty()) return CompletableFuture.completedFuture(null);
        HttpRequest request;
        try {
            var message = new JsonObject();
            message.addProperty("content", line);
            var mentions = new JsonObject();
            mentions.add("parse", new JsonArray());
            message.add("allowed_mentions", mentions);
            request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(message.toString()))
                    .build();
        } catch (IllegalArgumentException invalid) {
            report.accept("Update webhook URL is invalid");
            return CompletableFuture.completedFuture(null);
        }
        return attempt(request, 1, report);
    }

    private CompletionStage<Void> attempt(HttpRequest request, int tried, Consumer<String> report) {
        return http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                .<Long>handle((response, failure) -> {
                    int status = failure == null ? response.statusCode() : 0;
                    if (failure == null && status / 100 == 2) return null;
                    String problem = failure != null
                            ? "Update webhook post failed: " + failure
                            : "Update webhook answered HTTP " + status;
                    long retryAfter = failure == null
                            ? retryAfter(
                                    response.headers().firstValue("retry-after").orElse(""))
                            : 0;
                    boolean retryable = failure != null || status == 429 || status / 100 == 5;
                    if (!retryable || tried >= ATTEMPTS || retryAfter > MAX_RETRY_AFTER.toMillis()) {
                        report.accept(problem + (tried > 1 ? " (" + tried + " attempts)" : ""));
                        return null;
                    }
                    return Math.max(backoff.toMillis() * (long) Math.pow(3, tried - 1), retryAfter);
                })
                .thenCompose(wait -> wait == null
                        ? CompletableFuture.completedFuture(null)
                        : CompletableFuture.supplyAsync(
                                        () -> null, CompletableFuture.delayedExecutor(wait, TimeUnit.MILLISECONDS))
                                .thenCompose(ignored -> attempt(request, tried + 1, report)));
    }

    /** A {@code Retry-After} of delta seconds, which Discord may give with a fraction, in milliseconds; 0 for none. */
    static long retryAfter(String header) {
        try {
            double seconds = Double.parseDouble(header.strip());
            return seconds > 0 && Double.isFinite(seconds) ? (long) Math.ceil(seconds * 1000) : 0;
        } catch (NumberFormatException unparsed) {
            return 0;
        }
    }
}
