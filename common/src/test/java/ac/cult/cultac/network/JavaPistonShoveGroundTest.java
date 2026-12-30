package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A server teleport puts a client with jump held in the way of a block that an up piston lifts. The
 * PistonMovingBlockEntity#moveCollidedEntities is an Entity#move with MoverType.PISTON: it moves the player at most
 * 0.51 up, leaves Entity#deltaMovement alone and, moving up, clears Entity#onGround. The next travel therefore cannot
 * jump, and the fall goes on from the velocity it had.
 */
class JavaPistonShoveGroundTest {
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double SHOVE = 0.51;
    private static final double FIRST_FALL = -0.08 * (double) 0.98F;
    private static final double SECOND_FALL = (FIRST_FALL - 0.08) * (double) 0.98F;
    // More than one full shove below the lifted block's top after its last pass.
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y + 1.0444, 0.5);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void theFallGoesOnThroughTheShove(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            Vec3 at = AT.add(0, SHOVE + FIRST_FALL, 0);
            PredictionResult lifted = f.tick(at, false);
            assertTrue(exact(lifted), "lifted " + describe(lifted));
            at = at.add(0, SECOND_FALL, 0);
            PredictionResult falling = f.tick(at, false);
            assertTrue(exact(falling), "falling " + describe(falling));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1"})
    void aJumpOutOfTheShoveNeedsGroundTheShoveCleared(ClientVersion version) throws Exception {
        try (var f = shoved(version)) {
            assertRejected(f.tick(AT.add(0, SHOVE + 0.42F, 0), false), "VerticalOffset");
        }
    }

    /** The pass lifts a client that was off the ground, which cannot jump or rise from where it was either. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,0.42", "V_1_21_11,0.3", "V_1_21_11,0.6",
        "V_26_1,0.42", "V_26_1,0.6",
        "V_26_2,0.42", "V_26_2,0.3", "V_26_2,0.6"
    })
    void aJumpFromTheAirUnderAShoveFlags(ClientVersion version, float rise) throws Exception {
        for (boolean onGround : new boolean[] {false, true}) {
            try (var f = shoved(version)) {
                PredictionResult jump = f.tick(AT.add(0, rise, 0), onGround);
                assertFalse(jump.getFlags().isEmpty(), onGround + " " + describe(jump));
            }
        }
    }

    /** A client that was off the ground before the pass does not jump below a boat either. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aJumpFromTheAirBelowABoatFlags(ClientVersion version) throws Exception {
        try (var f = shoved(version, true)) {
            double velocity = 0.42F;
            PredictionResult jump = f.tick(AT.add(0, velocity, 0), false);
            double risen = velocity + (velocity - 0.08) * (double) 0.98F;
            PredictionResult rise = f.tick(AT.add(0, risen, 0), false);
            assertTrue(
                    !jump.getFlags().isEmpty() || !rise.getFlags().isEmpty(),
                    describe(jump) + " / " + describe(rise));
        }
    }

    /**
     * A ceiling two blocks above the floor cuts the lift, and Entity#move zeroes the y of deltaMovement with it. The
     * next travel starts without a fall and ends where the pass left the client, off the ground. The second pass moves
     * nothing and zeroes the fall again.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aCeilingEndsTheLiftAndTheFall(ClientVersion version) throws Exception {
        try (var f = underACeiling(version)) {
            for (int pass = 0; pass < 2; pass++) {
                PredictionResult lifted = f.tick(FLOOR.add(0, UNDER_CEILING, 0), false);
                assertTrue(exact(lifted), "pass " + pass + " " + describe(lifted));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aRiseIntoTheCeilingFlags(ClientVersion version) throws Exception {
        for (int pass = 0; pass < 2; pass++) {
            for (boolean onGround : new boolean[] {false, true}) {
                try (var f = underACeiling(version)) {
                    if (pass == 1) f.tick(FLOOR.add(0, UNDER_CEILING, 0), false);
                    PredictionResult risen = f.tick(FLOOR.add(0, pass * UNDER_CEILING + 0.3, 0), onGround);
                    assertFalse(risen.getFlags().isEmpty(), pass + " " + onGround + " " + describe(risen));
                }
            }
        }
    }

    /**
     * The client stands on the piston's own face, and its head lifts it. The second pass moves nothing, so the client
     * sends no movement in the tick after it. The retraction raises it 0.02 out of the base, with one such tick too. The
     * server's states of the piston and its head arrive between those ticks, or not at all.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,false", "V_26_1,false", "V_26_2,false",
        "V_1_21_11,true", "V_26_1,true", "V_26_2,true"
    })
    void aTickWithoutAMoveFollowsTheSecondPass(ClientVersion version, boolean states) throws Exception {
        var registry = DataTables.defaults().registry();
        BlockPos head = FACE.relative(Direction.UP);
        try (var f = onThePistonBelowACeiling(version)) {
            var world = f.player.compensatedWorld;
            assertExactIdle(f, "extends");
            if (states) world.updateBlock(FACE, registry.with(pistonUp(), "extended", "true"));
            assertExact("lifted", f.tick(FLOOR.add(0, UNDER_CEILING, 0), false));
            assertExactIdle(f, "second pass");
            int up = registry.with(registry.block("minecraft:piston_head").defaultState(), "facing", "up");
            if (states) world.updateBlock(head, up);
            assertExact("falls", f.tick(FLOOR.add(0, UNDER_CEILING + FIRST_FALL, 0), false));
            assertExact("lands", f.tick(FLOOR, true));
            for (int tick = 0; tick < 4; tick++) assertExactIdle(f, "rests");
            JavaPistonSlimeLaunchTest.blockEvent(f, FACE, 1, Direction.UP.get3DDataValue(), pistonUp());
            assertExactIdle(f, "retracts");
            if (states) world.updateBlock(head, 0);
            assertExact("raised", f.tick(FLOOR.add(0, 0.02, 0), false));
            if (states) world.updateBlock(FACE, pistonUp());
            assertExactIdle(f, "second pass back");
            assertExact("lands again", f.tick(FLOOR, true));
        }
    }

    /** The timer rejects the end of the tick without a move, which the client ran: it falls in the next one. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theClientFallsAfterARejectedTickWithoutAMove(ClientVersion version) throws Exception {
        try (var f = onThePistonBelowACeiling(version)) {
            assertExactIdle(f, "extends");
            assertExact("lifted", f.tick(FLOOR.add(0, UNDER_CEILING, 0), false));
            PredictionResult lifted = last(f);
            rejectedTickEnd(f);
            assertSame(lifted, last(f), "a rejected tick end judges no travel");
            assertExact("falls", f.tick(FLOOR.add(0, UNDER_CEILING + FIRST_FALL, 0), false));
            assertExact("lands", f.tick(FLOOR, true));
            assertExactIdle(f, "rests");
        }
    }

    private static void rejectedTickEnd(JavaTickFixture f) throws Exception {
        TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
        int ticks = f.player.packetStateData.acceptedClientTick;
        timer.setEnabled(true);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        f.tickEnd();
        timer.setEnabled(false);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() - 10_000_000_000L);
        assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
    }

    /**
     * Entity#limitPistonMovement counts the shoves of one game time. The client handles the time and the block event of
     * a bundle before the same tick, so its two passes have two game times and the ceiling ends the fall in both.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theTimeArrivesWithTheBlockEventOfItsBundle(ClientVersion version) throws Exception {
        try (var f = belowACeiling(version)) {
            int ping = f.player.lastTransactionSent.incrementAndGet();
            var time = new WorldPackets.TimeUpdate(f.player.compensatedWorld.clientGameTime(), Map.of());
            var timeEvent = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, setTime(), time, false);
            timeEvent.sharedPing(ping);
            new PacketWorldReaderTwentySix().onTimeUpdate(timeEvent, f.player, time);
            var extend = new ClientboundBlockEvent(
                    FACE,
                    0,
                    Direction.UP.get3DDataValue(),
                    DataTables.defaults().registry().blockIndex(pistonUp()));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_EVENT, extend, false);
            event.sharedPing(ping);
            new PacketWorldReaderTwentySix().handleBlockEvent(f.player, event, extend);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.pongThrough(ping);
            assertExactIdle(f, "extends");
            f.pongThrough(f.player.lastTransactionSent.incrementAndGet());
            assertExact("lifted", f.tick(FLOOR.add(0, UNDER_CEILING, 0), false));
            assertExactIdle(f, "second pass");
            assertExact("falls", f.tick(FLOOR.add(0, UNDER_CEILING + FIRST_FALL, 0), false));
        }
    }

    @SuppressWarnings("unchecked")
    private static PacketType<WorldPackets.TimeUpdate> setTime() {
        return (PacketType<WorldPackets.TimeUpdate>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == WorldPackets.TimeUpdate.class)
                .findFirst()
                .orElseThrow();
    }

    /** The second pass ends one fall. A client that hangs there for two more moves flags, and so does a longer fall. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theSecondPassEndsOneFall(ClientVersion version) throws Exception {
        Vec3 up = FLOOR.add(0, UNDER_CEILING, 0);
        try (var f = onThePistonBelowACeiling(version)) {
            f.tickEnd();
            f.tick(up, false);
            f.tickEnd();
            f.tick(up, false);
            assertRejected(f.tick(up, false), "GroundSpoof");
        }
        try (var f = onThePistonBelowACeiling(version)) {
            f.tickEnd();
            f.tick(up, false);
            f.tickEnd();
            assertRejected(f.tick(up.add(0, FIRST_FALL - 0.1, 0), false), "VerticalOffset");
        }
    }

    /**
     * From 26.3 the packet holds the pass after its travel. The ceiling ends the lift of both passes and zeroes the fall
     * with it, so the client that walks on the head hangs below the ceiling for one more travel, and then falls.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aClientWalksBelowTheCeilingThatEndedItsLift(ClientVersion version) throws Exception {
        for (boolean hangs : new boolean[] {false, true}) {
            try (var f = onThePistonBelowACeiling(version)) {
                f.input(FORWARD);
                double walk = ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, 0.0F).z;
                double air = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F).z;
                double z = 0.0;
                double[] heights = {UNDER_CEILING, UNDER_CEILING, UNDER_CEILING, UNDER_CEILING + FIRST_FALL};
                for (int tick = 0; tick < heights.length; tick++) {
                    z += walk;
                    boolean last = tick == heights.length - 1;
                    double y = hangs && last ? UNDER_CEILING : heights[tick];
                    PredictionResult moved = f.tick(FLOOR.add(0, y, z), false);
                    if (hangs && last) assertFalse(moved.getFlags().isEmpty(), "hangs " + describe(moved));
                    else assertExact("tick " + tick, moved);
                    walk = walk * (tick == 0 ? 0.6F * 0.91F : 0.91F) + air;
                }
            }
        }
    }

    private static final BlockPos FACE = new BlockPos(0, FLOOR_Y - 1, 0);

    private static int pistonUp() {
        var registry = DataTables.defaults().registry();
        return registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
    }

    /** The client on an up piston in the floor of a room two blocks high, which starts to extend. */
    private static JavaTickFixture onThePistonBelowACeiling(ClientVersion version) throws Exception {
        var f = belowACeiling(version);
        JavaPistonSlimeLaunchTest.blockEvent(f, FACE, 0, Direction.UP.get3DDataValue(), pistonUp());
        return f;
    }

    private static JavaTickFixture belowACeiling(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var world = f.player.compensatedWorld;
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                world.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
                world.updateBlock(new BlockPos(x, FLOOR_Y + 2, z), BlockIds.STONE.defaultState());
            }
        }
        world.updateBlock(FACE, pistonUp());
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
        f.place(FLOOR, new Vec3(0, FIRST_FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        assertExact("still", f.tick(FLOOR, true));
        return f;
    }

    private static void assertExactIdle(JavaTickFixture f, String name) {
        PredictionResult before = last(f);
        f.tickEnd();
        assertTrue(last(f) != before, name + " judged no tick");
        assertExact(name, last(f));
    }

    private static PredictionResult last(JavaTickFixture f) {
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static void assertExact(String name, PredictionResult result) {
        assertTrue(exact(result), name + " " + describe(result));
    }

    private static final Vec3 FLOOR = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final double UNDER_CEILING = 2.0 - (double) 1.8F;

    /** The client standing in a room two blocks high at the end of the tick whose pass lifts its floor. */
    private static JavaTickFixture underACeiling(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        BlockPos base = new BlockPos(0, FLOOR_Y - 2, 0);
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y - 1, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 2, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(FLOOR, new Vec3(0, FIRST_FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        PredictionResult still = f.tick(FLOOR, true);
        assertTrue(exact(still), "still " + describe(still));
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.UP.get3DDataValue(), piston);
        PredictionResult before = f.tick(FLOOR, true);
        assertTrue(exact(before), "before " + describe(before));
        return f;
    }

    /**
     * A pass clears the Entity#onGround of a client it lifts. A client it leaves where it stood starts the next travel
     * with the Entity#onGround of its last one, so with ground friction.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aClientWithoutTheShoveWalksOnTheGroundItReported(ClientVersion version) throws Exception {
        try (var f = standing(version)) {
            f.input(FORWARD);
            double step = ClientMoveInput.of(f, FORWARD, 1.0F, 0.1F, 0.0F).z;
            PredictionResult walked = f.tick(STAND.add(0, 0, step), true);
            assertTrue(exact(walked), "walked " + describe(walked));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aJumpOnTopOfTheShoveFlagsWhereTheClientStood(ClientVersion version) throws Exception {
        try (var f = standing(version)) {
            assertRejected(f.tick(STAND.add(0, SHOVE + 0.42F, 0), false), "VerticalOffset");
        }
    }

    /** A lifted client falls back onto the block that lifted it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aRiseThatIsNoLiftFlags(ClientVersion version) throws Exception {
        for (double rise : new double[] {0.1, 0.3, 0.45, 0.55, 0.6}) {
            for (boolean onGround : new boolean[] {true, false}) {
                try (var f = standing(version)) {
                    PredictionResult risen = f.tick(STAND.add(0, rise, 0), onGround);
                    assertFalse(risen.getFlags().isEmpty(), rise + " " + onGround);
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theLiftedClientLandsOnTheBlock(ClientVersion version) throws Exception {
        try (var f = standing(version)) {
            for (double lifted : new double[] {0.5, 1.0}) {
                PredictionResult result = f.tick(STAND.add(0, lifted, 0), true);
                assertTrue(exact(result), lifted + " " + describe(result));
            }
        }
    }

    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y + 1, 0.5);

    /** The client standing on the block an up piston lifts, with jump held, at the end of the first pass. */
    private static JavaTickFixture standing(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var registry = DataTables.defaults().registry();
        BlockPos base = new BlockPos(0, FLOOR_Y - 1, 0);
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(STAND, new Vec3(0, FIRST_FALL, 0));
        f.player.onGround = f.player.lastOnGround = true;
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.UP.get3DDataValue(), piston);
        PredictionResult before = f.tick(STAND, true);
        assertTrue(exact(before), "before " + describe(before));
        assertTrue(f.player.compensatedWorld.pistons.shovedUp(), "the pass shoves the player up");
        f.input(JUMP);
        return f;
    }

    /** The client at rest at {@link #AT}, in the air, at the end of the tick whose pass finishes the lift. */
    private static JavaTickFixture shoved(ClientVersion version) throws Exception {
        return shoved(version, false);
    }

    private static JavaTickFixture shoved(ClientVersion version, boolean boat) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        if (boat) f.player.compensatedEntities.addEntity(100, EntityTypeIds.OAK_BOAT, AT.add(0, 2, 0), 0, 0, 0);
        var registry = DataTables.defaults().registry();
        BlockPos base = new BlockPos(0, FLOOR_Y - 1, 0);
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "up");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.input(JUMP);
        Vec3 above = AT.add(0, 3, 0);
        f.place(above, Vec3.ZERO);
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.UP.get3DDataValue(), piston);
        PredictionResult before = f.tick(above, false);
        assertTrue(exact(before), "before " + describe(before));
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.playerPosition(AT, Vec3.ZERO, Set.of());
        PredictionResult accepted = f.tick(AT, false);
        assertTrue(exact(accepted), "accepted " + describe(accepted));
        return f;
    }
}
