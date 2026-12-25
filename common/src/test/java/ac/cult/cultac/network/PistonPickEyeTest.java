package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Minecraft#tick runs Level#tickEntities, whose LocalPlayer#sendPosition reports the position, then
 * Level#tickBlockEntities, where PistonMovingBlockEntity#moveCollidedEntities shoves the player. The next tick's pick
 * and handleKeybinds run from the shoved position before any packet reports it.
 */
class PistonPickEyeTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    /** The player's back is flush with the piston's front face. */
    private static final double START_Z = (double) (0.6F / 2.0F);

    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, START_Z);
    /** Where the head's two sweeps, to z 0.5 and to z 1.0, leave the player. */
    private static final double FIRST_Z = START_Z + 0.51;

    private static final double SECOND_Z = START_Z + 1.01;
    private static final BlockPos PISTON = new BlockPos(0, FLOOR_Y + 1, -1);
    /** Straight east of the player's eyes after the second shove, and after the first. */
    private static final BlockPos SECOND_ROW = new BlockPos(4, FLOOR_Y + 1, 1);

    private static final BlockPos FIRST_ROW = new BlockPos(4, FLOOR_Y + 1, 0);

    /** A row no pick here crosses: BreakVisibility withholds a dig through a wall from RotationBreak. */
    private static final int NO_WALL = 6;

    private static final int STAND = 900;

    @Test
    void aDigAfterAShoveIsPickedFromWhereThePistonLeftThePlayer() throws Exception {
        for (ClientVersion version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_2)) {
            try (var s = shovedTwice(version, SECOND_ROW, 0)) {
                dig(s, SECOND_ROW);
                assertEquals(0, breakFlags(s), version + " " + s.flags);
            }
        }
    }

    @Test
    void aDigThroughAWallFromWhereThePistonFoundThePlayerFlags() throws Exception {
        try (var s = shovedTwice(ClientVersion.V_1_21_11, FIRST_ROW, 1)) {
            dig(s, FIRST_ROW);
            assertTrue(s.flags.containsKey("BreakVisibility"), s.flags.toString());
        }
        try (var s = shovedTwice(ClientVersion.V_1_21_11, FIRST_ROW, NO_WALL)) {
            dig(s, FIRST_ROW);
            assertTrue(s.flags.containsKey("RotationBreak"), s.flags.toString());
        }
    }

    @Test
    void theSameDigWithNoMovingPistonFlags() throws Exception {
        Vec3 at = new Vec3(0.5, FLOOR_Y, FIRST_Z);
        try (var s = session(ClientVersion.V_1_21_11, at, SECOND_ROW, 0)) {
            dig(s, SECOND_ROW);
            assertTrue(s.flags.containsKey("BreakVisibility"), s.flags.toString());
        }
        try (var s = session(ClientVersion.V_1_21_11, at, SECOND_ROW, NO_WALL)) {
            dig(s, SECOND_ROW);
            assertTrue(s.flags.containsKey("RotationBreak"), s.flags.toString());
        }
    }

    @Test
    void aPistonThatDoesNotReachThePlayerMovesNoPick() throws Exception {
        Vec3 beside = new Vec3(0.5, FLOOR_Y, FIRST_Z);
        try (var s = session(ClientVersion.V_1_21_11, beside, SECOND_ROW, 0)) {
            piston(s, new BlockPos(-1, FLOOR_Y + 1, -1), "south");
            extend(s, new BlockPos(-1, FLOOR_Y + 1, -1), Direction.SOUTH);
            tick(s, beside);
            assertEquals(beside, s.f.player.compensatedEntities.pickPositions().getFirst());
            dig(s, SECOND_ROW);
            assertTrue(s.flags.containsKey("BreakVisibility"), s.flags.toString());
        }
    }

    @Test
    void aUseAfterAShoveIsPickedFromWhereThePistonLeftThePlayer() throws Exception {
        try (var s = shovedTwice(ClientVersion.V_1_21_11, SECOND_ROW, 0)) {
            useOn(s, SECOND_ROW);
            assertEquals(0, placeFlags(s), s.flags.toString());
        }
    }

    @Test
    void aUseThroughAWallFromWhereThePistonFoundThePlayerFlags() throws Exception {
        try (var s = shovedTwice(ClientVersion.V_1_21_11, FIRST_ROW, 1)) {
            useOn(s, FIRST_ROW);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
            assertTrue(s.flags.containsKey("RotationPlace"), s.flags.toString());
        }
    }

    @Test
    void theSameUseWithNoMovingPistonFlags() throws Exception {
        try (var s = session(ClientVersion.V_1_21_11, new Vec3(0.5, FLOOR_Y, FIRST_Z), SECOND_ROW, 0)) {
            useOn(s, SECOND_ROW);
            assertTrue(s.flags.containsKey("PlaceVisibility"), s.flags.toString());
            assertTrue(s.flags.containsKey("RotationPlace"), s.flags.toString());
        }
    }

    /** The movement packet reports the shove, and a pass that shoves no further moves the pick no further. */
    @Test
    void anAttackIsPickedFromTheShoveAndOnlyUntilAPacketReportsIt() throws Exception {
        try (var s = shovedTwice(ClientVersion.V_1_21_11, SECOND_ROW, 0)) {
            var reach = s.f.player.checkManager.getCheck(PlayerReach.class);
            assertPick(
                    new Vec3(0.5, FLOOR_Y, SECOND_Z), reach.getAttackOrigins().get(0));
            Vec3 sent = new Vec3(0.5, FLOOR_Y, SECOND_Z);
            tick(s, sent);
            assertEquals(List.of(sent), reach.getAttackOrigins());
        }
    }

    /** Entity#startRiding moves nothing: the shove the client has not reported still places the pick. */
    @Test
    void anAttackInTheTickOfAMountIsPickedFromTheShove() throws Exception {
        try (var s = shovedTwice(ClientVersion.V_1_21_11, SECOND_ROW, 0)) {
            s.f.player.packetEntityReplication.addEntity(
                    STAND, EntityTypeIds.ARMOR_STAND, START.add(3.0, 0, 0), 0, 0, 0, -1);
            s.f.setPassengers(STAND, List.of(s.f.player.entityID));
            s.f.pongThrough(s.f.player.lastTransactionSent.get());
            assertTrue(s.f.player.compensatedEntities.getSelf().inVehicle());
            var reach = s.f.player.checkManager.getCheck(PlayerReach.class);
            assertPick(
                    new Vec3(0.5, FLOOR_Y, SECOND_Z), reach.getAttackOrigins().get(0));
        }
    }

    /**
     * Level#tickBlockEntities runs after Entity#positionRider: a piston shoves the rider off its seat until the next
     * ride tick, in a tick whose end the timer rejects as in any other.
     */
    @Test
    void aRejectedRideTickLeavesTheRiderWhereThePistonShovedIt() throws Exception {
        for (ClientVersion version : List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)) {
            List<List<Vec3>> accepted = shovedRider(version, -1);
            assertPick(new Vec3(0.5, FLOOR_Y, FIRST_Z), accepted.get(0).getFirst());
            for (int rejected = 0; rejected < 5; rejected++)
                assertEquals(
                        accepted.get(rejected), shovedRider(version, rejected).get(rejected), version + " " + rejected);
        }
    }

    /** A rider's attack origins after each ride tick from the piston's event on, up to the rejected one. */
    private static List<List<Vec3>> shovedRider(ClientVersion version, int rejected) throws Exception {
        try (var s = session(version, START, SECOND_ROW, 0)) {
            s.f.player.packetEntityReplication.addEntity(
                    STAND, EntityTypeIds.BLOCK_DISPLAY, START.add(0, 0.6, 0), 0, 0, 0, -1);
            s.f.setPassengers(STAND, List.of(s.f.player.entityID));
            s.f.pongThrough(s.f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 3; tick++) s.f.rideTick();
            var reach = s.f.player.checkManager.getCheck(PlayerReach.class);
            assertPick(START, reach.getAttackOrigins().getFirst());
            extend(s, PISTON, Direction.SOUTH);
            var origins = new ArrayList<List<Vec3>>();
            for (int tick = 0; tick < (rejected < 0 ? 5 : rejected + 1); tick++) {
                if (tick == rejected) RiderPickSeatTest.rejectRideTick(s.f);
                else s.f.rideTick();
                origins.add(List.copyOf(reach.getAttackOrigins()));
            }
            return origins;
        }
    }

    /** ClientPacketListener#handleMovePlayer places the player, whatever a shove had left. */
    @Test
    void aTeleportReplacesTheShovedPosition() throws Exception {
        try (var s = shovedTwice(ClientVersion.V_1_21_11, SECOND_ROW, 0)) {
            Vec3 reported = new Vec3(s.f.player.x, s.f.player.y, s.f.player.z);
            s.f.teleport(reported, new RelativeFlag(0));
            assertEquals(reported, s.f.player.compensatedEntities.pickPositions().getFirst());
        }
    }

    /** 26.3 sends the position after the block entities. */
    @Test
    void aClientThatReportsAfterThePistonsPicksFromTheReportedPosition() throws Exception {
        try (var s = session(ClientVersion.V_26_3, START, SECOND_ROW, 0)) {
            extend(s, PISTON, Direction.SOUTH);
            tick(s, START);
            assertEquals(START, s.f.player.compensatedEntities.pickPositions().getFirst());
        }
    }

    /**
     * Entity#limitPistonMovement clears its sums only when the game time changed. A time packet between the head's two
     * sweeps gives the second tick the first one's game time, and its sweep moves the player no further.
     */
    @Test
    void aSecondSweepInTheSameGameTimeMovesThePlayerNoFurther() throws Exception {
        try (var s = session(ClientVersion.V_1_21_11, START, SECOND_ROW, 0)) {
            extend(s, PISTON, Direction.SOUTH);
            tick(s, START);
            var world = s.f.player.compensatedWorld;
            world.applyClientTime(new TimeUpdate(world.endedTickGameTime(), Map.of()));
            Vec3 first = new Vec3(0.5, FLOOR_Y, FIRST_Z);
            assertPick(first, s.f.player.compensatedEntities.pickPositions().getFirst());
            tick(s, first);
            assertPick(first, s.f.player.compensatedEntities.pickPositions().getFirst());
        }
    }

    /**
     * A player jumps off the arm. The retracting head's plate drags it against the extended base, inside the base's full
     * block, and PistonMovingBlockEntity#fixEntityWithinPistonBase puts it out in front, 0.01 twice past the face.
     */
    @Test
    void aRetractingHeadLeavesThePlayerInFrontOfItsBase() throws Exception {
        BlockPos base = new BlockPos(0, FLOOR_Y, -1);
        Vec3 onArm = new Vec3(0.5, FLOOR_Y + 0.625, 0.45);
        try (var s = session(ClientVersion.V_1_21_11, START, SECOND_ROW, 0)) {
            var world = s.f.player.compensatedWorld;
            block(s, PISTON, "minecraft:air");
            int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "south");
            world.updateBlock(base, REGISTRY.with(piston, "extended", "true"));
            world.updateBlock(
                    base.south(), REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", "south"));
            settle(s);
            s.f.place(onArm, Vec3.ZERO);
            JavaPistonSlimeLaunchTest.blockEvent(
                    s.f, base, 1, Direction.SOUTH.get3DDataValue(), world.getBlockStateIdAt(base));
            s.move(onArm, false);
            s.endTick();
            assertPick(new Vec3(onArm.x, onArm.y, START_Z + 0.02), s.f.player.compensatedEntities.pickPositions().getFirst());
        }
    }

    /** ClientLevel#syncBlockState tests the shoved player against the block it restores. */
    @Test
    void aRestoredBlockThatTheShoveReachedSnapsThePlayerBack() throws Exception {
        BlockPos behind = new BlockPos(0, FLOOR_Y, 1);
        try (var s = session(ClientVersion.V_1_21_11, START, SECOND_ROW, 0)) {
            block(s, behind, "minecraft:stone");
            settle(s);
            var world = s.f.player.compensatedWorld;
            world.advanceClientPredictionSequence(1);
            world.startPredicting();
            try {
                block(s, behind, "minecraft:air");
            } finally {
                world.stopPredicting(1);
            }
            extend(s, PISTON, Direction.SOUTH);
            tick(s, START);
            assertPick(new Vec3(0.5, FLOOR_Y, FIRST_Z), s.f.player.compensatedEntities.pickPositions().getFirst());

            acknowledge(s, 1);
            assertEquals(START, s.f.player.compensatedEntities.pickPositions().getFirst());
        }
    }

    /** Entity#limitPistonMovement and the box the first shove moved leave a second piston nothing to add. */
    @Test
    void twoPistonsSideBySideShoveOnce() throws Exception {
        Vec3 between = new Vec3(0, FLOOR_Y, START_Z);
        try (var s = session(ClientVersion.V_1_21_11, between, SECOND_ROW, 0)) {
            BlockPos second = PISTON.relative(Direction.WEST);
            piston(s, second, "south");
            extend(s, PISTON, Direction.SOUTH);
            extend(s, second, Direction.SOUTH);
            tick(s, between);
            assertPick(new Vec3(0, FLOOR_Y, FIRST_Z), s.f.player.compensatedEntities.pickPositions().getFirst());
        }
    }

    /** Entity#collide cuts the shove at a wall. */
    @Test
    void aWallBehindThePlayerCutsTheShove() throws Exception {
        try (var s = session(ClientVersion.V_1_21_11, START, SECOND_ROW, 0)) {
            block(s, new BlockPos(0, FLOOR_Y, 1), "minecraft:stone");
            block(s, new BlockPos(0, FLOOR_Y + 1, 1), "minecraft:stone");
            settle(s);
            extend(s, PISTON, Direction.SOUTH);
            tick(s, START);
            assertPick(new Vec3(0.5, FLOOR_Y, 1 - START_Z), s.f.player.compensatedEntities.pickPositions().getFirst());
        }
    }

    /** PistonMovingBlockEntity#moveStuckEntities carries a player that stands on a moving honey block. */
    @Test
    void aMovingHoneyBlockCarriesThePlayerOnIt() throws Exception {
        BlockPos pusher = new BlockPos(0, FLOOR_Y, -1);
        // The second stands past the block's edge, where Entity#isSupportedBy alone holds it.
        for (Vec3 onHoney : List.of(new Vec3(0.5, FLOOR_Y + 0.9375, 0.5), new Vec3(-0.2, FLOOR_Y + 0.9375, 0.5))) {
            aMovingHoneyBlockCarries(pusher, onHoney);
        }
    }

    private static void aMovingHoneyBlockCarries(BlockPos pusher, Vec3 onHoney) throws Exception {
        try (var s = session(ClientVersion.V_1_21_11, onHoney, SECOND_ROW, 0)) {
            block(s, PISTON, "minecraft:air");
            piston(s, pusher, "south");
            block(s, new BlockPos(0, FLOOR_Y, 0), "minecraft:honey_block");
            settle(s);
            extend(s, pusher, Direction.SOUTH);
            s.f.player.onGround = true;
            tick(s, onHoney);
            assertPick(onHoney.add(new Vec3(0, 0, 0.5)), s.f.player.compensatedEntities.pickPositions().getFirst());
        }
    }

    /** The first shove is reported, the second is not. */
    private static Session shovedTwice(ClientVersion version, BlockPos target, int wallZ) throws Exception {
        Session s = session(version, START, target, wallZ);
        extend(s, PISTON, Direction.SOUTH);
        tick(s, START);
        tick(s, new Vec3(0.5, FLOOR_Y, s.f.player.compensatedEntities.pickPositions().getFirst().z));
        s.flags.clear();
        return s;
    }

    /** {@code target} is four blocks east, and a wall closes the row {@code wallZ} right beside the player. */
    private static Session session(ClientVersion version, Vec3 at, BlockPos target, int wallZ) throws Exception {
        Session s = new Session(0, at, -90F, 0F);
        s.f.fixture.registrar.register(
                routes -> routes.registerReceiveListener(PacketListenerPriority.LOW, new PacketPlayerDigging()));
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
        // RotationBreak is an experimental check.
        s.f.player.setExperimentalChecks(true);
        block(s, target, "minecraft:dirt");
        block(s, new BlockPos(1, FLOOR_Y, wallZ), "minecraft:stone");
        block(s, new BlockPos(1, FLOOR_Y + 1, wallZ), "minecraft:stone");
        piston(s, PISTON, "south");
        settle(s);
        tick(s, at);
        s.settle();
        s.flags.clear();
        return s;
    }

    private static void block(Session s, BlockPos pos, String name) {
        s.f.player.compensatedWorld.updateBlock(pos, REGISTRY.block(name).defaultState());
    }

    private static void piston(Session s, BlockPos pos, String facing) {
        s.f.player.compensatedWorld.updateBlock(
                pos, REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", facing));
    }

    private static void settle(Session s) {
        for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    /** Level#blockEvent reaches PistonBaseBlock#triggerEvent before the next tick's LocalPlayer#tick. */
    private static void extend(Session s, BlockPos pos, Direction facing) {
        JavaPistonSlimeLaunchTest.blockEvent(
                s.f, pos, 0, facing.get3DDataValue(), s.f.player.compensatedWorld.getBlockStateIdAt(pos));
    }

    private static void tick(Session s, Vec3 at) {
        s.move(at, true);
        s.endTick();
    }

    private static void acknowledge(Session s, int sequence) {
        var ack = new ClientboundBlockChangedAck(sequence);
        var event = new PacketSendEvent<>(
                s.f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_CHANGED_ACK, ack, false);
        new BasePacketWorldReader().onBlockChangedAck(event, s.f.player, ack);
        event.getTasksAfterSend().forEach(Runnable::run);
        s.f.pongThrough(s.f.player.lastTransactionSent.get());
    }

    private static void assertPick(Vec3 expected, Vec3 actual) {
        assertEquals(expected.x, actual.x, 1.0E-7, "x");
        assertEquals(expected.y, actual.y, 1.0E-7, "y");
        assertEquals(expected.z, actual.z, 1.0E-7, "z");
    }

    private static int breakFlags(Session s) {
        int flags = 0;
        for (String check : List.of("RotationBreak", "BreakVisibility", "PositionBreakA", "FarBreak"))
            flags += s.flags.getOrDefault(check, 0);
        return flags;
    }

    private static int placeFlags(Session s) {
        int flags = 0;
        for (String check : List.of("RotationPlace", "PlaceVisibility", "FarPlace"))
            flags += s.flags.getOrDefault(check, 0);
        return flags;
    }

    /** START_DESTROY_BLOCK on the west face, then its tick's movement and end. */
    private static void dig(Session s, BlockPos pos) {
        ByteBuf frame = s.f.fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
        Wire.writeVarInt(frame, PlayerAction.START_DESTROY_BLOCK.ordinal());
        Wire.writeBlockPos(frame, pos);
        frame.writeByte(Direction.WEST.ordinal());
        Wire.writeVarInt(frame, 1);
        s.f.fixture.channel.writeInbound(frame);
        report(s);
    }

    private static void useOn(Session s, BlockPos pos) {
        ByteBuf frame = s.f.fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
        Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
        Wire.writeBlockPos(frame, pos);
        Wire.writeVarInt(frame, Direction.WEST.ordinal());
        frame.writeFloat(0F).writeFloat(0.62F).writeFloat(0.31F);
        frame.writeBoolean(false).writeBoolean(false);
        Wire.writeVarInt(frame, 1);
        s.f.fixture.channel.writeInbound(frame);
        report(s);
    }

    /** LocalPlayer#sendPosition after the action: the position it was made from and its look, east. */
    private static void report(Session s) {
        Vec3 at = s.f.player.compensatedEntities.pickPositions().getFirst();
        s.f.fixture.channel.writeInbound(s.f.fixture.encode(
                ServerboundPackets.MOVE_PLAYER,
                new ServerboundMovePlayer(at.x, at.y, at.z, -90F, 0F, true, false, true, true)));
        s.endTick();
    }
}
