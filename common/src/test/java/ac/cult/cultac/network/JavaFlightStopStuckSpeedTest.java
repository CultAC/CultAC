package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Angle;
import ac.cult.cultac.events.packets.PacketPlayerAbilities;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerAbilities;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * Player#makeStuckInBlock sets no multiplier while the player flies, and LocalPlayer#aiStep stops flight after the
 * travel that lands. The idle ticks that follow send no position, yet each one's Entity#move clears the multiplier and
 * its inside-block pass sets the web's again, so the next walk in the web starts slowed from rest.
 */
class JavaFlightStopStuckSpeedTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_LEFT =
            new ServerboundPlayerInput(true, false, true, false, false, false, false);
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final Vec3 IN_WEB = new Vec3(0.5, FLOOR_Y, 0.3);
    /** The block above the feet block of a player standing {@link #IN_WEB}. */
    private static final BlockPos TORSO_WEB = new BlockPos(0, FLOOR_Y + 1, 0);
    private static final BlockPos FEET_WEB = new BlockPos(0, FLOOR_Y, 0);
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    /** Above the floor, still inside the web's block. */
    private static final double HOVER = 0.0113;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void idleTicksAfterAFlightStopInAWebLeaveTheWalkSlowedFromRest(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f);
            f.input(FORWARD);
            Vec3 first = IN_WEB.add(0, 0, WALK * 0.25);
            PredictionResult slowed = f.tick(first, true);
            assertTrue(exact(slowed), describe(slowed));
            f.input(FORWARD_LEFT);
            PredictionResult turned = f.tick(first.add(diagonal(f).scale(0.25)), true);
            assertTrue(exact(turned), describe(turned));
            assertFalse(turned.hasFlag(Angle.class), describe(turned));
        }
    }

    /** The idle ticks ended in the web, so a full-speed walk out of it is rejected. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void idleTicksAfterAFlightStopInAWebLeaveNoFullSpeedWalk(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f);
            f.input(FORWARD);
            PredictionResult walk = f.tick(IN_WEB.add(0, 0, WALK), true);
            assertTrue(walk.getOffset() > 1.0E-5, describe(walk));
        }
    }

    /** A slowed walk from rest in a direction no key combination gives still flags Angle. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void anOffAngleSlowedWalkFlagsAngle(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f);
            f.input(FORWARD);
            double angle = Math.toRadians(20);
            double step = WALK * 0.25;
            Vec3 skewed = new Vec3(step * Math.sin(angle), 0, step * Math.cos(angle));
            PredictionResult turned = f.tick(IN_WEB.add(skewed), true);
            assertTrue(turned.hasFlag(Angle.class), describe(turned));
        }
    }

    /**
     * A web only in the block above the feet block meets the standing box, so the idle ticks set its multiplier as
     * surely as one at the feet.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void idleTicksAfterAFlightStopUnderATorsoWebLeaveTheWalkSlowedFromRest(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f, TORSO_WEB);
            f.input(FORWARD);
            PredictionResult slowed = f.tick(IN_WEB.add(0, 0, WALK * 0.25), true);
            assertTrue(exact(slowed), describe(slowed));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void idleTicksAfterAFlightStopUnderATorsoWebLeaveNoFullSpeedWalk(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f, TORSO_WEB);
            f.input(FORWARD);
            PredictionResult walk = f.tick(IN_WEB.add(0, 0, WALK), true);
            assertTrue(walk.getOffset() > 1.0E-5, describe(walk));
        }
    }

    /**
     * PistonMovingBlockEntity#moveEntityByPiston follows its Entity#move with Entity#applyEffectsFromBlocks, which sets
     * the web's multiplier again, so a shove during the idle tick leaves the walk slowed.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aPistonShoveOnAnIdleTickInAWebLeavesTheWalkSlowedFromRest(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f, () -> place(f, FEET_WEB, BlockIds.COBWEB.defaultState()), () -> shove(f), 1);
            f.input(FORWARD);
            PredictionResult slowed = null;
            for (int tick = 1; tick <= 3; tick++) {
                slowed = f.tick(IN_WEB.add(0, 0, WALK * 0.25 * tick), true);
                assertTrue(slowed.getOffset() <= 1.0E-5, describe(slowed));
            }
            assertTrue(exact(slowed), describe(slowed));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aPistonShoveOnAnIdleTickInAWebLeavesNoFullSpeedWalk(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f, () -> place(f, FEET_WEB, BlockIds.COBWEB.defaultState()), () -> shove(f), 1);
            f.input(FORWARD);
            double friction = (double) (0.6F * 0.91F);
            double z = 0;
            double velocity = 0;
            PredictionResult walk = null;
            for (int tick = 1; tick <= 3; tick++) {
                velocity = velocity * friction + WALK;
                z += velocity;
                walk = f.tick(IN_WEB.add(0, 0, z), true);
                assertTrue(walk.getOffset() > 1.0E-5, describe(walk));
            }
            assertFalse(walk.isExempt(), describe(walk));
        }
    }

    /** Entity#applyEffectsFromBlocks reads the ClientLevel, where a web the server never received sticks the client. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void idleTicksAfterAFlightStopInAWebOnlyTheClientHoldsLeaveTheWalkSlowedFromRest(ClientVersion version)
            throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f, () -> holdClientOnly(f, BlockIds.COBWEB.defaultState()), () -> {}, 3);
            f.input(FORWARD);
            PredictionResult slowed = f.tick(IN_WEB.add(0, 0, WALK * 0.25), true);
            assertTrue(exact(slowed), describe(slowed));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void idleTicksAfterAFlightStopInAWebOnlyTheClientHoldsLeaveNoFullSpeedWalk(ClientVersion version)
            throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f, () -> holdClientOnly(f, BlockIds.COBWEB.defaultState()), () -> {}, 3);
            f.input(FORWARD);
            PredictionResult walk = f.tick(IN_WEB.add(0, 0, WALK), true);
            assertTrue(walk.getOffset() > 1.0E-5, describe(walk));
        }
    }

    /** A web the client broke without the server's answer holds the client nowhere, so its walk is not slowed. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void idleTicksAfterAFlightStopWhereOnlyTheServerHoldsAWebLeaveTheFullSpeedWalk(ClientVersion version)
            throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f, () -> {
                place(f, FEET_WEB, BlockIds.COBWEB.defaultState());
                holdClientOnly(f, BlockIds.AIR.defaultState());
            }, () -> {}, 3);
            f.input(FORWARD);
            PredictionResult walk = f.tick(IN_WEB.add(0, 0, WALK), true);
            assertTrue(exact(walk), describe(walk));
        }
    }

    /** A full-speed walk from rest in a direction no key combination gives still flags Angle. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void anOffAngleWalkWhereOnlyTheServerHoldsAWebFlagsAngle(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            landFromFlightAndIdle(f, () -> {
                place(f, FEET_WEB, BlockIds.COBWEB.defaultState());
                holdClientOnly(f, BlockIds.AIR.defaultState());
            }, () -> {}, 3);
            f.input(FORWARD);
            double angle = Math.toRadians(20);
            Vec3 skewed = new Vec3(WALK * Math.sin(angle), 0, WALK * Math.cos(angle));
            PredictionResult turned = f.tick(IN_WEB.add(skewed), true);
            assertTrue(turned.hasFlag(Angle.class), describe(turned));
        }
    }

    /** The diagonal walk's input, before the web's multiplier. */
    private static Vec3 diagonal(JavaTickFixture f) {
        return ClientMoveInput.of(f, FORWARD_LEFT, 1.0F, 0.1F, f.player.xRot);
    }

    /** Stands in the web, flies above the floor, lands with the flight stop, then idles without a position. */
    private static void landFromFlightAndIdle(JavaTickFixture f) {
        landFromFlightAndIdle(f, FEET_WEB);
    }

    private static void landFromFlightAndIdle(JavaTickFixture f, BlockPos web) {
        landFromFlightAndIdle(f, () -> place(f, web, BlockIds.COBWEB.defaultState()), () -> {}, 3);
    }

    /**
     * {@code world} builds the blocks before the stand; {@code landed} runs after the landing, before {@code idle} ticks
     * without a position.
     */
    private static void landFromFlightAndIdle(JavaTickFixture f, Runnable world, Runnable landed, int idle) {
        world.run();
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.input(NONE);
        PredictionResult stood = f.tick(IN_WEB, true);
        assertTrue(exact(stood), describe(stood));
        grantFlight(f);
        f.tick(IN_WEB.add(0, HOVER, 0), false);
        f.abilities(false);
        f.tick(IN_WEB, true);
        assertFalse(f.player.isFlying, "the landing did not stop flight");
        landed.run();
        for (int tick = 0; tick < idle; tick++) f.tickEnd();
    }

    private static void place(JavaTickFixture f, BlockPos pos, int state) {
        f.player.compensatedWorld.updateBlock(pos, state);
    }

    /** The client's own write of {@code state} at the feet block, from a use the server never receives. */
    private static void holdClientOnly(JavaTickFixture f, int state) {
        f.player.compensatedWorld.holdClientOnly(FEET_WEB, state, 1);
    }

    /** A sticky piston extends north and shoves a slime block into the torso block of a player standing in it. */
    private static void shove(JavaTickFixture f) {
        BlockPos piston = new BlockPos(0, FLOOR_Y + 1, 2);
        int stickyPiston = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "north");
        place(f, piston, stickyPiston);
        place(f, new BlockPos(0, FLOOR_Y + 1, 1), REGISTRY.block("minecraft:slime_block").defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        JavaPistonSlimeLaunchTest.blockEvent(f, piston, 0, 2, stickyPiston);
    }

    private static void grantFlight(JavaTickFixture f) {
        var packet = new ClientboundPlayerAbilities(false, true, true, false, 0.05F, 0.1F);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_ABILITIES, packet, false);
        f.player.checkManager.getListener(PacketPlayerAbilities.class).onPlayerAbilities(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.isFlying, "the abilities did not apply");
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(IN_WEB, Vec3.ZERO);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(IN_WEB, Vec3.ZERO));
        return f;
    }
}
