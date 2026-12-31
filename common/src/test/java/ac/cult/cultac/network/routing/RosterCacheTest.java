package ac.cult.cultac.network.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import ac.cult.cultac.network.NetworkPlayer;
import ac.cult.cultac.network.routing.NetworkPlatform.OnlinePlayer;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

class RosterCacheTest {
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final OnlinePlayer ALICE_ONLINE = new OnlinePlayer(ALICE, "Alice", "lobby");
    private static final OnlinePlayer BOB_ONLINE = new OnlinePlayer(BOB, "Bob", null);

    private final RosterCache cache = new RosterCache();

    private static JsonObject full(List<OnlinePlayer> players, Long order) {
        return ordered(RosterCache.body(players, true, List.of(), Set.of(), "n"), order);
    }

    private static JsonObject delta(List<OnlinePlayer> players, List<UUID> left, Long order) {
        return ordered(RosterCache.body(players, false, left, Set.of(), "n"), order);
    }

    private static JsonObject ordered(JsonObject body, Long order) {
        if (order != null) body.addProperty(RosterCache.ORDER, order);
        return body;
    }

    private List<String> names(long now) {
        return cache.players(now).stream().map(NetworkPlayer::name).sorted().toList();
    }

    private @Nullable String brand(UUID uuid, long now) {
        return cache.players(now).stream()
                .filter(player -> player.uuid().equals(uuid))
                .findFirst()
                .orElseThrow()
                .brand();
    }

    private @Nullable String shown(UUID uuid) {
        return cache.players(0).stream()
                .filter(player -> player.uuid().equals(uuid))
                .findFirst()
                .orElseThrow()
                .shown();
    }

    @Test
    void shownNamesRoundTripAndABodyWithoutThemLeavesThemUnknown() {
        JsonObject body = full(
                List.of(
                        new OnlinePlayer(ALICE, "Alice", "lobby", null, "Nick"),
                        new OnlinePlayer(BOB, "Bob", null, null, "BOB")),
                1L);
        assertEquals(1, body.getAsJsonObject("shown").size());
        cache.apply("p3", body, 0);
        assertEquals("Nick", shown(ALICE));
        assertNull(shown(BOB));

        JsonObject older = full(List.of(new OnlinePlayer(ALICE, "Alice", "lobby", null, "Nick")), 2L);
        older.remove("shown");
        cache.apply("p3", older, 0);
        assertEquals(List.of("Alice"), names(0));
        assertNull(shown(ALICE));
    }

    @Test
    void anOlderBuildsBodyParsesAsBeforeAndTheInstanceFieldsRoundTrip() {
        cache.apply("old", full(List.of(ALICE_ONLINE), 1L), 0);
        assertEquals(List.of("Alice"), names(0));
        assertEquals(List.of(new RosterCache.Instance("old", null, null, null, true)), cache.instances(0));

        RosterCache.State state =
                new RosterCache.State(false, true, List.of("simulation"), 3, 2, 1, List.of("BRG_1", "lobby"));
        JsonObject body = full(List.of(BOB_ONLINE), 1L);
        body.addProperty(RosterCache.ROLE, RosterCache.PROXY);
        body.addProperty(RosterCache.BUILD, "b310@0123456789ab");
        JsonObject json = state.toJson();
        json.getAsJsonArray("backends").add("not a name");
        JsonArray pins = new JsonArray();
        pins.add("AN_OLDER_BUILDS_FIELD");
        json.add("pins", pins);
        body.add(RosterCache.STATE, json);
        cache.apply("p3", body, 0);
        cache.apply("p3", delta(List.of(), List.of(BOB), 2L), 0);

        assertEquals(List.of("Alice"), names(0));
        assertEquals(
                new RosterCache.Instance("p3", RosterCache.PROXY, "b310@0123456789ab", state, false),
                cache.instances(0).get(1));
    }

    @Test
    void aRosterMessageNotAfterTheLastFromItsInstanceIsDropped() {
        cache.apply("p3", full(List.of(BOB_ONLINE), 2L), 0);
        cache.apply("p3", full(List.of(), 1L), 0);
        assertEquals(List.of("Bob"), names(0));
        cache.apply("p3", delta(List.of(), List.of(BOB), 2L), 0);
        assertEquals(List.of("Bob"), names(0));
        cache.apply("p3", delta(List.of(ALICE_ONLINE), List.of(), 3L), 0);
        assertEquals(List.of("Alice", "Bob"), names(0));
    }

    @Test
    void aDroppedRosterMessageDoesNotCountAsHeard() {
        cache.apply("p3", full(List.of(BOB_ONLINE), 2L), 0);
        cache.apply("p3", full(List.of(BOB_ONLINE), 1L), 40_000);
        assertEquals(0, cache.heardAt("p3", 40_000));
        assertEquals(List.of(), names(RosterCache.EXPIRY_MILLIS + 1));
    }

    @Test
    void aRosterWithOnlyTheVerboseFlagCoversEveryServer() {
        JsonObject body = RosterCache.body(List.of(), true, List.of(), Set.of("pvp"), "n");
        body.remove("verbose-servers");
        cache.apply("p3", body, 0);
        assertEquals(Set.of(NetworkService.EVERY_SERVER), cache.verbose(0));

        body.addProperty("verbose", false);
        cache.apply("p3", body, 1);
        assertEquals(Set.of(), cache.verbose(1));
    }
}
