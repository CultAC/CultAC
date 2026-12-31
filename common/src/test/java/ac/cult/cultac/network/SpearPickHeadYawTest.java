package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.breaking.RotationBreak;
import ac.cult.cultac.checks.impl.scaffolding.RotationPlace;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * LocalPlayer#raycastHitResult picks an item's AttackRange along Entity#getHeadLookAngle, whose yaw is the one
 * LivingEntity#aiStep copied to the head last tick. A teleport turns the player and not its head, so a block picked
 * before the next aiStep with a spear in hand lies on neither the teleport's look nor the one the tick then sends.
 */
class SpearPickHeadYawTest {
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);

    private static final BlockPos AHEAD = new BlockPos(3, FLOOR_Y, 0);

    private static final BlockPos ASIDE = new BlockPos(0, FLOOR_Y, 3);

    private static final float PITCH = 20;

    private static final int SPEAR = 0;

    private static final int PICKAXE = 1;

    private static final int STONE = 2;

    @Disabled("Not ported: 58d4ddfa")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aDigPickedWithTheSpearBeforeTheSlotChangeFollowsTheHead(ClientVersion version) throws Exception {
        try (var t = new Turned(version, SPEAR)) {
            t.dig(AHEAD);
            t.select(PICKAXE);
            t.endTick();
            assertEquals(0, t.dug.getViolations());
        }
    }

    @Disabled("Not ported: 58d4ddfa")
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aPlacementPickedWithTheSpearBeforeTheSlotChangeFollowsTheHead(ClientVersion version) throws Exception {
        try (var t = new Turned(version, SPEAR)) {
            t.select(STONE);
            t.place(AHEAD);
            t.endTick();
            assertEquals(0, t.placed.getViolations());
        }
    }

    /** Without an AttackRange the pick follows Entity#getViewVector, which the teleport turned. */
    @Test
    void anItemWithoutAnAttackRangeDoesNotPickAlongTheHead() throws Exception {
        try (var t = new Turned(ClientVersion.V_26_3, PICKAXE)) {
            t.dig(AHEAD);
            t.endTick();
            assertEquals(1, t.dug.getViolations());
        }
        try (var t = new Turned(ClientVersion.V_26_3, STONE)) {
            t.place(AHEAD);
            t.endTick();
            assertEquals(1, t.placed.getViolations());
        }
    }

    /** ATTACK_RANGE came with 1.21.11. */
    @Test
    void anOlderClientDoesNotPickAlongTheHead() throws Exception {
        try (var t = new Turned(ClientVersion.V_1_21_9, SPEAR)) {
            t.dig(AHEAD);
            t.select(PICKAXE);
            t.endTick();
            assertEquals(1, t.dug.getViolations());
        }
    }

    @Test
    void aBlockOffTheHeadLookStillFlags() throws Exception {
        try (var t = new Turned(ClientVersion.V_26_3, SPEAR)) {
            t.dig(ASIDE);
            t.select(PICKAXE);
            t.endTick();
            assertEquals(1, t.dug.getViolations());
        }
        try (var t = new Turned(ClientVersion.V_26_3, SPEAR)) {
            t.select(STONE);
            t.place(ASIDE);
            t.endTick();
            assertEquals(1, t.placed.getViolations());
        }
    }

    /** The tick's aiStep turned the head to the look it sent. */
    @Test
    void theNextTickPicksAlongTheTurnedHead() throws Exception {
        try (var t = new Turned(ClientVersion.V_26_3, SPEAR)) {
            t.endTick();
            t.endTick();
            t.dig(AHEAD);
            t.select(PICKAXE);
            t.endTick();
            assertEquals(1, t.dug.getViolations());
        }
    }

    /** A player who looked at AHEAD last tick and whom a teleport has just turned the other way. */
    private static final class Turned implements AutoCloseable {
        final JavaTickFixture f;
        final Check dug;
        final Check placed;
        private int sequence;

        Turned(ClientVersion version, int slot) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            dug = f.player.checkManager.getCheck(RotationBreak.class);
            dug.setEnabled(true);
            placed = f.player.checkManager.getCheck(RotationPlace.class);
            placed.setEnabled(true);
            f.player.setExperimentalChecks(true);
            f.player.compensatedWorld.updateBlock(AHEAD, BlockIds.STONE.defaultState());
            f.player.compensatedWorld.updateBlock(ASIDE, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            var storage = f.player.getInventory().inventory.getInventoryStorage();
            storage.setItem(Inventory.HOTBAR_OFFSET + SPEAR, OfflineCultTestBootstrap.item("minecraft:iron_spear"));
            storage.setItem(Inventory.HOTBAR_OFFSET + PICKAXE, OfflineCultTestBootstrap.item("minecraft:iron_pickaxe"));
            storage.setItem(Inventory.HOTBAR_OFFSET + STONE, OfflineCultTestBootstrap.item("minecraft:stone"));
            f.player.getInventory().selectHotbarSlot(slot);

            f.place(AT, Vec3.ZERO);
            look(-90);
            f.tickEnd();
            f.teleport(f.player.sendTrailingTransaction(), AT, new RelativeFlag(0), 0, 0, 90, PITCH);
        }

        void look(float yaw) {
            var packet = new ServerboundMovePlayer(AT.x, AT.y, AT.z, yaw, PITCH, true, false, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        }

        void endTick() {
            look(180);
            f.tickEnd();
        }

        void select(int slot) {
            early(ServerboundPackets.SET_CARRIED_ITEM, new ServerboundSetCarriedItem(slot));
            f.selectHotbarSlot(slot);
        }

        void dig(BlockPos position) {
            early(
                    ServerboundPackets.PLAYER_ACTION,
                    new ServerboundPlayerAction(
                            PlayerAction.START_DESTROY_BLOCK, position, Direction.WEST, ++sequence));
            f.dig(PlayerAction.START_DESTROY_BLOCK, position, Direction.WEST);
        }

        void place(BlockPos against) {
            early(
                    ServerboundPackets.USE_ITEM_ON,
                    new ServerboundUseItemOn(
                            Hand.MAIN_HAND, against, Direction.WEST, new Vec3d(0, 0.5, 0.5), false, false, ++sequence));
            f.useItemOn(against, Direction.WEST);
        }

        private <T extends ServerboundPacket> void early(PacketType<T> type, T packet) {
            f.player.checkManager.dispatchEarlyReceive(f.event(type, packet));
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
