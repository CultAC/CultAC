package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.sprint.SprintI;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The eye a swim and a sprint start on. Through 26.3 Entity#updateSwimming and LocalPlayer#canStartSprinting read
 * LocalPlayer#isUnderWater, the eye the previous Entity#baseTick left; from 26.4 they read isEyeInFluid, the eye of the
 * baseTick they run in. LocalPlayer#isInShallowWater keeps isUnderWater in both.
 */
class JavaSwimStartVersionsTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput SNEAK =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final float YAW = 30.0F;
    private static final double SWIM = Pose.SWIMMING.eyeHeight;
    private static final double STAND = Pose.STANDING.eyeHeight;

    /**
     * A sprinter already in water whose eye sinks under the surface: the swim starts a tick after the eye went under
     * through 26.3, and in the tick that starts with it under from 26.4, where Player#travel pulls the swimmer at once.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aSwimStartsOnTheEyeItsVersionReads(ClientVersion version) throws Exception {
        boolean sameTick = version == ClientVersion.V_26_4;
        assertEquals(0.0D, sinkOffset(version, sameTick), 1.0E-9D);
        assertTrue(sinkOffset(version, !sameTick) > 0.003D);
    }

    /** The offset of the tick that starts with the eye newly under water, moved as a swimmer or not. */
    private static double sinkOffset(ClientVersion version, boolean swims) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            pool(f, FLOOR_Y + 2);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;

            // The standing eye starts under the surface block's 8/9 water and rises over it.
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.25, 0.5);
            f.place(position, new Vec3(0, 0.05, 0));
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
            position = position.add(input.x, 0.05, input.z);
            var rose = f.tick(position, false);
            assertEquals(0.0D, rose.getOffset(), 1.0E-9D, describe(rose));

            // LocalPlayer#isUnderWater still holds, so the sprint starts; the server's velocity sinks the eye again.
            f.pongThrough(f.velocity(new Vec3(0, -0.08, 0)));
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, 0.0F);
            Vec3 delta = new Vec3(input.x, -0.08, input.z);
            position = position.add(delta);
            var sank = f.tick(position, false);
            assertEquals(0.0D, sank.getOffset(), 1.0E-9D, describe(sank));

            // The sprinting 0.9F slowDown without fluid gravity, then Player#travel's level-look pull for a swimmer.
            Vec3 velocity = new Vec3(delta.x * 0.9F, delta.y * 0.8F, delta.z * 0.9F);
            double y = swims ? velocity.y + (0.0 - velocity.y) * 0.06 : velocity.y;
            // Out of the swim LocalPlayer#aiStep ends the sprint of a player in shallow water before the travel.
            if (!swims) f.command(PlayerCommandAction.STOP_SPRINTING);
            position = position.add(velocity.x + input.x, y, velocity.z + input.z);
            double offset = f.tick(position, false).getOffset();
            // LocalPlayer#aiStep's flight toggle reads the swim this tick's Entity#updateSwimming left.
            if (offset < 1.0E-9D) assertEquals(swims, f.player.packetStateData.swimmingPossible);
            return offset;
        }
    }

    /**
     * A crouching player in water whose eye was under the surface a tick ago and is over it now holds forward and
     * sprint. canStartSprinting lets a player moving slowly start only with its eye in water: the previous eye starts
     * the sprint through 26.3, and from 26.4 this tick's eye refuses it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aCrouchedSprintStartsOnTheEyeItsVersionReads(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            pool(f, FLOOR_Y + 1);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(at, Vec3.ZERO);
            f.input(SNEAK);
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult rest = f.tick(at, true);
                assertTrue(exact(rest), "tick " + tick + ": " + describe(rest));
            }
            assertEquals(Pose.CROUCHING, f.player.pose);

            // The water now ends under the crouching eye; the last Entity#baseTick sampled it in the deeper water.
            layer(f, FLOOR_Y + 1, BlockIds.AIR.defaultState());
            SprintI check = f.player.checkManager.getCheck(SprintI.class);
            check.setEnabled(true);
            check.reload();
            check.violations = 0;
            f.input(SNEAK_FORWARD_SPRINT);
            var start = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
            var event = f.event(ServerboundPackets.PLAYER_COMMAND, start);
            new PacketEntityAction().onPlayerCommand(event, f.player, start);
            boolean refused = version == ClientVersion.V_26_4;
            assertEquals(refused, event.isCancelled());
            assertEquals(refused ? 1 : 0, check.violations);
        }
    }

    /**
     * A sprint-swimmer just under the surface attacks a player it may not hold, so a client may have left the swim and
     * stood up with its eye over the water while LocalPlayer#isUnderWater still holds the swimming eye. Through 26.3 the
     * next Entity#updateSwimming swims that client again; from 26.4 it reads the standing eye and stays out for the
     * tick, its sprint kept by isInShallowWater's older eye, then ends the sprint it does not announce a stop for.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aClientOutOfTheSwimResumesOnTheEyeItsVersionReads(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.water(new BlockPos(-8, FLOOR_Y, -4), new BlockPos(8, FLOOR_Y + 3, 8));
            f.player.xRot = YAW;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.6, 0.5);
            f.place(position, Vec3.ZERO);
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            Vec3 input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, YAW);
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < 6; tick++) {
                Vec3 delta = velocity.add(input);
                position = position.add(delta.x, 0.0, delta.z);
                PredictionResult result = f.tick(position, false);
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
                velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            }
            assertTrue(f.player.swimState.swimming());

            // The water now ends between the swimming and the standing eye.
            for (int x = -8; x <= 8; x++)
                for (int z = -4; z <= 8; z++)
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + 3, z), BlockIds.AIR.defaultState());
            FluidPools.settle(f);
            for (int tick = 0; tick < 2; tick++) {
                Vec3 delta = velocity.add(input);
                position = position.add(delta.x, 0.0, delta.z);
                PredictionResult result = f.tick(position, false);
                assertTrue(exact(result), "surface tick " + tick + ": " + describe(result));
                velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            }

            attack(f, position);
            Vec3 delta = new Vec3(velocity.x * 0.6, 0.0, velocity.z * 0.6).add(input);
            position = position.add(delta.x, 0.0, delta.z);
            PredictionResult attacked = f.tick(position, false);
            assertTrue(exact(attacked), describe(attacked));
            assertEquals(List.of(SWIM, STAND), f.player.getPossibleEyeHeights());

            velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            delta = velocity.add(input);
            position = position.add(delta.x, 0.0, delta.z);
            PredictionResult next = f.tick(position, false);
            assertTrue(exact(next), describe(next));
            assertEquals(
                    version == ClientVersion.V_26_4 ? List.of(SWIM, STAND) : List.of(SWIM),
                    f.player.getPossibleEyeHeights());

            velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            delta = velocity.add(input);
            position = position.add(delta.x, 0.0, delta.z);
            PredictionResult last = f.tick(position, false);
            assertTrue(exact(last), describe(last));
            assertEquals(List.of(SWIM), f.player.getPossibleEyeHeights());
        }
    }

    /** Water filling x and z in -8..8 from the floor to {@code topY} inclusive. */
    private static void pool(JavaTickFixture f, int topY) {
        for (int y = FLOOR_Y; y <= topY; y++) layer(f, y, BlockIds.WATER.defaultState());
    }

    private static void layer(JavaTickFixture f, int y, int state) {
        for (int x = -8; x <= 8; x++)
            for (int z = -8; z <= 8; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
        FluidPools.settle(f);
    }

    private static void attack(JavaTickFixture f, Vec3 position) {
        Vec3 at = position.add(0.0, 0.0, 2.5);
        var add = new ClientboundAddEntity(99, "minecraft:player", new Vec3d(at.x, at.y, at.z), 0, 0, 0);
        var spawn =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
        f.player.packetEntityReplication.onAddEntity(spawn, f.player, add);
        spawn.tasksAfter().forEach(Runnable::run);
        var attack = new ServerboundInteract(99, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        new PacketPlayerAttack().onInteract(f.event(ServerboundPackets.INTERACT, attack), f.player, attack);
    }
}
