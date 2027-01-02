package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Swings a client sends with no attack, dig or use ahead of them: a held keyboard key makes 33 of them a second. */
class AutoclickerLimitBareSwingTest {
    private static final ClientVersion[] VERSIONS = {
        ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_2, ClientVersion.V_26_3
    };
    /** The clients whose Player#drop swings. */
    private static final ClientVersion[] SWING_AT_DROPS = {
        ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_2
    };
    /** One key repeat every 30 ms, counted into ticks. */
    private static final int[] HELD_KEY = {2, 2, 1};

    private static final int[] FIFTY_A_SECOND = {3, 2};
    private static final int[] BURSTS = {4, 0, 0, 3, 1, 2};
    private static final int TICKS = 480;

    private long lastTickEnd = System.currentTimeMillis();

    private interface Swing {
        void send(JavaTickFixture f);
    }

    /** MultiPlayerGameMode#startDestroyBlock sends nothing where Player#blockActionRestricted. */
    @Test
    void aHeldAttackKeyAtABlockInAdventureModeIsNotAnAutoclicker() throws Exception {
        for (ClientVersion version : VERSIONS)
            assertEquals(
                    0,
                    violations(version, GameMode.ADVENTURE, HELD_KEY, AutoclickerLimitHeldUseKeyRouteTest::swing),
                    version.toString());
    }

    @Test
    void clicksNoHeldKeyMakesInAdventureModeStillCount() throws Exception {
        for (ClientVersion version : VERSIONS)
            for (int[] clicks : new int[][] {FIFTY_A_SECOND, BURSTS})
                assertTrue(
                        violations(version, GameMode.ADVENTURE, clicks, AutoclickerLimitHeldUseKeyRouteTest::swing) > 0,
                        version.toString());
    }

    @Test
    void bareSwingsInSurvivalStillCount() throws Exception {
        for (ClientVersion version : VERSIONS)
            assertTrue(
                    violations(version, GameMode.SURVIVAL, HELD_KEY, AutoclickerLimitHeldUseKeyRouteTest::swing) > 0,
                    version.toString());
    }

    private static final Swing DROP = f -> {
        f.dig(PlayerAction.DROP_ITEM, BlockPos.ZERO, Direction.DOWN);
        AutoclickerLimitHeldUseKeyRouteTest.swing(f);
    };

    /** Minecraft#handleKeybinds swings after each LocalPlayer#drop. */
    @Test
    void aHeldDropKeyIsNotAnAutoclicker() throws Exception {
        for (ClientVersion version : SWING_AT_DROPS)
            assertEquals(0, violations(version, GameMode.SURVIVAL, HELD_KEY, DROP), version.toString());
    }

    /** From 26.3 on MultiPlayerGameMode#dropItem sends no swing. */
    @Test
    void aSwingBehindADropOfAClientThatSendsNoneStillCounts() throws Exception {
        assertTrue(violations(ClientVersion.V_26_3, GameMode.SURVIVAL, HELD_KEY, DROP) > 0);
    }

    @SuppressWarnings("unchecked")
    private static Swing containerClick(WindowClickType clickType, int count, int button) {
        return f -> {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            f.player
                    .getInventory()
                    .inventory
                    .getSlot(14)
                    .set(ItemUtil.modelItems().stack("minecraft:dirt", count));
            AutoclickerLimitHeldUseKeyRouteTest.swing(f);
            var click = new InventoryClick(0, 0, 14, button, clickType, Map.of(), SimItemStack.EMPTY);
            var type = (PacketType<InventoryClick>)
                    f.fixture.registrar.scanner().runtime().typeForRecord(InventoryClick.class);
            f.player.checkManager.dispatchReceiveHandlers(f.event(type, click));
        };
    }

    /** Player#drop swings ahead of the container click that drops. */
    @Test
    void aHeldDropKeyInAContainerIsNotAnAutoclicker() throws Exception {
        for (ClientVersion version : SWING_AT_DROPS)
            for (int count : new int[] {1, 64})
                for (int button : new int[] {0, 1})
                    assertEquals(
                            0,
                            violations(
                                    version,
                                    GameMode.SURVIVAL,
                                    HELD_KEY,
                                    containerClick(WindowClickType.THROW, count, button)),
                            version + " " + count + " " + button);
    }

    @Test
    void swingsAheadOfAContainerClickThatDropsNothingStillCount() throws Exception {
        for (ClientVersion version : VERSIONS)
            assertTrue(
                    violations(version, GameMode.SURVIVAL, HELD_KEY, containerClick(WindowClickType.PICKUP, 64, 0)) > 0,
                    version.toString());
    }

    @Test
    void swingsNoContainerClickFollowsStillCount() throws Exception {
        Swing swing = f -> {
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            AutoclickerLimitHeldUseKeyRouteTest.swing(f);
        };
        for (ClientVersion version : VERSIONS)
            assertTrue(violations(version, GameMode.SURVIVAL, HELD_KEY, swing) > 0, version.toString());
    }

    private double violations(ClientVersion version, GameMode mode, int[] perTick, Swing swing) throws Exception {
        try (var f = AutoclickerLimitHeldUseKeyRouteTest.fixture(ProtocolVersion.V1_21_11, version)) {
            f.player.gamemode = mode;
            var check = f.player.checkManager.getCheck(AutoclickerLimit.class);
            for (int tick = 0; tick < TICKS; tick++) {
                for (int i = 0; i < perTick[tick % perTick.length]; i++) swing.send(f);
                long now = System.currentTimeMillis();
                AutoclickerLimitStalledConnectionTest.shift(f.player, check, 50 - (now - lastTickEnd));
                lastTickEnd = now;
                JavaTickFixture.setField(CultPlayer.class, f.player, "playerClockAtLeast", System.nanoTime());
                f.resetTimerBalances();
                f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            }
            return check.violations;
        }
    }
}
