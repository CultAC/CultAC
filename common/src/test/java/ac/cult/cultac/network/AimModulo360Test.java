package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.aim.AimModulo360;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import org.junit.jupiter.api.Test;

/**
 * Entity#turn adds the mouse to the yaw without a limit and MouseHandler#handleAccumulatedMovement turns once a frame,
 * so a hand can turn most of a full turn within one client tick. A yaw wrapped into one turn snaps back by a full turn
 * in the middle of a turn that carries on; a hand that swings the other way does not go on with the turn it swung
 * against on the very next tick.
 */
class AimModulo360Test {
    @Test
    void aSnapAgainstATurnThatCarriesOnFlags() throws Exception {
        try (var f = fixture()) {
            looks(f, 170.0f, 178.0f, -174.0f);
            assertEquals(0, violations(f));
            look(f, -166.0f);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void aSnapAgainstATurnTheOtherWayThatCarriesOnFlags() throws Exception {
        try (var f = fixture()) {
            looks(f, -170.0f, -178.0f, 174.0f, 166.0f);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void aSnapBackToZeroAgainstATurnThatCarriesOnFlags() throws Exception {
        try (var f = fixture()) {
            looks(f, 340.0f, 350.0f, 359.0f, 1.0f, 9.0f);
            assertEquals(1, violations(f));
        }
    }

    /** LocalPlayer#sendPosition sends no rotation on the ticks before the swing, so no turn leads into it. */
    @Test
    void aSwingFromRestIsNoSnap() throws Exception {
        try (var f = fixture()) {
            look(f, 10.0f);
            f.tickEnd();
            f.tickEnd();
            looks(f, 340.0f, 335.0f);
            assertEquals(0, violations(f));
        }
    }

    @Test
    void aSwingThatGoesOnTheWayItTurnedIsNoSnap() throws Exception {
        try (var f = fixture()) {
            looks(f, 10.0f, 20.0f, 350.0f, 355.0f);
            assertEquals(0, violations(f));
        }
    }

    /** The turn after the swing goes on with the swing, not with the turn before it. */
    @Test
    void aSwingBackThatCarriesOnIsNoSnap() throws Exception {
        try (var f = fixture()) {
            looks(f, 100.0f, 105.0f, -230.0f, -235.0f);
            assertEquals(0, violations(f));
        }
    }

    /** A mouse shaken left and right: each swing starts on the tick before it and the next starts on the tick after. */
    @Test
    void aShakenMouseIsNoSnap() throws Exception {
        try (var f = fixture()) {
            looks(f, 100.0f, 95.0f, -240.0f, -235.0f, 100.0f, 95.0f, -240.0f, -235.0f, 100.0f, 95.0f);
            assertEquals(0, violations(f));
        }
    }

    @Test
    void aSnapATickAfterTheTurnEndedIsNoSnap() throws Exception {
        try (var f = fixture()) {
            looks(f, 170.0f, 178.0f);
            f.tickEnd();
            looks(f, -174.0f, -166.0f);
            assertEquals(0, violations(f));
        }
    }

    @Test
    void aTurnResumedATickAfterTheSnapIsNoSnap() throws Exception {
        try (var f = fixture()) {
            looks(f, 170.0f, 178.0f, -174.0f);
            f.tickEnd();
            look(f, -166.0f);
            assertEquals(0, violations(f));
        }
    }

    private static JavaTickFixture fixture() throws Exception {
        var f = new JavaTickFixture();
        Check check = f.player.checkManager.getCheck(AimModulo360.class);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        f.tickEnd();
        return f;
    }

    private static void looks(JavaTickFixture f, float... yaws) {
        for (float yaw : yaws) look(f, yaw);
    }

    /** One client tick whose sendPosition sends only a Rot. */
    private static void look(JavaTickFixture f, float yaw) {
        var rot = new ServerboundMovePlayer(0, 0, 0, yaw, 0.0f, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.tickEnd();
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(AimModulo360.class).getViolations();
    }
}
