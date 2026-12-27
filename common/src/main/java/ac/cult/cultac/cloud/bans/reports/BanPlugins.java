package ac.cult.cultac.cloud.bans.reports;

import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

/** The ban plugin this server runs: the same source while the same plugin does. Not for the server's threads. */
public final class BanPlugins implements Supplier<@Nullable BanSource> {
    private interface Opener {
        BanSource open(ClassLoader plugin, Path kept, Function<String, @Nullable UUID> players) throws Exception;
    }

    private enum Known {
        LITE_BANS("LiteBans", (plugin, kept, players) -> LiteBansSource.of(plugin)),
        LIBERTY_BANS("LibertyBans", (plugin, kept, players) -> new LibertyBansSource(plugin, kept)),
        ADVANCED_BAN("AdvancedBan", AdvancedBanSource::new);

        private final String name;
        private final Opener opener;

        Known(String name, Opener opener) {
            this.name = name;
            this.opener = opener;
        }
    }

    private final Function<String, @Nullable ClassLoader> running;
    private final Function<String, @Nullable UUID> players;
    private final Supplier<Path> folder;
    private final Supplier<@Nullable BanSource> otherwise;

    private @Nullable ClassLoader from;
    private @Nullable BanSource source;

    /**
     * {@code running} answers a plugin's class loader by the plugin's name, null while it does not run; {@code players}
     * who a name is, null for one the server does not know; {@code folder} holds what is remembered over a restart; {@code otherwise} is asked when no known plugin runs.
     */
    public BanPlugins(
            Function<String, @Nullable ClassLoader> running,
            Function<String, @Nullable UUID> players,
            Supplier<Path> folder,
            Supplier<@Nullable BanSource> otherwise) {
        this.running = running;
        this.players = players;
        this.folder = folder;
        this.otherwise = otherwise;
    }

    /** Where the bans reported of {@code plugin} are remembered. */
    public static Path kept(Path folder, String plugin) {
        return folder.resolve("reported-bans-" + plugin.toLowerCase(Locale.ROOT) + ".json");
    }

    @Override
    public synchronized @Nullable BanSource get() {
        for (Known known : Known.values()) {
            ClassLoader plugin = running.apply(known.name);
            if (plugin == null) continue;
            if (plugin != from) {
                try {
                    source = known.opener.open(plugin, kept(folder.get(), known.name), players);
                } catch (Exception | LinkageError failure) {
                    throw new IllegalStateException(known.name + " can't be read", failure);
                }
                from = plugin;
            }
            return source;
        }
        from = null;
        source = null;
        return otherwise.get();
    }
}
