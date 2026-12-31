package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PistonInterpolatingPlayerTest {
    private static final int TARGET = 100;
    private static final BlockPos BASE = new BlockPos(-1, FLOOR_Y + 1, 2);
    private static final double RADIUS = 0.6F / 2;
    private static final double FIRST = 0.5 + 0.01 + RADIUS;

    /** The first step into the head's row precedes the sweep. The next packet starts a path, not a step. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void pickAfterTheShove(ClientVersion version) throws Exception {
        attack(version, FIRST, 0);
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void beyondTheShovedFaceStillMisses(ClientVersion version) throws Exception {
        attack(version, FIRST + RADIUS + 0.04, 1);
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void theOldPositionIsNoLongerPickable(ClientVersion version) throws Exception {
        attack(version, RADIUS, 1);
    }

    private static void attack(ClientVersion version, double rayX, int misses) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 from = new Vec3(rayX, FLOOR_Y, 0.5);
            start(f, from, 3.5, 1.25);
            sync(f, 2.5, 2.75);
            var reach = f.player.checkManager.getCheck(PlayerReach.class);
            var boxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
            reach.setEnabled(true);
            boxes.setEnabled(true);
            var attack = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            f.player.checkManager.dispatchReceiveHandlers(f.event(ServerboundPackets.INTERACT, attack));
            f.tick(from, true);
            assertEquals(misses, boxes.violations);
            assertEquals(0, reach.violations);
        }
    }

    /** InterpolationHandler carries each unobstructed push into the target without moving the packet codec base. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void theRemainingStepsCarryBothShoves(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 from = new Vec3(-2.5, FLOOR_Y, 0.5);
            start(f, from, 3.5, 1.25);
            var target = f.player.compensatedEntities.getEntity(TARGET);
            assertEquals(2.75, target.clientPhysicalPosition.z, 1.0E-8);
            assertEquals(FIRST, target.clientPhysicalPosition.x, 1.0E-8);
            f.tick(from, true);
            assertEquals(2.0, target.clientPhysicalPosition.z, 1.0E-8);
            assertEquals(FIRST + 0.5, target.clientPhysicalPosition.x, 1.0E-8);
            f.tick(from, true);
            assertEquals(1.25, target.clientPhysicalPosition.z, 1.0E-8);
            assertEquals(FIRST + 0.5, target.clientPhysicalPosition.x, 1.0E-8);
            assertEquals(RADIUS, target.desyncClientPos.x, 1.0E-8);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void aLongFirstStepCanEnterTheSweep(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            start(f, new Vec3(-2.5, FLOOR_Y, 0.5), 6.5, -4.75);
            var target = f.player.compensatedEntities.getEntity(TARGET);
            assertEquals(2.75, target.clientPhysicalPosition.z, 1.0E-8);
            assertEquals(FIRST, target.clientPhysicalPosition.x, 1.0E-8);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void aStepOutOfTheSweepAvoidsThePush(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            start(f, new Vec3(-2.5, FLOOR_Y, 0.5), 2.5, 5.5);
            var target = f.player.compensatedEntities.getEntity(TARGET);
            assertEquals(3.5, target.clientPhysicalPosition.z, 1.0E-8);
            assertEquals(RADIUS, target.clientPhysicalPosition.x, 1.0E-8);
        }
    }

    /** At the destination the shifted box would enter the wall. Lerp back from the shove in two steps. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void aBlockedTargetDoesNotCarryTheShove(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
            Vec3 from = new Vec3(-2.5, FLOOR_Y, 0.5);
            start(f, from, 3.5, 0.25);
            var target = f.player.compensatedEntities.getEntity(TARGET);
            assertEquals(FIRST, target.clientPhysicalPosition.x, 1.0E-8);
            f.tick(from, true);
            assertEquals((FIRST + RADIUS) / 2, target.clientPhysicalPosition.x, 1.0E-8);
            f.tick(from, true);
            assertEquals(RADIUS, target.clientPhysicalPosition.x, 1.0E-8);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void aSwimmingPlayerFitsUnderTheHead(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            start(f, new Vec3(-2.5, FLOOR_Y, 0.5), 3.5, 1.25, EntityPose.SWIMMING);
            var target = f.player.compensatedEntities.getEntity(TARGET);
            assertEquals(2.75, target.clientPhysicalPosition.z, 1.0E-8);
            assertEquals(RADIUS, target.clientPhysicalPosition.x, 1.0E-8);
        }
    }

    private static void start(JavaTickFixture f, Vec3 from, double startZ, double endZ) {
        start(f, from, startZ, endZ, EntityPose.STANDING);
    }

    private static void start(JavaTickFixture f, Vec3 from, double startZ, double endZ, EntityPose pose) {
        var registry = DataTables.defaults().registry();
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
        f.player.compensatedWorld.updateBlock(BASE, piston);
        f.place(from, Vec3.ZERO);
        f.addRemotePlayer(TARGET, new Vec3(RADIUS, FLOOR_Y, startZ), GameMode.SURVIVAL);
        f.player.compensatedEntities.getEntity(TARGET).onPose(pose, f.player.lastTransactionReceived.get());
        f.tick(from, true);
        sync(f, RADIUS, endZ);
        JavaPistonSlimeLaunchTest.blockEvent(f, BASE, 0, Direction.EAST.get3DDataValue(), piston);
        f.tick(from, true);
    }

    private static void sync(JavaTickFixture f, double x, double z) {
        var packet = new ClientboundEntityPositionSync(
                TARGET, new PositionPath.Linear(new Vec3d(x, FLOOR_Y, z)), 0.0F, 0.0F, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
