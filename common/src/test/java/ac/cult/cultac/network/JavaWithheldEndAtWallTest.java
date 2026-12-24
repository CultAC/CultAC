package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client walks along the space of a block it broke and enters it by less than LocalPlayer#sendPosition's 2.0E-4. The
 * server puts the block back and teleports the client to its face. The next travel is the same input, which
 * Entity#collide stops at the face: it ends within the 2.0E-4 of xLast, so the client sends no position and stands
 * outside the block.
 */
class JavaWithheldEndAtWallTest {
    /** The player's box ends at the block boundary z = 0. */
    private static final Vec3 SPOT = new Vec3(0.5, FLOOR_Y, (double) (0.6F / 2.0F));

    private static final BlockPos BROKEN = new BlockPos(0, FLOOR_Y, -1);
    private static final ServerboundPlayerInput FORWARD_LEFT =
            new ServerboundPlayerInput(true, false, true, false, false, false, false);
    private static final float YAW = 135.08F;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theFaceStopsATravelThatSendsNoPosition(ClientVersion version) throws Exception {
        try (var f = againstTheFace(version)) {
            assertEquals(0.0, phase(f).violations);

            Vec3 withheld = walk();
            Vec3 next = SPOT.add(withheld.x + withheld.x * (double) (0.6F * 0.91F) + withheld.x, 0, 0);
            PredictionResult result = f.tick(next, true);
            assertTrue(exact(result), describe(result));
            assertEquals(0.0, phase(f).violations);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSentMovePastTheFaceFlags(ClientVersion version) throws Exception {
        try (var f = againstTheFace(version)) {
            f.tick(SPOT.add(2 * walk().x, 0, -1.0E-3), true);
            assertTrue(phase(f).violations > 0);
        }
    }

    private static JavaTickFixture againstTheFace(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.nettyScheduler.removeScheduler();
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.player.xRot = YAW;
        f.place(SPOT, Vec3.ZERO);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(SPOT, Vec3.ZERO));
        PredictionResult stood = f.tick(SPOT, true);
        assertTrue(exact(stood), describe(stood));

        f.input(FORWARD_LEFT);
        PredictionResult sent = f.tick(SPOT.add(walk()), true);
        assertTrue(exact(sent), describe(sent));

        f.player.compensatedWorld.updateBlock(BROKEN, BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.teleport(SPOT, new RelativeFlag(0));
        var rot = new ServerboundMovePlayer(0, 0, 0, YAW + 1.0E-3F, 0, true, true, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.tickEnd();
        f.player.xRot = 135.0F;
        return f;
    }

    /** Entity#getInputVector of the diagonal at the walking speed, from rest: almost along the face, 1.4E-4 into it. */
    private static Vec3 walk() {
        float radians = YAW * (float) (Math.PI / 180.0);
        double sin = VanillaMath.sin(radians);
        double cos = VanillaMath.cos(radians);
        double axis = 0.1F * Math.sqrt(0.5);
        return new Vec3(axis * cos - axis * sin, 0, axis * cos + axis * sin);
    }

    private static Phase phase(JavaTickFixture f) {
        return f.player.checkManager.getCheck(Phase.class);
    }
}
