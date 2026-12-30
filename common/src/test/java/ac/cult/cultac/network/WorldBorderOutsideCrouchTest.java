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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetBorderSize;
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
    /** Attributes.SNEAKING_SPEED's default. */
    private static final double SNEAKING_SPEED = 0.3F;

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
     * 0.9 past the edge of the border the client holds, while a packet that shrinks it by 1 is unanswered. The client
     * is close to its own border and never crouches; the new edge is 1.4 away, so once it holds that one it crouches.
     */
    @Test
    void walkingWithShiftHeldOutsideABorderWithAnUnansweredPacketIsNotSlowed() {
        eachClient(f -> {
            Vec3 at = new Vec3(-5.9, FLOOR_Y, 0.5);
            PredictionResult walked = shiftHeldWalk(f, at, WALK, () -> shrink(f, 1.0));
            assertTrue(exact(walked), "walk: " + describe(walked));
        });
        eachClient(f -> assertRejected(
                shiftHeldWalk(f, new Vec3(-5.9, FLOOR_Y, 0.5), WALK, () -> {
                    shrink(f, 1.0);
                    f.pongThrough(f.player.sendTrailingTransaction());
                }),
                "InputKeys"));
    }

    /**
     * Inside the old border and half a block past the new one, whose packet is unanswered: a client that has handled
     * it no longer crouches, one that has not still does.
     */
    @Test
    void walkingWithShiftHeldBetweenTheOldAndTheNewEdgeIsSlowedOrNot() {
        for (double step : new double[] {WALK, WALK * SNEAKING_SPEED}) {
            eachClient(f -> {
                PredictionResult walked =
                        shiftHeldWalk(f, new Vec3(-4.5, FLOOR_Y, 0.5), step, () -> shrink(f, 2.0));
                assertTrue(exact(walked), step + ": " + describe(walked));
            });
        }
        eachClient(f -> assertRejected(
                shiftHeldWalk(f, new Vec3(-4.5, FLOOR_Y, 0.5), WALK * 0.6, () -> shrink(f, 2.0)), "InputKeys"));
    }

    /**
     * A size packet without a lerp leaves the client on the old size or the new one. From 30 to 10 the player is 7.5
     * inside the one and 2.5 past the other, so neither keeps it from crouching.
     */
    @Test
    void walkingWithShiftHeldBetweenTwoFarEdgesFlags() {
        eachClient(f -> {
            resize(f, 30.0);
            f.pongThrough(f.player.sendTrailingTransaction());
            assertRejected(
                    shiftHeldWalk(f, new Vec3(-7.5, FLOOR_Y, 0.5), WALK, () -> resize(f, 10.0)), "InputKeys");
        });
    }

    /** The absolute size clamps the edge of a wider border: 3.5 past it the border is not close. */
    @Test
    void walkingWithShiftHeldFarPastTheAbsoluteSizeFlags() {
        eachClient(f -> {
            initialize(f, 5.9999968E7, 4);
            assertRejected(shiftHeldWalk(f, new Vec3(-7.5, FLOOR_Y, 0.5), WALK), "InputKeys");
        });
    }

    /** The packet leaves no doubt inside the border the client holds, and none past its reach. */
    @Test
    void walkingWithShiftHeldAwayFromABorderWithAnUnansweredPacketFlags() {
        for (double x : new double[] {-3.5, -6.2}) {
            eachClient(f -> assertRejected(
                    shiftHeldWalk(f, new Vec3(x, FLOOR_Y, 0.5), WALK, () -> shrink(f, 1.0)), "InputKeys"));
        }
    }

    private static void shrink(JavaTickFixture f, double by) {
        resize(f, SIZE - by);
    }

    private static void resize(JavaTickFixture f, double size) {
        var packet = new ClientboundSetBorderSize(size);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_BORDER_SIZE, packet, false);
        f.player.checkManager.getWorldBorder().onSetBorderSize(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /**
     * Placed grounded at rest at {@code at} once the client answers the ping after the border, a tick at rest with
     * shift held, then a tick walking back by {@code step}.
     */
    private static PredictionResult shiftHeldWalk(JavaTickFixture f, Vec3 at, double step) {
        return shiftHeldWalk(f, at, step, () -> {});
    }

    /** {@link #shiftHeldWalk(JavaTickFixture, Vec3, double)} with {@code beforeWalk} ahead of the last tick. */
    private static PredictionResult shiftHeldWalk(JavaTickFixture f, Vec3 at, double step, Runnable beforeWalk) {
        f.pongThrough(f.player.sendTrailingTransaction());
        f.place(at, GROUNDED);
        f.input(SNEAK);
        PredictionResult held = f.tick(at, true);
        assertTrue(exact(held), "tick before: " + describe(held));
        f.input(SNEAK_BACK);
        beforeWalk.run();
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
        initialize(f, SIZE, 29_999_984);
        return f;
    }

    private static void initialize(JavaTickFixture f, double size, int absoluteMaxSize) {
        var packet = new ClientboundInitializeBorder(0.0, 0.0, size, size, 0L, absoluteMaxSize);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.INITIALIZE_BORDER, packet, false);
        f.player.checkManager.getWorldBorder().onInitializeBorder(event, f.player, packet);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
