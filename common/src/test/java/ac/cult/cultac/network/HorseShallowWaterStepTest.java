package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A ridden horse on mud beside a water source, whose surface is a little over its feet, steps up one block.
 * LivingEntity#getFluidFallingAdjustedMovement leaves it a fall of 0.005, so Entity#move sets verticalCollisionBelow on
 * the step and the next travel is on the ground. The recorded client was 1.21.11.
 */
class HorseShallowWaterStepTest {
    private static final int HORSE = 100;

    private static final double MUD = 0.875;

    private static final Vec3 BEFORE = new Vec3(0.25, FLOOR_Y + MUD, 0.1917);

    private static final double SPEED = 0.295F;

    /** LivingEntity#travelInWater's acceleration and slowdown. */
    private static final double WATER_INPUT = 0.98F * 0.02F;

    private static final double WATER_DRAG = 0.8F;

    /** Entity#updateFluidHeightAndDoFluidPushing's water scale, times the normalized flow away from the higher mud. */
    private static final double CURRENT = 0.014;

    /** The travels before the one that brings the horse's front past the higher mud's face, in each water. */
    private static final int FLOWING_WADES = 7;

    private static final int STILL_WADES = 3;

    private static final double WALL_GAP = 0.1;

    /** A horse is 1.3964844F wide; the wall's face is at z = 1. */
    private static final Vec3 AT_WALL = new Vec3(0.5, FLOOR_Y, 1 - WALL_GAP - 1.3964844F / 2);

    /** START_JUMPING_WITH_HORSE's charge and AbstractHorse#onPlayerJump's scale for it. */
    private static final int JUMP_CHARGE = 82;

    private static final float JUMP_SCALE = 0.4F + 0.4F * JUMP_CHARGE / 90.0F;

