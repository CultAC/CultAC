package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.SprintingAttacker.TARGET;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Player#attack takes autoSpinAttackDmg as its base damage while DATA_LIVING_ENTITY_FLAGS holds the spin bit. Only
 * Player#startAutoSpinAttack sets that damage, so a spin bit the server set without a client riptide release attacks
 * with no damage: causeExtraKnockback never runs, and the client keeps its X/Z and its sprint.
 */
class SpinAttackDamageTest {
    private static final byte SPIN_ATTACK = 0x04;

    @Test
    void anAttackDuringAServerSpinWithoutAReleaseKeepsTheMovement() throws Exception {
        try (var s = new SprintingAttacker(false)) {
            livingFlags(s.f, SPIN_ATTACK, true);
            s.attack(TARGET);
            s.swing();
            PredictionResult hit = s.move(1.0D);
            assertEquals(0, hit.getSimulationContext().getMinAttackSlow(), describe(hit));
            assertTrue(exact(hit), describe(hit));
            assertEquals(0.0D, s.keepSprint(), describe(hit));
        }
    }

    @Test
    void anAttackDuringASpinAfterACertainReleaseStillRequiresTheDamping() throws Exception {
        try (var s = new SprintingAttacker(false)) {
            s.f.player.riptideSpinDamage = true;
            livingFlags(s.f, SPIN_ATTACK, true);
            s.attack(TARGET);
            s.swing();
            PredictionResult hit = s.move(1.0D);
            assertEquals(1, hit.getSimulationContext().getMinAttackSlow(), describe(hit));
            assertTrue(s.keepSprint() > 0, describe(hit));
        }
    }

    @Test
    void anAttackBeforeTheClientAppliesTheSpinBitStillRequiresTheDamping() throws Exception {
        try (var s = new SprintingAttacker(false)) {
            livingFlags(s.f, SPIN_ATTACK, false);
            s.attack(TARGET);
            s.swing();
            PredictionResult hit = s.move(1.0D);
            assertEquals(1, hit.getSimulationContext().getMinAttackSlow(), describe(hit));
            assertTrue(s.keepSprint() > 0, describe(hit));
        }
    }

    @Test
    void anAttackAfterTheSpinBitClearsStillRequiresTheDamping() throws Exception {
        try (var s = new SprintingAttacker(false)) {
            livingFlags(s.f, SPIN_ATTACK, true);
            livingFlags(s.f, (byte) 0, true);
            s.attack(TARGET);
            s.swing();
            PredictionResult hit = s.move(1.0D);
            assertEquals(1, hit.getSimulationContext().getMinAttackSlow(), describe(hit));
            assertTrue(s.keepSprint() > 0, describe(hit));
        }
    }

    /** The server's DATA_LIVING_ENTITY_FLAGS for the player; {@code answered} when the client pongs its proof. */
    static void livingFlags(JavaTickFixture f, byte flags, boolean answered) {
        var packet = new EntityMetadata(
                f.player.entityID,
                List.of(new EntityMetadata.Entry(
                        WatchableIndexUtil.LIVING_ENTITY_FLAGS, flags, ByteBuffer.allocate(0))));
        var event = new PacketSendEvent<>(f.player.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        new PacketSelfMetadataListener().onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        if (answered) f.pongThrough(f.player.lastTransactionSent.get());
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }
}
