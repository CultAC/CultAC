package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.BridgeMessage.BackendName;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CloudFacts;
import ac.cult.cultac.bridge.protocol.BridgeMessage.PlayerFacts;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Ready;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.jetbrains.annotations.Nullable;

/** A vanilla server's players and levels as the bridge core reads them. */
final class VanillaPlatform implements BridgePlatform {
    /** The attack speed base at and above which a server runs 1.8-style combat. */
    private static final double LEGACY_ATTACK_SPEED = 16;
    /** Vanilla's invulnerability after damage; the game has no setting for it. */
    private static final int INVULNERABLE_TICKS = 20;

    private final MinecraftServer server;
    private final CloudFacts cloudFacts;

    VanillaPlatform(MinecraftServer server) {
        this.server = server;
        this.cloudFacts = readCloudFacts(server);
    }

    /** Vanilla levels have no UUID; each is named by one derived from its dimension. */
    static UUID levelId(ServerLevel level) {
        return UUID.nameUUIDFromBytes(
                ("cultac-level:" + level.dimension().identifier()).getBytes(StandardCharsets.UTF_8));
    }

    static String levelName(ServerLevel level) {
        return level.dimension().identifier().toString();
    }

    @Nullable
    ServerLevel level(UUID id) {
        for (ServerLevel level : server.getAllLevels()) if (levelId(level).equals(id)) return level;
        return null;
    }

    @Override
    public void runMain(Runnable task) {
        if (server.isSameThread()) task.run();
        else server.execute(task);
    }

    @Override
    public @Nullable ServerPlayer player(UUID player) {
        return server.getPlayerList().getPlayer(player);
    }

    @Override
    public @Nullable Ready ready(UUID player, byte[] hmac, long capabilities, int listeners) {
        ServerPlayer online = player(player);
        if (online == null) return null;
        ServerLevel level = online.level();
        return new Ready(
                hmac,
                capabilities,
                server.getServerModName() + " " + server.getServerVersion(),
                levelId(level),
                levelName(level),
                listeners);
    }

    @Override
    public CloudFacts cloudFacts() {
        return cloudFacts;
    }

    @Override
    public @Nullable PlayerFacts playerFactsChanged(BridgeSession session) {
        if (!(session.player instanceof ServerPlayer player)) return null;
        var attackSpeed = player.getAttribute(Attributes.ATTACK_SPEED);
        double base = attackSpeed == null ? Double.NaN : attackSpeed.getBaseValue();
        if (!session.playerFactsChanged(INVULNERABLE_TICKS, base)) return null;
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("max-no-damage-ticks", String.valueOf(INVULNERABLE_TICKS));
        if (!Double.isNaN(base)) {
            settings.put("attack-speed-base", String.valueOf(base));
            settings.put("combat-mode", base >= LEGACY_ATTACK_SPEED ? "1.8" : "1.9");
        }
        return new PlayerFacts(settings);
    }

    @Override
    public @Nullable BackendName backendNameChanged(BridgeSession session) {
        if (!(session.player instanceof ServerPlayer player)) return null;
        String name = player.getGameProfile().name();
        return session.backendNameChanged(name) ? new BackendName(name) : null;
    }

    float tps() {
        long nanos = server.getAverageTickTimeNanos();
        float rate = server.tickRateManager().tickrate();
        return nanos <= 0 ? rate : Math.min(rate, 1_000_000_000f / nanos);
    }

    private static CloudFacts readCloudFacts(MinecraftServer server) {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("keepalive-interval-ms", String.valueOf(ServerCommonPacketListenerImpl.LATENCY_CHECK_INTERVAL));
        float rate = server.tickRateManager().tickrate();
        return new CloudFacts(rate > 0 ? Math.round(1_000_000f / rate) : 0, settings);
    }
}
