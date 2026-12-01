package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.SHALLOWS;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.charge;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.hold;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.lifted;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.release;
import static ac.cult.cultac.network.JavaRiptideTridentSwitchTest.trident;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.SpinAttackDamageTest.livingFlags;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.RiptideUtil;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Player#startAutoSpinAttack sets autoSpinAttackDmg to 8 only where TridentItem#releaseUsing spins, and nothing clears
 * it client-side. A later server-set spin bit attacks with that damage, so causeExtraKnockback's 0.6 damping and sprint
 * reset follow every riptide release the LocalPlayer made in water or rain.
 */
class SpinAttackDamageReleaseTest {
    private static final byte SPIN_ATTACK = 0x04;
    private static final int TARGET = 300;
    /** LivingEntity#travelInAir's gravity on a player standing on the floor. */
    private static final Vec3 ON_LAND = new Vec3(0, (0.0 - 0.08) * 0.98F, 0);
    /** LivingEntity#travelInFluid's gravity on a player resting on the floor of the water. */
    private static final Vec3 SETTLED = new Vec3(0, -0.005, 0);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void anAttackDuringAServerSpinAfterAReleaseInWaterRequiresTheDamping() throws Exception {
        try (var f = fixture()) {
            charge(f, trident(3));
            release(f);
            assertTrue(f.player.riptideSpinDamage);
            PredictionResult released = f.tick(lifted(3), false);
            assertTrue(exact(released), describe(released));
            assertEquals(1, attackDuringServerSpin(f));
        }
    }

    @Test
    void anAttackDuringAServerSpinAfterASpinInTheRainRequiresTheDamping() throws Exception {
        try (var f = fixture()) {
            chargeInRain(f);
            release(f);
            assertTrue(f.player.riptideSpinDamage);
            PredictionResult released = f.tick(lifted(3).subtract(SETTLED).add(ON_LAND), false);
            assertTrue(exact(released), describe(released));
            assertEquals(1, attackDuringServerSpin(f));
        }
    }

    @Test
    void anAttackDuringAServerSpinAfterARainReleaseWithoutThePushRequiresTheDamping() throws Exception {
        try (var f = fixture()) {
            chargeInRain(f);
            release(f);
            f.tick(SHALLOWS, true);
            assertTrue(f.player.riptideSpinDamage);
            assertEquals(1, attackDuringServerSpin(f));
        }
    }

    private static JavaTickFixture fixture() throws Exception {
        return new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
    }

    /** Charges a riptide 3 trident for eleven ticks on the dry floor, in rain. */
    private static void chargeInRain(JavaTickFixture f) {
        var world = f.player.compensatedWorld;
        world.setDimension("minecraft:overworld", f.player.getWorldRegistries().dimension("minecraft:overworld"));
        JavaTickFixture.floor(f.player);
        int plains = ModelRegistryNamesState.defaults().id("minecraft:worldgen/biome", "minecraft:plains");
        int[][] palettes = new int[world.getLastClientboundSectionCount()][64];
        for (int[] palette : palettes) Arrays.fill(palette, plains);
        for (int x = -1; x <= 1; x++)
            for (int z = -1; z <= 1; z++) world.applyClientBiomes("minecraft:overworld", x, z, palettes);
        world.applyClientWeather(GameEventType.RAIN_LEVEL_CHANGE, 1.0F);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET, trident(3));
        f.place(SHALLOWS, ON_LAND);
        f.input(NONE);
        f.useItem(Hand.MAIN_HAND, 0, -10.0F);
        hold(f, 11);
        assertEquals(DesyncStatus.TRUE, RiptideUtil.inWaterOrRain(f.player), "the release is not in rain");
    }

    /**
     * The server sets the spin bit, the client attacks a RemotePlayer with attack_knockback 1, so LivingEntity#getKnockback
     * is positive; the attack's certain 0.6 dampings.
     */
    private static int attackDuringServerSpin(JavaTickFixture f) {
        f.addRemotePlayer(TARGET, SHALLOWS.add(0, 0, 10), GameMode.SURVIVAL);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.combatAttributes.onServerSnapshot(new AttributeSnapshot("minecraft:attack_knockback", 1.0D, List.of()));
        livingFlags(f, SPIN_ATTACK, true);
        var packet = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        new PacketPlayerAttack().onInteract(f.event(ServerboundPackets.INTERACT, packet), f.player, packet);
        return f.player.minPlayerAttackSlow;
    }
}
