package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * AbstractBoat#floatBoat lands a boat falling into water with setPos on the water's surface and zeroes its
 * deltaMovement.y, so the next tick floats from rest by the buoyancy of the water level AbstractBoat#checkInWater
 * found. Heights come from a boat driven off a ledge into a source block's 8/9 surface; here the ledge turns to water
 * under the resting boat.
 */
class BoatWaterEntryTest {
    private static final int BOAT = 100;
    private static final int BLOCKER = 101;
    private static final int RIDER = 102;
    private static final int WATER_Y = FLOOR_Y - 2;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final int RESTING_TICKS = 10;
    private static final double[] HEIGHTS = {
        62.96, 62.88, 62.5385, 62.53724989232772, 62.53516477683845, 62.53262449188556, 62.5299512634721
    };

    @Test
    @DisplayName("a boat that lands on water floats from rest")
    void aBoatThatLandsOnWaterFloatsFromRest() throws Exception {
        try (var f = mount()) {
            for (int tick = 0; tick < HEIGHTS.length; tick++) {
                assertVehicleExact(f.rideTick(at(HEIGHTS[tick]), false), tick);
            }
        }
    }

    @Test
    @DisplayName("a boat that keeps falling after it lands on water is rejected")
    void aBoatThatKeepsFallingAfterItLandsIsRejected() throws Exception {
        try (var f = mount()) {
            for (int tick = 0; tick < 3; tick++) {
                assertVehicleExact(f.rideTick(at(HEIGHTS[tick]), false), tick);
            }
            assertRejected(f.rideTick(at(HEIGHTS[2] - 0.2573751076443361), false), "VehicleOffset");
        }
    }

    /**
     * AbstractBoat#floatBoat puts a boat entering the water at the surface only when Level#noCollision finds nothing
     * there, entities included; else the boat keeps its fall for the tick.
     */
    @Test
    @DisplayName("a boat floating at the surface keeps another from landing there")
    void anotherBoatAtTheSurfaceBlocksTheLanding() throws Exception {
        try (var f = mount()) {
            floatingBoatBelow(f);
            assertVehicleExact(f.rideTick(at(HEIGHTS[0]), false), 0);
            assertVehicleExact(f.rideTick(at(HEIGHTS[1]), false), 1);
            double y = HEIGHTS[1] + (HEIGHTS[1] - HEIGHTS[0]);
            assertVehicleExact(f.rideTick(at(y), false), 2);
            fallOn(f, y);
        }
    }

    @Test
    @DisplayName("a boat that lands inside another boat is rejected")
    void aBoatThatLandsInsideAnotherIsRejected() throws Exception {
        try (var f = mount()) {
            floatingBoatBelow(f);
            assertVehicleExact(f.rideTick(at(HEIGHTS[0]), false), 0);
            assertVehicleExact(f.rideTick(at(HEIGHTS[1]), false), 1);
            assertRejected(f.rideTick(at(HEIGHTS[2]), false), "VehicleOffset");
        }
    }

