package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.packetorder.PacketOrderI;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * From 26.4 Minecraft#pauseGame cancels an item use with CANCEL_USE_ITEM. It runs as input events are polled or after
 * the frame's ticks, never inside Minecraft#tick, so a cancel follows no attack, use, pick or dig of its own tick.
 */
class PacketOrderICancelUseItemTest {
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos DUG = new BlockPos(1, FLOOR_Y - 1, 1);

    @Test
    void aCancelBetweenTicksDoesNotFlag() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            f.place(STAND, Vec3.ZERO);
            PacketOrderI check = f.player.checkManager.getListener(PacketOrderI.class);
            use(f);
            f.tick(STAND, true);
            cancel(f);
            f.tick(STAND, true);
            assertEquals(0, check.getViolations());
        }
    }

    @Test
    void aCancelAfterAUseOfItsOwnTickFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            f.place(STAND, Vec3.ZERO);
            PacketOrderI check = f.player.checkManager.getListener(PacketOrderI.class);
            f.tick(STAND, true);
            use(f);
            cancel(f);
            assertEquals(1, check.getViolations());
        }
    }

    @Test
    void aCancelAfterADigOfItsOwnTickFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            f.place(STAND, Vec3.ZERO);
            PacketOrderI check = f.player.checkManager.getListener(PacketOrderI.class);
            f.tick(STAND, true);
            var dig = new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, DUG, Direction.UP, 1);
            f.listener.onPlayerAction(f.event(ServerboundPackets.PLAYER_ACTION, dig), f.player, dig);
            cancel(f);
            assertEquals(1, check.getViolations());
        }
    }

    /** LocalPlayer#cancelUsingItem: the action at BlockPos.ZERO, Direction.DOWN and sequence 0. */
    private static void cancel(JavaTickFixture f) {
        var packet =
                new ServerboundPlayerAction(PlayerAction.CANCEL_USE_ITEM, new BlockPos(0, 0, 0), Direction.DOWN, 0);
        f.listener.onPlayerAction(f.event(ServerboundPackets.PLAYER_ACTION, packet), f.player, packet);
    }

    private static void use(JavaTickFixture f) {
        var packet = new ServerboundUseItemOn(
                Hand.MAIN_HAND,
                new BlockPos(2, FLOOR_Y - 1, 1),
                Direction.UP,
                new Vec3d(0.229, 1.0, 0.8),
                false,
                false,
                0);
        f.listener.onUseItemOn(f.event(ServerboundPackets.USE_ITEM_ON, packet), f.player, packet);
    }
}
