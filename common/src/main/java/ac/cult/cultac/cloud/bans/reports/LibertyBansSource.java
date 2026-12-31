package ac.cult.cultac.cloud.bans.reports;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/** LibertyBans, through its API. It does not tell who lifted a ban. */
public final class LibertyBansSource extends RunningSource {
    private static final String API = "space.arim.libertybans.api.";
    private static final int WAIT_SECONDS = 60;
    /** What a scope of one server or category prints itself as. */
    private static final Pattern SCOPE = Pattern.compile("(?:server|category)=([^,\\]]+)");

    private final ClassLoader plugin;
    private final Class<?> punishment;
    private final Class<?> scopes;
    private final Class<?> users;
    private final Object api;
    /** Staff names by uuid, "" for one LibertyBans does not know. */
    private final Map<UUID, String> names = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, String> eldest) {
            return size() > 2_000;
        }
    };

    public LibertyBansSource(ClassLoader plugin, @Nullable Path kept) throws Exception {
        super(kept);
        this.plugin = plugin;
        punishment = type("punish.Punishment");
        scopes = type("scope.ScopeManager");
        users = type("user.UserResolver");
        Object omnibus = Reflect.call(Class.forName("space.arim.omnibus.OmnibusProvider", true, plugin), "getOmnibus");
        Object registry = Reflect.call(Class.forName("space.arim.omnibus.Omnibus", true, plugin), omnibus, "getRegistry");
        api = ((Optional<?>) Reflect.call(
                        Class.forName("space.arim.omnibus.registry.Registry", true, plugin),
                        registry,
                        "getProvider",
                        Class.class,
                        type("LibertyBans")))
                .orElseThrow(() -> new IllegalStateException("LibertyBans has not started"));
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(API + name, true, plugin);
    }

    @Override
    public String plugin() {
        return "LibertyBans";
    }

    private Object part(String getter) throws Exception {
        return Reflect.call(type("LibertyBans"), api, getter);
    }

    private static Object done(Object stage) throws Exception {
        return ((CompletionStage<?>) stage).toCompletableFuture().get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    protected List<ReportedBan> running() throws Exception {
        Class<?> builderType = type("select.SelectionOrderBuilder");
        Class<?> kinds = type("PunishmentType");
        Object builder = Reflect.call(type("select.PunishmentSelector"), part("getSelector"), "selectionBuilder");
        builder = Reflect.call(builderType, builder, "type", kinds, kinds.getField("BAN").get(null));
        Object selection = Reflect.call(builderType, builder, "build");
        List<?> rows = (List<?>) done(Reflect.call(type("select.SelectionOrder"), selection, "getAllSpecificPunishments"));
        Object everywhere = Reflect.call(scopes, part("getScopeManager"), "globalScope");
        List<ReportedBan> bans = new ArrayList<>(rows.size());
        for (Object row : rows) {
            // An address ban has no player.
            UUID player = uuid(Reflect.call(punishment, row, "getVictim"), "PlayerVictim", "CompositeVictim");
            if (player == null) continue;
            long start = ((Instant) Reflect.call(punishment, row, "getStartDate")).toEpochMilli();
            boolean permanent = (Boolean) Reflect.call(punishment, row, "isPermanent");
            Object scope = Reflect.call(punishment, row, "getScope");
            bans.add(new ReportedBan(
                    "libertybans-" + Reflect.call(punishment, row, "getIdentifier") + "-" + start,
                    player,
                    null,
                    start,
                    permanent ? null : ((Instant) Reflect.call(punishment, row, "getEndDate")).toEpochMilli(),
                    (String) Reflect.call(punishment, row, "getReason"),
                    staff(Reflect.call(punishment, row, "getOperator")),
                    scope.equals(everywhere) ? null : scope(scope.toString())));
        }
        return bans;
    }

    static String scope(String printed) {
        Matcher named = SCOPE.matcher(printed);
        return named.find() ? named.group(1) : "one-server";
    }

    private @Nullable UUID uuid(Object holder, String... types) throws Exception {
        for (String name : types) {
            Class<?> type = type(name);
            if (type.isInstance(holder)) return (UUID) Reflect.call(type, holder, "getUUID");
        }
        return null;
    }

    private @Nullable String staff(Object operator) throws Exception {
        UUID player = uuid(operator, "PlayerOperator");
        if (player == null) return null;
        String name = names.get(player);
        if (name == null) {
            Object found = done(Reflect.call(users, part("getUserResolver"), "lookupName", UUID.class, player));
            name = (String) ((Optional<?>) found).orElse(null);
            names.put(player, name == null ? "" : name);
        }
        return name == null || name.isEmpty() ? player.toString() : name;
    }
}
