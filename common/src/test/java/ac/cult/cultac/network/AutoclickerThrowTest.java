package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.autoclicker.AutoclickerThrow;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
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
import org.junit.jupiter.api.Test;

/** Items a mod throws for the player flag; a vanilla client's uses do not. */
class AutoclickerThrowTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final String BOTTLE = "minecraft:experience_bottle";
    private static final int IDLE = 200;
    private static final ClientVersion[] VERSIONS = {
        ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3
    };

    @Test
    void cadenceCaseA() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE - 9);
            assertEquals(0, c.check.getViolations());
            c.idle(10);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void cadenceIsNotFlaggedWhileExperimentalChecksAreOff() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            f.player.setExperimentalChecks(false);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void singleThrowCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            c.tick(Throw.TAIL, true);
            c.tick(Throw.NONE, true);
            c.idle(IDLE - 2);
            assertEquals(0, c.check.getViolations());
            c.idle(2);
            assertEquals(1, c.check.getViolations());
        }
    }

    /** A use key's throw in a tick whose end a timer rejects; Minecraft#runTick answers the next pings after it. */
    @Test
    void aThrowInATickWhoseEndIsRejectedDoesNotFlag() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                var c = new Client(f, BOTTLE);
                c.idle(1);
                c.useInTick(false);
                c.swing();
                c.rejectedTickEnd();
                c.pong();
                c.idle(IDLE + 2);
                assertEquals(0, c.check.getViolations(), version.name());
            }
        }
    }

    @Test
    void aThrowInATickWhoseMovementIsRejectedDoesNotFlag() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                var c = new Client(f, BOTTLE);
                c.idle(1);
                c.useInTick(false);
                c.swing();
                c.rejectedMovement();
                c.rejectedTickEnd();
                c.pong();
                c.idle(IDLE + 2);
                assertEquals(0, c.check.getViolations(), version.name());
            }
        }
    }

    @Test
    void aThrowOutsideATickStillFlagsWhenTheNextTickIsRejected() throws Exception {
        for (boolean movement : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                var c = new Client(f, BOTTLE);
                c.tick(Throw.TAIL_FRAMED, true);
                if (movement) c.rejectedMovement();
                c.rejectedTickEnd();
                c.idle(IDLE + 2);
                assertEquals(1, c.check.getViolations(), "movement " + movement);
            }
        }
    }

    @Test
    void aThrowOutsideATickStillFlagsAfterARejectedTick() throws Exception {
        for (boolean movement : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                var c = new Client(f, BOTTLE);
                c.idle(1);
                if (movement) c.rejectedMovement();
                c.rejectedTickEnd();
                if (movement) {
                    // The Timer sets the client back, and it accepts.
                    c.teleport();
                    c.acceptTeleport(c.yaw);
                    c.tick(Throw.NONE, false);
                }
                c.use(c.yaw);
                c.swing();
                c.pong();
                c.idle(IDLE + 2);
                assertEquals(1, c.check.getViolations(), "movement " + movement);
            }
        }
    }

    @Test
    void singleThrowFrameInputCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            c.tick(Throw.TAIL, true);
            c.tick(Throw.NONE, true);
            c.idle(IDLE - 10);
            c.swing();
            c.pong();
            c.tick(Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void framedThrowCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL_FRAMED : Throw.NONE, false);
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void keepAliveCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 63; t++) c.tick(t % 21 == 0 ? Throw.TAIL_AFTER_KEEP_ALIVE : Throw.NONE, false);
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void recordedThrowsCaseA() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            var c = new Client(f, "minecraft:wind_charge");
            for (int t = 368; t <= 600; t++) {
                c.tick(t == 368 || t == 373 || t == 560 ? Throw.TAIL_FRAMED : Throw.NONE, true);
            }
            assertEquals(2, c.check.getViolations());
            c.idle(IDLE);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void recordedThrowsCaseB() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            var c = new Client(f, BOTTLE);
            int[] inTick = {6953, 6961, 6973, 6984};
            int[] tail = {6954, 6962, 6963, 6964, 6974, 6975, 6985, 6986};
            for (int t = 6953; t <= 6995; t++) {
                c.yaw += 1.5f;
                if (contains(inTick, t)) c.use(c.yaw);
                c.posRot();
                c.tickEnd();
                if (contains(tail, t)) {
                    c.use(c.yaw);
                    c.pong();
                }
            }
            assertEquals(0, c.check.getViolations());
            c.idle(IDLE);
            assertEquals(8, c.check.getViolations());
        }
    }

    @Test
    void recordedThrowsCaseC() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var c = new Client(f, "minecraft:wind_charge");
            for (int t = 0; t <= 249; t++) {
                if (t == 206) c.useInTick(true);
                c.tick(t == 208 || t == 210 ? Throw.TAIL_FRAMED : Throw.NONE, true);
            }
            assertEquals(0, c.check.getViolations());
            c.idle(IDLE);
            assertEquals(2, c.check.getViolations());
        }
    }

    private static boolean contains(int[] ticks, int tick) {
        for (int t : ticks) if (t == tick) return true;
        return false;
    }

    @Test
    void cadenceCaseB() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 6; t++) c.tick(t % 2 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void cadenceCaseC() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 63; t++) c.tick(t % 21 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void cadenceCaseD() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 4; t++) c.tick(t < 3 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void cadenceCaseE() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 12; t++) {
                if (t % 4 == 2) c.useInTick(true);
                c.tick(t % 4 == 0 ? Throw.TAIL : Throw.NONE, true);
            }
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void cadenceCaseF() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 12; t++) c.tick(t % 4 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(1, c.check.getViolations());
        }
    }

    @Test
    void carriedItemCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) {
                c.tick(Throw.NONE, true);
                if (t % 3 == 0) {
                    c.carry();
                    c.use(c.yaw);
                    c.swing();
                }
            }
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void offHandCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, "minecraft:stone_sword");
            c.hold(Inventory.SLOT_OFFHAND, "minecraft:wind_charge");
            for (int t = 0; t < 9; t++) {
                c.tick(Throw.NONE, true);
                if (t % 3 == 0) c.use(Hand.OFF_HAND, c.yaw);
            }
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void noSwingCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, "minecraft:wind_charge");
            for (int t = 0; t < 9; t++) {
                c.tick(Throw.NONE, true);
                if (t % 3 == 0) {
                    c.use(c.yaw);
                    c.pong();
                }
            }
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void teleportAcknowledgementCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) {
                if (t % 3 == 0) {
                    c.teleport();
                    c.acceptTeleport(c.yaw + 40.0f);
                    c.pos();
                    c.tickEnd();
                    c.use(c.yaw);
                    c.swing();
                } else {
                    c.tick(Throw.NONE, true);
                }
            }
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void heldUseKeyCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 40; t++) {
                if (t % 4 == 0) c.useInTick(t % 8 < 4);
                c.tick(Throw.NONE, t % 8 < 4);
            }
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void clicksWithinTicksCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 20; t++) {
                for (int i = 0; i <= t % 3; i++) c.useInTick(true);
                c.tick(Throw.NONE, true);
            }
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void useAfterFramePongCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 20; t++) {
                c.pong();
                c.use(c.yaw);
                c.pos();
                c.tickEnd();
            }
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void twoTicksOfOneFrameCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 20; t++) {
                c.pong();
                c.use(c.yaw);
                c.tickEnd();
                c.use(c.yaw);
                c.tickEnd();
            }
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void teleportCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) {
                c.tick(Throw.NONE, true);
                if (t % 3 == 0) {
                    c.teleport();
                    c.use(c.yaw);
                    c.swing();
                }
            }
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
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
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void itemCase() throws Exception {
        for (String item : new String[] {"minecraft:ender_pearl", "minecraft:bread"}) {
            try (var f = new JavaTickFixture()) {
                var c = new Client(f, item);
                for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
                c.idle(IDLE + 1);
                assertEquals(0, c.check.getViolations(), item);
            }
        }
    }

    @Test
    void useAfterUseOnCase() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) {
                c.tick(Throw.NONE, true);
                if (t % 3 == 0) {
                    f.player.clientTickOrder.received(ServerboundPackets.USE_ITEM_ON);
                    c.use(c.yaw);
                }
            }
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void frameInputCaseA() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(90);
            c.use(c.yaw + 0.5f);
            c.pong();
            c.tick(Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void frameInputCaseB() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            c.swing();
            c.pong();
            c.tick(Throw.NONE, true);
            c.idle(IDLE - 20);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void frameInputCaseC() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 41);
            c.swing();
            c.pong();
            c.tick(Throw.NONE, true);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void frameInputCaseD() throws Exception {
        try (var f = new JavaTickFixture()) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(150);
            c.swing();
            c.pong();
            c.tick(Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void clientVersionCaseA() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(0, c.check.getViolations());
        }
    }

    @Test
    void clientVersionCaseB() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void clientVersionCaseC() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
        }
    }

    @Test
    void clientVersionCaseD() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_1)) {
            var c = new Client(f, BOTTLE);
            for (int t = 0; t < 9; t++) c.tick(t % 3 == 0 ? Throw.TAIL : Throw.NONE, true);
            c.idle(IDLE + 1);
            assertEquals(3, c.check.getViolations());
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
        float yaw = 10.0f;
        final float pitch = 20.0f;
        int sequence;

        /** Stands at START holding {@code item} in the selected hotbar slot, having sent its rotation. */
        Client(JavaTickFixture f, String item) throws Exception {
            this.f = f;
            check = f.player.checkManager.getListener(AutoclickerThrow.class);
            check.setEnabled(true);
            f.player.setExperimentalChecks(true);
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
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 1_000_000_000L);
        }
    }
}
