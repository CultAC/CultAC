package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.ClientOnlyBlockPositionTest.Client;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ClientLevel#handleBlockChangedAck restores the server's state at each position of an acknowledged prediction once
 * the client processes the acknowledgement, and the client answers the ping written after it only then. Until that
 * answer the client's level holds what MultiPlayerGameMode#useItemOn and #continueDestroyBlock predicted, whatever the
 * server left there, and the client picks its next dig, use and movement in that level.
 */
class AnsweredPredictionClientLevelTest {
    private static final int LATE = 40;
    private static final int AIR = state("air");
    private static final int DIRT = state("dirt");
    private static final int STONE = state("stone");
    private static final int WATER = state("water");
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** At the client's eyes, east of {@link #START}, and the block behind it. */
    private static final BlockPos AT_EYES = new BlockPos(1, FLOOR_Y + 1, 0);

    private static final BlockPos BEHIND = AT_EYES.relative(Direction.EAST);
    /** At the client's feet, east of {@link #START}. */
    private static final BlockPos AT_FEET = new BlockPos(1, FLOOR_Y, 0);
    /** Against the west face of {@link #AT_FEET}. */
    private static final Vec3 FLUSH = new Vec3(0.7, FLOOR_Y, 0.5);
    /** West of {@link #FLUSH}, the reach of a movement clear of {@link #AT_FEET}. */
    private static final Vec3 NEAR = new Vec3(0.66, FLOOR_Y, 0.5);
    /** Under the feet at {@link #START}. */
    private static final BlockPos UNDER = new BlockPos(0, FLOOR_Y - 1, 0);
    /** On {@link #UNDER} and the floor east of it. */
    private static final Vec3 ON_TWO = new Vec3(1.0, FLOOR_Y, 0.5);

    @Test
    void theBlockBehindADigTheServerKeptIsDugInTheClientsLevel() throws Exception {
        try (var s = new Session(LATE)) {
            blocks(s, DIRT, AT_EYES, BEHIND);
            var digs = new Digs(s);
            client(s);

            digs.dig(AT_EYES, START);
            digs.start(BEHIND, START);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES), "the client has not applied the acknowledgement");

