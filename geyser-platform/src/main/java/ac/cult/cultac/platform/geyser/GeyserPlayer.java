package ac.cult.cultac.platform.geyser;

import ac.cult.cultac.bridge.protocol.BridgeMessage.ClearActiveItem;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CloseInventory;
import ac.cult.cultac.bridge.protocol.BridgeMessage.SetGameMode;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Teleport;
import ac.cult.cultac.bridge.protocol.ServerCapability;
import ac.cult.cultac.bridge.proxy.BridgeSession;
import ac.cult.cultac.bridge.proxy.ProxyBridge;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.platform.api.entity.CultEntity;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.ItemUseState;
import ac.cult.cultac.utils.math.Location;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.geysermc.geyser.session.GeyserSession;
import org.jetbrains.annotations.Nullable;

/**
 * A Bedrock player as a Geyser extension sees them: their session, and CultAC's compensated view of the Java state
 * Geyser received. Server actions (teleports, game modes, closing inventories, ending item use) go through the CultAC
 * companion on the server behind Geyser, and are unavailable without one.
 */
final class GeyserPlayer implements PlatformPlayer {
    private static final long TELEPORT_TIMEOUT_MILLIS = 5000;

    private final GeyserSession session;
    private final UUID id;
    private final String name;
    private final GeyserPermissions permissions;
    private volatile CultConnection connection;
    private volatile GeyserWorld world;

    GeyserPlayer(GeyserSession session, GeyserPermissions permissions) {
        this.session = session;
        this.id = Objects.requireNonNull(session.javaUuid(), "javaUuid");
        String javaName = session.javaUsername();
        this.name = javaName == null ? session.bedrockUsername() : javaName;
        this.permissions = permissions;
    }

    void attach(CultConnection connection) {
        this.connection = connection;
    }

    CultConnection connection() {
        return Objects.requireNonNull(connection, "Player transport is not attached");
    }

    private @Nullable CultPlayer observed() {
        var current = connection;
        return current == null ? null : current.player();
    }

    @Override
    public boolean hasServerAuthority() {
        return false;
    }

    @Override
    public UUID getUniqueId() {
        return id;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public GeyserSession getNative() {
        return session;
    }

    @Override
    public boolean isOnline() {
        return !session.isClosed();
    }

    @Override
    public void kickPlayer(String reason) {
        session.disconnect(PlainTextComponentSerializer.plainText()
                .serialize(LegacyComponentSerializer.legacySection().deserialize(reason)));
    }

    @Override
    public void sendMessage(String message) {
        session.sendMessage(message);
    }

    @Override
    public void sendMessage(Component message) {
        session.sendMessage(LegacyComponentSerializer.legacySection().serialize(message));
    }

    @Override
    public int getPing() {
        return (int) Math.max(0, session.ping());
    }

    @Override
    public boolean hasPermission(String node) {
        return permissions.has(session, node);
    }

    @Override
    public boolean hasPermission(String node, boolean fallback) {
        return GeyserPermissions.granted(session, node) || fallback;
    }

    @Override
    public int getEntityId() {
        var state = observed();
        return state == null || state.world == null ? -1 : state.entityID;
    }

    @Override
    public boolean isSneaking() {
        var state = observed();
        return state != null && state.isSneaking;
    }

    @Override
    public boolean isDead() {
        var state = observed();
        return state != null && state.isDead();
    }

    @Override
    public GameMode getGameMode() {
        var state = observed();
        return state == null || state.gamemode == null ? GameMode.SURVIVAL : state.gamemode;
    }

    @Override
    public void setGameMode(GameMode mode) {
        var session = bridge(ServerCapability.GAMEMODE);
        if (session == null) return;
        int wire = switch (mode) {
            case SURVIVAL -> SetGameMode.SURVIVAL;
            case CREATIVE -> SetGameMode.CREATIVE;
            case ADVENTURE -> SetGameMode.ADVENTURE;
            case SPECTATOR -> SetGameMode.SPECTATOR;
        };
        session.send(new SetGameMode(wire));
    }

    @Override
    public boolean hasCapability(ServerCapability capability) {
        return bridge(capability) != null;
    }

    /** The player's READY bridge session when it serves {@code capability}. */
    @Nullable
    BridgeSession bridge(ServerCapability capability) {
        var session = ProxyBridge.sessions().current(id);
        return session != null && session.isReady() && session.has(capability) ? session : null;
    }

    @Override
    public Vec3 getPosition() {
        var state = observed();
        return state == null ? Vec3.ZERO : new Vec3(state.x, state.y, state.z);
    }

    @Override
    public Location getLocation() {
        var state = observed();
        return state == null
                ? new Location(getWorld(), 0, 0, 0)
                : new Location(getWorld(), state.x, state.y, state.z, state.yRot, state.xRot);
    }

    @Override
    public double distanceSquared(double x, double y, double z) {
        return getPosition().distanceToSqr(x, y, z);
    }

    @Override
    public GeyserWorld getWorld() {
        var state = observed();
        String dimension = state == null ? null : state.world;
        var current = world;
        if (current == null || !Objects.equals(current.dimension(), dimension))
            world = current = new GeyserWorld(this, dimension);
        return current;
    }

    @Override
    public ItemUseState getItemUseState() {
        return ItemUseState.NONE;
    }

    @Override
    public void clearActiveItem(Hand hand, String itemKey) {
        var session = bridge(ServerCapability.CLEAR_ACTIVE_ITEM);
        if (session == null) return;
        int wire = hand == Hand.OFF_HAND ? ClearActiveItem.OFF_HAND : ClearActiveItem.MAIN_HAND;
        session.send(new ClearActiveItem(wire, itemKey));
    }

    @Override
    public @Nullable CultEntity getVehicle() {
        return null;
    }

    @Override
    public void closeInventory() {
        var session = bridge(ServerCapability.CLOSE_INVENTORY);
        if (session != null) session.send(new CloseInventory());
    }

    @Override
    public boolean eject() {
        return false;
    }

    @Override
    public CompletableFuture<Boolean> teleportAsync(Location location) {
        var session = bridge(ServerCapability.TELEPORT);
        UUID world = location.getWorld() == null ? null : location.getWorld().getUID();
        if (session == null || world == null) return CompletableFuture.completedFuture(false);
        return session.request(
                requestId -> new Teleport(
                        requestId,
                        world,
                        location.getX(),
                        location.getY(),
                        location.getZ(),
                        location.getYaw(),
                        location.getPitch()),
                TELEPORT_TIMEOUT_MILLIS);
    }

    @Override
    public void sendPluginMessage(String channelName, byte[] bytes) {}
}
