package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.breaking.FastBreak;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * LocalPlayer#sendPosition sends nothing in a tick that ends on the position and onGround it last sent, and
 * Player#getDestroySpeed of the next tick reads that onGround.
 */
class SilentTickMiningTest {
    private static final Vec3 ORIGIN = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final int STONE = DataTables.defaults().registry().block("minecraft:stone").defaultState();
    /** An iron pickaxe's ticks on stone: 1 / (6 / 1.5 / 30) on the ground, five times that off it. */
    private static final int GROUND_TICKS = 8;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aStandingClientDigsAtFullSpeedAfterASilentTick(ClientVersion version) throws Exception {
        try (var f = settled(version)) {
            correct(f);
            assertFalse(f.player.packetStateData.packetPlayerOnGround);
            tickEnd(f);
            dig(f, new BlockPos(0, FLOOR_Y, 2), GROUND_TICKS);
            assertEquals(0, fastBreak(f).getViolations());
        }
    }

    /** The same client breaks each of five blocks in half the ticks. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_4"})
    void fasterBreaksAfterASilentTickFlag(ClientVersion version) throws Exception {
        try (var f = settled(version)) {
            correct(f);
            tickEnd(f);
            for (int i = -2; i <= 2; i++) dig(f, new BlockPos(i, FLOOR_Y, 2), GROUND_TICKS / 2);
            assertTrue(fastBreak(f).getViolations() > 0);
        }
    }

    private static void dig(JavaTickFixture f, BlockPos target, int ticks) throws Exception {
        f.player.compensatedWorld.updateBlock(target, STONE);
        f.dig(PlayerAction.START_DESTROY_BLOCK, target, Direction.NORTH);
        swing(f);
        tickEnd(f);
        for (int tick = 1; tick < ticks; tick++) {
            swing(f);
            tickEnd(f);
        }
        f.dig(PlayerAction.STOP_DESTROY_BLOCK, target, Direction.NORTH);
        swing(f);
        tickEnd(f);
    }

    private static void swing(JavaTickFixture f) {
        f.player.checkManager.dispatchEarlyReceive(f.event(ServerboundPackets.SWING, ServerboundSwing.PUNCH));
    }

    private static void tickEnd(JavaTickFixture f) {
        f.player.checkManager.dispatchEarlyReceive(
                f.event(ServerboundPackets.CLIENT_TICK_END, ServerboundPackets.CLIENT_TICK_END.opaqueValue()));
        f.tickEnd();
    }

    private static FastBreak fastBreak(JavaTickFixture f) {
        return f.player.checkManager.getCheck(FastBreak.class);
    }

    private static JavaTickFixture settled(ClientVersion version) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(ORIGIN, Vec3.ZERO);
        f.tick(ORIGIN, true);
        f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:iron_pickaxe"));
        fastBreak(f).setEnabled(true);
        return f;
    }

    /** A correction to the player's own position off the ground, answered as ClientPacketListener#handleMovePlayer answers it. */
    private static void correct(JavaTickFixture f) {
        f.player.getSetbackTeleportUtil()
                .javaTeleports()
                .addSentCorrection(
                        ORIGIN, Vec3.ZERO, f.player.sendTrailingTransaction(), new RelativeFlag(0), 1000, false);
        TeleportData pending;
        while ((pending = f.player.getSetbackTeleportUtil().pendingTeleports.peek()) != null) {
            f.pongThrough(pending.getTransaction());
            Vec3 target = pending.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    pending.getTeleportId(),
                    new Vec3d(target.x, target.y, target.z),
                    pending.getFinalYaw(),
                    pending.getFinalPitch());
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
            assertTrue(f.player.getSetbackTeleportUtil().pendingTeleports.peek() != pending, "not accepted: " + target);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
