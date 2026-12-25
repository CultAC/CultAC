package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A server seats a player who holds an item use on a saddled camel. ClientLevel#tickNonPassenger ticks the camel before
 * its rider, so its first ridden travel reads the xxa and zza of the rider's last tick on foot, which
 * LocalPlayer#modifyInput slowed by the item. From the rider's own first ride tick on, isPassenger leaves them
 * unslowed. The moves are a recorded 1.21.11 client's, from the camel's spawn.
 */
class FirstRideTickItemUseTest {
    private static final int CAMEL = 124;
    private static final int OTHER = 125;
    private static final long GAME_TIME = 157022L;
    private static final float YAW = -61.875F;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    /** The recorded first move: 0.98 * 0.2 of the camel's air speed. */
    private static final Vec3 SLOWED = START.add(0.00864238586382271, 0, 0.0046196883922675624);
    /** The same move had the input not been slowed. */
    private static final Vec3 UNSLOWED = START.add(0.00864238586382271 * 5, 0, 0.0046196883922675624 * 5);

    /** The unslowed move at 0.4 of the camel's speed attribute, without the 0.1 a sprinting rider adds. */
    private static final Vec3 UNSPRINTED = START.add(0.00864238586382271 * 4, 0, 0.0046196883922675624 * 4);

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void theFirstRideTickReadsTheSlowedInput(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mount(f, true);
            PredictionResult first = f.rideTick(SLOWED, false);
            assertTrue(exact(first), describe(first));
            assertEquals(0, offset.violations);
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void theFirstRideTickAtFullInputFlagsDuringAUse(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mount(f, true);
            PredictionResult first = f.rideTick(UNSLOWED, false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_3, V_26_3"})
    void aSlowedFirstRideTickWithoutAUseFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mount(f, false);
            PredictionResult first = f.rideTick(SLOWED, false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mount(f, false);
            PredictionResult first = f.rideTick(UNSLOWED, false);
            assertTrue(exact(first), describe(first));
        }
    }

    /** The rider's ticks on another vehicle ran LocalPlayer#modifyInput as a passenger, which no item slows. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_3, V_26_3"})
    void aRiderMovedStraightToAnotherVehicleHasFullInput(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            use(f);
            enabled(f);
            onFoot(f);
            f.addEntity(OTHER, "minecraft:minecart", START.add(3, 0, 3));
            f.setPassengers(OTHER, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            f.player.clientItemUse.release();
            f.rideTick();
            f.setPassengers(OTHER, List.of());
            seat(f);
            // Camel#getRiddenSpeed without the sprint bonus: a minecart's rider does not keep its sprint.
            PredictionResult first = f.rideTick(UNSPRINTED, false);
            assertTrue(exact(first), describe(first));
        }
    }

    /** A tick that sends no movement still runs LocalPlayer#aiStep, whose input the release before it left unslowed. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_3, V_26_3"})
    void aUseReleasedOnATickWithoutAMoveSlowsNothing(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            use(f);
            enabled(f);
            onFoot(f);
            f.player.clientItemUse.release();
            f.tickEnd();
            seat(f);
            PredictionResult first = f.rideTick(UNSLOWED, false);
            assertTrue(exact(first), describe(first));
        }
    }

    /** A use started before a tick that sends no movement slows that tick's input. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_3, V_26_3"})
    void aUseStartedOnATickWithoutAMoveSlowsTheRide(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            enabled(f);
            onFoot(f);
            use(f);
            f.tickEnd();
            seat(f);
            PredictionResult first = f.rideTick(SLOWED, false);
            assertTrue(exact(first), describe(first));
        }
    }

    /** While a use may or may not still run, the rider's last move on foot tells whether the item slowed it. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, true, true",
        "V1_21_11, V_1_21_11, true, false",
        "V1_21_11, V_1_21_11, false, true",
        "V1_21_11, V_1_21_11, false, false",
        "V26_2, V_26_2, true, true",
        "V26_2, V_26_2, true, false",
        "V26_2, V_26_2, false, true",
        "V26_2, V_26_2, false, false",
        "V26_3, V_26_3, true, true",
        "V26_3, V_26_3, true, false",
        "V26_3, V_26_3, false, true",
        "V26_3, V_26_3, false, false"
    })
    void theLastMoveOnFootTellsWhetherAPossibleUseSlowsTheRide(
            ProtocolVersion protocol, ClientVersion version, boolean slowed, boolean follows) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            use(f, false);
            enabled(f);
            onFoot(f);
            // LocalPlayer#modifyInput's 0.98F at a sprinting player's ground speed of 0.13F, a fifth of it slowed.
            Vec3 forward = UNSLOWED.subtract(START).normalize().scale(0.98F * 0.13F * (slowed ? 0.2 : 1.0));
            PredictionResult walked = f.tick(START.add(3, 0, 3).add(forward), true);
            assertTrue(exact(walked), describe(walked));
            seat(f);
            // The other first step belongs to a client that moved otherwise on foot.
            PredictionResult first = f.rideTick(slowed == follows ? SLOWED : UNSLOWED, false);
            assertEquals(follows, exact(first), describe(first));
        }
    }

    private enum LastTick {
        /** Flush against a wall, which stops a slowed and a full step alike. */
        AT_A_WALL,
        /** The same, reported as a look alone. */
        LOOK_ONLY,
        /** No packet but the tick end. */
        SILENT
    }

    /** A last tick on foot that shows no input leaves the client either using or not: one whole input or the other. */
    @ParameterizedTest
    @EnumSource(LastTick.class)
    void aTickOnFootThatShowsNoInputLeavesBothPossible(LastTick last) throws Exception {
        for (Vec3 step : new Vec3[] {SLOWED, UNSLOWED, SLOWED.add(UNSLOWED).scale(0.5)}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                    var ignored = observeOnly()) {
                use(f, false);
                enabled(f);
                Vec3 wall = atWall(f);
                end(f, last, wall);
                seat(f);
                PredictionResult first = f.rideTick(step, false);
                boolean possible = step == SLOWED || step == UNSLOWED;
                assertEquals(possible, exact(first), step + " " + describe(first));
            }
        }
    }

