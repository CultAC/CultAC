package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaBoatMountWhileGlidingTest.inWorld;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A boat at rest on the water with another player standing on it. AbstractBoat#canCollideWith admits a pushable entity,
 * EntityGetter#getEntityCollisions looks for one within 1.0E-7 of the move, and Shapes#collide returns 0 for a distance
 * below 1.0E-7 once it holds a shape: the boat's last trace of sinking is a landing.
 */
class JavaBoatUnderPlayerTest {
    private static final int BOAT = 101;
    private static final int OTHER = 102;
    private static final double HEIGHT = 0.5625;
    /** A height where AbstractBoat#floatBoat takes a resting boat down by {@link #SINK}. */
    private static final Vec3 AT = new Vec3(0.5, 62.523264312775204, 0.5);

    private static final double SINK = -2.548804917124059E-12;
    private static final double ABSENT = Double.NaN;

    static List<Arguments> standing() {
        return rows(0.0, 1.7E-12, 5.0E-8);
    }

    static List<Arguments> away() {
        return rows(2.0E-7, 0.5, ABSENT);
    }

    private static List<Arguments> rows(double... gaps) {
        var rows = new ArrayList<Arguments>();
        for (var version : List.of(
                ClientVersion.V_1_21_4, ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3))
            for (double gap : gaps) rows.add(Arguments.of(version, gap));
        return rows;
    }

    @ParameterizedTest
    @MethodSource("standing")
    void aBoatRestsUnderThePlayerOnIt(ClientVersion version, double gap) throws Exception {
        try (var f = afloat(version, gap)) {
            for (int tick = 0; tick < 5; tick++) assertVehicleExact(f.rideTick(AT, true), tick);
        }
    }

    @ParameterizedTest
    @MethodSource("away")
    void aBoatNobodyStandsOnSinksOn(ClientVersion version, double gap) throws Exception {
        try (var f = afloat(version, gap)) {
            assertVehicleExact(f.rideTick(new Vec3(AT.x, AT.y + SINK, AT.z), false), 0);
        }
    }

    /** The local player steers a resting boat; the other player's feet are {@code gap} above it. */
    private static JavaTickFixture afloat(ClientVersion version, double gap) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", true);
        f.player.platformPlayer = inWorld();
        for (int x = -8; x <= 8; x++)
            for (int z = -8; z <= 8; z++)
                f.player.compensatedWorld.updateBlock(
                        new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
        f.water(new BlockPos(-8, 60, -8), new BlockPos(8, 62, 8));
        f.place(AT, Vec3.ZERO);
        f.addEntity(BOAT, "minecraft:oak_boat", AT);
        if (gap == gap) f.addRemotePlayer(OTHER, new Vec3(AT.x + 0.4, AT.y + HEIGHT + gap, AT.z), GameMode.SURVIVAL);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.rideTick();
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
