package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.platform.api.sender.SenderFactory;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.command.CommandSource;

/** Geyser's console and its sessions as command senders. */
final class GeyserSenders extends SenderFactory<CommandSource> {
    private final GeyserPermissions permissions;

    GeyserSenders(GeyserPermissions permissions) {
        this.permissions = permissions;
    }

    Sender console() {
        return wrap(GeyserApi.api().consoleCommandSource());
    }

    @Override
    protected UUID getUniqueId(CommandSource sender) {
        UUID id = sender.isConsole() ? null : sender.playerUuid();
        return id == null ? Sender.CONSOLE_UUID : id;
    }

    @Override
    protected String getName(CommandSource sender) {
        return sender.isConsole() ? Sender.CONSOLE_NAME : sender.name();
    }

    @Override
    protected void sendMessage(CommandSource sender, String message) {
        sender.sendMessage(message);
    }

    @Override
    protected void sendMessage(CommandSource sender, Component message) {
        sender.sendMessage(LegacyComponentSerializer.legacySection().serialize(message));
    }

    @Override
    protected boolean hasPermission(CommandSource sender, String node) {
        return permissions.has(sender, node);
    }

    @Override
    protected boolean hasPermission(CommandSource sender, String node, boolean defaultIfUnset) {
        return sender.isConsole() || sender.hasPermission(node) || defaultIfUnset;
    }

    @Override
    protected void performCommand(CommandSource sender, String command) {
        GeyserCommandRunner.run(sender, command);
    }

    @Override
    protected boolean isConsole(CommandSource sender) {
        return sender.isConsole();
    }

    @Override
    protected boolean isPlayer(CommandSource sender) {
        return !sender.isConsole();
    }
}
