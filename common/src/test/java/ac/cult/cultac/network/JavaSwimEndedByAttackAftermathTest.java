package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The ticks after an attack whose damping proves that a moving swimmer left the swim. The client then stands with the
 * damped velocity, and what the next Entity#updateSwimming and LocalPlayer#aiStep make of it follows from its eye, the
 * server's shared flags and the sprint it announces.
 */
class JavaSwimEndedByAttackAftermathTest {
    private static final ServerboundPlayerInput SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    // LivingEntity#travelInWater's slowdown with the sprint flag and without it.
    private static final double SPRINTING = 0.9F;
    private static final double WALKING = 0.8F;
    /** The look of the ticks after the attack: Player#travel pulls a swimmer toward it by 0.06 of the difference. */
    private static final float PITCH = 10.0F;

    private static final double LOOK_Y = -Math.sin(Math.toRadians(PITCH));
    private static final byte SPRINT_AND_SWIM = 0x18;

    private Vec3 position;
    private Vec3 velocity;

    /**
     * The standing eye is over the surface. The older, swimming one was under it, so the client swims again at once, and
     * keeps the swim although the eye it has sampled since is dry.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theSwimResumesWithTheStandingEyeOutOfTheWater(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            swim(f, FLOOR_Y + 1.6);
            drain(f, FLOOR_Y + 3);
            step(f, SPRINTING, 0);
            leaveTheSwim(f);
            for (int tick = 0; tick < 3; tick++) {
                step(f, SPRINTING, pulled());
                assertEquals(List.of((double) Pose.SWIMMING.eyeHeight), f.player.getPossibleEyeHeights());
            }
        }
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            swim(f, FLOOR_Y + 1.6);
            drain(f, FLOOR_Y + 3);
            step(f, SPRINTING, 0);
            leaveTheSwim(f);
            assertMisses(f, 0);
        }
    }

    /**
     * The server's shared flags reach the client between the attack tick and the next. Flags without the sprint keep it
     * out of the swim for that tick, whose aiStep sprints again under water unannounced; those of a sprinting swimmer
     * put it back at once.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theServersSharedFlagsDecideTheNextSwim(ClientVersion version) throws Exception {
        for (byte flags : new byte[] {0, SPRINT_AND_SWIM}) {
            boolean swims = flags != 0;
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                swim(f, FLOOR_Y + 1);
                leaveTheSwim(f);
                sharedFlags(f, flags);
                step(f, SPRINTING, swims ? pulled() : 0);
                assertEquals(swims, f.player.swimState.swimming(), "flags " + flags);
                step(f, SPRINTING, pulled());
                assertTrue(f.player.swimState.swimming(), "flags " + flags);
            }
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                swim(f, FLOOR_Y + 1);
                leaveTheSwim(f);
                sharedFlags(f, flags);
                assertMisses(f, swims ? 0 : pulled());
            }
        }
    }

    /**
     * At the surface even the swimming eye is dry, so LocalPlayer#aiStep cannot sprint again and the client announces
     * the stop in the attack tick. It stays out of the swim, with a walker's slowdown and water's slow fall.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aStoppedSprintAtTheSurfaceStaysOutOfTheSwim(ClientVersion version) throws Exception {
        for (boolean swims : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                swim(f, FLOOR_Y + 1.6);
                drain(f, FLOOR_Y + 2);
                step(f, SPRINTING, 0);
                f.command(PlayerCommandAction.STOP_SPRINTING);
                leaveTheSwim(f, WALKING);
                if (swims) {
                    assertMisses(f, pulled());
                    continue;
                }
                double fall = 0;
                for (int tick = 0; tick < 3; tick++) {
                    // LivingEntity#getFluidFallingAdjustedMovement takes a sixteenth of the gravity.
                    fall = fall * 0.8F - 0.08 / 16.0;
                    step(f, WALKING, fall);
                    assertFalse(f.player.swimState.swimming(), "tick " + tick);
                    assertEquals(List.of((double) Pose.STANDING.eyeHeight), f.player.getPossibleEyeHeights());
                }
            }
        }
    }

    /** A sprint-swimmer six ticks from rest in deep water, looking level. */
    private void swim(JavaTickFixture f, double y) throws Exception {
        f.water(new BlockPos(-8, FLOOR_Y, -8), new BlockPos(8, FLOOR_Y + 3, 8));
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        position = new Vec3(0.5, y, 0.5);
        velocity = Vec3.ZERO;
        f.place(position, Vec3.ZERO);
        f.command(PlayerCommandAction.START_SPRINTING);
        f.input(SPRINT);
        for (int tick = 0; tick < 6; tick++) step(f, SPRINTING, 0);
        assertTrue(f.player.swimState.swimming());
    }

    /** Takes the water from {@code y} up away. */
    private static void drain(JavaTickFixture f, int y) {
        for (int x = -8; x <= 8; x++)
            for (int z = -8; z <= 8; z++)
                for (int at = y; at <= FLOOR_Y + 3; at++)
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, at, z), BlockIds.AIR.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private void leaveTheSwim(JavaTickFixture f) {
        leaveTheSwim(f, SPRINTING);
    }

    /** The attack and the tick it damps, which only a client out of the swim makes. */
    private void leaveTheSwim(JavaTickFixture f, double friction) {
        attack(f);
        velocity = new Vec3(velocity.x * 0.6, 0, velocity.z * 0.6);
        step(f, friction, 0);
        assertFalse(f.player.swimState.swimming());
        assertEquals(List.of((double) Pose.STANDING.eyeHeight), f.player.getPossibleEyeHeights());
        f.player.yRot = PITCH;
    }

    /** This tick's vertical move with a swimmer's pull; {@code velocity.y} is the last tick's move. */
    private double pulled() {
        double y = velocity.y * 0.8F;
        return y + (LOOK_Y - y) * 0.06;
    }

    /** One tick moved by {@code y}, exactly as the engine expects it; {@code friction} is what its travel leaves. */
    private void step(JavaTickFixture f, double friction, double y) {
        PredictionResult result = move(f, y);
        assertTrue(exact(result), describe(result));
        velocity = new Vec3(velocity.x * friction, y, velocity.z * friction);
    }

    /** The same tick moved by {@code y} instead is no vanilla client's. */
    private void assertMisses(JavaTickFixture f, double y) {
        PredictionResult result = move(f, y);
        assertTrue(result.hasEffectiveFlags(), describe(result));
    }

    private PredictionResult move(JavaTickFixture f, double y) {
        Vec3 input = ClientMoveInput.of(f, SPRINT, 1.0F, 0.02F, 0.0F);
        velocity = new Vec3(velocity.x + input.x, velocity.y, velocity.z + input.z);
        position = position.add(velocity.x, y, velocity.z);
        return f.tick(position, false);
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

    /** MultiPlayerGameMode#attack on a player the client may not hold yet: the reset is only possible. */
    private void attack(JavaTickFixture f) {
        Vec3 at = position.add(0.0, 0.0, 2.5);
        var add = new ClientboundAddEntity(99, "minecraft:player", new Vec3d(at.x, at.y, at.z), 0, 0, 0);
        var spawn = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
        f.player.packetEntityReplication.onAddEntity(spawn, f.player, add);
        spawn.tasksAfter().forEach(Runnable::run);
        var attack = new ServerboundInteract(99, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        new PacketPlayerAttack().onInteract(f.event(ServerboundPackets.INTERACT, attack), f.player, attack);
    }
}
