package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.scaffolding.RotationPlace;
import ac.cult.cultac.checks.type.BlockPlaceCheck;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#tick sends a use-on from handleKeybinds, before LocalPlayer#sendPosition sends the look Minecraft#pick made
 * it with. A use-on of a player RotationPlace has flagged waits for that look and reaches the server only if it hits.
 */
class RotationPlaceHeldUseOnTest {
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos WEST = new BlockPos(-3, FLOOR_Y + 1, 0);
    private static final BlockPos EAST = new BlockPos(3, FLOOR_Y + 1, 0);
    private static final float SOUTH_YAW = 0f;
    private static final float WEST_YAW = 90f;
    private static final float EAST_YAW = -90f;

    @Test
    void aFlaggedPlayersUseOnWaitsForItsTicksLookAndReachesTheServerWhenThatLookHits() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            t.useOn(WEST, Direction.EAST);
            assertEquals(List.of(), t.forwarded(), "the use-on went to the server before its tick's look");
            t.rot(WEST_YAW);
            assertEquals(List.of("use_item_on", "move_player"), t.forwarded());
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aFlaggedPlayersUseOnThatItsTicksLookMissesNeverReachesTheServer() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            t.useOn(WEST, Direction.EAST);
            t.rot(EAST_YAW);
            assertEquals(List.of("move_player"), t.forwarded());
            assertEquals(2, t.check.getViolations());
        }
    }

    @Test
    void aCheckThatStopsRunningLetsTheUseOnItHoldsReachTheServerOnce() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.check.hold(true, true);
            t.flag();

            t.useOn(WEST, Direction.EAST);
            assertEquals(List.of(), t.forwarded(), "the use-on went to the server before its tick's look");
            t.check.hold(false, true);
            t.rot(EAST_YAW);
            assertEquals(List.of("use_item_on", "move_player"), t.forwarded());
            t.tickEnd();
            assertEquals(List.of("client_tick_end"), t.forwarded());
            assertFalse(f.fixture.connection.forwardHold().holds());
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aCheckThatRunsAgainHoldsNoUseOnForAFlagFromBeforeItStopped() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.check.hold(true, true);
            t.flag();
            t.check.hold(false, true);
            t.check.hold(true, true);

            t.useOn(WEST, Direction.EAST);
            assertEquals(List.of("use_item_on"), t.forwarded());
            t.rot(WEST_YAW);
            t.tickEnd();
            assertEquals(List.of("move_player", "client_tick_end"), t.forwarded());
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void anUnheldCheckWithTheKeyOffJudgesTheUseOnItHoldsByItsTicksLookAndDropsNothing() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            t.useOn(WEST, Direction.EAST);
            t.check.hold(false, false);
            t.rot(EAST_YAW);
            assertEquals(List.of("use_item_on", "move_player"), t.forwarded());
            assertEquals(2, t.check.getViolations());
        }
    }

    private static final class Ticks {
        final JavaTickFixture f;
        final RotationPlace check;
        private int sequence;

        Ticks(JavaTickFixture f) throws Exception {
            this.f = f;
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            check = f.player.checkManager.getCheck(RotationPlace.class);
            check.setEnabled(true);
            // Cancel from the first flag on.
            JavaTickFixture.setField(BlockPlaceCheck.class, check, "cancelVL", 0);
            f.fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
            });
            for (BlockPos block : new BlockPos[] {WEST, EAST}) {
                f.player.compensatedWorld.updateBlock(block, BlockIds.STONE.defaultState());
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:stone", 64));
            f.place(AT, Vec3.ZERO);
            receive(
                    ServerboundPackets.MOVE_PLAYER,
                    new ServerboundMovePlayer(AT.x, AT.y, AT.z, SOUTH_YAW, 0, true, false, true, true));
            tickEnd();
            forwarded();
        }

        /** A use-on against EAST while the client looks south: it reaches the server and RotationPlace flags it. */
        void flag() {
            useOn(EAST, Direction.WEST);
            tickEnd();
            assertEquals(List.of("use_item_on", "client_tick_end"), forwarded());
            assertEquals(1, check.getViolations());
        }

        void useOn(BlockPos against, Direction face) {
            ByteBuf frame = f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
            Wire.writeBlockPos(frame, against);
            Wire.writeVarInt(frame, face.ordinal());
            frame.writeFloat(0.5F).writeFloat(0.62F).writeFloat(0.5F);
            frame.writeBoolean(false).writeBoolean(false);
            Wire.writeVarInt(frame, ++sequence);
            f.fixture.channel.writeInbound(frame);
        }

        void rot(float yaw) {
            receive(
                    ServerboundPackets.MOVE_PLAYER,
                    new ServerboundMovePlayer(0, 0, 0, yaw, 0, true, false, false, true));
        }

        void tickEnd() {
            f.fixture.channel.writeInbound(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
        }

        <R> void receive(PacketType<R> type, R packet) {
            f.fixture.channel.writeInbound(f.fixture.encode(type, packet));
        }

        /** What reached the server since the last call, in order. */
        List<String> forwarded() {
            List<String> packets = new ArrayList<>();
            ByteBuf frame;
            while ((frame = f.fixture.channel.readInbound()) != null) {
                try {
                    var type = f.fixture.codec.typeOf(PacketDirection.SERVERBOUND, Wire.readVarInt(frame));
                    packets.add(type.key().substring(type.key().indexOf('.') + 1));
                } finally {
                    frame.release();
                }
            }
            return packets;
        }
    }
}
