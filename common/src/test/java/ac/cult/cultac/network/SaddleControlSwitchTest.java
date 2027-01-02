package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/**
 * A rider saddles the donkey it sits on. AbstractHorse#getControllingPassenger turns to the rider, so the root becomes
 * Entity#isLocalInstanceAuthoritative and LocalPlayer#tick starts sending its ServerboundMoveVehiclePacket. Entity#commonTick
 * still runs InterpolationHandler#interpolate for the root before LivingEntity#aiStep reaches travelRidden, so the
 * server path it was following keeps moving it until its steps run out.
 */
class SaddleControlSwitchTest {
    private static final int DONKEY = 100;

    private static final double FAR = 0.5;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** 600/4096 blocks along x, interpolated over the donkey's three-tick update interval. */
    private static final short STEP = 600;

    private static final double PATH = STEP / 4096.0;

    @Test
    void theRootFinishesTheServerPathItWasFollowing() throws Exception {
        try (var f = ridden()) {
            BadPacketsVehicle badPackets = enabled(f, BadPacketsVehicle.class);
            move(f, STEP);
            f.rideTick();
            saddle(f);

            assertFinishesPath(f, 2);
            assertEquals(0, badPackets.violations);
        }
    }

    /** Controlled ticks from interpolation step {@code first} of 3: no ridden input, so the path alone moves it. */
    private static void assertFinishesPath(JavaTickFixture f, int first) {
        for (int step = first; step <= 3; step++) {
            assertTrue(controls(f), "step " + step);
            PredictionResult result = f.rideTick(START.add(PATH * step / 3, 0, 0), true);
            assertTrue(exact(result), "step " + step + ": " + describe(result));
        }
        PredictionResult settled = f.rideTick(START.add(PATH, 0, 0), true);
        assertTrue(exact(settled), describe(settled));
    }

    /**
     * The donkey's HorseInventoryMenu: slot 0 is an ArmorSlot over its EquipmentSlot.SADDLE, so a click that fills it
     * saddles the client's donkey before the click is sent, and the rider controls it from the next client tick.
     */
    @ParameterizedTest
    @EnumSource(SaddleClick.class)
    void aSaddleClickedOntoAStandingMountHandsOverControlAtTheNextTick(SaddleClick click) throws Exception {
        try (var f = ridden()) {
            BadPacketsVehicle badPackets = enabled(f, BadPacketsVehicle.class);
            openMountScreen(f, SimItemStack.EMPTY);
            click.perform(f);
            assertTrue(controls(f));

            for (int tick = 0; tick < 3; tick++) {
                PredictionResult result = f.rideTick(START, true);
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
            }
            saddle(f);
            PredictionResult confirmed = f.rideTick(START, true);
            assertTrue(exact(confirmed), describe(confirmed));
            assertEquals(0, badPackets.violations);
        }
    }

    /** Taking the saddle out empties the donkey's SADDLE at the click, so the next tick only sends the rider's Rot. */
    @Test
    void takingTheSaddleOutHandsControlBackAtTheNextTick() throws Exception {
        try (var f = ridden()) {
            BadPacketsVehicle badPackets = enabled(f, BadPacketsVehicle.class);
            saddle(f);
            PredictionResult controlled = f.rideTick(START, true);
            assertTrue(exact(controlled), describe(controlled));
            openMountScreen(f, saddleItem());
            click(f, 0, 0, WindowClickType.PICKUP, Map.of(0, SimItemStack.EMPTY), saddleItem());
            assertFalse(controls(f));

            f.rideTick();
            assertEquals(0, badPackets.violations);
            rideOutSwitchWindow(f);
            moveVehicle(f, START);
            assertEquals(1, badPackets.violations);
        }
    }

    /** The server took none of the steered moves, so the donkey's tracked position stays behind the client's. */
    @Test
    void aMountLeftUnsaddledStaysWhereTheClientSteeredItUntilAServerMove() throws Exception {
        try (var f = ridden()) {
            move(f, STEP);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            f.rideTick();
            saddle(f);
            assertWalksForwardAlongPath(f, 0.98F, 0.175F);
            PacketEntity donkey = f.player.compensatedEntities.getEntity(DONKEY);
            Vec3 left = donkey.clientPhysicalPosition;
            move(f, (short) 0);
            sendSaddle(f, SimItemStack.EMPTY);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            f.rideTick();
            assertEquals(left, donkey.clientPhysicalPosition);

            move(f, STEP);
            for (int i = 0; i < 4; i++) f.rideTick();
            assertEquals(START.add(2 * PATH, 0, 0), donkey.clientPhysicalPosition);
        }
    }

