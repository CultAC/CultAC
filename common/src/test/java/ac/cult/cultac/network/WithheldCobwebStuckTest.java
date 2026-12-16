package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * LivingEntity#aiStep runs Entity#applyEffectsFromBlocks on the ClientLevel, which holds a cobweb the client placed
 * with a use the server never receives until the client applies the correction.
 */
class WithheldCobwebStuckTest {
    private static final BlockPos CLICKED = new BlockPos(2, JavaTickFixture.FLOOR_Y, 0);
    private static final BlockPos WEB = CLICKED.relative(Direction.WEST);
    private static final Vec3 STANDING = new Vec3(0.69, JavaTickFixture.FLOOR_Y, 0.5);
    private static final double SPEED = 0.2;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final double WEB_HORIZONTAL = 0.25;

    @Test
    void theMoveAfterOneThroughTheWithheldCobwebIsStuck() throws Exception {
        try (var f = withheldWeb()) {
            Vec3 through = STANDING.add(SPEED, 0, 0);
            PredictionResult entered = f.tick(through, true);
            assertTrue(JavaTickFixture.exact(entered), JavaTickFixture.describe(entered));

            PredictionResult stuck = f.tick(through.add(SPEED * GROUND_FRICTION * WEB_HORIZONTAL, 0, 0), true);
            assertTrue(JavaTickFixture.exact(stuck), JavaTickFixture.describe(stuck));
        }
    }

    @Test
    void aClientIgnoringItsWithheldCobwebFlags() throws Exception {
        try (var f = withheldWeb()) {
            Vec3 through = STANDING.add(SPEED, 0, 0);
            f.tick(through, true);

            PredictionResult unslowed = f.tick(through.add(SPEED * GROUND_FRICTION, 0, 0), true);
            JavaTickFixture.assertRejected(unslowed, "Speed");
        }
    }

    /** The client stands west of {@link #WEB} and has placed a cobweb there with a use the server never received. */
    private static JavaTickFixture withheldWeb() throws Exception {
        var f = new JavaTickFixture();
        f.player.setExperimentalChecks(false);
        f.player.compensatedWorld.updateBlock(CLICKED, state("stone"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(STANDING, Vec3.ZERO);
        f.player.xRot = -90;
        f.player.yRot = 36;
        f.tick(STANDING, true);
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:cobweb", 64));
        f.player.getInventory().selectHotbarSlot(0);
        f.player.packetStateData.clientSidePosition = STANDING;
        int sequence = f.player.compensatedWorld.clientPredictionSequence() + 1;
        var packet = new ServerboundUseItemOn(
                Hand.MAIN_HAND, CLICKED, Direction.WEST, new Vec3d(0, 0.5, 0.5), false, false, sequence);
        f.player.compensatedWorld.advanceClientPredictionSequence(sequence);
        var applied = PlaceHandler.handleQueuedUseItemOn(f.player, packet);
        f.player.blockActionReconciler.rejectPlace(
                packet, applied, f.player.compensatedWorld.clientPredictionSequence());
        assertEquals(state("air"), f.player.compensatedWorld.getBlockStateIdAt(WEB));
        assertTrue(f.player.compensatedWorld.holdsClientOnly(), "the client holds the cobweb");
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(SPEED, 0, 0));
        return f;
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
