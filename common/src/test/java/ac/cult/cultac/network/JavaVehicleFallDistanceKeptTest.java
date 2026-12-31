package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Entity#fallDistance belongs to the entity. A horse the player leaves in mid-air keeps what its ridden ticks
 * accumulated: unridden, the client runs neither its travel nor its Entity#applyEffectsFromBlocks. Ridden again it
 * falls on from that distance, and past 2.5 blocks PowderSnowBlock#getCollisionShape gives it the 0.9F
 * FALLING_COLLISION_SHAPE.
 */
class JavaVehicleFallDistanceKeptTest {
    private static final int HORSE = 100;
    private static final Vec3 START = new Vec3(0.5, 72.1, 0.5);
    private static final BlockPos POWDER_SNOW = new BlockPos(0, 67, 0);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    /** Eight ridden ticks fall 2.1 blocks and the three after the remount 1.95 more: only together they pass 2.5. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("accumulating")
    void aHorseRiddenAgainFallsOnFromTheDistanceItWasLeftWith(String release, ClientVersion version) throws Exception {
        fall(version, false, true);
    }

    /**
     * Entity#baseTick runs for the horse nobody rides too. Through 26.3 its water update resets the distance, so a
     * horse left in water for a tick starts the next ride at zero; from 26.4 only a move's block pass reads water.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    void waterAroundTheHorseLeftAloneResetsItsDistanceThrough26_3(String release, ClientVersion version)
            throws Exception {
        fall(version, true, version.isNewerThanOrEquals(ClientVersion.V_26_4));
    }

    private static void fall(ClientVersion version, boolean wetWhileLeft, boolean landsOnPowderSnow) throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observeOnly()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.compensatedWorld.updateBlock(POWDER_SNOW, BlockIds.POWDER_SNOW.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            f.place(START, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, START, 0, 0, 0);
            PacketEntityHorse horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE);
            horse.hasSaddle = true;
            horse.isTame = true;
            horse.onGround = false;
            mount(f, Vec3.ZERO);
            f.input(NONE);
            // Through 1.21.4 Entity#isEffectiveAi is false on the client, so LivingEntity#aiStep scales the
            // horse's velocity by 0.98 before each travel.
            double aiStepDrag = version.isOlderThan(ClientVersion.V_1_21_5) ? 0.98 : 1.0;
            double y = START.y;
            double velocity = 0.0;
            for (int tick = 0; tick < 11; tick++) {
                if (tick == 8) {
                    // The player gets off and falls a tick of its own beside the horse, then rides it again.
                    f.setPassengers(HORSE, List.of());
                    f.pongThrough(f.player.lastTransactionSent.get());
                    // The block the middle of the horse is in: its feet may stand above a lower block's water.
                    BlockPos body = BlockPos.containing(START.x, y + 0.8, START.z);
                    if (wetWhileLeft) f.player.compensatedWorld.updateBlock(body, BlockIds.WATER.defaultState());
                    f.tick(new Vec3(f.player.x, f.player.y - 0.0784, f.player.z), false);
                    if (wetWhileLeft) f.player.compensatedWorld.updateBlock(body, BlockIds.AIR.defaultState());
                    mount(f, new Vec3(0, velocity, 0));
                    f.input(NONE);
                }
                velocity *= aiStepDrag;
                y += velocity;
                assertVehicleExact(f.rideTick(new Vec3(START.x, y, START.z), false), tick);
                // LivingEntity#travelInAir: the horse's 0.08 gravity, then 0.98F vertical drag.
                velocity = (velocity - 0.08) * 0.98F;
            }
            double landing = landsOnPowderSnow ? POWDER_SNOW.y() + (double) 0.9F : y + velocity * aiStepDrag;
            assertVehicleExact(f.rideTick(new Vec3(START.x, landing, START.z), landsOnPowderSnow), 11);
        }
    }

    /**
     * Through 1.21.4 Entity#move skips checkFallDamage for an entity the client controls, so that horse gains no fall
     * distance to keep.
     */
    static Stream<Arguments> accumulating() {
        return releases().filter(release -> release.get()[1] != ClientVersion.V_1_21_4);
    }

    /** Release names remain distinct even where the handshake protocol number is shared. */
    static Stream<Arguments> releases() {
        return Stream.of(
                Arguments.of("1.21.2", ClientVersion.V_1_21_2),
                Arguments.of("1.21.3", ClientVersion.V_1_21_2),
                Arguments.of("1.21.4", ClientVersion.V_1_21_4),
                Arguments.of("1.21.5", ClientVersion.V_1_21_5),
                Arguments.of("1.21.6", ClientVersion.V_1_21_6),
                Arguments.of("1.21.7", ClientVersion.V_1_21_7),
                Arguments.of("1.21.8", ClientVersion.V_1_21_7),
                Arguments.of("1.21.9", ClientVersion.V_1_21_9),
                Arguments.of("1.21.10", ClientVersion.V_1_21_9),
                Arguments.of("1.21.11", ClientVersion.V_1_21_11),
                Arguments.of("26.1", ClientVersion.V_26_1),
                Arguments.of("26.1.2", ClientVersion.V_26_1),
                Arguments.of("26.2", ClientVersion.V_26_2),
                Arguments.of("26.3", ClientVersion.V_26_3),
                Arguments.of("26.4", ClientVersion.V_26_4));
    }

    /** The player rides the horse, which starts its ridden ticks in the air with {@code velocity}. */
    private static void mount(JavaTickFixture f, Vec3 velocity) {
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.FALSE);
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(velocity);
    }
}
