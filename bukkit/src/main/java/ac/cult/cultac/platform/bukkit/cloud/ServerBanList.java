package ac.cult.cultac.platform.bukkit.cloud;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.CloudService;
import ac.cult.cultac.cloud.bans.reports.BanPlugins;
import ac.cult.cultac.cloud.bans.reports.BanSource;
import ac.cult.cultac.cloud.bans.reports.ReportedBan;
import ac.cult.cultac.cloud.bans.reports.RunningSource;
import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.ban.BanListType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.bukkit.BanEntry;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

/** The server's own ban list, which vanilla's and EssentialsX's ban commands write. */
public final class ServerBanList extends RunningSource {
    /** Who the list says banned a player when no player did. */
    private static final Set<String> NOBODY = Set.of("server", "console", "rcon", "(unknown)");

    private static final Path FILE = Path.of("banned-players.json");

    private final String plugin;

    private ServerBanList(String plugin, Path kept) {
        super(kept);
        this.plugin = plugin;
    }

    /** The ban plugin of this server: one that keeps its own bans, else its ban list once anyone is on it. */
    public static BanPlugins look() {
        Supplier<Path> folder = () -> CultAPI.INSTANCE.getGrimPlugin().getDataFolder().toPath();
        return new BanPlugins(ServerBanList::loader, ServerBanList::known, folder, new Supplier<>() {
            private @Nullable ServerBanList list;

            @Override
            public @Nullable BanSource get() {
                if (list != null) return list;
                boolean essentials = loader("Essentials") != null;
                String plugin = essentials ? "EssentialsX" : "Vanilla";
                Path kept = BanPlugins.kept(folder.get(), plugin);
                if (!essentials && !Files.exists(kept) && !anyone()) return null;
                return list = new ServerBanList(plugin, kept);
            }
        });
    }

    /** Whether the server's file holds more than an empty list. */
    private static boolean anyone() {
        try {
            return Files.size(FILE) > 4;
        } catch (IOException absent) {
            return false;
        }
    }

    private static @Nullable ClassLoader loader(String plugin) {
        Plugin running = Bukkit.getPluginManager().getPlugin(plugin);
        return running == null || !running.isEnabled()
                ? null
                : running.getClass().getClassLoader();
    }

    private static @Nullable UUID known(String name) {
        OfflinePlayer player = Bukkit.getOfflinePlayerIfCached(name);
        return player == null ? null : player.getUniqueId();
    }

    @Override
    public String plugin() {
        return plugin;
    }

    /** Null: a list is its server's own. */
    @Override
    public @Nullable String store() {
        return null;
    }

    /** An entry as the list has it: only copied on the server's thread. */
    private record Entry(
            UUID player, @Nullable String name, Date start, @Nullable Date end, @Nullable String reason, @Nullable String by) {}

    @Override
    protected List<ReportedBan> running() throws Exception {
        CompletableFuture<List<Entry>> read = new CompletableFuture<>();
        CultAPI.INSTANCE.getScheduler().getGlobalRegionScheduler().run(CultAPI.INSTANCE.getGrimPlugin(), () -> {
            try {
                read.complete(list());
            } catch (RuntimeException | LinkageError failure) {
                read.completeExceptionally(failure);
            }
        });
        String server = CloudService.ownServerName();
        List<ReportedBan> bans = new ArrayList<>();
        for (Entry entry : read.get(30, TimeUnit.SECONDS)) {
            String by = entry.by();
            bans.add(ReportedBan.listed(
                    entry.player(),
                    entry.name(),
                    entry.start().getTime(),
                    entry.end() == null ? null : entry.end().getTime(),
                    entry.reason(),
                    by == null || NOBODY.contains(by.toLowerCase(Locale.ROOT)) ? null : by,
                    server));
        }
        return bans;
    }

    private static List<Entry> list() {
        List<Entry> bans = new ArrayList<>();
        Set<BanEntry<? super PlayerProfile>> entries =
                Bukkit.getBanList(BanListType.PROFILE).getEntries();
        for (BanEntry<? super PlayerProfile> entry : entries) {
            if (!(entry.getBanTarget() instanceof PlayerProfile profile) || profile.getId() == null) continue;
            bans.add(new Entry(
                    profile.getId(),
                    profile.getName(),
                    entry.getCreated(),
                    entry.getExpiration(),
                    entry.getReason(),
                    entry.getSource()));
        }
        return bans;
    }
}
