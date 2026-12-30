package ac.cult.cultac.network;

import static ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * LivingEntity#aiStep runs travel, then applyEffectsFromBlocks, before LocalPlayer#sendPosition, and Minecraft#runTick
 * handles packets only between client ticks. A cobweb the client receives after a tick's move first sets
 * Entity#stuckSpeedMultiplier at the end of the next tick, so it slows the second move after it.
 */
class JavaCobwebArrivalTickTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput STILL =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    /** LivingEntity#getFrictionInfluencedSpeed on stone, times KeyboardInput's 0.98 forward impulse. */
    private static final double ACCEL = 0.98F * (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    /** LivingEntity#travelInAir's ground slowdown, 0.6F * 0.91F. */
    private static final double FRICTION = 0.54600006F;
    /** WebBlock#entityInside without Weaving. */
    private static final double WEB = 0.25;
    /** WebBlock#entityInside with Weaving. */
    private static final double WEAVING_WEB = 0.5;
    /** LocalPlayer#modifyInput's multiplier of a use. */
    private static final double USING = 0.2F;
    private static final double SPRINT = 1.0 + (double) 0.3F;
    private static final int STARTS = 16;
    /** Far enough out that a position's double rounds a move to about 1.0E-12. */
    private static final BlockPos FAR = new BlockPos(1600, FLOOR_Y, 4800);
    private static final BlockPos WEB_AT = new BlockPos(0, FLOOR_Y, 0);

    enum Client {
        V_1_21_11(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11),
        V_26_1(ProtocolVersion.MODEL, ClientVersion.V_26_1),
        V_26_2(ProtocolVersion.MODEL, ClientVersion.V_26_2),
        V_26_3(ProtocolVersion.MODEL, ClientVersion.V_26_3);

        final ProtocolVersion protocol;
        final ClientVersion version;

        Client(ProtocolVersion protocol, ClientVersion version) {
            this.protocol = protocol;
            this.version = version;
        }

        JavaTickFixture fixture() throws Exception {
            return protocol == ProtocolVersion.MODEL
                    ? new JavaTickFixture(protocol, version)
                    : JavaTickFixture.olderHost(protocol, version);
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void theFirstMoveAfterTheCobwebArrivesIsUnslowed(Client client) throws Exception {
        try (var f = client.fixture()) {
            double z = walkTwoTicks(f);
            double carried = (ACCEL * FRICTION + ACCEL) * FRICTION;

            f.player.compensatedWorld.updateBlock(WEB_AT, BlockIds.COBWEB.defaultState());

            double unslowed = carried + ACCEL;
            z += unslowed;
            PredictionResult first = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            assertTrue(exact(first), "first move after the cobweb: " + describe(first));

            z += WEB * (unslowed * FRICTION + ACCEL);
            PredictionResult stuck = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            assertTrue(exact(stuck), "second move after the cobweb: " + describe(stuck));

            z += WEB * ACCEL;
            PredictionResult held = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            assertTrue(exact(held), "third move after the cobweb: " + describe(held));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aClientTheCobwebNeverSlowsStillFlags(Client client) throws Exception {
        try (var f = client.fixture()) {
            double z = walkTwoTicks(f);
            double carried = (ACCEL * FRICTION + ACCEL) * FRICTION;

            f.player.compensatedWorld.updateBlock(WEB_AT, BlockIds.COBWEB.defaultState());

            double unslowed = carried + ACCEL;
            z += unslowed;
            assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));

            z += unslowed * FRICTION + ACCEL;
            assertRejected(f.tick(new Vec3(0.5, FLOOR_Y, z), true), "Speed");
        }
    }

    /**
     * A 26.2 walk with Weaving and an item in use: a cobweb arrives, one more slowed move ends in it, then the
     * use is released with a sprint start. The slowed move is also a clean unslowed one in the cobweb, which would carry
     * twice its velocity into the released move.
     */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aSlowedMoveThatFitsAnUnslowedOneInTheCobwebCarriesItsOwnVelocity(Client client) throws Exception {
        for (int start = 0; start < STARTS; start++) {
            try (var f = client.fixture()) {
                double released = releasedMove(f, start);
                PredictionResult stuck = f.tick(new Vec3(0.5, FLOOR_Y, f.player.z + WEAVING_WEB * released), true);
                assertTrue(exact(stuck), "start " + start + ": " + describe(stuck));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aReleasedMoveTheCobwebDoesNotSlowStillFlags(Client client) throws Exception {
        try (var f = client.fixture()) {
            double released = releasedMove(f, 0);
            PredictionResult free = f.tick(new Vec3(0.5, FLOOR_Y, f.player.z + released), true);
            assertFalse(exact(free), describe(free));
        }
    }

    /**
     * A 26.2 sprint back against its velocity: a cobweb arrives, one more unslowed move ends in it,
     * then a turn. The unslowed move is also a clean one in the cobweb, which would carry no velocity into the turned
     * one.
     */
    @ParameterizedTest
    @EnumSource(Client.class)
    void anUnslowedMoveThatFitsOneInTheCobwebCarriesItsVelocity(Client client) throws Exception {
        for (int start = 0; start < STARTS; start++) {
            try (var f = client.fixture()) {
                Vec3 turned = turnedMove(f, start);
                PredictionResult stuck = f.tick(at(f).add(turned.scale(WEAVING_WEB)), true);
                assertTrue(exact(stuck), "start " + start + ": " + describe(stuck));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aTurnedMoveTheCobwebDoesNotSlowStillFlags(Client client) throws Exception {
        try (var f = client.fixture()) {
            Vec3 turned = turnedMove(f, 0);
            PredictionResult free = f.tick(at(f).add(turned), true);
            assertFalse(exact(free), describe(free));
        }
    }

    /** Sprints back into a cobweb that arrives at {@link #FAR}, then turns; the turned move unscaled. */
    private static Vec3 turnedMove(JavaTickFixture f, int start) {
        f.player.compensatedEntities.getSelf().addPotionEffect(MovementEffect.WEAVING, 0);
        f.player.xRot = 140.0F;
        Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.13F, f.player.xRot);
        Vec3 slide = new Vec3(0.31 + start * 0.0007, 0, 0.22 + start * 0.0013);
        farFloor(f);
        f.place(
                new Vec3(FAR.x() - 0.35, FLOOR_Y, FAR.z() - 0.45),
                slide.subtract(input).add(0, JavaTickFixture.RESTING_Y, 0));
        f.command(PlayerCommandAction.START_SPRINTING);
        f.input(FORWARD);
        PredictionResult slid = f.tick(at(f).add(slide), true);
        assertTrue(exact(slid), "slide before the cobweb: " + describe(slid));

        f.player.compensatedWorld.updateBlock(FAR, BlockIds.COBWEB.defaultState());
        Vec3 unslowed = slide.scale(FRICTION).add(input);
        PredictionResult first = f.tick(at(f).add(unslowed), true);
        assertTrue(exact(first), "first move after the cobweb: " + describe(first));
        f.player.xRot = 125.0F;
        return ClientMoveInput.of(f, FORWARD, 1.0F, 0.13F, f.player.xRot).add(unslowed.scale(FRICTION));
    }

    private static void farFloor(JavaTickFixture f) {
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                BlockPos floor = new BlockPos(FAR.x() + x, FLOOR_Y - 1, FAR.z() + z);
                f.player.compensatedWorld.ensureValidationChunkLoaded(floor.x() >> 4, floor.z() >> 4);
                f.player.compensatedWorld.updateBlock(floor, BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static Vec3 at(JavaTickFixture f) {
        return new Vec3(f.player.x, f.player.y, f.player.z);
    }

    /** Walks into the cobweb at {@link #WEB_AT} while using an item, releases it sprinting; the next move unscaled. */
    private static double releasedMove(JavaTickFixture f, int start) {
        f.player.compensatedEntities.getSelf().addPotionEffect(MovementEffect.WEAVING, 0);
        double z = -0.4 + start * 0.0125;
        f.place(new Vec3(0.5, FLOOR_Y, z), Vec3.ZERO);
        f.input(FORWARD);
        var shield = item("minecraft:shield");
        f.player.getInventory().inventory.setHeldItem(shield);
        f.player.clientItemUse.start(Hand.MAIN_HAND, shield, ClientItemUseState.duration(shield), true);
        double move = 0;
        for (int tick = 0; tick < 4; tick++) {
            move = move * FRICTION + ACCEL * USING;
            z += move;
            assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));
        }
        f.player.compensatedWorld.updateBlock(WEB_AT, BlockIds.COBWEB.defaultState());
        move = move * FRICTION + ACCEL * USING;
        z += move;
        assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));
        f.releaseUsingItem();
        f.command(PlayerCommandAction.START_SPRINTING);
        return move * FRICTION + ACCEL * SPRINT;
    }

    /**
     * A tick end in bed commits no prediction, yet the client's LivingEntity#aiStep ran applyEffectsFromBlocks with
     * the cobweb in place, so the next move is slowed.
     */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aTickEndInBedAfterTheCobwebArrivesSlowsTheNextMove(Client client) throws Exception {
        try (var f = client.fixture()) {
            standInCobweb(f);
            f.input(FORWARD);
            PredictionResult stuck = f.tick(new Vec3(0.5, FLOOR_Y, 0.5 + WEB * ACCEL), true);
            assertTrue(exact(stuck), describe(stuck));
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aTickEndInBedAfterTheCobwebArrivesStillFlagsAnUnslowedWalk(Client client) throws Exception {
        try (var f = client.fixture()) {
            standInCobweb(f);
            f.input(FORWARD);
            assertRejected(f.tick(new Vec3(0.5, FLOOR_Y, 0.5 + ACCEL), true), "Speed");
        }
    }

    /**
     * A player standing still on the floor, a cobweb arriving at its feet, then a movement-less tick end in bed, which
     * commits no prediction.
     */
    private static void standInCobweb(JavaTickFixture f) {
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
        f.input(STILL);
        assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, 0.5), true)));
        f.player.compensatedWorld.updateBlock(WEB_AT, BlockIds.COBWEB.defaultState());
        f.player.isInBed = true;
        f.tickEnd();
        f.player.isInBed = false;
    }

    /** Two forward ticks from rest on the floor; the z they end at. */
    private static double walkTwoTicks(JavaTickFixture f) {
        f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
        f.input(FORWARD);
        double z = 0.5 + ACCEL;
        assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));
        z += ACCEL * FRICTION + ACCEL;
        assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));
        return z;
    }
}
