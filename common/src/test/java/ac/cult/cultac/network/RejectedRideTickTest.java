package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.VehicleTimer;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * LocalPlayer#tick sends a rider's Rot and its vehicle's move once a client tick, ahead of the tick end. A timer that
 * rejects that end leaves both as they are, and the rider's next packets are its next tick's.
 */
class RejectedRideTickTest {
    private static final int HORSE = 100;
    private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final double GROUNDED_Y = -0.0784000015258789;
    private static final long TICK_NANOS = 50_000_000L;

    private static Stream<ClientVersion> versions() {
        return Stream.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);
    }

    /** A move without a Rot, while the client may still be mounting, is a tick's own. */
    @ParameterizedTest
    @MethodSource("versions")
    void everyVehicleMoveAfterARejectedTickEndIsCharged(ClientVersion version) throws Exception {
        for (boolean rot : new boolean[] {false, true}) {
            try (JavaTickFixture f = mount(version)) {
                Charges charges = new Charges(f);
                for (int tick = 0; tick < 4; tick++) {
                    if (rot) rot(f);
                    assertFalse(move(f, AT).isCancelled(), "move " + tick + ", with a Rot: " + rot);
                    rejectedTickEnd(f);
                }
                assertEquals(4, charges.vehicleTimer(), "VehicleTimer, with a Rot: " + rot);
                assertEquals(4, charges.dumbTimer(), "DumbTimer, with a Rot: " + rot);
            }
        }
    }

    /** A second of riding at the client's pace, with one rejected tick, or a stall whose ticks arrive at once. */
    @ParameterizedTest
    @MethodSource("versions")
    void aRiderAtTheClientsPaceIsNotFlaggedForItsRejectedTicks(ClientVersion version) throws Exception {
        for (int rejected : new int[] {1, 4}) {
            try (JavaTickFixture f = mount(version)) {
                VehicleTimer vehicle = f.player.checkManager.getCheck(VehicleTimer.class);
                vehicle.setEnabled(true);
                f.resetTimerBalances();
                setTimer(vehicle, "timerBalanceRealTime", System.nanoTime() - TICK_NANOS);
                setTimer(vehicle, "knownPlayerClockTime", System.nanoTime() - 60_000_000_000L);
                for (int tick = 0; tick < 20; tick++) {
                    pass(vehicle, tick == 8 ? rejected : tick > 8 && tick < 8 + rejected ? 0 : 1);
                    rot(f);
                    assertFalse(move(f, AT).isCancelled(), rejected + " rejected, tick " + tick);
                    if (tick >= 8 && tick < 8 + rejected) rejectedTickEnd(f);
                    else f.tickEnd();
                }
                assertEquals(0, vehicle.getViolations(), rejected + " rejected");
                assertEquals(rejected, f.player.checkManager.getCheck(TimerCheck.class).getViolations());
                assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            }
        }
    }

    /** Past the mount, only a move right after the tick's Rot is LocalPlayer#tick's. */
    @ParameterizedTest
    @MethodSource("versions")
    void aRotOfARejectedTickCoversNoMoveOfTheNext(ClientVersion version) throws Exception {
        try (JavaTickFixture f = mount(version)) {
            for (int tick = 0; tick < 20; tick++) tick(f, AT);
            rot(f);
            assertFalse(move(f, AT).isCancelled());
            rejectedTickEnd(f);
            assertTrue(move(f, AT).isCancelled(), "a move without a Rot was a tick's own");
        }
    }

    /**
     * ServerboundMoveVehiclePacket#fromEntity reports the target of a horse's path while the path runs, which it does
     * for three client ticks after the server's teleport. The first travel after it meets no floor.
     */
    @ParameterizedTest
    @MethodSource("versions")
    void aHorseReportsItsTeleportsTargetPastARejectedTick(ClientVersion version) throws Exception {
        for (Set<Integer> rejected : PATH_REJECTIONS) followPath(version, rejected, false);
    }

    /** The horse travels on its rider's keys during the path too, and each travel moves the path's target along. */
    @ParameterizedTest
    @MethodSource("versions")
    void aWalkingHorseReportsItsTeleportsMovedTargetPastARejectedTick(ClientVersion version) throws Exception {
        for (Set<Integer> rejected : PATH_REJECTIONS) followPath(version, rejected, true);
    }

    private static final List<Set<Integer>> PATH_REJECTIONS =
            List.of(Set.of(), Set.of(0), Set.of(1), Set.of(2), Set.of(0, 1), Set.of(1, 2), Set.of(2, 3));

    private static void followPath(ClientVersion version, Set<Integer> rejected, boolean walks) throws Exception {
        try (JavaTickFixture f = mount(version)) {
            for (int tick = 0; tick < 19; tick++) tick(f, AT);
            if (walks) f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            tick(f, AT);
            double target = AT.z + 0.6;
            teleportHorse(f, HORSE, new Vec3(AT.x, AT.y, target));
            double z = AT.z;
            double last = z;
            double velocity = 0;
            for (int tick = 0; tick < 6; tick++) {
                if (tick < 3) {
                    // AbstractInterpolationHandler#interpolate
                    target += z - last;
                    z += (target - z) / (3 - tick);
                    last = z;
                }
                // LivingEntity#travelInAir: the first tick, with no fall to stop, leaves the ground for the second,
                // whose drag the third carries.
                double friction = tick == 2 ? 0.91F : 0.6F * 0.91F;
                double input = !walks ? 0 : 0.98F * (tick == 1 ? 0.225F * 0.1F : 0.225F);
                velocity = velocity * friction + input;
                z += velocity;
                rot(f);
                f.moveVehicle(new Vec3(AT.x, AT.y, tick < 2 ? target : z), 0, 0, tick > 0);
                var prediction = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                if (rejected.contains(tick)) rejectedTickEnd(f);
                else f.tickEnd();
                String at = "walks " + walks + ", rejected " + rejected + ", tick " + tick;
                assertTrue(
                        !prediction.hasEffectiveFlags() && !prediction.isExempt(),
                        at + ": " + JavaTickFixture.describe(prediction));
                assertEquals(
                        tick < 2, horse(f).newPacketLocation.hasActiveInterpolationTarget(), "path running, " + at);
            }
        }
    }

    /** Pig#tickRidden advances the steering boost in every client tick, ahead of the speed it travels with. */
    @ParameterizedTest
    @MethodSource("versions")
    void aSteeredPigsBoostRunsOnAfterARejectedTick(ClientVersion version) throws Exception {
        for (boolean rejected : new boolean[] {false, true}) {
            try (JavaTickFixture f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                f.place(AT, Vec3.ZERO);
                f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.PIG, AT, 0, 0, 0);
                var pig = (PacketEntityRideable) f.player.compensatedEntities.getEntity(HORSE);
                pig.onGround = true;
                pig.hasSaddle = true;
                f.player
                        .getInventory()
                        .inventory
                        .setHeldItem(ItemUtil.modelItems().stack("minecraft:carrot_on_a_stick", 1));
                f.setPassengers(HORSE, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, GROUNDED_Y, 0));
                f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
                pig.boost.onSynced(20, false);
                double z = AT.z;
                double speed = 0;
                for (int tick = 1; tick <= 3; tick++) {
                    float boost = 1.0F + 1.15F * VanillaMath.sin(version, (float) tick / 20 * (float) Math.PI);
                    speed = speed * (0.6F * 0.91F)
                            + (float) (0.25D * 0.225D * (double) boost) * (0.21600002F / (0.6F * 0.6F * 0.6F));
                    z += speed;
                    rot(f);
                    move(f, new Vec3(AT.x, AT.y, z));
                    var prediction = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                    assertEquals(boost, pig.boost.factor(version), "rejected " + rejected + ", tick " + tick);
                    JavaTickFixture.assertVehicleExact(prediction, tick);
                    if (rejected && tick == 1) rejectedTickEnd(f);
                    else f.tickEnd();
                }
            }
        }
    }

    /** The timer rejects the pig's move of a tick, in which Pig#tickRidden advanced the boost all the same. */
    @ParameterizedTest
    @MethodSource("versions")
    void aSteeredPigsBoostRunsOnThroughARejectedMove(ClientVersion version) throws Exception {
        for (int moves : new int[] {1, 3}) {
            try (JavaTickFixture f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
                f.place(AT, Vec3.ZERO);
                f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.PIG, AT, 0, 0, 0);
                var pig = (PacketEntityRideable) f.player.compensatedEntities.getEntity(HORSE);
                pig.onGround = true;
                pig.hasSaddle = true;
                f.player
                        .getInventory()
                        .inventory
                        .setHeldItem(ItemUtil.modelItems().stack("minecraft:carrot_on_a_stick", 1));
                f.setPassengers(HORSE, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                pig.boost.onSynced(20, false);
                VehicleTimer timer = f.player.checkManager.getCheck(VehicleTimer.class);
                for (int tick = 1; tick <= 3; tick++) {
                    for (int sent = 0; sent < (tick == 2 ? moves : 1); sent++) {
                        rot(f);
                        if (tick == 2) {
                            timer.onRejectedTickEnd();
                            timer.setEnabled(true);
                            setTimer(timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
                        }
                        var event = move(f, AT);
                        if (tick == 2) assertTrue(event.isCancelled(), "the move was accepted");
                        timer.setEnabled(false);
                    }
                    f.tickEnd();
                    assertEquals(
                            1.0F + 1.15F * VanillaMath.sin(version, (float) tick / 20 * (float) Math.PI),
                            pig.boost.factor(version),
                            moves + " moves, tick " + tick);
                }
            }
        }
    }

    /** The five client ticks after a mount end with the fifth the client ran. */
    @ParameterizedTest
    @MethodSource("versions")
    void theTicksAfterAMountCountRejectedOnes(ClientVersion version) throws Exception {
        for (int rejected = 0; rejected <= 3; rejected++) {
            try (JavaTickFixture f = mount(version)) {
                var vehicles = f.player.compensatedEntities.vehicles;
                // The mount's own tick ended in the fixture.
                for (int tick = 1; tick < 5; tick++) {
                    assertTrue(vehicles.isVehicleSwitchBufferActiveFor(horse(f)), rejected + ", tick " + tick);
                    rot(f);
                    move(f, AT);
                    if (tick <= rejected) rejectedTickEnd(f);
                    else f.tickEnd();
                }
                assertFalse(vehicles.isVehicleSwitchBufferActiveFor(horse(f)), rejected + " rejected");
            }
        }
    }

    /** What a tick may spend after a mount is a client tick's: the one after a rejected tick has its own. */
    @ParameterizedTest
    @MethodSource("versions")
    void theTickAfterARejectedOneMaySpendItsOwnShareAfterAMount(ClientVersion version) throws Exception {
        double[] spent = new double[2];
        for (int run = 0; run < 2; run++) {
            try (JavaTickFixture f = mount(version)) {
                var vehicles = f.player.compensatedEntities.vehicles;
                JavaTickFixture.setField(CompensatedVehicleState.class, vehicles, "vehicleSwitchBuffer", 0.2D);
                // Each move is 0.02 to 0.05 off the horse's own.
                rot(f);
                move(f, AT.add(0.265, 0, 0));
                if (run == 1) rejectedTickEnd(f);
                else f.tickEnd();
                rot(f);
                move(f, AT.add(0.265 + 0.4, 0, 0));
                assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "rejected " + run);
                spent[run] = 0.2D
                        - (double) field(CompensatedVehicleState.class, "vehicleSwitchBuffer")
                                .get(vehicles);
            }
        }
        assertTrue(spent[0] > 0.05D, "one tick's share covers both: " + spent[0]);
        assertEquals(spent[0], spent[1], 1.0E-9);
    }

    /** The path of the horse the player steers and that of a horse beside it both take one step in a rejected tick. */
    @ParameterizedTest
    @MethodSource("versions")
    void aRejectedTickStepsTheRidersHorseAndTheOneBesideItOnce(ClientVersion version) throws Exception {
        List<String> accepted = horsePaths(version, -1);
        for (int rejected = 0; rejected < 3; rejected++)
            assertEquals(accepted, horsePaths(version, rejected), "rejected " + rejected);
    }

    private static List<String> horsePaths(ClientVersion version, int rejected) throws Exception {
        try (JavaTickFixture f = mount(version)) {
            Vec3 beside = AT.add(3, 0, 0);
            f.addEntity(HORSE + 1, "minecraft:horse", beside);
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 20; tick++) tick(f, AT);
            Vec3 target = AT.add(0, 0, 0.6);
            teleportHorse(f, HORSE, target);
            teleportHorse(f, HORSE + 1, beside.add(0, 0, 0.6));
            List<String> paths = new ArrayList<>();
            for (int tick = 0; tick < 4; tick++) {
                rot(f);
                f.moveVehicle(target, 0, 0, tick > 0);
                if (tick == rejected) rejectedTickEnd(f);
                else f.tickEnd();
                PacketEntity other = f.player.compensatedEntities.getEntity(HORSE + 1);
                paths.add(horse(f).newPacketLocation.hasActiveInterpolationTarget() + " "
                        + horse(f).clientPhysicalPosition + " " + other.clientPhysicalPosition);
            }
            return paths;
        }
    }

    /** A tick without a vehicle move leaves a vehicle the server moves where the server put it. */
    @ParameterizedTest
    @MethodSource("versions")
    void aVehicleMoveEndsWithItsRejectedTick(ClientVersion version) throws Exception {
        try (JavaTickFixture f = mount(version)) {
            rot(f);
            move(f, AT);
            assertTrue(f.player.packetStateData.vehicleMovedThisClientTick);
            rejectedTickEnd(f);
            assertFalse(f.player.packetStateData.vehicleMovedThisClientTick);
        }
    }

    /** ClientLevel#tickTime runs in every client tick, and Camel#getBodyAnchorAnimationYOffset reads that time. */
    @ParameterizedTest
    @MethodSource("versions")
    void theSeatOnACamelThatStandsUpRisesInARejectedTick(ClientVersion version) throws Exception {
        try (JavaTickFixture accepted = passenger(version, "camel");
                JavaTickFixture rejected = passenger(version, "camel")) {
            for (var f : List.of(accepted, rejected))
                ((PacketEntityCamel) vehicle(f)).lastPoseChangeTick = f.player.compensatedWorld.clientGameTime() - 20;
            double lowest = Double.POSITIVE_INFINITY;
            for (int tick = 0; tick < 40; tick++) {
                rot(accepted);
                accepted.tickEnd();
                rot(rejected);
                if (tick == 5) rejectedTickEnd(rejected);
                else rejected.tickEnd();
                Vec3 seat = accepted.player.compensatedEntities.lastRideTickSeat();
                assertEquals(seat, rejected.player.compensatedEntities.lastRideTickSeat(), "tick " + tick);
                lowest = Math.min(lowest, seat.y);
            }
            double highest = accepted.player.compensatedEntities.lastRideTickSeat().y;
            assertTrue(highest - lowest > 0.5, "the camel did not stand up: " + lowest + " to " + highest);
        }
    }

    /** The rider of a vehicle the server moves toward {@link #AT} and a little on. */
    private static JavaTickFixture passenger(ClientVersion version, String type) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        // Past the time a camel takes to stand up after it spawned.
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(24_000L, Map.of()));
        f.place(AT, Vec3.ZERO);
        f.addEntity(HORSE, "minecraft:" + type, AT);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(f.player.sendTrailingTransaction());
        for (int tick = 0; tick < 3; tick++) {
            rot(f);
            f.tickEnd();
        }
        teleportHorse(f, HORSE, AT.add(0.4, 0, 0.8));
        return f;
    }

    private static PacketEntity vehicle(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(HORSE);
    }

    /** Camel#isInPoseTransition ends after 52 ticks of ClientLevel#tickTime, the rejected ones among them. */
    @ParameterizedTest
    @MethodSource("versions")
    void aCamelThatStoodUpWalksInTheTickItsTransitionEnds(ClientVersion version) throws Exception {
        for (int rejected = -1; rejected < 5; rejected++) {
            try (JavaTickFixture f = standingUp(version, 49)) {
                f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
                Vec3 at = AT;
                double speed = 0;
                for (int tick = 0; tick < 7; tick++) {
                    if (tick >= 3) speed = speed * (0.6F * 0.91F) + 0.98F * 0.09F;
                    at = at.add(0, 0, speed);
                    rot(f);
                    move(f, at);
                    var prediction = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                    if (tick == rejected) rejectedTickEnd(f);
                    else f.tickEnd();
                    double offset = prediction.getTarget()
                            .subtract(prediction.getAcceptedClosestToTarget())
                            .length();
                    assertTrue(
                            offset < 1.0E-5 && !prediction.hasEffectiveFlags() && !prediction.isExempt(),
                            "rejected " + rejected + ", tick " + tick + ": " + JavaTickFixture.describe(prediction));
                }
            }
        }
    }

    /** The rider of a saddled camel that began to stand up {@code ticks} client ticks ago. */
    private static JavaTickFixture standingUp(ClientVersion version, int ticks) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(24_000L, Map.of()));
        f.place(AT, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.CAMEL, AT, 0, 0, 0);
        f.player.compensatedEntities.serverPositionsMap.put(
                HORSE, new TrackerData(AT.x, AT.y, AT.z, 0, 0, EntityTypeIds.CAMEL, 0));
        horse(f).hasSaddle = true;
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(f.player.sendTrailingTransaction());
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, GROUNDED_Y, 0));
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        horse(f).onGround = true;
        ((PacketEntityCamel) horse(f)).lastPoseChangeTick = f.player.compensatedWorld.clientGameTime() - ticks;
        return f;
    }

    private static JavaTickFixture mount(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(
                switch (version) {
                    case V_1_21_11 -> ProtocolVersion.V1_21_11;
                    case V_26_2 -> ProtocolVersion.V26_2;
                    default -> ProtocolVersion.MODEL;
                },
                version);
        f.place(AT, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, AT, 0, 0, 0);
        f.player.compensatedEntities.serverPositionsMap.put(
                HORSE, new TrackerData(AT.x, AT.y, AT.z, 0, 0, EntityTypeIds.HORSE, 0));
        horse(f).hasSaddle = true;
        horse(f).isTame = true;
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(f.player.sendTrailingTransaction());
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, GROUNDED_Y, 0));
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        horse(f).onGround = true;
        return f;
    }

    private static PacketEntityHorse horse(JavaTickFixture f) {
        return (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
    }

    private static void tick(JavaTickFixture f, Vec3 at) {
        rot(f);
        move(f, at);
        f.tickEnd();
    }

    private static void rot(JavaTickFixture f) {
        var packet = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
    }

    private static PacketReceiveEvent<ServerboundMoveVehicle> move(JavaTickFixture f, Vec3 at) {
        return f.moveVehicle(at, 0, 0, true);
    }

    private static void teleportHorse(JavaTickFixture f, int horse, Vec3 to) {
        var packet = new ClientboundTeleportEntity(
                horse, new Vec3d(to.x, to.y, to.z), Vec3d.ZERO, 0, 0, Set.of(), true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** TimerCheck counts a ridden tick at its end, so it rejects the end of a tick whose move it accepted. */
    private static void rejectedTickEnd(JavaTickFixture f) throws Exception {
        TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
        int ticks = f.player.packetStateData.acceptedClientTick;
        timer.setEnabled(true);
        setTimer(timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        f.tickEnd();
        timer.setEnabled(false);
        setTimer(timer, "timerBalanceRealTime", System.nanoTime() - 10_000_000_000L);
        assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
    }

    /** Lets {@code ticks} client ticks of time pass for {@code timer}, which reads the real clock. */
    private static void pass(AbstractTimerCheck timer, int ticks) throws Exception {
        long balance = (long) field(AbstractTimerCheck.class, "timerBalanceRealTime").get(timer);
        setTimer(timer, "timerBalanceRealTime", balance - ticks * TICK_NANOS);
    }

    private static void setTimer(AbstractTimerCheck timer, String name, long value) throws Exception {
        JavaTickFixture.setField(AbstractTimerCheck.class, timer, name, value);
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** The client ticks both timers charged since, each far below its limit. */
    private static final class Charges {
        private final VehicleTimer vehicle;
        private final DumbTimer dumb;
        private final long vehicleStart = System.nanoTime() - 10_000_000_000L;
        private final double dumbStart = vehicleStart;

        Charges(JavaTickFixture f) throws Exception {
            vehicle = f.player.checkManager.getCheck(VehicleTimer.class);
            dumb = f.player.checkManager.getListener(DumbTimer.class);
            vehicle.setEnabled(true);
            setTimer(vehicle, "timerBalanceRealTime", vehicleStart);
            for (String clock : new String[] {"knownPlayerClockTime", "lastMovementPlayerClock"})
                setTimer(vehicle, clock, System.nanoTime() - 60_000_000_000L);
            JavaTickFixture.setField(DumbTimer.class, dumb, "limitAbuseOverPing", -1L);
            JavaTickFixture.setField(DumbTimer.class, dumb, "balance", dumbStart);
        }

        long vehicleTimer() throws Exception {
            long balance = (long) field(AbstractTimerCheck.class, "timerBalanceRealTime").get(vehicle);
            return Math.round((balance - vehicleStart) / (double) TICK_NANOS);
        }

        long dumbTimer() throws Exception {
            return Math.round(((double) field(DumbTimer.class, "balance").get(dumb) - dumbStart) / 45e6);
        }
    }
}
