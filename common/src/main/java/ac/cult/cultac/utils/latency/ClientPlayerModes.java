package ac.cult.cultac.utils.latency;

import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerInfoUpdate;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.jetbrains.annotations.Nullable;

/** Received PlayerInfo identities and immutable modes, including references cached by remote players. */
public final class ClientPlayerModes {
    public record Entry(Object identity, GameMode mode, String name) {}

    private final Map<UUID, Entry> profiles = new HashMap<>();
    private @Nullable Entry localPlayer;

    /**
     * The local player's tick read AbstractClientPlayer#getPlayerInfo, which keeps the first entry listed for the
     * player: a removal from the list leaves the LocalPlayer its entry.
     */
    public void cacheLocalPlayer(UUID id) {
        if (localPlayer == null) localPlayer = profiles.get(id);
    }

    /** A new LocalPlayer holds no entry until it reads one. */
    public void localPlayerReplaced() {
        localPlayer = null;
    }

    /** Player#isSpectator on the client: Player#gameMode is the mode of the entry the local player holds. */
    public boolean localPlayerSpectates(UUID id) {
        Entry entry = localPlayer != null ? localPlayer : profiles.get(id);
        return entry != null && entry.mode() == GameMode.SPECTATOR;
    }

    public Entry get(UUID id) {
        return profiles.get(id);
    }

    /** The profiles listed under {@code name}, ignoring case. */
    public List<UUID> named(String name) {
        List<UUID> named = new ArrayList<>(1);
        for (Map.Entry<UUID, Entry> profile : profiles.entrySet()) {
            if (name.equalsIgnoreCase(profile.getValue().name())) named.add(profile.getKey());
        }
        return named;
    }

    public void remove(List<UUID> ids) {
        ids.forEach(profiles::remove);
    }

    public void clear() {
        profiles.clear();
        localPlayer = null;
    }

    public void update(ClientboundPlayerInfoUpdate packet, Set<UUID> visibleModes, Iterable<PacketEntity> entities) {
        update(packet, visibleModes, entities, (id, mode) -> {});
    }

    public void update(ClientboundPlayerInfoUpdate packet, Set<UUID> visibleModes, Iterable<PacketEntity> entities,
            BiConsumer<UUID, GameMode> onModeChanged) {
        var actions = packet.actions();
        if (actions.contains(ClientboundPlayerInfoUpdate.Action.ADD_PLAYER))
            for (var entry : packet.entries())
                profiles.putIfAbsent(entry.profileId(), new Entry(new Object(), GameMode.SURVIVAL, name(entry)));
        if (!actions.contains(ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE)) return;
        for (var entry : packet.entries()) {
            var previous = profiles.get(entry.profileId());
            if (previous == null || !visibleModes.contains(entry.profileId())) continue;
            // ClientPacketListener#applyPlayerInfoUpdate invokes the local callback BEFORE storing the mode.
            // ADD_PLAYER creates a default SURVIVAL entry first, even when both actions share one packet.
            if (previous.mode() != entry.gameMode()) onModeChanged.accept(entry.profileId(), entry.gameMode());
            var next = new Entry(previous.identity(), entry.gameMode(), previous.name());
            profiles.put(entry.profileId(), next);
            if (localPlayer != null && localPlayer.identity() == previous.identity()) localPlayer = next;
            for (var entity : entities)
                if (entity instanceof PacketEntityPlayer remote
                        && remote.cachedInfo != null
                        && remote.cachedInfo.identity() == previous.identity()) remote.cachedInfo = next;
        }
    }

    /** The profile name an {@code ADD_PLAYER} entry lists; null for an entry without that action. */
    public static @Nullable String name(ClientboundPlayerInfoUpdate.Entry entry) {
        var encoded = entry.encodedActions().get(ClientboundPlayerInfoUpdate.Action.ADD_PLAYER);
        if (encoded == null) return null;
        var buffer = Unpooled.wrappedBuffer(encoded.bytes());
        try {
            return Wire.readString(buffer, 16);
        } finally {
            buffer.release();
        }
    }
}
