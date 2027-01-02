package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.BoatData;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityTrackXRot;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * AbstractBoat#controlBoat turns the boat by deltaRotation and thrusts along the turned yaw, which
 * ServerboundMoveVehiclePacket#fromEntity then reports. The thrust follows the simulated yaw, and the server receives it.
 */
class BoatYawFollowsControlTest {
    private static final int BOAT = 100;
    // Past the client ticks after a mount in which a control switch may still be settling.
    private static final int WARMUP_TICKS = 6;
    private static final Vec3 SEAT = new Vec3(0.5, FLOOR_Y + 80, 0.5);
    private static final Vec3 GROUND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_LEFT =
            new ServerboundPlayerInput(true, false, true, false, false, false, false);
    private static final ServerboundPlayerInput RELEASED =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    private static JavaTickFixture mount(Vec3 at, ServerboundPlayerInput input) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.place(at, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at, 0, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(input);
        f.tickEnd();
        return f;
    }

    private static Vec3 floatBoatInAir(Vec3 v) {
        return new Vec3(v.x * 0.9F, v.y - 0.04F, v.z * 0.9F);
    }

    private static Vec3 thrust(float yaw) {
        double rad = Math.toRadians(yaw);
        return new Vec3(-Math.sin(rad) * 0.04F, 0, Math.cos(rad) * 0.04F);
    }

    private static double offset(PredictionResult r) {
        return r.getTarget().subtract(r.getAcceptedClosestToTarget()).length();
    }

    private static void assertClose(PredictionResult r, String at) {
        assertTrue(
                r.getFlags().isEmpty() && !r.isExempt() && offset(r) < 1.0E-4,
                at + " " + JavaTickFixture.describe(r) + " offset " + offset(r));
    }

    /** A client tick whose rider Rot keeps the rider's yaw and whose MoveVehicle reports {@code boatYaw}. */
    private static PacketReceiveEvent<ServerboundMoveVehicle> drive(
            JavaTickFixture f, Vec3 to, float boatYaw, boolean onGround) {
        var rot = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, onGround, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        PacketReceiveEvent<ServerboundMoveVehicle> move = f.moveVehicle(to, boatYaw, 0, onGround);
        f.tickEnd();
        return move;
    }

    private static PredictionResult last(JavaTickFixture f) {
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    @Test
    void thrustAlongAYawTheBoatDidNotTurnToIsRejected() throws Exception {
        try (JavaTickFixture f = mount(SEAT, FORWARD)) {
            Vec3 position = SEAT;
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < WARMUP_TICKS; tick++) {
                velocity = floatBoatInAir(velocity).add(thrust(0));
                position = position.add(velocity);
                assertClose(f.rideTick(position, false), "tick " + tick);
            }
            velocity = floatBoatInAir(velocity).add(thrust(90));
            position = position.add(velocity);
            drive(f, position, 90, false);
            JavaTickFixture.assertRejected(last(f), "VehicleOffset");
        }
    }

    private static final ServerboundPlayerInput LEFT = keys(false, true, false);
    private static final ServerboundPlayerInput RIGHT = keys(false, false, true);
    private static final ServerboundPlayerInput FORWARD_RIGHT = keys(true, false, true);
    private static final ServerboundPlayerInput[] PADDLES = paddles();

    private static ServerboundPlayerInput keys(boolean forward, boolean left, boolean right) {
        return new ServerboundPlayerInput(forward, false, left, right, false, false, false);
    }

    /** The keys of each tick: the paddles alternating, both with and without forward, then a coast. */
    private static ServerboundPlayerInput[] paddles() {
        List<ServerboundPlayerInput> keys = new ArrayList<>();
        for (ServerboundPlayerInput[] run : new ServerboundPlayerInput[][] {
            {LEFT, LEFT, LEFT, LEFT, LEFT, LEFT},
            {RIGHT, RIGHT, RIGHT, RIGHT, RIGHT, RIGHT, RIGHT, RIGHT},
            {LEFT, RIGHT, LEFT, RIGHT, LEFT, RIGHT},
            {FORWARD_LEFT, FORWARD_LEFT, FORWARD_RIGHT, FORWARD_RIGHT},
            {LEFT, LEFT, LEFT},
        }) {
            keys.addAll(List.of(run));
        }
        for (int tick = 0; tick < 14; tick++) keys.add(RELEASED);
        return keys.toArray(new ServerboundPlayerInput[0]);
    }

