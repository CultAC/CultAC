package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * ClientLevel#tickEntities runs Camel#tick for every camel, so a camel's 55-tick dash cooldown runs down while nobody
 * rides it (CultAC issue #96, fourth capture). Camel#getRiddenSpeed adds the sprint bonus once the cooldown is zero.
 */
class CamelDashCooldownTest {
    private static final int CAMEL = 124;
    private static final long GAME_TIME = 1090559L;
    /** Camel DASH and LAST_POSE_CHANGE_TICK in the 26.3 metadata layout. */
    private static final int DASH = 19;

    private static final int LAST_POSE_CHANGE_TICK = 20;
    /** Camel#executeRidersJump and Camel#onSyncedDataUpdated's dash cooldown. */
    private static final int DASH_COOLDOWN = 55;

    /** AbstractHorse#getPlayerJumpPendingScale for a tapped and for a full jump bar. */
    private static final float TAPPED_CHARGE = 0.4F;

    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 ON_FOOT = new Vec3(4.5, FLOOR_Y, 0.5);
    /** Client ticks past the mount after which a ridden move is judged in full. */
    private static final int SETTLE_TICKS = 6;
    /** Camel#getRiddenSpeed: movement_speed 0.09 plus 0.1 for a sprinting controller with no dash cooldown. */
    private static final float SPEED = 0.09F + 0.1F;
    /** LivingEntity#travelInAir: a grounded camel's (0 - 0.08) * 0.98F. */
    private static final double GROUNDED_Y = -0.0784000015258789;
    /** Standing on the floor: Entity#move sets onGround only from a downward delta's verticalCollisionBelow. */
    private static final Vec3 STANDING = new Vec3(0.0, GROUNDED_Y, 0.0);

    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    /** LivingEntity#moveRelative for the ridden input's 0.98F on 0.6-friction ground. */
    private static final double GROUND_INPUT = (double) 0.98F * (SPEED * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    /** The ridden input with Camel#getRiddenSpeed's movement_speed alone. */
    private static final double WALK_INPUT = (double) 0.98F * (0.09F * (0.21600002F / (0.6F * 0.6F * 0.6F)));

    private static final ServerboundPlayerInput IDLE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);

    /**
     * SynchedEntityData#assignValues calls Camel#onSyncedDataUpdated for every entry it receives, changed or not: a
     * DASH entry repeating the camel's state still sets the spent cooldown to 55, and the ridden tick takes no bonus.
     */
    @Test
    void aRepeatedDashEntrySetsTheSpentCooldown() throws Exception {
        try (var f = new JavaTickFixture()) {
            spawn(f);
            metadata(f, false);
            assertExact(f.tick(ON_FOOT, true));

            mount(f);
            metadata(f, false);
            assertExact(ride(f, new Vec3(START.x, START.y, START.z + WALK_INPUT)));
        }
    }

    /** Camel#onSyncedDataUpdated skips DASH on the camel's first tick: the spawn's entries set no cooldown. */
    @Test
    void aDashEntryBeforeTheFirstTickSetsNoCooldown() throws Exception {
        try (var f = new JavaTickFixture()) {
            spawn(f);
            metadata(f, false);
            assertExact(f.tick(ON_FOOT, true));

            mount(f);
            assertExact(ride(f, new Vec3(START.x, START.y, START.z + GROUND_INPUT)));
        }
    }

    /**
     * Camel#getRiddenSpeed reads only the dash cooldown: a camel still dashing, spawned mid-dash and not yet landed,
     * gives a sprinting rider the bonus once the cooldown is zero.
     */
    @Test
    void aDashingCamelWithASpentCooldownGivesTheBonus() throws Exception {
        try (var f = new JavaTickFixture()) {
            spawn(f);
            PacketEntityCamel camel = (PacketEntityCamel) f.player.compensatedEntities.getEntity(CAMEL);
            camel.onGround = false;
            metadata(f, true);
            assertExact(f.tick(ON_FOOT, true));

            mount(f);
            assertTrue(camel.dashing && camel.dashCooldown == 0, "the camel is not dashing with a spent cooldown");
            assertExact(ride(f, new Vec3(START.x, START.y, START.z + GROUND_INPUT)));
        }
    }

    /**
     * A dash whose cooldown ran out in the air ends in Camel#tick on the landing tick. Camel#setDashing changes the DASH
     * entry there, and Camel#onSyncedDataUpdated sets the spent cooldown to 55: the next ticks give no bonus.
     */
    @Test
    void aDashThatEndsWithASpentCooldownSetsItAgain() throws Exception {
        try (var f = new JavaTickFixture()) {
            endASpentDash(f);
            double velocity = GROUND_INPUT * GROUND_FRICTION + WALK_INPUT;
            double z = START.z + GROUND_INPUT + velocity;
            assertExact(ride(f, new Vec3(START.x, START.y, z)));
            velocity = velocity * GROUND_FRICTION + WALK_INPUT;
            assertExact(ride(f, new Vec3(START.x, START.y, z + velocity)));
        }
    }

    @Test
    void theBonusAfterThatDashFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            endASpentDash(f);
            double velocity = GROUND_INPUT * GROUND_FRICTION + GROUND_INPUT;
            PredictionResult boosted = ride(f, new Vec3(START.x, START.y, START.z + GROUND_INPUT + velocity));
            assertFalse(boosted.getFlags().isEmpty(), describe(boosted));
        }
    }

    /** Rides a dashing camel with a spent cooldown for the tick that ends its dash on the ground. */
    private static void endASpentDash(JavaTickFixture f) throws Exception {
        spawn(f);
        PacketEntityCamel camel = (PacketEntityCamel) f.player.compensatedEntities.getEntity(CAMEL);
        camel.onGround = false;
        metadata(f, true);
        assertExact(f.tick(ON_FOOT, true));
        mount(f);
        assertTrue(camel.dashing && camel.dashCooldown == 0, "the camel is not dashing with a spent cooldown");
        assertExact(ride(f, new Vec3(START.x, START.y, START.z + GROUND_INPUT)));
        assertFalse(camel.dashing);
    }

    /** LocalPlayer#aiStep releases the jump after Camel#tick, in a tick whose end the timer rejects. */
    @Test
    void aReleaseInARejectedTickArmsTheDash() throws Exception {
        try (var f = new JavaTickFixture()) {
            PacketEntityCamel camel = spawn(f);
            metadata(f, false);
            assertExact(f.tick(ON_FOOT, true));
            metadata(f, true);
            f.passDashTime(camel, 10_000_000_000L);
            for (int tick = 0; tick < DASH_COOLDOWN - 2 - SETTLE_TICKS; tick++) assertExact(f.tick(ON_FOOT, true));
            board(f, IDLE);
            for (int tick = 0; tick < SETTLE_TICKS; tick++) assertExact(rideOrReject(f, false));

            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE);
            assertExact(rideOrReject(f, true));
            assertEquals(TAPPED_CHARGE, camel.horseJump, "Camel#onPlayerJump refused the release");
            dash(f, START, TAPPED_CHARGE, 12);
        }
    }

    /** A still tick on the camel at {@link #START}, whose end the timer rejects if {@code rejected}. */
    private static PredictionResult rideOrReject(JavaTickFixture f, boolean rejected) throws Exception {
        if (!rejected) return ride(f, START, true);
        f.rejectedTickEnd(() -> ride(f, START, true));
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    /**
     * Camel#executeRidersJump at {@code amount} from rest facing +z, then LivingEntity#travelInAir with no ridden input
     * for {@code ticks} ticks, landing and slowing on the floor; the camel's last position.
     */
    private static Vec3 dash(JavaTickFixture f, Vec3 from) {
        return dash(f, from, TAPPED_CHARGE, 12);
    }

    private static Vec3 dash(JavaTickFixture f, Vec3 from, float amount, int ticks) {
        double y = from.y;
        double z = from.z;
        double vy = GROUNDED_Y + 1.4285F * amount * (double) 0.42F;
        double vz = 22.2222F * amount * (double) 0.09F;
        boolean onGround = true;
        for (int tick = 0; tick < ticks; tick++) {
            if (Math.abs(vy) < 0.003) vy = 0.0;
            if (Math.abs(vz) < 0.003) vz = 0.0;
            double friction = (onGround ? 0.6F : 1.0F) * 0.91F;
            z += vz;
            y += vy;
            onGround = y <= from.y;
            if (onGround) {
                y = from.y;
                vy = 0.0;
            }
            assertExact(ride(f, new Vec3(from.x, y, z), onGround));
            vz *= friction;
            vy = (vy - 0.08) * 0.98F;
        }
        return new Vec3(from.x, y, z);
    }

    /** The saddled, grounded camel at {@code START} beside the rider on foot. */
    private static PacketEntityCamel spawn(JavaTickFixture f) {
        return spawn(f, START, true);
    }

    /** The saddled camel at {@code at} beside the rider on foot. */
    private static PacketEntityCamel spawn(JavaTickFixture f, Vec3 at, boolean onGround) {
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(GAME_TIME, Map.of()));
        f.place(ON_FOOT, STANDING);
        f.player.compensatedEntities.addEntity(CAMEL, EntityTypeIds.CAMEL, at, 0, 0, 0);
        PacketEntityCamel camel = (PacketEntityCamel) f.player.compensatedEntities.getEntity(CAMEL);
        camel.hasSaddle = true;
        camel.onGround = onGround;
        return camel;
    }

    /** The server's camel DASH and a standing LAST_POSE_CHANGE_TICK, delivered. */
    private static void metadata(JavaTickFixture f, boolean dashing) {
        f.player.compensatedEntities.updateEntityMetadata(
                CAMEL,
                List.of(
                        new EntityMetadata.Entry(DASH, dashing, ByteBuffer.allocate(0)),
                        new EntityMetadata.Entry(LAST_POSE_CHANGE_TICK, GAME_TIME - 1000L, ByteBuffer.allocate(0))));
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** The rider boards the still camel holding forward and sprint. */
    private static void mount(JavaTickFixture f) {
        f.setPassengers(CAMEL, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(FORWARD_SPRINT);
        f.command(PlayerCommandAction.START_SPRINTING);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(STANDING);
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
    }

    /** The rider boards the still, grounded camel holding {@code keys}. */
    private static void board(JavaTickFixture f, ServerboundPlayerInput keys) {
        board(f, keys, STANDING, DesyncStatus.TRUE);
    }

    /** The rider boards the camel moving at {@code velocity} holding {@code keys}. */
    private static void board(JavaTickFixture f, ServerboundPlayerInput keys, Vec3 velocity, DesyncStatus onGround) {
        f.setPassengers(CAMEL, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(keys);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(velocity);
        f.player.checkManager.getSimulationProcessor().setLastOnGround(onGround);
    }

    /** One client tick facing +z: the rider's Rot, the camel's grounded move and the tick end. */
    private static PredictionResult ride(JavaTickFixture f, Vec3 to) {
        return ride(f, to, true);
    }

    private static PredictionResult ride(JavaTickFixture f, Vec3 to, boolean onGround) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        var rot = new ServerboundMovePlayer(0, 0, 0, 0F, 0F, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        var move = new ServerboundMoveVehicle(new Vec3d(to.x, to.y, to.z), 0F, 0F, onGround, true);
        f.listener.onMoveVehicle(f.event(ServerboundPackets.MOVE_VEHICLE, move), f.player, move);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(result != null && result != before, "the vehicle move was not predicted");
        return result;
    }

    private static void assertExact(PredictionResult result) {
        StringBuilder report = new StringBuilder(describe(result));
        for (PredictionResult.Flag flag : result.getFlags()) {
            report.append(' ').append(flag.getVerbose().getString());
        }
        assertTrue(exact(result), report.toString());
    }
}
