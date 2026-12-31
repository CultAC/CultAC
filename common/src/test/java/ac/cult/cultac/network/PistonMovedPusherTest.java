package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * PistonMovingBlockEntity#moveCollidedEntities moves remote entities on the client as well. The server knows nothing of
 * a player that only its clients have, so nothing brings that player back, and its LivingEntity#pushEntities pushes
 * from where the piston left it.
 */
class PistonMovedPusherTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final int PUSHER = 71;
    private static final float HORSE_SPEED = 0.145F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final BlockPos PISTON = new BlockPos(3, FLOOR_Y + 1, -1);
    /** Flush with the piston's front face. */
    private static final Vec3 SPAWN = new Vec3(3.5, FLOOR_Y, (double) (0.6F / 2.0F));
    /** The head's two sweeps, to z 0.5 and to z 1.0, each leave a box 0.01 past them. */
    private static final Vec3 SHOVED = SPAWN.add(0, 0, 1.01);

    private static final Vec3 PLAYER = new Vec3(3.0, FLOOR_Y, 1.6);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void aPlayerAPistonMovedPushesFromWhereItWasLeft(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            extend(f);
            PredictionResult pushed = f.tick(PLAYER.add(push()), true);
            assertTrue(exact(pushed), describe(pushed));
        }
    }

    @Test
    void theSamePushWithoutThePistonFlags() throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            for (int tick = 0; tick < 3; tick++) f.tick(PLAYER, true);
            PredictionResult pushed = f.tick(PLAYER.add(push()), true);
            assertTrue(pushed.hasEffectiveFlags(), describe(pushed));
        }
    }

    @Test
    void aMovePastThePushFlags() throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            extend(f);
            PredictionResult pushed = f.tick(PLAYER.add(push().scale(3.0)), true);
            assertTrue(pushed.hasEffectiveFlags(), describe(pushed));
        }
    }

    /** InterpolationHandler#interpolateTo from a look packet keeps InterpolationHandler#position. */
    @Test
    void aLookAfterTheShoveLeavesThePusherThere() throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            extend(f);
            var pusher = f.player.compensatedEntities.getEntity(PUSHER);
            pusher.onBundleFirstTransaction(false, false, 0, 0, 0, 40.0F, 0.0F, f.player);
            pusher.onSecondTransaction();
            for (int tick = 0; tick < 4; tick++) f.tickEnd();
            assertEquals(SHOVED.z, pusher.clientPhysicalPosition.z, 1.0E-6);
        }
    }

    /**
     * ClientLevel#tickEntities runs the pusher's LivingEntity#pushEntities before Level#tickBlockEntities moves it, so a
     * piston that takes it out of the player's reach leaves that tick's push.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void aPlayerAPistonTakesAwayStillPushesInThatTick(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            Vec3 pusher = new Vec3(2.8, FLOOR_Y, SPAWN.z);
            Vec3 beside = new Vec3(2.45, FLOOR_Y, -0.01);
            f.place(beside, Vec3.ZERO);
            PredictionResult stood = f.tick(beside, true);
            assertTrue(exact(stood), describe(stood));

            f.addRemotePlayer(PUSHER + 1, pusher, GameMode.SURVIVAL);
            startExtending(f);
            stood = f.tick(beside, true);
            assertTrue(exact(stood), describe(stood));
            double reach = 0.6 + 0.2;
            assertTrue(f.player.compensatedEntities.getEntity(PUSHER + 1).clientPhysicalPosition.z - beside.z > reach);

            PredictionResult pushed = f.tick(beside.add(push(pusher, beside)), true);
            assertTrue(exact(pushed), describe(pushed));
        }
    }

    /**
     * Entity#move with MoverType.PISTON clears the ground of a horse its rider controls, so the travel after the shove
     * takes AbstractHorse's air speed, a tenth of its ground speed, and moves on from the shoved place. The seat of the
     * shoving tick is the one Entity#rideTick gave the rider before the pistons ran.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void aPistonLiftsTheGroundFromTheHorseThePlayerSteers(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            Vec3 start = new Vec3(3.2, FLOOR_Y, (double) (1.3964844F / 2.0F));
            f.player.compensatedEntities.addEntity(90, EntityTypeIds.HORSE, start, 0, 0, 0);
            var horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(90);
            horse.hasSaddle = true;
            horse.isTame = true;
            horse.movementSpeedAttribute = HORSE_SPEED;
            horse.onGround = true;
            f.setPassengers(90, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            var processor = f.player.checkManager.getSimulationProcessor();
            processor.setLastOnGround(DesyncStatus.TRUE);
            processor.seedStartingVelocity(new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            f.player.xRot = -90.0F;
            f.input(FORWARD);
            f.tickEnd();

            startExtending(f);
            Vec3 walked = start.add(HORSE_SPEED, 0, 0);
            f.input(FORWARD);
            PredictionResult walk = f.rideTick(walked, true);
            assertTrue(exact(walk), describe(walk));
            assertEquals(walked.z, f.player.compensatedEntities.lastRideTickSeat().z, 1.0E-6);

            Vec3 shoved = walked.add((0.6F * 0.91F + 0.1F) * HORSE_SPEED, 0, 0.51);
            f.input(FORWARD);
            PredictionResult pushed = f.rideTick(shoved, true);
            assertTrue(exact(pushed), describe(pushed));
        }
    }

    /** The server's next relative move adds to the last position it sent, which the piston leaves alone. */
    @Test
    void theCodecBaseStaysWhereTheServerPutIt() throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_11)) {
            extend(f);
            var pusher = f.player.compensatedEntities.getEntity(PUSHER);
            assertEquals(SHOVED.z, pusher.clientPhysicalPosition.z, 1.0E-6);
            assertEquals(SPAWN, pusher.desyncClientPos);
        }
    }

    /** Two ticks sweep the head out, and the third runs the pushes that the next travel moves by. */
    private static void extend(JavaTickFixture f) {
        startExtending(f);
        for (int tick = 0; tick < 3; tick++) {
            PredictionResult stood = f.tick(PLAYER, true);
            assertTrue(exact(stood), describe(stood));
        }
    }

    private static void startExtending(JavaTickFixture f) {
        JavaPistonSlimeLaunchTest.blockEvent(
                f,
                PISTON,
                0,
                Direction.SOUTH.get3DDataValue(),
                f.player.compensatedWorld.getBlockStateIdAt(PISTON));
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.compensatedWorld.updateBlock(
                PISTON, REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "south"));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.addRemotePlayer(PUSHER, SPAWN, GameMode.SURVIVAL);
        f.place(PLAYER, Vec3.ZERO);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        PredictionResult stood = f.tick(PLAYER, true);
        assertTrue(exact(stood), describe(stood));
        return f;
    }

    /** Entity#push from {@link #SHOVED}. */
    private static Vec3 push() {
        return push(SHOVED, PLAYER);
    }

    private static Vec3 push(Vec3 pusher, Vec3 pushed) {
        double x = pushed.x - pusher.x;
        double z = pushed.z - pusher.z;
        double root = Math.sqrt(Math.max(Math.abs(x), Math.abs(z)));
        return new Vec3(x / root * 0.05F, 0, z / root * 0.05F);
    }
}