    /**
     * AbstractBoat#tick of a boat its player drives over a flat floor or still source water, transcribed from 1.21.11
     * and 26.3, which agree: floatBoat, controlBoat, then Entity#move.
     */
    private static final class VanillaBoat {
        enum Status {
            ON_LAND,
            IN_AIR,
            IN_WATER
        }

        private static final float[] SIN = new float[65536];

        static {
            for (int i = 0; i < SIN.length; i++) SIN[i] = (float) Math.sin(i / 10430.378350470453);
        }

        Vec3 position;
        Vec3 velocity = Vec3.ZERO;
        float yaw;
        float deltaRotation;
        double lastYd;
        Status status;
        // The friction of the floor block, which AbstractBoat#getGroundFriction averages over the blocks under the boat.
        final float floorFriction;
        // The block the still water fills, or none.
        final int waterY;

        VanillaBoat(Vec3 position, float yaw, float floorFriction, int waterY) {
            this.position = position;
            this.yaw = yaw;
            this.floorFriction = floorFriction;
            this.waterY = waterY;
            this.status = status();
        }

        static float sin(double radians) {
            return SIN[(int) ((long) (radians * 10430.378350470453) & 65535L)];
        }

        static float cos(double radians) {
            return SIN[(int) ((long) (radians * 10430.378350470453 + 16384.0) & 65535L)];
        }

        // Fluid#getHeight of a source with air above, added to its block's y in float.
        private float surface() {
            return waterY + 8.0F / 9.0F;
        }

        private Status status() {
            if (waterY != Integer.MIN_VALUE && position.y < surface()) return Status.IN_WATER;
            return position.y == FLOOR_Y && waterY == Integer.MIN_VALUE ? Status.ON_LAND : Status.IN_AIR;
        }

        private float groundFriction() {
            int blocks = 0;
            for (int x = (int) Math.floor(position.x - 0.6875); x < Math.ceil(position.x + 0.6875); x++) {
                for (int z = (int) Math.floor(position.z - 0.6875); z < Math.ceil(position.z + 0.6875); z++) {
                    blocks++;
                }
            }
            float friction = 0.0F;
            for (int block = 0; block < blocks; block++) friction += floorFriction;
            return friction / blocks;
        }

        // AbstractBoat#getWaterLevelAbove for a boat over the single layer of water at waterY.
        private float waterLevelAbove() {
            double maxY = position.y + 0.5625F;
            int from = (int) Math.floor(maxY);
            int to = (int) Math.ceil(maxY - lastYd);
            for (int y = from; y < to; y++) {
                return y == waterY ? surface() : (float) y;
            }
            return to + 1;
        }

        void tick(ServerboundPlayerInput keys) {
            Status oldStatus = status;
            status = status();
            if (oldStatus == Status.IN_AIR && status == Status.IN_WATER) {
                double targetY = waterLevelAbove() - 0.5625F + 0.101;
                position = new Vec3(position.x, targetY, position.z);
                velocity = new Vec3(velocity.x, 0.0, velocity.z);
                lastYd = 0.0;
            } else {
                float invFriction = status == Status.ON_LAND ? groundFriction() : 0.9F;
                velocity = new Vec3(velocity.x * invFriction, velocity.y - 0.04, velocity.z * invFriction);
                deltaRotation *= invFriction;
                if (status == Status.IN_WATER) {
                    double buoyancy = (surface() - position.y) / 0.5625F;
                    if (buoyancy > 0.0) {
                        velocity = new Vec3(velocity.x, (velocity.y + buoyancy * (0.04 / 0.65)) * 0.75, velocity.z);
                    }
                }
            }
            float acceleration = 0.0F;
            if (keys.left()) deltaRotation--;
            if (keys.right()) deltaRotation++;
            if (keys.right() != keys.left() && !keys.forward() && !keys.backward()) acceleration += 0.005F;
            yaw += deltaRotation;
            if (keys.forward()) acceleration += 0.04F;
            float radians = yaw * (float) (Math.PI / 180.0);
            velocity = velocity.add(sin(-radians) * acceleration, 0.0, cos(radians) * acceleration);
            Vec3 delta = velocity;
            Vec3 movement = delta;
            if (status == Status.ON_LAND) {
                // Entity#move stops the fall on the floor, and Block#updateEntityMovementAfterFallOn zeroes it.
                movement = new Vec3(delta.x, 0.0, delta.z);
                velocity = movement;
            }
            // Entity#move leaves the boat where it is when the floor took all but a tiny remainder of the move.
            double moved = movement.lengthSqr();
            if (moved > 1.0E-7 || delta.lengthSqr() - moved < 1.0E-7) position = position.add(movement);
            lastYd = velocity.y;
        }
    }

