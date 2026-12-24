package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.type.AutoClickCheck;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A held use key repeating bone meal onto a crop or cave vines, through the receive listeners: BoneMealItem#useOn
 * succeeds on a crop or cave vines that can grow and Minecraft#startUseItem swings, and it passes on stone without a
 * swing.
 */
class AutoclickerLimitHeldUseKeyRouteTest {
    private static final String REPEAT_USES_PER_TICK =
            "2121212121211221212112121212121212121212121212121212121212121212121212121121212121212121212121212121"
                    + "2121212121211212121212121212121212121212121212112122121121212121212121212121212121212121211212122";
    // Uses per client tick of a 26.2 client's held use key repeating bone meal onto cave vines.
    private static final String REPEAT_USES_PER_TICK_26_2 =
            "2121221122121212121212121212121212122112211221122121212121212122112211221122112212121212121212211221"
                    + "12211221122112212121212121212121221211221211221211221212121212211212122112212112212121212121212"
                    + "1221121221121221";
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
    private static final BlockPos VINES = new BlockPos(-2, JavaTickFixture.FLOOR_Y + 1, 0);
    private static final Vec3d TOP_FACE = new Vec3d(0.5, 1.0, 0.5);
    private static final Vec3d VINES_EAST_FACE = new Vec3d(0.9375, 0.29797714948654175, 0.5908486247062683);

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

    /** 26.1 and 26.2 KeyboardHandler#keyPress click the use mapping on every key repeat, as 26.3 does. */
    @ParameterizedTest
    @CsvSource({"V26_1, V_26_1", "V26_2, V_26_2"})
    void aHeldUseKeyOfAnOlder26ClientIsNotAnAutoclicker(ProtocolVersion decoded, ClientVersion client)
            throws Exception {
        try (var f = fixture(decoded, client)) {
            holdUse(f, VINES, Direction.EAST, VINES_EAST_FACE, true, REPEAT_USES_PER_TICK_26_2.toCharArray());
            assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
        }
    }

    /** KeyboardHandler#keyPress clicks the use mapping on every key repeat in each client that sends tick ends. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_4", "V_1_21_5", "V_1_21_6", "V_1_21_7", "V_1_21_9"})
    void aHeldUseKeyOfAnOlderClientThatSendsTickEndsIsNotAnAutoclicker(ClientVersion client) throws Exception {
        try (var f = fixture(ProtocolVersion.V1_21_11, client)) {
            holdUse(f, CROP, true);
            assertEquals(0, f.player.checkManager.getCheck(AutoclickerLimit.class).violations);
        }
        try (var f = fixture(ProtocolVersion.V1_21_11, client)) {
            holdUse(f, STONE, false);
            assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0);
        }
    }

    @Test
    void anIrregularUseMacroOfA26_2ClientStillCounts() throws Exception {
        try (var f = fixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            var random = new Random(7);
            var uses = new char[REPEAT_USES_PER_TICK_26_2.length()];
            for (int tick = 0; tick < uses.length; tick++) uses[tick] = (char) ('1' + random.nextInt(2));
            holdUse(f, VINES, Direction.EAST, VINES_EAST_FACE, false, uses);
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
                    f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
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
                    f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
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
        holdUse(f, target, Direction.UP, TOP_FACE, animates, REPEAT_USES_PER_TICK.toCharArray());
    }

    private static void holdUse(
            JavaTickFixture f, BlockPos target, Direction face, Vec3d cursor, boolean animates, char[] chars)
            throws Exception {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        int sequence = 0;
        for (int tick = 0; tick < chars.length; tick++) {
            storage.setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
            f.resetTimerBalances();
            if (animates && tick % 6 == 5) {
                echo(f);
                echo(f);
            }
            for (int i = 0; i < chars[tick] - '0'; i++) {
                var packet = new ServerboundUseItemOn(Hand.MAIN_HAND, target, face, cursor, false, false, ++sequence);
                f.listener.onUseItemOn(f.event(ServerboundPackets.USE_ITEM_ON, packet), f.player, packet);
                swing(f);
            }
            // LocalPlayer#sendPosition sends the unchanged position every 20 ticks.
            if (tick % 20 == 19) f.move(STANDING, true);
            f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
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
    static void swing(JavaTickFixture f) {
        swing(f, Hand.MAIN_HAND);
    }

    private static void swing(JavaTickFixture f, Hand hand) {
        if (f.fixture.data.version().atLeast(ProtocolVersion.V26_3)) {
            f.fixture.forward(f.fixture.id(ServerboundPackets.SWING, "punch"));
            return;
        }
        ByteBuf frame = f.fixture.id(ServerboundPackets.SWING, "swing");
        Wire.writeVarInt(frame, 0);
        f.fixture.forward(frame);
    }

    private static JavaTickFixture fixture() throws Exception {
        return fixture(ProtocolVersion.MODEL, ClientVersion.V_26_3);
    }

    static JavaTickFixture fixture(ProtocolVersion decoded, ClientVersion client) throws Exception {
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
        f.player.compensatedWorld.updateBlock(VINES.offset(0, 1, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(
                VINES, registry.block("minecraft:cave_vines_plant").defaultState());
        f.player.compensatedWorld.updateBlock(
                VINES.offset(0, -1, 0), registry.block("minecraft:cave_vines").defaultState());
        f.place(STANDING, Vec3.ZERO);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
