package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsF;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.cloud.RejectedCaptureProbe;
import ac.cult.cultac.cloud.RejectedCaptureProbe.Decoded;
import ac.cult.cultac.cloud.intake.v3.Geometry;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.SetbackKind;
import ac.cult.cultac.cloud.intake.v3.Verdict;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.manager.player.CheckManager;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import io.netty.util.ReferenceCountUtil;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * What the real listener chain uploads around client tick ends the timer rejects: every real tick end is one FRAME
 * with one verdict whose tick_end_seq is the frame's seq, the rejected tick's flags and setbacks ride in its own frame
 * once with the engine state the tick committed, and the reach checks measure the rejected tick's attacks at the next
 * accepted end, whose geometry names each of its own attacks by its ordinal among the attacks that tick sent. The
 * client stands on a stone floor holding cobwebs, with two players ahead; an attack and a cobweb use_item_on in one
 * tick flag MultiActionsD.
 */
class RejectedTickEndCaptureTest {
    private static final int UNPREDICTED = 1;
    private static final int FIRST = 9001;
    private static final int SECOND = FIRST + 1;
    private static final int BOAT = 9100;
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 AHEAD = STAND.add(new Vec3(0, 0, 2));

    /** Where a tick end's dispatch fails. */
    enum TickEndFault {
        NONE,
        /** An early route ahead of CheckManagerListener: no tick-end work runs. */
        BEFORE_EVERY_LISTENER,
        /** CheckManager's first tick-end listener, before the reach checks measure. */
        BEFORE_REACH,
        /** CheckManager's last tick-end listener, after the reach checks measured and before the tick counts. */
        AFTER_REACH,
        /** A runtime exception in CheckManager's last tick-end listener, which CheckManager absorbs. */
        HANDLER_EXCEPTION,
        /** An ordinary route after CheckManagerListener: the tick ended and counted. */
        AFTER_EVERY_LISTENER,
        /**
         * The watchdog's synthetic tick end, in CheckManager's last tick-end listener: after the reach checks measured
         * and before the tick counts.
         */
        WATCHDOG_AFTER_REACH
    }

    /** An error no listener absorbs, ending the packet's dispatch where it is thrown. */
    static final class InjectedError extends Error {
        InjectedError() {
            super("injected dispatch failure");
        }
    }

    /** A client on the real pipeline with a capture uploading to a fake socket; {@code ticks} logs each client tick. */
    static final class Client implements AutoCloseable {
        final JavaTickFixture f;
        final RejectedCaptureProbe probe;
        final List<String> ticks = new ArrayList<>();
        private final StringBuilder tick = new StringBuilder();
        private int sequence = 1000;
        private int faultTarget = -1;
        private boolean faultEarly;
        private boolean faultThrows;
        int faults;
        private TickEndFault tickEndFault = TickEndFault.NONE;
        final int warmFrames;

        /** With {@code riding}, the client sits in a boat it controls, resting on the floor. */
        Client(boolean riding) throws Exception {
            f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
            f.player.setExperimentalChecks(true);
            f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:cobweb", 64));
            f.place(STAND, Vec3.ZERO);
            f.addRemotePlayer(FIRST, AHEAD, GameMode.SURVIVAL);
            f.addRemotePlayer(SECOND, AHEAD, GameMode.SURVIVAL);
            if (riding) {
                Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
                f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, STAND, 0, 0, 0);
                f.setPassengers(BOAT, List.of(f.player.entityID));
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tickEnd();
            f.player.checkManager.getCheck(MultiActionsF.class).setEnabled(true);
            f.fixture.registrar.registerOwn(PacketManager::registerListeners);
            f.player.getSetbackTeleportUtil().policy().setFreeze(Integer.MAX_VALUE);
            f.fixture.registrar.register(routes -> {
                routes.earlyReceive(
                        ServerboundPackets.INTERACT,
                        PacketListenerPriority.LOWEST,
                        (event, player, packet) -> fault(event, packet, true));
                routes.receive(
                        ServerboundPackets.INTERACT,
                        PacketListenerPriority.MONITOR,
                        (event, player, packet) -> fault(event, packet, false));
                routes.earlyReceive(
                        ServerboundPackets.CLIENT_TICK_END,
                        PacketListenerPriority.LOWEST,
                        (event, player, packet) -> tickEndFault(TickEndFault.BEFORE_EVERY_LISTENER));
                routes.receive(
                        ServerboundPackets.CLIENT_TICK_END,
                        PacketListenerPriority.MONITOR,
                        (event, player, packet) -> tickEndFault(TickEndFault.AFTER_EVERY_LISTENER));
            });
            tickEndHandler(0, TickEndFault.BEFORE_REACH);
            tickEndHandler(-1, TickEndFault.AFTER_REACH);
            tickEndHandler(-1, TickEndFault.HANDLER_EXCEPTION);
            tickEndHandler(-1, TickEndFault.WATCHDOG_AFTER_REACH);
            probe = new RejectedCaptureProbe(f.player, f.fixture.channel);
            end();
            end();
            warmFrames = probe.decoded().size();
            ticks.clear();
        }

