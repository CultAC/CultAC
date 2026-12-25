package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.BlockSimClientVersion;
import ac.cult.blocksim.engine.MutableBundleContents;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsE;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * BundleItem#onUseTick drops one stack from a used bundle on the first using tick and on every even remaining tick
 * below 190; each drop is Player#drop, which swings the main hand on the client before LocalPlayer#sendPosition.
 */
class MultiActionsEBundleDropTest {
    enum Client {
        V1_21_11,
        V26_2;

        JavaTickFixture fixture() throws Exception {
            return this == V1_21_11
                    ? JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)
                    : JavaTickFixture.olderHost(ProtocolVersion.V26_2, ClientVersion.V_26_2);
        }
    }

    private static final Vec3 STANDING = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    /** Using ticks, counted from the use tick, on which a bundle that still holds a stack drops one. */
    private static final Set<Integer> DROP_TICKS = Set.of(0, 12, 14);

    @ParameterizedTest
    @EnumSource(Client.class)
    void theDropSwingOfTheUseTickIsNotFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.MAIN_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(0, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aDropSwingOnEachDropTickOfAHeldBundleIsNotFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            for (int tick = 1; tick <= 14; tick++) {
                if (DROP_TICKS.contains(tick)) swing(f, check, Hand.MAIN_HAND);
                f.tick(STANDING, true);
            }
            assertEquals(0, check.violations);
            assertTrue(bundleItems(f).isEmpty());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSecondSwingAfterUsingAnEmptyBundleIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.MAIN_HAND, 0);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aThirdSwingInTheUseTickIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.MAIN_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwingOnAHeldTickThatDropsNothingIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            for (int tick = 1; tick <= 13; tick++) {
                if (tick == 10 || tick == 12 || tick == 13) swing(f, check, Hand.MAIN_HAND);
                f.tick(STANDING, true);
            }
            assertEquals(2, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwingAfterTheBundleRanOutIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            for (int tick = 1; tick <= 16; tick++) {
                if (DROP_TICKS.contains(tick) || tick == 16) swing(f, check, Hand.MAIN_HAND);
                f.tick(STANDING, true);
            }
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSecondSwingOnAHeldDropTickIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            holdThrough(f, 1, 11);
            swing(f, check, Hand.MAIN_HAND);
            assertEquals(0, check.violations);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwingOnTheTickBeforeTheFirstHeldDropIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            holdThrough(f, 1, 10);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
            assertEquals(2, bundleItems(f).size());
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
            assertEquals(1, bundleItems(f).size());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void heldTicksWithoutMovementKeepTheDropSchedule(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tickEnd();
            for (int tick = 1; tick <= 14; tick++) {
                if (DROP_TICKS.contains(tick) || tick == 13) swing(f, check, Hand.MAIN_HAND);
                f.tickEnd();
                f.resetTimerBalances();
            }
            assertEquals(1, check.violations);
            assertTrue(bundleItems(f).isEmpty());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aMainHandBundleLosesOneStackOnEachDropTick(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.MAIN_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(2, bundleItems(hotbar(f, 0)).size());
            holdThrough(f, 1, 11);
            assertEquals(2, bundleItems(hotbar(f, 0)).size());
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, bundleItems(hotbar(f, 0)).size());
            f.tick(STANDING, true);
            assertEquals(1, bundleItems(hotbar(f, 0)).size());
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertTrue(bundleItems(hotbar(f, 0)).isEmpty());
            assertEquals(0, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHotbarSwitchAwayFromTheBundleStopsItsDrops(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.MAIN_HAND, 3);
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            storage.setItem(Inventory.HOTBAR_OFFSET + 1, ItemUtil.modelItems().stack("minecraft:stone", 1));
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            holdThrough(f, 1, 10);
            f.selectHotbarSlot(1);
            f.tick(STANDING, true);
            int flagsIfUsing = f.player.isClientUsingItem() ? 1 : 0;
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(flagsIfUsing, check.violations);
            assertEquals(2, bundleItems(hotbar(f, 0)).size());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwitchToAnotherBundleOfTheSameItemKeepsDropping(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.MAIN_HAND, "minecraft:red_bundle", 3);
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            storage.setItem(Inventory.HOTBAR_OFFSET + 1, bundle("minecraft:red_bundle", 3));
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            holdThrough(f, 1, 10);
            f.selectHotbarSlot(1);
            f.tick(STANDING, true);
            assertTrue(f.player.bundleDrops.takeDropSwing(f.player));
            f.tick(STANDING, true);
            assertEquals(2, bundleItems(hotbar(f, 0)).size());
            assertEquals(2, bundleItems(hotbar(f, 1)).size());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwitchToAnotherKindOfBundleStopsTheDrops(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.MAIN_HAND, "minecraft:red_bundle", 3);
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            storage.setItem(Inventory.HOTBAR_OFFSET + 1, bundle("minecraft:bundle", 3));
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            holdThrough(f, 1, 10);
            f.selectHotbarSlot(1);
            f.tick(STANDING, true);
            assertFalse(f.player.bundleDrops.takeDropSwing(f.player));
            f.tick(STANDING, true);
            assertEquals(2, bundleItems(hotbar(f, 0)).size());
            assertEquals(3, bundleItems(hotbar(f, 1)).size());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aServerSlotUpdateThatRefillsTheBundleDropsAgain(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            for (int tick = 1; tick <= 15; tick++) {
                if (DROP_TICKS.contains(tick)) swing(f, check, Hand.MAIN_HAND);
                f.tick(STANDING, true);
            }
            assertTrue(bundleItems(f).isEmpty());
            f.player.getInventory()
                    .applySlotCorrection(
                            new InventoryPackets.Slot(0, 1, Inventory.SLOT_OFFHAND, bundle("minecraft:bundle", 2)),
                            0);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(0, check.violations);
            assertEquals(1, bundleItems(f).size());
            f.tick(STANDING, true);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(0, check.violations);
            assertTrue(bundleItems(f).isEmpty());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theDropSwingsOfADyedBundleAreNotFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, "minecraft:red_bundle", 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            for (int tick = 1; tick <= 14; tick++) {
                if (DROP_TICKS.contains(tick)) swing(f, check, Hand.MAIN_HAND);
                f.tick(STANDING, true);
            }
            assertEquals(0, check.violations);
            assertTrue(bundleItems(f).isEmpty());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSecondSwingAfterUsingAnEmptyDyedBundleIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.MAIN_HAND, "minecraft:red_bundle", 0);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aRejectedTickEndDoesNotMoveTheNextDrop(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundle(f, Hand.OFF_HAND, 3);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            holdThrough(f, 1, 9);
            assertTrue(rejectedTickEnd(f));
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
            f.tick(STANDING, true);
            assertEquals(2, bundleItems(f).size());
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
            assertEquals(1, bundleItems(f).size());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theDropSwingOfAUseThatStaleServerFlagsRestartAfterAReleaseIsNotFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundleFromFullHotbar(f, 3);
            releasedThenRestarted(f);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(0, check.violations);
            assertEquals(1, bundleItems(hotbar(f, 1)).size());
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSecondSwingInTheTickOfAServerRestartIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundleFromFullHotbar(f, 3);
            releasedThenRestarted(f);
            swing(f, check, Hand.MAIN_HAND);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwingAfterAServerRestartOfAnEmptyBundleIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundleFromFullHotbar(f, 1);
            releasedThenRestarted(f);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwingAfterAServerRestartOfAnotherItemIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundleFromFullHotbar(f, 3);
            f.releaseUsingItem();
            f.tick(STANDING, true);
            f.selectHotbarSlot(4);
            f.tick(STANDING, true);
            SpinAttackDamageTest.livingFlags(f, (byte) 1, true);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aSwingAfterSwitchingAwayFromAServerRestartedBundleIsFlagged(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundleFromFullHotbar(f, 3);
            releasedThenRestarted(f);
            f.selectHotbarSlot(0);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void serverFlagsWhileTheClientStillUsesTheBundleRestartNothing(Client client) throws Exception {
        try (var f = client.fixture()) {
            var check = useBundleFromFullHotbar(f, 3);
            holdThrough(f, 1, 3);
            SpinAttackDamageTest.livingFlags(f, (byte) 1, true);
            swing(f, check, Hand.MAIN_HAND);
            f.tick(STANDING, true);
            assertEquals(1, check.violations);
            assertEquals(2, bundleItems(hotbar(f, 1)).size());
        }
    }

    /**
     * A full hotbar with a {@code stacks}-stack bundle selected in slot 1, used in this client tick with its use swing
     * and its drop swing, then the tick's movement.
     */
    private static MultiActionsE useBundleFromFullHotbar(JavaTickFixture f, int stacks) {
        f.player.setExperimentalChecks(true);
        f.place(STANDING, Vec3.ZERO);
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        String[] hotbar = {
            "minecraft:iron_sword",
            null,
            "minecraft:iron_axe",
            "minecraft:iron_pickaxe",
            "minecraft:golden_carrot",
            "minecraft:iron_shovel",
            "minecraft:iron_pickaxe",
            "minecraft:paper",
            "minecraft:torch"
        };
        for (int slot = 0; slot < hotbar.length; slot++) {
            storage.setItem(
                    Inventory.HOTBAR_OFFSET + slot,
                    hotbar[slot] == null
                            ? bundle("minecraft:bundle", stacks)
                            : ItemUtil.modelItems().stack(hotbar[slot], 1));
        }
        f.selectHotbarSlot(1);
        var check = f.player.checkManager.getCheck(MultiActionsE.class);
        f.useItem(Hand.MAIN_HAND, f.player.xRot, f.player.yRot);
        assertTrue(f.player.isClientUsingItem());
        swing(f, check, Hand.MAIN_HAND);
        swing(f, check, Hand.MAIN_HAND);
        f.tick(STANDING, true);
        assertEquals(0, check.violations);
        return check;
    }

    /**
     * The client releases its use; the server's using flags, sent for the use before the release reached it, reach the
     * client after its release.
     */
    private static void releasedThenRestarted(JavaTickFixture f) {
        f.releaseUsingItem();
        f.tick(STANDING, true);
        SpinAttackDamageTest.livingFlags(f, (byte) 1, true);
    }

    /** A bundle holding {@code stacks} different stacks in {@code hand}, used in this client tick. */
    private static MultiActionsE useBundle(JavaTickFixture f, Hand hand, int stacks) {
        return useBundle(f, hand, "minecraft:bundle", stacks);
    }

    /** A {@code key} bundle holding {@code stacks} different stacks in {@code hand}, used in this client tick. */
    private static MultiActionsE useBundle(JavaTickFixture f, Hand hand, String key, int stacks) {
        f.player.setExperimentalChecks(true);
        f.place(STANDING, Vec3.ZERO);
        int slot = hand == Hand.MAIN_HAND ? Inventory.HOTBAR_OFFSET : Inventory.SLOT_OFFHAND;
        f.player.getInventory().inventory.getInventoryStorage().setItem(slot, bundle(key, stacks));
        var check = f.player.checkManager.getCheck(MultiActionsE.class);
        f.useItem(hand, f.player.xRot, f.player.yRot);
        assertTrue(f.player.isClientUsingItem());
        swing(f, check, hand);
        return check;
    }

    private static SimItemStack bundle(String key, int stacks) {
        var bundle = ItemUtil.modelItems().stack(key, 1);
        var contents = new MutableBundleContents(
                bundle.components().bundle(), ItemUtil.modelItems(), BlockSimClientVersion.MODEL);
        String[] items = {"minecraft:stone", "minecraft:dirt", "minecraft:cobblestone"};
        for (int i = 0; i < stacks; i++) contents.tryInsert(ItemUtil.modelItems().stack(items[i], 4));
        bundle.bundleContents(contents.toImmutable());
        return bundle;
    }

    private static List<?> bundleItems(JavaTickFixture f) {
        return bundleItems(f.player.getInventory().getHandItem(Hand.OFF_HAND));
    }

    private static List<?> bundleItems(SimItemStack bundle) {
        return bundle.components().bundle().items();
    }

    private static SimItemStack hotbar(JavaTickFixture f, int slot) {
        return f.player.getInventory().inventory.getInventoryStorage().getItem(Inventory.HOTBAR_OFFSET + slot);
    }

    /** Held ticks {@code first} to {@code last}, counted from the use tick, each with its movement and no swing. */
    private static void holdThrough(JavaTickFixture f, int first, int last) {
        for (int tick = first; tick <= last; tick++) f.tick(STANDING, true);
    }

    /** A client_tick_end that DumbTimer rejects; whether it was rejected. */
    private static boolean rejectedTickEnd(JavaTickFixture f) throws Exception {
        // MovementGate#insideUnloadedChunk: the client has answered a ping sent after its chunk.
        f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
        DumbTimer timer = f.player.checkManager.getListener(DumbTimer.class);
        JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", 1_000_000_000L);
        JavaTickFixture.setField(DumbTimer.class, timer, "balance", (double) System.nanoTime());
        var event = f.event(ServerboundPackets.CLIENT_TICK_END, ServerboundPackets.CLIENT_TICK_END.opaqueValue());
        f.listener.processClientTickEndReceive(event, f.player);
        f.resetTimerBalances();
        return event.isCancelled();
    }

    private static void swing(JavaTickFixture f, MultiActionsE check, Hand hand) {
        var packet = new ServerboundSwing(hand, SwingKind.SWING);
        check.onSwing(
                new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.SWING, packet),
                f.player,
                packet);
        check.onClientTickEnd(
                new PacketReceiveEvent<>(
                        f.player.user,
                        ConnectionPhase.PLAY,
                        ServerboundPackets.CLIENT_TICK_END,
                        ServerboundPackets.CLIENT_TICK_END.opaqueValue()),
                f.player,
                ServerboundPackets.CLIENT_TICK_END.opaqueValue());
    }
}
