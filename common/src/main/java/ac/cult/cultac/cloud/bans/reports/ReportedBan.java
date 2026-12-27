package ac.cult.cultac.cloud.bans.reports;

import com.google.gson.JsonObject;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * A ban of the network's own ban plugin, as {@code POST /api/v1/bans} takes it: {@code start} and {@code end} are epoch
 * millis, a null {@code player} one this server can't name, a null {@code end} permanent, a null {@code staff} automatic and a null {@code server} every server.
 */
public record ReportedBan(
        String id,
        @Nullable UUID player,
        @Nullable String name,
        long start,
        @Nullable Long end,
        @Nullable String reason,
        @Nullable String staff,
        @Nullable String server) {
    /** The longest a ban with an end may last; a longer one is as good as permanent, and the service takes none. */
    private static final long LONGEST_SECONDS = 36_500L * 86_400;
    /** Longer text is cut by the service; what is cut here only keeps a batch small. */
    private static final int MAX_TEXT = 500;

    private static final Pattern UNPRINTABLE = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]+");
    private static final Pattern NOT_IN_SERVER = Pattern.compile("[^A-Za-z0-9._-]+");

    public ReportedBan {
        name = text(name);
        reason = text(reason);
        staff = text(staff);
        server = server == null ? null : text(NOT_IN_SERVER.matcher(server).replaceAll("-"));
        if (server != null && server.length() > 128) server = server.substring(0, 128);
    }

    /**
     * A ban on the ban list of {@code server} itself, which holds there alone. Its times count in whole seconds, all
     * the list's file keeps, so it is the same ban after a restart. Two servers with a copy of one list each have their
     * own ban by it: its id names the server too.
     */
    public static ReportedBan listed(
            UUID player,
            @Nullable String name,
            long start,
            @Nullable Long end,
            @Nullable String reason,
            @Nullable String staff,
            @Nullable String server) {
        long second = start / 1000 * 1000;
        return new ReportedBan(
                "vanilla-" + RunningSource.hash(server + "/" + player + "/" + second),
                player,
                name,
                second,
                end == null ? null : Long.valueOf(end / 1000 * 1000),
                reason,
                staff,
                server);
    }

    static @Nullable String text(@Nullable String value) {
        if (value == null) return null;
        String line = UNPRINTABLE.matcher(value).replaceAll(" ").strip();
        if (line.length() > MAX_TEXT) line = line.substring(0, MAX_TEXT);
        return line.isEmpty() ? null : line;
    }

    boolean over(long now) {
        return end != null && end <= now;
    }

    JsonObject json() {
        JsonObject ban = new JsonObject();
        ban.addProperty("id", id);
        ban.addProperty("player", player.toString());
        ban.addProperty("start", start);
        long seconds = end == null ? 0 : Math.max(1, Math.ceilDiv(end - start, 1000));
        if (end == null || seconds > LONGEST_SECONDS) {
            ban.addProperty("duration", "permanent");
        } else {
            ban.addProperty("duration", seconds);
        }
        if (name != null) ban.addProperty("name", name);
        if (reason != null) ban.addProperty("reason", reason);
        if (staff != null) ban.addProperty("staff", staff);
        if (server != null) ban.addProperty("server", server);
        return ban;
    }
}
