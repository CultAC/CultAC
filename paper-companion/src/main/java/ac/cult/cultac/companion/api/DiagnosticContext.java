package ac.cult.cultac.companion.api;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * What a player is doing on this server, such as the game mode, scenario or map they play, as short {@code key=value}
 * pairs that the proxy adds to the player's diagnostics. Keys match {@code [a-z][a-z0-9-]{0,15}}, at most 6 per player;
 * values match {@code [A-Za-z0-9._:+-]{1,32}} once each space is replaced with {@code -}. Changes reach the proxy at
 * most once per tick, and the context ends when the player leaves this server. Safe from any thread, including on join
 * before the proxy link is up: the whole context is sent once the link is ready and again each time it reopens.
 */
public final class DiagnosticContext {
    private DiagnosticContext() {}

    /**
     * Sets one context value for the player; null removes the key. Returns false when the key or value is rejected or
     * the player is no longer online.
     */
    public static boolean set(Player player, String key, @Nullable String value) {
        return player.isOnline() && DiagnosticContexts.INSTANCE.set(player.getUniqueId(), key, value);
    }

    /** Removes every context value of the player. */
    public static void clear(Player player) {
        DiagnosticContexts.INSTANCE.clear(player.getUniqueId());
    }
}
