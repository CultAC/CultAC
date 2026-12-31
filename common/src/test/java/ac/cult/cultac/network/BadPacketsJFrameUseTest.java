package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A use_item sent on a frame between two client ticks carries that frame's camera rotation, which lies on the mouse
 * path from the rotation the client held to the next tick's rotation. A rotation off that path still flags.
 */
class BadPacketsJFrameUseTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);

    // A pitch held at -90 while the yaw turns back
    private static final float HELD_YAW = 228.63352966308594f;
    private static final float TURNED_YAW = 228.48196411132812f;
    private static final float UP = -90.0f;

    // Both axes turn
    private static final float FROM_YAW = -537.1732788085938f;
    private static final float FROM_PITCH = 5.200279712677002f;
    private static final float TO_YAW = -533.34765625f;
    private static final float TO_PITCH = 0.7171845436096191f;

    // A frame use at the held rotation, then a use within the tick at the tick's rotation
    private static final float HELD_THEN_YAW = 2260.314208984375f;
    private static final float HELD_THEN_PITCH = 78.93047332763672f;
    private static final float TICK_YAW = 2254.647216796875f;
    private static final float TICK_PITCH = 77.0855941772461f;

    // Uses within the tick whose yaw is whole turns from the tick's
    private static final float WRAPPED_USE_YAW = -1000.7769775390625f;
    private static final float WRAPPED_TICK_YAW = -8200.77734375f;
    private static final float WRAPPED_PITCH = -15.41667366027832f;
    private static final float ACROSS_USE_YAW = -180.76539611816406f;
    private static final float ACROSS_LAST_YAW = 180.22900390625f;
    private static final float ACROSS_LAST_PITCH = -25.123661041259766f;
    private static final float ACROSS_TICK_YAW = 179.234619140625f;
    private static final float ACROSS_PITCH = -21.50767707824707f;

    // Two key uses of a frame between ticks that turn, with no ping in flight
    private static final float NILT_FROM_YAW = 1.6323601f;
    private static final float NILT_USE_YAW = 1.7144341f;
    private static final float NILT_TO_YAW = 4.6501746f;

    // A frame use whose yaw the mouse carried past the tick's and turned back from
    private static final float PAST_FROM_YAW = 1305.0224609375f;
    private static final float PAST_FROM_PITCH = 1.2000237703323364f;
    private static final float PAST_USE_YAW = 1325.0224609375f;
    private static final float PAST_USE_PITCH = 85.0f;
    private static final float PAST_TO_YAW = 1323.522216796875f;
    private static final float PAST_TO_PITCH = 85.45000457763672f;

    // A frame use whose pitch left a held -90 and came back before the tick
    private static final float STILL_YAW = 715.0f;
    private static final float STILL_USE_PITCH = -89.9000015258789f;

    // A use at the held rotation sent within the tick that turns
    private static final float IN_TICK_FROM_YAW = 2766.041259765625f;
    private static final float IN_TICK_FROM_PITCH = 4.55648136138916f;
    private static final float IN_TICK_TO_YAW = 2752.05712890625f;
    private static final float IN_TICK_TO_PITCH = 20.706846237182617f;

    @Test
    void aUseAtTheHeldRotationBeforeTheTickTurnsIsOnThePath() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, HELD_YAW, UP);

            t.useItem(HELD_YAW, UP);
            t.pong();
            t.posRot(TURNED_YAW, UP);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aUseAtTheHeldRotationAfterAPositionOnlyTickIsOnThePath() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, FROM_YAW, FROM_PITCH);
            t.pos();
            f.tickEnd();

            t.useItem(FROM_YAW, FROM_PITCH);
            t.pong();
            t.posRot(TO_YAW, TO_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void usesOnTwoFramesOfOneTickAreOnThePath() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, FROM_YAW, FROM_PITCH);

            t.useItem(-536.0f, 4.0f);
            t.pong();
            t.useItem(-534.0f, 1.5f);
            t.pong();
            t.posRot(TO_YAW, TO_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aPotThrownStraightDownWhileTheTicksLookAheadFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, FROM_YAW, FROM_PITCH);

            t.useItem(FROM_YAW, 90.0f);
            t.pong();
            t.posRot(TO_YAW, TO_PITCH);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aUseTurnedFarPastTheTicksRotationFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, FROM_YAW, FROM_PITCH);

            t.useItem(TO_YAW + 10.0f, TO_PITCH);
            t.pong();
            t.posRot(TO_YAW, TO_PITCH);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aSilentRotationTheTickTurnsBackFromFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, HELD_YAW, UP);

            t.useItem(TURNED_YAW, 30.0f);
            t.pong();
            t.posRot(HELD_YAW, UP);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void everyUseOfATickWithOneOffThePathFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, FROM_YAW, FROM_PITCH);

            t.useItem(-536.0f, 4.0f);
            t.useItem(-536.0f, 90.0f);
            t.pong();
            t.posRot(TO_YAW, TO_PITCH);
            f.tickEnd();
            assertEquals(2, t.check.getViolations());
        }
    }

    @Test
    void aUseOffThePathOfATickWithoutMovementFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, HELD_YAW, UP);

            t.useItem(HELD_YAW + 10.0f, UP);
            t.pong();
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aUseAtTheHeldRotationAfterAnotherPacketIsOnThePath() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, IN_TICK_FROM_YAW, IN_TICK_FROM_PITCH);

            t.closeScreen();
            t.useItem(IN_TICK_FROM_YAW, IN_TICK_FROM_PITCH);
            t.posRot(IN_TICK_TO_YAW, IN_TICK_TO_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void useFirstAfterTickEndCaseA() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, IN_TICK_FROM_YAW, IN_TICK_FROM_PITCH);

            t.useItem(IN_TICK_FROM_YAW, IN_TICK_FROM_PITCH);
            t.posRot(IN_TICK_TO_YAW, IN_TICK_TO_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void useFirstAfterTickEndCaseB() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, IN_TICK_FROM_YAW, IN_TICK_FROM_PITCH);

            t.useItem(IN_TICK_FROM_YAW - 2880.0f, IN_TICK_FROM_PITCH);
            t.posRot(IN_TICK_TO_YAW, IN_TICK_TO_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void useFirstAfterTickEndCaseC() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, IN_TICK_FROM_YAW, IN_TICK_FROM_PITCH);

            t.useItem(IN_TICK_FROM_YAW, 90.0f);
            t.posRot(IN_TICK_TO_YAW, IN_TICK_TO_PITCH);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void useFirstAfterTickEndCaseD() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            var t = new Ticks(f, 1868.2166748046875f, 89.55000305175781f);

            t.useItem(1868.2166748046875f, 89.55000305175781f);
            t.pong();
            t.posRot(1874.2166748046875f, 69.45000457763672f);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void useFirstAfterTickEndCaseE() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            var t = new Ticks(f, -87.63442993164062f, 75.76667785644531f);

            t.useItem(-87.63442993164062f, 75.76667785644531f);
            t.posRot(-85.95048522949219f, 39.000606536865234f);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void useFirstAfterTickEndCaseF() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            var t = new Ticks(f, 438.74652099609375f, 89.88490295410156f);

            t.useItem(438.74652099609375f, 89.88490295410156f);
            t.pong();
            t.posRot(442.1993713378906f, 75.49803161621094f);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void frameUseOffThePathCaseA() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            var t = new Ticks(f, HELD_YAW, UP);

            t.useItem(HELD_YAW, 30.0f);
            t.pong();
            t.posRot(TURNED_YAW, -30.0f);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void frameUseOnThePathCaseA() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_1)) {
            var t = new Ticks(f, HELD_YAW, UP);

            t.useItem(HELD_YAW, -60.0f);
            t.pong();
            t.posRot(TURNED_YAW, -30.0f);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseThenAUseOfTheTickAtItsRotationAreBothAccepted() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, HELD_THEN_YAW, HELD_THEN_PITCH);

            t.useItem(HELD_THEN_YAW, HELD_THEN_PITCH);
            t.pong();
            t.useItem(TICK_YAW, TICK_PITCH);
            t.posRot(TICK_YAW, TICK_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseOffThePathFlagsBesideAUseOfTheTickAtItsRotation() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, HELD_THEN_YAW, HELD_THEN_PITCH);

            t.useItem(HELD_THEN_YAW, 90.0f);
            t.pong();
            t.useItem(TICK_YAW, TICK_PITCH);
            t.posRot(TICK_YAW, TICK_PITCH);
            f.tickEnd();
            assertEquals(2, t.check.getViolations());
        }
    }

    @Test
    void aUseWithinTheTickWholeTurnsFromItsYawIsAtItsRotation() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, WRAPPED_TICK_YAW, WRAPPED_PITCH);

            t.useItem(WRAPPED_USE_YAW, WRAPPED_PITCH);
            t.posRot(WRAPPED_TICK_YAW, WRAPPED_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aUseWrappedAcrossTheHalfTurnIsAtTheTicksRotation() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, ACROSS_LAST_YAW, ACROSS_LAST_PITCH);

            t.useItem(ACROSS_USE_YAW, ACROSS_PITCH);
            t.posRot(ACROSS_TICK_YAW, ACROSS_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseWholeTurnsFromThePathIsOnIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, FROM_YAW, FROM_PITCH);

            t.useItem(FROM_YAW + 1080.0f, FROM_PITCH);
            t.pong();
            t.posRot(TO_YAW, TO_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aWholeTurnYawOffTheTicksDirectionFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, WRAPPED_TICK_YAW, WRAPPED_PITCH);

            t.useItem(WRAPPED_USE_YAW + 10.0f, WRAPPED_PITCH);
            t.posRot(WRAPPED_TICK_YAW, WRAPPED_PITCH);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aHugeUseYawGainsNoRoomAroundTheTicksDirection() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, HELD_YAW, UP);

            // 1e9 is 2777777 whole turns and 280 degrees; its float spacing is 64 degrees
            t.useItem(1.0E9f, UP);
            t.posRot(HELD_YAW, UP);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseFacingAwayFromATickWholeTurnsFromTheHeldYawFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, 10.0f, 0.0f);

            t.useItem(190.0f, 0.0f);
            t.pong();
            t.posRot(370.0f, 0.0f);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseOnTheShortArcToATickWholeTurnsAwayIsOnThePath() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, 10.0f, 0.0f);

            t.useItem(12.0f, 0.0f);
            t.pong();
            t.posRot(375.0f, 0.0f);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aHugeTickYawGainsNoRoomAroundItsDirection() throws Exception {
        try (var f = new JavaTickFixture()) {
            // 5.4e8 is 1500000 whole turns; its float spacing is 64 degrees
            var t = new Ticks(f, 5.4E8f, 0.0f);

            t.useItem(30.0f, 0.0f);
            t.posRot(5.4E8f, 0.0f);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseOnThePathOfA12111ClientIsAccepted() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, HELD_YAW, UP);

            t.useItem(HELD_YAW, -60.0f);
            t.pong();
            t.posRot(TURNED_YAW, -30.0f);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseOfAClientWhoseFrameOrderIsUnreadKeepsTheTicksRotation() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            var t = new Ticks(f, HELD_YAW, UP);

            t.useItem(HELD_YAW, -60.0f);
            t.pong();
            t.posRot(TURNED_YAW, -30.0f);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void frameUseWithoutPongCaseA() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, NILT_FROM_YAW, 0.0f);

            t.useItem(Hand.MAIN_HAND, NILT_USE_YAW, 0.0f);
            t.useItem(Hand.OFF_HAND, NILT_USE_YAW, 0.0f);
            t.posRot(NILT_TO_YAW, 0.0f);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void frameUseWithoutPongCaseB() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, NILT_FROM_YAW, 0.0f);

            t.useItem(Hand.MAIN_HAND, NILT_USE_YAW, 0.0f);
            t.useItem(Hand.OFF_HAND, NILT_TO_YAW + 10.0f, 0.0f);
            t.posRot(NILT_TO_YAW, 0.0f);
            f.tickEnd();
            assertEquals(2, t.check.getViolations());
        }
    }

    @Test
    void frameUseWithoutPongCaseC() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, NILT_FROM_YAW, 0.0f);

            t.useItem(NILT_USE_YAW, 30.0f);
            t.posRot(NILT_TO_YAW, 0.0f);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseTheMouseCarriedPastTheTicksRotationIsOnThePath() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, PAST_FROM_YAW, PAST_FROM_PITCH);

            t.useItem(PAST_USE_YAW, PAST_USE_PITCH);
            t.posRot(PAST_TO_YAW, PAST_TO_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseOffAStillRotationAndBackIsOnThePath() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, STILL_YAW, UP);

            t.useItem(STILL_YAW, STILL_USE_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aFrameUseFarPastTheTicksRotationFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, PAST_FROM_YAW, PAST_FROM_PITCH);

            t.useItem(PAST_TO_YAW + 10.0f, PAST_USE_PITCH);
            t.posRot(PAST_TO_YAW, PAST_TO_PITCH);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aFrameUsePastTheTicksRotationOnBothAxesFlagsByTheAimBetweenThem() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, 0.0f, 0.0f);

            t.useItem(22.5f, 22.5f);
            t.posRot(20.0f, 20.0f);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    /** The mouse first turned away from the rotation the next tick sends, then towards it. */
    @ParameterizedTest
    @CsvSource({
        "10, 5, 9.5, 5, 30, 5",
        "10, 5, 10.5, 5, -10, 5",
        "10, 5, 10, 4.5, 10, 25",
        "10, 5, 10, 5.5, 10, -15",
        "10, 5, 9.5, 5.5, 10.25, 5",
        "10, 5, 8.5, 15, 12, 25",
        "179.75, 5, -179.75, 5, 160, 5",
        "-179.75, 5, 179.75, 5, 200, 5",
        "2169.75, 5, 9.5, 5, 2190, 5"
    })
    void aFrameUseTheMouseCarriedBehindTheHeldRotationIsOnThePath(
            float fromYaw, float fromPitch, float useYaw, float usePitch, float toYaw, float toPitch)
            throws Exception {
        assertEquals(0, frameUse(fromYaw, fromPitch, useYaw, usePitch, toYaw, toPitch));
    }

    @ParameterizedTest
    @CsvSource({
        "10, 5, 0, 5, 30, 5",
        "10, 5, 20, 5, -10, 5",
        "10, 5, 10, -5, 10, 25",
        "10, 5, 6.5, 5, 30, 5",
        "10, 5, 7.5, 2.5, 30, 25",
        "10, 5, 7.5, 27.5, 30, 25",
        "179.75, 5, -170.25, 5, 160, 5",
        "2170, 5, 0, 5, 2190, 5"
    })
    void aFrameUseFarBehindTheHeldRotationFlags(
            float fromYaw, float fromPitch, float useYaw, float usePitch, float toYaw, float toPitch)
            throws Exception {
        assertEquals(1, frameUse(fromYaw, fromPitch, useYaw, usePitch, toYaw, toPitch));
    }

    /** The violations of a frame use between a tick that sent the first rotation and one that sends the last. */
    private static double frameUse(
            float fromYaw, float fromPitch, float useYaw, float usePitch, float toYaw, float toPitch)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, fromYaw, fromPitch);
            t.useItem(useYaw, usePitch);
            t.posRot(toYaw, toPitch);
            f.tickEnd();
            return t.check.getViolations();
        }
    }

    @Test
    void aFrameUseFarOffAStillRotationFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, STILL_YAW, UP);

            t.useItem(STILL_YAW, UP + 10.0f);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    private static final class Ticks {
        final JavaTickFixture f;
        final BadPacketsJ check;
        int sequence;

        /** The client stands at START and last sent the given rotation. */
        Ticks(JavaTickFixture f, float yaw, float pitch) {
            this.f = f;
            check = f.player.checkManager.getListener(BadPacketsJ.class);
            f.place(START, Vec3.ZERO);
            posRot(yaw, pitch);
            f.tickEnd();
        }

        void useItem(float yaw, float pitch) {
            useItem(Hand.MAIN_HAND, yaw, pitch);
        }

        void useItem(Hand hand, float yaw, float pitch) {
            var packet = new ServerboundUseItem(hand, ++sequence, yaw, pitch);
            f.listener.onUseItem(f.event(ServerboundPackets.USE_ITEM, packet), f.player, packet);
        }

        /** The client closes a screen on a frame before the tick. */
        void closeScreen() {
            f.event(ServerboundPackets.CONTAINER_CLOSE, new ServerboundContainerClose(0));
        }

        /** A pong answering one of the server's pings. */
        void pong() {
            f.event(ServerboundPackets.PONG, new ServerboundPong(++sequence))
                    .setAcceptedTransactionResponse(true);
        }

        void posRot(float yaw, float pitch) {
            move(new ServerboundMovePlayer(START.x, START.y, START.z, yaw, pitch, true, false, true, true));
        }

        void pos() {
            move(new ServerboundMovePlayer(START.x, START.y, START.z, 0, 0, true, false, true, false));
        }

        private void move(ServerboundMovePlayer packet) {
            PacketReceiveEvent<ServerboundMovePlayer> event = f.event(ServerboundPackets.MOVE_PLAYER, packet);
            f.listener.onMovePlayer(event, f.player, packet);
        }
    }
}