    /**
     * LocalPlayer#aiStep charges only a mount the rider controls, so a key held before the saddle releases 0. The jump's
     * travel is hidden while ServerboundMoveVehiclePacket#fromEntity names the target of the path.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_4"})
    void aJumpReleasedInTheFirstSteeredTickLiftsTheMountOnItsPath(ClientVersion client) throws Exception {
        try (var f = ridden(new JavaTickFixture(ProtocolVersion.MODEL, client), "minecraft:donkey", true)) {
            f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));
            f.rideTick();
            motion(f, new Vec3(0, -0.08, 0));
            move(f, STEP);
            saddle(f);
            f.command(PlayerCommandAction.START_JUMPING_WITH_HORSE, 0);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            Vec3 target = START.add(PATH, 0, 0);
            assertHiddenTick(f, target, true, "release");
            assertHiddenTick(f, target, false, "jump");
            double jump = ((PacketEntityHorse) f.player.compensatedEntities.getEntity(DONKEY)).jumpStrength * 0.4F;
            double rise = (jump - 0.08) * 0.98F;
            assertExactTick(f, target.add(0, jump + rise, 0), false, "off the path");
        }
    }

    /** LivingEntity#aiStep damps the delta movement the client still has until it handles the next set_entity_motion. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_4"})
    void aRiderlessMountTakesItsMotionWhenTheClientHandlesIt(ClientVersion client) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, client)) {
            f.addEntity(DONKEY, "minecraft:donkey", START.add(0, 0, 4));
            f.pongThrough(f.player.lastTransactionSent.get());
            motion(f, new Vec3(0.1, 0, 0));
            f.pongThrough(f.player.lastTransactionSent.get());
            var donkey = f.player.compensatedEntities.getEntity(DONKEY);
            f.player.sendTransaction();
            int before = f.player.lastTransactionSent.get();
            motion(f, new Vec3(0, 0, 0.2));
            f.pongThrough(before);
            f.tickEnd();
            assertEquals(new Vec3(0.1 * 0.98, 0, 0), donkey.deltaMovement);
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tickEnd();
            assertEquals(new Vec3(0, 0, 0.2 * 0.98), donkey.deltaMovement);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"minecraft:donkey", "minecraft:nautilus"})
    void aMountStillToSpawnTakesItsMotionWhenTheClientHandlesIt(String type) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.addEntity(DONKEY, type, START.add(0, 0, 4));
            f.player.sendTransaction();
            int before = f.player.lastTransactionSent.get();
            motion(f, new Vec3(0, 0, 0.2));
            f.pongThrough(before);
            f.tickEnd();
            var mount = f.player.compensatedEntities.getEntity(DONKEY);
            assertEquals(Vec3.ZERO, mount.deltaMovement);
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tickEnd();
            assertEquals(new Vec3(0, 0, 0.2 * 0.98), mount.deltaMovement);
        }
    }

    /** A rejected click is undone by the server's set_slot, which empties the client's saddle again. */
    @Test
    void aSaddleClickTheServerRejectsHandsControlBackAtItsCorrection() throws Exception {
        try (var f = ridden()) {
            BadPacketsVehicle badPackets = enabled(f, BadPacketsVehicle.class);
            openMountScreen(f, SimItemStack.EMPTY);
            SaddleClick.SHIFT.perform(f);
            PredictionResult controlled = f.rideTick(START, true);
            assertTrue(exact(controlled), describe(controlled));

            setSlot(f, 0, SimItemStack.EMPTY);
            setSlot(f, HOTBAR_0, saddleItem());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(controls(f));
            f.rideTick();
            assertEquals(0, badPackets.violations);
            rideOutSwitchWindow(f);
            moveVehicle(f, START);
            assertEquals(1, badPackets.violations);
        }
    }

