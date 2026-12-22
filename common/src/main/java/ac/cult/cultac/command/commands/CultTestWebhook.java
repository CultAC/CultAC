package ac.cult.cultac.command.commands;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.command.BuildableCommand;
import ac.cult.cultac.platform.api.command.PlayerSelector;
import ac.cult.cultac.platform.api.manager.cloud.CloudPlatformCommandArguments;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import ac.cult.cultac.utils.data.webhook.discord.WebhookMessage;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.parser.standard.StringParser;
import org.jetbrains.annotations.NotNull;

public class CultTestWebhook implements BuildableCommand {
    @Override
    public void register(CommandManager<Sender> commandManager, CloudPlatformCommandArguments arguments) {
        commandManager.command(BuildableCommand.root(commandManager)
                .literal("testtemplate")
                .permission("cult.testwebhook")
                .required(
                        "template",
                        StringParser.stringParser(),
                        CloudArguments.of(() -> CultAPI.INSTANCE.getDiscordManager().templates().stream()
                                .sorted()
                                .toList()))
                .required("target", arguments.singlePlayerSelectorParser())
                .futureHandler(context -> handleTestWebhook(context, false)));
        commandManager.command(BuildableCommand.root(commandManager)
                .literal("testwebhook")
                .permission("cult.testwebhook")
                .optional("target", arguments.singlePlayerSelectorParser())
                .futureHandler(context -> handleTestWebhook(context, false)));
        commandManager.command(BuildableCommand.root(commandManager)
                .literal("testurgent")
                .permission("cult.testwebhook")
                .optional("target", arguments.singlePlayerSelectorParser())
                .futureHandler(context -> handleTestWebhook(context, true)));
    }

    /** Completes once the result was sent. */
    private CompletableFuture<Void> handleTestWebhook(@NotNull CommandContext<Sender> context, boolean urgent) {
        String template = context.<String>optional("template").orElse(null);
        if (template != null
                && !CultAPI.INSTANCE.getDiscordManager().templates().contains(template)) {
            context.sender().sendMessage(Component.text("Unknown or disabled Discord template.", NamedTextColor.RED));
            return CompletableFuture.completedFuture(null);
        }
        if (template == null && CultAPI.INSTANCE.getDiscordManager().isDisabled(urgent)) {
            context.sender()
                    .sendMessage(MessageUtil.miniMessage(
                            CultAPI.INSTANCE.getConfigManager().getWebhookNotEnabled()));
            return CompletableFuture.completedFuture(null);
        }

        WebhookMessage webhookMessage =
                new WebhookMessage().content(CultAPI.INSTANCE.getConfigManager().getWebhookTestMessage());
        PlayerSelector selector = context.<PlayerSelector>optional("target").orElse(null);
        if (selector == null) return send(context, webhookMessage, urgent);
        CultPlayer target = CultAPI.INSTANCE
                .getPlayerDataManager()
                .getPlayer(selector.getSinglePlayer().getUniqueId());
        if (target == null) {
            context.sender()
                    .sendMessage(Component.text("That player is exempt or not tracked by Cult.", NamedTextColor.RED));
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> sent = new CompletableFuture<>();
        target.runSafely(() -> {
            try {
                if (template != null) {
                    report(
                                    context,
                                    CultAPI.INSTANCE
                                            .getDiscordManager()
                                            .sendTemplate(template, target, "test=true", "TestWebhook", 1, true))
                            .whenComplete((ignored, failure) -> sent.complete(null));
                    return;
                }
                WebhookMessage preview = CultAPI.INSTANCE
                        .getDiscordManager()
                        .alertMessage(target, "test=true", "TestWebhook", 1, urgent);
                if (preview.content() == null) preview.content(webhookMessage.content());
                send(context, preview.allowedRole(null), urgent)
                        .whenComplete((ignored, failure) -> sent.complete(null));
            } catch (RuntimeException e) {
                sent.completeExceptionally(e);
            }
        });
        return sent;
    }

    private CompletableFuture<Void> send(
            @NotNull CommandContext<Sender> context, WebhookMessage webhookMessage, boolean urgent) {
        return report(context, CultAPI.INSTANCE.getDiscordManager().sendWebhookMessage(webhookMessage, urgent));
    }

    private CompletableFuture<Void> report(CommandContext<Sender> context, CompletableFuture<Boolean> result) {
        return result.handleAsync((successful, throwable) -> {
            context.sender()
                    .sendMessage(MessageUtil.miniMessage(
                            Boolean.TRUE.equals(successful)
                                    ? CultAPI.INSTANCE.getConfigManager().getWebhookTestSucceeded()
                                    : CultAPI.INSTANCE.getConfigManager().getWebhookTestFailed()));
            return null;
        });
    }
}
