package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketBlockAction;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A player at rest on an open shulker box facing up when it starts to close. Minecraft#tick runs
 * ClientLevel#tickEntities before Level#tickBlockEntities, so the tick that handles the close event travels against the
 * fully open lid and sends no position; the lid then sinks 0.05 a tick (ShulkerBoxBlockEntity#updateAnimation CLOSING),
 * and the player falls onto it each tick after.
 */
class JavaShulkerLidClosingIdleTickTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockPos BOX = new BlockPos(0, FLOOR_Y, 0);
    private static final double X = 0.699999988079;
    private static final double Z = 0.34871197504;
    private static final double OPEN_TOP = FLOOR_Y + 1.5;
    /** The lid's first two closing steps, as the client reported them. */
    private static final double[] SINK = {-0.050000011920928955, -0.050000011920928955};

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void theTickThatHandlesTheCloseStaysOnTheOpenLid(ClientVersion version) throws Exception {
        try (var f = onTheOpenLid(version)) {
            close(f);
            PredictionResult idle = idleTick(f);
            assertTrue(exact(idle), "close tick: " + describe(idle));
            double y = OPEN_TOP;
            for (int tick = 0; tick < SINK.length; tick++) {
                y += SINK[tick];
                PredictionResult result = f.tick(new Vec3(X, y, Z), true);
                assertTrue(exact(result), "sink " + tick + ": " + describe(result));
            }
        }
    }

    /** A client that holds its place on the lid a tick after the lid sank under it claims ground it left. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void holdingTheOpenHeightAfterTheLidSinksStillFlags(ClientVersion version) throws Exception {
        try (var f = onTheOpenLid(version)) {
            close(f);
            assertTrue(exact(idleTick(f)));
            assertRejected(idleTick(f), "GroundSpoof");
        }
    }

    /** The same hold, with the position reported. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_3"})
    void reportingTheOpenHeightAfterTheLidSinksStillFlags(ClientVersion version) throws Exception {
        try (var f = onTheOpenLid(version)) {
            close(f);
            assertTrue(exact(idleTick(f)));
            assertRejected(f.tick(new Vec3(X, OPEN_TOP, Z), true), "GroundSpoof");
        }
    }

    /** A box opened while the player stood beside it, then the player at rest on its fully open lid. */
    private static JavaTickFixture onTheOpenLid(ClientVersion version) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.compensatedWorld.updateBlock(BOX, boxState());
        for (int i = 0; i < 3; i++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(3.5, FLOOR_Y, 0.5), new Vec3(0, -0.0784000015258789, 0));
        f.input(NONE);
        blockEvent(f, 1);
        for (int tick = 0; tick < 12; tick++) f.tickEnd();
        f.place(new Vec3(X, OPEN_TOP, Z), new Vec3(0, -0.0784000015258789, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        PredictionResult rest = f.tick(new Vec3(X, OPEN_TOP, Z), true);
        assertTrue(exact(rest), "rest: " + describe(rest));
        for (int tick = 0; tick < 3; tick++) assertTrue(exact(idleTick(f)), "rest idle " + tick);
        return f;
    }

    private static void close(JavaTickFixture f) {
        blockEvent(f, 0);
    }

    private static PredictionResult idleTick(JavaTickFixture f) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertNotNull(result);
        assertTrue(result != before, "the idle tick committed no prediction");
        return result;
    }

    private static int boxState() {
        return REGISTRY.with(REGISTRY.block("minecraft:pink_shulker_box").defaultState(), "facing", "up");
    }

    /** ShulkerBoxBlockEntity#triggerEvent(1, openCount). */
    private static void blockEvent(JavaTickFixture f, int openCount) {
        int state = boxState();
        var packet = new ClientboundBlockEvent(BOX, 1, openCount, REGISTRY.blockIndex(state));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_EVENT, packet, false);
        new PacketBlockAction().onBlockEvent(event, f.player, packet);
        new PacketWorldReaderTwentySix().handleBlockEvent(f.player, event, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
