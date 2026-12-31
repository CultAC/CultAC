package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class SpearBorderPickTest {
    // A head yaw of -67.5 and a pitch of 11.25 land on exact sine table entries. The ray runs mostly east
    // but leaves through the south border. CollisionGetter clamps Z alone and keeps EAST as the direction.
    private static final double X = 0.5 + 4.5 * ((float) Math.sin(3 * Math.PI / 8) * (float) Math.cos(Math.PI / 16));
    private static final double Y = FLOOR_Y + (double) 1.62F - 4.5 * (float) Math.sin(Math.PI / 16);
    private static final BlockPos HIT = new BlockPos(4, FLOOR_Y, 1);
    private static final Vec3d CURSOR = new Vec3d((float) (X - 4), (float) (Y - FLOOR_Y), (float) (1 - 1.0E-5F));

    @Test
    void pickBeforeHotbarChangeAndPitchReportCanLandOnAir() throws Exception {
        try (var f = setup(true)) {
            f.player.checkManager.dispatchEarlyReceive(
                    f.event(ServerboundPackets.SET_CARRIED_ITEM, new ServerboundSetCarriedItem(1)));
            f.selectHotbarSlot(1);
            assertEquals(0, use(f, Direction.EAST, CURSOR, true));
        }
    }

    @Test
    void theBorderBitDoesNotGrantAHitWithoutAnItemRay() throws Exception {
        try (var f = setup(false)) {
            assertEquals(1, use(f, Direction.EAST, CURSOR, true));
        }
    }

    @Test
    void onlyTheClampedEndpointAndOriginalDirectionMatch() throws Exception {
        try (var f = setup(true)) {
            assertEquals(1, use(f, Direction.SOUTH, CURSOR, true));
        }
        try (var f = setup(true)) {
            var beside = new Vec3d(Math.nextUp((float) CURSOR.x()), CURSOR.y(), CURSOR.z());
            assertEquals(1, use(f, Direction.EAST, beside, true));
        }
        try (var f = setup(true)) {
            assertEquals(1, use(f, Direction.EAST, CURSOR, false));
        }
    }

    @Test
    void aNearerOutlineStopsTheRayBeforeItLeaves() throws Exception {
        try (var f = setup(true)) {
            f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y + 1, 0), BlockIds.STONE.defaultState());
            assertEquals(1, use(f, Direction.EAST, CURSOR, true));
        }
    }

    @Test
    void shrinkingBorderPicksAtThePreviousWorldTickSize() throws Exception {
        // Two world ticks into 12 -> 10 over four ticks, getMaxZ(0) is -4 + 11.5 / 2.
        try (var f = shrinking(-4)) {
            var cursor = new Vec3d(CURSOR.x(), CURSOR.y(), (float) (0.75 - 1.0E-5F));
            assertEquals(0, use(f, Direction.EAST, cursor, true));
        }
        try (var f = shrinking(-4)) {
            var next = new Vec3d(CURSOR.x(), CURSOR.y(), (float) (0.5 - 1.0E-5F));
            assertEquals(1, use(f, Direction.EAST, next, true));
        }
    }

    @Test
    void aClampedNorthHitNeedsTheBlockOriginInsideTheBorder() throws Exception {
        // Mirror the ray across Z = 1.5. Both clamps land in block Z = 1, but MultiPlayerGameMode
        // can send the use only when the block's integer Z is at least getMinZ(0).
        try (var f = shrinking(6.75)) {
            f.place(new Vec3(0.5, FLOOR_Y, 2.5), Vec3.ZERO);
            f.player.headYaw = -112.502F;
            assertEquals(0, use(f, Direction.EAST, new Vec3d(CURSOR.x(), CURSOR.y(), 0), true));
        }
        try (var f = shrinking(7)) {
            f.place(new Vec3(0.5, FLOOR_Y, 2.5), Vec3.ZERO);
            f.player.headYaw = -112.502F;
            assertEquals(1, use(f, Direction.EAST, new Vec3d(CURSOR.x(), CURSOR.y(), 0.25), true));
        }
    }

    private static JavaTickFixture shrinking(double centerZ) throws Exception {
        var f = setup(true, new ClientboundInitializeBorder(0, centerZ, 12, 10, 4, 29_999_984));
        var border = f.player.checkManager.getWorldBorder();
        border.onPlayerTickEnd(null);
        border.onPlayerTickEnd(null);
        assertEquals(11.5, border.getBlockInteractionDiameter());
        return f;
    }

    private static JavaTickFixture setup(boolean spear) throws Exception {
        return setup(spear, new ClientboundInitializeBorder(0, -4, 12, 12, 0, 29_999_984));
    }

    private static JavaTickFixture setup(boolean spear, ClientboundInitializeBorder packet) throws Exception {
        var f = new JavaTickFixture();
        f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
        f.player.checkManager.getCheck(PlaceVisibility.class).setEnabled(true);
        f.player.setExperimentalChecks(true);
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
        f.player.headYaw = -67.5F;
        if (spear) {
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            storage.setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:iron_spear"));
            f.player.getInventory().selectHotbarSlot(0);
        }
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.INITIALIZE_BORDER, packet, false);
        f.player.checkManager.getWorldBorder().onInitializeBorder(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static double use(JavaTickFixture f, Direction face, Vec3d cursor, boolean border) {
        var packet = new ServerboundUseItemOn(Hand.MAIN_HAND, HIT, face, cursor, false, border, 1);
        f.player.checkManager.dispatchEarlyReceive(f.event(ServerboundPackets.USE_ITEM_ON, packet));
        return f.player.checkManager.getCheck(PlaceVisibility.class).getViolations();
    }
}
