package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * PlayerChunkSender#dropChunk sends ClientboundForgetLevelChunkPacket for the columns a player leaves when the server
 * takes it elsewhere. The column is unloaded here as soon as the client may have read that packet. A client that ticks
 * first takes a velocity handled before it with the column's blocks still there.
 */
class VelocityOnUnloadedColumnTest {
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);
    /** The last teleport the client accepted, more than four blocks away. */
    private static final Vec3 TELEPORTED = new Vec3(0.5, FLOOR_Y, 7.5);
    private static final Vec3 VELOCITY = new Vec3(0.6, -0.3, 0.2);
    /** {@link #VELOCITY} clipped by the floor and the wall one block east. */
    private static final Vec3 TAKEN = new Vec3(0.699999988079071, FLOOR_Y, 0.7);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aVelocityClippedByTheUnloadedColumnIsTaken(ClientVersion version) throws Exception {
        try (var f = pushed(version)) {
            unload(f);
            var result = f.tick(TAKEN, true);
            assertTrue(result.isExempt(), describe(result));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().violations);
        }
    }

    @Test
    void theSameMoveIsExactWhileTheColumnIsLoaded() throws Exception {
        try (var f = pushed(ClientVersion.V_26_3)) {
            var result = f.tick(TAKEN, true);
            assertTrue(exact(result), describe(result));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().violations);
        }
    }

    /** The old LocalPlayer ticks until it reads the respawn, with the velocity it was sent before it. */
    @Test
    void aVelocityIgnoredBeforeTheRespawnIsReadFlags() throws Exception {
        try (var f = pushed(ClientVersion.V_26_3)) {
            f.player.getSetbackTeleportUtil().respawnSent();
            f.tick(AT, true);
            assertTrue(f.player.checkManager.getKnockbackHandler().violations > 0);
        }
    }

    /** Only the column the player is on leaves its velocity unjudged. */
    @Test
    void aVelocityIgnoredOnAnotherLoadedColumnFlags() throws Exception {
        try (var f = pushed(ClientVersion.V_26_3)) {
            var world = f.player.compensatedWorld;
            int transaction = f.player.sendTransactionAndGetId();
            world.removeChunkLater(world.getVisibleDimension(), 1, 1, transaction);
            f.pongThrough(transaction);
            f.tick(AT, true);
            assertTrue(f.player.checkManager.getKnockbackHandler().violations > 0);
        }
    }

    /** A player between the floor and a wall who has a velocity to take in its next tick. */
    private static JavaTickFixture pushed(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var world = f.player.compensatedWorld;
        world.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        world.updateBlock(new BlockPos(1, FLOOR_Y + 1, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
        var teleport = new SetBackData(
                new TeleportData(TELEPORTED, new RelativeFlag(0), 0, 1), 0, 0, Vec3.ZERO, false, true);
        teleport.setComplete(true);
        SetbackFixtures.requireCorrection(f.player.getSetbackTeleportUtil(), teleport);
        f.place(AT, Vec3.ZERO);
        f.pongThrough(Math.max(1, f.player.sendTrailingTransaction()));
        f.pongThrough(f.velocity(VELOCITY));
        return f;
    }

    private static void unload(JavaTickFixture f) {
        var world = f.player.compensatedWorld;
        int transaction = f.player.sendTransactionAndGetId();
        world.removeChunkLater(world.getVisibleDimension(), 0, 0, transaction);
        f.pongThrough(transaction);
    }
}
