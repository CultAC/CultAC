package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.breaking.RotationBreak;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#tick sends a dig from handleKeybinds, before LocalPlayer#sendPosition sends the look Minecraft#pick made
 * it with, or sends none because the look did not change, and ends the tick with client_tick_end. A dig of a player
 * RotationBreak has flagged waits for that look and reaches the server only if it hits.
 */
class RotationBreakHeldDigTest {
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos SOUTH = new BlockPos(0, FLOOR_Y + 1, 3);
    private static final BlockPos WEST = new BlockPos(-3, FLOOR_Y + 1, 0);
    private static final BlockPos EAST = new BlockPos(3, FLOOR_Y + 1, 0);
    private static final BlockPos NORTH = new BlockPos(0, FLOOR_Y + 1, -3);
    private static final float SOUTH_YAW = 0f;
    private static final float WEST_YAW = 90f;
    private static final float EAST_YAW = -90f;

    @Test
    void aDigOfAPlayerThatNeverFlaggedGoesStraightToTheServer() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            assertEquals(List.of("start_destroy_block " + WEST), t.forwarded());
            t.rot(WEST_YAW);
            t.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aFlaggedPlayersDigWaitsForItsTicksLookAndReachesTheServerWhenThatLookHits() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            assertEquals(List.of(), t.forwarded(), "the dig went to the server before its tick's look");
            t.rot(WEST_YAW);
            assertEquals(List.of("start_destroy_block " + WEST, "move_player"), t.forwarded());
            t.tickEnd();
            assertEquals(List.of("client_tick_end"), t.forwarded());
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aFlaggedPlayersDigThatItsTicksLookMissesNeverReachesTheServer() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            t.rot(EAST_YAW);
            assertEquals(List.of("move_player"), t.forwarded());
            t.tickEnd();
            assertEquals(List.of("client_tick_end"), t.forwarded());
            assertEquals(2, t.check.getViolations());
        }
    }

    @Test
    void aFlaggedPlayersDigInATickThatSendsNoLookReachesTheServerAtItsTickEnd() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            t.dig(PlayerAction.START_DESTROY_BLOCK, SOUTH);
            assertEquals(List.of(), t.forwarded(), "the dig went to the server before its tick ended");
            t.tickEnd();
            assertEquals(List.of("start_destroy_block " + SOUTH, "client_tick_end"), t.forwarded());
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void thePacketsAfterAHeldDigReachTheServerInOrder() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            t.carry(1);
            assertEquals(List.of(), t.forwarded());
            t.rot(WEST_YAW);
            assertEquals(List.of("start_destroy_block " + WEST, "set_carried_item", "move_player"), t.forwarded());
        }
    }

    // ServerPlayerGameMode keeps its destroy session until a STOP at its position or an ABORT.
    @Test
    void aDroppedStopReachesTheServerAsAnAbort() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            // The flagged START left the server destroying EAST.
            t.flag();

            t.dig(PlayerAction.STOP_DESTROY_BLOCK, EAST);
            assertEquals(List.of(), t.forwarded());
            t.tickEnd();
            assertEquals(List.of("abort_destroy_block " + EAST, "client_tick_end"), t.forwarded());
            assertEquals(2, t.check.getViolations());
        }
    }

    // The server handles only the digs that reach it: two dropped STARTs leave its session where the last one that
    // did reach it put it.
    @Test
    void startsThatNeverReachTheServerLeaveItsDestroySessionWhereItWas() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            f.player.compensatedWorld.updateBlock(NORTH, BlockIds.STONE.defaultState());
            // The flagged START left the server destroying EAST.
            t.flag();

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            t.dig(PlayerAction.START_DESTROY_BLOCK, NORTH);
            t.rot(EAST_YAW);
            t.tickEnd();
            assertEquals(List.of("move_player", "client_tick_end"), t.forwarded());

            // Two ticks of other looks, so that neither the look nor the one before it hits EAST.
            t.rot(WEST_YAW);
            t.tickEnd();
            t.rot(SOUTH_YAW);
            t.tickEnd();
            t.forwarded();
            t.dig(PlayerAction.STOP_DESTROY_BLOCK, EAST);
            t.tickEnd();
            assertEquals(List.of("abort_destroy_block " + EAST, "client_tick_end"), t.forwarded());
        }
    }

    @Test
    void aPlayerThatTurnsOntoEachBlockItDigsIsNeverFlaggedAgainAndStopsBeingHeld() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            BlockPos[] blocks = {WEST, SOUTH, EAST};
            float[] yaws = {WEST_YAW, SOUTH_YAW, EAST_YAW};
            for (int tick = 0; tick < 12; tick++) {
                BlockPos block = blocks[tick % 3];
                t.dig(PlayerAction.START_DESTROY_BLOCK, block);
                t.rot(yaws[tick % 3]);
                t.tickEnd();
                assertEquals(
                        List.of("start_destroy_block " + block, "move_player", "client_tick_end"),
                        t.forwarded(),
                        "tick " + tick);
            }
            assertEquals(1, t.check.getViolations());

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            assertEquals(List.of("start_destroy_block " + WEST), t.forwarded(), "the dig is still held");
            assertFalse(f.fixture.connection.forwardHold().holds());
        }
    }

    @Test
    void aCheckThatStopsRunningLetsTheDigItHoldsReachTheServerOnce() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.check.hold(true, true);
            t.flag();

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            assertEquals(List.of(), t.forwarded(), "the dig went to the server before its tick's look");
            t.check.hold(false, true);
            t.carry(1);
            assertEquals(List.of("start_destroy_block " + WEST, "set_carried_item"), t.forwarded());
            t.rot(EAST_YAW);
            t.tickEnd();
            assertEquals(List.of("move_player", "client_tick_end"), t.forwarded());
            assertFalse(f.fixture.connection.forwardHold().holds());
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aCheckThatStopsRunningBeforeATickWithNoLookLetsTheDigReachTheServerAtTheTickEnd() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.check.hold(true, true);
            t.flag();

            t.dig(PlayerAction.START_DESTROY_BLOCK, SOUTH);
            t.check.hold(false, true);
            t.tickEnd();
            assertEquals(List.of("start_destroy_block " + SOUTH, "client_tick_end"), t.forwarded());
            assertFalse(f.fixture.connection.forwardHold().holds());
        }
    }

    @Test
    void aCheckThatRunsAgainHoldsNoDigForAFlagFromBeforeItStopped() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.check.hold(true, true);
            t.flag();
            t.check.hold(false, true);
            t.check.hold(true, true);

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            assertEquals(List.of("start_destroy_block " + WEST), t.forwarded());
            t.rot(WEST_YAW);
            t.tickEnd();
            assertEquals(List.of("move_player", "client_tick_end"), t.forwarded());
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void anUnheldCheckWithTheKeyOffJudgesTheDigItHoldsByItsTicksLookAndDropsNothing() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f);
            t.flag();

            t.dig(PlayerAction.START_DESTROY_BLOCK, WEST);
            t.check.hold(false, false);
            t.carry(1);
            assertEquals(List.of(), t.forwarded(), "the dig went to the server before its tick's look");
            t.rot(EAST_YAW);
            assertEquals(List.of("start_destroy_block " + WEST, "set_carried_item", "move_player"), t.forwarded());
            assertEquals(2, t.check.getViolations());
        }
    }

    private static final class Ticks {
        final JavaTickFixture f;
        final RotationBreak check;
        private int sequence;

        Ticks(JavaTickFixture f) {
            this.f = f;
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            check = f.player.checkManager.getCheck(RotationBreak.class);
            check.setEnabled(true);
            f.player.setExperimentalChecks(true);
            f.fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, new PacketPlayerDigging());
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
            });
            for (BlockPos block : new BlockPos[] {SOUTH, WEST, EAST}) {
                f.player.compensatedWorld.updateBlock(block, BlockIds.STONE.defaultState());
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.place(AT, Vec3.ZERO);
            receive(
                    ServerboundPackets.MOVE_PLAYER,
                    new ServerboundMovePlayer(AT.x, AT.y, AT.z, SOUTH_YAW, 0, true, false, true, true));
            tickEnd();
            forwarded();
        }

        /** A dig at EAST while the client looks south: it reaches the server and RotationBreak flags it. */
        void flag() {
            dig(PlayerAction.START_DESTROY_BLOCK, EAST);
            tickEnd();
            assertEquals(List.of("start_destroy_block " + EAST, "client_tick_end"), forwarded());
            assertEquals(1, check.getViolations());
        }

        void dig(PlayerAction action, BlockPos pos) {
            receive(
                    ServerboundPackets.PLAYER_ACTION,
                    new ServerboundPlayerAction(action, pos, Direction.UP, ++sequence));
        }

        void rot(float yaw) {
            receive(
                    ServerboundPackets.MOVE_PLAYER,
                    new ServerboundMovePlayer(0, 0, 0, yaw, 0, true, false, false, true));
        }

        void carry(int slot) {
            ByteBuf frame = f.fixture.id(ServerboundPackets.SET_CARRIED_ITEM, "set_carried_item");
            frame.writeShort(slot);
            f.fixture.channel.writeInbound(frame);
        }

        void tickEnd() {
            f.fixture.channel.writeInbound(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
        }

        <R> void receive(PacketType<R> type, R packet) {
            f.fixture.channel.writeInbound(f.fixture.encode(type, packet));
        }

        /** What reached the server since the last call, in order; a dig by its action and block. */
        List<String> forwarded() {
            List<String> packets = new ArrayList<>();
            ByteBuf frame;
            while ((frame = f.fixture.channel.readInbound()) != null) {
                try {
                    int id = Wire.readVarInt(frame);
                    var type = f.fixture.codec.typeOf(PacketDirection.SERVERBOUND, id);
                    String name = type.key().substring(type.key().indexOf('.') + 1);
                    if (type == ServerboundPackets.PLAYER_ACTION) {
                        var dig =
                                (ServerboundPlayerAction) f.fixture.codec.read(PacketDirection.SERVERBOUND, id, frame);
                        name = dig.action().name().toLowerCase() + " " + dig.position();
                    }
                    packets.add(name);
                } finally {
                    frame.release();
                }
            }
            return packets;
        }
    }
}
