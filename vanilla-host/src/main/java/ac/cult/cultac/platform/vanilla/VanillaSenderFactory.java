package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.platform.api.sender.SenderFactory;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/** Command sources: a player's source while they run a command, the server's own source for the console. */
public final class VanillaSenderFactory extends SenderFactory<CommandSourceStack> {
    private final VanillaPermissions permissions;

    public VanillaSenderFactory(VanillaPermissions permissions) {
        this.permissions = permissions;
    }

    /** A player's command source, for commands CultAC runs as them. */
    public Sender player(ServerPlayer player) {
        return wrap(player.createCommandSourceStack());
    }

    public Sender console() {
        var server = VanillaServer.get();
        CommandSourceStack stack = server.createCommandSourceStack();
        // From 26.4 the server has no console source until its respawn dimension is loaded.
        if (stack == null)
            stack = new CommandSourceStack(
                    server,
                    Vec3.ZERO,
                    Vec2.ZERO,
                    null,
                    LevelBasedPermissionSet.OWNER,
                    net.minecraft.network.chat.Component.literal("Server"),
                    server);
        return wrap(stack);
    }

    @Override
    protected UUID getUniqueId(CommandSourceStack sender) {
        return sender.getPlayer() instanceof ServerPlayer player ? player.getUUID() : Sender.CONSOLE_UUID;
    }

    @Override
    protected String getName(CommandSourceStack sender) {
        return sender.getPlayer() instanceof ServerPlayer player
                ? player.getGameProfile().name()
                : Sender.CONSOLE_NAME;
    }

    @Override
    protected void sendMessage(CommandSourceStack sender, String message) {
        sender.sendSystemMessage(VanillaText.toNative(message));
    }

    @Override
    protected void sendMessage(CommandSourceStack sender, Component message) {
        sender.sendSystemMessage(VanillaText.toNative(message));
    }

    @Override
    protected boolean hasPermission(CommandSourceStack sender, String node) {
        Object subject = sender.getPlayer() instanceof ServerPlayer player ? player : sender;
        return isConsole(sender) || permissions.has(subject, node);
    }

    @Override
    protected boolean hasPermission(CommandSourceStack sender, String node, boolean defaultIfUnset) {
        Object subject = sender.getPlayer() instanceof ServerPlayer player ? player : sender;
        return isConsole(sender) || permissions.has(subject, node, defaultIfUnset);
    }

    @Override
    protected void performCommand(CommandSourceStack sender, String command) {
        VanillaServer.onServerThread(() -> VanillaServer.get().getCommands().performPrefixedCommand(sender, command));
    }

    @Override
    protected boolean isConsole(CommandSourceStack sender) {
        return sender.getEntity() == null;
    }

    @Override
    protected boolean isPlayer(CommandSourceStack sender) {
        return sender.getPlayer() != null;
    }
}