    /** ArmorSlot#mayPlace is LivingEntity#isEquippableInSlot: AbstractHorse#canUseSlot needs a tamed adult. */
    @Test
    void anUntamedMountsSaddleSlotRefusesTheSaddle() throws Exception {
        try (var f = ridden(false)) {
            BadPacketsVehicle badPackets = enabled(f, BadPacketsVehicle.class);
            openMountScreen(f, SimItemStack.EMPTY);
            SaddleClick.SHIFT.perform(f);

            f.rideTick();
            moveVehicle(f, START);
            assertEquals(1, badPackets.violations);
        }
    }

    /** The rider's forward key of the tick before walks the donkey while the path's last steps carry it along x. */
    @Test
    void aRiderWalksTheRootForwardWhileItFinishesTheServerPath() throws Exception {
        try (var f = ridden()) {
            BadPacketsVehicle badPackets = enabled(f, BadPacketsVehicle.class);
            move(f, STEP);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            f.rideTick();
            saddle(f);

            // AbstractHorse#getRiddenInput: the 0.98F forward input at the donkey's movement_speed of 0.175.
            assertWalksForwardAlongPath(f, 0.98F, 0.175F);
            assertEquals(0, badPackets.violations);
        }
    }

    /**
     * The leaving rider pushes its mount, whose next ridden travel is hidden behind the target of its path. A
     * set_entity_motion handled after that travel replaces the velocity it left, not the travel itself.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_4"})
    void aMotionAfterAHiddenTravelKeepsThePushInThatTravel(ClientVersion client) throws Exception {
        for (boolean twice : new boolean[] {false, true}) {
            try (var f = ridden(new JavaTickFixture(ProtocolVersion.MODEL, client), "minecraft:donkey", true);
                    var ignored = JavaTickFixture.observeOnly()) {
                Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
                saddle(f);
                f.setPassengers(DONKEY, List.of());
                f.playerPosition(START.add(0.7, 0, 0.9), Vec3.ZERO, Set.of());
                move(f, STEP);
                f.tick(START.add(0.7, 0, 0.9), true);
                Vec3 push = f.player.compensatedEntities.getEntity(DONKEY).deltaMovement;
                assertTrue(push.z < -0.04, push.toString());
                f.setPassengers(DONKEY, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                Vec3 target = START.add(PATH, 0, 0);
                assertHiddenTick(f, target, true, "pushed");
                motion(f, Vec3.ZERO);
                f.pongThrough(f.player.lastTransactionSent.get());
                Vec3 end = target.add(push.x, 0, push.z);
                if (!twice) {
                    assertExactTick(f, end, true, "after the motion");
                } else {
                    PredictionResult result = controlledTick(f, end.add(push.x, 0, push.z), true, "pushed twice");
                    assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
                }
            }
        }
    }

    /**
     * LivingEntity#isVisuallySwimming: a FALL_FLYING pose whose glide the server ended slows LocalPlayer#modifyInput until
     * Player#updatePlayerPose ends that tick, and the root travels on that input in the next.
     */
    @Test
    void aGlideThatEndsOnASteeredMountSlowsItForOneTick() throws Exception {
        double full = 0.98F * (0.175F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
        double first = full * 0.3F;
        double second = first * (0.6F * 0.91F) + full;
        try (var f = ridden()) {
            endGlide(f);
            assertExactTick(f, START.add(0, 0, first), true, "slowed");
            assertExactTick(f, START.add(0, 0, first + second), true, "after");
        }
        try (var f = ridden()) {
            endGlide(f);
            assertExactTick(f, START.add(0, 0, first), true, "slowed");
            double slowedTwice = first * (0.6F * 0.91F) + first;
            PredictionResult result = controlledTick(f, START.add(0, 0, first + slowedTwice), true, "slowed twice");
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** A crawler that mounts keeps its SWIMMING pose until Player#updatePlayerPose ends the first ride tick. */
    @Test
    void aCrawlThatEndsOnASteeredMountSlowsItForOneTick() throws Exception {
        double first = 0.98F * (0.175F * (0.21600002F / (0.6F * 0.6F * 0.6F))) * 0.3F;
        try (var f = ridden()) {
            saddle(f);
            assertExactTick(f, START, true, "saddled");
            f.player.refreshPlayerPose(Pose.SWIMMING);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            assertExactTick(f, START, true, "crawl ends");
            assertExactTick(f, START.add(0, 0, first), true, "slowed");
        }
    }

    private static void endGlide(JavaTickFixture f) throws Exception {
        saddle(f);
        f.player.isGliding = true;
        assertExactTick(f, START, true, "gliding");
        f.player.isGliding = false;
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        assertExactTick(f, START, true, "glide ends");
    }

    /**
     * Controlled ticks from interpolation step 2 of 3 under {@code input} forward at {@code speed}, as
     * LivingEntity#travelInAir moves them on stone. The passive root stood still, so its first move is horizontal only
     * and Entity#move leaves it off the ground for the next tick.
     */
    private static void assertWalksForwardAlongPath(JavaTickFixture f, double input, float speed) {
        float blockFriction = 0.6F;
        double onGround = input * (speed * (0.21600002F / (blockFriction * blockFriction * blockFriction)));
        double inAir = input * (speed * 0.1F);
        float groundFriction = blockFriction * 0.91F;
        float airFriction = 0.91F;

        double velocity = onGround;
        double z = START.z + velocity;
        assertExactTick(f, new Vec3(START.x + PATH * 2 / 3, START.y, z), false, "tick 1");
        velocity = velocity * groundFriction + inAir;
        z += velocity;
        assertExactTick(f, new Vec3(START.x + PATH, START.y, z), true, "tick 2");
        velocity = velocity * airFriction + onGround;
        z += velocity;
        assertExactTick(f, new Vec3(START.x + PATH, START.y, z), true, "tick 3");
        velocity = velocity * groundFriction + onGround;
        z += velocity;
        assertExactTick(f, new Vec3(START.x + PATH, START.y, z), true, "tick 4");
    }

    /** {@link #assertExactTick} for a move that names the target of the path in place of the root's own travel. */
    private static void assertHiddenTick(JavaTickFixture f, Vec3 target, boolean onGround, String tick) {
        PredictionResult result = controlledTick(f, target, onGround, tick);
        assertFalse(result.hasFlag(VehicleOffset.class), tick + ": " + describe(result));
    }

    /** A controlled tick: the rider's Rot, then the root's MoveVehicle at {@code to} with its own on-ground bit. */
    private static void assertExactTick(JavaTickFixture f, Vec3 to, boolean onGround, String tick) {
        PredictionResult result = controlledTick(f, to, onGround, tick);
        assertTrue(exact(result), tick + ": " + describe(result));
    }

    private static PredictionResult controlledTick(JavaTickFixture f, Vec3 to, boolean onGround, String tick) {
        assertTrue(controls(f), tick);
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        var rot = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(to, f.player.xRot, f.player.yRot, onGround);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertNotSame(before, result, tick + " committed no prediction");
        return result;
    }

    @Test
    void aFirstControlledMoveFarFromTheRootIsSetBack() throws Exception {
        try (var f = ridden()) {
            saddle(f);

            assertTrue(switchWindowOpen(f, DONKEY));
            PredictionResult far = f.rideTick(START.add(0, 0, FAR), true);
            assertTrue(far.hasFlag(VehicleOffset.class), describe(far));
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), describe(far));
        }
    }

    /** Before 1.21.5, AbstractHorse#isSaddled reads FLAG_SADDLE from DATA_ID_FLAGS, which the server syncs. */
    @Test
    void aLegacySaddleFlagSwitchesControl() throws Exception {
        try (var f = RecordReceiveFixture.olderHost(ProtocolVersion.V1_21_4)) {
            CompensatedEntities entities = f.player.compensatedEntities;
            entities.addEntity(DONKEY, EntityTypeIds.DONKEY, START, 0, 0, 0);
            assertTrue(entities.vehicles.applyVehiclePassengers(DONKEY, new int[] {f.player.entityID}));
            PacketEntity donkey = entities.getEntity(DONKEY);
            f.player.packetStateData.acceptedClientTick += switchWindowTicks();
            assertFalse(entities.vehicles.isVehicleSwitchBufferActiveFor(donkey));

            // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME, then with FLAG_SADDLE too.
            entities.updateEntityMetadata(DONKEY, horseFlags(0x02));
            assertFalse(entities.vehicles.isVehicleSwitchBufferActiveFor(donkey));
            entities.updateEntityMetadata(DONKEY, horseFlags(0x06));
            assertTrue(entities.vehicles.canClientAuthoritativelyMoveVisibleRoot(donkey));
            assertTrue(entities.vehicles.isVehicleSwitchBufferActiveFor(donkey));

            f.player.packetStateData.acceptedClientTick += switchWindowTicks();
            entities.updateEntityMetadata(DONKEY, horseFlags(0x06));
            assertFalse(entities.vehicles.isVehicleSwitchBufferActiveFor(donkey));
            entities.updateEntityMetadata(DONKEY, horseFlags(0x02));
            assertFalse(entities.vehicles.canClientAuthoritativelyMoveVisibleRoot(donkey));
            assertTrue(entities.vehicles.isVehicleSwitchBufferActiveFor(donkey));
        }
    }

    private static List<EntityMetadata.Entry> horseFlags(int flags) {
        return horseFlags(17, flags);
    }

    private static List<EntityMetadata.Entry> horseFlags(int index, int flags) {
        return List.of(new EntityMetadata.Entry(index, (byte) flags, ByteBuffer.allocate(0)));
    }

    /**
     * AbstractNautilus#getControllingPassenger needs Mob#isSaddled, whose LivingEntity#isEquippableInSlot reads
     * AbstractNautilus#canUseSlot: a live, adult, tamed nautilus. Entity data that ends any of those takes control
     * from the rider without new equipment, so the client stops sending MoveVehicle.
     */
    @ParameterizedTest
    @EnumSource(SaddleSlotLoss.class)
    void aNautilusThatCanNoLongerUseItsSaddleHandsControlBack(SaddleSlotLoss loss) throws Exception {
        try (var f = ridden("minecraft:nautilus", false)) {
            CompensatedVehicleState vehicles = f.player.compensatedEntities.vehicles;
            PacketEntity nautilus = f.player.compensatedEntities.getEntity(DONKEY);
            // TamableAnimal's DATA_FLAGS_ID with its tame bit.
            f.player.compensatedEntities.updateEntityMetadata(DONKEY, horseFlags(18, 0x04));
            saddle(f);
            assertTrue(vehicles.mustEchoMoveVehicle(nautilus));
            f.player.packetStateData.acceptedClientTick += switchWindowTicks();
            assertFalse(switchWindowOpen(f, DONKEY));

            f.player.compensatedEntities.updateEntityMetadata(DONKEY, loss.entry);
            assertFalse(((PacketEntityNautilus) nautilus).hasSaddle);
            assertFalse(vehicles.mustEchoMoveVehicle(nautilus));
            assertTrue(switchWindowOpen(f, DONKEY));
        }
    }

    enum SaddleSlotLoss {
        /** AgeableMob's DATA_BABY_ID. */
        BABY(new EntityMetadata.Entry(16, true, ByteBuffer.allocate(0))),
        /** TamableAnimal's DATA_FLAGS_ID without its tame bit. */
        UNTAMED(new EntityMetadata.Entry(18, (byte) 0, ByteBuffer.allocate(0))),
        /** LivingEntity's DATA_HEALTH_ID, which LivingEntity#isAlive reads. */
        DEAD(new EntityMetadata.Entry(9, 0.0F, ByteBuffer.allocate(0)));

        final List<EntityMetadata.Entry> entry;

        SaddleSlotLoss(EntityMetadata.Entry entry) {
            this.entry = List.of(entry);
        }
    }

    /** SkeletonHorse#canUseSlot opens every slot from 1.21.11, so its saddle needs no tamed rider. */
    @Test
    void anUntamedSkeletonHorseTakesItsSaddle() throws Exception {
        try (var f = ridden("minecraft:skeleton_horse", false)) {
            saddle(f);
            assertTrue(controls(f));
            assertTrue(switchWindowOpen(f, DONKEY));
        }
    }

    /** Whether the model's controlling passenger state alone lets a client-tick MoveVehicle move the root. */
    private static boolean controls(JavaTickFixture f) {
        return f.player.compensatedEntities.vehicles.canServerPlayerVehicleBeLocalAuthoritativeForMovementPacket(true);
    }

    private static boolean switchWindowOpen(JavaTickFixture f, int vehicle) {
        return f.player.compensatedEntities.vehicles.isVehicleSwitchBufferActiveFor(
                f.player.compensatedEntities.getEntity(vehicle));
    }

    private static int switchWindowTicks() throws Exception {
        Field ticks = CompensatedVehicleState.class.getDeclaredField("VEHICLE_SWITCH_BUFFER_CLIENT_TICKS");
        ticks.setAccessible(true);
        return ticks.getInt(null);
    }

    /** Passive ticks through the vehicle switch window of a hand-over. */
    private static void rideOutSwitchWindow(JavaTickFixture f) throws Exception {
        assertTrue(switchWindowOpen(f, DONKEY));
        for (int tick = 0; tick < switchWindowTicks(); tick++) f.rideTick();
        assertFalse(switchWindowOpen(f, DONKEY));
    }

    /** The menu slot of the first hotbar slot: saddle, body armor, then the 27 inventory slots. */
    private static final int HOTBAR_0 = 2 + 27;

    private static final int WINDOW = 1;

    enum SaddleClick {
        /** AbstractMountInventoryMenu#quickMoveStack moves it into the empty saddle slot. */
        SHIFT {
            @Override
            void perform(JavaTickFixture f) {
                click(
                        f,
                        HOTBAR_0,
                        0,
                        WindowClickType.QUICK_MOVE,
                        Map.of(0, saddleItem(), HOTBAR_0, SimItemStack.EMPTY),
                        SimItemStack.EMPTY);
            }
        },
        /** Picked up onto the cursor, then put down into the saddle slot. */
        CURSOR {
            @Override
            void perform(JavaTickFixture f) {
                click(f, HOTBAR_0, 0, WindowClickType.PICKUP, Map.of(HOTBAR_0, SimItemStack.EMPTY), saddleItem());
                click(f, 0, 0, WindowClickType.PICKUP, Map.of(0, saddleItem()), SimItemStack.EMPTY);
            }
        },
        /** The first hotbar key over the saddle slot. */
        NUMBER_KEY {
            @Override
            void perform(JavaTickFixture f) {
                click(
                        f,
                        0,
                        0,
                        WindowClickType.SWAP,
                        Map.of(0, saddleItem(), HOTBAR_0, SimItemStack.EMPTY),
                        SimItemStack.EMPTY);
            }
        };

        abstract void perform(JavaTickFixture f);
    }

    private static void openMountScreen(JavaTickFixture f, SimItemStack saddle) {
        openMountScreen(f, DONKEY, saddle);
    }

    /** The server opens {@code mount}'s screen, holding {@code saddle}, with a saddle in the first hotbar slot. */
    private static void openMountScreen(JavaTickFixture f, int mount, SimItemStack saddle) {
        var open = new ClientboundMountScreenOpen(WINDOW, 0, mount);
        var openEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOUNT_SCREEN_OPEN, open, false);
        new PacketPlayerWindow().onMountScreenOpen(openEvent, f.player, open);
        f.player.getInventory().onMountScreenOpen(openEvent, f.player, open);
        openEvent.tasksAfter().forEach(Runnable::run);

        var items = new ArrayList<SimItemStack>();
        for (int slot = 0; slot < 2 + 36; slot++) items.add(SimItemStack.EMPTY);
        items.set(0, saddle);
        if (saddle.isEmpty()) items.set(HOTBAR_0, saddleItem());
        var content = new InventoryPackets.Content(WINDOW, 1, items, SimItemStack.EMPTY);
        var contentEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, type(InventoryPackets.Content.class), content, false);
        f.player.getInventory().onContainerSetContent(contentEvent, f.player, content);
        contentEvent.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void setSlot(JavaTickFixture f, int slot, SimItemStack item) {
        var packet = new InventoryPackets.Slot(WINDOW, 2, slot, item);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, type(InventoryPackets.Slot.class), packet, false);
        f.player.getInventory().onContainerSetSlot(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** A click between client ticks, as AbstractContainerScreen#slotClicked sends it, forwarded to the server. */
    private static void click(
            JavaTickFixture f,
            int slot,
            int button,
            WindowClickType clickType,
            Map<Integer, SimItemStack> changed,
            SimItemStack carried) {
        var click = new InventoryClick(WINDOW, 1, slot, button, clickType, changed, carried);
        var event = new PacketReceiveEvent<>(f.fixture.user, ConnectionPhase.PLAY, type(InventoryClick.class), click);
        f.player.getInventory().onContainerClick(event, f.player, click);
        assertFalse(event.isCancelled());
        f.player.getInventory().onClickForwarded(click);
    }

    /** A MoveVehicle at {@code to} after the rider's Rot, whether or not the root accepts it. */
    private static void moveVehicle(JavaTickFixture f, Vec3 to) {
        var rot = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(to, f.player.xRot, f.player.yRot, true);
        f.tickEnd();
    }

    private static SimItemStack saddleItem() {
        return ItemUtil.modelItems().stack("minecraft:saddle", 1);
    }

    private static JavaTickFixture ridden() throws Exception {
        return ridden(true);
    }

    private static JavaTickFixture ridden(boolean tamed) throws Exception {
        return ridden("minecraft:donkey", tamed);
    }

    /** An unsaddled {@code type} under the rider, mounted through set_passengers, after a second of passive riding. */
    private static JavaTickFixture ridden(String type, boolean tamed) throws Exception {
        return ridden(new JavaTickFixture(), type, tamed);
    }

    private static JavaTickFixture ridden(JavaTickFixture f, String type, boolean tamed) throws Exception {
        f.place(START.add(0, 1, 0), Vec3.ZERO);
        send(
                f,
                ClientboundPackets.ADD_ENTITY,
                new ClientboundAddEntity(DONKEY, type, new Vec3d(START.x, START.y, START.z), 0, 0, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        if (tamed) {
            // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME.
            f.player.compensatedEntities.updateEntityMetadata(
                    DONKEY, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        }
        f.setPassengers(DONKEY, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        // A second of passive riding, past the vehicle switch window the mount opens.
        for (int tick = 0; tick < 20; tick++) f.rideTick();
        return f;
    }

    private static void motion(JavaTickFixture f, Vec3 velocity) {
        var motion = new ClientboundEntityMotion(DONKEY, new Vec3d(velocity.x, velocity.y, velocity.z));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, motion, false);
        f.player.packetEntityReplication.onSetEntityMotion(event, f.player, motion);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void move(JavaTickFixture f, short x) {
        send(
                f,
                ClientboundPackets.MOVE_ENTITY,
                new ClientboundMoveEntity(
                        DONKEY, new EntityDelta.Linear(x, (short) 0, (short) 0), 0, 0, true, true, false));
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void saddle(JavaTickFixture f) {
        sendSaddle(f);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void sendSaddle(JavaTickFixture f) {
        sendSaddle(f, saddleItem());
    }

    private static void sendSaddle(JavaTickFixture f, SimItemStack saddle) {
        sendSaddle(f, DONKEY, saddle);
    }

    /** A set_equipment putting {@code saddle} in {@code mount}'s SADDLE slot. */
    private static void sendSaddle(JavaTickFixture f, int mount, SimItemStack saddle) {
        var packet = new InventoryPackets.Equipment(
                mount, List.of(new InventoryPackets.EquipmentEntry(EquipmentSlot.SADDLE, saddle)));
        send(f, type(InventoryPackets.Equipment.class), packet);
    }

    @SuppressWarnings("unchecked")
    private static <T> PacketType<T> type(Class<T> record) {
        return (PacketType<T>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == record)
                .findFirst()
                .orElseThrow();
    }

    private static <T extends Check> T enabled(JavaTickFixture f, Class<T> type) {
        f.player.setExperimentalChecks(true);
        T check = f.player.checkManager.getCheck(type);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        return check;
    }

    @SuppressWarnings("unchecked")
    private static <T> void send(JavaTickFixture f, PacketType<T> type, T packet) {
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        var replication = f.player.packetEntityReplication;
        Object raw = packet;
        if (raw instanceof ClientboundAddEntity add) {
            replication.onAddEntity((PacketSendEvent<ClientboundAddEntity>) (PacketSendEvent<?>) event, f.player, add);
        } else if (raw instanceof ClientboundMoveEntity move) {
            replication.onMoveEntity(
                    (PacketSendEvent<ClientboundMoveEntity>) (PacketSendEvent<?>) event, f.player, move);
        } else {
            replication.onSetEquipment(
                    (PacketSendEvent<InventoryPackets.Equipment>) (PacketSendEvent<?>) event,
                    f.player,
                    (InventoryPackets.Equipment) raw);
        }
        event.tasksAfter().forEach(Runnable::run);
    }
}
