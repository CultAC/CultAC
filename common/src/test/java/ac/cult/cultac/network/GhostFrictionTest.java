package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.movement.GhostFriction;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The client keeps a refused placement until it applies the block-changed ack, and LivingEntity#travelInAir takes that
 * block's friction. Simulation accepts the slide; GhostFriction takes away the speed the server's block would not give,
 * and never flags.
 */
class GhostFrictionTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final int PACKED_ICE =
            DataTables.defaults().registry().block("minecraft:packed_ice").defaultState();
    private static final int STONE = BlockIds.STONE.defaultState();
    private static final int AIR = BlockIds.AIR.defaultState();
    private static final double ICE_FRICTION = 0.98F * 0.91F;
    private static final double STONE_FRICTION = 0.6F * 0.91F;
    // A client standing on the ground: LivingEntity#travelInAir's gravity, (0 - 0.08) * 0.98F.
    private static final double GROUNDED_Y = (0.0 - 0.08) * (double) 0.98F;

    @Test
    void anAcceptedIcePlacementKeepsItsSpeed() throws Exception {
        try (var f = new JavaTickFixture()) {
            GhostFriction check = enable(f);
            predictIce(f);
            answer(f, PACKED_ICE);
            drain(f);
            slide(f, 6);
            assertNoFlag(f, check);
            assertTrue(motions(f).isEmpty());
        }
    }

    @Test
    void aPlacementTheServerHasNotAnsweredKeepsItsSpeed() throws Exception {
        try (var f = new JavaTickFixture()) {
            GhostFriction check = enable(f);
            predictIce(f);
            drain(f);
            slide(f, 6);
            assertNoFlag(f, check);
            assertTrue(motions(f).isEmpty());
        }
    }

    @Test
    void aDisabledCheckLeavesTheSlide() throws Exception {
        try (var f = new JavaTickFixture()) {
            GhostFriction check = enable(f);
            check.setEnabled(false);
            predictIce(f);
            answer(f, STONE);
            drain(f);
            slide(f, 6);
            assertNoFlag(f, check);
            assertTrue(motions(f).isEmpty());
        }
    }

    /** Where the server left air, the ice's speed is measured against a block of default friction. */
    @Test
    void aSlideOnIceRefusedOverAGapLosesTheIceSpeed() throws Exception {
        try (var f = new JavaTickFixture()) {
            GhostFriction check = enable(f);
            predictIce(f);
            answer(f, AIR);
            drain(f);
            slide(f, 2);
            assertNoFlag(f, check);
            List<ClientboundEntityMotion> motions = motions(f);
            assertEquals(1, motions.size());
            assertEquals(0.5 * STONE_FRICTION * STONE_FRICTION, motions.getFirst().velocity().z(), 1.0E-4);
        }
    }

    @Test
    void aPendingCorrectionIsNotRepeated() throws Exception {
        try (var f = new JavaTickFixture()) {
            GhostFriction check = enable(f);
            predictIce(f);
            answer(f, STONE);
            drain(f);
            slide(f, 5);
            assertNoFlag(f, check);
            assertEquals(1, motions(f).size());
        }
    }

    private static void slide(JavaTickFixture f, int ticks) {
        double z = 0.5;
        double velocity = 0.5;
        f.place(new Vec3(0.5, FLOOR_Y, z), new Vec3(0, GROUNDED_Y, velocity));
        f.input(NONE);
        for (int tick = 0; tick < ticks; tick++) {
            z += velocity;
            PredictionResult result = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            assertTrue(exact(result), "tick " + tick + " " + describe(result));
            velocity *= ICE_FRICTION;
        }
    }

    private static GhostFriction enable(JavaTickFixture f) {
        f.player.nettyScheduler.removeScheduler();
        f.fixture.channel.runPendingTasks();
        f.fixture.registrar.register(routes -> {
            routes.send(
                    ClientboundPackets.PING,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new PacketPingListener().onPing(event, player, packet));
            routes.send(
                    ClientboundPackets.ENTITY_MOTION,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> player.packetEntityReplication.onSetEntityMotion(event, player, packet));
        });
        GhostFriction check = f.player.checkManager.getListener(GhostFriction.class);
        check.setEnabled(true);
        f.player.observer = new FlagLog();
        return check;
    }

    /** GhostFriction corrects without flagging: no violation and no flag reaches the player's observer. */
    private static void assertNoFlag(JavaTickFixture f, GhostFriction check) {
        assertEquals(0, check.violations);
        assertEquals(List.of(), ((FlagLog) f.player.observer).flagged);
    }

    private static final class FlagLog implements PlayerObserver {
        final List<Check> flagged = new ArrayList<>();

        @Override
        public void flagged(Check check, double violations) {
            if (check instanceof GhostFriction) flagged.add(check);
        }
    }

    /** One placement the client predicts: packed ice in the floor under the slide. */
    private static void predictIce(JavaTickFixture f) {
        CompensatedWorld world = f.player.compensatedWorld;
        world.advanceClientPredictionSequence(world.clientPredictionSequence() + 1);
        world.startPredicting();
        for (BlockPos pos : floor()) world.updateBlock(pos, PACKED_ICE);
        world.stopPredicting(world.clientPredictionSequence());
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
    }

    /** The server's block updates for the placement, then its block-changed ack, both still unread by the client. */
    private static void answer(JavaTickFixture f, int state) {
        CompensatedWorld world = f.player.compensatedWorld;
        f.player.sendTransaction();
        int transaction = f.player.lastTransactionSent.get();
        for (BlockPos pos : floor()) world.queueServerBlockUpdate(pos.x(), pos.y(), pos.z(), state, transaction);
        world.handlePredictionConfirmation(world.clientPredictionSequence());
    }

    private static List<BlockPos> floor() {
        List<BlockPos> floor = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -8; z <= 8; z++) floor.add(new BlockPos(x, FLOOR_Y - 1, z));
        }
        return floor;
    }

    private static void drain(JavaTickFixture f) {
        motions(f);
    }

    private static List<ClientboundEntityMotion> motions(JavaTickFixture f) {
        List<ClientboundEntityMotion> motions = new ArrayList<>();
        ByteBuf frame;
        while ((frame = f.fixture.channel.readOutbound()) != null) {
            try {
                int id = Wire.readVarInt(frame);
                Object packet = f.fixture.codec.read(PacketDirection.CLIENTBOUND, id, frame);
                if (packet instanceof ClientboundEntityMotion motion) motions.add(motion);
            } finally {
                frame.release();
            }
        }
        return motions;
    }
}
