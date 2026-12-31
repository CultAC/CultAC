package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveMobEffect;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateMobEffect;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHook;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import org.mockito.Mockito;

/**
 * Entity#rideTick zeroes the passenger's delta movement, then LivingEntity#travel moves it by its own input and applies
 * gravity and air drag; Entity#positionRider replaces only the position. With no dismount resync written, the first
 * free move starts from that velocity.
 */
class DismountRideTickVelocityTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final int VEHICLE = 100;
    private static final Vec3 VEHICLE_AT = new Vec3(0.5, FLOOR_Y, 0.5);
    /** LivingEntity#travelInAir: one tick of gravity from a zero delta, then the 0.98 vertical drag. */
    private static final double FALL = -0.08 * 0.98F;
    /** LocalPlayer#modifyInput's 0.98 at Player#getFlyingSpeed, then the 0.91 air drag. */
    private static final double FORWARD_DRIFT = 0.98F * (double) 0.02F * 0.91F;
    /** The first free move's own forward key at Player#getFlyingSpeed. */
    private static final double FORWARD_INPUT = 0.98F * (double) 0.02F;
    /** LivingEntity#travelInAir: levitation 0 lifts a zero delta a fifth of 0.05, then the 0.98 vertical drag. */
    private static final double LEVITATION_RISE = 0.05 * 0.2 * 0.98F;

    /** LocalPlayer#moveTowardsClosestSpace's 0.1 east, then the 0.91 air drag of LivingEntity#travelInAir. */
    private static final double CLOSEST_SPACE_DRIFT = 0.1 * 0.91F;

    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);

    static Stream<Arguments> endings() {
        var arguments = new ArrayList<Arguments>();
        for (ClientVersion version : List.of(ClientVersion.V_26_3, ClientVersion.V_1_21_4, ClientVersion.V_1_21_2)) {
            arguments.add(Arguments.of(version, false));
            arguments.add(Arguments.of(version, true));
        }
        return arguments.stream();
    }

    @ParameterizedTest
    @MethodSource("endings")
    void withoutInputTheFirstMoveFallsFromTheRideTickGravity(ClientVersion version, boolean removeSeat)
            throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            dismount(f, removeSeat);
            assertEquals(new Vec3(0, FALL, 0), f.player.compensatedEntities.getSelf().deltaMovement);
            PredictionResult move = f.tick(position(f).add(0, FALL, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    @ParameterizedTest
    @MethodSource("endings")
    void forwardInputOnTheRideTickCarriesItsAirDrift(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f, FORWARD);
            dismount(f, removeSeat);
            f.input(NONE);
            PredictionResult move = f.tick(position(f).add(0, FALL, FORWARD_DRIFT), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /** The ride tick's keys are the last player_input the client sent, so a drift with no forward key flags. */
    @ParameterizedTest
    @MethodSource("endings")
    void forwardDriftWithoutForwardInputOnTheRideTickFlags(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            dismount(f, removeSeat);
            f.input(FORWARD);
            PredictionResult move = f.tick(position(f).add(0, FALL, FORWARD_DRIFT + FORWARD_INPUT), false);
            assertTrue(move.getFlagSeverity() > 0.0, describe(move));
        }
    }

    /** Entity#move consumes a multiplier the ride tick before wrote and zeroes the delta before gravity. */
    @ParameterizedTest
    @MethodSource("endings")
    void aMultiplierTheLastRideMoveConsumedLeavesOnlyTheFall(ClientVersion version, boolean removeSeat)
            throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f, FORWARD);
            Vec3 seat = rideTickSeat(f);
            f.player.compensatedWorld.updateBlock(
                    BlockPos.containing(seat.x, seat.y + 1.75, seat.z), BlockIds.COBWEB.defaultState());
            f.rideTick();
            f.player.compensatedWorld.updateBlock(
                    BlockPos.containing(seat.x, seat.y + 1.75, seat.z), BlockIds.AIR.defaultState());
            f.rideTick();
            dismount(f, removeSeat);
            f.input(NONE);
            PredictionResult move = f.tick(position(f).add(0, FALL, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    @ParameterizedTest
    @MethodSource("endings")
    void aMountAndDismountWithNoRideTickBetweenKeepTheOnFootVelocity(ClientVersion version, boolean removeSeat)
            throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            f.place(VEHICLE_AT, Vec3.ZERO);
            PredictionResult standing = f.tick(VEHICLE_AT, true);
            assertTrue(exact(standing), describe(standing));
            mount(f);
            dismount(f, removeSeat);
            assertEquals(Vec3.ZERO, f.player.compensatedEntities.getSelf().deltaMovement);
        }
    }

    /** Before 1.21.4 the first ride tick keeps the mounting tick's ground state; gravity still applies. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSingleRideTickBefore1_21_4StillLeavesTheFall(boolean removeSeat) throws Exception {
        try (var f = fixture(ClientVersion.V_1_21_2);
                var ignored = observeOnly(true)) {
            f.place(VEHICLE_AT, Vec3.ZERO);
            PredictionResult standing = f.tick(VEHICLE_AT, true);
            assertTrue(exact(standing), describe(standing));
            mount(f);
            f.rideTick();
            dismount(f, removeSeat);
            PredictionResult move = f.tick(position(f).add(0, FALL, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    @ParameterizedTest
    @MethodSource("endings")
    void levitationLostAfterTheLastRideTickLeavesTheRise(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            levitation(f, true);
            f.rideTick();
            levitation(f, false);
            dismount(f, removeSeat);
            PredictionResult move = f.tick(position(f).add(0, LEVITATION_RISE, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    @ParameterizedTest
    @MethodSource("endings")
    void waterPlacedAfterTheLastRideTickLeavesTheFall(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            Vec3 seat = rideTickSeat(f);
            BlockPos head = BlockPos.containing(seat.x, seat.y + 1, seat.z);
            f.player.compensatedWorld.updateBlock(head, BlockIds.WATER.defaultState());
            dismount(f, removeSeat);
            f.player.compensatedWorld.updateBlock(head, BlockIds.AIR.defaultState());
            PredictionResult move = f.tick(position(f).add(0, FALL, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /** LivingEntity#travelInWater: the 0.8 vertical drag of a zero delta, then the fluid gravity of 0.08 / 16. */
    @ParameterizedTest
    @MethodSource("endings")
    void aRideTickInStillWaterLeavesTheFluidGravity(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            pool(f, BlockIds.WATER.defaultState());
            f.rideTick();
            dismount(f, removeSeat);
            pool(f, BlockIds.AIR.defaultState());
            PredictionResult move = f.tick(position(f).add(0, -0.005, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /**
     * AbstractBoat#tick takes its status from the box before it moves, so a boat whose top surfaces on the last ride
     * tick is still under water for that tick and its passenger travels in water.
     */
    @ParameterizedTest
    @MethodSource("endings")
    void aBoatSurfacingOnTheLastRideTickLeavesItsPassengerInWater(ClientVersion version, boolean removeSeat)
            throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            for (int x = -4; x <= 4; x++) {
                for (int z = -4; z <= 4; z++) {
                    for (int y = FLOOR_Y; y <= FLOOR_Y + 2; y++) {
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.WATER.defaultState());
                    }
                }
            }
            double surfacingY = FLOOR_Y + 2 + 8.0 / 9.0 - 0.5625;
            Vec3 under = new Vec3(0.5, surfacingY - 0.05, 0.5);
            Vec3 surfaced = new Vec3(0.5, surfacingY + 0.01, 0.5);
            f.place(VEHICLE_AT, Vec3.ZERO);
            f.tick(VEHICLE_AT, true);
            f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.OAK_BOAT, under, 0, 0, 0);
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
            f.rideTick(under, false);
            f.rideTick(under, false);
            f.rideTick(surfaced, false);
            dismount(f, removeSeat);
            PredictionResult move = f.tick(position(f).add(0, -0.005, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /**
     * LivingEntity#jumpOutOfFluid after the rider presses into a wall: the isFree box ends on the wall's face. 26.3's
     * LevelReader#findBlocksIn includes the cell beyond that face, so a waterlogged trapdoor there keeps the 26.3 rider
     * in the water's fluid gravity, while older clients scan only to the face and hop.
     */
    @ParameterizedTest
    @ValueSource(strings = {"V_26_3", "V_26_2"})
    void aLiquidCellPastTheWallFaceBlocksOnly26_3sPassengerHop(String release) throws Exception {
        ClientVersion version = ClientVersion.valueOf(release);
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            var registry = DataTables.defaults().registry();
            int trapdoor = registry.with(registry.block("minecraft:oak_trapdoor").defaultState(), "facing", "east");
            trapdoor = registry.with(registry.with(trapdoor, "open", "true"), "waterlogged", "true");
            for (int z = -1; z <= 1; z++) {
                for (int y = FLOOR_Y; y <= FLOOR_Y + 3; y++) {
                    for (int x = -1; x <= 1; x++) {
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z),
                                y <= FLOOR_Y + 1 ? BlockIds.WATER.defaultState() : BlockIds.AIR.defaultState());
                    }
                    f.player.compensatedWorld.updateBlock(new BlockPos(2, y, z),
                            y == FLOOR_Y + 2 && z == 0 ? trapdoor : BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            // The seat's feet sit at 65.5, in the upper water cell; the isFree box starts above the water.
            Vec3 stand = new Vec3(1.69, FLOOR_Y + 0.125, 0.5);
            f.place(new Vec3(stand.x, FLOOR_Y, stand.z), Vec3.ZERO);
            f.player.xRot = -90;
            f.tick(new Vec3(stand.x, FLOOR_Y, stand.z), true);
            f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.ARMOR_STAND, stand, 0, 0, 0);
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
            f.input(FORWARD);
            f.rideTick();
            f.rideTick();
            f.input(NONE);
            dismount(f, false);
            for (int z = -1; z <= 1; z++) {
                for (int y = FLOOR_Y; y <= FLOOR_Y + 3; y++) {
                    for (int x = -1; x <= 2; x++) {
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.AIR.defaultState());
                    }
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            // LivingEntity#travelInWater: the 0.8 drag of a zero delta, then the fluid gravity of 0.08 / 16.
            double carried = version.isNewerThanOrEquals(ClientVersion.V_26_3) ? -0.005 : 0.3F;
            PredictionResult move = f.tick(position(f).add(0, carried, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /** A ride tick in powder snow travels in air, then PowderSnowBlock#entityInside sticks the first move. */
    @ParameterizedTest
    @MethodSource("endings")
    void aRideTickInPowderSnowLeavesTheFallItsMultiplierScales(ClientVersion version, boolean removeSeat)
            throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            Vec3 seat = rideTickSeat(f);
            BlockPos feet = BlockPos.containing(seat.x, seat.y, seat.z);
            f.player.compensatedWorld.updateBlock(feet, BlockIds.POWDER_SNOW.defaultState());
            f.rideTick();
            dismount(f, removeSeat);
            f.player.compensatedWorld.updateBlock(feet, BlockIds.AIR.defaultState());
            PredictionResult move = f.tick(position(f).add(0, FALL * 1.5, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /** LivingEntity#handleRelativeFrictionAndCalculateMovement climbs 0.2 with the jump key on a ladder. */
    @ParameterizedTest
    @MethodSource("endings")
    void aJumpOnALadderLeavesTheClimb(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            Vec3 seat = rideTickSeat(f);
            BlockPos feet = BlockPos.containing(seat.x, seat.y, seat.z);
            f.player.compensatedWorld.updateBlock(feet, BlockIds.LADDER.defaultState());
            f.input(JUMP);
            f.rideTick();
            dismount(f, removeSeat);
            f.input(NONE);
            f.player.compensatedWorld.updateBlock(feet, BlockIds.AIR.defaultState());
            PredictionResult move = f.tick(position(f).add(0, (0.2 - 0.08) * 0.98F, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /**
     * Player#onClimbable is false in flight, so neither LivingEntity#handleOnClimbable nor the 0.2 climb runs:
     * the rider keeps LocalPlayer#aiStep's flying ascent, less gravity and drag. Player#travel flies a passenger
     * through LivingEntity#travel, and the first free flight moves by that velocity.
     */
    @ParameterizedTest
    @MethodSource("endings")
    void aFlyingRiderOnALadderDoesNotClimb(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            f.player.canFly = f.player.isFlying = true;
            f.player.flySpeed = 0.05F;
            Vec3 seat = rideTickSeat(f);
            BlockPos feet = BlockPos.containing(seat.x, seat.y, seat.z);
            f.player.compensatedWorld.updateBlock(feet, BlockIds.LADDER.defaultState());
            f.input(JUMP);
            f.rideTick();
            dismount(f, removeSeat);
            f.input(NONE);
            f.player.compensatedWorld.updateBlock(feet, BlockIds.AIR.defaultState());
            double ascent = (f.player.flySpeed * 3.0F - 0.08) * 0.98F;
            assertEquals(ascent, f.player.compensatedEntities.getSelf().deltaMovement.y, 1e-9);
            // Flight exempts the move; its offset still measures the carried velocity.
            PredictionResult move = f.tick(position(f).add(0, ascent, 0), false);
            assertTrue(move.getOffset() < 1.0E-5, describe(move));
        }
    }

    /**
     * Entity#baseTick pushes the rider by the water current before LocalPlayer#aiStep's double-tap starts flight on
     * a saddled horse it controls, so the takeoff tick keeps the current: Player#isPushedByFluid reads the flight
     * the tick started with. The flight's travelInAir then drags it by 0.91.
     */
    @ParameterizedTest
    @MethodSource("endings")
    void aTakeoffOnAHorseKeepsTheCurrentItsRideTickStartedIn(ClientVersion version, boolean removeSeat)
            throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            f.place(VEHICLE_AT, new Vec3(0, FALL, 0));
            PredictionResult standing = f.tick(VEHICLE_AT, true);
            assertTrue(exact(standing), describe(standing));
            f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.HORSE, VEHICLE_AT, 0, 0, 0);
            ((PacketEntityHorse) f.player.compensatedEntities.getEntity(VEHICLE)).hasSaddle = true;
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.canFly = true;
            f.player.flySpeed = 0.05F;
            f.rideTick();
            // A layer through the rider's body whose level rises towards +X, so its block flows along +X alone.
            int layer = (int) Math.floor(rideTickSeat(f).y) + 1;
            var registry = DataTables.defaults().registry();
            for (int x = -8; x <= 8; x++) {
                int water = registry.with(
                        BlockIds.WATER.defaultState(), "level", Integer.toString(Math.max(1, Math.min(7, x + 4))));
                for (int z = -8; z <= 8; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, layer, z), water);
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            // The first press arms Player#jumpTriggerTime; the second toggles before travel.
            f.input(JUMP);
            f.rideTick();
            f.input(NONE);
            f.rideTick();
            f.input(JUMP);
            f.abilities(true);
            f.rideTick();
            dismount(f, removeSeat);
            // A player's current is not normalized: one block's unit flow scaled by 0.014.
            assertEquals(0.014 * 0.91F, f.player.compensatedEntities.getSelf().deltaMovement.x, 1e-9);
        }
    }

    /**
     * FishingHook#pullEntity adds to the rider's delta movement in the packet handler, and the next Entity#rideTick
     * zeroes it before the passenger travels: a pull with a ride tick after it leaves only that tick's fall.
     */
    @ParameterizedTest
    @MethodSource("endings")
    void aPullBeforeARideTickIsZeroedByIt(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            pull(f);
            f.rideTick();
            dismount(f, removeSeat);
            PredictionResult move = f.tick(position(f).add(0, FALL, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /** A pull the dismount follows before any ride tick stays in the delta movement the first free move starts from. */
    @ParameterizedTest
    @MethodSource("endings")
    void aPullTheDismountFollowsCarriesIntoTheFirstFreeMove(ClientVersion version, boolean removeSeat)
            throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            Vec3 pull = pull(f);
            dismount(f, removeSeat);
            Vec3 velocity = new Vec3(0, FALL, 0).add(pull);
            Vec3 move = new Vec3(velocity.x, velocity.y, velocity.z);
            PredictionResult result = f.tick(position(f).add(move), false);
            assertTrue(exact(result), describe(result));
        }
    }

    /**
     * LivingEntity#handleRelativeFrictionAndCalculateMovement climbs 0.2 with the jump key only for an entity
     * PowderSnowBlock#canEntityWalkOnPowderSnow accepts, here by its leather boots. From 1.21.5 it reads the
     * previous tick's box-wide powder snow contact, which Entity#baseTick keeps, while the feet are in air; before
     * that it reads Entity#getInBlockState, the air at the rider's feet, and the rider only falls.
     */
    @ParameterizedTest
    @MethodSource("endings")
    void powderSnowBesideTheSeatLiftsAJumpingRider(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f, new Vec3(0.75, FLOOR_Y, 0.5), NONE);
            f.player
                    .getInventory()
                    .inventory
                    .getInventoryStorage()
                    .setItem(Inventory.SLOT_BOOTS, ItemUtil.modelItems().stack("minecraft:leather_boots", 1));
            Vec3 seat = rideTickSeat(f);
            BlockPos beside = BlockPos.containing(seat.x + 0.5, seat.y, seat.z);
            assertTrue(BlockPos.containing(seat.x, seat.y, seat.z).getX() != beside.getX());
            f.player.compensatedWorld.updateBlock(beside, BlockIds.POWDER_SNOW.defaultState());
            f.input(JUMP);
            f.rideTick();
            f.rideTick();
            dismount(f, removeSeat);
            f.input(NONE);
            f.player.compensatedWorld.updateBlock(beside, BlockIds.AIR.defaultState());
            double left = version.isOlderThan(ClientVersion.V_1_21_5) ? FALL : (0.2 - 0.08) * 0.98F;
            PredictionResult move = f.tick(position(f).add(0, left, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /**
     * From 1.21.11 through 26.2 LocalPlayer#aiStep runs LocalPlayer#moveTowardsClosestSpace for a passenger too: a seat
     * inside a block with only its east side free sets the delta's x to 0.1, which LivingEntity#travelInAir's 0.91 air
     * drag leaves for the dismount.
     */
    @ParameterizedTest
    @MethodSource("pushingVersions")
    void aSeatInsideABlockLeavesTheClosestSpacePush(ClientVersion version, boolean teleport) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            List<BlockPos> walls = encloseAllButEast(f);
            f.rideTick();
            dismount(f, false);
            for (BlockPos wall : walls) f.player.compensatedWorld.updateBlock(wall, BlockIds.AIR.defaultState());
            Vec3 from = teleport ? keepDeltaTeleport(f) : position(f);
            PredictionResult move = f.tick(from.add(CLOSEST_SPACE_DRIFT, FALL, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /** From 26.3 LocalPlayer#aiStep pushes only a player that rides nothing, so the same drift flags. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSeatInsideABlockLeavesNoPushFrom26_3(boolean teleport) throws Exception {
        try (var f = fixture(ClientVersion.V_26_3);
                var ignored = observeOnly(true)) {
            ride(f);
            List<BlockPos> walls = encloseAllButEast(f);
            f.rideTick();
            dismount(f, false);
            for (BlockPos wall : walls) f.player.compensatedWorld.updateBlock(wall, BlockIds.AIR.defaultState());
            Vec3 from = teleport ? keepDeltaTeleport(f) : position(f);
            PredictionResult move = f.tick(from.add(CLOSEST_SPACE_DRIFT, FALL, 0), false);
            assertTrue(move.getFlagSeverity() > 0.0, describe(move));
        }
    }

    /** With the east side walled too nothing pushes the passenger, so a drift towards it flags. */
    @ParameterizedTest
    @MethodSource("pushingVersions")
    void aSeatWalledOnEverySideLeavesNoPush(ClientVersion version, boolean teleport) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            List<BlockPos> walls = new ArrayList<>(encloseAllButEast(f));
            Vec3 seat = rideTickSeat(f);
            for (int y = (int) Math.floor(seat.y); y <= (int) Math.floor(seat.y + 1.8); y++) {
                BlockPos east = new BlockPos((int) Math.floor(seat.x) + 1, y, (int) Math.floor(seat.z));
                f.player.compensatedWorld.updateBlock(east, BlockIds.STONE.defaultState());
                walls.add(east);
            }
            f.rideTick();
            dismount(f, false);
            for (BlockPos wall : walls) f.player.compensatedWorld.updateBlock(wall, BlockIds.AIR.defaultState());
            Vec3 from = teleport ? keepDeltaTeleport(f) : position(f);
            PredictionResult move = f.tick(from.add(CLOSEST_SPACE_DRIFT, FALL, 0), false);
            assertTrue(move.getFlagSeverity() > 0.0, describe(move));
        }
    }

    static Stream<Arguments> pushingVersions() {
        var arguments = new ArrayList<Arguments>();
        for (ClientVersion version : List.of(ClientVersion.V_26_2, ClientVersion.V_26_1, ClientVersion.V_1_21_11)) {
            arguments.add(Arguments.of(version, false));
            arguments.add(Arguments.of(version, true));
        }
        return arguments.stream();
    }

    /** Stone through the seat's block and its west, north and south neighbors, over the standing box's height. */
    private static List<BlockPos> encloseAllButEast(JavaTickFixture f) throws Exception {
        Vec3 seat = rideTickSeat(f);
        int x = (int) Math.floor(seat.x);
        int z = (int) Math.floor(seat.z);
        List<BlockPos> walls = new ArrayList<>();
        for (int y = (int) Math.floor(seat.y); y <= (int) Math.floor(seat.y + 1.8); y++) {
            for (BlockPos wall : List.of(
                    new BlockPos(x, y, z),
                    new BlockPos(x - 1, y, z),
                    new BlockPos(x, y, z - 1),
                    new BlockPos(x, y, z + 1))) {
                f.player.compensatedWorld.updateBlock(wall, BlockIds.STONE.defaultState());
                walls.add(wall);
            }
        }
        return walls;
    }

    /** A teleport to a free spot that keeps the delta movement, as a player_position with relative deltas does. */
    private static Vec3 keepDeltaTeleport(JavaTickFixture f) {
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        Vec3 target = new Vec3(3.5, FLOOR_Y + 3, 3.5);
        f.playerPosition(
                target,
                Vec3.ZERO,
                Set.of(Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z));
        return target;
    }

    /** ClientPacketListener#handleSetEntityMotion sets a passenger's delta, which the dismount keeps. */
    @ParameterizedTest
    @MethodSource("endings")
    void anEntityMotionAfterTheLastRideTickReplacesItsVelocity(ClientVersion version, boolean removeSeat)
            throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(true)) {
            ride(f);
            var packet = new ClientboundEntityMotion(f.player.entityID, new Vec3d(0.0, 0.25, 0.0));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, packet, false);
            f.player.packetEntityReplication.onSetEntityMotion(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
            dismount(f, removeSeat);
            assertEquals(new Vec3(0.0, 0.25, 0.0), f.player.compensatedEntities.getSelf().deltaMovement);
            PredictionResult move = f.tick(position(f).add(0, 0.25, 0), false);
            assertTrue(exact(move), describe(move));
        }
    }

    /** The dismount resync's entity motion zeroes the client's delta movement. */
    @ParameterizedTest
    @MethodSource("endings")
    void theDismountResyncZeroesTheRideTickVelocity(ClientVersion version, boolean removeSeat) throws Exception {
        try (var f = fixture(version);
                var ignored = observeOnly(false)) {
            ride(f);
            dismount(f, removeSeat);
            if (!removeSeat) assertEquals(Vec3.ZERO, f.player.compensatedEntities.getSelf().deltaMovement);
            PredictionResult move = f.tick(position(f), false);
            assertTrue(exact(move), describe(move));
        }
    }

    private static final int HOOK_OWNER = 80, HOOK = 81;

    /** A remote angler 3 blocks along +X whose hook is in the rider; FishingHook#pullEntity's addition. */
    private static Vec3 pull(JavaTickFixture f) {
        Vec3 owner = new Vec3(f.player.x + 3, f.player.y, f.player.z);
        Vec3 bobber = new Vec3(f.player.x, f.player.y + 0.5, f.player.z);
        f.addRemotePlayer(HOOK_OWNER, owner, GameMode.SURVIVAL);
        f.player.compensatedEntities.addEntity(HOOK, EntityTypeIds.FISHING_BOBBER, bobber, 0, 0, HOOK_OWNER);
        var hook = (PacketEntityHook) f.player.compensatedEntities.getEntity(HOOK);
        hook.setAttached(f.player, f.player.entityID);
        f.player.compensatedEntities.fishingPulls.receive(
                f.player, HOOK, f.player.lastTransactionReceived.get(), f.player.nextImpulseSequence());
        var pending = f.player.compensatedEntities.fishingPulls.pending(f.player.compensatedEntities.getSelf());
        assertEquals(1, pending.size());
        return pending.getFirst().impulses().getFirst();
    }

    private static void levitation(JavaTickFixture f, boolean gain) {
        if (gain) {
            var packet = new ClientboundUpdateMobEffect(f.player.entityID, "minecraft:levitation", 0);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_MOB_EFFECT, packet, false);
            f.player.packetEntityReplication.onUpdateMobEffect(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        } else {
            var packet = new ClientboundRemoveMobEffect(f.player.entityID, "minecraft:levitation");
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_MOB_EFFECT, packet, false);
            f.player.packetEntityReplication.onRemoveMobEffect(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        assertEquals(gain, f.player.compensatedEntities.getSelf().potionsMap.containsKey(MovementEffect.LEVITATION));
    }

    /** {@code state} through the three by three columns around the vehicle, from the floor up five blocks. */
    private static void pool(JavaTickFixture f, int state) {
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                for (int y = FLOOR_Y + 1; y <= FLOOR_Y + 5; y++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
                }
            }
        }
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.input(NONE);
        return f;
    }

    /** A player that stood at the vehicle and has ridden it for two client ticks. */
    private static void ride(JavaTickFixture f) {
        ride(f, NONE);
    }

    /** As {@link #ride(JavaTickFixture)}, with {@code input} held through the ride ticks. */
    private static void ride(JavaTickFixture f, ServerboundPlayerInput input) {
        ride(f, VEHICLE_AT, input);
    }

    /** As {@link #ride(JavaTickFixture, ServerboundPlayerInput)}, with the vehicle at {@code at}. */
    private static void ride(JavaTickFixture f, Vec3 at, ServerboundPlayerInput input) {
        f.place(at, new Vec3(0, FALL, 0));
        PredictionResult standing = f.tick(at, true);
        assertTrue(exact(standing), describe(standing));
        mount(f, at);
        f.input(input);
        f.rideTick();
        f.rideTick();
    }

    private static void mount(JavaTickFixture f) {
        mount(f, VEHICLE_AT);
    }

    private static void mount(JavaTickFixture f, Vec3 at) {
        f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.ARMOR_STAND, at, 0, 0, 0);
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
    }

    private static void dismount(JavaTickFixture f, boolean removeSeat) {
        List<Integer> teleports = new ArrayList<>();
        for (TeleportData teleport : f.player.getSetbackTeleportUtil().pendingTeleports) {
            teleports.add(teleport.getTeleportId());
        }
        if (removeSeat) {
            var packet = new ClientboundRemoveEntities(List.of(VEHICLE));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_ENTITIES, packet, false);
            f.player.packetEntityReplication.onRemoveEntities(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
        } else {
            f.setPassengers(VEHICLE, List.of());
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        for (TeleportData teleport : f.player.getSetbackTeleportUtil().pendingTeleports) {
            if (teleports.contains(teleport.getTeleportId())) continue;
            Vec3 target = teleport.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    teleport.getTeleportId(),
                    new Vec3d(target.x, target.y, target.z),
                    teleport.getFinalYaw(),
                    teleport.getFinalPitch());
            var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
            new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
            assertFalse(event.isCancelled(), "the dismount teleport acceptance was rejected");
        }
        assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
    }

    private static Vec3 position(JavaTickFixture f) {
        return new Vec3(f.player.x, f.player.y, f.player.z);
    }

    private static Vec3 rideTickSeat(JavaTickFixture f) throws Exception {
        Field field = CompensatedEntities.class.getDeclaredField("rideTickSeat");
        field.setAccessible(true);
        Vec3 seat = (Vec3) field.get(f.player.compensatedEntities);
        assertTrue(seat != null, "the last client tick ended off the vehicle");
        return seat;
    }

    private static AutoCloseable observeOnly(boolean observeOnly) throws ReflectiveOperationException {
        BaseConfigManager manager = CultAPI.INSTANCE.getConfigManager();
        Field field = BaseConfigManager.class.getDeclaredField("observeOnly");
        field.setAccessible(true);
        boolean original = field.getBoolean(manager);
        field.setBoolean(manager, observeOnly);
        return () -> field.setBoolean(manager, original);
    }

    /**
     * The client ran the only ride tick, whose end the timer rejects: Entity#rideTick zeroed the drift the player flew
     * with, and the player leaves with that tick's fall.
     */
    @ParameterizedTest
    @MethodSource("rejectedEndings")
    void aSingleRideTickTheTimerRejectsEndsTheDrift(ClientVersion version, boolean removeSeat) throws Exception {
        double drift = 0.2;
        for (boolean drifts : new boolean[] {false, true}) {
            try (var f = fixture(version)) {
                Vec3 at = VEHICLE_AT.add(0, 3.0, 0);
                f.place(at, new Vec3(0, 0, drift));
                PredictionResult flown = f.tick(at.add(0, 0, drift), false);
                assertTrue(exact(flown), describe(flown));
                mount(f);
                RiderPickSeatTest.rejectRideTick(f);
                try (var ignored = observeOnly(true)) {
                    dismount(f, removeSeat);
                    PredictionResult move = f.tick(position(f).add(0, FALL, drifts ? drift * 0.91F : 0), false);
                    assertEquals(!drifts, exact(move), drifts + " " + describe(move));
                }
            }
        }
    }

    static Stream<Arguments> rejectedEndings() {
        return Stream.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)
                .flatMap(version -> Stream.of(Arguments.of(version, false), Arguments.of(version, true)));
    }
}
