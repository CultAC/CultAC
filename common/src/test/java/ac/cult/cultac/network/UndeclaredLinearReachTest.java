package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.visibility.AttackPlayerVisibility;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * A 26.3 client may give remote players LinearInterpolationHandler and declare nothing. It trails a player walking away
 * by more than the stepped handler does, so it reaches one the stepped handler shows out of reach.
 */
class UndeclaredLinearReachTest {
    private static final int TARGET = 100;
    private static final double Y = JavaTickFixture.FLOOR_Y;
    private static final double WALK = 0.215;

    @Test
    void hitsWhereTheLinearHandlerShowsTheTargetAreInReach() throws Exception {
        try (var c = new Client(ClientVersion.V_26_3)) {
            c.walkFollowed(WALK);
            for (int hit = 0; hit < 5; hit++) {
                assertTrue(c.linearFace() < c.steppedFace() - 0.05, "the linear handler trails");
                c.attackFrom((c.linearFace() + c.steppedFace()) / 2 - 3.0);
                c.walk(WALK, 4);
            }
            assertEquals(0, c.flags());
        }
    }

    @Test
    void aWallBeforeTheLinearTargetHidesIt() throws Exception {
        try (var c = new Client(ClientVersion.V_26_3)) {
            var visibility = c.f.player.checkManager.getCheck(AttackPlayerVisibility.class);
            visibility.setEnabled(true);
            c.walkFollowed(WALK);
            double from = (c.linearFace() + c.steppedFace()) / 2 - 3.0;
            c.attackFrom(from);
            assertEquals(0, visibility.violations);
            c.wallAt((int) Math.floor(from) + 1);
            c.attackFrom(from);
            assertEquals(1, visibility.violations);
            assertEquals(0, c.flags(), "the linear handler shows the target in reach");
        }
    }

    @Test
    void aSmallReachBeyondBothFlags() throws Exception {
        try (var c = new Client(ClientVersion.V_26_3)) {
            c.walkFollowed(WALK);
            c.attackFrom(c.linearFace() - 3.05);
            assertEquals(1, c.flags());
            c.walk(WALK, 4);
            c.attackFrom(c.linearFace() - 3.05);
            assertEquals(2, c.flags());
        }
    }

    @Test
    void twoHitsOnlyTheSteppedHandlerExplainsEndTheAllowance() throws Exception {
        try (var c = new Client(ClientVersion.V_26_3)) {
            c.walkFollowed(-WALK);
            assertTrue(c.steppedFace() < c.linearFace() - 0.05, "the stepped handler leads");
            for (int hit = 0; hit < 2; hit++) {
                c.attackFrom((c.linearFace() + c.steppedFace()) / 2 - 3.0);
                c.walk(-WALK, 4);
            }
            assertEquals(0, c.flags());
            c.walk(WALK, 20);
            assertNull(c.target().linearTwin(c.f.player));
            c.attackFrom(c.steppedFace() - 3.05);
            assertEquals(1, c.flags());
        }
    }

    @Test
    void anOlderClientIsNotFollowed() throws Exception {
        try (var c = new Client(ClientVersion.V_26_2)) {
            c.attackFrom(c.steppedFace() - 2.0);
            c.walk(WALK, 40);
            assertNull(c.target().linearTwin(c.f.player));
        }
    }

    private static final class Client implements AutoCloseable {
        final JavaTickFixture f;
        private double z = 3.5;

        Client(ClientVersion version) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.place(new Vec3(0.5, Y, 0.5), Vec3.ZERO);
            f.addRemotePlayer(TARGET, new Vec3(0.5, Y, z), GameMode.SURVIVAL);
            f.player.checkManager.getCheck(PlayerReach.class).setEnabled(true);
            f.player.checkManager.getCheck(PlayerHitboxes.class).setEnabled(true);
        }

        PacketEntityPlayer target() {
            return (PacketEntityPlayer) f.player.compensatedEntities.getEntity(TARGET);
        }

        /** A close first attack starts the following, which a move in progress delays. */
        void walkFollowed(double perTick) {
            attackFrom(steppedFace() - 1.0);
            walk(perTick, 30);
            assertNotNull(target().linearTwin(f.player));
        }

        /** A server that reports the target's two ticks of walking every second tick. */
        void walk(double perTick, int ticks) {
            for (int tick = 0; tick < ticks; tick++) {
                if (tick % 2 == 0) {
                    var steps = List.of(
                            new PositionPath.Step(new Vec3d(0.5, Y, z + perTick), 1),
                            new PositionPath.Step(new Vec3d(0.5, Y, z + 2 * perTick), 1));
                    z += 2 * perTick;
                    target().onPositionPath(
                                    EntityPositionPath.fromProtocol(new PositionPath.Stepped(steps)),
                                    true,
                                    false,
                                    0,
                                    0,
                                    f.player);
                }
                f.player.compensatedEntities.tickClientEntities(entity -> entity.onMovement(f.player, true));
            }
        }

        void wallAt(int wallZ) {
            for (int x = -2; x <= 2; x++) {
                for (int y = 0; y < 3; y++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, (int) Y + y, wallZ), BlockIds.STONE.defaultState());
                }
            }
        }

        double steppedFace() {
            return target().getPossibleCollisionBoxes().minZ;
        }

        double linearFace() {
            return target().linearTwin(f.player).getPossibleCollisionBoxes().minZ;
        }

        void attackFrom(double fromZ) {
            f.place(new Vec3(0.5, Y, fromZ), Vec3.ZERO);
            var attack =
                    new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            var event = f.event(ServerboundPackets.INTERACT, attack);
            f.player.checkManager.dispatchEarlyReceive(event);
            f.player.checkManager.dispatchReceiveHandlers(event);
            f.player.checkManager.getCheck(PlayerReach.class).endClientTick();
        }

        double flags() {
            return f.player.checkManager.getCheck(PlayerReach.class).violations
                    + f.player.checkManager.getCheck(PlayerHitboxes.class).violations;
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
