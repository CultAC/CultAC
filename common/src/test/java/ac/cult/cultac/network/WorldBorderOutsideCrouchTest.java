package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundInitializeBorder;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.Mockito;

/**
 * Player#canPlayerFitWithinBlocksAndEntitiesWhen tests CollisionGetter#noCollision, whose noBorderCollision holds the
 * border's shape outside its box for an entity WorldBorder#isInsideCloseToBorder admits up to bbMax past the edge.
 * A player standing there fits no pose, so LocalPlayer#aiStep does not crouch it while shift is held.
 */
class WorldBorderOutsideCrouchTest {
    private static final ServerboundPlayerInput SNEAK =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SNEAK_BACK =
            new ServerboundPlayerInput(false, true, false, false, false, true, false);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    /** A border shrunk to 10 around the origin: the box from -5 to 5 on both axes. */
    private static final double SIZE = 10.0;
    private static final Vec3 DISMOUNT = new Vec3(-5.5, FLOOR_Y, -5.5);

    private record Client(ProtocolVersion protocol, ClientVersion version) {}

    private static final List<Client> CLIENTS = List.of(
            new Client(ProtocolVersion.V26_3, ClientVersion.V_26_3),
            new Client(ProtocolVersion.V26_2, ClientVersion.V_26_2),
            new Client(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11));

    /**
     * On 26.3, the player holds forward and shift on a pig half a block past the border's north-west corner, is put
     * down at the corner's block center, and walks off it unslowed for two ticks: the first airborne from rest, the
     * second, with shift released in that tick's input, landing from the first.
     */
    @Test
    void walkingWithShiftHeldJustOutsideTheBorderIsNotSlowed() {
        eachClient(f -> {
            dismounted(f, DISMOUNT);
            f.player.xRot = -261.1194763183594F;
            Vec3 first = DISMOUNT.add(-0.019364941994035156, 0.0, -0.0030263908120105043);
            PredictionResult unslowed = f.tick(first, false);
            assertTrue(exact(unslowed), "first tick: " + describe(unslowed));

            f.input(FORWARD);
            f.player.xRot = -260.99468994140625F;
            PredictionResult landed = f.tick(first.add(-0.036980318768272014, 0.0, -0.005823100848374452), true);
            assertTrue(exact(landed), "second tick: " + describe(landed));
        });
    }

    /** More than bbMax past the edge the border gathers nothing, so the player crouches and the same walk flags. */
    @Test
    void walkingWithShiftHeldFartherOutsideTheBorderFlags() {
        eachClient(f -> {
            Vec3 at = DISMOUNT.add(-1.0, 0.0, 0.0);
            dismounted(f, at);
            f.player.xRot = -261.1194763183594F;
            assertRejected(f.tick(at.add(-0.019364941994035156, 0.0, -0.0030263908120105043), false), "NoSneakSlow");
        });
    }

    /** Inside the border, where the crouching box clears its edge, the same walk flags. */
    @Test
    void walkingWithShiftHeldJustInsideTheBorderFlags() {
        eachClient(f -> {
            Vec3 at = DISMOUNT.add(1.0, 0.0, 1.0);
            dismounted(f, at);
            f.player.xRot = -261.1194763183594F;
            assertRejected(f.tick(at.add(-0.019364941994035156, 0.0, -0.0030263908120105043), false), "NoSneakSlow");
        });
    }

    /**
     * On the ground half a block past the border's west edge, shift held a tick at rest and then with back: the
     * player never crouches, so its keys walk it unslowed.
     */
    @Test
    void groundedWalkWithShiftHeldJustOutsideTheBorderMatchesItsKeys() {
        eachClient(f -> {
            Vec3 at = new Vec3(-5.5, FLOOR_Y, 0.5);
            PredictionResult walked = shiftHeldWalk(f, at, WALK);
            assertTrue(exact(walked), "walk: " + describe(walked));
        });
    }

    /** Inside the border the player crouches, so the same unslowed walk is off its keys. */
    @Test
    void groundedWalkWithShiftHeldJustInsideTheBorderFlags() {
        eachClient(f -> assertRejected(shiftHeldWalk(f, new Vec3(-3.5, FLOOR_Y, 0.5), WALK), "InputKeys"));
    }

    /**
     * Placed grounded at rest at {@code at} once the client answers the ping after the border, a tick at rest with
     * shift held, then a tick walking back by {@code step}.
     */
    private static PredictionResult shiftHeldWalk(JavaTickFixture f, Vec3 at, double step) {
        f.pongThrough(f.player.sendTrailingTransaction());
        f.place(at, GROUNDED);
        f.input(SNEAK);
        PredictionResult held = f.tick(at, true);
        assertTrue(exact(held), "tick before: " + describe(held));
        f.input(SNEAK_BACK);
        return f.tick(at.add(0.0, 0.0, -step), true);
    }

    /**
     * Airborne at rest a block above {@code at} for a tick with shift held, then pressing forward as an absolute
     * player_position puts it down at rest at {@code at}.
     */
    private static void dismounted(JavaTickFixture f, Vec3 at) {
        Vec3 above = at.add(0.0, 1.0, 0.0);
        f.place(above, Vec3.ZERO);
        f.input(SNEAK);
        PredictionResult held = f.tick(above, false);
        assertTrue(exact(held), "tick before: " + describe(held));
        f.input(SNEAK_FORWARD);
        f.playerPosition(at, Vec3.ZERO, Set.of());
    }

    private interface Scenario {
        void run(JavaTickFixture f) throws Exception;
    }

    private static void eachClient(Scenario scenario) {
        List<Executable> rows = new ArrayList<>();
        for (Client client : CLIENTS) {
            rows.add(() -> {
                try (var f = fixture(client)) {
                    scenario.run(f);
                }
            });
        }
        assertAll(rows);
    }

    private static JavaTickFixture fixture(Client client) throws Exception {
        JavaTickFixture f = new JavaTickFixture(client.protocol(), client.version());
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        var packet = new ClientboundInitializeBorder(0.0, 0.0, SIZE, SIZE, 0L, 29_999_984);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.INITIALIZE_BORDER, packet, false);
        f.player.checkManager.getWorldBorder().onInitializeBorder(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
