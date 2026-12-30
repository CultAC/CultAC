package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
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
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;

/**
 * Player#getDestroySpeed reads isEyeInFluid in Minecraft#handleKeybinds, before the tick's Entity#baseTick samples the
 * eye again, so a START is mined with the eye the last tick left. A stone shovel with a mining efficiency of 26 takes
 * gravel at once out of water and in three ticks with the eye submerged. The client then digs the block behind the
 * gravel it broke, through the gap it predicted.
 */
class LastTickEyeDigTest {
    private static final int LATE = 40;
    private static final int AIR = state("air");
    private static final int GRAVEL = state("gravel");
    private static final int WATER = state("water");
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** The cell of the eyes at {@link #START}. */
    private static final BlockPos EYES = new BlockPos(0, FLOOR_Y + 1, 0);
    /** The block east of {@link #START} at the height of the eyes. */
    private static final BlockPos AT_EYES = new BlockPos(1, FLOOR_Y + 1, 0);
    /** The block east of {@link #AT_EYES}, reachable only through it. */
    private static final BlockPos BEHIND = AT_EYES.relative(Direction.EAST);
    private static final int SHOVEL_SLOT = 6;
    /** Efficiency V's mining_efficiency. */
    private static final double EFFICIENCY = 26;

    @Test
    void waterReachingTheEyesAfterTheLastTickLeavesTheStartAnInstantBreak() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s);

            s.f.player.compensatedWorld.updateBlock(EYES, WATER);
            digs.start(AT_EYES);
            s.endTick();
            digs.start(BEHIND);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(AIR, s.world(AT_EYES), "the eye the last tick left is dry");
            assertEquals(GRAVEL, s.world(BEHIND), "the eye this START reads is submerged");
        }
    }

    @Test
    void waterLeavingTheEyesAfterTheLastTickKeepsTheStartsBlockAndFlagsADigThroughIt() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s);
            s.f.player.compensatedWorld.updateBlock(EYES, WATER);
            s.endTick();

            s.f.player.compensatedWorld.updateBlock(EYES, AIR);
            digs.start(AT_EYES);
            assertEquals(GRAVEL, s.world(AT_EYES), "the eye the last tick left is submerged");
            s.endTick();
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    /** SetbackPolicy#checkIfMustMove predicts a standing player between its ticks. */
    @Test
    void aProbeBetweenTicksKeepsTheEyeTheLastTickLeft() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s);
            s.f.player.compensatedWorld.updateBlock(EYES, WATER);
            s.f.player.checkManager.getSimulationProcessor().tryToAchievePointThree(START, 0, 0);
            digs.start(AT_EYES);
            assertEquals(AIR, s.world(AT_EYES));
        }
    }

    private static Digs setUp(Session s) {
        var world = s.f.player.compensatedWorld;
        world.updateBlock(AT_EYES, GRAVEL);
        world.updateBlock(BEHIND, GRAVEL);
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff();
        var storage = s.f.player.getInventory().inventory.getInventoryStorage();
        storage.setItem(Inventory.HOTBAR_OFFSET + SHOVEL_SLOT, OfflineCultTestBootstrap.item("minecraft:stone_shovel"));
        s.readsTeleports = true;
        s.move(START, true);
        s.endTick();
        s.settle();
        var digs = new Digs(s);
        digs.select(SHOVEL_SLOT);
        s.endTick();
        s.f.player.compensatedEntities.getSelf().miningEfficiency = EFFICIENCY;
        return digs;
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    /**
     * MultiPlayerGameMode#startDestroyBlock by hand, sent with the look from the eyes on the middle of the west face. ServerGamePacketListenerImpl#handlePlayerAction acknowledges each in the tick it arrives.
     */
    private static final class Digs {
        private final Session s;
        private int sequence;

        Digs(Session s) {
            this.s = s;
        }

        void start(BlockPos pos) {
            start(pos, START);
        }

        /** A START on the west face of {@code pos}, looking at its middle from a player at {@code at}. */
        void start(BlockPos pos, Vec3 at) {
            Direction face = Direction.WEST;
            double x = pos.getX() + 0.5 + 0.5 * face.getStepX() - at.x;
            double y = pos.getY() + 0.5 - (at.y + 1.62F);
            double z = pos.getZ() + 0.5 - at.z;
            s.f.player.xRot = (float) Math.toDegrees(Math.atan2(-x, z));
            s.f.player.yRot = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
            send(pos, face);
        }

        /** A START on {@code face} of {@code pos} with the player's rotation. */
        void send(BlockPos pos, Direction face) {
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
            Wire.writeVarInt(frame, PlayerAction.START_DESTROY_BLOCK.ordinal());
            Wire.writeBlockPos(frame, pos);
            frame.writeByte(face.ordinal());
            Wire.writeVarInt(frame, ++sequence);
            s.f.fixture.channel.writeInbound(frame);
            var ack = new ClientboundBlockChangedAck(sequence);
            var event = new PacketSendEvent<>(
                    s.f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_CHANGED_ACK, ack, false);
            new BasePacketWorldReader().onBlockChangedAck(event, s.f.player, ack);
            event.getTasksAfterSend().forEach(Runnable::run);
        }

        void select(int slot) {
            ByteBuf frame = s.f.fixture.id(ServerboundPackets.SET_CARRIED_ITEM, "set_carried_item");
            frame.writeShort(slot);
            s.f.fixture.channel.writeInbound(frame);
        }
    }
}
