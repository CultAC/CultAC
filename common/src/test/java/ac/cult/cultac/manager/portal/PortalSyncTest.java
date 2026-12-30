package ac.cult.cultac.manager.portal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.intake.v3.Intake;
import ac.cult.cultac.cloud.intake.v3.PortalRole;
import ac.cult.cultac.cloud.intake.v3.TeamRole;
import ac.cult.cultac.cloud.transport.TeamSocket;
import ac.cult.cultac.cloud.wire.IntakeWire;
import ac.cult.cultac.manager.portal.PortalSync.Offline;
import ac.cult.cultac.manager.portal.PortalSync.OfflineLookup;
import ac.cult.cultac.manager.portal.PortalSync.Online;
import ac.cult.cultac.manager.portal.PortalSync.Role;
import ac.cult.cultac.manager.portal.PortalSync.Terms;
import com.google.protobuf.InvalidProtocolBufferException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

class PortalSyncTest {
    private long now = 1_000_000L;
    private final Map<UUID, Online> online = new HashMap<>();
    private final Map<UUID, Offline> stored = new HashMap<>();
    private final List<UUID> lookedUp = new ArrayList<>();
    private @Nullable OfflineLookup lookup;
    private final List<String> info = new ArrayList<>();
    private final List<Terms> checked = new ArrayList<>();

    private final PortalSync sync = new PortalSync(
            new PortalSync.Players() {
                @Override
                public boolean isOnline(UUID uuid) {
                    return online.containsKey(uuid);
                }

                @Override
                public Online check(UUID uuid, Terms terms) {
                    checked.add(terms);
                    return online.get(uuid);
                }
            },
            () -> now,
            () -> lookup,
            info::add,
            line -> {});

    private static final class FakeSocket implements TeamSocket {
        final String id;
        final List<List<TeamRole>> sent = new ArrayList<>();
        boolean takes = true;

        @Nullable
        Runnable onSend;

        FakeSocket(String id) {
            this.id = id;
        }

        @Override
        public boolean send(byte[] record) {
            if (onSend != null) onSend.run();
            if (!takes) return false;
            try {
                sent.add(Intake.parseFrom(record).getMessages(0).getTeam().getPlayersList());
            } catch (InvalidProtocolBufferException e) {
                throw new AssertionError(e);
            }
            return true;
        }

        @Override
        public String serverId() {
            return id;
        }

        List<UUID> players(int message) {
            return sent.get(message).stream()
                    .map(role -> IntakeWire.uuid(role.getPlayer()))
                    .toList();
        }
    }

    private final FakeSocket a = new FakeSocket("proxy.a");
    private final FakeSocket b = new FakeSocket("proxy.b");

    private static TeamSocket.State state(boolean enabled) {
        return new TeamSocket.State(enabled, List.of(), 0);
    }

    private static UUID v4(int n) {
        return UUID.fromString(String.format("00000000-0000-4000-8000-%012d", n));
    }

    private UUID join(int n, @Nullable Role role) {
        UUID uuid = v4(n);
        online.put(uuid, new Online("Player" + n, role, Set.of()));
        sync.checkJoined(uuid);
        return uuid;
    }

    private void useLookup() {
        lookup = (uuid, terms) -> {
            lookedUp.add(uuid);
            return CompletableFuture.completedFuture(stored.get(uuid));
        };
    }

    @Test
    void nothingIsSentWithoutASocketThatAnsweredTeam() {
        join(1, Role.ADMIN);
        sync.opened(a, null);
        sync.tick();

        assertTrue(a.sent.isEmpty());
        assertEquals(List.of("Team sync: the cloud does not take it from this key"), info);
    }

    @Test
    void aLostRoleIsReportedAsNoneAfterAResync() {
        sync.opened(a, true);
        UUID admin = join(1, Role.ADMIN);
        sync.tick();
        sync.closed(a);
        online.put(admin, new Online("Player1", null, Set.of()));

        sync.opened(b, true);
        sync.tick();

        assertEquals(PortalRole.PORTAL_ROLE_NONE, b.sent.get(0).get(0).getRole());
    }

