package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.TickTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimerMovementBudgetTest {
    private static final Vec3 AIR = new Vec3(.5, 70, .5);
    private static final Vec3 GROUND = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final double ONE_MOVEMENT = 45e6;
    private static final long TICK_CHARGE = 49_990_000L;
    /** LivingEntity#travelInAir: (0 - 0.08) * 0.98F after a tick at rest. */
    private static final double FIRST_FALL = -0.0784000015258789;

    /**
     * LocalPlayer#tick sends a tick's movement before Minecraft#tick sends its tick end, so TimerA charges the tick at
     * that movement. A tick within budget is charged once; a tick over budget is rejected before prediction runs its
     * movement, set back, and its tick end neither charges again nor ends a tick.
     */
    @Test
    void timerChargesATickAtItsMovement() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(GROUND, new Vec3(0, FIRST_FALL, 0));
            // The client has the chunk: a setback in a chunk it may not have loaded does not block movement.
            f.pongThrough(f.player.sendTrailingTransaction());
            f.tick(GROUND, true);
            TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
            timer.setEnabled(true);
            JavaTickFixture.setField(AbstractTimerCheck.class, timer, "clockDrift", 60_000_000_000L);

            // Within budget, above the drift floor: the movement charges the tick and its tick end does not.
            long within = System.nanoTime() - 100_000_000L;
            JavaTickFixture.setField(AbstractTimerCheck.class, timer, "timerBalanceRealTime", within);
            assertFalse(f.move(GROUND, true).isCancelled());
            assertEquals(within + TICK_CHARGE, timerBalance(timer), "the movement did not charge the tick");
            assertFalse(tickEnd(f).isCancelled());
            assertEquals(within + TICK_CHARGE, timerBalance(timer), "the charged tick's end charged again");

            // Over budget: the movement is rejected before prediction and refunded; its tick end passes uncharged.
            long ahead = System.nanoTime() + 60_000_000_000L;
            JavaTickFixture.setField(AbstractTimerCheck.class, timer, "timerBalanceRealTime", ahead);
            var previous = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            var rejected = f.move(GROUND.add(.1, 0, 0), true);
            assertTrue(rejected.isCancelled(), "the over-budget movement went through");
            assertTrue(f.player.checkManager.getSimulationProcessor().getLastPrediction() == previous);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "the rejected movement was not set back");
            assertEquals(1, timer.violations);
            assertEquals(ahead, timerBalance(timer), "the rejected tick was not refunded");
            long acceptedTick = f.player.packetStateData.acceptedClientTick;
            assertTrue(tickEnd(f).isCancelled(), "the rejected movement's tick end ended a tick");
            assertEquals(acceptedTick, f.player.packetStateData.acceptedClientTick, "the rejected tick advanced");
            assertEquals(ahead, timerBalance(timer), "the rejected movement's tick end was charged");
            assertEquals(1, timer.violations);

            // The next tick starts fresh: its first movement charges it rather than counting as a second movement.
            Field moves = AbstractTimerCheck.class.getDeclaredField("movePacketsSinceLastClientTickEnd");
            moves.setAccessible(true);
            assertEquals(0, moves.getInt(timer));
        }
    }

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
        JavaTickFixture.setField(AbstractTimerCheck.class, timer, "clockDrift", 60_000_000_000L);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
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

    /**
     * DumbTimer counts a ridden tick once, through the passenger Rot LocalPlayer#tick sends before the vehicle move. A
     * vehicle move accepted without a Rot, during the vehicle-switch buffer, counts as a tick of its own, against the
     * same one-second backlog cap as on-foot movement.
     */
    @Test
    void dumbTimerCountsEveryRiddenTickOnce() throws Exception {
        try (var f = new JavaTickFixture()) {
            mountAirborneHorse(f);
            DumbTimer dumb = f.player.checkManager.getListener(DumbTimer.class);
            JavaTickFixture.setField(DumbTimer.class, dumb, "balance", System.nanoTime() - 10e9);

            double before = balance(dumb);
            passengerRotation(f);
            assertEquals(before + ONE_MOVEMENT, balance(dumb), 0.0, "the Rot did not count the tick");
            var paired = moveHorse(f, AIR);
            assertFalse(paired.isCancelled());
            assertEquals(before + ONE_MOVEMENT, balance(dumb), 0.0, "the Rot's vehicle move counted again");
            f.tickEnd();
            assertEquals(before + ONE_MOVEMENT, balance(dumb), 0.0, "the counted tick's end counted again");

            // The production cap, outside any long-teleport window, with a minute of unanswered pings behind it.
            JavaTickFixture.setField(DumbTimer.class, dumb, "limitAbuseOverPing", 1_000_000_000L);
            JavaTickFixture.setField(DumbTimer.class, dumb, "lastLongTeleport", System.nanoTime() - 3e9);
            JavaTickFixture.setField(DumbTimer.class, dumb, "balance", System.nanoTime() - 60e9);
            long start = System.nanoTime();
            var alone = moveHorse(f, AIR.add(0, FIRST_FALL, 0));
            long end = System.nanoTime();
            assertFalse(alone.isCancelled(), "the buffered vehicle move was not accepted");
            assertTrue(balance(dumb) >= start - 1e9 + ONE_MOVEMENT, "the backlog was not capped: " + balance(dumb));
            assertTrue(balance(dumb) <= end - 1e9 + ONE_MOVEMENT, "the vehicle move was not counted once");
        }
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

    /** Idle ticks share the one-second backlog cap, however long the client has withheld its pongs. */
    @Test
    void idleTicksCannotOutrunTheBacklog() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(GROUND, new Vec3(0, FIRST_FALL, 0));
            f.pongThrough(f.player.sendTrailingTransaction());
            DumbTimer dumb = f.player.checkManager.getListener(DumbTimer.class);
            JavaTickFixture.setField(DumbTimer.class, dumb, "limitAbuseOverPing", 1_000_000_000L);
            JavaTickFixture.setField(DumbTimer.class, dumb, "lastLongTeleport", System.nanoTime() - 3e9);
            JavaTickFixture.setField(DumbTimer.class, dumb, "balance", System.nanoTime() - 60e9);

            // 22 ticks of 45 ms stay inside one second of real time.
            for (int i = 0; i < 22; i++) {
                assertFalse(tickEnd(f).isCancelled(), "idle tick " + (i + 1));
            }
            int rejectedAt = -1;
            for (int i = 22; i < 40 && rejectedAt < 0; i++) {
                long acceptedTick = f.player.packetStateData.acceptedClientTick;
                var event = tickEnd(f);
                if (event.isCancelled()) {
                    rejectedAt = i;
                    assertEquals(acceptedTick, f.player.packetStateData.acceptedClientTick, "the rejected tick ran");
                }
            }
            assertTrue(rejectedAt >= 0, "idle ticks outran the backlog cap");
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    private static PacketReceiveEvent<Opaque> tickEnd(JavaTickFixture f) {
        var event = f.event(ServerboundPackets.CLIENT_TICK_END, ServerboundPackets.CLIENT_TICK_END.opaqueValue());
        f.listener.processClientTickEndReceive(event, f.player);
        return event;
    }

    private static void mountAirborneHorse(JavaTickFixture f) {
        f.place(AIR, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(100, EntityTypeIds.HORSE, AIR, 0, 0, 0);
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(100);
        horse.hasSaddle = true;
        horse.isTame = true;
        horse.onGround = false;
        f.setPassengers(100, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
        horse.onGround = false;
    }

    private static void passengerRotation(JavaTickFixture f) {
        var rotation = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rotation), f.player, rotation);
    }

    private static PacketReceiveEvent<ServerboundMoveVehicle> moveHorse(JavaTickFixture f, Vec3 to) {
        var move = new ServerboundMoveVehicle(new Vec3d(to.x, to.y, to.z), 0, 0, false, true);
        var event = f.event(ServerboundPackets.MOVE_VEHICLE, move);
        f.listener.onMoveVehicle(event, f.player, move);
        return event;
    }

    private static long timerBalance(TimerCheck timer) throws Exception {
        Field field = AbstractTimerCheck.class.getDeclaredField("timerBalanceRealTime");
        field.setAccessible(true);
        return field.getLong(timer);
    }

    private static double balance(DumbTimer dumb) throws Exception {
        Field field = DumbTimer.class.getDeclaredField("balance");
        field.setAccessible(true);
        return field.getDouble(dumb);
    }
}
