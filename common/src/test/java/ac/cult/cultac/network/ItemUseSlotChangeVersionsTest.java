package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

/**
 * A slot change during the use of a bow, a food or a shield, by client version. It ends a main-hand use on the client in
 * its own tick and on the server at the packet; an offhand use goes on.
 */
class ItemUseSlotChangeVersionsTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double SLOWED = (double) (0.98F * 0.2F) * (double) 0.1F;
    private static final int USED = 10;
    private static final int IN_FLIGHT = 6;

    private double z;
    private double velocity;

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,bow,MAIN_HAND",
        "V_1_21_11,golden_apple,MAIN_HAND",
        "V_1_21_11,shield,MAIN_HAND",
        "V_1_21_11,bow,OFF_HAND",
        "V_1_21_11,golden_apple,OFF_HAND",
        "V_1_21_11,shield,OFF_HAND",
        "V_26_2,bow,MAIN_HAND",
        "V_26_2,golden_apple,MAIN_HAND",
        "V_26_2,shield,MAIN_HAND",
        "V_26_2,bow,OFF_HAND",
        "V_26_2,golden_apple,OFF_HAND",
        "V_26_2,shield,OFF_HAND",
        "V_26_3,bow,MAIN_HAND",
        "V_26_3,golden_apple,MAIN_HAND",
        "V_26_3,shield,MAIN_HAND",
        "V_26_3,bow,OFF_HAND",
        "V_26_3,golden_apple,OFF_HAND",
        "V_26_3,shield,OFF_HAND"
    })
    void onlyAnOffhandUseGoesOnThroughASlotChange(ClientVersion version, String item, Hand hand) throws Exception {
        try (var f = using(version, item, hand)) {
            assertTrue(f.player.clientItemUse.hasObligation());
            f.selectHotbarSlot(1);
            assertEquals(hand == Hand.OFF_HAND, f.player.clientItemUse.hasObligation());
        }
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,bow", "V_1_21_11,golden_apple", "V_1_21_11,shield",
        "V_26_2,bow", "V_26_2,golden_apple", "V_26_2,shield",
        "V_26_3,bow", "V_26_3,golden_apple", "V_26_3,shield"
    })
    void walkingOnAfterTheSlotChangeIsNotSetBack(ClientVersion version, String item) throws Exception {
        try (var f = using(version, item, Hand.MAIN_HAND)) {
            for (int use = 0; use < 3; use++) {
                f.place(new Vec3(0.5, FLOOR_Y, z = -6), new Vec3(0, -0.0784000015258789, velocity = 0));
                for (int i = 0; i < USED; i++) tick(f, SLOWED);
                // Minecraft#handleKeybinds selects the slot; the next tick's ensureHasSentCarriedItem sends it.
                tick(f, WALK);
                f.selectHotbarSlot(1);
                for (int i = 0; i < IN_FLIGHT; i++) tick(f, WALK);
                assertFalse(setBack(f), "use " + use);
                ItemUseInventory.metadata(f.player, (byte) 0);
                f.selectHotbarSlot(0);
                tick(f, WALK);
                press(f, Hand.MAIN_HAND);
            }
        }
    }

    /**
     * The client stays slowed until it has handled the server's stop, {@code inFlight} ticks after the slot change, and
     * for {@code after} ticks more, as some clients do after LocalPlayer#stopUsingItem.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,bow,1,1", "V_1_21_11,golden_apple,3,5", "V_1_21_11,shield,8,10",
        "V_26_2,golden_apple,1,5", "V_26_2,shield,3,10", "V_26_2,bow,8,1",
        "V_26_3,shield,1,10", "V_26_3,bow,3,1", "V_26_3,golden_apple,8,5"
    })
    void aClientSlowedPastTheServersStopIsNotFlagged(ClientVersion version, String item, int inFlight, int after)
            throws Exception {
        try (var f = using(version, item, Hand.MAIN_HAND)) {
            for (int use = 0; use < 3; use++) {
                f.place(new Vec3(0.5, FLOOR_Y, z = -6), new Vec3(0, -0.0784000015258789, velocity = 0));
                for (int i = 0; i < USED; i++) assertAccepted(f, tick(f, SLOWED), "use tick " + i);
                f.selectHotbarSlot(1);
                for (int i = 0; i < inFlight; i++) assertAccepted(f, tick(f, SLOWED), "tick " + i + " before the stop");
                ItemUseInventory.metadata(f.player, (byte) 0);
                for (int i = 0; i < after; i++) assertAccepted(f, tick(f, SLOWED), "tick " + i + " after the stop");
                assertAccepted(f, tick(f, WALK), "walking");
                f.selectHotbarSlot(0);
                assertAccepted(f, tick(f, WALK), "back on the slot");
                press(f, Hand.MAIN_HAND);
            }
        }
    }

    private static void assertAccepted(JavaTickFixture f, PredictionResult result, String tick) {
        assertTrue(result.getFlags().isEmpty() && result.getOffset() < 1.0E-7D, tick + ": " + describe(result));
        assertFalse(setBack(f), tick + ": set back");
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,bow,MAIN_HAND,false",
        "V_1_21_11,bow,OFF_HAND,true",
        "V_26_2,golden_apple,MAIN_HAND,false",
        "V_26_2,golden_apple,OFF_HAND,true",
        "V_26_3,shield,MAIN_HAND,false",
        "V_26_3,shield,OFF_HAND,true"
    })
    void walkingUnslowedInAUseIsSetBack(ClientVersion version, String item, Hand hand, boolean change)
            throws Exception {
        try (var f = using(version, item, hand)) {
            if (change) f.selectHotbarSlot(1);
            for (int i = 0; i < 31 && !setBack(f); i++) tick(f, WALK);
            assertTrue(setBack(f) || f.player.checkManager.getNoSlow().violations > 0);
        }
    }

    private static boolean setBack(JavaTickFixture f) {
        var setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
        return setback != null && !setback.isComplete();
    }

    private JavaTickFixture using(ClientVersion version, String item, Hand hand) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.fixture.registrar.register(
                routes -> f.listener.registerForwardingSendPackets(routes, PacketListenerPriority.LOW));
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        int slot = hand == Hand.OFF_HAND ? Inventory.SLOT_OFFHAND : Inventory.HOTBAR_OFFSET;
        storage.setItem(slot, ItemUtil.modelItems().stack("minecraft:" + item, 1));
        storage.setItem(Inventory.HOTBAR_OFFSET + 1, ItemUtil.modelItems().stack("minecraft:iron_sword", 1));
        storage.setItem(Inventory.HOTBAR_OFFSET + 2, ItemUtil.modelItems().stack("minecraft:arrow", 64));
        // The ticks run faster than the wall clock DumbTimer reads.
        var timer = f.player.checkManager.getListener(DumbTimer.class);
        JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", -1L);
        JavaTickFixture.setField(DumbTimer.class, timer, "balance", -1e18);
        f.player.xRot = 0;
        f.place(new Vec3(0.5, FLOOR_Y, z = -6), new Vec3(0, -0.0784000015258789, velocity = 0));
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(FORWARD);
        press(f, hand);
        return f;
    }

    private static void press(JavaTickFixture f, Hand hand) {
        f.useItem(hand, 0, 0);
        ItemUseInventory.metadata(f.player, (byte) (hand == Hand.OFF_HAND ? 3 : 1));
    }

    private PredictionResult tick(JavaTickFixture f, double input) {
        z += velocity + input;
        velocity = (velocity + input) * FRICTION;
        return f.tick(new Vec3(0.5, FLOOR_Y, z), true);
    }
}
