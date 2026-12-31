package ac.cult.cultac.command.commands;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.diag.CaptureClient;
import ac.cult.cultac.cloud.labels.LabelClient;
import ac.cult.cultac.command.BuildableCommand;
import ac.cult.cultac.command.NetworkPlayerArguments;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.incendo.cloud.Command;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.parser.standard.StringParser;
import org.jetbrains.annotations.Nullable;

/**
 * On-demand captures through the intake service, called with the server's key off the calling thread:
 * <ul>
 *   <li>{@code /cult capture <player> [duration] [reason…]}: captures the player for 1 to 60 minutes, 10 by default
 *   <li>{@code /cult capture list}: the organization's live requests
 *   <li>{@code /cult capture stop <player>}: ends the player's request
 * </ul>
 * Every invocation answers the sender, whatever fails.
 */
public class CultCapture implements BuildableCommand {
    private static final Pattern DURATION = Pattern.compile("(\\d{1,9})([mh]?)");
    /** The service's 409 error when its overall cap, not the organization's, is reached. */
    static final String GLOBAL_LIMIT = "global-limit";

    private static final Pattern EPOCH = Pattern.compile("\\d{1,15}");
    /** Epoch values from here on are millis; below it, seconds (until the year 5138). */
    private static final long EPOCH_MILLIS_FROM = 100_000_000_000L;

    /** The minutes and reason typed after the player; {@code minutes} is outside 1 to 60 when typed so or unreadable. */
    record Options(int minutes, @Nullable String reason) {
        boolean valid() {
            return minutes >= CaptureClient.MIN_MINUTES && minutes <= CaptureClient.MAX_MINUTES;
        }
    }

    @Override
    public void register(CommandManager<Sender> commandManager, CloudPlatformCommandArguments arguments) {
        commandManager.command(capture(commandManager).literal("list").handler(this::handleList));
        commandManager.command(capture(commandManager)
                .literal("stop")
                .required(
                        "player", NetworkPlayerArguments.shownAs(StringParser.stringParser()), CloudArguments.players())
                .handler(this::handleStop));
        commandManager.command(capture(commandManager)
                .required(
                        "player", NetworkPlayerArguments.shownAs(StringParser.stringParser()), CloudArguments.players())
                .optional("options", StringParser.greedyStringParser())
                .handler(this::handleStart));
    }

    private static Command.Builder<Sender> capture(CommandManager<Sender> commandManager) {
        return BuildableCommand.root(commandManager).literal("capture").permission(CloudArguments.CAPTURE);
    }

    /**
     * {@code [duration] [reason…]}: a leading {@code 30}, {@code 30m} or {@code 1h} is the duration, the rest the
     * reason; a leading word that starts with a digit but is no duration is refused as minutes outside 1 to 60.
     */
    static Options options(@Nullable String typed) {
        if (typed == null || typed.isBlank()) return new Options(CaptureClient.DEFAULT_MINUTES, null);
        String text = typed.strip();
        int space = text.indexOf(' ');
        String first = space < 0 ? text : text.substring(0, space);
        if (!Character.isDigit(first.charAt(0))) return new Options(CaptureClient.DEFAULT_MINUTES, text);
        String reason = space < 0 ? null : text.substring(space + 1).strip();
        if (reason != null && reason.isEmpty()) reason = null;
        Matcher duration = DURATION.matcher(first);
        if (!duration.matches()) return new Options(0, reason);
        long minutes = Long.parseLong(duration.group(1)) * (duration.group(2).equals("h") ? 60 : 1);
        return new Options((int) Math.min(minutes, Integer.MAX_VALUE), reason);
    }

