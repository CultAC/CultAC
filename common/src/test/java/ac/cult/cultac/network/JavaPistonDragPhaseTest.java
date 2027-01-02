package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A sticky piston facing south retracts one tick after it extended. PistonMovingBlockEntity#moveCollidedEntities drags
 * the player at its half extended head by 0.51 and ignores the piston's own blocks, so the player ends up inside them.
 */
class JavaPistonDragPhaseTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockPos PISTON = new BlockPos(0, FLOOR_Y, -2);
    private static final int STICKY_PISTON =
            REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "south");
    private static final int SOUTH = Direction.SOUTH.get3DDataValue();
    // The head's face is at z -0.5 after one pass, and the pass leaves the player 0.01 before it.
    private static final Vec3 AT_FACE = new Vec3(0.5, FLOOR_Y, -0.49 + 0.6F / 2.0F);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theDragIntoTheRetractingPistonIsNoPhase(ClientVersion version) throws Exception {
        assertEquals(0, phases(version, AT_FACE, AT_FACE.add(0, 0, -0.51)));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aMoveIntoTheRetractingPistonFlags(ClientVersion version) throws Exception {
        Vec3 beside = new Vec3(1.32, FLOOR_Y, -1.5);
        assertEquals(1, phases(version, beside, beside.add(-0.2, 0, 0)), "from its side");
        Vec3 ahead = new Vec3(0.5, FLOOR_Y, 0.9);
        assertEquals(1, phases(version, ahead, ahead.add(0, 0, -1.2)), "from beyond the reach of a pass");
    }

    private static int phases(ClientVersion version, Vec3 from, Vec3 to) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedWorld.updateBlock(PISTON, STICKY_PISTON);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 away = new Vec3(0.5, FLOOR_Y, 3.5);
            f.place(away, Vec3.ZERO);
            f.tick(away, true);
            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, SOUTH, STICKY_PISTON);
            f.tick(away, true);
            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 1, SOUTH, STICKY_PISTON);
            // A client before 26.3 reports the pass with its next travel.
            if (!f.player.compensatedWorld.pistons.reportsAfterBlockEntities()) f.tick(away, true);
            f.place(from, Vec3.ZERO);
            var phase = new RecordingPhase(f.player);
            phase.start();
            phase.move(to);
            return phase.flags;
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void thePullOfTheSlimeThePlayerStoodInIsNoPhase(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int base = REGISTRY.with(STICKY_PISTON, "extended", "true");
            int head = REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", "south");
            f.player.compensatedWorld.updateBlock(PISTON, base);
            f.player.compensatedWorld.updateBlock(PISTON.relative(Direction.SOUTH), REGISTRY.with(head, "type", "sticky"));
            f.player.compensatedWorld.updateBlock(
                    PISTON.relative(Direction.SOUTH).relative(Direction.SOUTH),
                    REGISTRY.block("minecraft:slime_block").defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            // Entity#setPos's float half width leaves the box 1.2E-8 past the slime's face, which AABB#intersects counts.
            Vec3 in = new Vec3(0.5, FLOOR_Y, PISTON.z() + 2.3);
            Vec3 away = new Vec3(0.5, FLOOR_Y, 6.5);
            f.place(away, Vec3.ZERO);
            f.tick(away, true);
            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 1, SOUTH, base);
            if (!f.player.compensatedWorld.pistons.reportsAfterBlockEntities()) f.tick(away, true);
            f.place(in, Vec3.ZERO);
            var phase = new RecordingPhase(f.player);
            phase.start();
            phase.move(in.add(0, 0, -0.51));
            assertEquals(0, phase.flags);
        }
    }

    /** A pulse of one tick: the server puts the honey block down where its first pass shoved the player to. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_2"})
    void theShoveOfABlockPutDownBeforeTheTravelIsNoPhase(ClientVersion version) throws Exception {
        Vec3 behind = new Vec3(0.5, FLOOR_Y, -0.24);
        Vec3 shoved = behind.add(0, 0, 0.51 + 0.0117);
        assertEquals(0, putDown(version, 0, behind, shoved), "the shove and the travel");
        assertEquals(1, putDown(version, 2, behind, shoved), "ticks after the shove");
        Vec3 beside = new Vec3(1.32, FLOOR_Y, 0.5);
        assertEquals(1, putDown(version, 0, beside, beside.add(-0.2, 0, 0)), "from its side");
    }

    private static int putDown(ClientVersion version, int ticksAfter, Vec3 from, Vec3 to) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            int honey = REGISTRY.block("minecraft:honey_block").defaultState();
            BlockPos first = PISTON.relative(Direction.SOUTH);
            f.player.compensatedWorld.updateBlock(PISTON, STICKY_PISTON);
            f.player.compensatedWorld.updateBlock(first, honey);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 away = new Vec3(0.5, FLOOR_Y, 6.5);
            f.place(away, Vec3.ZERO);
            f.tick(away, true);
            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, SOUTH, STICKY_PISTON);
            f.tick(away, true);
            f.player.compensatedWorld.updateBlock(first.relative(Direction.SOUTH), honey);
            for (int tick = 0; tick < ticksAfter; tick++) f.tick(away, true);
            f.place(from, Vec3.ZERO);
            var phase = new RecordingPhase(f.player);
            phase.start();
            phase.move(to);
            return phase.flags;
        }
    }

    /** From 26.3 the carry follows the travel, which brings the player nearer to the head the honey is pulled after. */
    @Test
    void theCarryOfAPulledHoneyBlockAfterTheTravelIsNoPhase() throws Exception {
        assertEquals(0, flagsAfterPulledHoney(0.0, false));
        assertEquals(1, flagsAfterPulledHoney(0.6, false));
    }

    /** PistonMovingBlockEntity.NOCLIP: the carry passes the head pulled its way and no head that crosses it. */
    @Test
    void theCarryIntoAHeadThatCrossesItFlags() throws Exception {
        assertEquals(1, flagsAfterPulledHoney(0.0, true));
    }

    private static int flagsAfterPulledHoney(double past, boolean crossing) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            BlockPos piston = new BlockPos(0, FLOOR_Y - 1, 0);
            int base = REGISTRY.with(STICKY_PISTON, "extended", "true");
            int head = REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", "south");
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 4; z++) {
                    for (int y = 1; y <= 2; y++) {
                        f.player.compensatedWorld.updateBlock(
                                new BlockPos(x, FLOOR_Y - y, z),
                                REGISTRY.block("minecraft:obsidian").defaultState());
                    }
                }
            }
            f.player.compensatedWorld.updateBlock(piston, base);
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(0, FLOOR_Y - 1, 1), REGISTRY.with(head, "type", "sticky"));
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(0, FLOOR_Y - 1, 2),
                    REGISTRY.block("minecraft:honey_block").defaultState());
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y - 1, 3), 0);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 on = new Vec3(0.5, FLOOR_Y - 0.0625, 2.85);
            f.place(on, Vec3.ZERO);
            if (crossing) {
                BlockPos beside = new BlockPos(-1, FLOOR_Y, 1);
                int east = REGISTRY.with(STICKY_PISTON, "facing", "east");
                f.player.compensatedWorld.updateBlock(beside, east);
                JavaPistonSlimeLaunchTest.blockEvent(f, beside, 0, Direction.EAST.get3DDataValue(), east);
            }
            f.tick(on, true);
            JavaPistonSlimeLaunchTest.blockEvent(f, piston, 1, SOUTH, base);
            var phase = new RecordingPhase(f.player);
            phase.start();
            phase.move(on.add(0, 0, -0.1 - 0.5 - past));
            return phase.flags;
        }
    }

    private static final class RecordingPhase extends Phase {
        private int flags;

        private RecordingPhase(CultPlayer player) {
            super(player);
        }

        private void start() {
            onResume();
        }

        private void move(Vec3 to) {
            var move = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, true, false, true, false);
            onMovePlayer(
                    new PacketReceiveEvent<>(null, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, move),
                    player,
                    move);
        }

        @Override
        public boolean flag(String verbose) {
            flags++;
            return false;
        }
    }
}
