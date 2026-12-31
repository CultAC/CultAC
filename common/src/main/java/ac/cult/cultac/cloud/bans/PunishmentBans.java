package ac.cult.cultac.cloud.bans;

import ac.cult.cultac.cloud.CloudHttp;
import ac.cult.cultac.cloud.CloudServerIds;
import ac.cult.cultac.cloud.CloudService;
import ac.cult.cultac.cloud.CloudSettings;
import ac.cult.cultac.manager.BanCause;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * Reports each ban command a punishment group ran to the cloud service ({@code POST /api/v1/actions}) for its ban
 * metrics. Whether the ban took hold is not checked: a ban command that ran counts as a ban.
 */
public final class PunishmentBans {
    private static final LogThrottle LOG = new LogThrottle();
    private static final Semaphore POSTS = new Semaphore(64);
    /** The most checks a report names; the service takes no more. */
    static final int MAX_CAUSES = 32;
    /** What {@link #post} completes with when the upload was turned off or reconfigured before the report went out. */
    static final int NOT_SENT = -1;

    private static final Pattern CHECK = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern CHECK_KEY = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    /** What the stable keys of the checks cloud flags raise start with. */
    private static final String CLOUD_KEY = "cult.cloud.";
    /** The name the service itself shows a cloud check by, such as {@code AimAssist 1}. */
    private static final Pattern CLOUD_CHECK = Pattern.compile("[^\\p{C}\\p{Zl}\\p{Zp}]{1,64}");

    private PunishmentBans() {}

    /**
     * Reports that {@code group} ran a ban command on {@code player} for a flag of {@code check}, a cloud flag's
     * category; {@code causes} are the group's flags by check when it ran, which the service splits the ban across, and
     * they alone name an exact cloud check: a service refuses the whole report for a {@code check} with a space in it.
     */
    public static void report(
            CloudSettings settings,
            CultPlayer player,
            @Nullable String check,
            String key,
            String group,
            List<BanCause> causes) {
        UUID id = player.getUniqueId();
        if (id == null || !settings.enabled()) return;
        PlatformPlayer subject = player.platformPlayer;
        String backend = subject == null ? null : subject.serverName();
        String server = CloudServerIds.resolve(
                settings.serverIdTemplate(), settings.proxyId(), backend == null ? settings.proxyId() : backend);
        JsonObject body = body(id, server, check, key, group, System.currentTimeMillis(), causes);
        if (!POSTS.tryAcquire()) {
            LOG.warn("busy", "Too many pending ban reports", null);
            return;
        }
        post(settings, body.toString(), () -> current(settings), true).whenComplete((status, failure) -> {
            POSTS.release();
            if (failure != null || (status != NOT_SENT && status / 100 != 2)) {
                LOG.warn("send", "Could not report a ban", null);
            }
        });
    }

    static JsonObject body(
            UUID id,
            @Nullable String server,
            @Nullable String check,
            String key,
            String group,
            long at,
            List<BanCause> causes) {
        JsonObject row = new JsonObject();
        row.addProperty("ref", "cultac:" + UUID.randomUUID());
        row.addProperty("player", id.toString());
        row.addProperty("at", at);
        row.addProperty("by", "auto");
        row.addProperty("type", "ban");
        row.addProperty("check", check != null && CHECK.matcher(check).matches() ? check : "");
        row.addProperty("checkKey", CHECK_KEY.matcher(key).matches() ? key : "");
        String name = group.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", " ").strip();
        int end = Math.min(64, name.length());
        if (end > 0 && Character.isHighSurrogate(name.charAt(end - 1))) end--;
        row.addProperty("group", name.substring(0, end));
        if (server != null) row.addProperty("server", server);
        JsonArray checks = checks(causes);
        if (!checks.isEmpty()) row.add("checks", checks);
        return row;
    }

    /**
     * {@code causes} as the report's {@code checks}: one entry per check name the service takes, flags summed, most
     * flags first, at most {@link #MAX_CAUSES}. A name it would refuse is left out, so it never costs the report.
     */
    static JsonArray checks(List<BanCause> causes) {
        Map<String, BanCause> merged = new LinkedHashMap<>();
        for (BanCause cause : causes) {
            if (cause.flags() <= 0 || !names(cause.check(), cause.checkKey())) continue;
            merged.merge(
                    cause.check(),
                    cause,
                    (kept, more) -> new BanCause(kept.check(), kept.checkKey(), (int)
                            Math.min(Integer.MAX_VALUE, (long) kept.flags() + more.flags())));
        }
        List<BanCause> sorted = new ArrayList<>(merged.values());
        sorted.sort(Comparator.comparingInt(BanCause::flags).reversed().thenComparing(BanCause::check));
        JsonArray checks = new JsonArray();
        for (BanCause cause : sorted.subList(0, Math.min(MAX_CAUSES, sorted.size()))) {
            JsonObject entry = new JsonObject();
            entry.addProperty("check", cause.check());
            if (cause.checkKey() != null && CHECK_KEY.matcher(cause.checkKey()).matches()) {
                entry.addProperty("checkKey", cause.checkKey());
            }
            entry.addProperty("flags", cause.flags());
            checks.add(entry);
        }
        return checks;
    }

    /** Whether {@code check} names the check with the stable key {@code key} in the report's {@code checks}. */
    private static boolean names(@Nullable String check, @Nullable String key) {
        if (check == null) return false;
        return CHECK.matcher(check).matches()
                || key != null
                        && key.startsWith(CLOUD_KEY)
                        && CLOUD_CHECK.matcher(check).matches();
    }

    private static boolean current(CloudSettings settings) {
        return CloudService.enabled() && settings == CloudService.settings();
    }

    static CompletableFuture<Integer> post(CloudSettings settings, String body, BooleanSupplier active, boolean retry) {
        try {
            if (!active.getAsBoolean()) return CompletableFuture.completedFuture(NOT_SENT);
            var request = CloudHttp.request(settings.url(), "/api/v1/actions", settings.apiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            return CloudHttp.send(CloudHttp.HTTP, CloudHttp.CALLS, request, 4096)
                    .handle((response, failure) -> failure == null ? response.statusCode() : 0)
                    .thenCompose(status -> {
                        if (!retry || (status != 0 && status < 500)) return CompletableFuture.completedFuture(status);
                        return CompletableFuture.completedFuture(body)
                                .thenComposeAsync(
                                        sameBody -> post(settings, sameBody, active, false),
                                        CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS));
                    });
        } catch (RuntimeException | LinkageError failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }
}