            for (int tick = 0; tick < LATE + 2; tick++) s.endTick();
            assertEquals(DIRT, s.world(AT_EYES), "the client applied the acknowledgement");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aUseOnAPlacementTheServerReplacedIsMadeInTheClientsLevel() throws Exception {
        try (var s = new Session(LATE)) {
            blocks(s, WATER, AT_FEET);
            var client = client(s);

            s.placement = WATER;
            client.place(AT_FEET.relative(Direction.DOWN), Direction.UP);
            s.endTick();
            assertEquals(1, s.placesHandled);

            s.placement = STONE;
            client.place(AT_FEET, Direction.UP);
            s.endTick();
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(2, s.placesHandled, "the server receives the use on the client's block");
            assertEquals(STONE, s.world(AT_FEET), "the client has not applied the acknowledgement");

            for (int tick = 0; tick < LATE + 2; tick++) s.endTick();
            assertEquals(WATER, s.world(AT_FEET), "the client applied the acknowledgement");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aUseOnAPlacementTheServerLeftAirDoesNotReachTheServer() throws Exception {
        try (var s = new Session(LATE)) {
            var client = client(s);

            s.placement = AIR;
            client.place(AT_FEET.relative(Direction.DOWN), Direction.UP);
            s.endTick();
            assertEquals(1, s.placesHandled);

            s.placement = STONE;
            client.place(AT_FEET, Direction.UP);
            s.endTick();
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(1, s.placesHandled, "the server's world holds no face of the client's block");
            assertEquals(STONE, s.world(AT_FEET), "the client has not applied the acknowledgement");

            for (int tick = 0; tick < LATE + 2; tick++) s.endTick();
            assertEquals(AIR, s.world(AT_FEET), "the client applied the acknowledgement");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aMoveIntoADigTheServerKeptIsMadeInTheClientsLevel() throws Exception {
        try (var s = new Session(LATE, FLUSH, -90F, 0F)) {
            blocks(s, DIRT, AT_FEET);
            var digs = new Digs(s);
            var client = client(s, FLUSH);

            digs.dig(AT_FEET, FLUSH);
            client.walkEast(0.4);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_FEET), "the client has not applied the acknowledgement");

            client.await();
            assertEquals(DIRT, s.world(AT_FEET), "the client applied the acknowledgement");
            assertEquals(1, client.corrected.size(), "the client returns to the server's position");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 900})
    void aWalkThroughTwoDigsTheServerKeptReachesTheServerOutsideThem(int late) throws Exception {
        try (var s = new Session(late, NEAR, -90F, 0F)) {
            blocks(s, DIRT, AT_FEET, AT_EYES);
            var digs = new Digs(s);
            var client = client(s, NEAR);

            digs.dig(AT_FEET, NEAR);
            digs.dig(AT_EYES, NEAR);
            client.walkEast(1.0);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_FEET), "the client has not applied the acknowledgement");
            assertEquals(AIR, s.world(AT_EYES), "the client has not applied the acknowledgement");
            assertTrue(s.f.player.getSetbackTeleportUtil().isPendingSetback(), "the client is resynced");
            assertTrue(s.furthestEast <= FLUSH.x, "the server received a position inside the block: x " + s.furthestEast);
            double safe = s.f.player.getSetbackTeleportUtil().safePosition().getPos().x;
            assertTrue(safe <= FLUSH.x, "the setback target is inside the block: x " + safe);

            client.await();
            assertEquals(DIRT, s.world(AT_FEET), "the client applied the acknowledgement");
            assertEquals(DIRT, s.world(AT_EYES), "the client applied the acknowledgement");
            assertEquals(1, client.corrected.size(), "the client returns to the server's position");
            assertTrue(client.corrected.get(0).x <= FLUSH.x, "the client returns inside the block: " + client.corrected);
            assertTrue(s.furthestEast <= FLUSH.x, "the server received a position inside the block: x " + s.furthestEast);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aUseWhereTheServerSentAirAfterRefusingThePlacementDoesNotReachTheServer() throws Exception {
        try (var s = new Session(LATE)) {
            blocks(s, WATER, AT_FEET);
            var client = client(s);

            s.placement = WATER;
            client.place(AT_FEET.relative(Direction.DOWN), Direction.UP);
            s.endTick();
            serverSends(s, AT_FEET, AIR);
            s.endTick();

            s.placement = STONE;
            client.place(AT_FEET, Direction.UP);
            s.endTick();
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(1, s.placesHandled, "the server's world holds air there when it handles the use");
            assertEquals(STONE, s.world(AT_FEET), "the client has not applied the acknowledgement");
        }
    }

    @Test
    void aUseWhereTheServerSentStoneAfterRefusingThePlacementReachesTheServer() throws Exception {
        try (var s = new Session(LATE)) {
            var client = client(s);

            s.placement = AIR;
            client.place(AT_FEET.relative(Direction.DOWN), Direction.UP);
            s.endTick();
            serverSends(s, AT_FEET, STONE);
            s.endTick();

            s.placement = STONE;
            client.place(AT_FEET, Direction.UP);
            s.endTick();
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(2, s.placesHandled, "the server's world holds stone there when it handles the use");
        }
    }

    /**
     * ClientLevel#syncBlockState moves the client out of a refused dig only while Entity#isColliding holds for the
     * restored block, which a box against its face does not meet.
     */
    @ParameterizedTest
    @ValueSource(ints = {200, 900})
    void aWalkFromFlushAgainstTwoDigsTheServerKeptReturnsTheClientOnlyFromInsideThem(int late) throws Exception {
        try (var s = new Session(late, FLUSH, -90F, 0F)) {
            blocks(s, DIRT, AT_FEET, AT_EYES);
            var digs = new Digs(s);
            var client = client(s, FLUSH);

            digs.dig(AT_FEET, FLUSH);
            assertEquals(0, s.setbacks, "the client stands against the block");
            digs.dig(AT_EYES, FLUSH);
            assertEquals(0, s.setbacks, "the client stands against the blocks");
            client.walkEast(1.0);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertTrue(s.f.player.getSetbackTeleportUtil().isPendingSetback(), "the client is resynced");
            assertTrue(s.furthestEast <= FLUSH.x, "the server received a position inside the block: x " + s.furthestEast);
            double safe = s.f.player.getSetbackTeleportUtil().safePosition().getPos().x;
            assertTrue(safe <= FLUSH.x, "the setback target is inside the block: x " + safe);

            client.await();
            assertEquals(DIRT, s.world(AT_FEET), "the client applied the acknowledgement");
            assertEquals(DIRT, s.world(AT_EYES), "the client applied the acknowledgement");
            assertEquals(1, client.corrected.size(), "the client returns to the server's position");
            assertTrue(client.corrected.get(0).x <= FLUSH.x, "the client returns inside the block: " + client.corrected);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aClientFlushAgainstADigTheServerKeptWhenItsAnswerPassesIsNotReturned() throws Exception {
        try (var s = new Session(200, FLUSH, -90F, 0F)) {
            blocks(s, DIRT, AT_FEET);
            var digs = new Digs(s);
            client(s, FLUSH);

            digs.digAnsweredAfterAMove(AT_FEET, FLUSH);
            for (int tick = 0; tick < 3; tick++) s.endTick();
            assertEquals(0, s.setbacks, "the client stands against the block");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_FEET), "the client has not applied the acknowledgement");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {LATE, 200})
    void aClientOnADigTheServerKeptUnderItsFeetIsReturnedOnceItFallsIn(int late) throws Exception {
        try (var s = new Session(late)) {
            blocks(s, DIRT, UNDER);
            var digs = new Digs(s);
            client(s);

            digs.destroy(UNDER, START, Direction.UP);
            double y = START.y;
            double vy = 0;
            for (boolean landed = false; !landed; ) {
                vy = (vy - 0.08) * (double) 0.98F;
                landed = y + vy <= UNDER.getY();
                y = landed ? UNDER.getY() : y + vy;
                s.move(new Vec3(START.x, y, START.z), landed);
                s.endTick();
            }
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertTrue(s.f.player.getSetbackTeleportUtil().isPendingSetback(), "the client falls into the block");
            assertEquals(1, s.setbacks);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {LATE, 200})
    void aClientStillOnABlockBesideADigTheServerKeptUnderItIsNotReturned(int late) throws Exception {
        try (var s = new Session(late, ON_TWO, -90F, 0F)) {
            blocks(s, DIRT, UNDER);
            var digs = new Digs(s);
            var client = client(s, ON_TWO);

            digs.destroy(UNDER, ON_TWO, Direction.UP);
            for (int tick = 0; tick < 3; tick++) s.endTick();
            assertEquals(0, s.setbacks, "the client stands on the block the server and the client hold");
            assertTrue(s.flags.isEmpty(), s.flags.toString());

            client.await();
            for (int tick = 0; tick < late + 2; tick++) s.endTick();
            assertEquals(DIRT, s.world(UNDER), "the client applied the acknowledgement");
            assertEquals(0, s.setbacks);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    /** A client at rest at {@link #START} that reads what the server writes as late as it answers pings. */
    private static Client client(Session s) {
        return client(s, START);
    }

    /** {@link #client(Session)} at {@code at}. */
    private static Client client(Session s, Vec3 at) {
        var client = new Client(s, at);
        s.readsTeleports = true;
        s.move(at, true);
        s.endTick();
        s.settle();
        return client;
    }

    /** A block update the server sends at {@code pos}, ahead of a ping of its own. */
    private static void serverSends(Session s, BlockPos pos, int state) {
        s.f.player.sendTransaction();
        s.f.player.compensatedWorld.queueServerBlockUpdate(
                pos.getX(), pos.getY(), pos.getZ(), state, s.f.player.lastTransactionSent.get());
    }

    private static void blocks(Session s, int state, BlockPos... positions) {
        for (BlockPos pos : positions) s.f.player.compensatedWorld.updateBlock(pos, state);
        for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    /**
     * MultiPlayerGameMode#startDestroyBlock and #continueDestroyBlock by hand, each sent with the look from the feet
     * at {@code from} on the middle of the west face, or the one given. ServerGamePacketListenerImpl#handlePlayerAction
     * acknowledges each in the tick it arrives and leaves the block in place.
     */
    private static final class Digs {
        private final Session s;
        private int sequence;
        private Direction face = Direction.WEST;

        Digs(Session s) {
            this.s = s;
        }

        /** START, the ticks dirt takes by hand, then STOP. */
        void dig(BlockPos pos, Vec3 from) {
            destroy(pos, from, Direction.WEST);
            s.endTick();
        }

        /** START on {@code face}, the ticks dirt takes by hand, then STOP, its tick left open for the movement. */
        void destroy(BlockPos pos, Vec3 from, Direction face) {
            this.face = face;
            start(pos, from);
            for (int tick = 0; tick < 20; tick++) s.endTick();
            send(PlayerAction.STOP_DESTROY_BLOCK, pos);
        }

        /** {@link #dig(BlockPos, Vec3)} with the acknowledgement of STOP written after a movement at {@code from}. */
        void digAnsweredAfterAMove(BlockPos pos, Vec3 from) {
            start(pos, from);
            for (int tick = 0; tick < 20; tick++) s.endTick();
            receive(PlayerAction.STOP_DESTROY_BLOCK, pos);
            s.move(from, true);
            s.endTick();
            acknowledge();
            s.endTick();
        }

        void start(BlockPos pos, Vec3 from) {
            look(pos, from);
            send(PlayerAction.START_DESTROY_BLOCK, pos);
            s.endTick();
        }

        private void look(BlockPos pos, Vec3 from) {
            double x = pos.getX() + 0.5 + 0.5 * face.getStepX() - from.x;
            double y = pos.getY() + 0.5 + 0.5 * face.getStepY() - (from.y + 1.62F);
            double z = pos.getZ() + 0.5 + 0.5 * face.getStepZ() - from.z;
            s.f.player.xRot = (float) Math.toDegrees(Math.atan2(-x, z));
            s.f.player.yRot = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
        }

        private void send(PlayerAction action, BlockPos pos) {
            receive(action, pos);
            acknowledge();
        }

        private void receive(PlayerAction action, BlockPos pos) {
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
            Wire.writeVarInt(frame, action.ordinal());
            Wire.writeBlockPos(frame, pos);
            frame.writeByte(face.ordinal());
            Wire.writeVarInt(frame, ++sequence);
            s.f.fixture.channel.writeInbound(frame);
        }

        private void acknowledge() {
            var ack = new ClientboundBlockChangedAck(sequence);
            var event = new PacketSendEvent<>(
                    s.f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_CHANGED_ACK, ack, false);
            new BasePacketWorldReader().onBlockChangedAck(event, s.f.player, ack);
            event.getTasksAfterSend().forEach(Runnable::run);
        }
    }
}