    /** The z of the server's move onto the wall, in 1/4096 blocks. */
    private static final short STEP_Z = 1200;

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    @Test
    void theStepLandsAndTheNextTravelIsOnTheGround() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            Vec3 at = wade(f, true);
            double travel = travel(FLOWING_WADES, CURRENT);
            at = at.add(0, 1, travel);
            PredictionResult step = f.rideTick(at, true);
            assertFalse(step.hasFlag(VehicleOffset.class), describe(step));
            assertEquals(0, f.player.checkManager.getCheck(VehicleGround.class).violations, describe(step));
            PredictionResult after = f.rideTick(at.add(0, 0, travel * WATER_DRAG + 0.98F * SPEED), true);
            assertFalse(after.hasFlag(VehicleOffset.class), describe(after));
        }
    }

    /** Still water carries the horse nowhere, so LivingEntity#jumpOutOfFluid cannot have run before the step. */
    @Test
    void anAirborneClaimOnTheStepFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            Vec3 at = wade(f, false);
            PredictionResult step = f.rideTick(at.add(0, 1, travel(STILL_WADES, 0)), false);
            assertTrue(f.player.checkManager.getCheck(VehicleGround.class).violations > 0, describe(step));
        }
    }

    /**
     * LivingEntity#jumpOutOfFluid requires a horizontal collision on the preceding wade. The current leaves the
     * horse short of the wall, so its next travel starts falling and the step grounds it.
     */
    @Test
    void aStepOutOfFlowingWaterWithoutAnEarlierWallHitLands() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            Vec3 at = wade(f, true);
            assertTrue(at.z + 1.3964844F / 2 < 1.0, "the horse reached the wall before the step");
            assertFalse(f.player.checkManager.getSimulationProcessor().getLastPrediction()
                    .getCollideAxisData().couldCollideHorizontally());
            PredictionResult step = f.rideTick(at.add(0, 1, travel(FLOWING_WADES, CURRENT)), false);
            assertFalse(step.hasFlag(VehicleOffset.class), describe(step));
            assertTrue(f.player.checkManager.getCheck(VehicleGround.class).violations > 0, describe(step));
        }
    }

    /**
     * AbstractHorse#executeRidersJump gives the horse a rising delta before the travel that meets a one-block wall.
     * Entity#collide steps it to the top, and Entity#move sets verticalCollisionBelow only for a falling delta.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2"})
    void aHorseThatJumpsIntoAOneBlockWallIsOffTheGroundOnTheStep(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            PacketEntityHorse horse = atWall(f);
            horse.hasSaddle = true;
            horse.jumpStrength = 0.7;
            f.rideTick(AT_WALL, true);
            // LocalPlayer#aiStep sends the released jump after the horse's tick.
            var jump = new ServerboundPlayerCommand(
                    f.player.entityID, PlayerCommandAction.START_JUMPING_WITH_HORSE, JUMP_CHARGE);
            new PacketEntityAction().onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, jump), f.player, jump);
            f.input(FORWARD);
            f.rideTick(AT_WALL, true);
            f.player.checkManager.getCheck(VehicleGround.class).violations = 0;

            double travel = 0.98F * SPEED + 0.4F * JUMP_SCALE;
            Vec3 at = AT_WALL.add(0, 1, travel);
            PredictionResult step = f.rideTick(at, false);
            assertFalse(step.hasFlag(VehicleOffset.class), describe(step));
            assertEquals(0, f.player.checkManager.getCheck(VehicleGround.class).violations, describe(step));

            // The step's vertical collision leaves no rise, so the next tick falls onto the wall's top.
            at = at.add(0, 0, travel * (0.6F * 0.91F) + 0.98F * SPEED * 0.1F);
            PredictionResult landing = f.rideTick(at, true);
            assertFalse(landing.hasFlag(VehicleOffset.class), describe(landing));
            assertEquals(0, f.player.checkManager.getCheck(VehicleGround.class).violations, describe(landing));
        }
    }

    /**
     * The server walks a horse up a one-block wall while its rider puts the saddle on. The first controlled tick lerps
     * the horse a third of the way up and its own fall ends there, in the air, while the move names the path's target a
     * block higher. That rise is no step.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2"})
    void aHorseOnItsServerPathUpAWallIsOffTheGround(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            PacketEntityHorse horse = atWall(f);
            for (int tick = 0; tick < 5; tick++) f.rideTick();
            f.entityMotion(HORSE, new Vec3(0, -0.0784, 0));
            f.pongThrough(f.player.lastTransactionSent.get());
            serverStep(f);
            saddle(f);
            assertTrue(horse.hasSaddle);
            f.player.checkManager.getCheck(VehicleGround.class).violations = 0;

            // VecDeltaCodec decodes the step from the encoded base.
            double target = (Math.round(AT_WALL.z * 4096) + STEP_Z) / 4096.0;
            PredictionResult result = f.rideTick(new Vec3(AT_WALL.x, FLOOR_Y + 1, target), false);
            assertFalse(result.hasFlag(VehicleOffset.class), describe(result));
            assertEquals(0, f.player.checkManager.getCheck(VehicleGround.class).violations, describe(result));
        }
    }

    /** A tamed horse at rest on the floor, {@link #WALL_GAP} from a one-block wall, with its rider seated. */
    private static PacketEntityHorse atWall(JavaTickFixture f) {
        enableChecks(f);
        for (int x = -2; x <= 2; x++) {
            for (int z = 1; z <= 4; z++) set(f, x, FLOOR_Y, z, BlockIds.STONE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return seat(f, AT_WALL);
    }

    /** The server's move of the horse onto the wall. */
    private static void serverStep(JavaTickFixture f) {
        var move = new ClientboundMoveEntity(
                HORSE,
                new EntityDelta.Linear((short) 0, (short) 4096, STEP_Z),
                0,
                0,
                true,
                true,
                false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, move, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, move);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    @SuppressWarnings("unchecked")
    private static void saddle(JavaTickFixture f) {
        var packet = new InventoryPackets.Equipment(
                HORSE,
                List.of(new InventoryPackets.EquipmentEntry(
                        EquipmentSlot.SADDLE, ItemUtil.modelItems().stack("minecraft:saddle", 1))));
        var type = (PacketType<InventoryPackets.Equipment>) TestProtocolRuntime.catalog().stream()
                .filter(t -> t.recordClass() == InventoryPackets.Equipment.class)
                .findFirst()
                .orElseThrow();
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        f.player.packetEntityReplication.onSetEquipment(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** The horizontal move of travel {@code n} from rest in the water: LivingEntity#aiStep drops a carry below 0.003. */
    private static double travel(int n, double current) {
        double travel = 0;
        for (int i = 0; i <= n; i++) {
            double carried = travel * WATER_DRAG - current;
            travel = (Math.abs(carried) < 0.003 ? 0 : carried) + WATER_INPUT;
        }
        return travel;
    }

    private static void enableChecks(JavaTickFixture f) {
        f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
        f.player.setExperimentalChecks(true);
        for (var type : List.of(VehicleOffset.class, VehicleGround.class)) {
            var check = f.player.checkManager.getCheck(type);
            check.setEnabled(true);
            check.reload();
        }
    }

    private static Vec3 wade(JavaTickFixture f, boolean flowing) {
        enableChecks(f);
        int mud = DataTables.defaults().registry().block("minecraft:mud").defaultState();
        for (int x = -2; x <= 2; x++) {
            for (int z = -3; z <= 3; z++) {
                set(f, x, FLOOR_Y, z, x < 0 && z <= 0 ? BlockIds.WATER.defaultState() : mud);
                if (z > 0) set(f, x, FLOOR_Y + 1, z, mud);
            }
        }
        // Water flows away behind the horse.
        for (int x = -2; flowing && x < 0; x++) {
            set(f, x, FLOOR_Y, -2, BlockIds.WATER.defaultState() + 1);
            set(f, x, FLOOR_Y, -3, BlockIds.AIR.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        seat(f, BEFORE).hasSaddle = true;
        f.rideTick(BEFORE, true);
        f.input(FORWARD);
        f.rideTick(BEFORE, true);
        f.player.checkManager.getCheck(VehicleGround.class).violations = 0;
        Vec3 at = BEFORE;
        for (int tick = 0; tick < (flowing ? FLOWING_WADES : STILL_WADES); tick++) {
            at = at.add(0, 0, travel(tick, flowing ? CURRENT : 0));
            PredictionResult wade = f.rideTick(at, true);
            assertFalse(wade.hasFlag(VehicleOffset.class), "tick " + tick + " " + describe(wade));
        }
        return at;
    }

    /** The player on a tamed horse at rest at {@code at}. */
    private static PacketEntityHorse seat(JavaTickFixture f, Vec3 at) {
        f.place(at, Vec3.ZERO);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.addEntity(HORSE, "minecraft:horse", at);
        f.pongThrough(f.player.lastTransactionSent.get());
        PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
        horse.isTame = true;
        horse.onGround = true;
        horse.movementSpeedAttribute = (float) SPEED;
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        return horse;
    }

    private static void set(JavaTickFixture f, int x, int y, int z, int block) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), block);
    }
}
