package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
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
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.ItemUtil;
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

/** The ground a ridden horse has after the server moved it back: Entity#absSnapTo leaves its onGround alone. */
class MountGroundTest {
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

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHorseOnTheGroundWalksAndJumpsAfterItsCorrections(ClientVersion client) throws Exception {
        for (int corrections = 1; corrections <= 3; corrections++) {
            for (int withheld = 0; withheld <= 2; withheld++) {
                try (Ride ride = ride(client, EntityTypeIds.HORSE, 3)) {
                    for (int i = 0; i < corrections; i++) {
                        ride.correct();
                        for (int tick = 0; tick < withheld; tick++) ride.withheldTick();
                        ride.read();
                    }
                    ride.assertExactTicks(2);
                    ride.f.input(FORWARD_JUMP);
                    ride.assertExactTicks(1);
                    ride.f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE, 100);
                    ride.f.input(FORWARD);
                    ride.assertExactTicks(1);
                    ride.pending = 1.0F;
                    ride.assertExactTicks(3);
                    assertTrue(ride.at.y > FLOOR_Y, "the horse did not jump");
                }
            }
        }
    }

    /** Only a top under the horse supports it, not a wall beside it. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHorseStandsOnTopsAndNotOnWalls(ClientVersion client) throws Exception {
        try (Ride ride = ride(client, EntityTypeIds.HORSE, 1)) {
            int wall = 9;
            for (int y = FLOOR_Y; y < FLOOR_Y + 8; y++) {
                for (int z = -8; z <= 8; z++) {
                    ride.f.player.compensatedWorld.updateBlock(new BlockPos(wall, y, z), BlockIds.STONE.defaultState());
                }
            }
            for (double inside : new double[] {0, 1.0E-9}) {
                assertFalse(ride.groundAt(wall - ride.halfWidth + inside, FLOOR_Y + 3), "inside " + inside);
                assertFalse(ride.groundAt(wall - ride.halfWidth + inside, FLOOR_Y + 3.5), "inside " + inside);
            }
            assertTrue(ride.groundAt(EDGE + ride.halfWidth - 0.01, FLOOR_Y));
            assertFalse(ride.groundAt(EDGE + ride.halfWidth + 0.01, FLOOR_Y));
            assertFalse(ride.groundAt(START.x, FLOOR_Y + 0.01));
        }
    }

    /** Entity#collide stops a horse on a boat. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHorseStandsOnABoat(ClientVersion client) throws Exception {
        try (Ride ride = ride(client, EntityTypeIds.HORSE, 1)) {
            Vec3 boat = new Vec3(4, FLOOR_Y + 3, START.z);
            ride.f.player.compensatedEntities.addEntity(HORSE + 1, EntityTypeIds.OAK_BOAT, boat, 0, 0, 0);
            assertTrue(ride.groundAt(boat.x, boat.y + 0.5625F));
            assertFalse(ride.groundAt(boat.x, boat.y + 0.6));
        }
    }

    /** The horse is off the ground when it is moved back onto it: its next travel has the air's friction and input. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHorseMovedBackOutOfTheAirTravelsInTheAir(ClientVersion client) throws Exception {
        for (int corrections = 1; corrections <= 2; corrections++) {
            try (Ride ride = ride(client, EntityTypeIds.HORSE, 3)) {
                for (int i = 1; i < corrections; i++) {
                    ride.correct();
                    ride.read();
                }
                ride.f.input(FORWARD_JUMP);
                ride.assertExactTicks(1);
                ride.f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE, 100);
                ride.f.input(FORWARD);
                ride.assertExactTicks(1);
                ride.pending = 1.0F;
                ride.correct();
                for (int i = 0; i < 3; i++) ride.withheldTick();
                assertFalse(ride.onGround);
                ride.read();
                ride.assertExactTicks(3);
            }
        }
    }

    /** A horse that landed before it was moved back up travels on with the ground's friction and speed. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHorseThatLandedBeforeItsCorrectionTravelsFromTheGround(ClientVersion client) throws Exception {
        try (Ride ride = rideOffTheEdge(client, EntityTypeIds.HORSE)) {
            for (int correction = 0; correction < 2; correction++) {
                ride.correct();
                Vec3 placed = ride.at;
                if (correction == 1) while (!ride.onGround) ride.withheldTick();
                ride.read();
                assertEquals(placed, ride.at);
            }
            assertTrue(ride.horse.onGround);
            ride.assertExactTicks(3);
        }
    }

    /** What the server tells of another entity leaves the horse's ground alone. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aVelocityOfAnotherEntityLeavesTheHorsesGroundAlone(ClientVersion client) throws Exception {
        try (Ride ride = ride(client, EntityTypeIds.HORSE, 3)) {
            ride.f.player.compensatedEntities.addEntity(HORSE + 1, EntityTypeIds.PIG, START.add(0, 0, 9), 0, 0, 0);
            ride.correct();
            ride.withheldTick();
            otherVelocity(ride);
            ride.withheldTick();
            ride.read();
            assertTrue(ride.standsThere());
            ride.assertExactTicks(2);
        }
    }

    private static void otherVelocity(Ride ride) {
        var entities = ride.f.player.compensatedEntities;
        assertFalse(entities.vehicles.applyClientboundVehicleVelocity(
                entities.getEntity(HORSE + 1), new Vec3(0.2, 0.4, 0)));
    }

    /** A rider that mounts again finds the ground the horse has by then. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aMountChangeEndsTheWithheldTicks(ClientVersion client) throws Exception {
        try (Ride ride = ride(client, EntityTypeIds.HORSE, 3)) {
            var vehicles = ride.f.player.compensatedEntities.vehicles;
            vehicles.applyWithheldTickGround(ride.horse, true);
            assertTrue(vehicles.hasWithheldTicks(ride.horse));
            ride.f.setPassengers(HORSE, List.of());
            ride.f.pongThrough(ride.f.player.lastTransactionSent.get());
            assertFalse(vehicles.hasWithheldTicks(ride.horse));
        }
    }

    /** The tick the server corrects lands a falling pig: it stands where the correction puts it, and walks on. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aPigThatACorrectionLandsWalksOn(ClientVersion client) throws Exception {
        for (int withheld = 0; withheld <= 2; withheld++) {
            Vec3 start = new Vec3(0.5, FLOOR_Y + 4.0, 0.5);
            JavaTickFixture f = riddenPig(client, start, false);
            var pig = (PacketEntityRideable) f.player.compensatedEntities.getEntity(HORSE);
            try (Ride ride = new Ride(f)) {
                float speed = (float) (0.25D * 0.225D);
                double input = speed * 0.1F;
                ride.onGround = false;
                double fall = GROUNDED_Y, forward = input;
                int fallen = 0;
                for (ride.at = start; ride.at.y + fall > FLOOR_Y; fallen++) {
                    ride.at = ride.at.add(0, fall, forward);
                    assertVehicleExact(ride.sendModel(0).result(), fallen);
                    fall = (fall - 0.08) * 0.98F;
                    forward = forward * 0.91F + input;
                }
                assertTrue(fallen > 6, "the mount's first ticks are resynced without a simulation");
                ride.at = new Vec3(start.x, FLOOR_Y, ride.at.z + forward + 0.3);
                ride.onGround = true;
                assertTrue(ride.sendModel(0).event().isCancelled());
                assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "no correction is pending");
                for (int i = 0; i < withheld; i++) {
                    ride.at = ride.at.add(0, 0, 0.1);
                    assertTrue(ride.sendModel(0).event().isCancelled());
                }
                ride.read();
                assertEquals(FLOOR_Y, ride.at.y, 1.0E-6, "the correction left the pig in the air");
                for (int i = 0; i < 3; i++) {
                    assertVehicleExact(walk(ride).result(), 10 * withheld + i);
                }
                assertTrue(pig.onGround);
            }
        }
    }

    /** A pig that is still falling when it is put back moves on with the air's speed, however often that happens. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aFallingPigTravelsWithTheAirsInput(ClientVersion client) throws Exception {
        Vec3 start = new Vec3(0.5, FLOOR_Y + 40.0, 0.5);
        try (Ride ride = new Ride(riddenPig(client, start, false))) {
            float speed = (float) (0.25D * 0.225D);
            ride.onGround = false;
            ride.at = start;
            ride.motion = new Vec3(0, GROUNDED_Y, 0);
            for (int tick = 0; tick < 7; tick++) assertVehicleExact(fallOn(ride, speed * 0.1F), tick);
            for (int correction = 0; correction < 4; correction++) {
                ride.correct();
                Vec3 at = ride.at;
                Vec3 motion = ride.motion;
                for (int tick = 0; tick < 2; tick++) fallOn(ride, speed * 0.1F);
                ride.motion = motion;
                ride.read();
                assertEquals(at, ride.at);
                assertVehicleExact(fallOn(ride, speed * 0.1F), correction);
            }
        }
    }

    /** A pig that stands on other entities still stands on them after a correction. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aPigOnShulkersWalksOnAfterACorrection(ClientVersion client) throws Exception {
        for (int withheld = 0; withheld <= 2; withheld++) {
            Vec3 start = new Vec3(0.5, FLOOR_Y + 1.0, 0.5);
            JavaTickFixture f = riddenPig(client, start, true);
            for (int i = 0; i < 6; i++) {
                f.player.compensatedEntities.addEntity(
                        200 + i, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5 + i), 0, 0, 0);
            }
            try (Ride ride = new Ride(f)) {
                ride.at = start;
                for (int i = 0; i < 7; i++) assertVehicleExact(walk(ride).result(), i);
                assertEquals(FLOOR_Y + 1.0, ride.at.y);
                ride.correct();
                for (int i = 0; i < withheld; i++) {
                    assertTrue(walk(ride).event().isCancelled());
                }
                ride.read();
                for (int i = 0; i < 3; i++) {
                    assertVehicleExact(walk(ride).result(), 10 * (withheld + 1) + i);
                }
                assertTrue(f.player.compensatedEntities.getEntity(HORSE).onGround);
            }
        }
    }

    /** LivingEntity#travelInAir of a steered pig on a floor, facing along Z. */
    private static Move walk(Ride ride) {
        double move = ride.motion.z + (float) (0.25D * 0.225D) * (0.21600002F / (0.6F * 0.6F * 0.6F));
        ride.at = ride.at.add(0, 0, move);
        ride.motion = new Vec3(0, GROUNDED_Y, move * (0.6F * 0.91F));
        ride.onGround = true;
        return ride.sendModel(0);
    }

    /** LivingEntity#travelInAir of a falling pig that faces along Z, with {@code input} ahead. */
    private static PredictionResult fallOn(Ride ride, double input) {
        Vec3 move = new Vec3(0, ride.motion.y, ride.motion.z + input);
        ride.at = ride.at.add(move.x, move.y, move.z);
        ride.motion = new Vec3(0, (move.y - 0.08) * 0.98F, move.z * 0.91F);
        return ride.sendModel(0).result();
    }

    private static JavaTickFixture riddenPig(ClientVersion client, Vec3 start, boolean onGround) throws Exception {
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
        f.place(start, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.PIG, start, 0, 0, 0);
        var pig = (PacketEntityRideable) f.player.compensatedEntities.getEntity(HORSE);
        pig.hasSaddle = true;
        pig.onGround = onGround;
        f.player.getInventory().inventory.setHeldItem(
                ItemUtil.modelItems().stack("minecraft:carrot_on_a_stick", 1));
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(f.player.sendTrailingTransaction());
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, GROUNDED_Y, 0));
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.fromBoolean(onGround));
        return f;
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
        /** AbstractHorse#playerJumpPendingScale. */
        float pending;
        /** AbstractHorse#isStanding, once the client's own stand is over. */
        boolean standing;

        Ride(JavaTickFixture f) {
            this.f = f;
            PacketEntity mount = f.player.compensatedEntities.getEntity(HORSE);
            this.horse = mount instanceof PacketEntityHorse ridden ? ridden : null;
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

        /** The onGround a correction to this place leaves a horse that reported ground. */
        boolean groundAt(double x, double y) {
            var vehicles = this.f.player.compensatedEntities.vehicles;
            vehicles.applyVehiclePacketPosition(this.horse, new Vec3(x, y, START.z), false, YAW, 0);
            vehicles.applyWithheldTickGround(this.horse, true);
            vehicles.settleCorrectedGround(this.horse, null);
            return standsThere();
        }

        /** Whether the horse stands on the ground where it is. */
        boolean standsThere() {
            return this.horse.onGround && !this.horse.groundElsewhere;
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
                    case V_1_21_2 -> ProtocolVersion.MODEL;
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
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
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
