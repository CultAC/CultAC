package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.TickTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

class TimerMovementBudgetTest {
    private static final Vec3 GROUND = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final double ONE_MOVEMENT = 45e6;
    /** LivingEntity#travelInAir: (0 - 0.08) * 0.98F after a tick at rest. */
    private static final double FIRST_FALL = -0.0784000015258789;

    /**
     * Minecraft#tick sends ServerboundClientTickEndPacket after every tick's movement, including the tick whose
     * movement TimerA rejects. That tick end ends no tick for the model, but it still ends the client tick the movement
     * was sent in, so the next tick's movement and tick end do not flag.
     */
    @Test
    void aTickEndTheTimerRejectsStillEndsTheClientTickForTickTimer() throws Exception {
        try (var f = new JavaTickFixture()) {
            TimerCheck timer = rejectOneTick(f);
            TickTimer tickTimer = f.player.checkManager.getCheck(TickTimer.class);
            double violations = tickTimer.violations;

            answerCorrections(f);
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() - 100_000_000L);
            f.move(GROUND, true);
            assertFalse(tickEnd(f).isCancelled());
            assertEquals(violations, tickTimer.violations, "the next tick's movement and tick end flagged TickTimer");
        }
    }

    /** A movement beyond the client's tick after a rejected tick is still flagged. */
    @Test
    void aMovementBeyondTheClientTickAfterARejectedTickStillFlagsTickTimer() throws Exception {
        try (var f = new JavaTickFixture()) {
            TimerCheck timer = rejectOneTick(f);
            TickTimer tickTimer = f.player.checkManager.getCheck(TickTimer.class);
            double violations = tickTimer.violations;

            answerCorrections(f);
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() - 100_000_000L);
            f.move(GROUND, true);
            assertEquals(violations, tickTimer.violations, "the next tick's movement flagged TickTimer");
            f.move(GROUND, true);
            assertTrue(tickTimer.violations > violations, "a second movement before the tick end did not flag");
        }
    }

    /** A tick whose movement TimerA rejects: the movement is cancelled and set back, and its tick end is cancelled. */
    private static TimerCheck rejectOneTick(JavaTickFixture f) throws Exception {
        f.place(GROUND, new Vec3(0, FIRST_FALL, 0));
        f.pongThrough(f.player.sendTrailingTransaction());
        f.tick(GROUND, true);
        TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
        timer.setEnabled(true);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 1_000_000_000L);
        assertTrue(f.move(GROUND.add(.1, 0, 0), true).isCancelled(), "the over-budget movement went through");
        assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "the rejected movement was not set back");
        assertTrue(tickEnd(f).isCancelled(), "the rejected movement's tick end ended a tick");
        return timer;
    }

    /** ClientPacketListener#handleMovePlayer answers each correction once its preceding ping is answered. */
    private static void answerCorrections(JavaTickFixture f) {
        TeleportData pending;
        while ((pending = f.player.getSetbackTeleportUtil().pendingTeleports.peek()) != null) {
            f.pongThrough(pending.getTransaction());
            Vec3 at = pending.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    pending.getTeleportId(),
                    new Vec3d(at.x, at.y, at.z),
                    pending.getFinalYaw(),
                    pending.getFinalPitch());
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
            assertTrue(f.player.getSetbackTeleportUtil().pendingTeleports.peek() != pending, "not accepted: " + at);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** A client tick that sends no movement still ends with ServerboundClientTickEnd, which counts it. */
    @Test
    void anIdleTickCountsAtItsTickEnd() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(GROUND, new Vec3(0, FIRST_FALL, 0));
            DumbTimer dumb = f.player.checkManager.getListener(DumbTimer.class);
            JavaTickFixture.setField(DumbTimer.class, dumb, "balance", System.nanoTime() - 10e9);

            double before = balance(dumb);
            assertFalse(tickEnd(f).isCancelled());
            assertEquals(before + ONE_MOVEMENT, balance(dumb), 0.0, "the idle tick did not count");
        }
    }

    private static PacketReceiveEvent<Opaque> tickEnd(JavaTickFixture f) {
        var event = f.event(ServerboundPackets.CLIENT_TICK_END, ServerboundPackets.CLIENT_TICK_END.opaqueValue());
        f.listener.processClientTickEndReceive(event, f.player);
        return event;
    }

    private static double balance(DumbTimer dumb) throws Exception {
        Field field = DumbTimer.class.getDeclaredField("balance");
        field.setAccessible(true);
        return field.getDouble(dumb);
    }
}
