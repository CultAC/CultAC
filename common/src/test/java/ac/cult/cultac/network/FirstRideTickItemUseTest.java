package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A server seats a player who holds an item use on a saddled camel. ClientLevel#tickNonPassenger ticks the camel before
 * its rider, so its first ridden travel reads the xxa and zza of the rider's last tick on foot, which
 * LocalPlayer#modifyInput slowed by the item. From the rider's own first ride tick on, isPassenger leaves them unslowed.
 * The moves are a recorded 1.21.11 client's, from the camel's spawn.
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

    /** ClientPacketListener#handleLogin and #handleRespawn make a new LocalPlayer, whose input no use has slowed. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNewLocalPlayerCarriesNoUse(boolean login) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            enabled(f);
            use(f);
            onFoot(f);
            if (login) {
                ItemUseTestSupport.login(f.player, GameMode.SURVIVAL);
            } else {
                ItemUseTestSupport.respawn(f.player, "minecraft:overworld", GameMode.SURVIVAL);
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.packetStateData.playerLoadedIntoLevel = true;
            f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
            f.playerPosition(START.add(3, 0, 3), Vec3.ZERO, Set.of());
            f.place(START.add(3, 0, 3), Vec3.ZERO);
            seat(f);
            PredictionResult first = f.rideTick(START, false);
            assertEquals(
                    ClientItemUseState.Snapshot.NONE,
                    first.getSimulationContext().getRiderInputItemUse());
        }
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
        SimItemStack bow = ItemUtil.modelItems().stack("minecraft:bow", 1);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, bow);
        f.player.clientItemUse.start(Hand.OFF_HAND, bow, ClientItemUseState.duration(bow), true);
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
