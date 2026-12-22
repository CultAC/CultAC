package ac.cult.cultac.manager;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.manager.config.EnglishDefaults;
import ac.cult.cultac.manager.init.ReloadableInitable;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.manager.init.stop.StoppableInitable;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.AlertDetails;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import ac.cult.cultac.utils.common.arguments.CommonCultArguments;
import ac.cult.cultac.utils.data.webhook.discord.CompiledDiscordTemplate;
import ac.cult.cultac.utils.data.webhook.discord.Embed;
import ac.cult.cultac.utils.data.webhook.discord.EmbedField;
import ac.cult.cultac.utils.data.webhook.discord.EmbedFooter;
import ac.cult.cultac.utils.data.webhook.discord.WebhookMessage;
import ac.grim.grimac.api.GrimUser;
import ac.grim.grimac.api.config.ConfigManager;
import com.google.gson.JsonParser;
import java.awt.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class DiscordManager implements StartableInitable, ReloadableInitable, StoppableInitable {
    private static final Predicate<String> WEBHOOK_REGEX = Pattern.compile(
                    "^https://(?:canary\\.)?discord\\.com/api(?:/v\\d+)?/webhooks/\\d+/[\\w-]+(\\?thread_id=\\d+)?$")
            .asMatchPredicate();
    private static final Predicate<String> HTTPS_URL_REGEX =
            Pattern.compile("^https://[^/\\s]+/\\S+$").asMatchPredicate();
    private static final Duration timeout = Duration.ofMillis(CommonCultArguments.URL_TIMEOUT);
    private static final HttpClient client = RuntimeEnvironment.http(timeout);
    private final WebhookDestinations webhooks = new WebhookDestinations(
            () -> new WebhookQueue(DiscordManager::post, System::currentTimeMillis, LogUtil::getLogger));
    private final AtomicBoolean taskStarted = new AtomicBoolean();
    static final String DEFAULT_TITLE = "%player% has been detected for %check% [%violations%]";
    static final String DEFAULT_FOOTER_TEXT = "v%cult_version%";
    static final String CLIENT_TYPE_LINE = "**Client Type**: `%client_classification%`";
    private volatile DiscordRoutes routes = new DiscordRoutes();
    private boolean started;
    private volatile URI url;
    private volatile URI urgentUrl;
    private int urgentColor;
    private CompiledDiscordTemplate urgentTitle;
    private CompiledDiscordTemplate normalText;
    private CompiledDiscordTemplate urgentText;
    private String urgentRole;
    private String username;
    private String avatar;
    private DiscordCooldown cooldown = new DiscordCooldown(0);

    static URI endpoint(String value, boolean strict) {
        if (value.isBlank()) return null;
        try {
            value = DiscordRoutes.secret(value);
        } catch (IllegalArgumentException missing) {
            LogUtil.warn("Missing webhook environment variable.");
            return null;
        }
        if ((strict ? WEBHOOK_REGEX : HTTPS_URL_REGEX).test(value)) {
            try {
                return HttpRequest.newBuilder(URI.create(value)).build().uri();
            } catch (IllegalArgumentException ignored) {
                // Never include the token in diagnostics.
            }
        }
        LogUtil.error("Invalid Discord webhook URL. Check discord.yml.");
        return null;
    }

    private record CustomField(String name, CompiledDiscordTemplate value, boolean inline) {}

    private List<CustomField> customFields = List.of();
    private int embedColor;
    private CompiledDiscordTemplate compiledContent;
    private char backtickReplacement = '\u02CB';
    private CompiledDiscordTemplate compiledTitle = CompiledDiscordTemplate.compile("");
    private boolean includeTimestamp;
    private boolean includeVerbose;
    private boolean includeState;
    private @Nullable String embedImageUrl;
    private @Nullable String embedThumbnailUrl;
    private @Nullable String embedFooterUrl;
    private String embedFooterText = "";

    private static final Pattern URL_PATTERN = Pattern.compile(
            "^https?://(?:www\\.)?[-a-z0-9@:%._+~#=]{1,256}\\.[a-z0-9()]{1,6}\\b[-a-z0-9()@:%_+.~#?&/=]*$",
            Pattern.CASE_INSENSITIVE);

    private static String validatedConfigURL(String configPath, String defaultURL) {
        String url = CultAPI.INSTANCE.getConfigManager().getConfig().getStringElse(configPath, defaultURL);
        if (url == null || url.isBlank()) return null;
        if (URL_PATTERN.matcher(url).matches()) {
            return url;
        } else {
            LogUtil.warn("Invalid embed url for config path " + configPath);
            return defaultURL;
        }
    }

    @Override
    public synchronized void start() {
        started = true;
        reload();
    }

    @Override
    public synchronized void reload() {
        routes.stop();
        routes = new DiscordRoutes();
        url = null;
        urgentUrl = null;
        try {
            ConfigManager config = CultAPI.INSTANCE.getConfigManager().getConfig();
            if (!config.getBooleanElse("enabled", false)) return;
            boolean strict = !config.getBooleanElse("disable-webhook-validation", false);
            URI normal = endpoint(config.getStringElse("webhook", ""), strict);
            String override = config.getStringElse("urgent-webhook", "");
            URI urgent = override.isBlank() ? normal : endpoint(override, strict);
            username = truncate(config.getStringElse("webhook-username", "").strip(), 80);
            avatar = validatedConfigURL("webhook-avatar-url", null);
            cooldown = new DiscordCooldown(config.getIntElse("webhook-cooldown-seconds", 0));
            normalText = CompiledDiscordTemplate.compile(config.getStringElse("webhook-content", ""));
            urgentText = CompiledDiscordTemplate.compile(config.getStringElse("urgent-content", ""));
            urgentTitle = CompiledDiscordTemplate.compile(
                    config.getStringElse("urgent-title", "⚠ %player% • %check% • VL %violations%"));
            urgentRole = config.getStringElse("urgent-role-id", "").strip();
            if (!urgentRole.isEmpty() && !urgentRole.matches("[0-9]{17,20}")) {
                LogUtil.warn("Invalid urgent-role-id. Role mentions disabled.");
                urgentRole = "";
            }
            urgentColor = 0xED4245;
            try {
                urgentColor = Color.decode(config.getStringElse("urgent-color", "#ED4245"))
                        .getRGB();
            } catch (NumberFormatException ignored) {
                LogUtil.warn("Invalid urgent-color. Using red.");
            }
            embedImageUrl = validatedConfigURL("embed-image-url", null);
            embedThumbnailUrl = validatedConfigURL("embed-thumbnail-url", "https://crafthead.net/helm/%uuid%");
            embedFooterUrl = validatedConfigURL("embed-footer-url", null);
            embedFooterText = config.getStringElse("embed-footer-text", DEFAULT_FOOTER_TEXT);
            compiledTitle = CompiledDiscordTemplate.compile(config.getStringElse("embed-title", DEFAULT_TITLE));

            try {
                embedColor = Color.decode(config.getStringElse("embed-color", "#00FFFF"))
                        .getRGB();
            } catch (NumberFormatException e) {
                LogUtil.warn("Discord embed color is invalid");
            }

            StringBuilder sb = new StringBuilder();
            List<String> content = config.getStringListElse(
                    "violation-content", EnglishDefaults.stringList("discord", "violation-content"));
            for (String line : withClientType(content)) {
                sb.append(line).append("\n");
            }
            includeTimestamp = config.getBooleanElse("include-timestamp", true);
            includeVerbose = config.getBooleanElse("include-verbose", true);
            includeState = config.getBooleanElse("include-state", true);
            String btReplace = config.getStringElse("backtick-replacement-char", "\u02CB");
            backtickReplacement = (btReplace.isEmpty()) ? '\u02CB' : btReplace.charAt(0);
            List<CustomField> fields = new ArrayList<>();
            for (String line : config.getStringListElse("embed-fields", List.of())) {
                String[] parts = line.split("[|]", 3);
                if (parts.length != 3
                        || parts[1].isBlank()
                        || parts[2].isBlank()
                        || !(parts[0].equals("inline") || parts[0].equals("block"))) {
                    LogUtil.warn("Expected inline|name|value or block|name|value in embed-fields");
                    continue;
                }
                fields.add(new CustomField(
                        truncate(parts[1].strip(), EmbedField.MAX_NAME_LENGTH),
                        CompiledDiscordTemplate.compile(parts[2]),
                        parts[0].equals("inline")));
                if (fields.size() == Embed.MAX_FIELDS) break;
            }
            customFields = List.copyOf(fields);
            compiledContent = CompiledDiscordTemplate.compile(sb.toString());
            routes = DiscordRoutes.load(config, normal, strict, client);
            if (started && !routes.names().isEmpty()) startTask();
            webhooks.configure(normal, urgent);
            urgentUrl = urgent;
            url = normal;
        } catch (Exception e) {
            LogUtil.error("Failed to load Discord webhook configuration. Check discord.yml.");
        } finally {
            if (url == null && urgentUrl == null) webhooks.configure(null, null);
        }
    }

    /**
     * {@code content} with {@link #CLIENT_TYPE_LINE} after its first {@code %brand%} line, unless a line already shows
     * the client type.
     */
    static List<String> withClientType(List<String> content) {
        for (String line : content) {
            if (line.contains("%client_classification%")
                    || line.contains("%brandtype%")
                    || line.contains("%channeltype%")
                    || line.contains("%modtype%")) return content;
        }
        List<String> lines = new ArrayList<>(content.size() + 1);
        boolean placed = false;
        for (String line : content) {
            lines.add(line);
            if (!placed && line.contains("%brand%")) {
                lines.add(CLIENT_TYPE_LINE);
                placed = true;
            }
        }
        return lines;
    }

    public Set<String> templates() {
        return routes.names();
    }

    public CompletableFuture<Boolean> sendTemplate(
            String name, CultPlayer player, String verbose, String checkName, int violations, boolean preview) {
        var subject = new DiscordButtons.Subject(
                player.getUniqueId(), player.getName(), checkName, violations, "", 0, verbose);
        return sendTemplate(name, player, subject, preview);
    }

    CompletableFuture<Boolean> sendTemplate(String name, CultPlayer player, String verbose, Check check, int vl) {
        return sendTemplate(name, player, DiscordButtons.Subject.flagged(player, check, vl, verbose), false);
    }

    private CompletableFuture<Boolean> sendTemplate(
            String name, CultPlayer player, DiscordButtons.Subject subject, boolean preview) {
        DiscordRoutes current = routes;
        if (!current.names().contains(name)) return CompletableFuture.completedFuture(false);
        var statics = overlay(player, subject.verbose(), subject.check(), subject.vl());
        var dynamics = CultAPI.INSTANCE.getExternalAPI().getVariableReplacements();
        return current.send(name, subject, t -> t.render(player, statics, dynamics, backtickReplacement), preview);
    }

    public void sendAlert(@NotNull CultPlayer player, String verbose, String checkName, int violations) {
        sendAlert(player, verbose, checkName, violations, false);
    }

    public void sendAlert(CultPlayer player, String verbose, String checkName, int violations, boolean urgent) {
        URI destination = urgent ? urgentUrl : url;
        if (destination == null
                || !cooldown.allow(player.getUniqueId(), checkName, urgent, System.nanoTime() / 1_000_000L)) return;
        enqueue(destination, alertMessage(player, verbose, checkName, violations, urgent));
    }

    public @NotNull Embed alertEmbed(@NotNull CultPlayer player, String verbose, String checkName, int violations) {
        return alertMessage(player, verbose, checkName, violations, false).embeds()[0];
    }

    public WebhookMessage alertMessage(
            CultPlayer player, String verbose, String checkName, int violations, boolean urgent) {
        Map<String, String> statics = overlay(player, verbose, checkName, violations);
        Map<String, Function<GrimUser, String>> dynamics =
                CultAPI.INSTANCE.getExternalAPI().getVariableReplacements();

        String content = compiledContent.render(player, statics, dynamics, backtickReplacement);
        String title = (urgent ? urgentTitle : compiledTitle).render(player, statics, dynamics, backtickReplacement);

        Embed embed = new Embed(truncate(content, Embed.MAX_DESCRIPTION_LENGTH))
                .color(urgent ? urgentColor : embedColor)
                .title(truncate(title, Embed.MAX_TITLE_LENGTH))
                .imageURL(MessageUtil.replacePlaceholders(player, embedImageUrl))
                .thumbnailURL(MessageUtil.replacePlaceholders(player, embedThumbnailUrl))
                .footer(new EmbedFooter(
                        truncate(MessageUtil.replacePlaceholders(player, embedFooterText), EmbedFooter.MAX_TEXT_LENGTH),
                        MessageUtil.replacePlaceholders(player, embedFooterUrl)));

        if (includeTimestamp) embed.timestamp(Instant.now());

        if (!verbose.isEmpty() && includeVerbose && !compiledContent.uses("%verbose%")) {
            embed.addFields(new EmbedField("Verbose", codeBlock(verbose)));
        }
        if (includeState && !compiledContent.uses("%state%")) {
            embed.addFields(new EmbedField("State", codeBlock(AlertDetails.state(player))));
        }
        int remaining = 6000 - embed.title().length();
        if (embed.footer() != null) remaining -= embed.footer().text().length();
        if (embed.fields() != null) {
            for (EmbedField field : embed.fields())
                remaining -= field.name().length() + field.value().length();
        }
        embed.description(truncate(embed.description(), remaining));
        remaining -= embed.description().length();
        for (CustomField field : customFields) {
            if (embed.fields() != null && embed.fields().length >= Embed.MAX_FIELDS) break;
            int room = Math.min(
                    EmbedField.MAX_VALUE_LENGTH, remaining - field.name().length());
            if (room <= 0) continue;
            String value = field.value().render(player, statics, dynamics, backtickReplacement);
            if (value.isBlank()) continue;
            String clipped = truncate(value, room);
            embed.addFields(new EmbedField(field.name(), clipped, field.inline()));
            remaining -= field.name().length() + clipped.length();
        }
        String text = (urgent ? urgentText : normalText).render(player, statics, dynamics, backtickReplacement);
        WebhookMessage message = new WebhookMessage().addEmbeds(embed);
        if (urgent && !urgentRole.isEmpty()) {
            message.allowedRole(urgentRole);
            text = "<@&" + urgentRole + "> " + text;
        }
        if (!text.isBlank()) message.content(truncate(text, WebhookMessage.MAX_CONTENT_LENGTH));
        return message;
    }

    /** A code block that fits a field value, cutting the value rather than the fence. */
    private static Map<String, String> overlay(CultPlayer player, String verbose, String checkName, int violations) {
        // Per-alert overlay — avoids polluting the global static map
        Map<String, String> statics =
                new HashMap<>(CultAPI.INSTANCE.getExternalAPI().getStaticReplacements());
        statics.put("%check%", checkName);
        statics.put("%violations%", Integer.toString(violations));
        statics.put("%verbose%", verbose);
        statics.put("%world%", AlertDetails.worldLocation(player));

        statics.put("%check_name%", checkName);
        statics.put("%vl%", Integer.toString(violations));
        return statics;
    }

    private String codeBlock(String value) {
        int room = EmbedField.MAX_VALUE_LENGTH
                - CompiledDiscordTemplate.codeBlock("", backtickReplacement).length();
        String block = CompiledDiscordTemplate.codeBlock(value, backtickReplacement);
        // Zero-width splits can grow the value; shrink until the whole block fits.
        while (block.length() > EmbedField.MAX_VALUE_LENGTH && room > 1) {
            room -= block.length() - EmbedField.MAX_VALUE_LENGTH;
            block = CompiledDiscordTemplate.codeBlock(truncate(value, room), backtickReplacement);
        }
        return block;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }

    public CompletableFuture<Boolean> sendWebhookMessage(WebhookMessage message) {
        return sendWebhookMessage(message, false);
    }

    public CompletableFuture<Boolean> sendWebhookMessage(WebhookMessage message, boolean urgent) {
        return enqueue(urgent ? urgentUrl : url, message);
    }

    private CompletableFuture<Boolean> enqueue(URI destination, WebhookMessage message) {
        if (destination == null) return CompletableFuture.completedFuture(false);
        if (!username.isBlank()) message.username(username);
        if (avatar != null) message.avatar(avatar);

        CompletableFuture<Boolean> future = webhooks.add(destination, message);

        startTask();
        return future;
    }

    private void startTask() {
        if (!taskStarted.getAndSet(true)) {
            CultAPI.INSTANCE
                    .getScheduler()
                    .getAsyncScheduler()
                    .runAtFixedRate(
                            CultAPI.INSTANCE.getGrimPlugin(),
                            () -> {
                                webhooks.tick();
                                routes.tick();
                            },
                            0,
                            1);
        }
    }

    private static CompletableFuture<HttpResponse<String>> post(URI uri, String body) {
        return post(client, uri, body);
    }

    static CompletableFuture<HttpResponse<String>> post(HttpClient http, URI uri, String body) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(uri)
                .header("User-Agent", DiscordButtons.USER_AGENT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(timeout)
                .build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    public boolean isDisabled() {
        return isDisabled(false);
    }

    public boolean isDisabled(boolean urgent) {
        return (urgent ? urgentUrl : url) == null;
    }

    @Override
    public synchronized void stop() {
        started = false;
        routes.stop();
        webhooks.configure(null, null);
    }

    /** Share ordering and rate limits only when both alert levels use the same destination. */
    static final class WebhookDestinations {
        private final Supplier<WebhookQueue> factory;
        private volatile Map<URI, WebhookQueue> queues = Map.of();

        WebhookDestinations(Supplier<WebhookQueue> factory) {
            this.factory = factory;
        }

        // Called under the manager's lifecycle lock. Keep pending deliveries on unchanged endpoints.
        void configure(URI normal, URI urgent) {
            var previous = queues;
            Map<URI, WebhookQueue> next = new HashMap<>();
            for (URI uri : new URI[] {normal, urgent}) {
                if (uri == null || next.containsKey(uri)) continue;
                WebhookQueue queue = previous.get(uri);
                if (queue == null) queue = factory.get();
                else queue.forgetRejections();
                next.put(uri, queue);
            }
            queues = Map.copyOf(next);
            previous.forEach((uri, queue) -> {
                if (!next.containsKey(uri)) queue.stop();
            });
        }

        CompletableFuture<Boolean> add(URI destination, WebhookMessage message) {
            WebhookQueue queue = queues.get(destination);
            return queue == null ? CompletableFuture.completedFuture(false) : queue.add(destination, message);
        }

        void tick() {
            queues.values().forEach(WebhookQueue::tick);
        }
    }

    static final class WebhookQueue {
        static final int MAX_QUEUED = 50_000;
        private static final int BACKLOG_WARNING = 1_000;
        private static final long MIN_BACKOFF_MS = 1_000;
        private static final long MAX_BACKOFF_MS = 60_000;

        interface Transport {
            CompletableFuture<HttpResponse<String>> post(URI uri, String body);
        }

        private record Alert(URI uri, WebhookMessage message, CompletableFuture<Boolean> future) {}

        private final Transport transport;
        private final LongSupplier clock;
        private final Supplier<Logger> logger;
        private final ConcurrentLinkedDeque<Alert> queue = new ConcurrentLinkedDeque<>();
        private final Set<URI> rejected = ConcurrentHashMap.newKeySet();
        private final AtomicInteger queued = new AtomicInteger();
        private final AtomicInteger backlogWarning = new AtomicInteger(BACKLOG_WARNING);
        private final AtomicInteger overflowed = new AtomicInteger();
        private final AtomicBoolean sending = new AtomicBoolean();
        private volatile @Nullable List<Alert> inFlight;
        private volatile long nextAttemptAt;
        private volatile int failures;
        private volatile boolean failing;
        private volatile boolean stopped;

        WebhookQueue(Transport transport, LongSupplier clock, Supplier<Logger> logger) {
            this.transport = transport;
            this.clock = clock;
            this.logger = logger;
        }

        synchronized CompletableFuture<Boolean> add(URI uri, WebhookMessage message) {
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            if (stopped || rejected.contains(uri)) {
                future.complete(false);
                return future;
            }
            int size = queued.incrementAndGet();
            if (size > MAX_QUEUED) {
                queued.decrementAndGet();
                if (overflowed.getAndIncrement() == 0) {
                    logger.get()
                            .warning("Discord alert backlog is full (" + MAX_QUEUED
                                    + "); excess alerts cannot be queued");
                }
                future.complete(false);
                return future;
            }
            queue.add(new Alert(uri, message, future));
            int threshold = backlogWarning.get();
            if (size > threshold && backlogWarning.compareAndSet(threshold, threshold * 10)) {
                logger.get()
                        .warning("Discord alert backlog passed " + threshold
                                + " alerts; they are kept and sent as fast as the webhook allows");
            }
            return future;
        }

        synchronized void tick() {
            if (stopped || clock.getAsLong() < nextAttemptAt || (inFlight == null && queue.isEmpty())) return;
            if (!sending.compareAndSet(false, true)) return;
            List<Alert> batch = inFlight;
            if (batch == null) {
                batch = takeBatch();
                if (batch.isEmpty()) {
                    sending.set(false);
                    return;
                }
                inFlight = batch;
            }
            List<Alert> request = batch;
            CompletableFuture<HttpResponse<String>> response;
            try {
                response = transport.post(request.get(0).uri(), body(request));
            } catch (RuntimeException e) {
                inFlight = null;
                try {
                    logger.get()
                            .log(
                                    Level.SEVERE,
                                    "Could not build a Discord request for " + request.size() + " alerts; alert text:\n"
                                            + describe(request),
                                    e);
                } finally {
                    for (Alert alert : request) alert.future().complete(false);
                    sending.set(false);
                }
                return;
            }
            // The runtime's tracked HTTP client is closed when the runtime stops, failing any pending request.
            response.whenComplete((result, throwable) -> {
                try {
                    // stop() already settled this batch; a late answer must not retry it.
                    if (!stopped) complete(request, result, throwable);
                } finally {
                    sending.set(false);
                }
            });
        }

        synchronized void stop() {
            stopped = true;
            List<Alert> unsent = new ArrayList<>();
            List<Alert> batch = inFlight;
            inFlight = null;
            if (batch != null) unsent.addAll(batch);
            for (Alert alert; (alert = poll()) != null; ) unsent.add(alert);
            if (unsent.isEmpty()) return;
            logger.get()
                    .warning("Discord webhook stopped with " + unsent.size() + " unsent alerts:\n" + describe(unsent));
            for (Alert alert : unsent) alert.future().complete(false);
        }

        private synchronized void complete(
                List<Alert> batch, @Nullable HttpResponse<String> response, @Nullable Throwable throwable) {
            if (stopped) return;
            long now = clock.getAsLong();
            if (throwable != null || response == null) {
                retry(now, "Could not send Discord alerts, retrying with backoff", throwable);
                return;
            }
            int status = response.statusCode();
            if (status == 429) {
                long wait = Math.max(rateLimitWait(response.headers(), now), retryAfterBody(response.body()));
                nextAttemptAt = delayed(now, wait > 0 ? wait : backoff());
                return;
            }
            if (status >= 500) {
                retry(
                        now,
                        "Discord returned status " + status + " with body " + response.body()
                                + ", retrying with backoff",
                        null);
                return;
            }
            if (response.headers()
                    .firstValue("X-RateLimit-Remaining")
                    .orElse("")
                    .equals("0")) {
                long wait = rateLimitWait(response.headers(), now);
                nextAttemptAt = delayed(now, wait > 0 ? wait : MIN_BACKOFF_MS);
            }
            inFlight = null;
            if (status >= 400) {
                logger.get()
                        .severe("Discord rejected " + batch.size() + " alerts with status " + status + " and body "
                                + response.body() + "; alert text:\n" + describe(batch));
                for (Alert alert : batch) alert.future().complete(false);
                if (status == 401 || status == 403 || status == 404)
                    reject(batch.get(0).uri(), status);
            } else {
                failures = 0;
                if (failing) {
                    failing = false;
                    logger.get()
                            .info("Discord alert delivery resumed; " + (queued.get() + batch.size())
                                    + " alerts were waiting");
                }
                for (Alert alert : batch) alert.future().complete(true);
            }
            if (queued.get() < BACKLOG_WARNING && backlogWarning.getAndSet(BACKLOG_WARNING) != BACKLOG_WARNING) {
                logger.get()
                        .info("Discord alert backlog is back under " + BACKLOG_WARNING + " alerts; "
                                + overflowed.getAndSet(0) + " alerts past the cap could not be queued");
            }
        }

        /** Discord asks clients to stop calling a webhook that answers 401, 403 or 404 until it is configured again. */
        private void reject(URI uri, int status) {
            if (!rejected.add(uri)) return;
            int dropped = 0;
            for (Iterator<Alert> it = queue.iterator(); it.hasNext(); ) {
                Alert alert = it.next();
                if (!alert.uri().equals(uri)) continue;
                it.remove();
                queued.decrementAndGet();
                alert.future().complete(false);
                dropped++;
            }
            logger.get()
                    .severe("Discord answered status " + status + " for the configured webhook; " + dropped
                            + " queued alerts were dropped and no more are sent to it until the Discord config is"
                            + " reloaded");
        }

        void forgetRejections() {
            rejected.clear();
        }

        private void retry(long now, String message, @Nullable Throwable throwable) {
            nextAttemptAt = now + backoff();
            if (failing) return;
            failing = true;
            logger.get().log(Level.SEVERE, message, throwable);
        }

        private long backoff() {
            int attempt = failures;
            failures = attempt + 1;
            return Math.min(MAX_BACKOFF_MS, MIN_BACKOFF_MS << Math.min(attempt, 6));
        }

        private static long delayed(long now, long wait) {
            return wait >= Long.MAX_VALUE - now ? Long.MAX_VALUE : now + wait;
        }

        private static long rateLimitWait(HttpHeaders headers, long now) {
            long wait = secondsHeader(headers, "Retry-After", 0);
            wait = Math.max(wait, secondsHeader(headers, "X-RateLimit-Reset-After", 0));
            if (wait < 0) wait = secondsHeader(headers, "X-RateLimit-Reset", now);
            return wait;
        }

        private static long secondsHeader(HttpHeaders headers, String name, long origin) {
            Optional<String> value = headers.firstValue(name);
            if (value.isEmpty()) return -1;
            try {
                double seconds = Double.parseDouble(value.get().trim());
                if (!Double.isFinite(seconds)) return -1;
                return Math.max(0, (long) Math.ceil(seconds * 1000) - origin);
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        private @Nullable Alert poll() {
            Alert alert = queue.poll();
            if (alert != null) queued.decrementAndGet();
            return alert;
        }

        private List<Alert> takeBatch() {
            Alert head = poll();
            return head == null ? List.of() : List.of(head);
        }

        private static String body(List<Alert> batch) {
            return batch.get(0).message().toJson().toString();
        }

        private static long retryAfterBody(String body) {
            try {
                double seconds = JsonParser.parseString(body)
                        .getAsJsonObject()
                        .get("retry_after")
                        .getAsDouble();
                if (!Double.isFinite(seconds) || seconds < 0) return -1;
                return (long) Math.ceil(seconds * 1000);
            } catch (RuntimeException e) {
                return -1;
            }
        }

        private static String describe(List<Alert> alerts) {
            StringBuilder text = new StringBuilder();
            for (Alert alert : alerts) {
                if (!text.isEmpty()) text.append('\n');
                text.append(describe(alert.message()));
            }
            return text.toString();
        }

        private static String describe(WebhookMessage message) {
            try {
                return message.toJson().toString();
            } catch (RuntimeException e) {
                return summary(message);
            }
        }

        private static String summary(WebhookMessage message) {
            List<String> parts = new ArrayList<>();
            if (message.content() != null) parts.add(message.content());
            if (message.embeds() != null) {
                for (Embed embed : message.embeds()) {
                    if (embed.timestamp() != null) parts.add(embed.timestamp().toString());
                    if (embed.author() != null) parts.add(embed.author().name());
                    if (embed.title() != null) parts.add(embed.title());
                    parts.add(embed.description());
                    if (embed.fields() != null) {
                        for (EmbedField field : embed.fields()) parts.add(field.name() + ": " + field.value());
                    }
                    if (embed.footer() != null) parts.add(embed.footer().text());
                }
            }
            return String.join("; ", parts).replace("\n", "; ");
        }
    }
}
