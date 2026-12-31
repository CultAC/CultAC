package ac.cult.cultac.cloud.bans.reports;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.jetbrains.annotations.Nullable;

/** AdvancedBan, through its {@code PunishmentManager}. It tells neither past bans nor who lifted one. */
public final class AdvancedBanSource extends RunningSource {
    private static final String PACKAGE = "me.leoko.advancedban.";

    private static final Set<String> PLAYER_BANS = Set.of("BAN", "TEMP_BAN");

    private final Function<String, @Nullable UUID> players;
    private final Class<?> manager;
    private final Method punishments;
    private final Object running;
    private final Class<?> punishment;

    /** {@code players} answers who a name is, null for one this server does not know. */
    public AdvancedBanSource(ClassLoader plugin, @Nullable Path kept, Function<String, @Nullable UUID> players)
            throws Exception {
        super(kept);
        this.players = players;
        manager = Class.forName(PACKAGE + "manager.PunishmentManager", true, plugin);
        punishment = Class.forName(PACKAGE + "utils.Punishment", true, plugin);
        Class<?> query = Class.forName(PACKAGE + "utils.SQLQuery", true, plugin);
        punishments = manager.getMethod("getPunishments", query, Object[].class);
        running = query.getField("SELECT_ALL_PUNISHMENTS").get(null);
    }

    @Override
    public String plugin() {
        return "AdvancedBan";
    }

    @Override
    protected List<ReportedBan> running() throws Exception {
        List<ReportedBan> bans = new ArrayList<>();
        Object rows = Reflect.invoke(punishments, Reflect.call(manager, "get"), running, new Object[0]);
        for (Object row : (List<?>) rows) {
            if (!PLAYER_BANS.contains(type(row))) continue;
            // Where the server is in offline mode, as behind a proxy, the uuid is the name in lower case.
            String named = (String) Reflect.call(punishment, row, "getUuid");
            UUID player = uuid(named);
            if (player == null && named != null) player = players.apply(named);
            long start = (Long) Reflect.call(punishment, row, "getStart");
            long end = (Long) Reflect.call(punishment, row, "getEnd");
            bans.add(new ReportedBan(
                    "advancedban-" + Reflect.call(punishment, row, "getId") + "-" + start,
                    player,
                    (String) Reflect.call(punishment, row, "getName"),
                    start,
                    end > 0 ? end : null,
                    (String) Reflect.call(punishment, row, "getReason"),
                    (String) Reflect.call(punishment, row, "getOperator"),
                    null));
        }
        return bans;
    }

    private String type(Object row) throws Exception {
        return ((Enum<?>) Reflect.call(punishment, row, "getType")).name();
    }

    /** A uuid with or without its dashes; null for anything else. */
    static @Nullable UUID uuid(@Nullable String text) {
        if (text == null) return null;
        String hex = text.replace("-", "");
        if (!hex.matches("[0-9a-fA-F]{32}")) return null;
        return new UUID(Long.parseUnsignedLong(hex.substring(0, 16), 16), Long.parseUnsignedLong(hex.substring(16), 16));
    }
}