        private void send(String what, ByteBuf frame) {
            f.fixture.channel.writeInbound(frame);
            Object read;
            while ((read = f.fixture.channel.readInbound()) != null) ReferenceCountUtil.release(read);
            probe.runPending();
            tick.append(tick.isEmpty() ? "" : " ").append(what);
        }

        private void fault(PacketReceiveEvent<?> event, ServerboundInteract packet, boolean early) {
            if (packet.entityId() != faultTarget || early != faultEarly) return;
            faultTarget = -1;
            faults++;
            if (faultThrows) throw new IllegalStateException("injected attack handler failure");
            event.setCancelled(true);
        }

        private void tickEndFault(TickEndFault at) {
            if (tickEndFault != at) return;
            tickEndFault = TickEndFault.NONE;
            faults++;
            if (at == TickEndFault.HANDLER_EXCEPTION) throw new IllegalStateException("injected tick-end failure");
            throw new InjectedError();
        }

        /** A tick-end listener at {@code index} of CheckManager's, the last at -1, that fails at {@code at}. */
        private void tickEndHandler(int index, TickEndFault at) throws Exception {
            Field field = CheckManager.class.getDeclaredField("tickEndHandlers");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<Object> handlers = (List<Object>) field.get(f.player.checkManager);
            Constructor<?> registration = Class.forName(CheckManager.class.getName() + "$TickEndHandlerRegistration")
                    .getDeclaredConstructor(ClientTickEndListener.class);
            registration.setAccessible(true);
            ClientTickEndListener listener = event -> {
                if (event.isSynthetic() == (at == TickEndFault.WATCHDOG_AFTER_REACH)) tickEndFault(at);
            };
            handlers.add(index < 0 ? handlers.size() : index, registration.newInstance(listener));
        }

        /**
         * The client's attack on {@code target}, which a handler cancels: {@code early}, on the early route before any
         * check sees it, else after every ordinary handler, the reach checks included.
         */
        void cancelledAttack(int target, boolean early) {
            faultyAttack(target, early, false);
            tick.append(early ? "(early-cancelled)" : "(late-cancelled)");
        }

        /** As {@link #cancelledAttack}, with the handler throwing instead of cancelling. */
        void throwingAttack(int target, boolean early) {
            faultyAttack(target, early, true);
            tick.append(early ? "(throws before Reach)" : "(throws after Reach)");
        }

        private void faultyAttack(int target, boolean early, boolean throwing) {
            faultTarget = target;
            faultEarly = early;
            faultThrows = throwing;
            int before = faults;
            attack(target);
            assertEquals(before + 1, faults, "the attack handler did not run");
        }

        void attack(int target) {
            ByteBuf frame = f.fixture.id(ServerboundPackets.INTERACT, "interact");
            Wire.writeVarInt(frame, target);
            Wire.writeVarInt(frame, 1);
            frame.writeBoolean(false);
            send("attack(" + target + ")", frame);
        }

        void web(int x) {
            ByteBuf frame = f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, 0);
            Wire.writeBlockPos(frame, new BlockPos(x, FLOOR_Y - 1, 1));
            Wire.writeVarInt(frame, Direction.UP.ordinal());
            frame.writeFloat(0.5f).writeFloat(1.0f).writeFloat(0.5f);
            frame.writeBoolean(false).writeBoolean(false);
            Wire.writeVarInt(frame, ++sequence);
            send("web", frame);
        }

        /** Minecraft#continueAttack's dig start on the floor block at {@code x}. */
        void dig(int x) {
            ByteBuf frame = f.fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
            Wire.writeVarInt(frame, PlayerAction.START_DESTROY_BLOCK.ordinal());
            Wire.writeBlockPos(frame, new BlockPos(x, FLOOR_Y - 1, 1));
            frame.writeByte(Direction.UP.ordinal());
            Wire.writeVarInt(frame, ++sequence);
            send("dig", frame);
        }

