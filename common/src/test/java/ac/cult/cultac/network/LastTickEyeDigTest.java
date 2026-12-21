package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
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
    /** 01a29154's blocks at x -199 to -193 (characters), z -414 to -410 (rows), y 60 to 62 (layers), after seq 24292. */
    private static final String[][] BUNDLE_LAYERS = {
        {"gd..8..", "gsgGGGG", "ggggGGG", "ggggGGG", "ggssgGG"},
        {"0d..4..", "0gg.3..", "001.2..", "00.88..", "00..8.."},
        {"0GG....", "001....", "00.....", "00001..", "00001.."},
    };
    private static final int BUNDLE_COLUMNS = 7;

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
     * Diag bundle 01a29154 (1.21.11): blocks, moves, keys and digs of seqs 24292 to 24297, at the bundle's x and z and
     * with its feet on {@link JavaTickFixture#FLOOR_Y} (y 61 in the bundle). The move of seq 24295 crosses x -195 into the
     * column whose cell at the eyes holds water; the START of seq 24296 (sequence 437) is mined with the eye the 24294
     * position left, dry, and breaks the gravel at once; the START of seq 24297 (sequence 438) digs the gravel behind it
     * through its east face. Every client from 1.21.2 through 1.21.11 runs Minecraft#handleKeybinds before
     * ClientLevel#tickEntities and samples the eye only in Entity#baseTick.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_4", "V_1_21_5", "V_1_21_6", "V_1_21_7", "V_1_21_9", "V_1_21_11"})
    void theBundlesStepIntoTheWaterColumnLeavesItsStartAnInstantBreak(ClientVersion version) throws Exception {
        Vec3 from = bundle(-194.81079975122177, -411.6290792569286);
        try (var s = new Session(LATE, from, 62.337524F, 14.824219F)) {
            var world = s.f.player.compensatedWorld;
            for (int chunkX = -14; chunkX <= -12; chunkX++) {
                for (int chunkZ = -27; chunkZ <= -25; chunkZ++) world.ensureValidationChunkLoaded(chunkX, chunkZ);
            }
            for (int x = 0; x < BUNDLE_COLUMNS; x++) {
                for (int z = 0; z < BUNDLE_LAYERS[0].length; z++) {
                    for (int y = 0; y < BUNDLE_LAYERS.length; y++) {
                        world.updateBlock(bundle(-199 + x, 60 + y, -414 + z), block(BUNDLE_LAYERS[y][z].charAt(x)));
                    }
                }
            }
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff();
            JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
            s.f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:stone_shovel"));
            s.readsTeleports = true;
            var digs = new Digs(s);
            // LivingEntity#travelInWater: the move of seq 24292 scaled by 0.8F, then the water's gravity.
            float inertia = 0.8F;
            s.f.place(from, new Vec3(-0.10827945592933474 * inertia, -0.08 / 16.0, -0.034678379639444756 * inertia));

            world.updateBlock(bundle(-197, 62, -412), water(1));
            world.updateBlock(bundle(-197, 61, -411), water(8));
            walk(s, -194.89742331725603, -411.67082196105355, 78.54456F, 16.136719F, false, false);
            world.updateBlock(bundle(-197, 61, -410), water(0));
            world.updateBlock(bundle(-195, 61, -412), water(1));
            world.updateBlock(bundle(-196, 62, -413), water(2));
            world.updateBlock(bundle(-196, 62, -412), water(1));
            world.updateBlock(bundle(-196, 61, -412), water(1));
            world.updateBlock(bundle(-197, 61, -412), AIR);
            walk(s, -194.96277916117765, -411.73427257932525, 88.294556F, 18.714844F, false, true);
            world.updateBlock(bundle(-196, 61, -410), water(8));
            world.updateBlock(bundle(-199, 60, -412), AIR);
            walk(s, -195.0228182642054, -411.8093658871835, 93.48596F, 21.972656F, true, true);

            BlockPos first = bundle(-197, 61, -413);
            BlockPos behind = bundle(-198, 61, -413);
            s.f.player.compensatedEntities.getSelf().miningEfficiency = EFFICIENCY;
            look(s, 97.37659F, 26.214844F);
            digs.send(first, Direction.SOUTH);
            assertEquals(AIR, s.world(first), "the eye the move of seq 24294 left is dry");
            walk(s, -195.0775577363896, -411.89463803317267, 97.37659F, 26.214844F, true, true);
            look(s, 100.868774F, 30.960938F);
            digs.send(behind, Direction.EAST);
            var sprint = new ServerboundPlayerCommand(s.f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
            new PacketEntityAction()
                    .onPlayerCommand(s.f.event(ServerboundPackets.PLAYER_COMMAND, sprint), s.f.player, sprint);
            assertEquals(GRAVEL, s.world(behind), "the eye the move of seq 24295 left is submerged");
            walk(s, -195.12706956644533, -411.9887679070464, 100.868774F, 30.960938F, true, true);
            assertTrue(s.flags.isEmpty(), version + " " + s.flags);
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

    /** A bundle position with its feet on the fixture's floor. */
    private static Vec3 bundle(double x, double z) {
        return new Vec3(x, FLOOR_Y, z);
    }

    private static BlockPos bundle(int x, int y, int z) {
        return new BlockPos(x, y - 61 + FLOOR_Y, z);
    }

    private static int block(char c) {
        return switch (c) {
            case '.' -> AIR;
            case 'g' -> GRAVEL;
            case 's' -> state("stone");
            case 'd' -> state("dirt");
            case 'G' -> state("grass_block");
            default -> water(c - '0');
        };
    }

    private static int water(int level) {
        var registry = DataTables.defaults().registry();
        return registry.with(WATER, "level", Integer.toString(level));
    }

    private static void look(Session s, float yaw, float pitch) {
        s.f.player.xRot = yaw;
        s.f.player.yRot = pitch;
    }

    /** One recorded client tick on the ground: its keys, then its move and tick end. */
    private static void walk(Session s, double x, double z, float yaw, float pitch, boolean forward, boolean right) {
        s.f.input(new ServerboundPlayerInput(forward, false, false, right, false, false, true));
        look(s, yaw, pitch);
        s.move(bundle(x, z), true);
        s.endTick();
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    /**
     * MultiPlayerGameMode#startDestroyBlock by hand, sent with the look from the eyes at {@link #START} on the middle of
     * the west face. ServerGamePacketListenerImpl#handlePlayerAction acknowledges each in the tick it arrives.
     */
    private static final class Digs {
        private final Session s;
        private int sequence;

        Digs(Session s) {
            this.s = s;
        }

        void start(BlockPos pos) {
            Direction face = Direction.WEST;
            double x = pos.getX() + 0.5 + 0.5 * face.getStepX() - START.x;
            double y = pos.getY() + 0.5 - (START.y + 1.62F);
            double z = pos.getZ() + 0.5 - START.z;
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
