package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayDeque;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.DoublePredicate;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A rider steers a saddled pig or strider only while it holds the item on a stick, and LocalPlayer#sendChanges sends
 * a MoveVehicle only in the ticks that steer. In between the client follows the server's moves of the mount and damps
 * its delta movement, and the next steered tick goes on from there: along the server path while a step is left, whose
 * target the move then names. A hotbar key is claimed with the next tick, the mouse wheel changes the slot between two
 * ticks.
 */
class ItemSteeredMountRegainTest {
    private static final int MOUNT = 100;
    private static final int STICK = 0;
    private static final int SWORD = 1;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, -6.5);
    /** The y LivingEntity#travelInAir leaves a mount that stands on the floor. */
    private static final double GROUNDED_Y = (0.0 - 0.08) * 0.98F;

    private enum Hand {
        /** Changed and claimed at the start of the tick that uses it. */
        CLAIMED,
        /** Changed by a key within the tick, which the next tick claims. */
        KEY,
        /** Scrolled before or after any packet handled between two ticks. */
        WHEEL
    }

    /** The path a mount follows along z on its client. */
    private interface Path {
        boolean active();

        double target();

        /** Entity#moveOrInterpolateTo from the mount's place {@code z}. */
        void follow(double z, double to);

        /** One client tick's step of a mount that stands at {@code z}; where it ends. */
        double step(double z);

        void cancel();
    }

    /** InterpolationHandler up to 26.2: three steps to the target last named. */
    private static final class LerpPath implements Path {
        private final DoublePredicate free;
        private double target;
        private double last;
        private int steps;

        LerpPath(DoublePredicate free) {
            this.free = free;
        }

        @Override
        public boolean active() {
            return steps > 0;
        }

        @Override
        public double target() {
            return target;
        }

        @Override
        public void follow(double z, double to) {
            if (steps > 0 && target == to) return;
            target = to;
            last = z;
            steps = 3;
        }

        @Override
        public double step(double z) {
            if (free.test(target + (z - last))) target += z - last;
            last = z + 1.0 / steps * (target - z);
            steps--;
            return last;
        }

        @Override
        public void cancel() {
            steps = 0;
        }
    }

    /** SteppedInterpolationHandler from 26.3: every target is walked to in turn. */
    private static final class QueuedPath implements Path {
        private static final int TICKS = 3;

        private final DoublePredicate free;
        private final LinkedList<Double> targets = new LinkedList<>();
        private double target;
        private double last;
        private double from;
        private float ticks;
        private float remaining;
        private float speed = 1;

        QueuedPath(DoublePredicate free) {
            this.free = free;
        }

        @Override
        public boolean active() {
            return !targets.isEmpty();
        }

        @Override
        public double target() {
            return target;
        }

        @Override
        public void follow(double z, double to) {
            if (active() && target == to) return;
            if (!active()) {
                from = z;
                ticks = 1;
            }
            targets.add(to);
            remaining += TICKS;
            target = to;
            last = z;
        }

        @Override
        public double step(double z) {
            double moved = z - last;
            if (moved * moved > 1.0E-5F && free.test(target + moved)) {
                target += moved;
                from += moved;
                targets.replaceAll(to -> to + moved);
            }
            last = next();
            float faster = Math.max(remaining / TICKS, 1.0F);
            speed = speed + 1.0F / TICKS * (faster - speed);
            float taken = 1;
            if (taken * speed < remaining) {
                taken *= speed;
            } else {
                taken = remaining;
                speed = 1;
            }
            ticks += taken;
            remaining -= taken;
            return last;
        }

        private double next() {
            while (active()) {
                if (ticks < TICKS) return from + (double) (ticks / TICKS) * (targets.peek() - from);
                ticks -= TICKS;
                from = targets.poll();
            }
            return target;
        }

        @Override
        public void cancel() {
            targets.clear();
            remaining = 0;
            speed = 1;
        }
    }

    /** SteppedInterpolationHandler from 26.4: every target starts three ticks anew, which share the way left. */
    private static final class WeightedPath implements Path {
        private static final int TICKS = 3;

        private static final class Step {
            double to;
            float weight = TICKS;
        }

        private final DoublePredicate free;
        private final ArrayDeque<Step> steps = new ArrayDeque<>();
        private double target;
        private double last;
        private double at;
        private float total;
        private float remaining;

        WeightedPath(DoublePredicate free) {
            this.free = free;
        }

        @Override
        public boolean active() {
            return !steps.isEmpty();
        }

        @Override
        public double target() {
            return target;
        }

        @Override
        public void follow(double z, double to) {
            if (active() && target == to) return;
            if (!active()) at = z;
            var step = new Step();
            step.to = to;
            steps.add(step);
            total += TICKS;
            remaining = TICKS;
            target = to;
            last = z;
        }

        @Override
        public double step(double z) {
            double moved = z - last;
            if (moved * moved > 1.0E-5F && free.test(target + moved)) {
                target += moved;
                at += moved;
                for (Step step : steps) step.to += moved;
            }
            float spent = total / remaining;
            total -= spent;
            remaining--;
            while (active()) {
                Step step = steps.peek();
                if (spent < step.weight) {
                    at += (double) (spent / step.weight) * (step.to - at);
                    step.weight -= spent;
                    return last = at;
                }
                spent -= step.weight;
                at = steps.poll().to;
            }
            cancel();
            return last = at;
        }

        @Override
        public void cancel() {
            steps.clear();
            total = 0;
            remaining = 0;
        }
    }

    /** A pig or strider on the client from 1.21.11, walking along z over a flat floor up to {@link #wall}. */
    private static final class Mount {
        final double speed;
        final ClientVersion version;
        /** ItemBasedSteering's boost time, or 0 without a boost. */
        int boost;

        int boosted;
        final boolean queues;
        final Path path;
        double z = START.z;
        double y;
        double vz;
        double vy;
        boolean onGround = true;
        boolean steered = true;
        /** Where the rider looks: 0 or 180 degrees, along the z axis. */
        float look;

        float yaw;
        float targetYaw;
        float lastYaw;
        double wall = Double.POSITIVE_INFINITY;

        Mount(double speed, ClientVersion version) {
            this.speed = speed;
            this.version = version;
            queues = version.isNewerThanOrEquals(ClientVersion.V_26_3);
            DoublePredicate free = to -> to <= wall;
            path = version.isNewerThanOrEquals(ClientVersion.V_26_4)
                    ? new WeightedPath(free)
                    : queues ? new QueuedPath(free) : new LerpPath(free);
        }

        void motion(double y, double z) {
            vy = y;
            vz = z;
        }

        void sync(double to, boolean ground) {
            if (steered) return;
            path.follow(z, to);
            targetYaw = 0;
            lastYaw = yaw;
            onGround = ground;
        }

        /** ClientPacketListener#handleMoveVehicle; what it answers. */
        double correct(double to) {
            if (Math.abs(to - report()) > 1.0E-5F) {
                path.cancel();
                z = to;
            }
            return report();
        }

        /** LivingEntity#aiStep: the path's step or the damping, then travelRidden when the rider holds the stick. */
        void tick(boolean steers) {
            steered = steers;
            boolean stepped = path.active();
            if (stepped) {
                targetYaw += yaw - lastYaw;
                z = path.step(z);
                lastYaw = yaw;
            } else {
                path.cancel();
            }
            // Entity#commonTick steps the path before LivingEntity#aiStep asks for it from 26.3.
            if (!(queues ? path.active() : stepped) && !steers) {
                vz *= 0.98;
                vy *= 0.98;
            }
            if (Math.abs(vz) < 0.003) vz = 0;
            if (Math.abs(vy) < 0.003) vy = 0;
            if (!steers) return;
            if (boost > 0 && boosted++ > boost) boost = 0;
            yaw = look;
            boolean grounded = onGround;
            float accel = look == 0 ? accel() : -accel();
            vz += grounded ? accel * (0.21600002F / (0.6F * 0.6F * 0.6F)) : accel * 0.1F;
            if (z + vz > wall) {
                z = wall;
                vz = 0;
            } else {
                z += vz;
            }
            onGround = vy < 0;
            if (onGround) vy = 0;
            vz *= grounded ? 0.6F * 0.91F : 0.91F;
            vy = (vy - 0.08) * 0.98F;
        }

        /** Pig and Strider#getRiddenSpeed. */
        float accel() {
            float factor = boost > 0
                    ? 1.0F + 1.15F * VanillaMath.sin(version, (float) boosted / boost * (float) Math.PI)
                    : 1.0F;
            return (float) (speed * factor);
        }

        double report() {
            return path.active() ? path.target() : z;
        }

        /** The yaw beside {@link #report}. */
        float reportYaw() {
            return path.active() ? targetYaw : yaw;
        }
    }

    private static final class Ride implements AutoCloseable {
        final JavaTickFixture f;
        final Mount mount;
        final Hand hand;
        final Random random;
        final ArrayDeque<Runnable> clientHandles = new ArrayDeque<>();
        int held = STICK;
        int sent = STICK;
        int tick;

        Ride(ProtocolVersion protocol, ClientVersion version, String type, Hand hand, long seed) throws Exception {
            f = new JavaTickFixture(protocol, version);
            this.hand = hand;
            random = new Random(seed);
            boolean pig = type.equals("pig");
            // Strider#getRiddenSpeed out of lava, where it is cold: MOVEMENT_SPEED 0.175 less 0.34F of it, times 0.35F.
            mount = new Mount(pig ? 0.25D * 0.225D : (0.175D + 0.175D * -0.34F) * 0.35F, version);
            f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
            f.player.setExperimentalChecks(true);
            for (int x = -2; x <= 3; x++) {
                for (int z = 9; z <= 31; z++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
                }
            }
            for (int i = 0; i < 3; i++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(START, Vec3.ZERO);
            f.player.xRot = 0;
            f.player.yRot = 0;
            f.addEntity(MOUNT, "minecraft:" + type, START);
            f.pongThrough(f.player.lastTransactionSent.get());
            var storage = f.player.getInventory().inventory.getInventoryStorage();
            storage.setItem(
                    Inventory.HOTBAR_OFFSET + STICK,
                    ItemUtil.modelItems()
                            .stack(pig ? "minecraft:carrot_on_a_stick" : "minecraft:warped_fungus_on_a_stick", 1));
            storage.setItem(
                    Inventory.HOTBAR_OFFSET + SWORD, ItemUtil.modelItems().stack("minecraft:iron_sword", 1));
            f.selectHotbarSlot(STICK);
            f.tickEnd();
            saddle();
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.compensatedEntities.getEntity(MOUNT).onGround = true;
            f.setPassengers(MOUNT, List.of(f.player.entityID));
            // The mount's resync: a move_vehicle beside its place and one back, both answered before the ping behind.
            f.pongThrough(f.player.lastTransactionSent.get() - 1);
            f.moveVehicle(START.add(7.0E-6, 7.0E-6, 7.0E-6), 0, 0, true);
            f.moveVehicle(START, 0, 0, true);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        @SuppressWarnings("unchecked")
        private void saddle() {
            var packet = new InventoryPackets.Equipment(
                    MOUNT,
                    List.of(new InventoryPackets.EquipmentEntry(
                            EquipmentSlot.SADDLE, ItemUtil.modelItems().stack("minecraft:saddle", 1))));
            var type = (PacketType<InventoryPackets.Equipment>) TestProtocolRuntime.catalog().stream()
                    .filter(t -> t.recordClass() == InventoryPackets.Equipment.class)
                    .findFirst()
                    .orElseThrow();
            var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
            f.player.packetEntityReplication.onSetEquipment(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }

        void sendMotion(double y, double z) {
            f.entityMotion(MOUNT, new Vec3(0, y, z));
            clientHandles.add(() -> mount.motion(y, z));
        }

        /** ClientPacketListener#handleAddEntityMotion, whoever steers the mount. */
        void sendPush(double z) {
            var packet = new ClientboundAddEntityMotion(MOUNT, vec3d(new Vec3(0, 0, z)));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY_MOTION, packet, false);
            f.player.packetEntityReplication.onAddEntityMotion(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            clientHandles.add(() -> mount.motion(mount.vy, mount.vz + z));
        }

        void sendSync(double z, boolean ground) {
            var packet =
                    new ClientboundEntityPositionSync(MOUNT, new PositionPath.Linear(vec3d(at(z))), 0F, 0F, ground);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            clientHandles.add(() -> mount.sync(z, ground));
        }

        /** The corrections sent from here on; the client handles the motion behind each as any other. */
        ArrayDeque<ClientboundMoveVehicle> captureCorrections() {
            var corrections = new ArrayDeque<ClientboundMoveVehicle>();
            f.fixture.registrar.register(routes -> {
                routes.send(ClientboundPackets.MOVE_VEHICLE, PacketListenerPriority.LOW, (event, player, packet) -> {
                    corrections.add(packet);
                    int before = player.lastTransactionSent.get();
                    if (handlesCorrections) sendCorrection(packet.position().z(), before);
                    new PacketServerTeleport().onMoveVehicle(event, player, packet);
                });
                routes.send(ClientboundPackets.ENTITY_MOTION, PacketListenerPriority.LOW, (event, player, packet) -> {
                    player.packetEntityReplication.onSetEntityMotion(event, player, packet);
                    clientHandles.add(() -> mount.motion(
                            packet.velocity().y(), packet.velocity().z()));
                });
            });
            return corrections;
        }

        void boost(int time) {
            var root = (PacketEntityRideable) f.player.compensatedEntities.getEntity(MOUNT);
            root.boost.onSynced(time, false);
            mount.boost = time;
            mount.boosted = 0;
        }

        /** Whether the client handles the corrections {@link #captureCorrections} sees like any other packet. */
        boolean handlesCorrections;

        /** The client handles a move_vehicle to {@code z}, sent after the ping {@code before}, with the hand it has. */
        void sendCorrection(double z, int before) {
            clientHandles.add(() -> {
                f.pongThrough(Math.max(before, f.player.lastTransactionReceived.get()));
                if (mount.steered) f.moveVehicle(at(mount.correct(z)), 0, 0, mount.onGround);
            });
        }

        /** Seats the rider again; the mount takes the motion sent with it whatever the rider holds. */
        void mountAgain() {
            seatAgain();
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        /** {@link #mountAgain}, before the client answers the pings behind it. */
        void seatAgain() {
            var packet = new ClientboundSetPassengers(MOUNT, List.of(f.player.entityID));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
            f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
            for (var write : event.getWritesAfterSend()) {
                if (write.packet() instanceof ClientboundEntityMotion sent) {
                    mount.motion(sent.velocity().y(), sent.velocity().z());
                }
            }
            event.tasksAfter().forEach(Runnable::run);
        }

        /** One client tick with {@code slot} in hand, whose move only an unanswered correction may withhold. */
        void freeTick(int slot) throws Exception {
            if (tick % 10 == 0) f.resetTimerBalances();
            answer(slot);
            held = slot;
            claim();
            mount.tick(slot == STICK);
            if (slot == STICK) {
                boolean withheld = f.player.getSetbackTeleportUtil().isPendingSetback();
                boolean refused = refuses(mount.report());
                if (!withheld) {
                    assertFalse(refused, "tick " + tick + " refused");
                    assertFollowed(
                            f.player.checkManager.getSimulationProcessor().getLastPrediction());
                }
            } else {
                f.rideTick();
            }
            tick++;
        }

        /** The client handles what the server sent, before a tick that begins with {@code next} in hand. */
        void answer(int next) {
            boolean last = held == STICK;
            int sent = f.player.lastTransactionSent.get();
            for (int left = clientHandles.size(); left > 0; left--) {
                if (hand == Hand.WHEEL && (last || next == STICK)) mount.steered = random.nextBoolean();
                clientHandles.poll().run();
            }
            f.pongThrough(sent);
        }

        /** An attack, before which MultiPlayerGameMode#attack claims the slot. */
        void attack() {
            var packet = new ServerboundInteract(
                    MOUNT + 1,
                    InteractAction.ATTACK,
                    ac.cult.cultac.protocol.value.Hand.MAIN_HAND,
                    Optional.empty(),
                    false);
            f.player.compensatedEntities.vehicles.onActionReceived(packet);
        }

        void claim() {
            if (sent == held) return;
            f.selectHotbarSlot(held);
            sent = held;
        }

        /** One client tick with {@code slot} in hand, after the client handled what was sent when {@code answers}. */
        void tick(int slot, boolean answers) throws Exception {
            if (tick % 40 == 0) f.resetTimerBalances();
            if (answers) answer(slot);
            if (hand == Hand.KEY) claim();
            held = slot;
            if (hand != Hand.KEY) claim();
            boolean steers = held == STICK;
            mount.tick(steers);
            if (tick == rejectedEnd) rejectedTick(steers);
            else if (steers) assertFollowed(f.rideTick(at(mount.report()), mount.onGround));
            else f.rideTick();
            tick++;
        }

        /** The tick whose end the timer rejects, after it accepted the tick's move. */
        int rejectedEnd = -1;

        private void rejectedTick(boolean steers) throws Exception {
            var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, true, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            if (steers) {
                assertFalse(
                        f.moveVehicle(at(mount.report()), 0, 0, mount.onGround).isCancelled());
                assertFollowed(f.player.checkManager.getSimulationProcessor().getLastPrediction());
            }
            var timer = f.player.checkManager.getCheck(TimerCheck.class);
            int ticks = f.player.packetStateData.acceptedClientTick;
            timer.setEnabled(true);
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
            f.tickEnd();
            timer.setEnabled(false);
            f.resetTimerBalances();
            assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the tick end was accepted");
        }

        /** {@link JavaTickFixture#rideTick} with the yaw the client's move has. */
        void steeredTick() {
            var before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            var rot = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, 0, true, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            f.moveVehicle(at(mount.report()), mount.reportYaw(), 0, mount.onGround);
            f.tickEnd();
            var result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(result != before, "the tick committed no prediction");
            assertFollowed(result);
        }

        void ticks(int slot, int count) throws Exception {
            for (int i = 0; i < count; i++) tick(slot, true);
        }

        /**
         * Neither flagged nor exempt, and the mount's travel ends where the move reports it. A move that can name a
         * path's target tells nothing of the travel.
         */
        private void assertFollowed(PredictionResult result) {
            double missed = mount.path.active() || result.getHandOverDelta() != null
                    ? 0
                    : result.getTarget().distanceTo(result.getAcceptedClosestToTarget());
            assertTrue(
                    result.getFlags().isEmpty() && !result.isExempt() && missed < 1.0E-5,
                    "tick " + tick + " " + describe(result) + " missed by " + missed);
        }

        /** A MoveVehicle of a client tick, whether or not it is accepted. */
        boolean refuses(double z) {
            var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, true, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            boolean refused = f.moveVehicle(at(z), 0, 0, mount.onGround).isCancelled();
            f.tickEnd();
            return refused;
        }

        Vec3 engine() {
            return f.player.compensatedEntities.getEntity(MOUNT).clientPhysicalPosition;
        }

        private static Vec3 at(double z) {
            return new Vec3(START.x, FLOOR_Y, z);
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }

    /** Four ticks of a 26.2 client's ride: the stick away for one, back with what is left of the mount's speed. */
    @Test
    void theMountWalksAsAVanillaClients() {
        var mount = new Mount(0.25D * 0.225D, ClientVersion.V_26_2);
        for (int i = 0; i < 60; i++) mount.tick(true);
        double z = mount.z;
        mount.tick(true);
        assertEquals(0.1238985, mount.z - z, 1.0E-6);
        mount.tick(false);
        z = mount.z;
        mount.tick(true);
        assertEquals(0.1225455, mount.z - z, 1.0E-6);
    }

    @ParameterizedTest
    @MethodSource("rides")
    void theItemComesBackAfterAFewTicks(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
        for (Hand hand : new Hand[] {Hand.CLAIMED, Hand.KEY}) {
            for (int away = 1; away <= 2; away++) {
                // What the server sends in one of the ticks around, and when.
                for (int sentAt = 0; sentAt <= away; sentAt++) {
                    for (int packet = 0; packet < 5; packet++) {
                        try (var ride = new Ride(protocol, version, type, hand, 0);
                                var ignored = observeOnly()) {
                            ride.ticks(STICK, 9);
                            double server = ride.mount.z;
                            ride.ticks(STICK, 3);
                            for (int i = 0; i <= away; i++) {
                                if (i == sentAt) {
                                    if (packet == 1 || packet == 2) ride.sendSync(server, packet == 1);
                                    if (packet == 3 || packet == 4) ride.sendMotion(packet == 3 ? GROUNDED_Y : 0, 0);
                                }
                                if (i < away) ride.tick(SWORD, true);
                            }
                            ride.ticks(STICK, 6);
                        }
                    }
                }
            }
        }
    }

    /**
     * The mount goes on along a server path while its rider looks another way. Pig and Strider#tickRidden turn the
     * mount to its rider, though the move names the path's yaw.
     */
    @ParameterizedTest
    @MethodSource("rides")
    void aRiderWhoTurnsRoundIsFollowed(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
        for (boolean stays : new boolean[] {false, true}) {
            for (int away = 0; away <= 4; away++) {
                try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                        var ignored = observeOnly()) {
                    ride.ticks(STICK, 9);
                    ride.sendSync(ride.mount.z - 0.3, true);
                    ride.mount.steered = stays;
                    ride.answer(SWORD);
                    ride.ticks(SWORD, 1 + away);
                    ride.sendSync(ride.mount.z - 0.1, true);
                    ride.answer(STICK);
                    ride.mount.look = ride.f.player.xRot = 180;
                    ride.held = STICK;
                    ride.claim();
                    for (int i = 0; i < 8; i++) {
                        ride.mount.tick(true);
                        ride.steeredTick();
                    }
                } catch (AssertionError e) {
                    throw new AssertionError("stays " + stays + ", away " + away, e);
                }
            }
        }
    }

    /** The slot changes every few ticks while the server's moves and motions trail the client's. */
    @ParameterizedTest
    @MethodSource("rides")
    void aRiderWhoKeepsChangingTheSlotIsFollowed(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (Hand hand : Hand.values()) {
            for (int seed = 0; seed < 4; seed++) {
                try (var ride = new Ride(protocol, version, type, hand, seed);
                        var ignored = observeOnly()) {
                    var random = new Random(seed);
                    ride.ticks(STICK, 6);
                    var reports = new ArrayDeque<Double>();
                    int left = 0;
                    int slot = STICK;
                    while (ride.tick < 150) {
                        if (left-- == 0) {
                            slot = slot == STICK ? SWORD : STICK;
                            left = random.nextInt(slot == STICK ? 7 : 5);
                        }
                        reports.add(ride.mount.report());
                        double server = reports.size() > 3 ? reports.poll() : reports.peek();
                        int sent = random.nextInt(6);
                        if (sent == 0) ride.sendMotion(random.nextBoolean() ? GROUNDED_Y : 0, 0);
                        if (sent == 1) ride.sendSync(server, random.nextBoolean());
                        ride.tick(slot, random.nextInt(3) > 0);
                    }
                }
            }
        }
    }

    /**
     * A steered tick from rest ends where a server path goes, or just beside it.
     * ServerboundMoveVehiclePacket#fromEntity reports the path's target, and the mount goes on from where its travel
     * ended.
     */
    @ParameterizedTest
    @MethodSource("rides")
    void aStepThatEndsAtThePathsTargetIsFollowed(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (double beside : new double[] {0, 2.0E-5, 5.0E-5, 1.0E-4, -5.0E-5}) {
            for (boolean scrolledFirst : new boolean[] {false, true}) {
                for (int then : new int[] {STICK, SWORD}) {
                    try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                            var ignored = observeOnly()) {
                        ride.ticks(STICK, 9);
                        ride.sendMotion(0, 0);
                        ride.ticks(SWORD, 2);
                        double speed = ride.mount.accel() * (0.21600002F / (0.6F * 0.6F * 0.6F));
                        ride.sendSync(ride.mount.z + speed + beside, true);
                        ride.mount.steered = scrolledFirst;
                        ride.tick(STICK, true);
                        ride.tick(then, true);
                        ride.ticks(STICK, 6);
                    } catch (AssertionError e) {
                        throw new AssertionError(beside + " beside, " + scrolledFirst + ", then " + then, e);
                    }
                }
            }
        }
    }

    /**
     * The item comes back before the client handles a correction sent meanwhile. Along a server path the correction may
     * name the path's target, which leaves the mount on it with the travel of the tick before.
     */
    @ParameterizedTest
    @MethodSource("rides")
    void aCorrectionAfterTheItemComesBackIsFollowed(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int sent = 0; sent < 8; sent += 2) {
            for (int between = 1; between <= 3; between++) {
                try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0)) {
                    var f = ride.f;
                    var corrections = ride.captureCorrections();
                    ride.ticks(STICK, 3);
                    if ((sent & 4) != 0) ride.boost(200);
                    ride.ticks(STICK, 9);
                    ride.ticks(SWORD, 1);
                    if ((sent & 1) != 0) ride.sendSync(ride.mount.z, true);
                    // From rest the first steered tick ends off the ground.
                    if ((sent & 2) != 0) ride.sendMotion(0, 0);
                    int before = f.player.lastTransactionSent.get();
                    var handled = List.copyOf(ride.clientHandles);
                    ride.clientHandles.clear();
                    ride.tick(SWORD, false);
                    f.player.getSetbackTeleportUtil().executeNonSimulatingSetback();
                    assertEquals(1, corrections.size());
                    f.pongThrough(before);
                    handled.forEach(Runnable::run);
                    ride.held = STICK;
                    ride.claim();
                    for (int i = 0; i < between; i++) {
                        ride.mount.tick(true);
                        ride.refuses(ride.mount.report());
                    }
                    var setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
                    f.pongThrough(setback.getTeleportData().getTransaction());
                    var correction = corrections.getFirst();
                    double answer = ride.mount.correct(correction.position().z());
                    f.moveVehicle(Ride.at(answer), correction.yaw(), correction.pitch(), ride.mount.onGround);
                    assertTrue(setback.isComplete(), "the answer was not accepted");
                    ride.ticks(STICK, 6);
                } catch (AssertionError e) {
                    throw new AssertionError("sent " + sent + ", between " + between, e);
                }
            }
        }
    }

    /**
     * ClientPacketListener#handleMoveVehicle does nothing for a mount its player does not steer: no snap, no answer.
     * The rider goes on from its own place.
     */
    @ParameterizedTest
    @MethodSource("rides")
    void aRiderCorrectedWithEitherHandNeverFlags(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int seed = 0; seed < 4; seed++) {
            try (var ride = new Ride(protocol, version, type, Hand.WHEEL, seed)) {
                var f = ride.f;
                var random = new Random(seed);
                ride.captureCorrections();
                ride.handlesCorrections = true;
                ride.ticks(STICK, 6);
                int left = 0;
                int slot = STICK;
                double server = ride.mount.z;
                for (int tick = 0; tick < 150; tick++) {
                    if (left-- == 0) {
                        slot = slot == STICK ? SWORD : STICK;
                        left = random.nextInt(slot == STICK ? 7 : 5);
                    }
                    if (tick >= 120) slot = STICK;
                    if (tick % 8 == 0) server = ride.engine().z;
                    int sent = tick >= 120 ? -1 : random.nextInt(12);
                    if (sent == 0) ride.sendMotion(random.nextBoolean() ? GROUNDED_Y : 0, 0);
                    if (sent == 1) ride.sendSync(server, random.nextBoolean());
                    if (sent == 2) {
                        int before = f.player.lastTransactionSent.get();
                        f.serverMoveVehicle(Ride.at(server), 0, 0);
                        ride.sendCorrection(server, before);
                    }
                    if (sent == 3) f.player.getSetbackTeleportUtil().executeNonSimulatingSetback();
                    f.player.sendTrailingTransaction();
                    ride.freeTick(slot);
                    for (var check : List.of(VehicleOffset.class, BadPacketsVehicle.class)) {
                        assertEquals(
                                0,
                                f.player.checkManager.getCheck(check).getViolations(),
                                "seed " + seed + ", tick " + tick);
                    }
                }
                assertEquals(ride.mount.z, ride.engine().z, 1.0E-4, "seed " + seed);
            }
        }
    }

    /** A rider who mounts again with another slot in hand goes on from where the client has the mount. */
    @ParameterizedTest
    @MethodSource("rides")
    void aMountRiddenAgainGoesOnFromTheClientsPlace(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int between : new int[] {0, 1, 5}) {
            for (int slot : new int[] {STICK, SWORD}) {
                try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0)) {
                    var f = ride.f;
                    var corrections = ride.captureCorrections();
                    ride.ticks(STICK, 9);
                    f.selectHotbarSlot(SWORD);
                    for (int i = 0; i < 8; i++) {
                        ride.mount.tick(true);
                        ride.assertFollowed(f.rideTick(Ride.at(ride.mount.report()), ride.mount.onGround));
                    }
                    f.setPassengers(MOUNT, List.of());
                    f.pongThrough(f.player.lastTransactionSent.get());
                    ride.mount.steered = false;
                    for (int i = 0; i < between; i++) {
                        ride.mount.tick(false);
                        f.statusTick(true, false);
                    }
                    ride.mountAgain();
                    corrections.clear();
                    f.selectHotbarSlot(slot);
                    for (int i = 0; i < 12; i++) {
                        ride.mount.tick(true);
                        ride.assertFollowed(f.rideTick(Ride.at(ride.mount.report()), ride.mount.onGround));
                    }
                    assertTrue(corrections.isEmpty());
                    assertNothingFlagged(ride);
                }
            }
        }
    }

    /**
     * The hand leaves the item or keeps it around the last server move before the rider gets off. Entity#removeVehicle
     * leaves the mount where that move left it, and the rider goes on from there when it mounts again.
     */
    @ParameterizedTest
    @MethodSource("rides")
    void aMountRiddenAgainIsStillInEitherState(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int turn = 0; turn < 4; turn++) {
            boolean stays = turn % 2 == 1;
            float look = turn < 2 ? 0 : 180;
            for (int off : new int[] {1, 3}) {
                for (int moved = -1; moved < off; moved++) {
                    try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                            var ignored = observeOnly()) {
                        var f = ride.f;
                        ride.ticks(STICK, 9);
                        f.selectHotbarSlot(SWORD);
                        for (int i = 0; i < 3; i++) {
                            ride.mount.tick(true);
                            ride.assertFollowed(f.rideTick(Ride.at(ride.mount.report()), ride.mount.onGround));
                        }
                        ride.sendSync(ride.mount.z - 0.3, true);
                        ride.mount.steered = stays;
                        ride.clientHandles.poll().run();
                        f.setPassengers(MOUNT, List.of());
                        f.pongThrough(f.player.lastTransactionSent.get());
                        ride.mount.steered = false;
                        for (int i = 0; i < off; i++) {
                            if (i == moved) {
                                ride.sendMotion(GROUNDED_Y, 0);
                                ride.sendSync(ride.mount.z - 0.1, true);
                                ride.answer(SWORD);
                            }
                            ride.mount.tick(false);
                            f.statusTick(true, false);
                        }
                        ride.mountAgain();
                        ride.mount.look = f.player.xRot = look;
                        for (int i = 0; i < 12; i++) {
                            ride.mount.tick(true);
                            ride.steeredTick();
                        }
                    } catch (AssertionError e) {
                        String at = "stays " + stays + ", look " + look + ", off " + off + ", moved at " + moved;
                        throw new AssertionError(at, e);
                    }
                }
            }
        }
    }

    /**
     * The server moves the mount after it took the rider off and seats it again before the client handles either: the
     * client follows the move, as nobody rides the mount by then.
     */
    @ParameterizedTest
    @MethodSource("rides")
    void aMoveBetweenTwoRidesReachesTheMount(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int off = 1; off <= 5; off++) {
            try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                    var ignored = observeOnly()) {
                var f = ride.f;
                ride.ticks(STICK, 9);
                f.selectHotbarSlot(SWORD);
                ride.mount.tick(true);
                ride.assertFollowed(f.rideTick(Ride.at(ride.mount.report()), ride.mount.onGround));
                f.setPassengers(MOUNT, List.of());
                int dismounted = f.player.lastTransactionSent.get();
                ride.sendSync(ride.mount.z - 0.3, true);
                f.player.sendTransaction();
                int moved = f.player.lastTransactionSent.get();
                ride.seatAgain();
                f.pongThrough(dismounted);
                ride.mount.steered = false;
                ride.clientHandles.poll().run();
                f.pongThrough(moved);
                for (int i = 0; i < off; i++) {
                    ride.mount.tick(false);
                    f.statusTick(true, false);
                }
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int i = 0; i < 12; i++) {
                    ride.mount.tick(true);
                    ride.assertFollowed(f.rideTick(Ride.at(ride.mount.report()), ride.mount.onGround));
                }
            } catch (AssertionError e) {
                throw new AssertionError("off " + off, e);
            }
        }
    }

    private static void assertNothingFlagged(Ride ride) {
        for (var check : ride.f.player.checkManager.getAllChecks()) {
            assertEquals(0, check.getViolations(), check.getCheckName());
        }
    }

    /** The hand changes once among several moves the client handles between two ticks. */
    @ParameterizedTest
    @MethodSource("rides")
    void theHandChangesAmongSeveralMoves(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int moves : new int[] {2, 7}) {
            for (int before = 0; before <= moves; before++) {
                for (boolean takesFirst : new boolean[] {false, true}) {
                    for (int last : new int[] {STICK, SWORD}) {
                        try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                                var ignored = observeOnly()) {
                            ride.ticks(STICK, 9);
                            if (last == SWORD) ride.ticks(SWORD, 2);
                            double z = ride.mount.z;
                            for (int i = 0; i < moves; i++) ride.sendSync(z - 0.04 * (i + 1), true);
                            for (int i = 0; i < moves; i++) {
                                ride.mount.steered = i < before != takesFirst;
                                ride.clientHandles.poll().run();
                            }
                            ride.ticks(STICK, 14);
                        } catch (AssertionError e) {
                            throw new AssertionError(moves + " moves, " + before + " before, " + takesFirst + last, e);
                        }
                    }
                }
            }
        }
    }

    /** Over z = 0 the middle of the mount's box rounds to another place than the one the mount stands at. */
    @ParameterizedTest
    @MethodSource("rides")
    void aMountOverTheOriginFollowsTheServer(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int start = 0; start < 4; start++) {
            for (int away = 1; away <= 3; away++) {
                try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                        var ignored = observeOnly()) {
                    while (ride.mount.z < -0.9 + start * 0.07) ride.ticks(STICK, 1);
                    ride.ticks(SWORD, 1);
                    ride.sendSync(ride.mount.z - 0.15, true);
                    ride.ticks(SWORD, away);
                    ride.ticks(STICK, 8);
                } catch (AssertionError e) {
                    throw new AssertionError("start " + start + ", away " + away, e);
                }
            }
        }
    }

    /** Each of the moves the client handles between two ticks meets a hand of its own. */
    @ParameterizedTest
    @MethodSource("rides")
    void eachMoveOfOneGapMeetsEitherHand(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int moves = 1; moves <= 3; moves++) {
            for (int left = 0; left < 1 << moves; left++) {
                for (int last : new int[] {STICK, SWORD}) {
                    try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                            var ignored = observeOnly()) {
                        ride.ticks(STICK, 9);
                        if (last == SWORD) ride.ticks(SWORD, 2);
                        double z = ride.mount.z;
                        for (int i = 0; i < moves; i++) ride.sendSync(z - 0.04 * (i + 1), true);
                        for (int i = 0; i < moves; i++) {
                            ride.mount.steered = (left >> i & 1) != 0;
                            ride.clientHandles.poll().run();
                        }
                        ride.ticks(STICK, 14);
                    } catch (AssertionError e) {
                        throw new AssertionError(moves + " moves, left out " + left + ", last " + last, e);
                    }
                }
            }
        }
    }

    /** A push reaches the mount whichever hand met the move before it. */
    @ParameterizedTest
    @MethodSource("rides")
    void aPushAfterAMoveIsFollowed(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
        if (version.isOlderThan(ClientVersion.V_26_3)) return;
        for (int last : new int[] {STICK, SWORD}) {
            for (boolean stays : new boolean[] {false, true}) {
                try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                        var ignored = observeOnly()) {
                    ride.ticks(STICK, 9);
                    if (last == SWORD) ride.ticks(SWORD, 2);
                    ride.sendSync(ride.mount.z - 0.3, true);
                    ride.sendPush(0.2);
                    ride.mount.steered = stays;
                    ride.ticks(STICK, 10);
                }
            }
        }
    }

    /** The client ran the tick whose end the timer rejects: its hand, its path's step and its damping stay. */
    @ParameterizedTest
    @MethodSource("rides")
    void aRideRunsOnThroughARejectedTickEnd(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int away : new int[] {1, 3}) {
            for (boolean stays : new boolean[] {false, true}) {
                for (int rejected = 7; rejected < 9 + away + 6; rejected++) {
                    try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0)) {
                        ride.rejectedEnd = rejected;
                        ride.ticks(STICK, 9);
                        ride.sendSync(ride.mount.z - 0.4, true);
                        ride.mount.steered = stays;
                        ride.ticks(SWORD, away);
                        ride.ticks(STICK, 8);
                    } catch (AssertionError e) {
                        throw new AssertionError("away " + away + ", stays " + stays + ", rejected " + rejected, e);
                    }
                }
            }
        }
    }

    /**
     * The client answers a move_vehicle to the place its mount's path leads to, which leaves the mount on the path, and
     * the next tick does not steer: the answer is no tick of the mount.
     */
    @ParameterizedTest
    @MethodSource("rides")
    void anAnswerBetweenTwoTicksIsNoTick(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (int away = 1; away <= 4; away++) {
            try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                    var ignored = observeOnly()) {
                ride.ticks(STICK, 9);
                double server = ride.mount.z - 0.3;
                ride.ticks(SWORD, 1);
                ride.sendSync(server, true);
                ride.ticks(SWORD, 1);
                ride.ticks(STICK, 1);
                double target = ride.mount.report();
                int before = ride.f.player.lastTransactionSent.get();
                ride.f.serverMoveVehicle(Ride.at(target), 0, 0);
                ride.sendCorrection(target, before);
                ride.ticks(SWORD, away);
                ride.ticks(STICK, 8);
            } catch (AssertionError e) {
                throw new AssertionError("away " + away, e);
            }
        }
    }

    /** The wheel leaves the item as soon as the client seated the rider, before its first tick on the mount. */
    @ParameterizedTest
    @MethodSource("rides")
    void aHandThatChangesBeforeTheFirstTickIsFollowed(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (boolean stays : new boolean[] {false, true}) {
            for (int away = 1; away <= 4; away++) {
                try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                        var ignored = observeOnly()) {
                    ride.sendSync(ride.mount.z - 0.4, true);
                    ride.mount.steered = stays;
                    ride.answer(SWORD);
                    ride.ticks(SWORD, away);
                    ride.ticks(STICK, 8);
                } catch (AssertionError e) {
                    throw new AssertionError("stays " + stays + ", away " + away, e);
                }
            }
        }
    }

    /** A key takes the item on foot after the tick's claim. The rider meets the mount's next move with either hand. */
    @ParameterizedTest
    @MethodSource("rides")
    void aHandTakenOnFootIsFollowed(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
        for (boolean stays : new boolean[] {false, true}) {
            try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                    var ignored = observeOnly()) {
                var f = ride.f;
                ride.ticks(STICK, 9);
                ride.ticks(SWORD, 2);
                f.setPassengers(MOUNT, List.of());
                f.pongThrough(f.player.lastTransactionSent.get());
                ride.mount.steered = false;
                for (int i = 0; i < 3; i++) {
                    f.selectHotbarSlot(SWORD);
                    ride.mount.tick(false);
                    f.statusTick(true, false);
                }
                ride.mountAgain();
                ride.sendSync(ride.mount.z - 0.4, true);
                ride.mount.steered = stays;
                ride.answer(SWORD);
                ride.sent = SWORD;
                ride.mount.tick(true);
                ride.steeredTick();
                ride.ticks(STICK, 8);
            } catch (AssertionError e) {
                throw new AssertionError("stays " + stays, e);
            }
        }
    }

    /** A tick claims the item at its start, then a key and an attack claim another slot: it does not steer. */
    @ParameterizedTest
    @MethodSource("rides")
    void aTickThatClaimsTheItemAndLeavesItIsFollowed(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (boolean stays : new boolean[] {false, true}) {
            try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                    var ignored = observeOnly()) {
                ride.ticks(STICK, 9);
                ride.ticks(SWORD, 2);
                ride.sendSync(ride.mount.z - 0.4, true);
                ride.mount.steered = stays;
                ride.answer(SWORD);
                ride.f.selectHotbarSlot(STICK);
                ride.f.selectHotbarSlot(SWORD);
                ride.attack();
                ride.mount.tick(false);
                ride.f.rideTick();
                ride.ticks(SWORD, 1);
                ride.ticks(STICK, 8);
            }
        }
    }

    /** A wall stops the travel a path's target hides, and takes its speed. */
    @ParameterizedTest
    @MethodSource("rides")
    void aWallBehindAServerPathIsFollowed(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        for (double back : new double[] {0.02, 0.06, 0.2, 0.5}) {
            for (int away : new int[] {1, 3}) {
                try (var ride = new Ride(protocol, version, type, Hand.CLAIMED, 0);
                        var ignored = observeOnly()) {
                    int face = -4;
                    for (int x = -2; x <= 3; x++) {
                        for (int y = FLOOR_Y; y < FLOOR_Y + 3; y++) {
                            ride.f.player.compensatedWorld.updateBlock(
                                    new BlockPos(x, y, face), BlockIds.STONE.defaultState());
                        }
                    }
                    for (int i = 0; i < 3; i++) ride.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
                    ride.mount.wall = face - 0.9F / 2.0;
                    ride.ticks(STICK, 40);
                    assertEquals(ride.mount.wall, ride.mount.z);
                    ride.ticks(SWORD, 1);
                    ride.sendSync(ride.mount.z - back, true);
                    ride.ticks(SWORD, away - 1);
                    ride.ticks(STICK, 10);
                }
            }
        }
    }

    private static Stream<Arguments> rides() {
        return Stream.of(
                Arguments.of(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11, "pig"),
                Arguments.of(ProtocolVersion.V26_2, ClientVersion.V_26_2, "strider"),
                Arguments.of(ProtocolVersion.MODEL, ClientVersion.V_26_3, "pig"),
                Arguments.of(ProtocolVersion.V26_4, ClientVersion.V_26_4, "strider"));
    }
}