        /** LocalPlayer#tick riding the boat it controls: the boat's paddles, the passenger Rot, its MoveVehicle. */
        void ride() {
            ByteBuf paddle = f.fixture.id(ServerboundPackets.PADDLE_BOAT, "paddle_boat");
            paddle.writeBoolean(false).writeBoolean(false);
            send("paddle", paddle);
            ByteBuf rot = f.fixture.id(ServerboundPackets.MOVE_PLAYER, "move_player_rot");
            rot.writeFloat(f.player.xRot).writeFloat(f.player.yRot).writeByte(0);
            send("rot", rot);
            ByteBuf vehicle = f.fixture.id(ServerboundPackets.MOVE_VEHICLE, "move_vehicle");
            vehicle.writeDouble(STAND.x).writeDouble(STAND.y).writeDouble(STAND.z);
            vehicle.writeFloat(0).writeFloat(0).writeBoolean(true);
            send("move_vehicle", vehicle);
        }

        PredictionResult prediction() {
            return f.player.checkManager.getSimulationProcessor().getLastPrediction();
        }

        void end() {
            int before = f.player.packetStateData.acceptedClientTick;
            send("END", f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            assertEquals(before + 1, f.player.packetStateData.acceptedClientTick, "tick end not accepted");
            closeTick();
        }

        /** A tick end the timer rejects; with {@code setback}, Timer's setback threshold is below its violations. */
        void rejectedEnd(boolean setback) throws Exception {
            TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
            boolean enabled = timer.isEnabled();
            timer.setEnabled(true);
            Field balance = AbstractTimerCheck.class.getDeclaredField("timerBalanceRealTime");
            balance.setAccessible(true);
            Field threshold = Check.class.getDeclaredField("setbackVL");
            threshold.setAccessible(true);
            long savedBalance = balance.getLong(timer);
            double savedThreshold = threshold.getDouble(timer);
            balance.setLong(timer, System.nanoTime() + 1_000_000_000L);
            if (setback) threshold.setDouble(timer, -1);
            int before = f.player.packetStateData.acceptedClientTick;
            try {
                send(
                        setback ? "REJECTED_END(setback)" : "REJECTED_END",
                        f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            } finally {
                balance.setLong(timer, savedBalance);
                threshold.setDouble(timer, savedThreshold);
                timer.setEnabled(enabled);
            }
            assertEquals(before, f.player.packetStateData.acceptedClientTick, "tick end accepted");
            closeTick();
        }

        void rejectedEnd() throws Exception {
            rejectedEnd(false);
        }

        /**
         * A tick end whose dispatch fails {@code at}: the tick-end listener's exception CheckManager absorbs, or an
         * error that ends the dispatch there. Only a failure after every listener lets the tick count.
         */
        void failedEnd(TickEndFault at) {
            tickEndFault = at;
            int before = f.player.packetStateData.acceptedClientTick;
            send("END(fails " + at + ")", f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            assertEquals(TickEndFault.NONE, tickEndFault, "the tick end did not fail");
            boolean counted = at == TickEndFault.AFTER_EVERY_LISTENER || at == TickEndFault.HANDLER_EXCEPTION;
            assertEquals(before + (counted ? 1 : 0), f.player.packetStateData.acceptedClientTick, "ticks counted");
            closeTick();
        }

        /** As {@link #watchdog}, with the synthetic tick end failing after the reach checks measured. */
        void failedWatchdog() {
            f.player.nettyScheduler.removeScheduler();
            f.player.clientTickEndTimeout.onTickEnd(0);
            int accepted = f.player.packetStateData.acceptedClientTick;
            tickEndFault = TickEndFault.WATCHDOG_AFTER_REACH;
            assertThrows(InjectedError.class, () -> f.player.clientTickEndTimeout.poll(TimeUnit.MINUTES.toNanos(1)));
            assertEquals(TickEndFault.NONE, tickEndFault, "the watchdog's tick end did not fail");
            assertEquals(0, f.player.checkManager.getCheck(PlayerReach.class).pendingAttacks(), "reach not measured");
            assertEquals(accepted, f.player.packetStateData.acceptedClientTick, "the failed watchdog end counted");
            probe.runPending();
            tick.append(tick.isEmpty() ? "" : " ").append("WATCHDOG(fails after Reach)");
        }

        /** ClientTickEndTimeout's synthetic tick end, a minute after the last tick end with none from the client. */
        void watchdog() {
            f.player.nettyScheduler.removeScheduler();
            f.player.clientTickEndTimeout.onTickEnd(0);
            int accepted = f.player.packetStateData.acceptedClientTick;
            f.player.clientTickEndTimeout.poll(TimeUnit.MINUTES.toNanos(1));
            assertEquals(accepted + 1, f.player.packetStateData.acceptedClientTick, "the watchdog closed no tick");
            probe.runPending();
            tick.append(tick.isEmpty() ? "" : " ").append("WATCHDOG");
        }

        void leave() {
            f.fixture.channel.close();
            probe.runPending();
            tick.append(tick.isEmpty() ? "" : " ").append("LEAVE");
            closeTick();
        }

        private void closeTick() {
            ticks.add(tick.toString());
            tick.setLength(0);
        }

        /** The frames cut after warm-up. */
        List<Decoded> frames() {
            List<Decoded> all = probe.decoded();
            return all.subList(warmFrames, all.size());
        }

        @Override
        public void close() throws Exception {
            probe.close();
            f.close();
        }
    }

    Client client() throws Exception {
        return new Client(false);
    }

    Client riding() throws Exception {
        return new Client(true);
    }

    /** Every frame carries one verdict, at its own seq, and none is missing. */
    private static void aligned(List<Decoded> frames) {
        for (Decoded frame : frames) {
            Verdict verdict = frame.verdict();
            assertFalse(verdict.getMissing(), "frame " + frame.seq() + " missing");
            assertTrue(verdict.hasTickEndSeq(), "frame " + frame.seq() + " without tick_end_seq");
            assertEquals(frame.seq(), verdict.getTickEndSeq(), "frame " + frame.seq() + " tick_end_seq");
        }
    }

    private static long total(List<Decoded> frames, String check) {
        return frames.stream().mapToLong(frame -> frame.count(check)).sum();
    }

    /** A rejected tick's frame: Timer's flag, and no geometry or sight. */
    private static void rejected(Decoded frame) {
        Verdict verdict = frame.verdict();
        assertEquals(0, verdict.getGeometryCount(), "frame " + frame.seq() + " geometry");
        assertFalse(verdict.hasTarget(), "frame " + frame.seq() + " target");
        assertTrue(frame.checks().contains("Timer"), "frame " + frame.seq() + " Timer flag");
    }

    private static void unpredicted(Decoded frame) {
        Verdict verdict = frame.verdict();
        assertEquals(UNPREDICTED, verdict.getEngineTick(), "frame " + frame.seq() + " engine_tick");
        assertFalse(verdict.hasVelocity(), "frame " + frame.seq() + " velocity");
    }

    private static void predicted(Decoded frame) {
        assertEquals(0, frame.verdict().getEngineTick() & UNPREDICTED, "frame " + frame.seq() + " engine_tick");
    }

    /** A rejected tick's frame from a tick that committed no prediction of its own. */
    private static void rejectedUnpredicted(Decoded frame) {
        rejected(frame);
        unpredicted(frame);
    }

    /** The frame's player geometry, by ordinal: exactly {@code ordinals}, in order. */
    private static void ordinals(Decoded frame, Integer... ordinals) {
        List<Integer> seen = new ArrayList<>();
        for (Geometry geometry : frame.verdict().getGeometryList()) {
            assertEquals("minecraft:player", geometry.getType(), "frame " + frame.seq() + " geometry type");
            seen.add(geometry.getAttack());
        }
        assertEquals(List.of(ordinals), seen, "frame " + frame.seq() + " geometry ordinals");
    }

    private static void target(Decoded frame, int entityId) {
        assertTrue(frame.verdict().hasTarget(), "frame " + frame.seq() + " has no target");
        assertEquals(entityId, frame.verdict().getTarget().getEntityId(), "frame " + frame.seq() + " target");
    }

    @Test
    void acceptedControl() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.end();
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            assertEquals(1, total(frames, "MultiActionsD"));
            assertEquals(0, total(frames, "Timer"));
            ordinals(frames.get(0), 0);
            for (Decoded frame : frames) target(frame, FIRST);
        }
    }

