package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveMobEffect;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateMobEffect;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** An effect the vanilla registry lacks has no vanilla behaviour, and removing one leaves every vanilla effect. */
class UnregisteredMobEffectTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 AIR = new Vec3(0.5, 70, 0.5);
    // LivingEntity#travelInAir from rest: gravity 0.08, then the 0.98F drag; levitation 0 instead rises 0.05 * 0.2.
    private static final double FALL = -0.08 * 0.98F;
    private static final double RISE = 0.05 * 0.2 * 0.98F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void anUnregisteredEffectLeavesTheFallUnchanged(ClientVersion version) throws Exception {
        PredictionResult result = afterEffect(version, null, FALL);
        assertTrue(exact(result), describe(result));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void anUnregisteredRemovalLeavesAVanillaEffect(ClientVersion version) throws Exception {
        PredictionResult result = afterEffect(version, "minecraft:levitation", RISE);
        assertTrue(exact(result), describe(result));
    }

    private static PredictionResult afterEffect(ClientVersion version, String effect, double deltaY)
            throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.place(AIR, Vec3.ZERO);
            f.input(NONE);
            var update = new ClientboundUpdateMobEffect(f.player.entityID, effect, 0);
            var updated = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_MOB_EFFECT, update, false);
            f.player.packetEntityReplication.onUpdateMobEffect(updated, f.player, update);
            updated.tasksAfter().forEach(Runnable::run);
            var remove = new ClientboundRemoveMobEffect(f.player.entityID, null);
            var removed = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_MOB_EFFECT, remove, false);
            f.player.packetEntityReplication.onRemoveMobEffect(removed, f.player, remove);
            removed.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tick(AIR, false);
            return f.tick(AIR.add(0, deltaY, 0), false);
        }
    }
}
