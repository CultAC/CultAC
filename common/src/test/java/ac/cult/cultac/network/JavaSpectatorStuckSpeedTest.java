package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.runner.TeleportGroundHold;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.events.packets.PacketPlayerAbilities;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerAbilities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerInfoUpdate;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySelf;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.PalettedSection;
import ac.cult.cultac.utils.math.CultMath;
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
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    /** Player#getFlyingSpeed's input for one key, not sprinting. */
    private static final double AIR_STEP = (double) 0.98F * 0.02F;

    private static final double GRAVITY = 0.08;
    private static final double DRAG = 0.98F;
    /** One tick of LivingEntity#travel's fall from rest. */
    private static final double FALL = -GRAVITY * DRAG;

    /** The same fall under a cobweb's vertical multiplier. */
    private static final double SLOWED_FALL = FALL * 0.05F;

    private static final double LAST_RISE = 0.24;
    /** A last spectator move whose carry LivingEntity#aiStep zeroes, so the first survival move is the zero vector. */
    private static final double HOVER_RISE = 0.004;
    private static final Vec3 IN_WEB = new Vec3(0.5, FLOOR_Y, 0.3);
    private static final Vec3 ROUND_START = new Vec3(0.5, FLOOR_Y + 14.5, 0.5);

    /** Back in survival where it hovered, the client rises by 0.05 of the last spectator move's carry, then falls. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theFirstSurvivalMoveIsSlowedByTheWeb(ClientVersion version) throws Exception {
        try (var f = spectated(version, true)) {
            survival(f);
            double carry = LAST_RISE * 0.6;
            Vec3 at = new Vec3(f.player.x, f.player.y + carry * 0.05F, f.player.z);
            f.tick(at, false);
            assertFallsFromRest(f, at);
        }
    }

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

    /** The multiplier spent by the zero move after a teleport out of the web stays spent through spectator mode. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aMultiplierSpentBeforeSpectatingStaysSpent(ClientVersion version) throws Exception {
        try (var f = standing(version, true)) {
            f.teleport(ROUND_START, new RelativeFlag(0));
            f.tick(ROUND_START, false);
            spectate(f, ROUND_START, LAST_RISE);
            survival(f);
            f.input(FORWARD);
            f.teleport(ROUND_START, new RelativeFlag(0));
            PredictionResult walked = f.tick(ROUND_START.add(0, 0, AIR_STEP), false);
            assertTrue(walked.getOffset() < 1.0E-5, JavaTickFixture.describe(walked));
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

    /**
     * AbstractClientPlayer#getPlayerInfo keeps the entry the client's first tick found: a spectator the server takes off
     * the list and lists again as a new entry stays one until a respawn makes a new LocalPlayer.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSpectatorTakenOffTheListStaysASpectatorUntilARespawn(ClientVersion version) throws Exception {
        try (var f = spectated(version, false)) {
            var entities = f.player.compensatedEntities;
            assertTrue(noPhysicsTick(f), "listed");
            entities.clientPlayerModes.remove(List.of(f.player.playerUUID));
            assertTrue(noPhysicsTick(f), "taken off");
            playerInfoMode(f, GameMode.SURVIVAL);
            assertTrue(noPhysicsTick(f), "listed again");
            entities.setSelf(new PacketEntitySelf(f.player, entities.playerEntity));
            assertFalse(noPhysicsTick(f), "after the respawn");
        }
    }

    /** The mode of the entry the client holds changes with the list's while that entry is listed. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aListedSpectatorFollowsItsEntrysMode(ClientVersion version) throws Exception {
        try (var f = spectated(version, false)) {
            assertTrue(noPhysicsTick(f), "spectator");
            playerInfoMode(f, GameMode.SURVIVAL);
            assertFalse(noPhysicsTick(f), "survival");
            playerInfoMode(f, GameMode.SPECTATOR);
            assertTrue(noPhysicsTick(f), "spectator again");
        }
    }

    private static boolean noPhysicsTick(JavaTickFixture f) throws Exception {
        PredictionResult hover = f.tick(new Vec3(f.player.x, f.player.y, f.player.z), false);
        return hover.getSimulationContext().isNoPhysics();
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

    /** Without a teleport the zero survival move spends the multiplier and no later tick may be slowed. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSlowedFallAfterAZeroMoveWithoutATeleportFlags(ClientVersion version) throws Exception {
        assertOnlyTheFullFallIsClean(
                () -> standing(version, true),
                f -> {
                    spectate(f, IN_WEB, HOVER_RISE);
                    survival(f);
                    Vec3 at = new Vec3(f.player.x, f.player.y, f.player.z);
                    f.tick(at, false);
                    // The offset shows that the engine followed the client.
                    for (double velocity : new double[] {FALL, (FALL - GRAVITY) * DRAG}) {
                        at = at.add(0, velocity, 0);
                        PredictionResult fallen = f.tick(at, false);
                        assertTrue(fallen.getOffset() < 1.0E-5, JavaTickFixture.describe(fallen));
                    }
                    return at;
                },
                ((FALL - GRAVITY) * DRAG - GRAVITY) * DRAG);
    }

    /** A correction's accept tick is judged as any other, so its zero move spends the multiplier. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSlowedFallAfterACorrectionFlags(ClientVersion version) throws Exception {
        assertOnlyTheFullFallIsClean(
                () -> spectated(version, true),
                f -> {
                    survival(f);
                    f.player.getSetbackTeleportUtil()
                            .javaTeleports()
                            .addSentCorrection(
                                    ROUND_START,
                                    Vec3.ZERO,
                                    f.player.sendTrailingTransaction(),
                                    new RelativeFlag(0),
                                    1000,
                                    false);
                    acceptPending(f);
                    f.tick(ROUND_START, false);
                    return ROUND_START;
                },
                FALL);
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

    /** The two falls after a teleport back: the full one, and the scaled one of a client that skips a zero move. */
    @ParameterizedTest
    @MethodSource("versionsAndBlocks")
    void theFallAfterATeleportIsFullOrScaledByTheBlock(ClientVersion version, StuckBlock block) throws Exception {
        try (var f = block.spectated(version)) {
            assertFallsFromRest(f, zeroMoveAtTheRoundStart(f));
        }
        try (var f = block.spectated(version)) {
            Vec3 at = zeroMoveAtTheRoundStart(f).add(0, FALL * block.vertical, 0);
            PredictionResult scaled = f.tick(at, false);
            assertTrue(JavaTickFixture.exact(scaled), JavaTickFixture.describe(scaled));
            assertFallsFromRest(f, at);
        }
    }

    private enum WebArrives {
        AS_A_BLOCK,
        IN_A_COLUMN
    }

    /** Entity#isAffectedByBlocks is false with noPhysics, so a web arriving around a spectator sets none. */
    @ParameterizedTest
    @MethodSource("versionsAndWebs")
    void aWebArrivingAroundASpectatorSlowsNothing(ClientVersion version, WebArrives arrives) throws Exception {
        assertOnlyTheFullFallIsClean(
                () -> standing(version, false),
                f -> {
                    spectate(f, IN_WEB, LAST_RISE);
                    gameMode(f, GameMode.SURVIVAL);
                    abilities(f, false);
                    Vec3 at = new Vec3(f.player.x, f.player.y, f.player.z);
                    double velocity = LAST_RISE * 0.6;
                    // The offset shows that the engine followed the client.
                    for (int tick = 0; tick < 3; tick++) {
                        at = at.add(0, velocity, 0);
                        f.tick(at, false);
                        velocity = (velocity - GRAVITY) * DRAG;
                    }
                    BlockPos web = new BlockPos(0, CultMath.floor(at.y), 0);
                    int proof = f.player.lastTransactionReceived.get();
                    if (arrives == WebArrives.IN_A_COLUMN) proof = columnWithWeb(f, web);
                    else web(f, web);
                    at = at.add(0, velocity, 0);
                    PredictionResult fallen = f.tick(at, false);
                    assertTrue(JavaTickFixture.exact(fallen), JavaTickFixture.describe(fallen));
                    f.pongThrough(proof);
                    playerInfoMode(f, GameMode.SURVIVAL);
                    return at;
                },
                fallAfter(LAST_RISE * 0.6, 4),
                1);
    }

    /** The velocity {@code ticks} ticks of LivingEntity#travel's fall after {@code velocity}. */
    private static double fallAfter(double velocity, int ticks) {
        for (int tick = 0; tick < ticks; tick++) velocity = (velocity - GRAVITY) * DRAG;
        return velocity;
    }

    private static Stream<Arguments> versionsAndWebs() {
        return Stream.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)
                .flatMap(version -> Stream.of(WebArrives.values()).map(web -> Arguments.of(version, web)));
    }

    /** The column at the origin, empty but for a cobweb at {@code at}, sent and not yet handled. Returns its proof. */
    private static int columnWithWeb(JavaTickFixture f, BlockPos at) {
        CompensatedWorld world = f.player.compensatedWorld;
        PalettedSection states = PalettedSection.blocks();
        states.getAndSet(CachedChunk.index(at.getX(), at.getY() & 15, at.getZ()), BlockIds.COBWEB.defaultState());
        CachedSection[] sections = new CachedSection[16];
        sections[(at.getY() - world.getMinHeight()) >> 4] = CachedSection.received(states, 1, 0);
        int proof = f.player.sendTrailingTransaction();
        world.addToCache(new CachedChunk(sections, proof), "minecraft:overworld", proof, 0, 0);
        return proof;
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

    /** ClientPacketListener#handleMovePlayer answers each pending teleport, in order, with the position it took. */
    private static void acceptPending(JavaTickFixture f) {
        TeleportData pending;
        while ((pending = f.player.getSetbackTeleportUtil().pendingTeleports.peek()) != null) {
            f.pongThrough(pending.getTransaction());
            Vec3 at = pending.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    pending.getTeleportId(),
                    new Vec3d(at.x, at.y, at.z),
                    pending.getFinalYaw(),
                    pending.getFinalPitch());
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
            assertTrue(f.player.getSetbackTeleportUtil().pendingTeleports.peek() != pending, "not accepted: " + at);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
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

    private static void web(JavaTickFixture f, BlockPos at) {
        f.player.compensatedWorld.updateBlock(at, BlockIds.COBWEB.defaultState());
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
    static void playerInfoMode(JavaTickFixture f, GameMode mode) {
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
