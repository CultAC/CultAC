package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Entity#startRiding sets the standing pose, and each Entity#rideTick runs Player#tick, whose Player#updatePlayerPose
 * gives a passenger its desired pose. A crawler that rides keeps that pose past the dismount until a tick end where the
 * swimming box fits, so its next LocalPlayer#aiStep runs LocalPlayer#moveTowardsClosestSpace with the standing box.
 */
class JavaRidePoseClosestSpaceTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final int VEHICLE = 100;
    /** Under a one-block ceiling, walled west, east and south: only the north column is free above the floor. */
    private static final Vec3 GAP = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 SEAT = new Vec3(4.5, FLOOR_Y, 4.5);
    /** LocalPlayer#moveTowardsClosestSpace's push toward the north column. */
    private static final Vec3 PUSHED = GAP.add(0, 0, -0.1);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aCrawlerBackFromARideIsPushedOutWithItsStandingBox(ClientVersion version) throws Exception {
        try (var f = crawling(version)) {
            ride(f);
            f.teleport(GAP, new RelativeFlag(0));
            PredictionResult pushed = f.tick(PUSHED, false);
            assertTrue(exact(pushed), describe(pushed));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_3"})
    void aCrawlerThatDidNotRideIsNotPushed(ClientVersion version) throws Exception {
        try (var f = crawling(version)) {
            f.teleport(GAP, new RelativeFlag(0));
            assertFalse(exact(f.tick(PUSHED, false)));
        }
    }

    private static JavaTickFixture crawling(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.input(NONE);
        stone(f, new BlockPos(0, FLOOR_Y + 1, 0));
        stone(f, new BlockPos(-1, FLOOR_Y, 0));
        stone(f, new BlockPos(1, FLOOR_Y, 0));
        stone(f, new BlockPos(0, FLOOR_Y, 1));
        f.place(GAP, Vec3.ZERO);
        f.player.refreshPlayerPose(Pose.SWIMMING);
        PredictionResult crawl = f.tick(GAP, true);
        assertTrue(exact(crawl), describe(crawl));
        assertTrue(f.player.pose == Pose.SWIMMING);
        return f;
    }

    private static void ride(JavaTickFixture f) {
        f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.ARMOR_STAND, SEAT, 0, 0, 0);
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.rideTick();
        f.rideTick();
        List<Integer> before = new ArrayList<>();
        for (TeleportData teleport : f.player.getSetbackTeleportUtil().pendingTeleports)
            before.add(teleport.getTeleportId());
        f.setPassengers(VEHICLE, List.of());
        f.pongThrough(f.player.lastTransactionSent.get());
        for (TeleportData teleport : f.player.getSetbackTeleportUtil().pendingTeleports) {
            if (before.contains(teleport.getTeleportId())) continue;
            Vec3 target = teleport.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    teleport.getTeleportId(),
                    new Vec3d(target.x, target.y, target.z),
                    teleport.getFinalYaw(),
                    teleport.getFinalPitch());
            new PacketServerTeleport()
                    .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet), f.player, packet);
        }
        assertFalse(f.player.compensatedEntities.getSelf().inVehicle());
    }

    private static void stone(JavaTickFixture f, BlockPos pos) {
        f.player.compensatedWorld.updateBlock(pos, BlockIds.STONE.defaultState());
    }
}
