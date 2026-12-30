package ac.cult.cultac.network;

import static ac.cult.cultac.network.InputKeysTest.selfMetadata;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.SHALLOWS;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.charge;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.hold;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.lifted;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.release;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.select;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.trident;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * TridentItem#releaseUsing for a riptide trident charged in shallow water and released on the ground. The release
 * spins at the released trident's riptide level once the use has run ten ticks.
 */
class JavaRiptideReleaseTest {
    /** From 1.21.5 the release moves the use to the held trident, which ItemStack#nextDamageWillBreak keeps still. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11, 0, true", "V_26_3, 1, false"})
    void aSwitchToATridentItsNextDamageBreaksDoesNotSpin(ClientVersion version, int level, boolean exact)
            throws Exception {
        try (var f = fixture(version)) {
            charge(f, trident(3), breaking(trident(1)));
            select(f, 1);
            release(f);
            assertRelease(f, level, exact);
        }
    }

    /** The same use_item starts a use where the client no longer held one, so an early release may rest. */
    @Test
    void aUseSentAgainMayHaveStartedTheUse() throws Exception {
        try (var f = fixture(ClientVersion.V_26_3)) {
            chargeWithRepeatedUses(f, Hand.MAIN_HAND, 9);
            release(f);
            assertRelease(f, 0, true);
        }
    }

    @Test
    void aUseSentAgainAFullChargeAgoSpins() throws Exception {
        try (var f = fixture(ClientVersion.V_26_3)) {
            chargeWithRepeatedUses(f, Hand.MAIN_HAND, 9);
            hold(f, 9);
            release(f);
            assertRelease(f, 0, false);
        }
    }

    /** The server's flags ended the first use, so the next use_item starts a new charge. */
    @Test
    void aUseSentAgainAfterTheServerStoppedTheFirstChargesAnew() throws Exception {
        try (var f = fixture(ClientVersion.V_26_3)) {
            chargeWithRepeatedUses(f, Hand.OFF_HAND, 5);
            selfMetadata(f, WatchableIndexUtil.LIVING_ENTITY_FLAGS, (byte) 0);
            hold(f, 1);
            sendUse(f, Hand.OFF_HAND);
            hold(f, 5);
            release(f);
            assertRelease(f, 3, false);
        }
    }

    /** LivingEntity#updatingUsingItem keeps a trident's use on any held trident, enchanted or not. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11, 3, true", "V_26_3, 0, false"})
    void aSwitchFromATridentWithoutRiptideSpinsAtTheHeldLevel(ClientVersion version, int level, boolean exact)
            throws Exception {
        try (var f = fixture(version)) {
            charge(f, OfflineCultTestBootstrap.item("minecraft:trident"), trident(3));
            select(f, 1);
            release(f);
            assertRelease(f, level, exact);
        }
    }

    /** TridentItem#releaseUsing refuses a passenger from 26.1. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11, true", "V_26_1, false"})
    void aPassengerReleaseSpinsBefore26_1(ClientVersion version, boolean spins) throws Exception {
        try (var f = fixture(version)) {
            charge(f, trident(3));
            f.player.compensatedEntities.addEntity(90, EntityTypeIds.PIG, SHALLOWS, 0, 0, 0);
            f.setPassengers(90, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            release(f);
            assertEquals(spins, f.player.riptideSpinAttackTicks == 20);
            assertEquals(spins, f.player.riptideSpinDamage);
        }
    }

    /** LocalPlayer#onSyncedDataUpdated stops the use when the server's living-entity flags clear its using bit. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11, 0, true", "V_26_3, 3, false"})
    void aUseTheServerStopsDoesNotSpin(ClientVersion version, int level, boolean exact) throws Exception {
        try (var f = fixture(version)) {
            charge(f, trident(3));
            selfMetadata(f, WatchableIndexUtil.LIVING_ENTITY_FLAGS, (byte) 0);
            hold(f, 1);
            release(f);
            assertRelease(f, level, exact);
        }
    }

    /**
     * From 26.4 Minecraft#pauseGame ends a use with LocalPlayer#cancelUsingItem: CANCEL_USE_ITEM and no
     * ItemStack#releaseUsing. A wire before 26.4 carries that action as RELEASE_USE_ITEM, so a charged release of a
     * 26.4 client there spins or leaves the player resting.
     */
    @ParameterizedTest
    @CsvSource({"0", "3"})
    void aReleaseOnAWireBefore26_4MayBeA26_4ClientsCancel(int level) throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V26_3, ClientVersion.V_26_4)) {
            charge(f, trident(3));
            release(f);
            assertRelease(f, ClientVersion.V_26_4, level, true);
        }
    }

    /** The 26.4 wire carries the cancel as itself, and a 26.3 client sends none: their release spins. */
    @ParameterizedTest
    @CsvSource({"V_26_4, true, 3, true", "V_26_4, true, 0, false", "V_26_3, false, 3, true", "V_26_3, false, 0, false"})
    void aReleaseThatCannotBeACancelSpins(ClientVersion version, boolean model, int level, boolean exact)
            throws Exception {
        try (var f = model ? fixture(version) : JavaTickFixture.olderHost(ProtocolVersion.V26_3, version)) {
            charge(f, trident(3));
            release(f);
            assertRelease(f, version, level, exact);
        }
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        return new JavaTickFixture(ProtocolVersion.MODEL, version);
    }

    /** {@code trident} one damage from breaking. */
    private static SimItemStack breaking(SimItemStack trident) {
        trident.damage(trident.maxDamage() - 1);
        return trident;
    }

    /** A riptide trident's use sent again every third tick of {@code ticks}, then once more a tick before the release. */
    private static void chargeWithRepeatedUses(JavaTickFixture f, Hand hand, int ticks) throws Exception {
        charge(f, 0, hand);
        int slot = hand == Hand.MAIN_HAND ? Inventory.HOTBAR_OFFSET : Inventory.SLOT_OFFHAND;
        f.player.getInventory().inventory.getInventoryStorage().setItem(slot, trident(3));
        for (int tick = 0; tick < ticks; tick++) {
            if (tick % 3 == 0) sendUse(f, hand);
            f.tick(SHALLOWS, true);
        }
        sendUse(f, hand);
        hold(f, 1);
    }

    /** The use_item in the order the listeners take it: the trident's charge first, then the client's item use. */
    private static void sendUse(JavaTickFixture f, Hand hand) {
        use(f, hand);
        f.player.actionManager.useItem(hand);
    }

    private static void use(JavaTickFixture f, Hand hand) {
        var use = new ServerboundUseItem(hand, 1, 0, 0.0F);
        new PacketPlayerDigging().onUseItem(f.event(ServerboundPackets.USE_ITEM, use), f.player, use);
    }

    /** {@link #assertRelease(JavaTickFixture, int, boolean)} with the Mth table of {@code version}. */
    private static void assertRelease(JavaTickFixture f, ClientVersion version, int level, boolean exact) {
        PredictionResult result = level == 0 ? f.tick(SHALLOWS, true) : f.tick(lifted(version, level), false);
        assertEquals(exact, exact(result), describe(result));
    }

    /** Whether the release tick moves exactly by the spin at {@code level}, or resting in the shallows without one. */
    private static void assertRelease(JavaTickFixture f, int level, boolean exact) {
        PredictionResult result = level == 0 ? f.tick(SHALLOWS, true) : f.tick(lifted(level), false);
        assertEquals(exact, exact(result), describe(result));
    }
}
