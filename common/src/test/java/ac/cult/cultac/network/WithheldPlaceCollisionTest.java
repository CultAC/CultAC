package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.scaffolding.FabricatedPlace;
import ac.cult.cultac.checks.type.BlockPlaceCheck;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * MultiPlayerGameMode#useItemOn places the block in the ClientLevel under its prediction sequence whether or not the
 * server receives the use-on, and ClientLevel#handleBlockChangedAck restores the server state only when the client
 * applies the acknowledgement. The simulation world keeps the server's block for a use-on the server does not
 * receive; a move that collides with the client's block returns the client to the server's position.
 */
class WithheldPlaceCollisionTest {
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, true, false, true);

    @Test
    void aSprintJumpIntoTheClientsBlockOfAWithheldPlaceIsResynced() throws Exception {
        try (var f = new JavaTickFixture()) {
            SetBackData setback = withheldLeavesPlace(f);
            BlockPos placed = at(0, 64, 0);
            Vec3 target = setback.getTeleportData().getLocation();
            Vec3 delta = setback.getVelocity();
            setback.setComplete(true);
            SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(target, delta));

            f.place(target, delta);
            look(f, -721.94970703125F, 39.600093841552734F);
            air(f, -0.011756925710471933, 65.16610926093821, -2.1092182615420434, "1");
            look(f, -722.9996948242188F, 42.600093841552734F);
            air(f, 0.0028763567830196735, 65.24918707874468, -1.788989879963287, "2");
            look(f, -725.0997314453125F, 47.25009536743164F);
            air(f, 0.017934173868439984, 65.25220334025373, -1.4780595683552997, "3");
            f.input(FORWARD_JUMP_SPRINT);
            f.command(PlayerCommandAction.START_SPRINTING);
            look(f, -726.1497192382812F, 50.55009841918945F);
            air(f, 0.03436511221727301, 65.17675927506424, -1.1697794692241406, "4");
            look(f, -725.9996948242188F, 50.55009841918945F);
            air(f, 0.05198000380732992, 65.02442408821369, -0.8639040864877727, "5");
            look(f, -724.7996826171875F, 45.750099182128906F);
            air(f, 0.07013968714448993, 64.79673560066871, -0.5601666772939278, "6");
            f.input(FORWARD_JUMP);
            look(f, -724.649658203125F, 43.95009994506836F);
            assertEquals(state("short_grass"), f.player.compensatedWorld.getBlockStateIdAt(placed));
            var move = f.move(pos(0.0887293974740544, 64.49520087700593, -0.30000001192092896), false);
            f.tickEnd();
            var collided = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(collided.getFlags().isEmpty() && collided.getOffset() < 1.0E-5, "7: " + describe(collided));
            assertTrue(collided.isClientOnlyWorld(), "the move rests on the client's block");
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "the client is resynced");
            assertTrue(move.isCancelled(), "the server does not receive the move");
            assertEquals(state("short_grass"), f.player.compensatedWorld.getBlockStateIdAt(placed));
            assertEquals(target, f.player.getSetbackTeleportUtil().safePosition().getPos(), "the safe position stays");
        }
    }

    @Test
    void aJumpIntoTheClientsBlockAfterItsCorrectionIsAnsweredIsFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            SetBackData setback = withheldLeavesPlace(f);
            Vec3 target = setback.getTeleportData().getLocation();
            Vec3 delta = setback.getVelocity();
            setback.setComplete(true);
            f.pongThrough(f.player.lastTransactionSent.get());

            f.place(target, delta);
            look(f, -721.94970703125F, 39.600093841552734F);
            air(f, -0.011756925710471933, 65.16610926093821, -2.1092182615420434, "1");
            look(f, -722.9996948242188F, 42.600093841552734F);
            air(f, 0.0028763567830196735, 65.24918707874468, -1.788989879963287, "2");
            look(f, -725.0997314453125F, 47.25009536743164F);
            air(f, 0.017934173868439984, 65.25220334025373, -1.4780595683552997, "3");
            f.input(FORWARD_JUMP_SPRINT);
            f.command(PlayerCommandAction.START_SPRINTING);
            look(f, -726.1497192382812F, 50.55009841918945F);
            air(f, 0.03436511221727301, 65.17675927506424, -1.1697794692241406, "4");
            look(f, -725.9996948242188F, 50.55009841918945F);
            air(f, 0.05198000380732992, 65.02442408821369, -0.8639040864877727, "5");
            look(f, -724.7996826171875F, 45.750099182128906F);
            air(f, 0.07013968714448993, 64.79673560066871, -0.5601666772939278, "6");
            f.input(FORWARD_JUMP);
            look(f, -724.649658203125F, 43.95009994506836F);
            var collided = f.tick(pos(0.0887293974740544, 64.49520087700593, -0.30000001192092896), false);
            assertFalse(collided.isClientOnlyWorld());
            assertFalse(collided.getFlags().isEmpty(), "7: " + describe(collided));
        }
    }

    @Test
    void aClientBefore1_21_11KeepsTheServerBlockForAPlaceWithheldDuringASetback() throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_1_21_9);
            int sent = f.player.lastTransactionSent.get();
            withheldLeavesPlace(f);
            assertEquals(state("short_grass"), f.player.compensatedWorld.getBlockStateIdAt(at(0, 64, 0)));
            assertTrue(f.player.lastTransactionSent.get() > sent, "the correction carries its own ping");
        }
    }

    @Test
    void aBedrockPlaceWithheldDuringASetbackKeepsTheServerBlockAndIsCorrected() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.movementPlatform = MovementPlatform.BEDROCK;
            int sent = f.player.lastTransactionSent.get();
            withheldLeavesPlace(f);
            BlockPos placed = at(0, 64, 0);
            assertEquals(state("short_grass"), f.player.compensatedWorld.getBlockStateIdAt(placed));
            assertFalse(f.player.compensatedWorld.isBedrockClientWritten(placed.getX(), placed.getY(), placed.getZ()));
            assertTrue(f.player.lastTransactionSent.get() > sent, "the correction carries its own ping");
        }
    }

    @Test
    void aPlaceAPlaceCheckCancelsDuringASetbackLeavesNoBlock() throws Exception {
        try (var f = new JavaTickFixture()) {
            BlockPos clicked = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, 2);
            BlockPos placed = clicked.relative(Direction.UP);
            int air = f.player.compensatedWorld.getBlockStateIdAt(placed);
            f.player.getInventory()
                    .inventory
                    .getInventoryStorage()
                    .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:stone", 64));
            f.player.getInventory().selectHotbarSlot(0);
            var fabricated = f.player.checkManager.getCheck(FabricatedPlace.class);
            fabricated.setEnabled(true);
            fabricated.reload();
            JavaTickFixture.setField(BlockPlaceCheck.class, fabricated, "cancelVL", 0);
            Vec3 standing = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
            f.place(standing, Vec3.ZERO);
            f.player.packetStateData.clientSidePosition = standing;
            look(f, 0, 45);
            SetbackFixtures.requireCorrection(
                    f.player.getSetbackTeleportUtil(),
                    new SetBackData(
                            new TeleportData(standing, new RelativeFlag(0), f.player.lastTransactionSent.get(), 1),
                            0,
                            0,
                            Vec3.ZERO,
                            false,
                            false));
            var place = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, clicked, Direction.UP, new Vec3d(1.25, 1.0, 0.5), false, false, 1);
            var event = f.event(ServerboundPackets.USE_ITEM_ON, place);
            f.listener.onUseItemOn(event, f.player, place);
            assertTrue(event.isCancelled(), "the use-on is withheld");
            assertTrue(fabricated.violations > 0, "FabricatedPlace flags the place");
            assertEquals(air, f.player.compensatedWorld.getBlockStateIdAt(placed));
        }
    }

    /** A leaves use-on withheld while a setback is pending, its correction answered three ticks later. */
    private static SetBackData withheldLeavesPlace(JavaTickFixture f) throws Exception {
        BlockPos clicked = at(0, 63, 0);
        BlockPos placed = at(0, 64, 0);
        f.player.compensatedWorld.updateBlock(clicked, state("grass_block"));
        f.player.compensatedWorld.updateBlock(placed, state("short_grass"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        var storage = f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:iron_sword", 1));
        storage.setItem(Inventory.SLOT_OFFHAND, ItemUtil.modelItems().stack("minecraft:red_poplar_leaves", 38));
        f.player.getInventory().selectHotbarSlot(0);
        f.input(FORWARD_JUMP);

        f.place(pos(0.0045178183747225376, 65.24918707874468, -1.7623985737335008), Vec3.ZERO);
        f.player.packetStateData.clientSidePosition = new Vec3(f.player.x, f.player.y, f.player.z);
        look(f, -723.149658203125F, 54.450096130371094F);
        Vec3 target = pos(-0.02671049442923845, 65.00133597911214, -2.4396086137921165);
        Vec3 delta = new Vec3(0.014288485668470855, 0.16477328182606651, 0.3108016399481903);
        var setback = new SetBackData(
                new TeleportData(target, new RelativeFlag(0), delta, f.player.lastTransactionSent.get(), 1),
                0,
                0,
                delta,
                false,
                false);
        SetbackFixtures.requireCorrection(f.player.getSetbackTeleportUtil(), setback);
        var place = new ServerboundUseItemOn(
                Hand.OFF_HAND,
                clicked,
                Direction.UP,
                new Vec3d(0.11710593849420547, 1.0, 0.2849924564361572),
                false,
                false,
                2432);
        var event = f.event(ServerboundPackets.USE_ITEM_ON, place);
        f.listener.onUseItemOn(event, f.player, place);
        assertTrue(event.isCancelled(), "the use-on is withheld");
        return setback;
    }

    private static PredictionResult air(JavaTickFixture f, double x, double y, double z, String seq) {
        var result = f.tick(pos(x, y, z), false);
        assertTrue(result.getFlags().isEmpty() && result.getOffset() < 1.0E-5, seq + ": " + describe(result));
        return result;
    }

    private static void look(JavaTickFixture f, float yaw, float pitch) {
        f.player.xRot = yaw;
        f.player.yRot = pitch;
    }

    private static Vec3 pos(double x, double y, double z) {
        return new Vec3(x, y, z);
    }

    private static BlockPos at(int x, int y, int z) {
        return new BlockPos(x, y, z);
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
