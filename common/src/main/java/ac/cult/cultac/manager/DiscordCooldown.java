package ac.cult.cultac.manager;

import java.util.LinkedHashMap;
import java.util.UUID;

/** One window per player, check and route. Replace on config reload. */
final class DiscordCooldown {
    private record Key(UUID player, String check, boolean urgent) {}

    private final LinkedHashMap<Key, Long> expires = new LinkedHashMap<>();
    private final long duration;

    DiscordCooldown(int seconds) {
        duration = seconds * 1000L;
    }

    synchronized boolean allow(UUID player, String check, boolean urgent, long now) {
        if (duration <= 0) return true;
        while (!expires.isEmpty() && expires.firstEntry().getValue() <= now) expires.pollFirstEntry();
        Key key = new Key(player, check, urgent);
        if (expires.containsKey(key)) return false;
        if (expires.size() >= 8192) expires.pollFirstEntry();
        expires.put(key, now + duration);
        return true;
    }
}
