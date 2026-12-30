package ac.cult.cultac.cloud.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.wire.IntakeWire;
import java.util.List;
import org.junit.jupiter.api.Test;

class TickFlagsTest {
    @Test
    void aTickKeepsAtMostTheCap() {
        TickFlags flags = new TickFlags();
        assertTrue(flags.drain().isEmpty());
        for (int i = 0; i < IntakeWire.MAX_FLAGS + 5; i++) flags.add("Reach", i);
        List<IntakeWire.Flag> drained = flags.drain();
        assertEquals(IntakeWire.MAX_FLAGS, drained.size());
        assertEquals(IntakeWire.Flag.of("Reach", 0), drained.get(0));
        assertTrue(flags.drain().isEmpty());
    }

    @Test
    void atMostFourFlagsOfATickCarryAVerbose() {
        TickFlags flags = new TickFlags();
        for (int i = 0; i < IntakeWire.MAX_VERBOSE_FLAGS; i++) {
            assertTrue(flags.verboseRoom());
            flags.add("Timer", i, "v" + i);
        }
        assertFalse(flags.verboseRoom());
        flags.add("Timer", 9, "late");
        List<IntakeWire.Flag> drained = flags.drain();
        assertEquals("v0", drained.get(0).verbose());
        assertNull(drained.get(IntakeWire.MAX_VERBOSE_FLAGS).verbose());
        assertTrue(flags.verboseRoom());
    }

    @Test
    void aVerboseTheTickAlreadyCarriesGoesWithoutOneAndTakesNoSlot() {
        TickFlags flags = new TickFlags();
        flags.add("Simulation", 1, "0.03 0.03,0,0", true);
        flags.add("Speed", 1, "0.03 0.03,0,0", true);
        flags.add("Timer", 1, "a");
        flags.add("Timer", 2, "a");
        List<IntakeWire.Flag> drained = flags.drain();
        assertEquals("0.03 0.03,0,0", drained.get(0).verbose());
        assertNull(drained.get(1).verbose());
        assertEquals("a", drained.get(2).verbose());
        assertNull(drained.get(3).verbose());
        assertEquals(4, drained.size());
    }

    @Test
    void anotherPacketChecksEqualVerboseIsKept() {
        TickFlags flags = new TickFlags();
        flags.add("ChatB", 1, "message=hi ");
        flags.add("ChatC", 1, "message=hi ");
        List<IntakeWire.Flag> drained = flags.drain();
        assertEquals("message=hi ", drained.get(0).verbose());
        assertEquals("message=hi ", drained.get(1).verbose());
    }

    @Test
    void movementVerboseTakesAtMostItsShare() {
        TickFlags flags = new TickFlags();
        for (int i = 0; i < TickFlags.MAX_MOVEMENT_VERBOSE; i++) {
            assertTrue(flags.verboseRoom(true));
            flags.add("Speed", i, "m" + i, true);
        }
        assertFalse(flags.verboseRoom(true));
        assertTrue(flags.verboseRoom(false));
        flags.add("Strafe", 5, "m9", true);
        assertNull(flags.drain().get(TickFlags.MAX_MOVEMENT_VERBOSE).verbose());
    }

    @Test
    void packetVerboseTakesTheSlotOfTheLatestMovementVerbose() {
        TickFlags flags = new TickFlags();
        flags.add("Speed", 1, "m0", true);
        flags.add("Strafe", 1, "m1", true);
        flags.add("Timer", 1, "p0");
        flags.add("BadPacketsH", 1, "p1");
        assertFalse(flags.verboseRoom(true));
        assertTrue(flags.verboseRoom(false));
        flags.add("CrashC", 1, "p2");
        flags.add("CrashD", 1, "p3");
        assertFalse(flags.verboseRoom(false));
        flags.add("CrashE", 1, "p4");
        List<IntakeWire.Flag> drained = flags.drain();
        assertNull(drained.get(0).verbose());
        assertNull(drained.get(1).verbose());
        assertEquals("p0", drained.get(2).verbose());
        assertEquals("p1", drained.get(3).verbose());
        assertEquals("p2", drained.get(4).verbose());
        assertEquals("p3", drained.get(5).verbose());
        assertNull(drained.get(6).verbose());
    }

    @Test
    void aTickKeepsTheSetbacksItsCallersNamedUpToTheCap() {
        TickFlags flags = new TickFlags();
        flags.add("BadPacketsH", 1);
        flags.setback(IntakeWire.SETBACK_VIOLATION, null, null);
        flags.setback(IntakeWire.SETBACK_VIOLATION, null, "Simulation");
        flags.setback(IntakeWire.SETBACK_RESYNC, "places", null);
        for (int i = 0; i < IntakeWire.MAX_SETBACKS; i++) flags.setback(IntakeWire.SETBACK_RESEND, "r", null);
        List<IntakeWire.Setback> setbacks = flags.drainSetbacks();
        assertEquals(IntakeWire.MAX_SETBACKS, setbacks.size());
        assertNull(setbacks.get(0).check());
        assertEquals("Simulation", setbacks.get(1).check());
        assertNull(setbacks.get(2).check());
        assertEquals("places", setbacks.get(2).cause());
        assertTrue(flags.drainSetbacks().isEmpty());
    }
}
