package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * Entity#move multiplies the movement by the block's stuck speed before Entity#collide, then zeroes the delta movement.
 * A setback's correction tick in a cobweb moves the player as slowly as the client's own tick would.
 */
class SetbackStuckSpeedTest {
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    // WebBlock#entityInside: makeStuckInBlock(state, new Vec3(0.25, 0.05F, 0.25)).
    private static final double COBWEB_Y = 0.05F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void aCorrectionTickInACobwebMovesAsSlowlyAsTheClient() throws Exception {
        try (var f = new JavaTickFixture()) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            int cobweb =
                    DataTables.defaults().registry().block("minecraft:cobweb").defaultState();
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), cobweb);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(STANDING, GROUNDED);
            f.playerPosition(STANDING, Vec3.ZERO, Set.of());
            f.pongThrough(f.player.sendTrailingTransaction());
            f.input(NONE);
            f.tick(STANDING, true);
            f.tick(STANDING, true);

            // A knockback the client may not have taken yet, so the correction owes it.
            f.velocity(new Vec3(0, 0.5, 0));
            // A movement no tick reaches; the correction tick stands in for it.
            f.move(STANDING.add(0, 2, 0), false);
            f.tickEnd();

            SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
            SetBackData setback = teleports.getRequiredSetBack();
            assertNotNull(setback);
            assertTrue(teleports.isPendingSetback(), "the impossible movement was not set back");
            double rise = setback.getTeleportData().getLocation().y - STANDING.y;
            assertEquals(0.5 * COBWEB_Y, rise, 1.0E-9, "the correction tick ignored the cobweb's stuck speed");
        }
    }

    /**
     * A web only in the block above the feet block meets the standing box, so each tick of the setback's wait, with or
     * without a position, sets its multiplier again, and the first walk after the correction starts slowed.
     */
    @Test
    void aTickWithoutAPositionWhileASetbackWaitsKeepsATorsoWebsSlowedWalk() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 target = setBackUnderATorsoWeb(f);
            f.input(FORWARD);
            PredictionResult slowed = f.tick(target.add(0, 0, WALK * 0.25), true);
            assertTrue(exact(slowed), describe(slowed));
        }
    }

    @Test
    void aTickWithoutAPositionWhileASetbackWaitsLeavesNoFullSpeedWalkUnderATorsoWeb() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 target = setBackUnderATorsoWeb(f);
            f.input(FORWARD);
            PredictionResult walk = f.tick(target.add(0, 0, WALK), true);
            assertTrue(walk.getOffset() > 1.0E-5, describe(walk));
        }
    }

    /** Stands under a web at torso height, sends a move no tick reaches, idles without a position, accepts. */
    private static Vec3 setBackUnderATorsoWeb(JavaTickFixture f) {
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 1, 0), BlockIds.COBWEB.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(STANDING, GROUNDED);
        f.playerPosition(STANDING, Vec3.ZERO, Set.of());
        f.pongThrough(f.player.sendTrailingTransaction());
        f.input(NONE);
        PredictionResult stood = f.tick(STANDING, true);
        stood = f.tick(STANDING, true);
        assertTrue(exact(stood), describe(stood));

        f.move(STANDING.add(0, 2, 0), false);
        f.tickEnd();
        f.fixture.channel.runPendingTasks();
        SetbackTeleportUtil teleports = f.player.getSetbackTeleportUtil();
        assertTrue(teleports.isPendingSetback(), "the impossible movement was not set back");
        f.tickEnd();
        f.tickEnd();

        SetBackData correction = teleports.getRequiredSetBack();
        Vec3 target = correction.getTeleportData().getLocation();
        f.pongThrough(correction.getTeleportData().getTransaction());
        var accept = new ServerboundAcceptTeleportation(
                correction.getTeleportData().getTeleportId(), new Vec3d(target.x, target.y, target.z), 0.0F, 0.0F);
        new PacketServerTeleport()
                .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, accept), f.player, accept);
        assertTrue(correction.isComplete(), "the correction was not accepted");
        f.pongThrough(f.player.lastTransactionSent.get());
        return target;
    }
}
