package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import io.netty.buffer.ByteBuf;
import io.netty.util.ReferenceCountUtil;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * The client ticks its horse until it reads a correction, and the horse keeps what those ticks left:
 * AbstractHorse#playerJumpPendingScale, #standCounter, #allowStandSliding and the rider's keys. The moves of these
 * ticks are withheld, and a timer check can reject the tick ends.
 */
class WithheldHorseTickTest {
    private static final int HORSE = 100;
    private static final double JUMP_STRENGTH = 0.7;
    private static final float SPEED = 0.225F;
    /** The upper floor ends here, the lower one, a block below, at {@code LOWER_EDGE}. */
    private static final int EDGE = 2;

    private static final int LOWER_EDGE = 6;
    private static final Vec3 START = new Vec3(-1.5, FLOOR_Y, -3.5);
    private static final float YAW = -40;
    /** The rider's look after it read the correction. */
    private static final float TURNED = -60;

    /** More ticks than any ride here takes. */
    private static final int MAX_TICKS = 100;

    /** AbstractHorse#standIfPossible's count. */
    private static final int STAND_TICKS = 20;
    /** AbstractHorse's flags of a tame horse, standing. */
    private static final byte STANDING = 0x22;

    private static final double GROUNDED_Y = -0.0784000015258789;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);

    /**
     * AbstractHorse#tickRidden takes a pending jump in the first tick that starts on the ground, also one whose move
     * the server never gets. A horse the server's metadata then shows standing has no input on the ground
     * (AbstractHorse#getRiddenInput).
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aStandingHorseThatJumpedInWithheldTicksHasNoInputWhereItLands(ClientVersion client) throws Exception {
        try (Ride ride = rideOffTheEdge(client, EntityTypeIds.HORSE)) {
            ride.correct();
            ride.jumpUntilTheStandIsOver();
            ride.metadata(STANDING);
            ride.read();
            ride.assertLandsWithoutInput();
        }
    }

    /** The jump is released, comes due and ends its stand while the timer rejects every tick. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aStandingHorseThatJumpedInRejectedTicksHasNoInputWhereItLands(ClientVersion client) throws Exception {
        try (Ride ride = rideOffTheEdge(client, EntityTypeIds.HORSE)) {
            ride.jumpInRejectedTicks();
            ride.assertLandsWithoutInput();
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aStandingHorseThatWalksWhereItLandsFlags(ClientVersion client) throws Exception {
        try (Ride ride = rideOffTheEdge(client, EntityTypeIds.HORSE)) {
            ride.jumpInRejectedTicks();
            while (!ride.onGround) ride.tick(TURNED);
            ride.assertNoFlag();
            ride.standing = false;
            assertRejected(ride.tick(TURNED).result(), "VehicleOffset");
        }
    }

    /** AbstractHorse#tickRidden starts a pending jump on the ground only, also after ticks that ended in the air. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHorseThatClaimsTheAirInWithheldMovesCannotJumpFromIt(ClientVersion client) throws Exception {
        try (Ride ride = rideOffTheEdge(client, EntityTypeIds.HORSE)) {
            ride.correct();
            ride.f.input(FORWARD_JUMP);
            ride.release(100);
            for (int i = 0; i < 6; i++) {
                ride.travel(YAW);
                ride.onGround = false;
                assertTrue(ride.sendModel(YAW).event().isCancelled());
            }
            ride.read();
            ride.jump(TURNED);
            assertRejected(ride.tick(TURNED).result(), "VehicleOffset");
        }
    }

    /** A jump the withheld ticks did not start stays pending until a tick starts on the ground. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aJumpStillPendingAfterWithheldTicksStartsWhereTheHorseLands(ClientVersion client) throws Exception {
        try (Ride ride = rideOffTheEdge(client, EntityTypeIds.HORSE)) {
            ride.correct();
            ride.f.input(FORWARD_JUMP);
            ride.release(100);
            ride.withheldTick();
            assertFalse(ride.onGround);
            ride.read();
            int ticks = 0;
            while (!ride.onGround) assertVehicleExact(ride.tick(TURNED).result(), ticks++);
            for (int i = 0; i < 2; i++) assertVehicleExact(ride.tick(TURNED).result(), ticks + i);
            assertTrue(ride.at.y > FLOOR_Y - 1, "the horse did not jump");
            ride.assertNoFlag();
        }
    }

    /** ServerboundMoveVehiclePacket carries no onGround before 1.21.4, so no withheld tick proves a start on it. */
    @Test
    void aJumpStaysPendingInWithheldTicksThatReportNoGround() throws Exception {
        try (Ride ride = rideOffTheEdge(ClientVersion.V_1_21_2, EntityTypeIds.HORSE)) {
            ride.correct();
            ride.f.input(FORWARD_JUMP);
            ride.release(100);
            ride.withheldTick();
            ride.withheldTick();
            assertEquals(1.0, ride.horse.horseJump);
        }
    }

    /** AbstractHorse#setStanding(20) in the release's tick, then one count in each tick, rejected or not. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aRejectedTickCountsTheStandDownOnce(ClientVersion client) throws Exception {
        for (boolean rejected : new boolean[] {true, false}) {
            try (Ride ride = ride(client, EntityTypeIds.HORSE, 3)) {
                ride.correct();
                ride.rejectTicks(rejected);
                ride.f.input(FORWARD_JUMP);
                ride.release(50);
                for (int i = 1; i < STAND_TICKS; i++) {
                    ride.withheldTick();
                    assertTrue(ride.horse.isRearing, rejected + ", tick " + i);
                }
                ride.withheldTick();
                assertFalse(ride.horse.isRearing, "rejected: " + rejected);
            }
        }
    }

    /** Camel#executeRidersJump starts the cooldown in which Camel#getRiddenSpeed adds nothing for a sprint. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aCamelThatDashedInWithheldTicksSprintsWithoutItsBonus(ClientVersion client) throws Exception {
        for (boolean rejected : new boolean[] {false, true}) {
            try (Ride ride = ride(client, EntityTypeIds.CAMEL, 3)) {
                ride.correct();
                ride.sprintAndHoldJump();
                ride.rejectTicks(rejected);
                ride.release(100);
                for (int i = 0; i < 3; i++) ride.withheldTick();
                assertFalse(ride.onGround, "the camel did not dash");
                ride.rejectTicks(false);
                ride.read();
                ride.assertExactTicks(3);
            }
        }
    }

    /** The rider released the jump before the correction, and the camel dashes in the first withheld tick. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aCamelReleasedBeforeTheCorrectionDashesOnlyInAWithheldTick(ClientVersion client) throws Exception {
        try (Ride ride = ride(client, EntityTypeIds.CAMEL, 3)) {
            ride.f.input(FORWARD_JUMP);
            ride.acceptedTick();
            ride.f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE, 100);
            ride.f.input(FORWARD);
            ride.acceptedTick();
            ride.pending = 1.0F;
            ride.correct();
            ride.withheldTick();
            assertFalse(ride.onGround, "the camel did not dash");
            ride.read();
            ride.assertExactTicks(3);
        }
    }

    /** Camel#onPlayerJump ignores a release in the air, so Camel#getRiddenSpeed keeps the sprint's bonus. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aCamelReleasedInTheAirOfAWithheldTickDoesNotDash(ClientVersion client) throws Exception {
        for (boolean rejected : new boolean[] {false, true}) {
            try (Ride ride = rideToTheEdge(client, EntityTypeIds.CAMEL)) {
                ride.correct();
                ride.sprintAndHoldJump();
                assertFalse(ride.onGround);
                ride.rejectTicks(rejected);
                ride.release(100);
                ride.withheldTick();
                assertFalse(ride.onGround);
                ride.pending = 0;
                ride.rejectTicks(false);
                while (!ride.onGround) ride.withheldTick();
                ride.withheldTick();
                ride.read();
                ride.speed = SPEED + 0.1F;
                ride.assertExactTicks(3);
            }
        }
    }

    /** The camel's last accepted move ended in the air; it lands, takes the release and dashes in withheld ticks. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aCamelReleasedOnTheGroundOfAWithheldTickDashes(ClientVersion client) throws Exception {
        try (Ride ride = rideOffTheEdge(client, EntityTypeIds.CAMEL)) {
            ride.correct();
            while (!ride.onGround) ride.withheldTick();
            ride.sprintAndHoldJump();
            ride.release(100);
            for (int i = 0; i < 3; i++) ride.withheldTick();
            assertFalse(ride.onGround, "the camel did not dash");
            ride.read();
            ride.assertExactTicks(3);
        }
    }

    /** LocalPlayer#rideTick hands the horse its keys in every tick, also in one whose end the timer rejects. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aKeyReleasedInARejectedTickEndsTheInput(ClientVersion client) throws Exception {
        for (int type : new int[] {EntityTypeIds.HORSE, EntityTypeIds.CAMEL}) {
            try (Ride ride = ride(client, type, 3)) {
                ride.f.input(NONE);
                ride.travel(YAW);
                ride.sendMove(YAW);
                int accepted = ride.f.player.packetStateData.acceptedClientTick;
                ride.rejectTicks(true);
                ride.f.tickEnd();
                ride.rejectTicks(false);
                assertEquals(accepted, ride.f.player.packetStateData.acceptedClientTick, "the tick was accepted");
                ride.forward = false;
                ride.assertExactTicks(3);
            }
        }
    }

    private record Move(PredictionResult result, PacketReceiveEvent<ServerboundMoveVehicle> event) {}

    /** The ridden horse as the client holds it. */
    private static final class Ride implements AutoCloseable {
        final JavaTickFixture f;
        final PacketEntityHorse horse;
        final double halfWidth;
        Vec3 at = START;
        Vec3 motion = new Vec3(0, GROUNDED_Y, 0);
        boolean onGround = true;
        boolean forward = true;
        float speed = SPEED;
        int ticks;
        /** AbstractHorse#playerJumpPendingScale. */
        float pending;
        /** AbstractHorse#isStanding, once the client's own stand is over. */
        boolean standing;

        Ride(JavaTickFixture f) {
            this.f = f;
            this.horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
            this.halfWidth = this.horse instanceof PacketEntityCamel ? 1.7F / 2.0 : 1.3964844F / 2.0;
        }

        /** LocalPlayer#tick's rider Rot and vehicle move, and the tick end. */
        Move sendModel(float yaw) {
            var event = sendMove(yaw);
            this.f.tickEnd();
            return new Move(this.f.player.checkManager.getSimulationProcessor().getLastPrediction(), event);
        }

        PacketReceiveEvent<ServerboundMoveVehicle> sendMove(float yaw) {
            var rot = new ServerboundMovePlayer(0, 0, 0, yaw, 0, false, false, false, true);
            this.f.listener.onMovePlayer(this.f.event(ServerboundPackets.MOVE_PLAYER, rot), this.f.player, rot);
            return this.f.moveVehicle(this.at, yaw, 0, this.onGround);
        }

        Move tick(float yaw) {
            travel(yaw);
            return sendModel(yaw);
        }

        /** Clients before 1.21.11 add their input otherwise than {@link #travel}. */
        void acceptedTick() {
            Move move = tick(YAW);
            assertFalse(move.event().isCancelled());
            if (this.f.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
                assertVehicleExact(move.result(), 0);
            }
        }

        /** A tick before the client reads the correction. */
        void withheldTick() {
            assertTrue(tick(YAW).event().isCancelled(), "a move before the correction's answer reached the server");
        }

        /** A withheld tick in which the rider sprints and holds the jump key. */
        void sprintAndHoldJump() {
            this.f.command(PlayerCommandAction.START_SPRINTING, 0);
            this.f.input(FORWARD_JUMP);
            withheldTick();
        }

        /** LocalPlayer#aiStep releases the jump at {@code data} after this tick's horse, so the next tick takes it. */
        void release(int data) {
            this.f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE, data);
            this.f.input(FORWARD);
            withheldTick();
            this.pending = data >= 90 ? 1.0F : 0.4F + 0.4F * data / 90.0F;
        }

        /** A correction that ticks nothing, as a timer check sends it. */
        void correct() {
            this.f.pongThrough(this.f.player.lastTransactionSent.get());
            this.written();
            this.f.player.getSetbackTeleportUtil().executeNonSimulatingSetback();
            SetBackData correction = this.f.player.getSetbackTeleportUtil().getRequiredSetBack();
            assertTrue(this.f.player.getSetbackTeleportUtil().isPendingSetback(), "no correction is pending");
            assertEquals(this.at, correction.getTeleportData().getLocation());
        }

        /** ClientPacketListener's handlers for all that was written, in packet order. */
        void read() {
            SetBackData correction = this.f.player.getSetbackTeleportUtil().getRequiredSetBack();
            float yaw = YAW;
            for (Object packet : written()) {
                switch (packet) {
                    case ClientboundPing ping -> this.f.pongThrough(this.f.player.lastTransactionReceived.get() + 1);
                    case ClientboundMoveVehicle snap -> {
                        Vec3 to = vec3(snap.position());
                        if (to.distanceTo(this.at) > 1.0E-5F) {
                            this.at = to;
                            yaw = snap.yaw();
                        }
                        this.f.moveVehicle(this.at, yaw, 0, this.onGround);
                    }
                    case ClientboundEntityMotion velocity when velocity.entityId() == HORSE ->
                        this.motion = vec3(velocity.velocity());
                    default -> {}
                }
            }
            this.f.pongThrough(this.f.player.lastTransactionSent.get());
            assertTrue(correction.isComplete(), "the answer was not accepted");
            assertFalse(this.f.player.getSetbackTeleportUtil().isPendingSetback());
        }

        /** AbstractHorse#executeRidersJump, before the tick's travel. */
        void jump(float yaw) {
            float scale = this.pending;
            this.pending = 0;
            ClientVersion client = this.f.player.getClientVersion();
            float radians = yaw * (float) (Math.PI / 180.0);
            this.motion = new Vec3(
                    this.motion.x - 0.4F * VanillaMath.sin(client, radians) * scale,
                    JUMP_STRENGTH * scale,
                    this.motion.z + 0.4F * VanillaMath.cos(client, radians) * scale);
        }

        /** LivingEntity#travelInAir with the W key; Entity#collide takes the fall before the horizontal move. */
        void travel(float yaw) {
            assertTrue(++this.ticks <= MAX_TICKS, "the ride does not end");
            boolean stands = this.standing && this.onGround && this.pending == 0;
            if (this.onGround && this.pending > 0) jump(yaw);
            float speed = this.onGround ? this.speed * (0.21600002F / (0.6F * 0.6F * 0.6F)) : this.speed * 0.1F;
            double input = this.forward && !stands ? (double) 0.98F * speed : 0.0;
            float radians = yaw * (float) (Math.PI / 180.0);
            ClientVersion client = this.f.player.getClientVersion();
            Vec3 move = this.motion.add(
                    -input * VanillaMath.sin(client, radians), 0, input * VanillaMath.cos(client, radians));
            double left = this.at.x - this.halfWidth;
            double floor = left < EDGE ? FLOOR_Y : left < LOWER_EDGE ? FLOOR_Y - 1 : Double.NEGATIVE_INFINITY;
            boolean lands = this.motion.y < 0 && this.at.y >= floor && this.at.y + this.motion.y <= floor;
            if (lands) move = new Vec3(move.x, floor - this.at.y, move.z);
            this.at = this.at.add(move.x, move.y, move.z);
            float friction = this.onGround ? 0.6F * 0.91F : 0.91F;
            this.motion = new Vec3(move.x * friction, ((lands ? 0 : move.y) - 0.08) * 0.98F, move.z * friction);
            this.onGround = lands;
        }

        /** The server's flags of the horse, handled by the client. */
        void metadata(byte flags) {
            int index = WatchableIndexUtil.forModel(this.f.fixture.user.getCultConnection())
                    .horseFlags();
            this.f.player.compensatedEntities.updateEntityMetadata(
                    HORSE, List.of(new EntityMetadata.Entry(index, flags, ByteBuffer.allocate(0))));
            this.standing = (flags & 0x20) != 0;
        }

        void rejectTicks(boolean reject) throws Exception {
            TimerCheck timer = this.f.player.checkManager.getCheck(TimerCheck.class);
            timer.setEnabled(reject);
            long ahead = reject ? 60_000_000_000L : -10_000_000_000L;
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + ahead);
        }

        /** The horse lands on the lower floor, jumps off it and ends its stand in the fall. */
        void jumpUntilTheStandIsOver() {
            this.f.input(FORWARD_JUMP);
            release(50);
            for (int i = 0; i < STAND_TICKS + 2; i++) withheldTick();
            assertEquals(0.0F, this.pending, "the horse did not jump");
            assertFalse(this.onGround);
        }

        /** A correction in the air, and a jump and its stand while the timer rejects every tick before the answer. */
        void jumpInRejectedTicks() throws Exception {
            correct();
            rejectTicks(true);
            int accepted = this.f.player.packetStateData.acceptedClientTick;
            jumpUntilTheStandIsOver();
            assertEquals(accepted, this.f.player.packetStateData.acceptedClientTick, "a tick was accepted");
            rejectTicks(false);
            metadata(STANDING);
            read();
        }

        void assertLandsWithoutInput() {
            int ticks = 0;
            while (!this.onGround) assertVehicleExact(tick(TURNED).result(), ticks++);
            assertTrue(ticks > 1, "the corrected place is in the air");
            for (int i = 0; i < 3; i++) assertVehicleExact(tick(TURNED).result(), ticks + i);
            assertNoFlag();
        }

        void assertExactTicks(int ticks) {
            for (int i = 0; i < ticks; i++) assertVehicleExact(tick(TURNED).result(), i);
            assertNoFlag();
        }

        void assertNoFlag() {
            assertEquals(0.0, this.f.player.checkManager.getListener(VehicleOffset.class).violations);
            assertFalse(this.f.player.getSetbackTeleportUtil().isPendingSetback());
        }

        private List<Object> written() {
            this.f.fixture.channel.runPendingTasks();
            this.f.fixture.channel.flushOutbound();
            List<Object> written = new ArrayList<>();
            Object message;
            while ((message = this.f.fixture.channel.readOutbound()) != null) {
                if (!(message instanceof ByteBuf frame)) {
                    ReferenceCountUtil.release(message);
                    continue;
                }
                try {
                    int id = Wire.readVarInt(frame);
                    if (this.f.fixture.codec.typeOf(PacketDirection.CLIENTBOUND, id)
                            != ClientboundPackets.BUNDLE_DELIMITER) {
                        written.add(this.f.fixture.codec.read(PacketDirection.CLIENTBOUND, id, frame));
                    }
                } finally {
                    frame.release();
                }
            }
            return written;
        }

        private static Vec3 vec3(Vec3d value) {
            return new Vec3(value.x(), value.y(), value.z());
        }

        @Override
        public void close() throws Exception {
            this.f.close();
        }
    }

    private static Ride ride(ClientVersion client, int type, int ticks) throws Exception {
        var f = new JavaTickFixture(
                switch (client) {
                    case V_26_2 -> ProtocolVersion.V26_2;
                    case V_26_3, V_26_4 -> ProtocolVersion.MODEL;
                    default -> ProtocolVersion.V1_21_11;
                },
                client);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.fixture.registrar.register(routes -> {
            routes.send(ClientboundPackets.MOVE_VEHICLE, PacketListenerPriority.LOW, (event, player, packet) ->
                    new PacketServerTeleport().onMoveVehicle(event, player, packet));
            routes.send(ClientboundPackets.ENTITY_MOTION, PacketListenerPriority.LOW, (event, player, packet) ->
                    player.packetEntityReplication.onSetEntityMotion(event, player, packet));
        });
        for (int x = EDGE; x <= 12; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
                if (x >= LOWER_EDGE) continue;
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 2, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        // A camel whose last pose change is recent does not walk.
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(10_000L, Map.of()));
        f.place(START, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(HORSE, type, START, YAW, 0, 0);
        Ride ride = new Ride(f);
        ride.horse.hasSaddle = true;
        ride.horse.isTame = true;
        ride.horse.movementSpeedAttribute = SPEED;
        ride.horse.jumpStrength = JUMP_STRENGTH;
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(f.player.sendTrailingTransaction());
        f.input(FORWARD);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(ride.motion);
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        ride.horse.onGround = true;
        for (int i = 0; i < ticks; i++) ride.acceptedTick();
        return ride;
    }

    /** The horse stands on the upper floor and leaves it in the next tick. */
    private static Ride rideToTheEdge(ClientVersion client, int type) throws Exception {
        Ride ride = ride(client, type, 1);
        while (ride.at.x - ride.halfWidth < EDGE) ride.acceptedTick();
        return ride;
    }

    /** The horse has fallen for two ticks, between the floors. */
    private static Ride rideOffTheEdge(ClientVersion client, int type) throws Exception {
        Ride ride = rideToTheEdge(client, type);
        for (int i = 0; i < 2; i++) ride.acceptedTick();
        assertFalse(ride.onGround);
        return ride;
    }
}
