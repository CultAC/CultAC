package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.entity.CultEntity;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.ItemUseState;
import ac.cult.cultac.utils.math.Vec3;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class VanillaPlayer extends VanillaEntity implements PlatformPlayer {
    private final ServerPlayer player;
    private final VanillaPermissions permissions;

    public VanillaPlayer(ServerPlayer player, VanillaPermissions permissions) {
        super(player);
        this.player = player;
        this.permissions = permissions;
    }

    @Override
    public @NotNull ServerPlayer getNative() {
        return player;
    }

    @Override
    public void kickPlayer(String textReason) {
        var reason = VanillaText.toNative(textReason);
        VanillaServer.onServerThread(() -> {
            if (player.connection != null) player.connection.disconnect(reason);
        });
    }

    @Override
    public boolean isSneaking() {
        return player.isShiftKeyDown();
    }

    @Override
    public boolean hasPermission(String node) {
        return permissions.has(player, node);
    }

    @Override
    public boolean hasPermission(String node, boolean defaultIfUnset) {
        return permissions.has(player, node, defaultIfUnset);
    }

    @Override
    public void sendMessage(String message) {
        player.sendSystemMessage(VanillaText.toNative(message));
    }

    @Override
    public void sendMessage(Component message) {
        player.sendSystemMessage(VanillaText.toNative(message));
    }

    @Override
    public boolean isOnline() {
        return !player.hasDisconnected() && VanillaServer.get().getPlayerList().getPlayer(player.getUUID()) == player;
    }

    @Override
    public String getName() {
        return player.getGameProfile().name();
    }

    @Override
    public int getPing() {
        return player.connection == null ? 0 : player.connection.latency();
    }

    @Override
    public int getEntityId() {
        return player.getId();
    }

    @Override
    public void closeInventory() {
        VanillaServer.onServerThread(player::closeContainer);
    }

    @Override
    public ItemUseState getItemUseState() {
        return VanillaItemUseState.read(player);
    }

    @Override
    public void clearActiveItem(Hand hand, String itemKey) {
        // A server-thread clear is not ordered with the client's packets and could end a later legitimate use.
    }

    @Override
    public Vec3 getPosition() {
        return new Vec3(player.getX(), player.getY(), player.getZ());
    }

    @Override
    public @Nullable CultEntity getVehicle() {
        var vehicle = player.getVehicle();
        return vehicle == null ? null : new VanillaEntity(vehicle);
    }

    @Override
    public GameMode getGameMode() {
        return GameMode.valueOf(player.gameMode.getGameModeForPlayer().name());
    }

    @Override
    public void setGameMode(GameMode gameMode) {
        VanillaServer.onServerThread(() -> player.setGameMode(GameType.valueOf(gameMode.name())));
    }

    @Override
    public UUID getUniqueId() {
        return player.getUUID();
    }

    @Override
    public void sendPluginMessage(String channelName, byte[] bytes) {
        // Only Bukkit's proxy alert channel sends plugin messages; a vanilla server has no proxy messenger.
    }
}
