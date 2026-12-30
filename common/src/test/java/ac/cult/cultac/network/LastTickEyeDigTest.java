package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientMiningState;
import io.netty.buffer.ByteBuf;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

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
    /** Entity#getInputVector of the forward key: the movement speed on stone, and the speed in water. */
    private static final float GROUND_SPEED = 0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F));
    private static final float WATER_SPEED = 0.02F;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final double WATER_FRICTION = 0.8F;
    /** Facing east. */
    private static final float WALK_YAW = -90.0F;
    /** The column east of the start that holds water at the height of the eyes. */
    private static final BlockPos WATER_AT_EYES = new BlockPos(1, FLOOR_Y + 1, 0);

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

    @Test
    void aSubmergedEyeKeepsTheStartsBlockAndFlagsADigThroughIt() throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s);
            s.f.player.compensatedWorld.updateBlock(EYES, WATER);
            s.endTick();

            digs.start(AT_EYES);
            assertEquals(GRAVEL, s.world(AT_EYES));
            s.endTick();
            digs.start(BEHIND);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
        }
    }

    /**
     * The player walks east into a column whose cell at the eyes holds water, its box first and its eyes two ticks
     * later, and travels in water from the tick after its box is in. The first START is mined with the dry eye of the
     * tick before the crossing move and breaks the gravel at once; the second, after that move, digs the gravel behind
     * it. Every client from 1.21.2 runs Minecraft#handleKeybinds before ClientLevel#tickEntities and
     * samples the eye only in Entity#baseTick.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {
                "V_1_21_2", "V_1_21_4", "V_1_21_5", "V_1_21_6", "V_1_21_7", "V_1_21_9", "V_1_21_11", "V_26_2", "V_26_3",
                "V_26_4"
            })
    void theStepIntoTheWaterColumnLeavesItsStartAnInstantBreak(ClientVersion version) throws Exception {
        BlockPos first = new BlockPos(2, FLOOR_Y + 1, 0);
        BlockPos behind = first.relative(Direction.EAST);
        Vec3 from = new Vec3(0.4, FLOOR_Y, 0.5);
        try (var s = new Session(LATE, from, WALK_YAW, 0.0F)) {
            var world = s.f.player.compensatedWorld;
            world.updateBlock(WATER_AT_EYES, WATER);
            world.updateBlock(first, GRAVEL);
            world.updateBlock(behind, GRAVEL);
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff();
            JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
            s.f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:stone_shovel"));
            s.readsTeleports = true;
            var digs = new Digs(s);
            s.f.place(from, new Vec3(0, -0.08 * 0.98F, 0));

            // Three ticks on the ground, then two in water; the last one carries the eyes into the column.
            Walk walk = new Walk(s, from);
            for (int tick = 0; tick < 3; tick++) walk.tick(false);
            walk.tick(true);
            walk.tick(true);
            assertTrue(walk.at.x > WATER_AT_EYES.getX(), "the eyes are in the water column: " + walk.at.x);

            s.f.player.compensatedEntities.getSelf().miningEfficiency = EFFICIENCY;
            digs.start(first, walk.at);
            assertEquals(AIR, s.world(first), "the eye the tick before the crossing move left is dry");
            walk.tick(true);
            digs.start(behind, walk.at);
            assertEquals(GRAVEL, s.world(behind), "the eye the crossing move left is submerged");
            walk.tick(true);
            assertTrue(s.flags.isEmpty(), version + " " + s.flags);
        }
    }

    /** A walk east from rest holding forward. */
    private static final class Walk {
        private static final ServerboundPlayerInput FORWARD =
                new ServerboundPlayerInput(true, false, false, false, false, false, false);
        private final Session s;
        private Vec3 at;
        private Vec3 carried = Vec3.ZERO;

        Walk(Session s, Vec3 from) {
            this.s = s;
            this.at = from;
        }

        /** One client tick on the floor, travelling in water or not: its keys, then its move and tick end. */
        void tick(boolean inWater) {
            s.f.input(FORWARD);
            s.f.player.xRot = WALK_YAW;
            s.f.player.yRot = 0.0F;
            float speed = inWater ? WATER_SPEED : GROUND_SPEED;
            Vec3 move = carried.add(ClientMoveInput.of(s.f, FORWARD, 1.0F, speed, WALK_YAW));
            at = at.add(move.x, 0, move.z);
            carried = move.scale(inWater ? WATER_FRICTION : GROUND_FRICTION);
            s.move(at, true);
            s.endTick();
        }
    }

    /**
     * In 26.1 to 26.3 LivingEntity#checkFallDamage updates the whole EntityFluidInteraction after the move of a player
     * out of water, so a fall into water leaves the eye submerged. 1.21.11 updates only the water's height there, 26.4
     * nothing.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aFallIntoWaterSubmergesTheEyeInItsOwnTickFrom26_1To26_3(ClientVersion version) throws Exception {
        try (var s = new Session(LATE)) {
            var digs = setUp(s);
            JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
            s.f.player.compensatedWorld.updateBlock(EYES.below(), WATER);
            s.f.player.compensatedWorld.updateBlock(EYES, WATER);
            double fall = 1.9;
            Vec3 landing = START.add(0, 0, 0.1);
            s.f.place(landing.add(0, fall, 0), new Vec3(0, -fall, 0));
            s.move(landing, true);
            s.endTick();
            assertTrue(s.flags.isEmpty(), s.flags.toString());

            digs.start(AT_EYES);
            boolean sampledAfterTheMove = version == ClientVersion.V_26_2 || version == ClientVersion.V_26_3;
            assertEquals(sampledAfterTheMove ? GRAVEL : AIR, s.world(AT_EYES));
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

    @Test
    void aRiderMinesWithTheEyeItsLastRideTickLeft() throws Exception {
        int donkey = 100;
        try (var f = new JavaTickFixture()) {
            f.place(START.add(0, 1, 0), Vec3.ZERO);
            f.player.compensatedEntities.addEntity(donkey, EntityTypeIds.DONKEY, START, 0, 0, 0);
            f.setPassengers(donkey, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            assertFalse(ClientMiningState.of(f.player).eyesInWater());

            for (int y = 1; y <= 4; y++) f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + y, 0), WATER);
            assertFalse(ClientMiningState.of(f.player).eyesInWater(), "the eye the last ride tick left is dry");
            f.rideTick();
            assertTrue(ClientMiningState.of(f.player).eyesInWater());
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