    /** The other boat's step this tick takes it out of the way, and may come before or after the falling boat's tick. */
    @Test
    @DisplayName("a boat over one that moves away lands or keeps its fall")
    void aBoatMovingAwayLeavesBothOpen() throws Exception {
        for (boolean answered : new boolean[] {true, false}) {
            for (double y : new double[] {HEIGHTS[2], HEIGHTS[1] + (HEIGHTS[1] - HEIGHTS[0])}) {
                try (var f = mount(new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2))) {
                    floatingBoatBelow(f);
                    assertVehicleExact(f.rideTick(at(HEIGHTS[0]), false), 0);
                    assertVehicleExact(f.rideTick(at(HEIGHTS[1]), false), 1);
                    var away = new ClientboundEntityPositionSync(
                            BLOCKER, new PositionPath.Linear(vec3d(at(62.0).add(6, 0, 0))), 0F, 0F, false);
                    var event = new PacketSendEvent<>(
                            f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, away, false);
                    f.player.packetEntityReplication.onEntityPositionSync(event, f.player, away);
                    event.tasksAfter().forEach(Runnable::run);
                    f.player.sendTransaction();
                    f.pongThrough(f.player.lastTransactionSent.get() - (answered ? 0 : 1));
                    assertVehicleExact(f.rideTick(at(y), false), 2);
                    if (y == HEIGHTS[2]) {
                        for (int tick = 3; tick < HEIGHTS.length; tick++) {
                            assertVehicleExact(f.rideTick(at(HEIGHTS[tick]), false), tick);
                        }
                    } else {
                        fallOn(f, y);
                    }
                }
            }
        }
    }

    /** LivingEntity#isPushable, AbstractHorse#isPushable: none of these blocks a boat, whatever the engine holds. */
    @ParameterizedTest
    @ValueSource(strings = {"dead cow", "ridden horse", "climbing player"})
    void aBoatLandsOnAnEntityItDoesNotCollideWith(String blocker) throws Exception {
        try (var f = mount()) {
            switch (blocker) {
                case "dead cow" -> {
                    f.player.compensatedEntities.addEntity(BLOCKER, EntityTypeIds.COW, at(61.5), 0, 0, 0);
                    var died = new ClientboundEntityEvent(BLOCKER, (byte) 3);
                    var event = new PacketSendEvent<>(
                            f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_EVENT, died, false);
                    f.player.packetEntityReplication.onEntityEvent(event, f.player, died);
                    event.tasksAfter().forEach(Runnable::run);
                }
                case "ridden horse" -> {
                    f.player.compensatedEntities.addEntity(BLOCKER, EntityTypeIds.HORSE, at(61.3), 0, 0, 0);
                    f.addRemotePlayer(RIDER, at(61.0).add(3, 0, 3), GameMode.SURVIVAL);
                    f.setPassengers(BLOCKER, List.of(RIDER));
                }
                default -> {
                    f.addRemotePlayer(BLOCKER, at(61.0).add(0.9, 0, 0), GameMode.SURVIVAL);
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(1, WATER_Y - 1, 0), BlockIds.VINE.defaultState());
                }
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < HEIGHTS.length; tick++) {
                assertVehicleExact(f.rideTick(at(HEIGHTS[tick]), false), tick);
            }
        }
    }

    /** A cow and a player seated on another boat are pushable: the boat keeps its fall over them. */
    @ParameterizedTest
    @ValueSource(strings = {"cow", "player on a boat"})
    void aBoatKeepsItsFallOverAnEntityItCollidesWith(String blocker) throws Exception {
        try (var f = mount()) {
            if (blocker.equals("cow")) {
                f.player.compensatedEntities.addEntity(BLOCKER, EntityTypeIds.COW, at(61.22), 0, 0, 0);
            } else {
                // Only the seated player reaches the falling boat.
                f.player.compensatedEntities.addEntity(BLOCKER, EntityTypeIds.OAK_BOAT, at(61.2), 0, 0, 0);
                f.addRemotePlayer(RIDER, at(61.2), GameMode.SURVIVAL);
                f.setPassengers(BLOCKER, List.of(RIDER));
            }
            f.pongThrough(f.player.lastTransactionSent.get());
            assertVehicleExact(f.rideTick(at(HEIGHTS[0]), false), 0);
            assertVehicleExact(f.rideTick(at(HEIGHTS[1]), false), 1);
            double y = HEIGHTS[1] + (HEIGHTS[1] - HEIGHTS[0]);
            assertVehicleExact(f.rideTick(at(y), false), 2);
            fallOn(f, y);
        }
    }

    /**
     * AbstractBoat#floatBoat's landing is a setPos, which Entity#move's stuck multiplier does not scale; a boat that
     * keeps its fall moves by all of it. A cow the client may have pushed aside leaves both open.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aBoatOutOfAWebLandsBesideACowThatMayBeThere(boolean cow) throws Exception {
        double fall = HEIGHTS[1] - HEIGHTS[0];
        assertVehicleExact(outOfAWeb(HEIGHTS[2], cow), 2);
        if (cow) assertVehicleExact(outOfAWeb(HEIGHTS[1] + fall * 0.05F, true), 2);
        else assertRejected(outOfAWeb(HEIGHTS[1] + fall, false), "VehicleOffset");
        assertRejected(outOfAWeb(HEIGHTS[2] + fall, cow), "VehicleOffset");
    }

    /** The third tick's move, to {@code y}, of a boat that ended its second tick in a web. */
    private static PredictionResult outOfAWeb(double y, boolean cow) throws Exception {
        try (var f = mount()) {
            if (cow) f.player.compensatedEntities.addEntity(BLOCKER, EntityTypeIds.COW, at(61.22), 0, 0, 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertVehicleExact(f.rideTick(at(HEIGHTS[0]), false), 0);
            f.player.compensatedWorld.updateBlock(new BlockPos(0, WATER_Y + 1, 0), BlockIds.COBWEB.defaultState());
            assertVehicleExact(f.rideTick(at(HEIGHTS[1]), false), 1);
            return f.rideTick(at(y), false);
        }
    }

    /** Two ticks of a boat that kept its fall into the water, from {@code y}. */
    private static void fallOn(JavaTickFixture f, double y) {
        double fall = HEIGHTS[1] - HEIGHTS[0];
        for (int tick = 3; tick < 5; tick++) {
            double buoyancy = (62.0F + 8.0F / 9.0F - y) / 0.5625F;
            fall = (fall - 0.04 + buoyancy * (0.04 / 0.65)) * 0.75;
            y += fall;
            assertVehicleExact(f.rideTick(at(y), false), tick);
        }
    }

    /** A boat whose top is above the height floatBoat lands a boat at, and below the falling boat. */
    private static void floatingBoatBelow(JavaTickFixture f) {
        f.player.compensatedEntities.addEntity(BLOCKER, EntityTypeIds.OAK_BOAT, at(62.62 - 0.5625), 0, 0, 0);
    }

    private static Vec3 at(double y) {
        return new Vec3(0.5, y - 62 + WATER_Y, 0.5);
    }

    private static JavaTickFixture mount() throws Exception {
        return mount(new JavaTickFixture());
    }

    private static JavaTickFixture mount(JavaTickFixture f) {
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(x, WATER_Y, z), BlockIds.STONE.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(x, WATER_Y - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 seat = at(63.0);
        f.place(seat, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, seat, 0, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(NONE);
        f.tickEnd();
        for (int tick = 0; tick < RESTING_TICKS; tick++) assertVehicleExact(f.rideTick(seat, true), tick);
        f.water(new BlockPos(-4, WATER_Y, -4), new BlockPos(4, WATER_Y, 4));
        return f;
    }
}