    /** The rejected tick's attack is measured at the next accepted end: no geometry there, its target the sight's. */
    @Test
    void rejectedThenIdle() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.rejectedEnd();
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            assertEquals(1, frames.get(0).count("Timer"));
            assertEquals(1, total(frames, "MultiActionsD"));
            assertEquals(1, total(frames, "Timer"));
            for (String check : List.of("Timer", "MultiActionsD"))
                assertEquals(0, frames.get(1).count(check));
            ordinals(frames.get(1));
            target(frames.get(1), FIRST);
            target(frames.get(2), FIRST);
        }
    }

    @Test
    void consecutiveRejections() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.rejectedEnd();
            c.rejectedEnd();
            c.rejectedEnd();
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(5, frames.size());
            aligned(frames);
            for (int i = 0; i < 3; i++) rejectedUnpredicted(frames.get(i));
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            assertEquals(1, total(frames, "MultiActionsD"));
            assertEquals(3, total(frames, "Timer"));
            ordinals(frames.get(3));
            target(frames.get(3), FIRST);
        }
    }

    @Test
    void adjacentPositivesAcrossARejectedEnd() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.rejectedEnd();
            c.web(1);
            c.attack(FIRST);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            assertEquals(1, frames.get(1).count("MultiActionsD"));
            assertEquals(2, total(frames, "MultiActionsD"));
            assertTrue(
                    frames.get(1).verdict().getFlagsList().stream()
                            .anyMatch(f -> f.getCheck().equals("PacketOrderB")
                                    && f.getVerbose().equals("pre-attack")),
                    "next frame's PacketOrderB keeps its own verbose");
        }
    }

    @Test
    void adjacentPositivesAcrossAnAcceptedEnd() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.end();
            c.web(1);
            c.attack(FIRST);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            assertEquals(1, frames.get(1).count("MultiActionsD"));
            assertEquals(0, total(frames, "Timer"));
        }
    }

    /** A positive attack on one target in a rejected tick, then an attack on another target next tick. */
    @Test
    void attackOrdinalsAcrossARejectedEnd() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.rejectedEnd();
            c.attack(SECOND);
            c.end();
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(4, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            ordinals(frames.get(1), 0);
            for (Decoded frame : frames.subList(1, 4)) target(frame, SECOND);
            ordinals(frames.get(2));
        }
    }

    /** The same two attacks across an accepted end: the reference for the ordinals above. */
    @Test
    void attackOrdinalsAcrossAnAcceptedEnd() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.end();
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            ordinals(frames.get(0), 0);
            target(frames.get(0), FIRST);
            ordinals(frames.get(1), 0);
            target(frames.get(1), SECOND);
        }
    }

    /** Two attacks in one rejected tick, two in the next accepted one: that frame names its own two, from 0. */
    @Test
    void multipleAttacksAcrossARejectedEnd() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.attack(FIRST);
            c.rejectedEnd();
            c.attack(SECOND);
            c.attack(FIRST);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            ordinals(frames.get(1), 0, 1);
            target(frames.get(1), FIRST);
        }
    }

    /** A rejected tick whose attack a check cancelled after reach counted it: the next frame names its own attack. */
    @Test
    void cancelledAttackInARejectedTick() throws Exception {
        try (Client c = client()) {
            c.web(0);
            c.attack(FIRST);
            c.rejectedEnd();
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            ordinals(frames.get(1), 0);
            target(frames.get(1), SECOND);
            target(frames.get(2), SECOND);
        }
    }

    /**
     * Reach measures the first attack at the synthetic end, with no verdict; the second keeps its ordinal in the tick
     * the client sent.
     */
    @Test
    void watchdogBetweenTwoAttacksOfOneTick() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.watchdog();
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(2, frames.size());
            aligned(frames);
            ordinals(frames.get(0), 1);
            target(frames.get(0), SECOND);
        }
    }

    /**
     * The watchdog's synthetic tick end fails between two attacks of one client tick after the reach checks measured
     * the first: the second keeps its own ordinal, and the next tick's start again from 0.
     */
    @Test
    void failedWatchdogBetweenTwoAttacksOfOneTick() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.failedWatchdog();
            c.attack(SECOND);
            c.end();
            c.attack(FIRST);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            ordinals(frames.get(0), 1);
            target(frames.get(0), SECOND);
            ordinals(frames.get(1), 0);
            target(frames.get(1), FIRST);
        }
    }

    /** As above with two attacks before the failed synthetic tick end: the one after it is the tick's third. */
    @Test
    void failedWatchdogAfterTwoAttacksOfOneTick() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.attack(FIRST);
            c.failedWatchdog();
            c.attack(SECOND);
            c.end();
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            ordinals(frames.get(0), 2);
            target(frames.get(0), SECOND);
            ordinals(frames.get(1), 0);
            target(frames.get(1), SECOND);
        }
    }

    /** Two attacks the checks see, the reference for the cancelled ones below. */
    @Test
    void twoAttacksInOneTick() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            aligned(frames);
            ordinals(frames.get(0), 0, 1);
            target(frames.get(0), SECOND);
        }
    }

    /** An attack cancelled before Reach indexes it still takes its ordinal: the next attack's geometry is at 1. */
    @Test
    void earlyCancelledAttackInOneTick() throws Exception {
        try (Client c = client()) {
            c.cancelledAttack(FIRST, true);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            aligned(frames);
            ordinals(frames.get(0), 1);
            target(frames.get(0), SECOND);
            target(frames.get(1), SECOND);
        }
    }

    /** The same after a rejected tick whose attack Reach holds and measures with this tick's. */
    @Test
    void earlyCancelledAttackAfterARejectedEnd() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.rejectedEnd();
            c.cancelledAttack(FIRST, true);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            ordinals(frames.get(1), 1);
            target(frames.get(1), SECOND);
            target(frames.get(2), SECOND);
        }
    }

    /** An early-cancelled attack in the rejected tick takes no ordinal of the next one. */
    @Test
    void earlyCancelledAttackInARejectedTick() throws Exception {
        try (Client c = client()) {
            c.cancelledAttack(FIRST, true);
            c.rejectedEnd();
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            ordinals(frames.get(1), 0);
            target(frames.get(1), SECOND);
        }
    }

    /** An attack cancelled after Reach indexed and measured it keeps its geometry, at its own ordinal. */
    @Test
    void lateCancelledAttackInOneTick() throws Exception {
        try (Client c = client()) {
            c.cancelledAttack(FIRST, false);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            aligned(frames);
            ordinals(frames.get(0), 0, 1);
            target(frames.get(0), SECOND);
        }
    }

    /** SelfInteract cancels an attack on the player itself before Reach sees it: the next attack's geometry is at 1. */
    @Test
    void selfAttackThenAnAttack() throws Exception {
        try (Client c = client()) {
            c.attack(c.f.player.entityID);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            aligned(frames);
            assertEquals(1, frames.get(0).count("SelfInteract"));
            ordinals(frames.get(0), 1);
            target(frames.get(0), SECOND);
        }
    }

    /** A synthetic end before a frame's first attack measured the held attacks: the frame's own geometry is exact. */
    @Test
    void watchdogAfterARejectedAttack() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.rejectedEnd();
            c.watchdog();
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            ordinals(frames.get(1), 0);
            target(frames.get(1), SECOND);
        }
    }

    /** A handler throws on an attack before Reach indexes it: it still takes its ordinal, the next attack's is 1. */
    @Test
    void attackThrowingBeforeReachThenAnAttack() throws Exception {
        try (Client c = client()) {
            c.throwingAttack(FIRST, true);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(2, frames.size());
            aligned(frames);
            ordinals(frames.get(0), 1);
            target(frames.get(0), SECOND);
        }
    }

    /** A handler throws on an attack after Reach indexed it: both keep their own ordinals. */
    @Test
    void attackThrowingAfterReachThenAnAttack() throws Exception {
        try (Client c = client()) {
            c.throwingAttack(FIRST, false);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(2, frames.size());
            aligned(frames);
            ordinals(frames.get(0), 0, 1);
            target(frames.get(0), SECOND);
        }
    }

    /**
     * A tick end whose dispatch fails after the reach checks measured and before the tick counts: its frame carries
     * its own flags and its attack's geometry, the next tick's attacks keep their ordinals, and sight resumes from the
     * next accepted end.
     */
    @Test
    void tickEndFailingAfterReachMeasured() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.failedEnd(TickEndFault.AFTER_REACH);
            c.attack(FIRST);
            c.attack(SECOND);
            c.attack(FIRST);
            c.end();
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(4, frames.size());
            aligned(frames);
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            assertEquals(1, total(frames, "MultiActionsD"));
            ordinals(frames.get(0), 0);
            assertFalse(frames.get(0).verdict().hasTarget());
            ordinals(frames.get(1), 0, 1, 2);
            assertFalse(frames.get(1).verdict().hasTarget());
            ordinals(frames.get(2), 0);
            target(frames.get(2), SECOND);
        }
    }

    /** A tick end whose dispatch fails before the reach checks measure: they hold its attack for the next end. */
    @Test
    void tickEndFailingBeforeReachMeasures() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.failedEnd(TickEndFault.BEFORE_REACH);
            c.attack(SECOND);
            c.attack(FIRST);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            assertEquals(1, total(frames, "MultiActionsD"));
            ordinals(frames.get(0));
            assertFalse(frames.get(0).verdict().hasTarget());
            ordinals(frames.get(1), 0, 1);
            assertFalse(frames.get(1).verdict().hasTarget());
            target(frames.get(2), FIRST);
        }
    }

    /**
     * A tick end whose dispatch fails before any listener: its frame still closes with the flags raised in it, and the
     * next tick's attack keeps its ordinal. The checks never ended the failed tick, so they may flag again in the next.
     */
    @Test
    void tickEndFailingBeforeEveryListener() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.failedEnd(TickEndFault.BEFORE_EVERY_LISTENER);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            ordinals(frames.get(0));
            assertFalse(frames.get(0).verdict().hasTarget());
            ordinals(frames.get(1), 0);
            assertFalse(frames.get(1).verdict().hasTarget());
            target(frames.get(2), SECOND);
        }
    }

    /** A dispatch failing after the tick end closed and counted adds no second verdict and changes no ordinal. */
    @Test
    void tickEndFailingAfterEveryListener() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.failedEnd(TickEndFault.AFTER_EVERY_LISTENER);
            c.attack(FIRST);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            ordinals(frames.get(0), 0);
            target(frames.get(0), FIRST);
            ordinals(frames.get(1), 0, 1);
            target(frames.get(1), SECOND);
        }
    }

    /** CheckManager absorbs a tick-end listener's runtime exception: the tick ends as usual. */
    @Test
    void tickEndListenerExceptionIsAbsorbed() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.failedEnd(TickEndFault.HANDLER_EXCEPTION);
            c.attack(SECOND);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            ordinals(frames.get(0), 0);
            target(frames.get(0), FIRST);
            ordinals(frames.get(1), 0);
            target(frames.get(1), SECOND);
        }
    }

    /**
     * The dispatcher reports a failed dispatch to the observer once, and never when only the observer's own
     * {@code received} threw.
     */
    @Test
    void anObserverHearsOfAFailedDispatchOnlyOnce() throws Exception {
        try (Client c = client()) {
            List<String> heard = new ArrayList<>();
            PlayerObserver capture = c.f.player.observer;
            c.f.player.observer = new PlayerObserver() {
                @Override
                public void received(ServerboundPacket packet, boolean cancelled) {
                    heard.add("received");
                    throw new IllegalStateException("injected observer failure");
                }

                @Override
                public void receiveFailed(PacketType<?> type, ServerboundPacket packet) {
                    heard.add("failed");
                }
            };
            try {
                c.attack(SECOND);
                c.throwingAttack(FIRST, false);
            } finally {
                c.f.player.observer = capture;
            }
            assertEquals(List.of("received", "failed"), heard);
        }
    }

    /** A rejection whose Timer violations stay at or under its setback threshold: no setback, still a verdict. */
    @Test
    void rejectionWithoutSetback() throws Exception {
        try (Client c = client()) {
            c.end();
            c.rejectedEnd(false);
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(1));
            assertEquals(0, frames.get(1).verdict().getSetbacksCount());
            assertEquals(0, frames.get(2).verdict().getSetbacksCount());
        }
    }

    /** A rejection over Timer's setback threshold: its NON_SIMULATING setback rides in the rejected frame, once. */
    @Test
    void rejectionWithSetback() throws Exception {
        try (Client c = client()) {
            c.end();
            c.rejectedEnd(true);
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(1));
            long setbacks = frames.stream()
                    .mapToLong(f -> f.verdict().getSetbacksCount())
                    .sum();
            assertTrue(setbacks > 0, "no setback");
            assertEquals(setbacks, frames.get(1).verdict().getSetbacksCount(), "setbacks only in the rejected frame");
            for (var setback : frames.get(1).verdict().getSetbacksList()) {
                assertEquals(SetbackKind.SETBACK_KIND_NON_SIMULATING, setback.getKind());
            }
        }
    }

    @Test
    void watchdogInsideOneTick() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.watchdog();
            c.web(0);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(2, frames.size(), "a synthetic end cuts no frame and sends no verdict");
            aligned(frames);
            assertEquals(1, frames.get(0).count("PacketOrderB"));
            assertEquals(0, total(frames, "Timer"));
        }
    }

    /**
     * The watchdog's synthetic end predicts an idle tick no client ran: the rejected tick after it reports no
     * prediction, and the next accepted end reports its own.
     */
    @Test
    void watchdogThenRejection() throws Exception {
        try (Client c = client()) {
            PredictionResult accepted = c.prediction();
            c.watchdog();
            assertNotSame(accepted, c.prediction(), "the synthetic end predicted no idle tick");
            c.attack(FIRST);
            c.web(0);
            c.rejectedEnd();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(2, frames.size());
            aligned(frames);
            rejectedUnpredicted(frames.get(0));
            assertEquals(1, frames.get(0).count("MultiActionsD"));
            predicted(frames.get(1));
        }
    }

    /** Ridden ticks the timer accepts: each reports the boat move it predicted. */
    @Test
    void ridingAcceptedControl() throws Exception {
        try (Client c = riding()) {
            for (int i = 0; i < 3; i++) {
                PredictionResult before = c.prediction();
                c.ride();
                assertNotSame(before, c.prediction(), "the boat move committed no prediction");
                c.end();
            }
            List<Decoded> frames = c.frames();
            assertEquals(3, frames.size());
            aligned(frames);
            for (Decoded frame : frames) predicted(frame);
            assertEquals(0, total(frames, "Timer"));
        }
    }

    /**
     * A ridden tick's MoveVehicle commits its prediction before the timer rejects the tick end: the rejected frame
     * reports it, once, and the accepted ticks around it report their own.
     */
    @Test
    void ridingRejectedEndReportsTheBoatMove() throws Exception {
        try (Client c = riding()) {
            c.ride();
            c.end();
            PredictionResult before = c.prediction();
            c.ride();
            PredictionResult ridden = c.prediction();
            assertNotSame(before, ridden, "the boat move committed no prediction");
            c.rejectedEnd();
            assertSame(ridden, c.prediction(), "the rejected end committed a prediction");
            c.end();
            boolean idlePredicted = c.prediction() != ridden;
            c.ride();
            c.end();
            List<Decoded> frames = c.frames();
            assertEquals(4, frames.size());
            aligned(frames);
            predicted(frames.get(0));
            rejected(frames.get(1));
            predicted(frames.get(1));
            if (idlePredicted) predicted(frames.get(2));
            else unpredicted(frames.get(2));
            predicted(frames.get(3));
            assertEquals(1, total(frames, "Timer"));
        }
    }

    /**
     * A ridden tick rejected right after the watchdog's synthetic end still reports the boat move it predicted; a later
     * tick that commits no prediction reports none rather than that move again.
     */
    @Test
    void ridingRejectedEndAfterAWatchdog() throws Exception {
        try (Client c = riding()) {
            c.watchdog();
            PredictionResult before = c.prediction();
            c.ride();
            PredictionResult ridden = c.prediction();
            assertNotSame(before, ridden, "the boat move committed no prediction");
            c.rejectedEnd();
            assertSame(ridden, c.prediction());
            c.ride();
            c.end();
            boolean fresh = c.prediction() != ridden;
            List<Decoded> frames = c.frames();
            assertEquals(2, frames.size());
            aligned(frames);
            rejected(frames.get(0));
            predicted(frames.get(0));
            if (fresh) predicted(frames.get(1));
            else unpredicted(frames.get(1));
        }
    }

    @Test
    void rejectedThenImmediateLeave() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.rejectedEnd();
            c.leave();
            List<Decoded> frames = c.frames();
            List<IntakeMessage.KindCase> kinds = c.probe.kinds();
            assertEquals(IntakeMessage.KindCase.LEAVE, kinds.get(kinds.size() - 1));
            Decoded first = frames.get(0);
            assertFalse(first.verdict().getMissing());
            assertEquals(first.seq(), first.verdict().getTickEndSeq());
            rejectedUnpredicted(first);
            assertEquals(1, first.count("MultiActionsD"));
            assertEquals(1, total(frames, "MultiActionsD"));
        }
    }

    @Test
    void rejectedAttackThenLeave() throws Exception {
        try (Client c = client()) {
            c.attack(FIRST);
            c.web(0);
            c.rejectedEnd();
            c.attack(FIRST);
            c.leave();
            List<Decoded> frames = c.frames();
            Decoded first = frames.get(0);
            assertFalse(first.verdict().getMissing());
            assertEquals(first.seq(), first.verdict().getTickEndSeq());
            rejectedUnpredicted(first);
            assertEquals(1, total(frames, "MultiActionsD"));
            for (Decoded frame : frames.subList(1, frames.size())) {
                assertTrue(frame.verdict().getMissing(), "the unended tick goes as missing");
            }
        }
    }

    /** Rejections on both sides of the 600-frame engine keyframes stay aligned and unpredicted. */
    @Test
    void rejectionsAtKeyframeBoundaries() throws Exception {
        try (Client c = client()) {
            List<Integer> rejectedAt = List.of(597, 598, 599, 600, 601, 1197, 1198, 1199, 1200, 1201);
            for (int i = 0; i < 1210; i++) {
                if (rejectedAt.contains(i)) c.rejectedEnd();
                else c.end();
            }
            List<Decoded> frames = c.frames();
            assertEquals(1210, frames.size());
            aligned(frames);
            for (int at : rejectedAt) rejectedUnpredicted(frames.get(at));
            for (int at : List.of(602, 1202)) predicted(frames.get(at));
        }
    }

    /** Frames the socket refused: the next frame opens with a GAP and its engine restated, aligned throughout. */
    @Test
    void gapAroundARejection() throws Exception {
        try (Client c = client()) {
            c.end();
            c.probe.accepting(false);
            c.end();
            c.probe.accepting(true);
            c.attack(FIRST);
            c.web(0);
            c.rejectedEnd();
            c.probe.accepting(false);
            c.rejectedEnd();
            c.probe.accepting(true);
            c.end();
            c.end();
            List<Decoded> frames = c.frames();
            aligned(frames);
            List<Long> seqs = frames.stream().map(Decoded::seq).toList();
            long base = seqs.get(0);
            assertEquals(List.of(base, base + 2, base + 4, base + 5), seqs);
            assertTrue(frames.get(1).gap());
            rejectedUnpredicted(frames.get(1));
            assertEquals(1, frames.get(1).count("MultiActionsD"));
            assertTrue(frames.get(2).gap());
            for (String check : List.of("MultiActionsD", "Timer"))
                assertEquals(0, frames.get(2).count(check));
        }
    }
}
