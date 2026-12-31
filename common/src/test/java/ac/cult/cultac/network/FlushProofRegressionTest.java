package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.*;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/** Receipt batching must preserve packet identity, wire order and immediate vanilla responses. */
class FlushProofRegressionTest {
    @Test
    void explosionBeforeVelocityIsAppliedInWireOrder() throws Exception {
        try (var f = new JavaTickFixture()) {
            prepare(f.fixture);
            f.place(new Vec3(.5, 64, .5), Vec3.ZERO);
            open(f.fixture);
            send(f.fixture, new ClientboundAddEntityMotion(f.player.entityID, new Vec3d(.3, 0, 0)));
            send(f.fixture, new ClientboundEntityMotion(f.player.entityID, new Vec3d(.5, 0, 0)));
            f.pongThrough(f.player.lastTransactionSent.get());
            var result = f.tick(new Vec3(1, 64, .5), true);
            assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
            assertEquals(0, f.player.checkManager.getExplosionHandler().violations);
        }
    }

    @Test
    void anUnreceivedReplacementCannotEraseTheExplosion() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 start = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
            f.place(start, Vec3.ZERO);
            Vec3 push = new Vec3(0, .25, 0);
            f.explosion(push);
            f.velocity(new Vec3(0, .5, 0));

            f.tick(start.add(push).add(0, -.03, 0), false);
            assertTrue(f.player.checkManager.getExplosionHandler().violations > 0);
            assertEquals(0, f.player.checkManager.getKnockbackHandler().violations);
        }
    }

    /**
     * The speed the client reads for {@code sent}: ClientboundSetEntityMotionPacket and
     * ClientboundAddEntityMotionPacket carry it as an LpVec3.
     */
    private static double sentMotion(double sent) {
        return PacketCodecUtil.quantizeLpVec3(new Vec3(sent, 0, 0)).x;
    }

    @Test
    void aSetbackCarriesAnExplosionSentAfterAMotionInTheSameFlush() throws Exception {
        // ClientPacketListener#handleAddEntityMotion pushes onto the motion before it, though one ping proves both.
        // Each is sent as an LpVec3, so the sum is the motion the client read plus the push it read.
        assertEquals(
                setbackVelocityAfter(new Vec3d(.5, 0, 0), null).add(sentMotion(.2), 0, 0),
                setbackVelocityAfter(new Vec3d(.5, 0, 0), new Vec3d(.2, 0, 0)));
    }

    private static Vec3 setbackVelocityAfter(Vec3d motion, Vec3d explosion) throws Exception {
        try (var f = new JavaTickFixture()) {
            prepare(f.fixture);
            Vec3 start = new Vec3(.5, JavaTickFixture.FLOOR_Y + 6, .5);
            f.place(start, Vec3.ZERO);
            f.tick(start.add(0, -.0784, 0), false);
            open(f.fixture);
            send(f.fixture, new ClientboundEntityMotion(f.player.entityID, motion));
            if (explosion != null) {
                send(f.fixture, new ClientboundAddEntityMotion(f.player.entityID, explosion));
                assertEquals(
                        f.player
                                .checkManager
                                .getKnockbackHandler()
                                .getLastSent()
                                .getTransaction(),
                        f.player
                                .checkManager
                                .getExplosionHandler()
                                .getLastSent()
                                .getTransaction());
            }
            // The client has the chunk it stands in once it answers a ping sent after it.
            f.pongThrough(f.player.sendTrailingTransaction());
            var teleports = f.player.getSetbackTeleportUtil();
            assertTrue(teleports.executeViolationSetback());
            return teleports.getRequiredSetBack().getVelocity();
        }
    }

    private static void prepare(RecordReceiveFixture f) {
        f.user.bind(mock(PlatformPlayer.class));
        f.player.nettyScheduler.removeScheduler();
        f.channel.runPendingTasks();
        f.registrar.register(routes -> {
            routes.send(
                    ClientboundPackets.PING,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new ac.cult.cultac.events.packets.listeners.PacketPingListener()
                            .onPing(event, player, packet));
            routes.send(
                    ClientboundPackets.SET_CAMERA,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> player.appendFlushProofTransaction(event));
            routes.send(ClientboundPackets.ENTITY_MOTION, PacketListenerPriority.LOW, (event, player, packet) -> {
                if (packet.entityId() == -100) player.appendFlushProofTransaction(event);
                else player.packetEntityReplication.onSetEntityMotion(event, player, packet);
            });
            // An explosion's knockback, as the model wire sends it.
            routes.send(
                    ClientboundPackets.ADD_ENTITY_MOTION,
                    PacketListenerPriority.LOW,
                    (event, player, packet) ->
                            player.checkManager.getExplosionHandler().onAddEntityMotion(event, player, packet));
            routes.send(
                    ClientboundPackets.MOVE_VEHICLE,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new ac.cult.cultac.events.packets.listeners.PacketServerTeleport()
                            .onMoveVehicle(event, player, packet));
            routes.send(
                    ClientboundPackets.SET_PASSENGERS,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> player.packetEntityReplication.onSetPassengers(event, player, packet));
            routes.send(
                    ClientboundPackets.TELEPORT_ENTITY,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> player.packetEntityReplication.onTeleportEntity(event, player, packet));
            var sleep = new ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener();
            routes.send(
                    ClientboundPackets.ANIMATE,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> sleep.onAnimate(event, player, packet));
            routes.send(ClientboundPackets.OPEN_SCREEN, PacketListenerPriority.LOW, (event, player, packet) -> {
                new PacketPlayerWindow().onOpenScreen(event, player, packet);
                player.getInventory().onOpenScreen(event, player, packet);
            });
        });
    }

    private static void open(RecordReceiveFixture f) {
        send(f, new ClientboundEntityMotion(-100, Vec3d.ZERO));
        assertTrue(f.connection.flushBundleOpen());
    }

    private static void send(RecordReceiveFixture f, ClientboundPacket packet) {
        var result = f.channel.write(new CultWrite(packet, false));
        assertFalse(result.isDone() && !result.isSuccess(), () -> String.valueOf(result.cause()));
    }
}
