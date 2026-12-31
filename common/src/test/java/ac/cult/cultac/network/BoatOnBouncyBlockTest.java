package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * SlimeBlock and BedBlock#bounceUp give an entity that is no LivingEntity 0.8 of the bounce. AbstractBoat#floatBoat
 * takes 0.04 from each tick's move, so a boat resting on either block moves down and touches it on every tick.
 */
class BoatOnBouncyBlockTest {
    private static final int BOAT = 100;
    private static final double GRAVITY = 0.04;
    private static final double SLIME_BOUNCE = 0.8;
    private static final double BED_BOUNCE = 0.66F * 0.8;
    private static final double BED_TOP = FLOOR_Y - 1 + 9 / 16.0;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void aBoatRestingOnABouncyBlockTouchesItEveryTick() throws Exception {
        for (boolean bed : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                Vec3 seat = new Vec3(0.5, bed ? BED_TOP : FLOOR_Y, 0.5);
                mount(f, bed, seat);
                for (int tick = 0; tick < 20; tick++) {
                    assertVehicleExact(f.rideTick(seat, true), tick);
                    assertEquals(0.0, groundViolations(f), "bed " + bed + " tick " + tick);
                }
            }
        }
    }

    @Test
    void aFallingBoatBouncesWithTheFactorOfAnEntityThatIsNotLiving() throws Exception {
        for (boolean bed : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                double floor = bed ? BED_TOP : FLOOR_Y;
                double y = floor + 1.0;
                mount(f, bed, new Vec3(0.5, y, 0.5));
                double velocity = 0;
                int landings = 0;
                for (int tick = 0; tick < 40; tick++) {
                    velocity -= GRAVITY;
                    boolean lands = y + velocity < floor;
                    y = lands ? floor : y + velocity;
                    assertVehicleExact(f.rideTick(new Vec3(0.5, y, 0.5), lands), tick);
                    assertEquals(0.0, groundViolations(f), "bed " + bed + " tick " + tick);
                    if (lands) {
                        velocity *= -(bed ? BED_BOUNCE : SLIME_BOUNCE);
                        landings++;
                    }
                }
                assertTrue(landings > 1, "landings " + landings);
            }
        }
    }

    /** Entity#restituteMovementAfterCollisions from 26.2, with AbstractBoat's 0.04 gravity and no air drag. */
    @Test
    void aFallingBoatBouncesWithItsOwnGravityFrom26Dot2() throws Exception {
        for (boolean newest : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture(
                    newest ? ProtocolVersion.V26_3 : ProtocolVersion.V26_2,
                    newest ? ClientVersion.V_26_3 : ClientVersion.V_26_2)) {
                double y = FLOOR_Y + 1.0;
                mount(f, false, new Vec3(0.5, y, 0.5));
                double velocity = 0;
                int landings = 0;
                for (int tick = 0; tick < 40; tick++) {
                    velocity -= GRAVITY;
                    boolean lands = y + velocity < FLOOR_Y;
                    double moved = lands ? FLOOR_Y - y : velocity;
                    y += moved;
                    assertVehicleExact(f.rideTick(new Vec3(0.5, y, 0.5), lands), tick);
                    if (lands) {
                        velocity = -velocity > GRAVITY
                                ? (moved / velocity * GRAVITY - velocity) * SLIME_BOUNCE
                                : 0.0;
                        landings++;
                    }
                }
                assertTrue(landings > 1, "landings " + landings);
            }
        }
    }

    @Test
    void aBoatRisingFasterThanItFellOrClaimingGroundInTheAirIsRejected() throws Exception {
        for (boolean faster : new boolean[] {true, false}) {
            try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
                double y = FLOOR_Y + 1.0;
                mount(f, false, new Vec3(0.5, y, 0.5));
                double velocity = -GRAVITY;
                int tick = 0;
                for (; y + velocity >= FLOOR_Y; velocity -= GRAVITY) {
                    y += velocity;
                    assertVehicleExact(f.rideTick(new Vec3(0.5, y, 0.5), false), tick++);
                }
                assertVehicleExact(f.rideTick(new Vec3(0.5, FLOOR_Y, 0.5), true), tick);
                double rise = -velocity * (faster ? 2.0 : SLIME_BOUNCE) - GRAVITY;
                var result = f.rideTick(new Vec3(0.5, FLOOR_Y + rise, 0.5), !faster);
                if (faster) {
                    assertRejected(result, "VehicleOffset");
                } else {
                    assertTrue(groundViolations(f) > 0);
                }
            }
        }
    }

    private static double groundViolations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations;
    }

    private static void mount(JavaTickFixture f, boolean bed, Vec3 at) {
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(x, FLOOR_Y - 1, z),
                        (bed ? DataTables.defaults().registry().block("minecraft:red_bed") : BlockIds.SLIME_BLOCK)
                                .defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(at, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at, 0, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(NONE);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
    }
}