    private void handleStart(CommandContext<Sender> context) {
        Sender sender = context.sender();
        answering(sender, () -> {
            Options options = options(context.<String>optional("options").orElse(null));
            if (!options.valid()) {
                tell(
                        sender,
                        "capture-minutes",
                        "%prefix% &cThe duration must be 1 to 60 minutes, such as 30, 30m or 1h.",
                        Map.of());
                return;
            }
            CaptureClient client = client(sender);
            if (client == null) return;
            CloudArguments.resolve(
                    sender,
                    context.get("player"),
                    target -> call(
                            sender,
                            client.start(target.id(), options.minutes(), options.reason(), sender.getName()),
                            reply -> started(sender, target.name(), options.minutes(), reply)));
        });
    }

    private static void started(Sender sender, String player, int minutes, CaptureClient.Reply reply) {
        CaptureClient.Started started = reply.started();
        Integer cut = started.cutSeconds();
        Map<String, String> values = Map.of(
                "player",
                player,
                "minutes",
                String.valueOf(minutes),
                "cut",
                cut == null ? "?" : String.valueOf(cut),
                "active",
                started.active() == null ? "?" : String.valueOf(started.active()));
        if (cut != null && cut == 0) {
            tell(
                    sender,
                    "capture-started-flags-only",
                    "%prefix% &aCapturing &f%player% &afor %minutes% min. &7Bundles on flags only; %active% live in"
                            + " this organization.",
                    values);
        } else {
            tell(
                    sender,
                    "capture-started",
                    "%prefix% &aCapturing &f%player% &afor %minutes% min. &7Bundles on flags and every %cut%s;"
                            + " %active% live in this organization.",
                    values);
        }
    }

    private void handleList(CommandContext<Sender> context) {
        Sender sender = context.sender();
        answering(sender, () -> {
            CaptureClient client = client(sender);
            if (client == null) return;
            call(sender, client.list(), reply -> {
                List<CaptureClient.Live> live = reply.live();
                if (live.isEmpty()) {
                    tell(sender, "capture-list-none", "%prefix% &7No live captures in this organization.", Map.of());
                    return;
                }
                tell(
                        sender,
                        "capture-list-header",
                        "%prefix% &bLive captures &8· &f%count%",
                        Map.of("count", String.valueOf(live.size())));
                long now = System.currentTimeMillis();
                for (CaptureClient.Live request : live) {
                    tell(
                            sender,
                            "capture-list-entry",
                            "&8» &f%player% &7%left% left &8· &7by %by% &8· &7%reason%",
                            Map.of(
                                    "player",
                                    playerName(request.player()),
                                    "left",
                                    left(request.until(), now),
                                    "by",
                                    request.by().isEmpty() ? "?" : request.by(),
                                    "reason",
                                    request.reason().isEmpty() ? "-" : request.reason()));
                }
            });
        });
    }

    private void handleStop(CommandContext<Sender> context) {
        Sender sender = context.sender();
        answering(sender, () -> {
            CaptureClient client = client(sender);
            if (client == null) return;
            CloudArguments.resolve(
                    sender,
                    context.get("player"),
                    target -> call(
                            sender,
                            client.stop(target.id()),
                            reply -> tell(
                                    sender,
                                    "capture-stopped",
                                    "%prefix% &7Stopped capturing &f%player%&7.",
                                    Map.of("player", target.name()))));
        });
    }

    private static @Nullable CaptureClient client(Sender sender) {
        CaptureClient client = CaptureClient.configured();
        if (client == null) {
            tell(sender, "capture-not-configured", "%prefix% &cCloud is not configured on this server.", Map.of());
        }
        return client;
    }

    private static void call(
            Sender sender, CompletableFuture<CaptureClient.Reply> call, Consumer<CaptureClient.Reply> success) {
        call.whenComplete((reply, error) -> answering(sender, () -> {
            if (error != null) {
                tell(
                        sender,
                        "capture-unanswered",
                        "%prefix% &cThe cloud did not answer: %reason%.",
                        Map.of("reason", LabelClient.unanswered(error)));
            } else if (reply.ok()) {
                success.accept(reply);
            } else {
                failed(sender, reply);
            }
        }));
    }

