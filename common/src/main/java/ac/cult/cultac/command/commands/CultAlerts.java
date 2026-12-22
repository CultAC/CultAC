package ac.cult.cultac.command.commands;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.command.BuildableCommand;
import ac.cult.cultac.manager.AlertManagerImpl;
import ac.cult.cultac.manager.alerts.AlertScope;
import ac.cult.cultac.manager.config.ConfigManagerFileImpl;
import ac.cult.cultac.manager.datastore.PlayerToggleStore;
import ac.cult.cultac.platform.api.command.PlayerSelector;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.incendo.cloud.Command;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.description.Description;
import org.incendo.cloud.parser.standard.StringParser;
import org.jetbrains.annotations.NotNull;

public class CultAlerts implements BuildableCommand {
    @Override
    public void register(CommandManager<Sender> commandManager, CloudPlatformCommandArguments arguments) {
        Command.Builder<Sender> alerts = BuildableCommand.root(commandManager)
                .literal("alerts", Description.of("Toggle alerts for the sender"))
                .permission("cult.alerts");
        commandManager.command(alerts.handler(this::handleAlerts));
        commandManager.command(alerts.literal("test")
                .permission("cult.testwebhook")
                .required("module", StringParser.stringParser())
                .required("target", arguments.singlePlayerSelectorParser())
                .futureHandler(context -> {
                    var selector = context.<PlayerSelector>get("target");
                    var player = CultAPI.INSTANCE
                            .getPlayerDataManager()
                            .getPlayer(selector.getSinglePlayer().getUniqueId());
                    if (player == null
                            || !(CultAPI.INSTANCE.getConfigManager().getConfig()
                                    instanceof ConfigManagerFileImpl files)) {
                        context.sender().sendMessage(Component.text("No tracked player or alerts.yml available."));
                        return CompletableFuture.completedFuture(null);
                    }
                    String module = context.get("module");
                    return files.alertModules()
                            .preview(module, player, context.sender(), CultAPI.INSTANCE.getDiscordManager());
                }));
        for (AlertScope each : AlertScope.values()) {
            commandManager.command(alerts.literal(each.id(), Description.of("Set whose alerts reach the sender"))
                    .handler(context -> chooseScope(context.sender(), each)));
        }
    }

    private void handleAlerts(@NotNull CommandContext<Sender> context) {
        Sender sender = context.sender();
        if (sender.isPlayer()) {
            PlatformPlayer player = Objects.requireNonNull(context.sender().getPlatformPlayer(), "player");
            AlertManagerImpl am = CultAPI.INSTANCE.getAlertManager();
            boolean newState = !am.hasAlertsEnabled(player);
            am.setAlertsEnabled(player, newState, false);
            CultAPI.INSTANCE
                    .getDataStoreLifecycle()
                    .playerToggleStore()
                    .applyUserToggle(player.getUniqueId(), PlayerToggleStore.KEY_ALERTS, newState);
            sender.sendMessage(scopeLine(sender, player));
        } else if (sender.isConsole()) {
            CultAPI.INSTANCE.getAlertManager().toggleConsoleAlerts();
        }
    }

    /** Sets the sender's scope; {@code global} needs {@link AlertManagerImpl#networkAlerts}. */
    static void chooseScope(Sender sender, AlertScope scope) {
        PlatformPlayer player = sender.isPlayer() ? sender.getPlatformPlayer() : null;
        if (player == null) {
            sender.sendMessage(MessageUtil.getParsedComponent(
                    sender, "run-as-player", "%prefix% &cThis command can only be used by players!"));
            return;
        }
        AlertManagerImpl alerts = CultAPI.INSTANCE.getAlertManager();
        if (scope == AlertScope.GLOBAL && !alerts.networkAlerts()) {
            sender.sendMessage(MessageUtil.getParsedComponent(
                    sender,
                    "network-disabled-alerts",
                    "%prefix% &cNetwork-wide alerts are not enabled on this server. Ask a server administrator to"
                            + " set network.type in the CultAC configuration."));
            return;
        }
        alerts.chooseScope(player, scope);
        sender.sendMessage(MessageUtil.getParsedComponent(
                sender, "alerts-scope-set", "%prefix% &fAlert scope set to &b%scope%", Map.of("scope", scope.id())));
    }

    /** The scope that applies to {@code player} now and where it comes from. */
    static Component scopeLine(Sender sender, PlatformPlayer player) {
        AlertManagerImpl alerts = CultAPI.INSTANCE.getAlertManager();
        var config = CultAPI.INSTANCE.getConfigManager().getConfig();
        String source;
        if (!alerts.networkAlerts()) {
            source = config.getStringElse("alerts-scope-local", "network-wide alerts are not enabled on this server");
        } else if (alerts.chosenScope(player) != null) {
            source = config.getStringElse("alerts-scope-chosen", "chosen");
        } else {
            source = config.getStringElse("alerts-scope-default", "default");
        }
        // The source is configured text, so its colour codes apply.
        String message = config.getStringElse("alerts-scope", "%prefix% &fAlert scope: &b%scope% &7(%source%)")
                .replace("%scope%", alerts.scope(player).id())
                .replace("%source%", MessageUtil.miniMessageSafe(source));
        return MessageUtil.miniMessage(MessageUtil.replacePlaceholders(sender, message));
    }
}
