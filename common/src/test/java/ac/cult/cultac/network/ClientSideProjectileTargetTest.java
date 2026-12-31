package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsW;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A client that shows a wind charge or an ender pearl for its own throw targets it under an id the server never sends.
 * The client throws an ender pearl and then a wind charge, the server spawns its own projectile for each under the
 * thrower's ownership, the client handles both acknowledgements, and in the next tick it interacts with an id the
 * server never sent.
 */
class ClientSideProjectileTargetTest {
    private static final int SELF = 1_000;
    private static final int PEARL = 1_100;
    private static final int WIND_CHARGE = 1_200;
    private static final int SHOWN = 1_500_000_000;
    private static final int OTHER_SERVER_PROJECTILE = 2_000;
    private static final int SECOND_SHOWN = 1_500_000_500;
    private static final int LOW_SHOWN = 700;

    @Test
    void aWindChargeShownForTheClientsOwnThrowIsAKnownTarget() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:ender_pearl");
            setup.use(145);
            setup.spawn(PEARL, "minecraft:ender_pearl", SELF);
            setup.acknowledge(145);
            setup.hold("minecraft:wind_charge");
            setup.use(146);
            setup.spawn(WIND_CHARGE, "minecraft:wind_charge", SELF);
            setup.acknowledge(146);
            setup.interact(SHOWN);
            setup.interact(SHOWN);
            verify(setup.check, never()).flag(anyString());
        }
    }

    /**
     * A wind charge throw brings a server projectile and the client interacts with another id; a second throw then
     * shows a further id before the client handles its acknowledgement.
     */
    @Test
    void eachThrowShowsItsOwnProjectileUntilTheServerAnswersIt() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:wind_charge");
            setup.use(47);
            setup.spawn(OTHER_SERVER_PROJECTILE, "minecraft:wind_charge", SELF);
            setup.acknowledge(47);
            setup.interact(SECOND_SHOWN);
            setup.use(48);
            setup.interact(LOW_SHOWN);
            verify(setup.check, never()).flag(anyString());

            setup.acknowledge(48);
            setup.interact(LOW_SHOWN);
            verify(setup.check).flag("entityId=" + LOW_SHOWN);
            setup.interact(SECOND_SHOWN);
            verify(setup.check, never()).flag("entityId=" + SECOND_SHOWN);
        }
    }

    @Test
    void anUnknownIdWithoutAThrowFlags() throws Exception {
        try (var setup = new Setup()) {
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    @Test
    void aUseOfAnItemVanillaThrowsNothingForShowsNoProjectile() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:stone");
            setup.use(1);
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    @Test
    void oneThrowShowsOneProjectile() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:wind_charge");
            setup.use(1);
            setup.interact(SHOWN);
            setup.interact(SHOWN + 1);
            verify(setup.check).flag("entityId=" + (SHOWN + 1));
        }
    }

    @Test
    void theServersAnswerEndsAThrowItSpawnedNothingFor() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:wind_charge");
            setup.use(1);
            setup.interact(SHOWN);
            setup.acknowledge(1);
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    @Test
    void theRemovalOfTheThrowsProjectileEndsIt() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:wind_charge");
            setup.use(1);
            setup.spawn(WIND_CHARGE, "minecraft:wind_charge", SELF);
            setup.acknowledge(1);
            setup.interact(SHOWN);
            setup.remove(WIND_CHARGE);
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    @Test
    void anotherPlayersProjectileIsNotTheThrowsOwn() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:wind_charge");
            setup.use(1);
            setup.spawn(WIND_CHARGE, "minecraft:wind_charge", SELF - 1);
            setup.acknowledge(1);
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    @Test
    void aProjectileSpawnedAfterTheAnswerIsNotTheThrows() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:wind_charge");
            setup.use(1);
            setup.acknowledge(1);
            setup.spawn(WIND_CHARGE, "minecraft:wind_charge", SELF);
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    @Test
    void unansweredThrowsBeyondTheHeldOnesShowNothing() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:wind_charge");
            for (int sequence = 1; sequence <= 9; sequence++) setup.use(sequence);
            for (int i = 0; i < 9; i++) setup.interact(SHOWN + i);
            verify(setup.check, never()).flag("entityId=" + (SHOWN + 7));
            verify(setup.check).flag("entityId=" + (SHOWN + 8));
        }
    }

    /**
     * The client throws a wind charge, the server spawns its projectile, the client handles the acknowledgement, ends
     * that client tick and attacks an id the server never sent in the next one.
     */
    @Test
    void aThrowShowsItsProjectileInTheClientTickAfterTheOneThatHandlesItsAnswer() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:wind_charge");
            setup.use(65);
            setup.spawn(WIND_CHARGE, "minecraft:wind_charge", SELF);
            setup.acknowledge(65);
            setup.tickEnd();
            setup.attack(LOW_SHOWN);
            verify(setup.check, never()).flag(anyString());
        }
    }

    @Test
    void aLiveProjectileStopsShowingSoonAfterTheClientHandlesItsAnswer() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:ender_pearl");
            setup.use(1);
            setup.spawn(PEARL, "minecraft:ender_pearl", SELF);
            setup.acknowledge(1);
            setup.tickEnd();
            setup.tickEnd();
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    @Test
    void aTargetedIdStopsShowingSoonAfterTheClientHandlesItsAnswer() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:ender_pearl");
            setup.use(1);
            setup.spawn(PEARL, "minecraft:ender_pearl", SELF);
            setup.acknowledge(1);
            setup.interact(SHOWN);
            setup.tickEnd();
            setup.interact(SHOWN);
            verify(setup.check, never()).flag(anyString());

            setup.tickEnd();
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    @Test
    void aNewClientLevelShowsNoProjectileOfAnEarlierThrow() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("minecraft:ender_pearl");
            setup.use(1);
            setup.spawn(PEARL, "minecraft:ender_pearl", SELF);
            setup.player.compensatedEntities.clearEntityMap();
            setup.interact(SHOWN);
            verify(setup.check).flag("entityId=" + SHOWN);
        }
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture = new RecordReceiveFixture(ProtocolVersion.MODEL, false);
        final CultPlayer player;
        final BadPacketsW check;
        private final long[] nanos = {1L << 40};

        Setup() throws Exception {
            this(SELF);
        }

        Setup(int self) throws Exception {
            services.useNetwork(fixture.manager);
            CultAPI.INSTANCE.getPlayerDataManager().addUser(fixture.user);
            player = fixture.user.getCultPlayer();
            assertNotNull(player);
            ServerUseLimitTest.clock(player, nanos);
            player.platformPlayer = mock(PlatformPlayer.class);
            var platformWorld = mock(PlatformWorld.class);
            when(player.platformPlayer.getWorld()).thenReturn(platformWorld);
            when(platformWorld.getName()).thenReturn("world");
            fixture.user.bind(player.platformPlayer);
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            player.entityID = self;
            player.gamemode = GameMode.SURVIVAL;
            player.x = .5;
            player.y = 64;
            player.z = -1.5;
            player.packetStateData.clientSidePosition = new Vec3(.5, 64, -1.5);
            player.boundingBox = new SimpleCollisionBox(.2, 64, -1.8, .8, 65.8, -1.2);
            player.registryState = new ClientComponentRegistries();
            SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.ensureValidationChunkLoaded(0, 0);
            world.ensureValidationChunkLoaded(0, -1);
            fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
                checks.registerForwardingSendPackets(routes, PacketListenerPriority.LOW);
                routes.registerListener(PacketListenerPriority.LOWEST, new PacketPingListener());
                routes.registerSendListener(PacketListenerPriority.HIGH, new BasePacketWorldReader());
            });
            check = spy(new BadPacketsW(player));
            doReturn(false).when(check).shouldModifyPackets();
        }

        void hold(String item) {
            player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack(item, 16));
        }

        void use(int sequence) {
            var frame = fixture.id(ServerboundPackets.USE_ITEM, "use_item");
            Wire.writeVarInt(frame, Hand.MAIN_HAND.ordinal());
            Wire.writeVarInt(frame, sequence);
            frame.writeFloat(0);
            frame.writeFloat(90);
            fixture.forward(frame);
            fixture.forward(fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            nanos[0] += 50_000_000L;
            output();
        }

        /** The end of a client tick. */
        void tickEnd() {
            long ticks = player.compensatedEntities.clientTicks();
            fixture.forward(fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            nanos[0] += 50_000_000L;
            output();
            assertEquals(ticks + 1, player.compensatedEntities.clientTicks());
        }

        /** The server's acknowledgement of {@code sequence}, and the client's answer to the ping after it. */
        void acknowledge(int sequence) {
            fixture.user.write(new ClientboundBlockChangedAck(sequence));
            confirm(output());
        }

        /** A server spawn the client handles. */
        void spawn(int id, String type, int owner) {
            var packet = new ClientboundAddEntity(id, type, new Vec3d(0.5, 65, -1.5), 0, 0, owner, new UUID(0, id));
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, packet, false);
            player.packetEntityReplication.onAddEntity(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            answerPings(event);
            assertTrue(player.compensatedEntities.serverPositionsMap.containsKey(id));
        }

        /** A server removal the client handles. */
        void remove(int id) {
            var packet = new ClientboundRemoveEntities(List.of(id));
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_ENTITIES, packet, false);
            player.packetEntityReplication.onRemoveEntities(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            answerPings(event);
        }

        private void answerPings(PacketSendEvent<?> event) {
            for (var write : event.writesAfter()) {
                if (write.packet() instanceof ClientboundPing ping)
                    assertTrue(player.addTransactionResponse(ping.id()));
            }
        }

        void interact(int id) {
            var packet = new ServerboundInteract(id, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false);
            var event =
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
            check.onInteract(event, player, packet);
        }

        void attack(int id) {
            var packet = new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            var event =
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
            check.onInteract(event, player, packet);
        }

        List<Object> output() {
            List<Object> packets = new ArrayList<>();
            ByteBuf frame;
            while ((frame = fixture.channel.readOutbound()) != null) {
                try {
                    int id = Wire.readVarInt(frame);
                    Object packet = fixture.codec.read(PacketDirection.CLIENTBOUND, id, frame);
                    if (packet != null) packets.add(packet);
                } finally {
                    frame.release();
                }
            }
            return packets;
        }

        void confirm(List<Object> packets) {
            packets.stream()
                    .filter(ClientboundPing.class::isInstance)
                    .map(ClientboundPing.class::cast)
                    .forEach(ping -> fixture.channel.writeInbound(
                            fixture.encode(ServerboundPackets.PONG, new ServerboundPong(ping.id()))));
        }

        @Override
        public void close() throws Exception {
            try {
                fixture.close();
            } finally {
                services.close();
            }
        }
    }
}
