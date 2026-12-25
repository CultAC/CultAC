package ac.cult.cultac.cloud.bans.reports;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/** AdvancedBan, through its {@code PunishmentManager}. It tells neither past bans nor who lifted one. */
public final class AdvancedBanSource extends RunningSource {
    private static final String PACKAGE = "me.leoko.advancedban.";

    private final Class<?> manager;
    private final Method punishments;
    private final Object running;
    private final Class<?> punishment;

    public AdvancedBanSource(ClassLoader plugin, @Nullable Path kept) throws Exception {
        super(kept);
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
            // A ban of an address has the address for its uuid.
            UUID player = uuid((String) Reflect.call(punishment, row, "getUuid"));
            if (player == null || !type(row).endsWith("BAN")) continue;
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