    @Test
    void aQueuedDemotionDroppedWhileOffIsSentWhenSyncComesBack() {
        sync.opened(a, true);
        UUID demoted = join(1, Role.MODERATOR);
        sync.tick();
        online.put(demoted, new Online("Player1", null, Set.of()));
        sync.permissionsChanged(demoted);
        a.takes = false;
        a.onSend = () -> sync.state(a, state(false));
        sync.tick();

        a.takes = true;
        a.onSend = null;
        sync.state(a, state(true));
        sync.tick();

        assertEquals(List.of(demoted), a.players(1));
        assertEquals(PortalRole.PORTAL_ROLE_NONE, a.sent.get(1).get(0).getRole());
    }

    @Test
    void aResyncTheFullQueueTurnedAwayIsSentOnceThereIsRoom() {
        sync.opened(a, true);
        sync.opened(b, true);
        UUID staff = join(0, Role.MODERATOR);
        sync.tick();
        for (int n = 1; n <= PortalSync.MAX_QUEUED; n++) join(n, Role.VIEWER);
        sync.closed(a);
        for (int i = 0; i < 10; i++) sync.tick();

        boolean resent = false;
        for (int i = 0; i < b.sent.size(); i++) resent |= b.players(i).contains(staff);
        assertTrue(resent);
    }

    @Test
    void aBatchTheSocketRefusedIsQueuedAgain() {
        sync.opened(a, true);
        UUID admin = join(1, Role.ADMIN);
        a.takes = false;
        sync.tick();
        a.takes = true;
        sync.tick();

        assertEquals(List.of(admin), a.players(0));
    }

    @Test
    void aSweepReportsStoredRolesOfPlayersNotOnline() {
        useLookup();
        sync.opened(a, true);
        UUID here = join(1, Role.ADMIN);
        UUID away = v4(2);
        UUID unnamed = v4(3);
        stored.put(away, new Offline("Away", null, Set.of()));
        stored.put(unnamed, new Offline("not a name!", Role.VIEWER, Set.of()));
        UUID notV4 = UUID.fromString("00000000-0000-3000-8000-000000000004");

        sync.sweep(a, List.of(here, away, unnamed, notV4));
        sync.tick();

        assertEquals(List.of(away, unnamed), lookedUp);
        List<TeamRole> roles = a.sent.get(0);
        assertEquals(3, roles.size());
        TeamRole awayRole = roles.get(1);
        assertTrue(awayRole.getOffline());
        assertEquals("Away", awayRole.getName());
        assertEquals(PortalRole.PORTAL_ROLE_NONE, awayRole.getRole());
        TeamRole unnamedRole = roles.get(2);
        assertFalse(unnamedRole.hasName());
        assertEquals(PortalRole.PORTAL_ROLE_VIEWER, unnamedRole.getRole());
    }

    private static TeamSocket.State own(int revision, String... nodes) {
        return new TeamSocket.State(true, List.of(nodes), revision);
    }

    @Test
    void newTermsReportEveryWatchedPlayerAgainAndTheSameOnesNobody() {
        sync.opened(a, true);
        sync.state(a, own(1, "helper"));
        UUID helper = v4(1);
        online.put(helper, new Online("Helper", null, Set.of("helper")));
        sync.checkJoined(helper);
        UUID nobody = join(2, null);
        sync.tick();
        assertEquals(List.of(helper), a.players(0));

        sync.state(a, own(1, "helper"));
        sync.tick();
        assertEquals(1, a.sent.size());

        online.put(nobody, new Online("Player2", null, Set.of("trial")));
        sync.state(a, own(2, "helper", "trial"));
        sync.tick();
        assertEquals(Set.of(helper, nobody), new HashSet<>(a.players(1)));
    }

    @Test
    void whatWasQueuedUnderOldTermsIsNotSentUnderNewOnes() {
        sync.opened(a, true);
        sync.state(a, own(1, "helper"));
        UUID helper = v4(1);
        online.put(helper, new Online("Helper", null, Set.of("helper")));
        sync.checkJoined(helper);

        online.put(helper, new Online("Helper", null, Set.of()));
        sync.state(a, own(2, "trial"));
        sync.tick();

        assertEquals(1, a.sent.size());
        assertEquals(List.of(), a.sent.get(0).get(0).getHeldList().stream().toList());
    }

    @Test
    void heldNodesAreEveryOneThePlayerHas() {
        Terms terms = new Terms(List.of("coowner", "trial"), 1);
        assertEquals(
                Set.of("viewer", "coowner"),
                terms.held(Set.of("cult.portal.viewer", "cult.portal.coowner", "cult.alerts")::contains));
        assertEquals(Set.of("admin"), Terms.NONE.held("cult.portal.admin"::equals));
    }
}
