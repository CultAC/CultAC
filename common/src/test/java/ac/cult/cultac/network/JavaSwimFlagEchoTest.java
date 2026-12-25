package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A crouched client whose upper body reaches water one block over the floor gets its sprinting and swimming flags back
 * from the server. LocalPlayer#shouldStopSwimSprinting keeps a swimmer's sprint on the ground without a forward key, and
 * Player#updatePlayerPose then gives it the swimming box, which lies under the water: the next tick stops both.
 */
class JavaSwimFlagEchoTest {
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SHIFT_RIGHT =
            new ServerboundPlayerInput(false, false, false, true, false, true, true);
    /** Entity shared flags: crouching, sprinting, swimming. */
    private static final byte ECHO = 0x02 | 0x08 | 0x10;
    private static final BlockPos WATER = new BlockPos(0, FLOOR_Y + 1, 0);
    private static final double Z = 1.2;
    private static final double SWIM_INPUT = 0.98F * 0.02F;
    private static final double SNEAK_INPUT = 0.98F * 0.3F * 0.1F;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theEchoSwimsACrouchedClientTouchingWater(ClientVersion version) throws Exception {
        try (var f = crouched(version, true)) {
            echoedSprint(f, 0.0);
        }
    }

    /**
     * The water changes while the client swims, so the engine cannot tell whether the last tick kept the swim, with its
     * low box, or ended it into a crouch that reaches the water.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theEchoSwimsAClientWhoseSwimMayHaveEnded(ClientVersion version) throws Exception {
        try (var f = crouched(version, true)) {
            echoedSprint(f, openEnd(f, true) * GROUND_FRICTION);
        }
    }

    /** The swimming box lies under the water, so the tick after the echoed swim ends it and the sprint with it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aSprintKeptPastTheEchoedSwimFlags(ClientVersion version) throws Exception {
        try (var f = crouched(version, true)) {
            double speed = echoedSprint(f, openEnd(f, true) * GROUND_FRICTION);
            assertRejected(walk(f, speed * 0.9F + SNEAK_INPUT), "OmniSprint");
        }
    }

    /** Without a new flag from the server the client's next Entity#updateSwimming starts no swim from a wet crouch. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aSprintKeptPastTheOpenEndFlagsWithoutAnEcho(ClientVersion version) throws Exception {
        try (var f = crouched(version, true)) {
            double speed = openEnd(f, false);
            assertRejected(walk(f, speed * GROUND_FRICTION + SNEAK_INPUT), "OmniSprint");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theSameSprintAwayFromWaterStillFlags(ClientVersion version) throws Exception {
        try (var f = crouched(version, false)) {
            sharedFlags(f, ECHO);
            command(f, PlayerCommandAction.START_SPRINTING);
            assertRejected(walk(f, 0.098F * 1.3F), "OmniSprint");
        }
    }

    /** An echoed swim, then a tick beside water that has just changed; the speed of that tick. */
    private static double openEnd(JavaTickFixture f, boolean stops) throws Exception {
        double speed = echoedSprint(f, 0.0) * 0.9F + SNEAK_INPUT;
        f.player.compensatedWorld.updateBlock(
                WATER, DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "1"));
        if (stops) command(f, PlayerCommandAction.STOP_SPRINTING);
        PredictionResult end = walk(f, speed);
        assertTrue(end.getFlags().isEmpty(), "end " + describe(end));
        settle(f);
        return speed;
    }

    /** The recent water change passes, which the engine allows for in the tick after it. */
    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** The echo, then the swimmer's first tick with the sprint its client reports; the speed it moved with. */
    private static double echoedSprint(JavaTickFixture f, double carried) {
        sharedFlags(f, ECHO);
        command(f, PlayerCommandAction.START_SPRINTING);
        double speed = carried + SWIM_INPUT;
        PredictionResult swim = walk(f, speed);
        assertTrue(exact(swim), "swim " + describe(swim));
        return speed;
    }

    private static PredictionResult walk(JavaTickFixture f, double speed) {
        return f.tick(new Vec3(f.player.x - speed, FLOOR_Y, Z), true);
    }

    private static JavaTickFixture crouched(ClientVersion version, boolean water) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        if (water) f.water(WATER, WATER);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.place(new Vec3(0.5, FLOOR_Y, Z), Vec3.ZERO);
        f.input(SHIFT);
        for (int tick = 0; tick < 2; tick++) {
            PredictionResult still = f.tick(new Vec3(0.5, FLOOR_Y, Z), true);
            assertTrue(exact(still), "still " + describe(still));
        }
        f.input(SHIFT_RIGHT);
        return f;
    }

    private static void command(JavaTickFixture f, PlayerCommandAction action) {
        var command = new ServerboundPlayerCommand(f.player.entityID, action, 0);
        new PacketEntityAction().onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, command), f.player, command);
    }

    private static void sharedFlags(JavaTickFixture f, byte flags) {
        var packet = new EntityMetadata(
                f.player.entityID,
                List.of(new EntityMetadata.Entry(
                        WatchableIndexUtil.ENTITY_SHARED_FLAGS, flags, ByteBuffer.allocate(0))));
        var event = new PacketSendEvent<>(f.player.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        new PacketSelfMetadataListener().onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }
}