    /** The tick after a release may still have run with the use, and one that shows no input tells neither. */
    @ParameterizedTest
    @EnumSource(LastTick.class)
    void aTickOnFootAfterAReleaseThatShowsNoInputLeavesBothPossible(LastTick last) throws Exception {
        for (Vec3 step : new Vec3[] {SLOWED, UNSLOWED, SLOWED.add(UNSLOWED).scale(0.5)}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                    var ignored = observeOnly()) {
                use(f);
                enabled(f);
                Vec3 wall = atWall(f);
                f.player.clientItemUse.release();
                end(f, last, wall);
                seat(f);
                PredictionResult first = f.rideTick(step, false);
                boolean possible = step == SLOWED || step == UNSLOWED;
                assertEquals(possible, exact(first), step + " " + describe(first));
            }
        }
    }

    /** LivingEntity#handleOnClimbable clamps a slowed and a full step into a vine to the same 0.15. */
    @Test
    void aClampedStepIntoAVineLeavesBothPossible() throws Exception {
        for (double full : new double[] {0.2, 1, 0.6}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                    var ignored = observeOnly()) {
                enabled(f);
                f.player.compensatedWorld.applyClientTime(new TimeUpdate(GAME_TIME, Map.of()));
                for (int y = 0; y < 3; y++) {
                    for (int z = 2; z <= 5; z++) setBlock(f, 3, FLOOR_Y + y, z, BlockIds.CAVE_VINES_PLANT);
                }
                settle(f);
                use(f, false);
                f.player.xRot = 0F;
                f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
                Vec3 at = new Vec3(3.5, FLOOR_Y + 1, 3.5);
                f.place(at, new Vec3(0, 0, 0.25));
                assertTrue(exact(f.tick(at.add(0, 0, 0.15F), false)));
                seat(f);
                PredictionResult first = f.rideTick(START.add(UNSPRINTED.subtract(START).scale(full)), false);
                assertEquals(full != 0.6, exact(first), full + " " + describe(first));
            }
        }
    }

    /** Player#maybeBackOffFromEdge takes a sneaking player's step off an edge to zero, slowed by an item or not. */
    @Test
    void aStepHeldBackAtAnEdgeLeavesBothPossible() throws Exception {
        for (double full : new double[] {0.2, 1, 0.6}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                    var ignored = observeOnly()) {
                enabled(f);
                f.player.compensatedWorld.applyClientTime(new TimeUpdate(GAME_TIME, Map.of()));
                for (int x = 1; x <= 6; x++) {
                    for (int z = 5; z <= 8; z++) setBlock(f, x, FLOOR_Y - 1, z, BlockIds.AIR);
                }
                settle(f);
                use(f, false);
                Vec3 at = new Vec3(3.5, FLOOR_Y, 5.299);
                f.place(at, Vec3.ZERO);
                f.player.xRot = 0F;
                for (int tick = 0; tick < 2; tick++) {
                    f.input(new ServerboundPlayerInput(true, false, false, false, false, true, false));
                    assertTrue(exact(f.tick(at, true)));
                }
                seat(f);
                // LocalPlayer#modifyInput slows the sneaking input to 0.3 as well.
                PredictionResult first = f.rideTick(START.add(UNSPRINTED.subtract(START).scale(0.3 * full)), false);
                assertEquals(full != 0.6, exact(first), full + " " + describe(first));
            }
        }
    }

    /** The rider's own first ride tick stores its input as a passenger, so a slowed second step fits no client. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void onlyTheFirstRideTickIsSlowed(boolean slowedAgain) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            mount(f, true);
            assertTrue(exact(f.rideTick(SLOWED, false)));
            Vec3 step = SLOWED.subtract(START);
            // LivingEntity#travelInAir keeps 0.91 of the first step.
            Vec3 second = SLOWED.add(step.scale(0.91 + (slowedAgain ? 1 : 5)));
            PredictionResult result = f.rideTick(second, false);
            assertEquals(slowedAgain, result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    private static void end(JavaTickFixture f, LastTick last, Vec3 at) {
        if (last == LastTick.SILENT) f.tickEnd();
        else if (last == LastTick.LOOK_ONLY) look(f);
        else assertTrue(exact(f.tick(at, true)));
    }

    private static void setBlock(JavaTickFixture f, int x, int y, int z, BlockDefinition block) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), block.defaultState());
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    /** The player holding forward, facing +z, flush against a wall two blocks high. */
    private static Vec3 atWall(JavaTickFixture f) {
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(GAME_TIME, Map.of()));
        for (int x = 2; x <= 5; x++) {
            for (int y = 0; y < 2; y++) setBlock(f, x, FLOOR_Y + y, 5, BlockIds.STONE);
        }
        settle(f);
        Vec3 at = new Vec3(3.5, FLOOR_Y, 5 - (double) (0.6F / 2.0F));
        f.place(at, Vec3.ZERO);
        f.player.xRot = 0F;
        f.command(PlayerCommandAction.START_SPRINTING);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, true));
        f.tick(at, true);
        return at;
    }

    private static void look(JavaTickFixture f) {
        var look = new ServerboundMovePlayer(0, 0, 0, 1F, 0F, true, true, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, look), f.player, look);
        f.tickEnd();
    }

    /** One tick on foot with forward and sprint held, with a use or not, then the camel's spawn and its rider. */
    private static Check mount(JavaTickFixture f, boolean using) {
        Check offset = enabled(f);
        if (using) use(f);
        onFoot(f);
        seat(f);
        offset.violations = 0;
        return offset;
    }

    private static Check enabled(JavaTickFixture f) {
        f.player.setExperimentalChecks(true);
        Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
        offset.setEnabled(true);
        offset.reload();
        return offset;
    }

    private static void use(JavaTickFixture f) {
        use(f, true);
    }

    private static void use(JavaTickFixture f, boolean certain) {
        SimItemStack bow = ItemUtil.modelItems().stack("minecraft:bow", 1);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, bow);
        f.player.clientItemUse.start(Hand.OFF_HAND, bow, ClientItemUseState.duration(bow), certain);
    }

    private static void onFoot(JavaTickFixture f) {
        f.player.compensatedWorld.applyClientTime(new TimeUpdate(GAME_TIME, Map.of()));
        f.place(START.add(3, 0, 3), Vec3.ZERO);
        f.player.xRot = YAW;
        f.command(PlayerCommandAction.START_SPRINTING);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, true));
        f.tick(START.add(3, 0, 3), true);
    }

    private static void seat(JavaTickFixture f) {
        f.player.compensatedEntities.addEntity(CAMEL, EntityTypeIds.CAMEL, START, YAW, 0, 0);
        PacketEntityCamel camel = (PacketEntityCamel) f.player.compensatedEntities.getEntity(CAMEL);
        camel.hasSaddle = true;
        camel.movementSpeedAttribute = 0.4F;
        camel.lastPoseChangeTick = GAME_TIME - 1000L;
        f.setPassengers(CAMEL, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.player.xRot = YAW;
    }
}