    private static JavaTickFixture driver(ClientVersion version, Vec3 at, float yaw) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.checkManager.getCheck(VehicleOffset.class).setEnabled(true);
        f.place(at, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at, yaw, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = yaw;
        f.player.yRot = 0;
        return f;
    }

    private static void floor(JavaTickFixture f, int block) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), block);
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /**
     * Drives {@code boat} through {@code keys}, LocalPlayer#tick sending each tick's changed keys before its Rot and
     * MoveVehicle, which AbstractBoat#controlBoat reads the tick after. Every tick the engine predicts the move exactly,
     * forwards the boat's yaw unchanged and holds it as the boat's yaw.
     */
    private static void driveHonestly(JavaTickFixture f, VanillaBoat boat, ServerboundPlayerInput[] keys, String at)
            throws Exception {
        for (int tick = 0; tick < keys.length; tick++) {
            if (tick % 50 == 0) f.resetTimerBalances();
            boat.tick(keys[tick]);
            if (tick + 1 < keys.length && !keys[tick + 1].equals(keys[tick])) f.input(keys[tick + 1]);
            f.player.xRot = boat.yaw;
            PacketReceiveEvent<ServerboundMoveVehicle> move =
                    drive(f, boat.position, boat.yaw, boat.status == VanillaBoat.Status.ON_LAND);
            String where = at + " tick " + tick + " yaw " + boat.yaw + " turn " + boat.deltaRotation;
            assertFalse(move.isCancelled(), where);
            assertClose(last(f), where);
            assertEquals(boat.yaw, move.getPacket().yaw(), where);
            assertEquals(boat.yaw, f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw, where);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), where);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, minecraft:stone, 0.6",
        "V_26_3, minecraft:blue_ice, 0.989"
    })
    void aBoatPaddledOnLandReportsItsYawUnchanged(ClientVersion version, String block, float friction)
            throws Exception {
        try (JavaTickFixture f = driver(version, GROUND, 0)) {
            floor(f, DataTables.defaults().registry().block(block).defaultState());
            f.input(PADDLES[0]);
            f.tickEnd();
            VanillaBoat boat = new VanillaBoat(GROUND, 0, friction, Integer.MIN_VALUE);
            driveHonestly(f, boat, PADDLES, block);
        }
    }

    private static final int PASSENGER = 101;

    private static ServerboundPlayerInput[] held(ServerboundPlayerInput keys, int ticks) {
        ServerboundPlayerInput[] held = new ServerboundPlayerInput[ticks];
        Arrays.fill(held, keys);
        return held;
    }

    /**
     * Drives {@code boat} on stone holding forward and left, then a second passenger boards while the server's tracked
     * transform of the boat is six ticks old. Returns the mount resync's MoveVehicle.
     */
    private static ClientboundMoveVehicle boardWhileTurning(JavaTickFixture f, VanillaBoat boat) throws Exception {
        floor(f, BlockIds.STONE.defaultState());
        f.input(FORWARD_LEFT);
        f.tickEnd();
        driveHonestly(f, boat, held(FORWARD_LEFT, 20), "before");
        Vec3 tracked = boat.position;
        float trackedYaw = boat.yaw;
        driveHonestly(f, boat, held(FORWARD_LEFT, 6), "tracked");

        f.player.compensatedEntities.addEntity(PASSENGER, EntityTypeIds.ZOMBIE, boat.position, 0, 0, 0);
        f.player.compensatedEntities.serverPositionsMap.put(
                BOAT, new TrackerData(tracked.x, tracked.y, tracked.z, trackedYaw, 0, EntityTypeIds.OAK_BOAT, 0));
        var packet = new ClientboundSetPassengers(BOAT, List.of(f.player.entityID, PASSENGER));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        List<ClientboundMoveVehicle> moves = event.writesAfter().stream()
                .map(CultWrite::packet)
                .filter(ClientboundMoveVehicle.class::isInstance)
                .map(ClientboundMoveVehicle.class::cast)
                .toList();
        assertEquals(1, moves.size());
        assertEquals(trackedYaw, moves.getFirst().yaw());
        return moves.getFirst();
    }

    /** AbstractBoat#getPassengerAttachmentPoint seats the second rider by the boat's yRot, which its driver turned. */
    @Test
    void theSecondRiderOfABoatItsDriverTurnedSitsBehindItsYaw() throws Exception {
        try (JavaTickFixture f = driver(ClientVersion.V_26_3, GROUND, 0)) {
            floor(f, BlockIds.STONE.defaultState());
            f.player.compensatedEntities.addEntity(PASSENGER, EntityTypeIds.PLAYER, GROUND, 0, 0, 0);
            f.setPassengers(BOAT, List.of(f.player.entityID, PASSENGER));
            f.pongThrough(f.player.lastTransactionSent.get());
            var tracked = (PacketEntityTrackXRot) f.player.compensatedEntities.getEntity(BOAT);
            // A server rotation from before the ride with its steps still ahead.
            tracked.packetYaw = 90;
            tracked.steps = 3;
            f.input(FORWARD_LEFT);
            f.tickEnd();
            VanillaBoat boat = new VanillaBoat(GROUND, 0, 0.6F, Integer.MIN_VALUE);
            driveHonestly(f, boat, held(FORWARD_LEFT, 20), "turning");
            assertTrue(Math.abs(boat.yaw) > 20);

            f.setPassengers(BOAT, List.of(PASSENGER));
            f.pongThrough(f.player.lastTransactionSent.get());
            Vec3 seat = f.player.compensatedEntities.currentPosition(
                    f.player.compensatedEntities.getEntity(PASSENGER));
            double yaw = Math.toRadians(boat.yaw);
            assertEquals(boat.position.x + 0.6 * Math.sin(yaw), seat.x, 1.0E-3);
            assertEquals(boat.position.z - 0.6 * Math.cos(yaw), seat.z, 1.0E-3);
            tracked.onMovement(f.player, true);
            assertEquals(boat.yaw, tracked.interpYaw, 1.0E-3);
        }
    }

    private static Vec3 position(ClientboundMoveVehicle move) {
        return new Vec3(move.position().x(), move.position().y(), move.position().z());
    }

    /**
     * A 26.3 client paddles a boat forward on still water while its earlier turn dies down: each MoveVehicle the client
     * sent, its rider Rot and the boat's yaw, from the water's resting height on.
     */
    private static final class OnWater {
        static final double Y = 62.52326431274413;
        static final Vec3[] AT = {
            new Vec3(9.910381698501055, Y, 4.485536861474969),
            new Vec3(9.817162241290475, Y, 4.71354385663642),
            new Vec3(9.751998732646712, Y, 4.9540918678737),
            new Vec3(9.714520948323866, Y, 5.204524098548291),
            new Vec3(9.704064066755109, Y, 5.462445572348088),
            new Vec3(9.719739958213722, Y, 5.725729959183269),
            new Vec3(9.760496811378403, Y, 5.9925163326233815),
            new Vec3(9.825173352308639, Y, 6.261194310172868),
        };
        static final float[] YAW = {
            -378.486083984375F, -383.4571228027344F, -387.9310607910156F, -391.9576110839844F,
            -395.5815124511719F, -398.843017578125F, -401.77838134765625F, -404.4201965332031F,
        };
        static final float[][] LOOK = {
            {Float.NaN, Float.NaN}, {Float.NaN, Float.NaN},
            {-401.4100036621094F, 23.982622146606445F}, {-403.7683410644531F, 24.249536514282227F},
            {-405.4571228027344F, 24.6499080657959F}, {-407.784423828125F, 24.78336524963379F},
            {-410.052490234375F, 24.91682243347168F}, {-411.1595458984375F, 25.05027961730957F},
        };
        // The server's tracked transform of the boat when the passenger boards, and the resync's target.
        static final Vec3 TRACKED = AT[0];
        static final float TRACKED_YAW = -18.486083984375F;
        static final Vec3[] AFTER = {
            new Vec3(9.924627108019536, Y, 4.522912870402791),
            new Vec3(9.953077142983716, Y, 4.593370005397645),
            new Vec3(9.99554132147091, Y, 4.693053340052927),
            new Vec3(10.051705844061075, Y, 4.818514537013584),
            new Vec3(10.121167252876603, Y, 4.966673867544955),
            new Vec3(10.203455145614157, Y, 5.134786666170328),
            new Vec3(10.298048745733013, Y, 5.320413087691463),
        };
        static final float[] AFTER_YAW = {
            -20.86371612548828F, -23.003585815429688F, -24.929468154907227F, -26.662761688232422F,
            -28.222726821899414F, -29.626693725585938F, -30.8902645111084F,
        };
        static final float[][] AFTER_LOOK = {
            {-410.80126953125F, 25.117008209228516F}, {-410.0050964355469F, 25.18373680114746F},
            {-409.6622009277344F, 24.91682243347168F}, {-407.05810546875F, 24.516450881958008F},
            {-405.2816467285156F, 23.78243637084961F}, {-405.4844970703125F, 23.515522003173828F},
            {-404.07891845703125F, 23.78243637084961F},
        };
    }

    /** One client tick: the rider's Rot at {@code look}, then the boat's MoveVehicle, then the tick end. */
    private static PacketReceiveEvent<ServerboundMoveVehicle> driveLooking(
            JavaTickFixture f, Vec3 to, float boatYaw, float[] look) {
        var rot = new ServerboundMovePlayer(0, 0, 0, look[0], look[1], false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        PacketReceiveEvent<ServerboundMoveVehicle> move = f.moveVehicle(to, boatYaw, 0, false);
        f.tickEnd();
        return move;
    }

    /** {@code boat}'s next tick with forward held, which must land where the client's boat did. */
    private static void assertTicksTo(VanillaBoat boat, Vec3 at, float yaw, String where) {
        boat.tick(FORWARD);
        assertEquals(at.x, boat.position.x, 1.0E-9, where);
        assertEquals(at.y, boat.position.y, 1.0E-9, where);
        assertEquals(at.z, boat.position.z, 1.0E-9, where);
        assertEquals(yaw, boat.yaw, where);
        boat.position = at;
    }

    /**
     * The boat on water, driven through the client's ticks before the mount resync reaches it; then the passenger
     * boards. Returns the resync's MoveVehicle, not yet echoed.
     */
    private static ClientboundMoveVehicle boardOnWater(JavaTickFixture f, VanillaBoat boat) throws Exception {
        for (int x = -55; x <= -53; x++) {
            for (int z = 11; z <= 13; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
        }
        f.water(new BlockPos(2, 62, -4), new BlockPos(18, 62, 14));
        f.input(FORWARD);
        f.tickEnd();
        for (int row = 2; row < OnWater.AT.length; row++) {
            assertTicksTo(boat, OnWater.AT[row], OnWater.YAW[row], "row " + row);
            PacketReceiveEvent<ServerboundMoveVehicle> move =
                    driveLooking(f, OnWater.AT[row], OnWater.YAW[row], OnWater.LOOK[row]);
            assertClose(last(f), "row " + row);
            assertEquals(OnWater.YAW[row], move.getPacket().yaw(), "row " + row);
        }
        f.player.compensatedEntities.addEntity(PASSENGER, EntityTypeIds.ZOMBIE, boat.position, 0, 0, 0);
        f.player.compensatedEntities.serverPositionsMap.put(
                BOAT,
                new TrackerData(
                        OnWater.TRACKED.x,
                        OnWater.TRACKED.y,
                        OnWater.TRACKED.z,
                        OnWater.TRACKED_YAW,
                        0,
                        EntityTypeIds.OAK_BOAT,
                        0));
        var packet = new ClientboundSetPassengers(BOAT, List.of(f.player.entityID, PASSENGER));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        ClientboundMoveVehicle resync = event.writesAfter().stream()
                .map(CultWrite::packet)
                .filter(ClientboundMoveVehicle.class::isInstance)
                .map(ClientboundMoveVehicle.class::cast)
                .findFirst()
                .orElseThrow();
        assertEquals(OnWater.TRACKED_YAW, resync.yaw());
        return resync;
    }

    private static JavaTickFixture onWater(VanillaBoat boat) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_26_3);
        f.player.checkManager.getCheck(VehicleOffset.class).setEnabled(true);
        f.place(OnWater.AT[1], boat.velocity);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, OnWater.AT[1], OnWater.YAW[1], 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(boat.velocity);
        f.player.xRot = OnWater.YAW[1];
        f.player.yRot = 0;
        f.player.boatYawBeforeTurn = OnWater.YAW[1];
        // A boat the client has driven for ticks: its controlled instance keeps the turn and the water status.
        JavaTickFixture.setField(
                BoatData.class, f.player.boatData, "controlledBoat", f.player.compensatedEntities.getEntity(BOAT));
        f.player.boatData.deltaRotation = boat.deltaRotation;
        f.player.boatData.status = BoatEntityStatus.IN_WATER;
        return f;
    }

    private static VanillaBoat recordedBoat() {
        VanillaBoat boat = new VanillaBoat(OnWater.AT[1], OnWater.YAW[1], 0.0F, 62);
        boat.velocity = OnWater.AT[1].subtract(OnWater.AT[0]);
        // The one float turn whose AbstractBoat#floatBoat decay gives every yaw the client sent, before and after.
        boat.deltaRotation = -4.971039295196533F;
        return boat;
    }

    /** The same ride, the client's boat turning on from the yaw it had before the resync after echoing the snap. */
    @Test
    void aBoatOnWaterTurnedOnFromTheYawBeforeTheMountResyncIsRejected() throws Exception {
        VanillaBoat boat = recordedBoat();
        try (JavaTickFixture f = onWater(boat)) {
            ClientboundMoveVehicle resync = boardOnWater(f, boat);
            f.moveVehicle(position(resync), resync.yaw(), 0, false);
            f.pongThrough(f.player.lastTransactionSent.get());
            boat.position = position(resync);
            boat.velocity = Vec3.ZERO;
            boolean rejected = false;
            for (int row = 0; row < OnWater.AFTER.length && !rejected; row++) {
                boat.tick(FORWARD);
                PacketReceiveEvent<ServerboundMoveVehicle> move =
                        driveLooking(f, boat.position, boat.yaw, OnWater.AFTER_LOOK[row]);
                assertNotEquals(boat.yaw, move.getPacket().yaw(), "row " + row + " forwarded the claimed yaw");
                PredictionResult result = last(f);
                rejected = !result.isExempt()
                        && result.getFlags().stream()
                                .anyMatch(flag -> flag.getCheck().getCheckName().equals("VehicleOffset"));
            }
            assertTrue(rejected, "VehicleOffset never flagged the turn from the yaw before the snap");
        }
    }

    /** An echo of the mount resync that claims another yaw reaches the server with the yaw the client snapped to. */
    @Test
    void aMountResyncEchoClaimingAnotherYawIsForwardedWithTheSnappedYaw() throws Exception {
        try (JavaTickFixture f = driver(ClientVersion.V_26_3, GROUND, 0)) {
            VanillaBoat boat = new VanillaBoat(GROUND, 0, 0.6F, Integer.MIN_VALUE);
            ClientboundMoveVehicle resync = boardWhileTurning(f, boat);
            PacketReceiveEvent<ServerboundMoveVehicle> echo =
                    f.moveVehicle(position(resync), resync.yaw() + 40.0F, 0, true);
            assertFalse(echo.isCancelled());
            assertEquals(resync.yaw(), echo.getPacket().yaw());
            assertEquals(resync.yaw(), f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
        }
    }

    /**
     * Drives {@code boat} on stone holding forward and left, then the server sends a MoveVehicle at the boat's own
     * position with a yaw 45 degrees off the boat's. The client sets that yaw, modulo 360, only when {@code snaps}, and
     * echoes the boat's yaw. Returns the echo.
     */
    private static PacketReceiveEvent<ServerboundMoveVehicle> moveInPlace(
            JavaTickFixture f, VanillaBoat boat, boolean snaps) throws Exception {
        f.fixture.registrar.register(routes -> routes.send(
                ClientboundPackets.MOVE_VEHICLE,
                PacketListenerPriority.LOW,
                (event, player, packet) -> new PacketServerTeleport().onMoveVehicle(event, player, packet)));
        floor(f, BlockIds.STONE.defaultState());
        f.input(FORWARD_LEFT);
        f.tickEnd();
        driveHonestly(f, boat, held(FORWARD_LEFT, 20), "before");
        float packetYaw = boat.yaw + 45.0F;
        f.serverMoveVehicle(boat.position, packetYaw, 0);
        if (snaps) boat.yaw = packetYaw % 360.0F;
        PacketReceiveEvent<ServerboundMoveVehicle> echo = f.moveVehicle(boat.position, boat.yaw, 0, true);
        assertFalse(echo.isCancelled());
        f.pongThrough(f.player.lastTransactionSent.get());
        return echo;
    }

    private static void assertTurnsFromItsYawAfterAMoveInPlace(ClientVersion version, boolean snaps) throws Exception {
        try (JavaTickFixture f = driver(version, GROUND, 0)) {
            VanillaBoat boat = new VanillaBoat(GROUND, 0, 0.6F, Integer.MIN_VALUE);
            PacketReceiveEvent<ServerboundMoveVehicle> echo = moveInPlace(f, boat, snaps);
            assertEquals(boat.yaw, echo.getPacket().yaw());
            assertEquals(boat.yaw, f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
            assertEquals(boat.yaw, f.player.boatYawBeforeTurn);
            driveHonestly(f, boat, held(FORWARD_LEFT, 6), "after the move");
        }
    }

    /**
     * ClientPacketListener#handleMoveVehicle leaves a boat within 1.0E-5 of the packet's target where it is with its
     * own yaw, and ServerboundMoveVehiclePacket#fromEntity echoes that yaw: Entity#lerpTargetX/Y/Z in 1.21.2 to 1.21.4,
     * the interpolation or position from 1.21.5. The next AbstractBoat#controlBoat turns the boat from its own yaw.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_4", "V_1_21_5", "V_1_21_9", "V_1_21_11", "V_26_3"})
    void aServerVehicleMoveAtTheBoatsOwnPositionLeavesItsYaw(ClientVersion version) throws Exception {
        assertTurnsFromItsYawAfterAMoveInPlace(version, false);
    }

    /**
     * The 1.14.4 to 1.21.1 ClientPacketListener#handleMoveVehicle calls Entity#absMoveTo with the packet's yaw without
     * comparing positions, so a MoveVehicle at the boat's own position sets its yaw, which the echo carries and the
     * next AbstractBoat#controlBoat turns from.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_14_4", "V_1_20_5", "V_1_21"})
    void aServerVehicleMoveAtTheBoatsOwnPositionSetsItsYawBefore1_21_2(ClientVersion version) throws Exception {
        assertTurnsFromItsYawAfterAMoveInPlace(version, true);
    }
}
