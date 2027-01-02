package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerThrow;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundKeepAlive;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Items a mod throws for the player flag; a vanilla client's uses do not. */
class AutoclickerThrowTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final String BOTTLE = "minecraft:experience_bottle";
    private static final int IDLE = 200;

    @Test
    void aThrowOutsideATickStillFlagsWhenTheNextTickIsRejected() throws Exception {
        for (boolean movement : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                var c = new Client(f, BOTTLE);
                c.tick(Throw.TAIL_FRAMED, true);
                if (movement) c.rejectedMovement();
                c.rejectedTickEnd();
                c.idle(IDLE + 2);
                assertEquals(1, c.flags, "movement " + movement);
            }
        }
    }

    @Test
    void keepAliveCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 63; t++) c.tick(t % 21 == 0 ? Throw.TAIL_AFTER_KEEP_ALIVE : Throw.NONE, false);
            c.idle(IDLE + 1);
            assertEquals(3, c.flags);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_26_3", "V_26_4", "V_26_4_1"})
    void cadenceCaseC(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 63; t++) c.tick(t % 21 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(3, c.flags);
        }
    }

    @Test
    void cadenceCaseF() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 12; t++) c.tick(t % 4 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(1, c.flags);
        }
    }

    /** The checks were off while the client ran the rest of the tick and turned. */
    @Test
    void aUseAheadOfAStopDoesNotFlagBehindIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            c.useInTick(false);
            c.check.serverLeft(true);
            c.pong();
            c.idle(IDLE + 2);
            assertEquals(0, c.flags);
        }
    }

    /** Flags of a check on trial reach no alert and no punishment. */
    @Test
    void aFlagCountsNoViolation() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            c.tick(Throw.TAIL_FRAMED, true);
            c.idle(IDLE + 2);
            assertEquals(1, c.flags);
            assertEquals(0, c.check.getViolations());
        }
    }

    /** Minecraft#handleKeybinds throws within the tick, as fast as the key is clicked. */
    @Test
    void throwsOfAClickedKeyDoNotFlag() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 60; t++) {
                boolean turn = t % 2 == 0;
                for (int click = 0; click <= t % 3; click++) {
                    c.useInTick(turn);
                    c.swing();
                }
                c.tick(Throw.NONE, turn);
                c.pong();
            }
            c.idle(IDLE + 2);
            assertEquals(0, c.flags);
        }
    }

    @Test
    void riderCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) {
                c.vehicleMove();
                c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            }
            c.idle(IDLE + 1);
            assertEquals(0, c.flags);
        }
    }

    private enum Throw {
        NONE,
        // Sent after the tick end with a swing
        TAIL,
        // As TAIL, then a pong
        TAIL_FRAMED,
        // As TAIL_FRAMED, after a keep_alive answered on the network thread
        TAIL_AFTER_KEEP_ALIVE
    }

    private static final class Client {
        final JavaTickFixture f;
        final AutoclickerThrow check;
        int flags;
        float yaw = 10.0f;
        final float pitch = 20.0f;
        int sequence;

        /** Stands at START holding {@code item} in the selected hotbar slot, having sent its rotation. */
        Client(JavaTickFixture f, String item) throws Exception {
            this.f = f;
            check = f.player.checkManager.getListener(AutoclickerThrow.class);
            // No punishments group holds it on any network that runs skip-unheld-checks.
            check.hold(false, true);
            assertTrue(check.runs());
            f.player.observer = new PlayerObserver() {
                @Override
                public void flagged(Check flagged, double violations, Supplier<String> verbose) {
                    if (flagged != check) return;
                    flags++;
                    assertEquals(item, verbose.get());
                }
            };
            hold(Inventory.HOTBAR_OFFSET, item);
            f.player.getInventory().selectHotbarSlot(0);
            f.place(START, Vec3.ZERO);
            posRot();
            tickEnd();
        }

        void hold(int storageSlot, String item) {
            var inventory = f.player.getInventory();
            var slot = new InventoryPackets.Slot(
                    0,
                    1,
                    inventory.inventory.menuSlotForStorage(storageSlot),
                    ItemUtil.modelItems().stack(item, 16));
            var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, slotType(), slot, false);
            inventory.onContainerSetSlot(event, f.player, slot);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        @SuppressWarnings("unchecked")
        private static PacketType<InventoryPackets.Slot> slotType() {
            return (PacketType<InventoryPackets.Slot>) TestProtocolRuntime.catalog().stream()
                    .filter(type -> type.recordClass() == InventoryPackets.Slot.class)
                    .findFirst()
                    .orElseThrow();
        }

        /** One client tick that sends its rotation, turned or not, then the throw after its tick end. */
        void tick(Throw tail, boolean turn) throws Exception {
            if (turn) yaw += 1.5f;
            posRot();
            tickEnd();
            if (tail == Throw.NONE) return;
            if (tail == Throw.TAIL_AFTER_KEEP_ALIVE) keepAlive();
            use(yaw);
            swing();
            if (tail != Throw.TAIL) pong();
        }

        void idle(int ticks) throws Exception {
            for (int i = 0; i < ticks; i++) tick(Throw.NONE, false);
        }

        /** A use key's use_item, sent within the next tick at the rotation that tick sends. */
        void useInTick(boolean turn) {
            use(turn ? yaw + 1.5f : yaw);
        }

        void use(float useYaw) {
            use(Hand.MAIN_HAND, useYaw);
        }

        void use(Hand hand, float useYaw) {
            var packet = new ServerboundUseItem(hand, ++sequence, useYaw, pitch);
            check.onUseItem(f.event(ServerboundPackets.USE_ITEM, packet), f.player, packet);
        }

        void swing() {
            var packet = new ServerboundSwing(Hand.MAIN_HAND, SwingKind.SWING);
            check.onSwing(f.event(ServerboundPackets.SWING, packet), f.player, packet);
        }

        void carry() {
            f.event(ServerboundPackets.SET_CARRIED_ITEM, new ServerboundSetCarriedItem(0));
        }

        void keepAlive() {
            f.event(ServerboundPackets.KEEP_ALIVE, new ServerboundKeepAlive(++sequence));
        }

        /** A pong answering one of the server's pings. */
        void pong() {
            var packet = new ServerboundPong(++sequence);
            var event = f.event(ServerboundPackets.PONG, packet);
            event.setAcceptedTransactionResponse(true);
            check.onPong(event, f.player, packet);
        }

        /** The server teleports the player. */
        void teleport() {
            check.onPlayerPosition(null, f.player, null);
        }

        /** The 26.3 acknowledgement of a teleport that turned the client to {@code turnedYaw}. */
        void acceptTeleport(float turnedYaw) {
            yaw = turnedYaw;
            var packet = new ServerboundAcceptTeleportation(1, new Vec3d(START.x, START.y, START.z), yaw, pitch);
            check.onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
        }

        void vehicleMove() {
            f.player.clientTickOrder.received(ServerboundPackets.MOVE_VEHICLE);
            check.onMoveVehicle(null, f.player, null);
        }

        void posRot() {
            move(new ServerboundMovePlayer(START.x, START.y, START.z, yaw, pitch, true, false, true, true));
        }

        void pos() {
            move(new ServerboundMovePlayer(START.x, START.y, START.z, 0, 0, true, false, true, false));
        }

        private void move(ServerboundMovePlayer packet) {
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        }

        void tickEnd() throws Exception {
            f.resetTimerBalances();
            f.tickEnd();
        }

        /** The tick's movement, past the Timer's balance. */
        void rejectedMovement() throws Exception {
            timerAhead();
            var packet = new ServerboundMovePlayer(START.x, START.y, START.z, yaw, pitch, true, false, true, true);
            var event = f.event(ServerboundPackets.MOVE_PLAYER, packet);
            f.listener.onMovePlayer(event, f.player, packet);
            assertTrue(event.isTimerRejected(), "the movement was accepted");
        }

        /** The tick's end, past the Timer's balance. */
        void rejectedTickEnd() throws Exception {
            int before = f.player.packetStateData.acceptedClientTick;
            timerAhead();
            f.tickEnd();
            assertEquals(before, f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
            f.resetTimerBalances();
        }

        private void timerAhead() throws Exception {
            var timer = f.player.checkManager.getCheck(TimerCheck.class);
            timer.setEnabled(true);
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        }
    }
}
