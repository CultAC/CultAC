package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import org.junit.jupiter.api.Test;

/**
 * A server that loads a shot crossbow again keeps a vanilla client shooting. Some clients hold the crossbow they shot
 * empty and charge it at the next click, at the use's speed. Every other speed still flags.
 */
class CrossbowShotAgainInputKeysTest {
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double SLOWED = (double) (0.98F * 0.2F) * (double) 0.1F;

    private int sequence = 200;
    private double z = -6.0;
    private double velocity;

    @Test
    void shootingTwiceAtTheWalkingSpeedIsNotFlagged() throws Exception {
        try (var f = walking(CartTickFixture.chargedCrossbow())) {
            use(f);
            for (int tick = 0; tick < 4; tick++) assertTrue(exact(step(f, WALK)), "first shot, tick " + tick);
            hold(f, CartTickFixture.chargedCrossbow());
            use(f);
            for (int tick = 0; tick < 4; tick++) assertTrue(exact(step(f, WALK)), "second shot, tick " + tick);
            assertEquals(0, f.player.checkManager.getNoSlow().violations);
        }
    }

    @Test
    void chargingAtTheSecondShotIsNotFlagged() throws Exception {
        try (var f = walking(CartTickFixture.chargedCrossbow())) {
            use(f);
            assertTrue(exact(step(f, WALK)));
            hold(f, CartTickFixture.chargedCrossbow());
            use(f);
            for (int tick = 0; tick < 8; tick++) assertTrue(exact(step(f, SLOWED)), "tick " + tick);
        }
    }

    @Test
    void slowingAtTheFirstShotIsFlagged() throws Exception {
        try (var f = walking(CartTickFixture.chargedCrossbow())) {
            use(f);
            assertTrue(step(f, SLOWED).hasFlag(InputKeys.class));
        }
    }

    /** The shots before the server answers are clicks with the same charge. */
    @Test
    void slowingAtASecondClickOnOneChargeIsFlagged() throws Exception {
        try (var f = walking(CartTickFixture.chargedCrossbow())) {
            use(f);
            assertTrue(exact(step(f, WALK)));
            use(f);
            assertTrue(step(f, SLOWED).hasFlag(InputKeys.class));
        }
    }

    /** LocalPlayer#aiStep starts no sprint during a use that slows. */
    @Test
    void slowingAfterASprintStartIsFlagged() throws Exception {
        try (var f = walking(CartTickFixture.chargedCrossbow())) {
            use(f);
            assertTrue(exact(step(f, WALK)));
            hold(f, CartTickFixture.chargedCrossbow());
            use(f);
            assertTrue(exact(step(f, WALK)));
            f.player.clientItemUse.startedSprinting(f.player.getClientVersion());
            assertTrue(step(f, SLOWED).hasFlag(InputKeys.class));
        }
    }

    @Test
    void otherSpeedsAtTheSecondShotAreFlagged() throws Exception {
        for (double push : new double[] {WALK * 0.6, WALK * 1.1}) {
            try (var f = walking(CartTickFixture.chargedCrossbow())) {
                use(f);
                assertTrue(exact(step(f, WALK)));
                hold(f, CartTickFixture.chargedCrossbow());
                use(f);
                assertFalse(exact(step(f, push)), "push " + push);
            }
        }
    }

    /** Charging the emptied crossbow slows as before, and the next shot is the first one of that charge. */
    @Test
    void walkingThroughAChargeAndSlowingAtTheShotAfterItAreFlagged() throws Exception {
        for (boolean slowed : new boolean[] {true, false}) {
            try (var f = walking(CartTickFixture.chargedCrossbow())) {
                use(f);
                assertTrue(exact(step(f, WALK)));
                hold(f, OfflineCultTestBootstrap.item(CartTickFixture.CROSSBOW, 1));
                f.player.getInventory().inventory.getInventoryStorage()
                        .setItem(Inventory.HOTBAR_OFFSET, CartTickFixture.item("minecraft:arrow"));
                use(f);
                InputKeysTest.selfMetadata(f, WatchableIndexUtil.LIVING_ENTITY_FLAGS, (byte) 3);
                if (!slowed) {
                    for (int tick = 0; tick < 3; tick++) assertTrue(exact(step(f, SLOWED)));
                    step(f, WALK);
                    assertTrue(f.player.checkManager.getNoSlow().violations > 0, "walking through a charge");
                    continue;
                }
                assertTrue(exact(step(f, SLOWED)));
                f.player.clientItemUse.release();
                hold(f, CartTickFixture.chargedCrossbow());
                for (int tick = 0; tick < 12; tick++) assertTrue(exact(step(f, WALK)), "after the charge, " + tick);
                use(f);
                assertTrue(step(f, SLOWED).hasFlag(InputKeys.class), "slowing at the shot after a charge");
            }
        }
    }

    private JavaTickFixture walking(SimItemStack crossbow) throws Exception {
        var f = new JavaTickFixture();
        hold(f, crossbow);
        f.player.xRot = 0;
        z = -6.0;
        velocity = 0;
        f.place(new Vec3(0.5, FLOOR_Y, z), new Vec3(0, -0.0784000015258789, 0));
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        for (int tick = 0; tick < 4; tick++) assertTrue(exact(step(f, WALK)), "walk " + tick);
        return f;
    }

    private PredictionResult step(JavaTickFixture f, double push) {
        z += velocity + push;
        velocity = (velocity + push) * FRICTION;
        return f.tick(new Vec3(0.5, FLOOR_Y, z), true);
    }

    private void use(JavaTickFixture f) {
        ItemUseTestSupport.use(f.player, Hand.OFF_HAND, sequence++);
    }

    private static void hold(JavaTickFixture f, SimItemStack stack) {
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, stack);
    }
}
