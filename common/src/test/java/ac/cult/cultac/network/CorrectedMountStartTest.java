package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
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
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/** What the first travel of a ridden horse or camel starts from after a correction. */
class CorrectedMountStartTest {
    private static final BlockRegistry BLOCKS = DataTables.defaults().registry();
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

    private static final double GROUNDED_Y = -0.0784000015258789;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);

    /** LivingEntity#getFrictionInfluencedSpeed: a mount off the ground moves with a tenth of its speed. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aMountCorrectedInTheAirTravelsInTheAir(ClientVersion client) throws Exception {
        for (int type : new int[] {EntityTypeIds.HORSE, EntityTypeIds.CAMEL}) {
            for (int withheld = 0; withheld <= 2; withheld++) {
                try (Ride ride = rideOffTheEdge(client, type)) {
                    ride.correct();
                    for (int tick = 0; tick < withheld; tick++) ride.withheldTick();
                    ride.read();
                    assertFalse(ride.horse.onGround);
                    ride.assertExactTicks(2);
                }
            }
        }
    }

    /** Half over the edge of a block or a slab the horse still stands, also when it is moved back there. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHorseCorrectedOntoAnEdgeJumps(ClientVersion client) throws Exception {
        for (boolean slab : new boolean[] {false, true}) {
            for (int corrections = 1; corrections <= 2; corrections++) {
                for (int withheld = 0; withheld <= 2; withheld++) {
                    try (Ride ride = ride(client, EntityTypeIds.HORSE, 1, slab ? 0.5 : 0)) {
                        while (ride.at.x < EDGE - 0.1) ride.acceptedTick();
                        for (int i = 0; i < corrections; i++) {
                            ride.correct();
                            for (int tick = 0; tick < withheld; tick++) ride.withheldTick();
                            ride.read();
                        }
                        assertTrue(ride.onGround);
                        assertTrue(ride.at.x + ride.halfWidth > EDGE, "not on the edge");
                        ride.f.input(FORWARD_JUMP);
                        ride.assertExactTicks(1);
                        ride.f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE, 100);
                        ride.f.input(FORWARD);
                        ride.assertExactTicks(1);
                        ride.pending = 1.0F;
                        ride.assertExactTicks(3);
                        assertTrue(ride.at.y > ride.top, "the horse did not jump");
                    }
                }
            }
        }
    }

    /** Entity#getBlockPosBelowThatAffectsMyMovement: past the edge the ice it still stands on gives the friction. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHorseCorrectedOntoAnIceEdgeSlidesOn(ClientVersion client) throws Exception {
        for (int corrections = 0; corrections <= 2; corrections++) {
            for (int withheld = 0; withheld <= 3; withheld++) {
                try (Ride ride = ride(client, EntityTypeIds.HORSE, 0, 0)) {
                    for (int x = -8; x < EDGE; x++) {
                        for (int z = -8; z <= 8; z++) {
                            ride.f.player.compensatedWorld.updateBlock(
                                    new BlockPos(x, FLOOR_Y - 1, z),
                                    BLOCKS.block("minecraft:ice").defaultState());
                        }
                    }
                    for (int tick = 0; tick < 3; tick++) ride.f.player.compensatedWorld.removeInvalidPistonLikeStuff();
                    ride.slip = 0.98F;
                    while (ride.at.x < EDGE - 0.1) ride.tick(YAW);
                    for (int i = 0; i < corrections; i++) {
                        ride.correct();
                        for (int tick = 0; tick < withheld; tick++) ride.withheldTick();
                        ride.read();
                    }
                    ride.assertExactTicks(4);
                }
            }
        }
    }

    private record Move(PredictionResult result, PacketReceiveEvent<ServerboundMoveVehicle> event) {}

    /** The ridden horse as the client holds it. */
    private static final class Ride implements AutoCloseable {
        final JavaTickFixture f;
        final PacketEntityHorse horse;
        final double halfWidth;
        final double top;
        Vec3 at;
        Vec3 motion = new Vec3(0, GROUNDED_Y, 0);
        boolean onGround = true;
        boolean forward = true;
        float speed = SPEED;
        float slip = 0.6F;
        /** AbstractHorse#playerJumpPendingScale. */
        float pending;
        /** AbstractHorse#isStanding, once the client's own stand is over. */
        boolean standing;

        Ride(JavaTickFixture f, double top) {
            this.f = f;
            this.top = top;
            this.at = new Vec3(START.x, top, START.z);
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

        /** A correction to where the mount stands. */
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
            boolean stands = this.standing && this.onGround && this.pending == 0;
            if (this.onGround && this.pending > 0) jump(yaw);
            float speed = this.onGround ? this.speed * (0.21600002F / (this.slip * this.slip * this.slip)) : this.speed * 0.1F;
            double input = this.forward && !stands ? (double) 0.98F * speed : 0.0;
            float radians = yaw * (float) (Math.PI / 180.0);
            ClientVersion client = this.f.player.getClientVersion();
            Vec3 move = this.motion.add(
                    -input * VanillaMath.sin(client, radians), 0, input * VanillaMath.cos(client, radians));
            double left = this.at.x - this.halfWidth;
            double floor = left < EDGE ? this.top : left < LOWER_EDGE ? FLOOR_Y - 1 : Double.NEGATIVE_INFINITY;
            boolean lands = this.motion.y < 0 && this.at.y >= floor && this.at.y + this.motion.y <= floor;
            if (lands) move = new Vec3(move.x, floor - this.at.y, move.z);
            this.at = this.at.add(move.x, move.y, move.z);
            float friction = this.onGround ? this.slip * 0.91F : 0.91F;
            this.motion = new Vec3(move.x * friction, ((lands ? 0 : move.y) - 0.08) * 0.98F, move.z * friction);
            this.onGround = lands;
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

    private static Ride ride(ClientVersion client, int type, int ticks, double raised) throws Exception {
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
        for (int x = -8; x < EDGE && raised > 0; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(x, FLOOR_Y, z), BLOCKS.block("minecraft:stone_slab").defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        Vec3 start = START.add(0, raised, 0);
        // A camel whose last pose change is recent does not walk.
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(10_000L, Map.of()));
        f.place(start, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(HORSE, type, start, YAW, 0, 0);
        Ride ride = new Ride(f, FLOOR_Y + raised);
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
        Ride ride = ride(client, type, 1, 0);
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
