package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import org.junit.jupiter.api.Test;

/**
 * A correction's bundle ends with ClientPacketListener#handleTeleportEntity on the player, whose Entity#setOnGround
 * holds until the client's next tick moves it. Minecraft#handleKeybinds digs before that tick, so
 * Player#getDestroySpeed divides by five when the bundle left the player off the ground: a netherite axe that breaks a
 * mushroom block at once on the ground only starts digging it.
 */
class CorrectionGroundMiningTest {
    private static final Vec3 ORIGIN = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos UNDER = new BlockPos(0, FLOOR_Y - 1, 0);
    private static final int MUSHROOM_BLOCK =
            DataTables.defaults().registry().block("minecraft:brown_mushroom_block").defaultState();

    @Test
    void aCorrectionOffTheGroundDigsAtTheAirborneSpeed() throws Exception {
        try (var f = settledWithAxe()) {
            assertTrue(damage(f) >= 1.0D, "on the ground: " + damage(f));
            correct(f, false);
            assertFalse(f.player.packetStateData.packetPlayerOnGround);
            assertEquals(9.0F / 5.0F / 0.2F / 30.0F, damage(f), 1.0E-6);
        }
    }

    @Test
    void aCorrectionOnTheGroundKeepsTheInstantBreak() throws Exception {
        try (var f = settledWithAxe()) {
            correct(f, true);
            assertTrue(f.player.packetStateData.packetPlayerOnGround);
            assertTrue(damage(f) >= 1.0D, "on the ground: " + damage(f));
        }
    }

    /** The client's next tick sets Entity#onGround from its own move, which the move packet then reports. */
    @Test
    void theNextTicksGroundReplacesTheCorrections() throws Exception {
        try (var f = settledWithAxe()) {
            correct(f, false);
            f.tick(ORIGIN, true);
            assertTrue(f.player.packetStateData.packetPlayerOnGround);
            assertTrue(damage(f) >= 1.0D, "on the ground: " + damage(f));
        }
    }

    /**
     * A 1.21.11 client standing on a mushroom block takes a correction whose bundle leaves it off the ground, starts
     * digging the block under it with a netherite axe, ticks in place off the ground, then lands on the block it kept
     * and reports the ground with no position. Each step is a recorded packet of one client.
     */
    @Test
    void landingOnTheBlockAnAirborneStartKeptRaisesNoFlag() throws Exception {
        try (var f = standingOnMushroomBlock()) {
            correct(f, false);
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            f.tick(ORIGIN, false);
            f.statusTick(true, false);
            assertEquals(0, f.player.checkManager.getNoFallPseudo().violations);
            assertEquals(MUSHROOM_BLOCK, f.player.compensatedWorld.getBlockStateIdAt(UNDER));
        }
    }

    /** A client that breaks the block it only started to dig falls where the block still stands. */
    @Test
    void fallingThroughTheBlockAnAirborneStartKeptFlags() throws Exception {
        try (var f = standingOnMushroomBlock()) {
            correct(f, false);
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            f.tick(ORIGIN, false);
            PredictionResult fall = f.tick(ORIGIN.add(0, JavaTickFixture.RESTING_Y, 0), false);
            JavaTickFixture.assertRejected(fall, "VerticalOffset");
        }
    }

    /** Ground over the block once it is gone is still spoofed. */
    @Test
    void claimingGroundOverTheBrokenBlockFlags() throws Exception {
        try (var f = standingOnMushroomBlock()) {
            correct(f, false);
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
            f.tick(ORIGIN, false);
            f.player.compensatedWorld.updateBlock(UNDER, BlockIds.AIR.defaultState());
            f.statusTick(true, false);
            assertTrue(f.player.checkManager.getNoFallPseudo().violations > 0);
        }
    }

    private static JavaTickFixture standingOnMushroomBlock() throws Exception {
        JavaTickFixture f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.player.compensatedWorld.updateBlock(UNDER, MUSHROOM_BLOCK);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(ORIGIN, Vec3.ZERO);
        f.tick(ORIGIN, true);
        f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:netherite_axe"));
        return f;
    }

    private static JavaTickFixture settledWithAxe() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.place(ORIGIN, Vec3.ZERO);
        f.tick(ORIGIN, true);
        f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:netherite_axe"));
        assertTrue(f.player.packetStateData.packetPlayerOnGround);
        return f;
    }

    private static double damage(JavaTickFixture f) {
        return BlockBreakSpeed.getBlockDamage(f.player, MUSHROOM_BLOCK);
    }

    /** A correction to the player's own position, answered as ClientPacketListener#handleMovePlayer answers it. */
    private static void correct(JavaTickFixture f, boolean onGround) {
        f.player.getSetbackTeleportUtil()
                .javaTeleports()
                .addSentCorrection(
                        ORIGIN, Vec3.ZERO, f.player.sendTrailingTransaction(), new RelativeFlag(0), 1000, onGround);
        TeleportData pending;
        while ((pending = f.player.getSetbackTeleportUtil().pendingTeleports.peek()) != null) {
            f.pongThrough(pending.getTransaction());
            Vec3 at = pending.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    pending.getTeleportId(),
                    new Vec3d(at.x, at.y, at.z),
                    pending.getFinalYaw(),
                    pending.getFinalPitch());
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
            assertTrue(f.player.getSetbackTeleportUtil().pendingTeleports.peek() != pending, "not accepted: " + at);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
