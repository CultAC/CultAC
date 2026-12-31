package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

class JavaTravelAttributeTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SNEAK =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    // LivingEntity#travel: moveRelative(0.1F, 0.98F forward input), then the 0.6F * 0.91F ground friction.
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    // JavaTickFixture's floor ends at x = 9; the player's box overhangs it by 0.27.
    private static final double EDGE_X = 9.27;
    // Sneaking hides 0.047 of edge velocity at sneaking_speed 0.3 and 0.156 at 1.0, on top of the sneaking input.
    private static final double EDGE_SNEAK = 0.2;
    // LivingEntity#travelRidden: the 0.98F forward input at a horse's getRiddenSpeed, its movement_speed 0.225.
    private static final double RIDDEN_WALK = (double) 0.98F * (double) 0.225F;
    /** LivingEntity#travelInWater leaves a horse resting on the floor 0 * 0.8 - 0.08 / 16 of Y motion. */
    private static final double RESTING_IN_WATER_Y = -0.08D / 16.0D;

    @Test
    void waterMovementEfficiencyWalksAtLandSpeedInWater() throws Exception {
        try (var f = inWater()) {
            attribute(f, "minecraft:water_movement_efficiency", 0.0, 1.0);

            f.input(FORWARD);
            // LivingEntity#travelInWater: speed 0.02F lerps to getSpeed(), slowDown 0.8F to 0.54600006F.
            assertExact(f.tick(new Vec3(0.5, FLOOR_Y, 0.5 + WALK), true));
            f.input(NONE);
            assertExact(f.tick(new Vec3(0.5, FLOOR_Y, 0.5 + WALK + WALK * 0.54600006F), true));
        }
    }

    @Test
    void respawnKeepingModifiersKeepsWaterMovementEfficiency() throws Exception {
        try (var f = inWater()) {
            attribute(f, "minecraft:water_movement_efficiency", 0.0, 1.0);
            respawnInWater(f, ClientboundRespawn.KEEP_ATTRIBUTE_MODIFIERS);

            f.input(FORWARD);
            assertExact(f.tick(new Vec3(0.5, FLOOR_Y, 0.5 + WALK), true));
        }
    }

    @Test
    void sneakingSpeedAttributeSetsTheEdgeSneakVelocity() throws Exception {
        try (var f = new JavaTickFixture()) {
            attribute(f, "minecraft:sneaking_speed", 0.3, 0.7);
            f.place(new Vec3(EDGE_X, FLOOR_Y, 0.5), new Vec3(0, -0.0784000015258789, 0.1));

            f.input(SNEAK);
            assertExact(f.tick(new Vec3(EDGE_X, FLOOR_Y, 0.6), true));
            assertExact(f.tick(new Vec3(EDGE_X, FLOOR_Y, 0.6 + 0.1 * GROUND_FRICTION + EDGE_SNEAK), true));
        }
    }

    @Test
    void aRiddenHorsesWaterMovementEfficiencyWalksAtItsSpeedInWater() throws Exception {
        try (var f = new JavaTickFixture()) {
            riddenHorseInWater(f, 1.0, true);

            // LivingEntity#travelInWater lerps 0.02F to the horse's getRiddenSpeed, its movement_speed 0.225.
            assertExact(rideForward(f, RIDDEN_WALK));
        }
    }

    /**
     * The move a rider sends before ClientPacketListener#handleSetEntityPassengersPacket reads the server's dismount
     * still travels on AbstractHorse#getRiddenInput.
     */
    @Test
    void aRiddenHorseTravelsOnItsRidersInputUntilTheClientReadsItsDismount() throws Exception {
        try (var f = new JavaTickFixture()) {
            riddenHorseInWater(f, 1.0, true);
            f.setPassengers(100, List.of());
            assertTrue(f.player.compensatedEntities.vehicles.hasPendingServerDismount());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());

            JavaTickFixture.assertVehicleExact(rideForward(f, RIDDEN_WALK), 0);
        }
    }

    @Test
    void anAirborneRiddenHorseHalvesItsWaterMovementEfficiency() throws Exception {
        try (var f = new JavaTickFixture()) {
            riddenHorseInWater(f, 1.0, false);

            // travelInWater halves water_movement_efficiency while the horse is off the ground.
            float speed = 0.02F + (0.225F - 0.02F) * 0.5F;
            assertExact(rideForward(f, (double) 0.98F * (double) speed));
        }
    }

    @Test
    void aRiddenSkeletonHorseLerpsItsWaterSlowDownWithItsWaterMovementEfficiency() throws Exception {
        for (float efficiency : new float[] {1.0F, 0.5F}) {
            try (var f = new JavaTickFixture()) {
                riddenInWater(f, EntityTypeIds.SKELETON_HORSE, efficiency, true);

                // LivingEntity#travelInWater lerps SkeletonHorse#getWaterSlowDown's .96F toward 0.54600006F.
                double accelerated = (double) 0.98F * (double) (0.02F + (0.2F - 0.02F) * efficiency);
                // The horse moves with the keys of the tick before.
                f.input(NONE);
                assertExact(rideForward(f, accelerated));
                float slowDown = 0.96F + (0.54600006F - 0.96F) * efficiency;
                assertExact(rideForward(f, accelerated + accelerated * slowDown));
            }
        }
    }

    /**
     * A saddled horse at (0.5, FLOOR_Y, 0.5) in water with its water_movement_efficiency, mounted by the player
     * through set_passengers, after one stationary ridden tick reporting {@code onGround}.
     */
    private static void riddenHorseInWater(JavaTickFixture f, double waterMovementEfficiency, boolean onGround) {
        riddenInWater(f, EntityTypeIds.HORSE, waterMovementEfficiency, onGround);
    }

    /** {@link #riddenHorseInWater} for a saddled horse of this type. */
    private static void riddenInWater(JavaTickFixture f, int type, double waterMovementEfficiency, boolean onGround) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 3; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, z), BlockIds.WATER.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.compensatedEntities.addEntity(100, type, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
        ((PacketEntityHorse) f.player.compensatedEntities.getEntity(100)).hasSaddle = true;
        var packet = new ClientboundSetPassengers(100, List.of(f.player.entityID));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.pongThrough(sendAttribute(f, 100, "minecraft:water_movement_efficiency", 0.0, waterMovementEfficiency));
        // Entity#move reports the ground only for a downward move it clipped, so a horse resting in water keeps sinking.
        if (onGround) {
            f.player.checkManager.getSimulationProcessor().seedStartingVelocity(new Vec3(0, RESTING_IN_WATER_Y, 0));
        }
        // AbstractHorse#tick runs before LocalPlayer#rideTick hands it this tick's keys.
        f.input(FORWARD);
        f.rideTick(new Vec3(0.5, FLOOR_Y, 0.5), onGround);
    }

    private static PredictionResult rideForward(JavaTickFixture f, double distance) {
        return f.rideTick(new Vec3(0.5, FLOOR_Y, 0.5 + distance), true);
    }

    private static JavaTickFixture inWater() throws Exception {
        var f = new JavaTickFixture();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 2; z++) {
                for (int y = FLOOR_Y; y <= FLOOR_Y + 2; y++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.WATER.defaultState());
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
        return f;
    }

    /** A respawn with no following attribute packet, after which the client has loaded into the level. */
    private static void respawn(JavaTickFixture f, byte dataToKeep) {
        f.fixture.respawn(dataToKeep);
        SetbackFixtures.setLoaded(f.player.getSetbackTeleportUtil(), true);
        f.player.packetStateData.playerLoadedIntoLevel = true;
    }

    private static void respawnInWater(JavaTickFixture f, byte dataToKeep) {
        respawn(f, dataToKeep);
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
    }

    private static AttributeSnapshot snapshot(String name, double base, double added) {
        return new AttributeSnapshot(
                name,
                base,
                List.of(new AttributeModifier("test:modifier", added, AttributeModifier.Operation.ADD_VALUE)));
    }

    private static void attribute(JavaTickFixture f, String name, double base, double added) {
        f.player.compensatedEntities.updateAttributes(f.player.entityID, List.of(snapshot(name, base, added)));
    }

    /** An update_attributes for the player; the transaction of its trailing ping. */
    private static int sendAttribute(JavaTickFixture f, String name, double base, double added) {
        return sendAttribute(f, f.player.entityID, name, base, added);
    }

    /** An update_attributes for {@code entityId}; the transaction of its trailing ping. */
    private static int sendAttribute(JavaTickFixture f, int entityId, String name, double base, double added) {
        var packet = new ClientboundUpdateAttributes(entityId, List.of(snapshot(name, base, added)));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, packet, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
