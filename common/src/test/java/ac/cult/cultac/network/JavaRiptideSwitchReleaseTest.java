package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A hotbar switch while a trident charges in shallow water. ServerGamePacketListenerImpl#handleSetCarriedItem stops only
 * the server's use; LivingEntity#updatingUsingItem keeps the client's use and its timer while the hand holds the same
 * item. From 1.21.5 LivingEntity#releaseUsingItem releases the stack the hand holds at the release; through 1.21.4 the
 * stack the last entity tick bound.
 */
class JavaRiptideSwitchReleaseTest {
    private static final Vec3 SHALLOWS = new Vec3(0.5, FLOOR_Y, 0.5);
    /** LivingEntity#travelInAir's gravity on a player standing on the floor. */
    private static final Vec3 ON_LAND = new Vec3(0, (0.0 - 0.08) * 0.98F, 0);

    private static final float PITCH = -10.0F;

    /**
     * Through 1.21.4 a riptide trident elsewhere on the hotbar is a possible release of a plain trident thrown on land,
     * as an unreported selection may have bound it. The plain trident may equally be the one released, so the release
     * is not an invalid riptide release.
     */
    @Test
    void throughOneTwentyOneFourAPlainTridentThrownOnLandIsNoInvalidRelease() throws Exception {
        try (var f = new JavaTickFixture()) {
            setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_1_21_4);
            standAt(f, ON_LAND, OfflineCultTestBootstrap.item("minecraft:trident"), trident(3));
            charge(f, 11);
            f.releaseUsingItem();
            assertEquals(0, f.player.packetStateData.riptideLevel);
            assertFalse(f.player.packetStateData.invalidRiptideRelease);
        }
    }

    /** {@code first} in hotbar slot 0, selected, and {@code second} in slot 1, standing at SHALLOWS on velocity. */
    private static void standAt(JavaTickFixture f, Vec3 velocity, SimItemStack first, SimItemStack second) {
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET, first);
        storage.setItem(Inventory.HOTBAR_OFFSET + 1, second);
        f.place(SHALLOWS, velocity);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
    }

    /** Uses the main hand for {@code ticks} client ticks, then looks along +Z at PITCH for the release. */
    private static void charge(JavaTickFixture f, int ticks) {
        f.useItem(Hand.MAIN_HAND, 0, PITCH);
        for (int tick = 0; tick < ticks; tick++) f.tick(SHALLOWS, true);
        f.player.xRot = 0.0F;
        f.player.yRot = PITCH;
    }

    private static SimItemStack trident(int riptide) {
        SimItemStack trident = OfflineCultTestBootstrap.item("minecraft:trident");
        trident.setComponent("minecraft:enchantments", CanonicalSnbt.parse("{'minecraft:riptide':" + riptide + "}"));
        return trident;
    }

}
