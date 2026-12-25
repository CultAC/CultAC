package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Player#causeExtraKnockback damps a swimmer's velocity by 0.6 and clears its sprint flag in Minecraft#handleKeybinds.
 * Entity#updateSwimming then ends the swim before the tick's travel, so a held shift crouches and slows the input, and
 * Player#updatePlayerPose stands or crouches the player at the tick's end, whose taller box the next Entity#baseTick
 * samples the current in. LocalPlayer#aiStep sprints again under water without announcing anything.
 */
class JavaSwimEndedByAttackTravelTest {
    private static final double INPUT = 0.02F * 0.98F;
    private static final double SNEAKING = 0.3F;
    // LivingEntity#travelInWater's slowdown for a sprinting player.
    private static final double FRICTION = 0.9F;
    private static final double DAMPING = 0.6D;
    private static final int TARGET = 99;
    private static final int SWIM_TICKS = 4;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSneakingSwimmerCrouchesInTheAttackTick(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Swimmer s = swim(f, true);
            attack(f);
            PredictionResult attacked = s.move(0, s.velocity * DAMPING + INPUT * SNEAKING);
            assertTrue(exact(attacked), "attack tick: " + describe(attacked));
            assertEquals(Pose.CROUCHING, f.player.pose);

            PredictionResult next = s.move(0, s.velocity + INPUT);
            assertTrue(exact(next), "swimming again: " + describe(next));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theTickAfterTheAttackSamplesTheCurrentInTheStandingBox(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Swimmer s = swim(f, false);
            attack(f);
            // Neither gravity nor a swimmer's look moves it down: Entity#move meets no floor.
            PredictionResult attacked = s.move(0, s.velocity * DAMPING + INPUT, false);
            assertTrue(exact(attacked), "attack tick: " + describe(attacked));
            assertEquals(Pose.STANDING, f.player.pose);

            // Of the two cells the box touches, the still one at the feet halves the upper one's 0.014 flow.
            PredictionResult next = s.move(0.007D, s.velocity + INPUT);
            assertTrue(exact(next), "after the attack: " + describe(next));
        }
    }

    /** The undamped swimmer is one the attack did not reset: it keeps the swim and its box. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void anUndampedSwimmerKeepsTheSwim(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Swimmer s = swim(f, true);
            attack(f);
            PredictionResult attacked = s.move(0, s.velocity + INPUT);
            assertTrue(exact(attacked), "attack tick: " + describe(attacked));
            assertEquals(Pose.SWIMMING, f.player.pose);
            PredictionResult next = s.move(0, s.velocity + INPUT);
            assertTrue(exact(next), "after the attack: " + describe(next));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aMoveOfNeitherClientFlags(ClientVersion version) throws Exception {
        for (double input : new double[] {INPUT * 0.6D, INPUT * 1.5D}) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                Swimmer s = swim(f, true);
                attack(f);
                PredictionResult result = s.move(0, s.velocity * DAMPING + input);
                assertTrue(result.hasEffectiveFlags(), input + ": " + describe(result));
            }
        }
    }

    /** No attack: a crouched input or a standing box's current is not a swimmer's. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aSwimmerThatDidNotAttackMovesNoneOfIt(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Swimmer s = swim(f, true);
            PredictionResult result = s.move(0, s.velocity + INPUT * SNEAKING);
            assertTrue(result.hasEffectiveFlags(), describe(result));
        }
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Swimmer s = swim(f, false);
            PredictionResult result = s.move(0.007D, s.velocity + INPUT);
            assertTrue(result.hasEffectiveFlags(), describe(result));
        }
    }

    /** A swimmer on the floor of a two deep pool heading south, whose upper water flows east. */
    private static final class Swimmer {
        private final JavaTickFixture f;
        private Vec3 position = new Vec3(0.5, FLOOR_Y, 0.31);
        /** The velocity the next tick starts with. */
        private double velocity;

        private Swimmer(JavaTickFixture f) {
            this.f = f;
        }

        private PredictionResult move(double x, double z) {
            return move(x, z, true);
        }

        private PredictionResult move(double x, double z, boolean onGround) {
            position = position.add(x, 0, z);
            velocity = z * FRICTION;
            return f.tick(position, onGround);
        }
    }

    private static Swimmer swim(JavaTickFixture f, boolean sneaking) throws Exception {
        var world = f.player.compensatedWorld;
        var registry = DataTables.defaults().registry();
        int source = registry.block("minecraft:water").defaultState();
        f.water(new BlockPos(-3, FLOOR_Y, -3), new BlockPos(3, FLOOR_Y, 3));
        if (sneaking) f.water(new BlockPos(-3, FLOOR_Y + 1, -3), new BlockPos(3, FLOOR_Y + 1, 3));
        else
            for (int x = -2; x <= 2; x++)
                for (int z = -2; z <= 2; z++)
                    world.updateBlock(
                            new BlockPos(x, FLOOR_Y + 1, z), registry.with(source, "level", Integer.toString(x + 3)));
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff();
        var attributes = new ClientboundUpdateAttributes(
                f.player.entityID, List.of(new AttributeSnapshot("minecraft:attack_knockback", 1.0, List.of())));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, attributes, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, attributes);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0.0F;
        f.player.yRot = 5.0F;

        var s = new Swimmer(f);
        // A player whose spawn the client never answers, so an attack on it is only possible.
        var add = new ClientboundAddEntity(
                TARGET, "minecraft:player", new Vec3d(s.position.x, FLOOR_Y, s.position.z + 3), 0, 0, 0);
        var spawn =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
        f.player.packetEntityReplication.onAddEntity(spawn, f.player, add);
        spawn.tasksAfter().forEach(Runnable::run);

        f.player.pose = Pose.SWIMMING;
        f.place(s.position, Vec3.ZERO);
        f.player.swimState.onClientTick(true);
        f.player.isSprinting = true;
        f.player.sprintState.onClientTick(true);
        f.player.sprintState.onClientTickEnd();
        f.input(new ServerboundPlayerInput(true, false, false, false, false, sneaking, true));
        for (int tick = 0; tick < SWIM_TICKS; tick++) {
            PredictionResult result = s.move(0, s.velocity + INPUT);
            assertTrue(exact(result), "swimming, tick " + tick + ": " + describe(result));
            assertEquals(Pose.SWIMMING, f.player.pose);
        }
        return s;
    }

    /** MultiPlayerGameMode#attack on a player the client may not hold yet: the damping is only possible. */
    private static void attack(JavaTickFixture f) {
        var attack = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        new PacketPlayerAttack().onInteract(f.event(ServerboundPackets.INTERACT, attack), f.player, attack);
    }
}
