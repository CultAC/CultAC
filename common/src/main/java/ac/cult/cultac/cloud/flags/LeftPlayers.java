package ac.cult.cultac.cloud.flags;

import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.manager.alerts.AlertSubject;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.AbstractCheck;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/**
 * What a ban of the cloud service needs to know of a player who left, as it was when they did: only a player here can be
 * asked for a permission. Holds the {@link #MAX} who left last.
 */
final class LeftPlayers {
    static final int MAX = 20_000;

    /**
     * One player.
     *
     * @param immune whether they had cult.immune
     * @param checks the cloud checks that applied to them, with what a ban command says of each
     */
    record Left(AlertSubject who, boolean immune, Map<Class<?>, Described> checks) {
        static Left of(CultPlayer player) {
            Map<Class<?>, Described> checks = new HashMap<>();
            for (AbstractCheck check : player.getChecks()) {
                if (check instanceof CloudFlagCheck cloud && cloud.applies(null)) {
                    checks.put(cloud.getClass(), new Described(cloud.getDescription(), cloud.getStableKey()));
                }
            }
            AlertSubject who = AlertSubject.of(player);
            return new Left(
                    who.server() != null ? who : who.on(player.lastServer()), player.isImmune(), Map.copyOf(checks));
        }
    }

    record Described(String description, String stableKey) {}

    private final Map<UUID, Left> left = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Left> eldest) {
            return size() > MAX;
        }
    };

    synchronized void add(UUID player, Left as) {
        left.remove(player);
        left.put(player, as);
    }

    synchronized @Nullable Left get(UUID player) {
        return left.get(player);
    }
}
