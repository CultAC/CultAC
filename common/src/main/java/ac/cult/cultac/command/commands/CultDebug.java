package ac.cult.cultac.command.commands;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ClientMod;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ClientMods;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.command.BuildableCommand;
import ac.cult.cultac.command.CloudCommandService;
import ac.cult.cultac.command.NetworkPlayerArguments;
import ac.cult.cultac.manager.player.SmoketestControlBridge;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.command.PlayerSelector;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.modprobe.ModProbeResult;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.incendo.cloud.Command;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.description.Description;
import org.incendo.cloud.parser.standard.DoubleParser;
import org.incendo.cloud.parser.standard.StringParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class CultDebug implements BuildableCommand {

    public void register(CommandManager<Sender> commandManager, CloudPlatformCommandArguments arguments) {
        Command.Builder<Sender> cultCommand = BuildableCommand.root(commandManager);

        Command.Builder<Sender> debugCommand = cultCommand
                .literal("debug", Description.of("Toggle debug output for a player"))
                .permission("cult.debug")
                .optional("target", arguments.singlePlayerSelectorParser())
                .meta(NetworkPlayerArguments.LOCAL, true)
                .flag(commandManager
                        .flagBuilder("verbose")
                        .withAliases("v")
                        .withDescription(Description.of("Also show the start (S) and end (E) of tick velocities")))
                .handler(context -> handleDebug(context, context.flags().hasFlag("verbose")));

        // Cloud parses flags after positional arguments. This literal also allows -v before or
        // without the player.
        commandManager.command(cultCommand
                .literal("debug")
                .literal("-v", Description.of("Toggle debug output with start and end of tick velocities"), "--verbose")
                .permission("cult.debug")
                .optional("target", arguments.singlePlayerSelectorParser())
                .meta(NetworkPlayerArguments.LOCAL, true)
                .handler(context -> handleDebug(context, true)));

        commandManager.command(cultCommand
                .literal("debug")
                .literal("rewind", Description.of("Toggle Bedrock rewind positions and offsets"))
                .permission("cult.debug")
                .optional("target", arguments.singlePlayerSelectorParser())
                .meta(NetworkPlayerArguments.LOCAL, true)
                .handler(this::handleDebugRewind));

        commandManager.command(cultCommand
                .literal("debug")
                .literal("reach", Description.of("Toggle Bedrock attack reach: Cult's against the client's claimed"))
                .permission("cult.debug")
                .optional("target", arguments.singlePlayerSelectorParser())
                .meta(NetworkPlayerArguments.LOCAL, true)
                .handler(this::handleDebugReach));

        commandManager.command(cultCommand
                .literal("debug")
                .literal("places", Description.of("Toggle processed block-state changes for you or a player"))
                .permission("cult.debug")
                .optional("target", arguments.singlePlayerSelectorParser())
                .meta(NetworkPlayerArguments.LOCAL, true)
                .handler(this::handleDebugPlaces));

        commandManager.command(cultCommand
                .literal("debug")
                .literal("channels", Description.of("List the plugin channels a player's client opened"))
                .permission("cult.debug")
                .required("target", arguments.singlePlayerSelectorParser())
                .futureHandler(this::handleDebugChannels));

        commandManager.command(cultCommand
                .literal("debug")
                .literal("mods", Description.of("List a player's Lunar Client mods reported through Apollo"))
                .permission("cult.debug")
                .required("target", arguments.singlePlayerSelectorParser())
                .flag(commandManager.flagBuilder("internal"))
                .futureHandler(this::handleDebugMods));

        commandManager.command(cultCommand
                .literal("debug")
                .literal("visibility", Description.of("Watch visibility changes of your next placed block"))
                .permission("cult.debug")
                .handler(this::handleDebugVisibility));

        commandManager.command(cultCommand
                .literal("debug")
                .literal("itemslow", Description.of("Toggle item-use balance and server-view use tracking"))
                .permission("cult.debug")
                .optional("target", arguments.singlePlayerSelectorParser())
                .meta(NetworkPlayerArguments.LOCAL, true)
                .handler(this::handleDebugItemSlow));

        Command.Builder<Sender> proxyTicksCommand = cultCommand
                .literal("debug")
                .literal("proxyticks", Description.of("Show observed proxy tick-end hits and misses"))
                .permission("cult.debug")
                .meta(NetworkPlayerArguments.LOCAL, true);
        commandManager.command(proxyTicksCommand
                .optional("target", arguments.singlePlayerSelectorParser())
                .flag(commandManager.flagBuilder("reset"))
                .handler(context ->
                        handleDebugProxyTicks(context, context.flags().hasFlag("reset"))));
        // Cloud normally parses flags after positional arguments. This literal also allows
        // omitting the player, without changing flag placement for unrelated command trees.
        commandManager.command(proxyTicksCommand
                .literal("--reset")
                .optional("target", arguments.singlePlayerSelectorParser())
                .handler(context -> handleDebugProxyTicks(context, true)));

        Command.Builder<Sender> consoleDebugCommand = cultCommand
                .literal("consoledebug", Description.of("Toggle console debug output for a player"))
                .permission("cult.consoledebug")
                .required("target", arguments.singlePlayerSelectorParser())
                .optional("state", StringParser.stringParser())
                .handler(this::handleConsoleDebug);

        // Register "debug poolstats <label>" — SectionPool dedup statistics dump on the
        // console control channel the smoketest harness drives (label is echoed back in
        // the log line so the harness can match request to stats). Built as a separate
        // chain from the cult root: cloud forbids placing a literal after the optional
        // target argument on the base debug command within one chain.
        commandManager.command(cultCommand
                .literal("debug")
                .literal("poolstats", Description.of("Log SectionPool deduplication statistics"))
                .permission("cult.debug")
                .required("label", StringParser.stringParser())
                .handler(this::handlePoolstats));

        // Register "debug validationblock [player] <x> <y> <z> <block|*>" — server-world
        // block mutation used as a controlled stimulus by the smoketest harness ('*'
        // maps to air). The "Cult validation block" log line is the harness's marker.
        // Arguments ride one greedy string (same shape as poolstats, which the harness
        // console channel drives reliably) and are split manually.
        commandManager.command(cultCommand
                .literal("debug")
                .literal("validationblock", Description.of("Set a world block for smoketest validation"))
                .permission("cult.debug")
                .required("args", StringParser.greedyStringParser())
                .handler(this::handleValidationBlock));

        // Register "debug validationpacketblock [player] <x> <y> <z> <block> [silent]" — ghost
        // block update sent only to the target client (no world mutation). The player defaults to
        // the sender; coordinates accept ~ relatives to the target; "silent" also hides the
        // update from Cult's own model.
        commandManager.command(cultCommand
                .literal("debug")
                .literal("validationpacketblock", Description.of("Send a ghost block update for smoketest validation"))
                .permission("cult.debug")
                .required("args", StringParser.greedyStringParser())
                .handler(this::handleValidationPacketBlock));

        // Register "debug ignoreinteract <seconds>" — drops your block, item, entity and inventory
        // interactions so your local predictions desync, then resyncs blocks and inventory from the
        // server views when the time ends (0 ends an active pause now).
        commandManager.command(cultCommand
                .literal("debug")
                .literal("ignoreinteract", Description.of("Ignore your interactions, then resync"))
                .permission("cult.debug")
                .required("seconds", DoubleParser.doubleParser(0, 300))
                .handler(this::handleIgnoreInteract));

        commandManager.command(debugCommand);
        commandManager.command(consoleDebugCommand);
    }

    private void handleDebugRewind(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        PlayerSelector selector = context.getOrDefault("target", null);
        CultPlayer target = parseTarget(sender, selector == null ? null : selector.getSinglePlayer());
        if (target == null) return;
        if (!target.isBedrockMovement()) {
            sender.sendMessage(Component.text("Rewind debugging requires a Bedrock player.", NamedTextColor.RED));
            return;
        }
        boolean enabled = target.checkManager.getDebugHandler().toggleRewindListener(sender);
        sender.sendMessage(Component.text(
                (enabled ? "Enabled" : "Disabled") + " rewind debugging for " + target.getName()
                        + (enabled ? ": c=client, s=server, o=c-s" : ""),
                NamedTextColor.GRAY));
    }

    private void handleDebugReach(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        PlayerSelector selector = context.getOrDefault("target", null);
        CultPlayer target = parseTarget(sender, selector == null ? null : selector.getSinglePlayer());
        if (target == null) return;
        if (!target.isBedrockMovement()) {
            sender.sendMessage(Component.text("Reach debugging requires a Bedrock player.", NamedTextColor.RED));
            return;
        }
        boolean enabled = target.checkManager.getDebugHandler().toggleReachListener(sender);
        sender.sendMessage(Component.text(
                (enabled ? "Enabled" : "Disabled") + " reach debugging for " + target.getName()
                        + (enabled
                                ? ": calc=Cult's reach from the eye path, claimed=client's eye to its hit;"
                                        + " hover a line for the points"
                                : ""),
                NamedTextColor.GRAY));
    }

    private void handleDebugItemSlow(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        PlayerSelector selector = context.getOrDefault("target", null);
        CultPlayer target = parseTarget(sender, selector == null ? null : selector.getSinglePlayer());
        if (target == null) return;
        if (!target.usesModernJavaItemUse()) {
            sender.sendMessage(
                    Component.text("Item slowdown debugging requires a Java 1.21.2+ player.", NamedTextColor.RED));
            return;
        }
        String stopCommand =
                CloudCommandService.command("debug itemslow") + (selector == null ? "" : " " + target.getName());
        target.runSafely(() -> {
            boolean enabled = target.checkManager.getDebugHandler().toggleItemSlowListener(sender);
            sender.sendMessage(Component.text(
                    (enabled ? "Enabled" : "Disabled") + " item slowdown debugging for " + target.getName()
                            + (enabled
                                    ? ": " + target.itemUseBurst.describe()
                                            + ". Positive balance is unpaid use ticks; VIEW lines trace the"
                                            + " server-view use; run " + stopCommand + " again to stop."
                                    : "."),
                    NamedTextColor.GRAY));
        });
    }

    private void handleDebugProxyTicks(@NotNull CommandContext<Sender> context, boolean reset) {
        Sender sender = context.sender();
        PlayerSelector selector = context.getOrDefault("target", null);
        CultPlayer target = parseTarget(sender, selector == null ? null : selector.getSinglePlayer());
        if (target == null) return;
        target.runSafely(() -> {
            var ticks = target.backendTicks();
            if (ticks == null) {
                sender.sendMessage(
                        Component.text("Proxy tick diagnostics are only available on Velocity.", NamedTextColor.RED));
                return;
            }
            if (reset) {
                ticks.resetTickEndStats();
                target.resetCompressedForwardStats();
                sender.sendMessage(Component.text(
                        "Reset proxy tick diagnostics for " + target.getName() + ".", NamedTextColor.GRAY));
                return;
            }
            var stats = ticks.tickEndStats();
            String counts = stats.observedWaves() == 0
                    ? "hit=n/a, missed=n/a (no completed tracking waves yet)"
                    : String.format(
                            Locale.ROOT,
                            "hit=%.2f%% (%d), missed=%.2f%% (%d), observed waves=%d",
                            stats.hitPercent(),
                            stats.hits(),
                            stats.missPercent(),
                            stats.misses(),
                            stats.observedWaves());
            sender.sendMessage(Component.text(
                    "Observed proxy ticks for " + target.getName() + ": " + counts + ", emitted ends=" + stats.emitted()
                            + ", mode=" + ticks.mode(),
                    NamedTextColor.GRAY));
            String forwarded = target.compressedForwardStats();
            if (forwarded != null)
                sender.sendMessage(Component.text(
                        "Compressed frames forwarded to " + target.getName() + ": " + forwarded, NamedTextColor.GRAY));
        });
    }

    /** Completes once the channels were listed. */
    private CompletableFuture<Void> handleDebugChannels(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        PlayerSelector selector = context.get("target");
        CultPlayer target = parseTarget(sender, selector.getSinglePlayer());
        if (target == null) return CompletableFuture.completedFuture(null);
        CompletableFuture<Void> listed = new CompletableFuture<>();
        target.runSafely(() -> {
            sendChannels(sender, target);
            listed.complete(null);
        });
        return listed;
    }

    private static void sendChannels(Sender sender, CultPlayer target) {
        var channels = target.pluginChannelManager.channels();
        if (channels.isEmpty()) {
            sender.sendMessage(
                    line(target, "debug-channels-none", "%prefix% &f%player% &bhas no plugin channels open"));
            return;
        }
        sender.sendMessage(line(
                target,
                "debug-channels-header",
                "%prefix% &b%player% has &f%count% &bplugin channels open",
                "%count%",
                Integer.toString(channels.size())));
        for (String channel : channels) {
            sender.sendMessage(line(target, "debug-channels-entry", "&8- &f%channel%", "%channel%", channel));
        }
    }

    /** Completes once the mods were listed. */
    private CompletableFuture<Void> handleDebugMods(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        PlayerSelector selector = context.get("target");
        boolean internal = context.flags().hasFlag("internal");
        CultPlayer target = parseTarget(sender, selector.getSinglePlayer());
        if (target == null) return CompletableFuture.completedFuture(null);
        PlatformPlayer platformPlayer = target.platformPlayer;
        var request = platformPlayer == null
                ? CompletableFuture.<ClientMods>completedFuture(null)
                : platformPlayer.requestClientMods();
        return request.handle((fresh, failure) -> {
                    CompletableFuture<Void> listed = new CompletableFuture<>();
                    target.runSafely(() -> {
                        try {
                            if (fresh != null) target.clientMods = fresh;
                            sendMods(sender, target, fresh != null ? fresh : target.clientMods, internal);
                            listed.complete(null);
                        } catch (RuntimeException exception) {
                            listed.completeExceptionally(exception);
                        }
                    });
                    return listed;
                })
                .thenCompose(listed -> listed);
    }

    /** What the translation-key probe found on {@code target}'s client. */
    private static void sendProbe(Sender sender, CultPlayer target) {
        ModProbeResult probe = target.modProbe.result();
        switch (probe.state()) {
            case UNKNOWN ->
                sender.sendMessage(
                        switch (target.modProbe.waiting()) {
                            case OFF ->
                                line(
                                        target,
                                        "debug-mods-probe-off",
                                        "%prefix% &bMod check is off on this server (client-mod-probe in config.yml)");
                            case UNSUPPORTED ->
                                line(
                                        target,
                                        "debug-mods-probe-unsupported",
                                        "%prefix% &bMod check cannot ask &f%player%&b: Bedrock, a client older than 1.21.2, or observe-only");
                            case PENDING ->
                                line(
                                        target,
                                        "debug-mods-probe-pending",
                                        "%prefix% &bMod check for &f%player%&b: pending. It runs once they turn the camera with no screen open, within a minute of joining");
                            case MISSED ->
                                line(
                                        target,
                                        "debug-mods-probe-unknown",
                                        "%prefix% &bMod check for &f%player%&b: not run, or the client gave no answer");
                        });
            case UNRELIABLE ->
                sender.sendMessage(line(
                        target,
                        "debug-mods-probe-unreliable",
                        "%prefix% &bMod check for &f%player%&b: the client's answers cannot be trusted"));
            case ANSWERED -> {
                sender.sendMessage(line(
                        target,
                        "debug-mods-probe-header",
                        "%prefix% &bMod check found &f%count% &bknown mods on &f%player%",
                        "%count%",
                        Integer.toString(probe.mods().size())));
                for (String mod : probe.mods()) {
                    sender.sendMessage(line(target, "debug-mods-probe-entry", "&8- &f%mod%", "%mod%", mod));
                }
            }
        }
    }

    private static void sendMods(Sender sender, CultPlayer target, @Nullable ClientMods mods, boolean internal) {
        sendProbe(sender, target);
        if (mods == null || !mods.lunar()) {
            sender.sendMessage(
                    mods == null
                            ? line(
                                    target,
                                    "debug-mods-unavailable",
                                    "%prefix% &bNo Apollo mod report for &f%player%&b. Apollo reports mods only for Lunar Client.")
                            : line(
                                    target,
                                    "debug-mods-not-lunar",
                                    "%prefix% &f%player% &bis not connected to Apollo. Apollo reports mods only for Lunar Client."));
            sender.sendMessage(line(
                    target, "debug-client-brand", "%prefix% &bClient brand: &f%brand%", "%brand%", target.getBrand()));
            sendChannels(sender, target);
            return;
        }
        var shown = new ArrayList<ClientMod>();
        for (ClientMod mod : mods.mods()) {
            if (internal || !isInternal(mod)) shown.add(mod);
        }
        sender.sendMessage(
                internal
                        ? line(
                                target,
                                "debug-mods-header",
                                "%prefix% &b%player% has &f%count% &bLunar Client mods",
                                "%count%",
                                Integer.toString(shown.size()))
                        : line(
                                target,
                                "debug-mods-header-added",
                                "%prefix% &b%player% added &f%count% &bmods to Lunar Client",
                                "%count%",
                                Integer.toString(shown.size())));
        int hidden = mods.mods().size() - shown.size();
        if (hidden > 0) {
            sender.sendMessage(line(
                    target,
                    "debug-mods-internal-hidden",
                    "&7%count% mods that come with Lunar Client are hidden. Add &f--internal &7to list them.",
                    "%count%",
                    Integer.toString(hidden)));
        }
        var byType = new TreeMap<String, List<ClientMod>>();
        for (ClientMod mod : shown) {
            byType.computeIfAbsent(mod.type(), ignored -> new ArrayList<>())
                    .add(mod);
        }
        for (var group : byType.entrySet()) {
            sender.sendMessage(line(target, "debug-mods-type", "&b%type%:", "%type%", group.getKey()));
            group.getValue()
                    .sort(Comparator.comparing(mod -> modName(mod).toLowerCase(Locale.ROOT)));
            for (ClientMod mod : group.getValue()) {
                sender.sendMessage(line(
                        target,
                        "debug-mods-entry",
                        "&8- &f%name% &7(%mod%) &8%version%",
                        "%name%",
                        modName(mod),
                        "%mod%",
                        mod.id(),
                        "%version%",
                        mod.version()));
            }
        }
    }

    /** Apollo reports the mods Lunar Client ships with as FABRIC_INTERNAL or FORGE_INTERNAL. */
    private static boolean isInternal(ClientMod mod) {
        return mod.type().toUpperCase(Locale.ROOT).endsWith("_INTERNAL");
    }

    private static String modName(ClientMod mod) {
        return mod.name().isEmpty() ? mod.id() : mod.name();
    }

    private static final Pattern LINE_PLACEHOLDER = Pattern.compile("%[a-z_]+%");

    /** The configured line for {@code key} about {@code target}; client-supplied values show as written. */
    private static Component line(CultPlayer target, String key, String fallback, String... values) {
        String message = MessageUtil.replacePlaceholdersForMiniMessage(
                target, CultAPI.INSTANCE.getConfigManager().getConfig().getStringElse(key, fallback));
        var replacements = new HashMap<String, String>();
        for (int i = 0; i + 1 < values.length; i += 2) replacements.put(values[i], values[i + 1]);
        // One pass, so a value holding a placeholder name is shown as it is.
        var matcher = LINE_PLACEHOLDER.matcher(message);
        var replaced = new StringBuilder(message.length());
        while (matcher.find()) {
            String value = replacements.get(matcher.group());
            matcher.appendReplacement(
                    replaced, Matcher.quoteReplacement(value == null ? matcher.group() : MessageUtil.plainText(value)));
        }
        return MessageUtil.miniMessage(matcher.appendTail(replaced).toString());
    }

    private void handleDebugPlaces(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        PlayerSelector selector = context.getOrDefault("target", null);
        CultPlayer player = parseTarget(sender, selector == null ? null : selector.getSinglePlayer());
        if (player == null) return;
        player.runSafely(() -> player.compensatedWorld.toggleBlockChangeDebug());
    }

    private void handleDebugVisibility(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        if (!sender.isPlayer()) {
            sender.sendMessage(Component.text(
                    "Run " + CloudCommandService.command("debug visibility") + " in-game.", NamedTextColor.RED));
            return;
        }
        CultPlayer player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(sender.getUniqueId());
        if (player == null) {
            sender.sendMessage(Component.text("Your player is exempt or not tracked by Cult.", NamedTextColor.RED));
            return;
        }
        player.runSafely(() -> player.visibilityDebug.toggle());
    }

    private void handlePoolstats(@NotNull CommandContext<Sender> context) {
        SmoketestControlBridge.logSectionPoolStats(context.get("label"));
    }

    private void handleIgnoreInteract(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        CultPlayer target = senderPlayer(sender, "ignoreinteract");
        if (target == null) return;
        double seconds = context.get("seconds");
        long millis = Math.round(seconds * 1000);
        target.runSafely(() -> target.interactionPause.start(millis));
        sender.sendMessage(Component.text(
                millis == 0
                        ? "Resyncing your blocks and inventory now"
                        : "Ignoring your interactions for " + seconds + "s, then resyncing",
                NamedTextColor.GRAY));
    }

    /** The command sender's own tracked player, or null after telling them why not. */
    private static @Nullable CultPlayer senderPlayer(Sender sender, String command) {
        if (!sender.isPlayer()) {
            sender.sendMessage(Component.text(
                    "Run " + CloudCommandService.command("debug " + command) + " in-game.", NamedTextColor.RED));
            return null;
        }
        CultPlayer player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(sender.getUniqueId());
        if (player == null) {
            sender.sendMessage(Component.text("Your player is exempt or not tracked by Cult.", NamedTextColor.RED));
        }
        return player;
    }

    private void handleValidationBlock(@NotNull CommandContext<Sender> context) {
        applyValidationBlock(context, false);
    }

    private void handleValidationPacketBlock(@NotNull CommandContext<Sender> context) {
        applyValidationBlock(context, true);
    }

    private void applyValidationBlock(@NotNull CommandContext<Sender> context, boolean ghostOnly) {
        Sender sender = context.sender();
        String rawArgs = ((String) context.get("args")).trim();
        var args = new ArrayList<>(List.of(rawArgs.split("\\s+")));
        boolean silent = ghostOnly && args.size() > 4 && args.getLast().equalsIgnoreCase("silent");
        if (silent) args.removeLast();
        String command = ghostOnly ? "validationpacketblock" : "validationblock";
        if (args.size() != 4 && args.size() != 5) {
            sender.sendMessage(Component.text(
                    "Usage: " + CloudCommandService.command("debug " + command) + " [player] <x> <y> <z> <block|*>"
                            + (ghostOnly ? " [silent]" : ""),
                    NamedTextColor.RED));
            return;
        }

        // The player is optional: you, unless named (the smoketest console always names one).
        final CultPlayer target;
        if (args.size() == 5) {
            PlatformPlayer named = CultAPI.INSTANCE.getPlatformPlayerFactory().getFromName(args.removeFirst());
            target = named == null
                    ? null
                    : CultAPI.INSTANCE.getPlayerDataManager().getPlayer(named.getUniqueId());
            if (target == null || target.platformPlayer == null) {
                sender.sendMessage(
                        Component.text("Player is not available for validation block control", NamedTextColor.RED));
                return;
            }
        } else {
            target = senderPlayer(sender, command);
            if (target == null || target.platformPlayer == null) return;
        }
        PlatformPlayer platformPlayer = target.platformPlayer;

        if (!ghostOnly && !platformPlayer.hasCapability(ServerCapability.VALIDATION_BLOCK)) {
            sender.sendMessage(Component.text(
                    "This platform cannot mutate server blocks; use validationpacketblock", NamedTextColor.RED));
            return;
        }

        final Coordinate x;
        final Coordinate y;
        final Coordinate z;
        try {
            x = Coordinate.parse(args.get(0));
            y = Coordinate.parse(args.get(1));
            z = Coordinate.parse(args.get(2));
        } catch (NumberFormatException exception) {
            sender.sendMessage(Component.text(
                    "Coordinates must be whole numbers or ~ relatives (~, ~2, ~-1.5)", NamedTextColor.RED));
            return;
        }

        String blockToken = args.get(3);
        // As in vanilla block arguments, an id without a namespace is a minecraft: block.
        boolean namespaced = blockToken.split("\\[", 2)[0].contains(":");
        String expectedId =
                "*".equals(blockToken) ? "minecraft:air" : namespaced ? blockToken : "minecraft:" + blockToken;
        final int state;
        try {
            state = parseBlockState(expectedId);
        } catch (IllegalArgumentException exception) {
            sender.sendMessage(Component.text("Unknown block " + blockToken, NamedTextColor.RED));
            return;
        }

        // Relatives use the target's position as Cult last accepted it, on its connection owner.
        target.runSafely(() -> {
            var pos = new BlockPos(
                    x.resolve(target.x), y.resolve(target.y), z.resolve(target.z));
            if (ghostOnly) {
                sendValidationPacketBlock(sender, target, pos, state, expectedId, silent);
            } else {
                CultAPI.INSTANCE
                        .getPlatformServer()
                        .applyValidationBlock(
                                platformPlayer,
                                pos.getX(),
                                pos.getY(),
                                pos.getZ(),
                                expectedId,
                                () -> target.runSafely(() -> logValidationBlock(
                                        target, pos.getX(), pos.getY(), pos.getZ(), expectedId, "world")));
            }
        });
    }

    /**
     * Sends the target a block update the server never sent. Normally it passes through Cult like any
     * plugin-sent block. Silent, it bypasses Cult's packet handling entirely: only the client knows
     * about it, as with a real ghost block.
     */
    private static void sendValidationPacketBlock(
            Sender sender,
            CultPlayer target,
            BlockPos pos,
            int state,
            String expectedId,
            boolean silent) {
        if (target.compensatedWorld.getServerSentBlockStateIdAt(pos) == CompensatedWorld.UNKNOWN_SERVER_STATE) {
            // The client ignores block updates for chunks it has not loaded.
            sender.sendMessage(Component.text("That block's chunk is not loaded for the player", NamedTextColor.RED));
            return;
        }
        CultPlayer.TrackedTransaction transaction =
                target.canSendPlayPackets() ? target.createTrackedTransactionPacketForBundle() : null;
        if (transaction == null) {
            sender.sendMessage(Component.text("Player is not in play yet", NamedTextColor.RED));
            return;
        }
        target.latencyUtils.addRealTimeTask(
                transaction.transaction(),
                () -> logValidationBlock(
                        target, pos.getX(), pos.getY(), pos.getZ(), expectedId, silent ? "silent" : "packet"));
        // Silent writes skip Cult's send handlers; the ping proves the client applied the block.
        target.user.write(
                List.of(
                        new CultWrite(
                                new WorldPackets.BlockUpdate(pos, state), silent),
                        transaction.packet()),
                true);
        sender.sendMessage(Component.text(
                "Sent " + (silent ? "silent " : "") + "ghost " + expectedId + " to " + target.getName() + " at "
                        + pos.getX() + " " + pos.getY() + " " + pos.getZ(),
                NamedTextColor.GRAY));
    }

    /** An absolute block coordinate, or {@code ~offset} relative to the target's position. */
    private record Coordinate(boolean relative, double value) {
        static Coordinate parse(String token) {
            if (!token.startsWith("~")) return new Coordinate(false, Integer.parseInt(token));
            return new Coordinate(true, token.length() == 1 ? 0 : Double.parseDouble(token.substring(1)));
        }

        /** As BlockPosArgument: the block containing the base position plus the offset. */
        int resolve(double base) {
            return relative ? (int) Math.floor(base + value) : (int) value;
        }
    }

    /** Parses {@code namespace:block[property=value,...]} into a model block state. */
    private static int parseBlockState(String text) {
        var registry = DataTables.defaults().registry();
        int properties = text.indexOf('[');
        String key = properties < 0 ? text : text.substring(0, properties);
        int state = registry.block(key).defaultState();
        if (properties < 0) return state;
        if (!text.endsWith("]")) throw new IllegalArgumentException("Unknown block " + text);
        String body = text.substring(properties + 1, text.length() - 1);
        if (body.isEmpty()) return state;
        for (String assignment : body.split(",")) {
            int equals = assignment.indexOf('=');
            if (equals <= 0) throw new IllegalArgumentException("Unknown block " + text);
            state = registry.with(state, assignment.substring(0, equals), assignment.substring(equals + 1));
        }
        return state;
    }

    private static void logValidationBlock(CultPlayer target, int x, int y, int z, String expectedId, String mode) {
        String actualId = compensatedBlockId(target, x, y, z);
        LogUtil.info("Cult validation block player=" + target.user.getProfile().getName()
                + " x=" + x + " y=" + y + " z=" + z
                + " expected=" + expectedId
                + " actual=" + actualId
                + " matches=" + (expectedId.equals(actualId) ? "yes" : "no")
                + " mode=" + mode);
    }

    private static String compensatedBlockId(CultPlayer target, int x, int y, int z) {
        int state = target.compensatedWorld.getBlockStateIdAt(x, y, z);
        return DataTables.defaults().registry().block(state).key();
    }

    private void handleDebug(@NotNull CommandContext<Sender> context, boolean verbose) {
        Sender sender = context.sender();
        PlayerSelector playerSelector = context.getOrDefault("target", null);

        CultPlayer targetCultPlayer =
                parseTarget(sender, playerSelector == null ? sender : playerSelector.getSinglePlayer());
        if (targetCultPlayer == null) {
            sender.sendMessage(MessageUtil.getParsedComponent(
                    sender, "player-not-found", "%prefix% &cPlayer is exempt or offline!"));
            return;
        }

        if (sender.isConsole()) {
            targetCultPlayer.checkManager.getDebugHandler().toggleConsoleOutput(verbose);
        } else if (sender.isPlayer()) {
            CultPlayer senderCultPlayer =
                    CultAPI.INSTANCE.getPlayerDataManager().getPlayer(sender.getUniqueId());
            if (senderCultPlayer == null) {
                sender.sendMessage(MessageUtil.getParsedComponent(
                        sender, "sender-not-found", "%prefix% &cYou cannot be exempt to use this command!"));
                return;
            }
            targetCultPlayer.checkManager.getDebugHandler().toggleListener(senderCultPlayer.platformPlayer, verbose);
        } else {
            sender.sendMessage(MessageUtil.getParsedComponent(
                    sender,
                    "run-as-player-or-console",
                    "%prefix% &cThis command can only be used by players or the console!"));
        }
    }

    private void handleConsoleDebug(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        PlayerSelector targetName = context.getOrDefault("target", null);

        CultPlayer cultPlayer = parseTarget(sender, targetName.getSinglePlayer());
        if (cultPlayer == null) return;

        String requestedState = context.getOrDefault("state", "toggle");
        boolean isOutput = switch (requestedState.toLowerCase(Locale.ROOT)) {
            case "on", "true", "enable", "enabled" ->
                cultPlayer.checkManager.getDebugHandler().setConsoleOutput(true);
            case "off", "false", "disable", "disabled" ->
                cultPlayer.checkManager.getDebugHandler().setConsoleOutput(false);
            default -> cultPlayer.checkManager.getDebugHandler().toggleConsoleOutput();
        };
        String playerName = cultPlayer.user.getProfile().getName();

        Component message = Component.text()
                .append(Component.text("Console output for ", NamedTextColor.GRAY))
                .append(Component.text(playerName, NamedTextColor.WHITE))
                .append(Component.text(" is now ", NamedTextColor.GRAY))
                .append(Component.text(isOutput ? "enabled" : "disabled", NamedTextColor.WHITE))
                .asComponent();

        sender.sendMessage(message);
    }

    private @Nullable CultPlayer parseTarget(@NotNull Sender sender, @Nullable Sender t) {
        if (sender.isConsole() && t == null) {
            sender.sendMessage(MessageUtil.getParsedComponent(
                    sender, "console-specify-target", "%prefix% &cYou must specify a target as the console!"));
            return null;
        }
        Sender target = t == null ? sender : t;

        CultPlayer cultPlayer = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(target.getUniqueId());
        if (cultPlayer == null) {
            PlatformPlayer platformPlayer = sender.getPlatformPlayer();
            User user = platformPlayer == null
                    ? null
                    : CultAPI.INSTANCE.getPlayerDataManager().getUser(platformPlayer);
            sender.sendMessage(MessageUtil.getParsedComponent(
                    sender, "player-not-found", "%prefix% &cPlayer is exempt or offline!"));

            if (user == null) {
                sender.sendMessage(Component.text("Unknown user", NamedTextColor.RED));
            } else {
                boolean isExempt = CultAPI.INSTANCE.getPlayerDataManager().shouldCheck(user);
                if (!isExempt) {
                    sender.sendMessage(
                            Component.text("User connection state: " + user.getConnectionState(), NamedTextColor.RED));
                }
            }
        }

        return cultPlayer;
    }
}
