package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.runner.TeleportGroundHold;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.events.packets.PacketPlayerAbilities;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerAbilities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerInfoUpdate;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.math.Vec3;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Entity#move returns from its noPhysics branch before it reads Entity#stuckSpeedMultiplier, and
 * Entity#isAffectedByBlocks is false with noPhysics. A client that turns spectator in a cobweb therefore holds its
 * multiplier through every spectator move and spends it on its first survival Entity#move, a zero move included.
 */
class JavaSpectatorStuckSpeedTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    private static final double GRAVITY = 0.08;
    private static final double DRAG = 0.98F;
    /** One tick of LivingEntity#travel's fall from rest. */
    private static final double FALL = -GRAVITY * DRAG;

    /** The same fall under a cobweb's vertical multiplier. */
    private static final double SLOWED_FALL = FALL * 0.05F;

    private static final double LAST_RISE = 0.24;
    private static final Vec3 IN_WEB = new Vec3(0.5, FLOOR_Y, 0.3);
    private static final Vec3 ROUND_START = new Vec3(0.5, FLOOR_Y + 14.5, 0.5);

    /** The accept tick's move is the zero vector, which spends the multiplier: the client then falls in full. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aZeroMoveAfterTheTeleportBackSpendsTheMultiplier(ClientVersion version) throws Exception {
        try (var f = spectated(version, true)) {
            survival(f);
            f.teleport(ROUND_START, new RelativeFlag(0));
            f.tick(ROUND_START, false);
            assertFallsFromRest(f, ROUND_START);
        }
    }

    /**
     * A client that skips a zero Entity#move after a teleport still holds the multiplier on the next tick and spends it
     * there. {@link TeleportGroundHold} accepts that one late tick.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aClientSkippingTheZeroMoveSpendsTheMultiplierOneTickLate(ClientVersion version) throws Exception {
        try (var f = spectated(version, true)) {
            assertFallsFromRest(f, slowedFirstFall(f));
        }
    }

    /** The first slowed fall clears the multiplier, so a second one is no late tick. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSecondSlowedFallFlags(ClientVersion version) throws Exception {
        assertOnlyTheFullFallIsClean(
                () -> spectated(version, true), JavaSpectatorStuckSpeedTest::slowedFirstFall, FALL);
    }

    /** Only the tick after the accept tick can be late: a full first fall shows the multiplier is spent. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSlowedFallTwoTicksAfterTheTeleportFlags(ClientVersion version) throws Exception {
        assertOnlyTheFullFallIsClean(
                () -> spectated(version, true),
                f -> {
                    Vec3 at = zeroMoveAtTheRoundStart(f).add(0, FALL, 0);
                    f.tick(at, false);
                    return at;
                },
                (FALL - GRAVITY) * DRAG);
    }

    /** A first fall of 0.05 of the usual one without a web before the spectator mode flags. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSlowedFallWithoutAWebFlags(ClientVersion version) throws Exception {
        assertOnlyTheFullFallIsClean(
                () -> spectated(version, false), JavaSpectatorStuckSpeedTest::zeroMoveAtTheRoundStart, FALL);
    }

    /** The other blocks that call Entity#makeStuckInBlock, with their vertical multiplier. */
    private enum StuckBlock {
        COBWEB_UNDER_WEAVING(BlockIds.COBWEB.defaultState(), 0.25),
        SWEET_BERRY_BUSH(BlockIds.SWEET_BERRY_BUSH.defaultState(), 0.75),
        POWDER_SNOW(BlockIds.POWDER_SNOW.defaultState(), 1.5);

        private final int state;
        private final double vertical;

        StuckBlock(int state, double vertical) {
            this.state = state;
            this.vertical = vertical;
        }

        private JavaTickFixture spectated(ClientVersion version) throws Exception {
            var f = standing(version, this.state, this == COBWEB_UNDER_WEAVING);
            spectate(f, IN_WEB, LAST_RISE);
            return f;
        }
    }

    private static Stream<Arguments> versionsAndBlocks() {
        return Stream.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)
                .flatMap(version -> Stream.of(StuckBlock.values()).map(block -> Arguments.of(version, block)));
    }

    /** Back in survival where it hovered, the client moves by the block's multiplier once, then falls from rest. */
    @ParameterizedTest
    @MethodSource("versionsAndBlocks")
    void theFirstSurvivalMoveIsScaledByTheBlock(ClientVersion version, StuckBlock block) throws Exception {
        try (var f = block.spectated(version)) {
            survival(f);
            Vec3 at = new Vec3(f.player.x, f.player.y + LAST_RISE * 0.6 * block.vertical, f.player.z);
            f.tick(at, false);
            assertFallsFromRest(f, at);
        }
    }

    /** Survival, the teleport to the round's start and its zero move. */
    private static Vec3 zeroMoveAtTheRoundStart(JavaTickFixture f) {
        survival(f);
        f.teleport(ROUND_START, new RelativeFlag(0));
        f.tick(ROUND_START, false);
        return ROUND_START;
    }

    /** {@link #zeroMoveAtTheRoundStart} and a first fall of 0.05 of the usual one. */
    private static Vec3 slowedFirstFall(JavaTickFixture f) {
        Vec3 at = zeroMoveAtTheRoundStart(f).add(0, SLOWED_FALL, 0);
        f.tick(at, false);
        return at;
    }

    private interface Client {
        JavaTickFixture join() throws Exception;
    }

    private interface Before {
        Vec3 moveTo(JavaTickFixture f);
    }

    /**
     * After {@code before} the client falls by {@code full} in its next tick. Taking 0.05 of it flags in that tick, and
     * the full fall is exact there and in the ticks after it.
     */
    private static void assertOnlyTheFullFallIsClean(Client client, Before before, double full) throws Exception {
        assertOnlyTheFullFallIsClean(client, before, full, 5);
    }

    private static void assertOnlyTheFullFallIsClean(Client client, Before before, double full, int ticks)
            throws Exception {
        try (var f = client.join()) {
            PredictionResult slowed = f.tick(before.moveTo(f).add(0, full * 0.05F, 0), false);
            assertTrue(slowed.hasEffectiveFlags(), "slowed " + JavaTickFixture.describe(slowed));
        }
        try (var f = client.join()) {
            Vec3 at = before.moveTo(f);
            double velocity = full;
            for (int tick = 0; tick < ticks; tick++) {
                at = at.add(0, velocity, 0);
                PredictionResult fallen = f.tick(at, false);
                assertTrue(JavaTickFixture.exact(fallen), "full " + tick + " " + JavaTickFixture.describe(fallen));
                velocity = (velocity - GRAVITY) * DRAG;
            }
        }
    }

    /** The offset shows that the engine followed the client. */
    private static void assertFallsFromRest(JavaTickFixture f, Vec3 at) {
        double velocity = FALL;
        boolean followed = true;
        StringBuilder ticks = new StringBuilder();
        for (int tick = 0; tick < 5; tick++) {
            at = at.add(0, velocity, 0);
            PredictionResult result = f.tick(at, false);
            followed &= result.getOffset() < 1.0E-5 && !result.hasEffectiveFlags();
            ticks.append("tick ").append(tick).append(' ').append(JavaTickFixture.describe(result)).append("; ");
            velocity = (velocity - GRAVITY) * DRAG;
        }
        assertTrue(followed, ticks.toString());
    }

    /** Stands (in a web or not), then flies up as a spectator. */
    private static JavaTickFixture spectated(ClientVersion version, boolean web) throws Exception {
        var f = standing(version, web);
        spectate(f, IN_WEB, LAST_RISE);
        return f;
    }

    private static JavaTickFixture standing(ClientVersion version, boolean web) throws Exception {
        return standing(version, web ? BlockIds.COBWEB.defaultState() : BlockIds.AIR.defaultState(), false);
    }

    private static JavaTickFixture standing(ClientVersion version, int inside, boolean weaving) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.nettyScheduler.removeScheduler();
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(IN_WEB, Vec3.ZERO);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(IN_WEB, Vec3.ZERO));
        if (weaving) f.player.compensatedEntities.getSelf().addPotionEffect(MovementEffect.WEAVING, 0);
        if (inside != BlockIds.AIR.defaultState()) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), inside);
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        }
        f.input(NONE);
        PredictionResult stood = f.tick(IN_WEB, true);
        assertTrue(JavaTickFixture.exact(stood), JavaTickFixture.describe(stood));
        return f;
    }

    private static void spectate(JavaTickFixture f, Vec3 at, double lastRise) {
        playerInfoMode(f, GameMode.SPECTATOR);
        gameMode(f, GameMode.SPECTATOR);
        abilities(f, true);
        for (double rise : new double[] {0.4, 0.4, 0.4, 0.4, 0.4, 0.4, 0.4, 0.4, 0.4, lastRise}) {
            at = at.add(0, rise, 0);
            PredictionResult flown = f.tick(at, false);
            assertTrue(flown.isExempt(), JavaTickFixture.describe(flown));
        }
    }

    private static void survival(JavaTickFixture f) {
        playerInfoMode(f, GameMode.SURVIVAL);
        gameMode(f, GameMode.SURVIVAL);
        abilities(f, false);
    }

    /** ClientboundPlayerInfoUpdate ADD_PLAYER and UPDATE_GAME_MODE for the local player. */
    private static void playerInfoMode(JavaTickFixture f, GameMode mode) {
        var info = new ClientboundPlayerInfoUpdate(
                EnumSet.of(
                        ClientboundPlayerInfoUpdate.Action.ADD_PLAYER,
                        ClientboundPlayerInfoUpdate.Action.UPDATE_GAME_MODE),
                List.of(new ClientboundPlayerInfoUpdate.Entry(f.player.playerUUID, mode, Map.of())));
        var entities = f.player.compensatedEntities;
        entities.clientPlayerModes.update(info, Set.of(f.player.playerUUID), entities.entityMap.values());
    }

    private static void gameMode(JavaTickFixture f, GameMode mode) {
        var packet = new ClientboundGameEvent(GameEventType.CHANGE_GAME_MODE, mode == GameMode.SPECTATOR ? 3 : 0);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.GAME_EVENT, packet, false);
        f.player.checkManager.getListener(PacketChangeGameState.class).onGameEvent(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void abilities(JavaTickFixture f, boolean flying) {
        var packet = new ClientboundPlayerAbilities(false, flying, flying, false, 0.05F, 0.1F);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_ABILITIES, packet, false);
        f.player.checkManager.getListener(PacketPlayerAbilities.class).onPlayerAbilities(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
