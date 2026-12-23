package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.type.AutoClickCheck;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A held use key repeating bone meal onto a crop, through the receive listeners: BoneMealItem#useOn succeeds on a
 * crop that can grow and Minecraft#startUseItem swings, and it passes on stone without a swing.
 */
class AutoclickerLimitHeldUseKeyRouteTest {
    private static final String REPEAT_USES_PER_TICK =
            "2121212121211221212112121212121212121212121212121212121212121212121212121121212121212121212121212121"
                    + "2121212121211212121212121212121212121212121212112122121121212121212121212121212121212121211212122";
    /**
     * The uses in each tick of a recorded 26.2 client with bone meal in both hands: s swings, p passes with both hands
     * (use_item_on and use_item of the main hand, use_item_on of the off hand).
     */
    private static final String RECORDED_USES =
            "s,s,ss,s,ss,s,ss,s,ss,s,ss,p,ss,s,ss,s,ss,s,ss,s,ss,s,ss,s,ss,s,ss,s,ss,s,ss,s,ss,s,ss,"
                    + "p,ss,p,ss,s,ss,s,ss,p,ss,s,ss,s,ss,s,ss,p,ss,s,ss,s,ss,s,ss,p,ss,s,ss,s,ss,s,ss,p,ss,s,"
                    + "ss,s,ss,s,ss,p,ss,s,ss,s,ss,s,ss,p,ss,s,ss,p,ss,s,ss,p,ss,s,ss,s,ss,s,ss,s,ss,s,ss,s,ss,"
                    + "s,ss,s,ss,s,ss,s,ss,s,ss,s,ss,p,ss,s,ss,s,ss,s,ss,s,ss,s,ss,p,ss,s,ss,s,ss,s,ss,p,ss,s,"
                    + "ss,s,ss,p";
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final BlockPos CROP = new BlockPos(0, JavaTickFixture.FLOOR_Y, 2);
    private static final BlockPos STONE = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, -2);

    @Test
    void aHeldUseKeyOnACropIsNotAnAutoclicker() throws Exception {
        try (var f = fixture()) {
            holdUse(f, CROP, false);
            assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
        }
    }

    /** Minecraft#startUseItem swings for no hand when each passes, and the held key goes on repeating. */
    @Test
    void aHeldUseKeyWhoseUsesPassInSomeTicksIsNotAnAutoclicker() throws Exception {
        for (ClientVersion client : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_2}) {
            try (var f = fixture(ProtocolVersion.V1_21_11, client)) {
                for (String uses : RECORDED_USES.split(",")) useTick(f, uses);
                assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations, client.name());
            }
        }
    }

    /** Ticks without a use lie off every repeat rate, whatever the other ticks hold. */
    @Test
    void clicksWithTicksOfNoUseBetweenThemStillCount() throws Exception {
        try (var f = fixture(ProtocolVersion.V1_21_11, ClientVersion.V_26_2)) {
            for (String uses : RECORDED_USES.split(",")) useTick(f, uses.equals("p") ? "" : uses);
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    /** Uses that pass count into the repeat rate, so they fill no tick past the fastest key repeat. */
    @Test
    void usesThatPassAboveTheRepeatRateStillCount() throws Exception {
        for (String extra : new String[] {"sp", "sspp"}) {
            try (var f = fixture(ProtocolVersion.V1_21_11, ClientVersion.V_26_2)) {
                for (int tick = 0; tick < 200; tick++) useTick(f, extra.length() == 2 && tick % 2 == 0 ? "ss" : extra);
                assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0, extra);
            }
        }
    }

    /**
     * A recorded 1.21.11 client that stalled for three seconds with the key held: the press, a use every fourth tick,
     * the key repeat, and the 60 queued ticks at once. DumbTimer rejects the 23rd of them and the tick in which the
     * client accepts its correction, and corrects it again. The key goes up 35 ticks later.
     */
    @Test
    void aHeldUseKeyThroughAStallIsNotAnAutoclicker() throws Exception {
        for (ClientVersion client : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_2}) {
            assertEquals(0, stalledHold(client, true, false), client.name());
        }
    }

    /** Queued ticks past real time are more ticks than the client ran. */
    @Test
    void usesAmongTickEndsPastRealTimeStillCount() throws Exception {
        for (ClientVersion client : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_2}) {
            assertTrue(stalledHold(client, false, false) > 0, client.name());
        }
    }

    @Test
    void attacksOfAHeldKeyThroughAStallStillCount() throws Exception {
        for (ClientVersion client : new ClientVersion[] {ClientVersion.V_1_21_11, ClientVersion.V_26_2}) {
            assertTrue(stalledHold(client, true, true) > 0, client.name());
        }
    }

    private static double stalledHold(ClientVersion client, boolean withinRealTime, boolean attacks) throws Exception {
        try (var f = fixture(ProtocolVersion.MODEL, client)) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(STANDING, Vec3.ZERO));
            f.move(STANDING, true);
            heldTick(f, 0, attacks);
            // The client holds a chunk from the first ping it answers.
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
            for (char uses : "10001000101".toCharArray()) heldTick(f, uses - '0', attacks);
            int ticks = 0;
            while (ticks < 37) heldTick(f, 1 + ticks++ % 2, attacks);
            rejectedTick(f, 1 + ticks++ % 2, withinRealTime, attacks);
            while (ticks < 75) heldTick(f, 1 + ticks++ % 2, attacks);
            acceptCorrection(f);
            rejectedTick(f, 1 + ticks++ % 2, withinRealTime, attacks);
            while (ticks < 111) heldTick(f, 1 + ticks++ % 2, attacks);
            heldTick(f, 0, attacks);
            return f.player.checkManager.getCheck(AutoclickerLimit.class).violations;
        }
    }

    /** A tick whose end is past DumbTimer's backlog limit, and past real time as well unless {@code withinRealTime}. */
    private static void rejectedTick(JavaTickFixture f, int uses, boolean withinRealTime, boolean attacks)
            throws Exception {
        var backlog = f.player.checkManager.getListener(DumbTimer.class);
        uses(f, uses, attacks);
        JavaTickFixture.setField(DumbTimer.class, backlog, "limitAbuseOverPing", 1_000_000_000L);
        JavaTickFixture.setField(DumbTimer.class, backlog, "balance", (double) System.nanoTime());
        JavaTickFixture.setField(
                AbstractTimerCheck.class,
                f.player.checkManager.getCheck(TimerCheck.class),
                "timerBalanceRealTime",
                System.nanoTime() + (withinRealTime ? -1_000_000_000L : 1_000_000_000L));
        int before = f.player.packetStateData.acceptedClientTick;
        f.fixture.channel.writeInbound(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
        assertEquals(before, f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
        assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
    }

    /** ClientPacketListener#handleMovePlayer for the correction in flight. */
    private static void acceptCorrection(JavaTickFixture f) {
        for (TeleportData teleport : List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports)) {
            f.pongThrough(teleport.getTransaction());
            Vec3 at = teleport.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    teleport.getTeleportId(),
                    new Vec3d(at.x, at.y, at.z),
                    teleport.getFinalYaw(),
                    teleport.getFinalPitch());
            var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
            new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
            f.listener.onAcceptTeleportation(event, f.player, packet);
        }
        assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
    }

    private static void heldTick(JavaTickFixture f, int uses, boolean attacks) throws Exception {
        f.resetTimerBalances();
        uses(f, uses, attacks);
        endTick(f);
    }

    /** Uses on the crop, or an attack key's swings. */
    private static void uses(JavaTickFixture f, int uses, boolean attacks) {
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
        for (int i = 0; i < uses; i++) {
            if (!attacks) f.useItemOn(CROP, Direction.UP);
            swing(f);
        }
    }

    @Test
    void attacksOfAHeldKeyBetweenUsesThatPassStillCount() throws Exception {
        try (var f = fixture(ProtocolVersion.V1_21_11, ClientVersion.V_26_2)) {
            for (String uses : RECORDED_USES.split(",")) {
                f.resetTimerBalances();
                for (int i = 0; i < uses.length(); i++) {
                    passUse(f);
                    swing(f);
                }
                endTick(f);
            }
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    /**
     * Before 26.3, ClientPacketListener#handleAnimate swings the local player for a self animate the server sends, at the
     * start of the client's next tick; those swings are not clicks and leave the run unbroken.
     */
    @Test
    void aHeldUseKeyAnsweringSelfAnimatesIsNotAnAutoclicker() throws Exception {
        try (var f = fixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            holdUse(f, CROP, true);
            assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
        }
    }

    /** KeyboardHandler#keyPress clicks the key mapping on every repeat in each of these versions. */
    @Test
    void aHeldUseKeyRepeatsOnEveryClientThatSendsTickEnds() throws Exception {
        for (ClientVersion client : new ClientVersion[] {
            ClientVersion.V_1_21_2, ClientVersion.V_1_21_9, ClientVersion.V_26_1, ClientVersion.V_26_2
        }) {
            try (var f = fixture(ProtocolVersion.V1_21_11, client)) {
                holdUse(f, CROP, true);
                assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations, client.name());
            }
            try (var f = fixture(ProtocolVersion.V1_21_11, client)) {
                holdUse(f, STONE, false);
                assertTrue(
                        f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0, client.name());
            }
        }
    }

    /**
     * ServerGamePacketListenerImpl#checkLimit leaves uses unhandled at a repeat rate above its own; the engine withholds
     * them, and the client has swung for each.
     */
    @Test
    void aHeldUseKeyTheServerLimitsIsNotAnAutoclicker() throws Exception {
        for (BlockPos target : new BlockPos[] {CROP, STONE}) {
            try (var f = fixture()) {
                f.player.blockActionReconciler.serverUseThreshold(60_000, true);
                holdUse(f, target, false);
                assertTrue(f.player.blockActionReconciler.serverLimitsUse(), "no use was withheld");
                double violations = f.player.checkManager.getCheck(AutoclickerLimit.class).violations;
                assertEquals(target == STONE, violations > 0, target + " " + violations);
            }
        }
    }

    /**
     * Minecraft#startUseItem tries the main hand first: the empty hand passes on the crop, and the off hand's bone meal
     * succeeds and swings.
     */
    @Test
    void aHeldOffHandUseKeyTheServerLimitsIsNotAnAutoclicker() throws Exception {
        try (var f = fixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            f.player.blockActionReconciler.serverUseThreshold(60_000, true);
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            for (char uses : REPEAT_USES_PER_TICK.toCharArray()) {
                storage.setItem(Inventory.SLOT_OFFHAND, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
                f.resetTimerBalances();
                for (int i = 0; i < uses - '0'; i++) {
                    f.useItemOn(Hand.MAIN_HAND, CROP, Direction.UP);
                    f.useItemOn(Hand.OFF_HAND, CROP, Direction.UP);
                    swing(f, Hand.OFF_HAND);
                }
                endTick(f);
            }
            assertTrue(f.player.blockActionReconciler.serverLimitsUse(), "no use was withheld");
            assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
        }
    }

    @Test
    void swingsBesideUsesTheServerLimitsStillCount() throws Exception {
        try (var f = fixture()) {
            f.player.blockActionReconciler.serverUseThreshold(60_000, true);
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            for (int tick = 0; tick < 200; tick++) {
                storage.setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
                f.resetTimerBalances();
                f.useItemOn(CROP, Direction.UP);
                swing(f);
                swing(f);
                endTick(f);
            }
            assertTrue(f.player.blockActionReconciler.serverLimitsUse(), "no use was withheld");
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    /** The timer cancels a tick end past real time where it may cancel packets, and an observer lets it through. */
    @Test
    void clicksAmongTickEndsPastRealTimeStillCount() throws Exception {
        for (boolean observeOnly : new boolean[] {false, true}) {
            try (var f = fixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", observeOnly);
                f.player.checkManager.getCheck(TimerCheck.class).resetTimerWindow();
                for (int tick = 0; tick < 200; tick++) {
                    swing(f);
                    endTick(f);
                }
                assertTrue(
                        f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0,
                        "observe-only " + observeOnly);
            }
        }
    }

    /** A client that answers every ping late spends the delay once. */
    @Test
    void clicksAmongSurplusTickEndsOfALateClientStillCount() throws Exception {
        for (boolean observeOnly : new boolean[] {false, true}) {
            try (var f = fixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", observeOnly);
                f.player.checkManager.getCheck(TimerCheck.class).resetTimerWindow();
                var check = f.player.checkManager.getCheck(AutoclickerLimit.class);
                long late = TimeUnit.SECONDS.toNanos(2);
                for (String clock : new String[] {"clientClock", "clickedUntil"}) {
                    JavaTickFixture.setField(AutoClickCheck.class, check, clock, System.nanoTime() - late);
                }
                for (int tick = 0; tick < 300; tick++) {
                    JavaTickFixture.setField(
                            CultPlayer.class, f.player, "playerClockAtLeast", System.nanoTime() - late);
                    swing(f);
                    endTick(f);
                }
                assertTrue(check.violations > 0, "observe-only " + observeOnly);
            }
        }
    }

    @Test
    void swingsAfterUsesThatPassStillCount() throws Exception {
        try (var f = fixture()) {
            holdUse(f, STONE, false);
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    private static void holdUse(JavaTickFixture f, BlockPos target, boolean animates) throws Exception {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        var chars = REPEAT_USES_PER_TICK.toCharArray();
        for (int tick = 0; tick < chars.length; tick++) {
            storage.setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
            f.resetTimerBalances();
            if (animates && tick % 6 == 5) {
                echo(f);
                echo(f);
            }
            for (int i = 0; i < chars[tick] - '0'; i++) {
                f.useItemOn(target, Direction.UP);
                swing(f);
            }
            // LocalPlayer#sendPosition sends the unchanged position every 20 ticks.
            if (tick % 20 == 19) f.move(STANDING, true);
            endTick(f);
        }
    }

    /** One tick of uses with bone meal in both hands: s succeeds on the crop, p passes on the stone. */
    private static void useTick(JavaTickFixture f, String uses) throws Exception {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
        storage.setItem(Inventory.SLOT_OFFHAND, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
        f.resetTimerBalances();
        for (char use : uses.toCharArray()) {
            if (use == 'p') {
                passUse(f);
            } else {
                f.useItemOn(CROP, Direction.UP);
                swing(f);
            }
        }
        endTick(f);
    }

    private static void passUse(JavaTickFixture f) {
        f.useItemOn(Hand.MAIN_HAND, STONE, Direction.UP);
        f.useItem(Hand.MAIN_HAND, f.player.xRot, f.player.yRot);
        f.useItemOn(Hand.OFF_HAND, STONE, Direction.UP);
    }

    private static void endTick(JavaTickFixture f) {
        f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
    }

    /** A main-hand self animate between its pings, which the client answers, swinging while it handles the animate. */
    private static void echo(JavaTickFixture f) {
        ByteBuf frame = f.fixture.id(ClientboundPackets.ANIMATE, "animate");
        Wire.writeVarInt(frame, f.player.entityID);
        frame.writeByte(0);
        f.fixture.channel.write(frame);
        f.fixture.channel.flush();
        f.fixture.channel.releaseOutbound();
        int response = f.player.lastTransactionSent.get();
        pong(f, response - 1);
        swing(f);
        pong(f, response);
    }

    private static void pong(JavaTickFixture f, int transaction) {
        for (int id = f.player.lastTransactionReceived.get() + 1; id <= transaction; id++) {
            Integer wireId = f.player.wireIdOf(id);
            assertNotNull(wireId, "ping " + id + " was sent");
            f.fixture.channel.writeInbound(f.fixture.pong(wireId));
        }
    }

    /** LocalPlayer#swing's main-hand ServerboundSwingPacket; from 26.3 a punch. */
    private static void swing(JavaTickFixture f) {
        swing(f, Hand.MAIN_HAND);
    }

    private static void swing(JavaTickFixture f, Hand hand) {
        if (f.fixture.data.version().atLeast(ProtocolVersion.V26_3)) {
            f.fixture.forward(f.fixture.id(ServerboundPackets.SWING, "punch"));
            return;
        }
        ByteBuf frame = f.fixture.id(ServerboundPackets.SWING, "swing");
        Wire.writeVarInt(frame, hand.ordinal());
        f.fixture.forward(frame);
    }

    private static JavaTickFixture fixture() throws Exception {
        return fixture(ProtocolVersion.MODEL, ClientVersion.V_26_3);
    }

    private static JavaTickFixture fixture(ProtocolVersion decoded, ClientVersion client) throws Exception {
        OfflineCultTestBootstrap.installConfig();
        var f = decoded == ProtocolVersion.MODEL
                ? new JavaTickFixture(decoded, client)
                : JavaTickFixture.olderHost(decoded, client);
        f.player.nettyScheduler.removeScheduler();
        f.fixture.channel.runPendingTasks();
        var selfMetadata = new PacketSelfMetadataListener();
        f.fixture.registrar.register(routes -> {
            routes.send(ClientboundPackets.ANIMATE, PacketListenerPriority.HIGH, selfMetadata::onAnimate);
            f.listener.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
            routes.registerReceiveListener(PacketListenerPriority.LOW, f.listener);
            routes.registerListener(PacketListenerPriority.LOWEST, new PacketPingListener());
        });
        f.player.recordProvenance(true);
        var registry = DataTables.defaults().registry();
        f.player.compensatedWorld.updateBlock(CROP.offset(0, -1, 0), BlockIds.FARMLAND.defaultState());
        f.player.compensatedWorld.updateBlock(CROP, registry.block("minecraft:wheat").defaultState());
        f.place(STANDING, Vec3.ZERO);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
