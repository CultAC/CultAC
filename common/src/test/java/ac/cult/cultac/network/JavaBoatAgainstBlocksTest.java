package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPaddleBoat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/** A boat paddling on land against blocks of every shape: Entity#move ends at the face, and the report is that end. */
class JavaBoatAgainstBlocksTest {
    private static final int BOAT = 101;
    private static final double HALF = 1.375F / 2.0;
    private static final float YAW = -90.0F;

    /** The block, and where its face to the boat is with the block at x = 3. */
    private static final Map<String, Double> FACES = Map.of(
            "stone", 3.0,
            "stone_slab[type=bottom]", 3.0,
            "oak_stairs[facing=east]", 3.0,
            "oak_door[facing=west]", 3.8125,
            "oak_trapdoor[facing=west,open=true]", 3.8125,
            "oak_fence", 3.375,
            "cactus", 3.0625);

    @ParameterizedTest
    @EnumSource(names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aBoatStopsAtTheFace(ClientVersion version) throws Exception {
        for (var row : FACES.entrySet()) {
            double face = row.getValue();
            try (var f = afloat(version, row.getKey(), false)) {
                Vec3 at = START;
                double velocity = 0;
                for (int tick = 0; tick < 40; tick++) {
                    velocity = velocity * 0.6F + 0.04F;
                    double x = Math.min(at.x + velocity, face - HALF);
                    if (x != at.x + velocity) velocity = 0;
                    at = new Vec3(x, at.y, at.z);
                    paddle(f, at, tick);
                }
                assertEquals(face - HALF, at.x, row.getKey());
            }
        }
    }

    /** A block that comes into the boat's box holds it no more than vanilla's does: the boat paddles out of it. */
    @ParameterizedTest
    @EnumSource(names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aBoatLeavesABlockPlacedIntoIt(ClientVersion version) throws Exception {
        for (String block : FACES.keySet()) {
            try (var f = afloat(version, block, true)) {
                Vec3 at = START;
                double velocity = 0;
                for (int tick = 0; tick < 12; tick++) {
                    velocity = velocity * 0.6F + 0.04F;
                    at = at.add(velocity, 0, 0);
                    paddle(f, at, tick);
                }
            }
        }
    }

    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);

    /** Exact, and forwarded where the client reported it. */
    private static void paddle(JavaTickFixture f, Vec3 to, int tick) {
        CheckManagerListener.receiveGeneric(
                f.event(ServerboundPackets.PADDLE_BOAT, new ServerboundPaddleBoat(true, true)), f.player);
        var rot = new ServerboundMovePlayer(0, 0, 0, YAW, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        var move = f.moveVehicle(to, YAW, 0, true);
        f.tickEnd();
        assertVehicleExact(f.player.checkManager.getSimulationProcessor().getLastPrediction(), tick);
        assertFalse(move.isCancelled());
        assertEquals(new Vec3d(to.x, to.y, to.z), move.getPacket().position());
    }

    private static JavaTickFixture afloat(ClientVersion version, String block, boolean inside) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.platformPlayer = inWorld();
        var offset = f.player.checkManager.getCheck(VehicleOffset.class);
        offset.reload();
        offset.setEnabled(true);
        f.player.xRot = YAW;
        f.place(START, Vec3.ZERO);
        f.addEntity(BOAT, "minecraft:oak_boat", START);
        f.pongThrough(f.player.lastTransactionSent.get());
        var boat = f.player.compensatedEntities.getEntity(BOAT);
        boat.onGround = true;
        boat.setClientPhysicalRotation(YAW, 0);
        // Without a resync the boat keeps the yaw it has.
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", true);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", false);
        for (int tick = 0; tick < 3; tick++) f.rideTick(START, true);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        // The first tick with the key still moves without it.
        paddle(f, START, -1);
        if (inside) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), state(block));
        } else {
            for (int z = -1; z <= 1; z++) f.player.compensatedWorld.updateBlock(new BlockPos(3, FLOOR_Y, z), state(block));
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }

    private static int state(String key) {
        var registry = DataTables.defaults().registry();
        int bracket = key.indexOf('[');
        int result = registry.block("minecraft:" + (bracket < 0 ? key : key.substring(0, bracket)))
                .defaultState();
        if (bracket >= 0)
            for (String property :
                    key.substring(bracket + 1, key.length() - 1).split(",")) {
                String[] entry = property.split("=", 2);
                result = registry.with(result, entry[0], entry[1]);
            }
        return result;
    }

    private static PlatformPlayer inWorld() {
        PlatformWorld world = Mockito.mock(PlatformWorld.class);
        Mockito.when(world.getName()).thenReturn("world");
        PlatformPlayer platform = Mockito.mock(PlatformPlayer.class);
        Mockito.when(platform.getWorld()).thenReturn(world);
        return platform;
    }
}
