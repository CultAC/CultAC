package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Player#tick ends with updatePlayerPose for a passenger too, so a rider that holds shift crouches in its ride tick.
 * The next ride tick's Entity#updateFluidOnEyes samples the crouched eye, and Entity#updateSwimming of the first tick on
 * foot reads that sample.
 */
class JavaRideTickPoseTest {
    private static final int DISPLAY = 100;
    /** In water up to y 66.889 at the block above: the crouched eye is under the surface, the standing one over it. */
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y + 1.5, 0.5);

    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, true",
        "V1_21_11, V_1_21_11, false",
        "V26_2, V_26_2, true",
        "V26_2, V_26_2, false",
        "V26_3, V_26_3, true",
        "V26_3, V_26_3, false"
    })
    void aRiderThatHoldsShiftStartsItsFirstTickOnFootCrouched(
            ProtocolVersion protocol, ClientVersion version, boolean shift) throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            f.water(new BlockPos(-3, FLOOR_Y, -3), new BlockPos(3, FLOOR_Y + 2, 3));
            f.place(AT, Vec3.ZERO);
            f.addEntity(DISPLAY, "minecraft:item_display", AT.add(0.0, 0.6, 0.0));
            f.setPassengers(DISPLAY, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(keys(false));
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            assertEquals(Pose.STANDING, f.player.pose);
            f.input(keys(shift));
            f.rideTick();
            assertEquals(shift ? Pose.CROUCHING : Pose.STANDING, f.player.pose);
            f.rideTick();

            f.setPassengers(DISPLAY, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            f.place(AT, Vec3.ZERO);
            var first = f.tick(AT, false);
            assertEquals(
                    shift, first.getSimulationContext().getWorldData().isUnderwater(), JavaTickFixture.describe(first));
        }
    }

    private static ServerboundPlayerInput keys(boolean shift) {
        return new ServerboundPlayerInput(false, false, false, false, false, shift, false);
    }
}