    /** A message at {@code key}, {@code fallback} when the messages file has none, with its placeholder values. */
    record Message(String key, String fallback, Map<String, String> values) {}

    private static void failed(Sender sender, CaptureClient.Reply reply) {
        Message message = failure(reply, CultCapture::playerName);
        tell(sender, message.key(), message.fallback(), message.values());
    }

    /** Why the service refused, by status and error, naming the live captures by {@code names}. */
    static Message failure(CaptureClient.Reply reply, UnaryOperator<String> names) {
        String said = reply.said();
        String reason = said.isEmpty() ? "no reason given" : said;
        return switch (reply.status()) {
            case 400 ->
                new Message(
                        "capture-invalid",
                        "%prefix% &cThe cloud refused the request as invalid: %reason%",
                        Map.of("reason", reason));
            case 401 ->
                new Message(
                        "capture-key-refused", "%prefix% &cThe cloud refused this server's key (HTTP 401).", Map.of());
            case 403 ->
                new Message(
                        "capture-forbidden",
                        "%prefix% &cThis server's cloud key may not request captures, or diagnostics are off for its"
                                + " organization.",
                        Map.of());
            case 409 -> {
                if (GLOBAL_LIMIT.equals(reply.error()))
                    yield new Message(
                            "capture-global-limit",
                            "%prefix% &cThe cloud has too many live captures right now. Try again later.",
                            Map.of());
                List<String> active = reply.activePlayers();
                yield new Message(
                        "capture-limit",
                        "%prefix% &cThis organization already has the most live captures (%players%). Stop one with"
                                + " &f/%command% capture stop <player>&c.",
                        Map.of(
                                "players",
                                active.isEmpty()
                                        ? "?"
                                        : String.join(
                                                ", ", active.stream().map(names).toList())));
            }
            default ->
                new Message(
                        "capture-failed",
                        "%prefix% &cCapture request failed (HTTP %status%): %reason%",
                        Map.of("status", String.valueOf(reply.status()), "reason", reason));
        };
    }

    /** The online player's name for a UUID the service gave, else the text as given. */
    static String playerName(String player) {
        UUID id;
        try {
            id = UUID.fromString(player);
        } catch (IllegalArgumentException notAnId) {
            return player.isEmpty() ? "?" : player;
        }
        CultPlayer online = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(id);
        return online != null && online.getName() != null ? online.getName() : player;
    }

    /**
     * The time left until {@code until}, an ISO instant or epoch seconds or millis, in whole minutes rounded up; else as
     * given.
     */
    static String left(String until, long now) {
        long end;
        try {
            if (EPOCH.matcher(until).matches()) {
                long epoch = Long.parseLong(until);
                end = epoch < EPOCH_MILLIS_FROM ? epoch * 1000 : epoch;
            } else {
                end = Instant.parse(until).toEpochMilli();
            }
        } catch (DateTimeException | NumberFormatException unreadable) {
            return until.isEmpty() ? "?" : until;
        }
        long millis = end - now;
        if (millis <= 0) return "0m";
        return ((millis + 59_999) / 60_000) + "m";
    }

    /** Runs {@code action}; when it throws, {@code sender} is told, so every invocation gets an answer. */
    private static void answering(Sender sender, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failed) {
            tell(
                    sender,
                    "capture-error",
                    "%prefix% &cThe capture command failed: %reason%.",
                    Map.of("reason", failed.getClass().getSimpleName()));
        }
    }

    /** Sends the message at {@code key} unless {@code sender} can no longer be told, such as a player who left. */
    private static void tell(Sender sender, String key, String fallback, Map<String, String> values) {
        try {
            sender.sendMessage(MessageUtil.getParsedComponent(sender, key, fallback, values));
        } catch (RuntimeException gone) {
            LogUtil.debug("Capture answer for " + sender.getName() + " dropped: "
                    + gone.getClass().getSimpleName());
        }
    }
}
