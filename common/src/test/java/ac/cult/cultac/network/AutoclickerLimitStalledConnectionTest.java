package ac.cult.cultac.network;

import static ac.cult.cultac.network.ItemUseTestSupport.fixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.type.AutoClickCheck;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Minecraft#tick keeps running while the connection stalls, and the ticks it queued arrive together. */
class AutoclickerLimitStalledConnectionTest {
    private static final int STALLED_TICKS = 12 * 20;

    @Test
    void clicksOfAStalledClientTookItsTicks() throws Exception {
        assertEquals(0, violationsAfterAStall(13));
    }

    @Test
    void clicksTooFastForTheirTicksStillCountAfterAStall() throws Exception {
        assertTrue(violationsAfterAStall(30) > 0);
        assertTrue(violationsAfterAStall(100) > 0);
    }

    @Test
    void clicksOfOneTickStillCount() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            AutoclickerLimit check = check(f.player);
            for (int tick = 0; tick < STALLED_TICKS; tick++) tickEnd(f.player, check);
            for (int click = 0; click < 200; click++) swing(f.player, check);
            assertTrue(check.violations > 0);
        }
    }

    /** Clicks that arrive in time while their tick ends are held take the held ticks' time. */
    @Test
    void clicksAmongHeldTickEndsTakeTheirTimeOnce() throws Exception {
        for (int[] live : new int[][] {{0, 1}, {1_000, 21}}) {
            int liveMillis = live[0], burstStep = live[1];
            try (var services = new RecordConsumerServices();
                    var f = fixture()) {
                AutoclickerLimit check = check(f.player);
                for (int cycle = 0; cycle < 6; cycle++) {
                    int held = 0;
                    for (int click = 0; click < 50; click++) {
                        swing(f.player, check);
                        int ticks = pass(f.player, check, click, 41);
                        if (click * 41 >= liveMillis) held += ticks;
                        else liveTicks(f.player, check, ticks);
                    }
                    swing(f.player, check);
                    for (int tick = 0; tick < held; tick++) tickEnd(f.player, check);
                    for (int click = 0; click < 49; click++) {
                        swing(f.player, check);
                        liveTicks(f.player, check, pass(f.player, check, click, burstStep));
                    }
                }
                assertTrue(check.violations > 0, "live for " + liveMillis + " ms");
            }
        }
    }

    @Test
    void steadyClicksBeforeAStallLeaveItsTicksTheirTime() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            AutoclickerLimit check = check(f.player);
            for (int stall = 0; stall < 4; stall++) {
                for (int tick = 0; tick < 200; tick++) {
                    if (tick % 10 != 0) swing(f.player, check);
                    liveTicks(f.player, check, pass(f.player, check, tick, 50));
                }
                shift(f.player, check, STALLED_TICKS * 50L);
                for (int tick = 0; tick < STALLED_TICKS; tick++) {
                    if (tick % 10 != 0) swing(f.player, check);
                    tickEnd(f.player, check);
                }
            }
            assertEquals(0, check.violations);
        }
    }

    private static void liveTicks(CultPlayer player, AutoclickerLimit check, int ticks) throws Exception {
        if (ticks > 0) JavaTickFixture.setField(CultPlayer.class, player, "playerClockAtLeast", System.nanoTime());
        for (int tick = 0; tick < ticks; tick++) tickEnd(player, check);
    }

    /** Lets the {@code step}th step of {@code millis} pass and returns the client ticks that end in it. */
    private static int pass(CultPlayer player, AutoclickerLimit check, int step, int millis) throws Exception {
        shift(player, check, millis);
        return (step + 1) * millis / 50 - step * millis / 50;
    }

    /** Moves every time the check and the player remember back, as {@code millis} of real time do. */
    static void shift(CultPlayer player, AutoclickerLimit check, long millis) throws Exception {
        long nanos = TimeUnit.MILLISECONDS.toNanos(millis);
        JavaTickFixture.setField(
                CultPlayer.class, player, "playerClockAtLeast", player.playerClockAtLeast() - nanos);
        for (String clock : new String[] {"clientClock", "clickedUntil"}) {
            JavaTickFixture.setField(AutoClickCheck.class, check, clock, (long) field(clock).get(check) - nanos);
        }
        @SuppressWarnings("unchecked")
        var samples = (List<Long>) field("samples").get(check);
        samples.replaceAll(arrival -> arrival - millis);
        for (String click : new String[] {"firstSample", "continuedSwing"}) {
            JavaTickFixture.setField(
                    AutoClickCheck.class, check, click, shifted(field(click).get(check), millis));
        }
        @SuppressWarnings("unchecked")
        var uses = (List<Object>) field("pendingUseClicks").get(check);
        for (int i = 0; i < uses.size(); i++) uses.set(i, shifted(uses.get(i), millis));
        @SuppressWarnings("unchecked")
        var held = (ArrayDeque<Object>) field("heldClicks").get(check);
        for (Object click : held.toArray()) {
            held.poll();
            held.add(shifted(click, millis));
        }
    }

    /** A click, or a record that holds one, {@code millis} earlier. */
    private static Object shifted(Object click, long millis) throws Exception {
        if (click == null) return null;
        var parts = click.getClass().getRecordComponents();
        Object[] values = new Object[parts.length];
        for (int i = 0; i < parts.length; i++) {
            var accessor = parts[i].getAccessor();
            accessor.setAccessible(true);
            values[i] = accessor.invoke(click);
            if (values[i] instanceof Record inner) values[i] = shifted(inner, millis);
            if (parts[i].getName().equals("arrival")) values[i] = (long) values[i] - millis;
            if (parts[i].getName().equals("clock")) values[i] = (long) values[i] - TimeUnit.MILLISECONDS.toNanos(millis);
        }
        var constructor = click.getClass().getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return constructor.newInstance(values);
    }

    private static Field field(String name) throws Exception {
        Field field = AutoClickCheck.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** The clicks and tick ends of a stall, all arriving at once. */
    private static double violationsAfterAStall(int clicksPerSecond) throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            AutoclickerLimit check = check(f.player);
            // The last tick and ping answer before the stall.
            shift(f.player, check, STALLED_TICKS * 50L);
            for (int tick = 0; tick < STALLED_TICKS; tick++) {
                int clicks = (tick + 1) * clicksPerSecond / 20 - tick * clicksPerSecond / 20;
                for (int click = 0; click < clicks; click++) swing(f.player, check);
                tickEnd(f.player, check);
            }
            return check.violations;
        }
    }

    private static AutoclickerLimit check(CultPlayer player) {
        player.gamemode = GameMode.SURVIVAL;
        return player.checkManager.getCheck(AutoclickerLimit.class);
    }

    private static void swing(CultPlayer player, AutoclickerLimit check) {
        var packet = new ServerboundSwing(Hand.MAIN_HAND, SwingKind.SWING);
        check.onSwing(
                new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.SWING, packet),
                player,
                packet);
    }

    private static void tickEnd(CultPlayer player, AutoclickerLimit check) {
        check.onPlayerTickEnd(new PacketReceiveEvent<>(
                player.user,
                ConnectionPhase.PLAY,
                ServerboundPackets.CLIENT_TICK_END,
                ServerboundPackets.CLIENT_TICK_END.opaqueValue()));
    }
}
