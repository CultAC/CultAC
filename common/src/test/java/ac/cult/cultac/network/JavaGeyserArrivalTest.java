package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.WorldPackets.BlockUpdate;
import ac.cult.cultac.network.packet.WorldPackets.SectionBlocksUpdate;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class JavaGeyserArrivalTest {
    @ParameterizedTest
    @CsvSource({"1, 1, true", "2, 2, true", "3, 3, true", "7, 3, true", "2, 3, false", "7, 4, false", "0, 1, false"})
    void anActivePlumeTicksWhileThePlayerWaitsForTheLevel(int activeTicks, int impulses, boolean legal)
            throws Exception {
        checkLoading(activeTicks, impulses, legal, false);
    }

    @ParameterizedTest
    @CsvSource({"1, 1, true", "3, 3, true", "7, 4, false", "0, 1, false"})
    void aFreshLoginStartsWithTheNewPlayersVelocity(int activeTicks, int impulses, boolean legal)
            throws Exception {
        checkLoading(activeTicks, impulses, legal, true);
    }

    private static void checkLoading(int activeTicks, int impulses, boolean legal, boolean login) throws Exception {
        try (var f = new JavaTickFixture()) {
            var pos = new BlockPos(0, FLOOR_Y + 1, 0);
            var at = new Vec3(0.5, FLOOR_Y + 2, 0.5);
            var world = f.player.compensatedWorld;
            int active = BlockProps.POTENT_SULFUR_STATE.with(BlockIds.POTENT_SULFUR.defaultState(), 3);
            int dormant = BlockProps.POTENT_SULFUR_STATE.with(BlockIds.POTENT_SULFUR.defaultState(), 1);
            world.updateBlock(pos, active);
            world.updateBlock(pos.above(), BlockIds.WATER.defaultState());
            f.player.packetStateData.playerLoadedIntoLevel = false;
            f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
            if (login) f.playerPosition(at, Vec3.ZERO, Set.of());
            else f.place(at, Vec3.ZERO);
            for (int i = 0; i < activeTicks; i++) f.tickEnd();
            world.updateBlock(pos, dormant);
            f.tickEnd();
            f.player.packetStateData.playerLoadedIntoLevel = true;
            var first = f.tick(at.add(0, impulses * (double) 0.2F, 0), false);
            if (legal) assertTrue(exact(first), describe(first));
            else assertRejected(first, "VerticalOffset");
        }
    }

    @ParameterizedTest
    @CsvSource({"false, false, 0", "true, false, 0", "false, true, 0", "true, true, 0", "true, false, 0.041"})
    void theFirstTickUsesOnlyUpdatesAlreadyHandled(boolean section, boolean early, double extra) throws Exception {
        try (var f = new JavaTickFixture()) {
            var pos = new BlockPos(0, FLOOR_Y + 1, 0);
            var at = new Vec3(0.7, FLOOR_Y + 2, 0.4);
            var world = f.player.compensatedWorld;
            int active = BlockProps.POTENT_SULFUR_STATE.with(BlockIds.POTENT_SULFUR.defaultState(), 3);
            int dormant = BlockProps.POTENT_SULFUR_STATE.with(BlockIds.POTENT_SULFUR.defaultState(), 1);
            world.updateBlock(pos, active);
            world.updateBlock(pos.above(), BlockIds.WATER.defaultState());
            world.updateBlock(new BlockPos(1, FLOOR_Y + 2, 0), BlockIds.STONE.defaultState());
            for (int i = 0; i < 3; i++) world.removeInvalidPistonLikeStuff(0);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, true));
            var from = new Vec3(0.5, FLOOR_Y, 20.5);
            world.updateBlock(new BlockPos(0, FLOOR_Y - 1, 20), BlockIds.STONE.defaultState());
            f.place(from, Vec3.ZERO);
            for (int i = 0; i < 4; i++) f.tick(from, true);
            int lead = f.player.sendTrailingTransaction();
            f.player.getSetbackTeleportUtil().javaTeleports().addSentTeleport(at, lead, new RelativeFlag(0), false, 1);
            int trailing = f.player.sendTrailingTransaction();
            var reader = new BasePacketWorldReader();
            var update = new BlockUpdate(pos, dormant);
            if (section) {
                var packet = new SectionBlocksUpdate(List.of(update));
                var event = send(f, packet);
                reader.onSectionBlocksUpdate(event, f.player, packet);
                event.getTasksAfterSend().forEach(Runnable::run);
            } else {
                var event = send(f, update);
                reader.onBlockUpdate(event, f.player, update);
                event.getTasksAfterSend().forEach(Runnable::run);
            }
            f.pongThrough(lead);
            var answer = new ServerboundAcceptTeleportation(1, new Vec3d(at.x, at.y, at.z), 0, 0);
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, answer), f.player, answer);
            f.pongThrough(trailing);
            // The next flush can be handled on either side of the first tick at the destination.
            if (early) f.pongThrough(f.player.lastTransactionSent.get());
            var first = f.tick(at, false);
            assertTrue(exact(first), describe(first));
            int state = world.getBlockStateIdAt(pos);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(dormant, world.getBlockStateIdAt(pos));
            // LivingEntity.travelInWater applies gravity before the block entity adds its impulse.
            var second = f.tick(at.add(0, (double) 0.2F - 0.005 + extra, 0), false);
            // The extra rise exceeds even a held water jump (0.04F).
            if (early || extra != 0) assertRejected(second, "VerticalOffset");
            else assertTrue(exact(second), describe(second));
            assertEquals(early ? dormant : active, state);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> PacketSendEvent<T> send(JavaTickFixture f, T packet) {
        var type = (PacketType<T>) f.fixture.connection.packets().observed().typeForRecord(packet.getClass());
        return new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
    }
}
