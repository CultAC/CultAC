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

    /** The object the player logged in with: what names them for as long as they are on, whatever they respawn as. */
    @Override
    public @NotNull ServerPlayer getNative() {
        return player;
    }

    /** The server gives a player a new object when they respawn; their connection holds the one in the world. */
    @Override
    ServerPlayer current() {
        var connection = player.connection;
        ServerPlayer current = connection == null ? null : connection.player;
        return current == null ? player : current;
    }

    /** Whether both are objects of one login; a respawn keeps the connection. */
    static boolean sameLogin(ServerPlayer first, ServerPlayer second) {
        return first == second || first.connection != null && first.connection == second.connection;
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
        return current().isShiftKeyDown();
    }

    @Override
    public boolean hasPermission(String node) {
        return permissions.has(current(), node);
    }

    @Override
    public boolean hasPermission(String node, boolean defaultIfUnset) {
        return permissions.has(current(), node, defaultIfUnset);
    }

    @Override
    public void sendMessage(String message) {
        current().sendSystemMessage(VanillaText.toNative(message));
    }

    @Override
    public void sendMessage(Component message) {
        current().sendSystemMessage(VanillaText.toNative(message));
    }

    @Override
    public boolean isOnline() {
        // A respawn lists the new object a moment before the connection holds it, so the list is asked by login.
        ServerPlayer listed = VanillaServer.get().getPlayerList().getPlayer(player.getUUID());
        return listed != null && !listed.hasDisconnected() && sameLogin(listed, player);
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
        return current().getId();
    }

    @Override
    public void closeInventory() {
        VanillaServer.onServerThread(() -> current().closeContainer());
    }

    @Override
    public ItemUseState getItemUseState() {
        return VanillaItemUseState.read(current());
    }

    @Override
    public void clearActiveItem(Hand hand, String itemKey) {
        // A server-thread clear is not ordered with the client's packets and could end a later legitimate use.
    }

    @Override
    public Vec3 getPosition() {
        ServerPlayer at = current();
        return new Vec3(at.getX(), at.getY(), at.getZ());
    }

    @Override
    public @Nullable CultEntity getVehicle() {
        var vehicle = current().getVehicle();
        return vehicle == null ? null : new VanillaEntity(vehicle);
    }

    @Override
    public GameMode getGameMode() {
        return GameMode.valueOf(current().gameMode.getGameModeForPlayer().name());
    }

    @Override
    public void setGameMode(GameMode gameMode) {
        VanillaServer.onServerThread(() -> current().setGameMode(GameType.valueOf(gameMode.name())));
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
