package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.data.DataTables;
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
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientSideCrystals;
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
 * A client that shows an end crystal on its own placement attacks it under the id its Entity#ENTITY_COUNTER gave it,
 * before the server's crystal reaches it. The ids, spawn count and order come from a 1.21.11 capture: the client
 * attacks 2611 the tick after an end crystal use_item_on on obsidian, and 2627 the tick after a later one, having
 * handled 13 server spawns in between.
 */
class ClientSideCrystalTargetTest {
    private static final BlockPos BASE = new BlockPos(2, 63, 0);

    private static final BlockPos STONE = new BlockPos(3, 63, -1);

    /** Under the player, whose idle ticks then leave it where it stands. */
    private static final BlockPos FLOOR = new BlockPos(0, 63, -2);

    private static final int FIRST = 2611;

    private static final int SECOND = 2627;

    private static final int SPAWNS_BETWEEN = 13;

    private static final int OWN_CRYSTAL = 1_000;

    private static final int SERVER_ENTITY = 200_000;

    private static final int SPAWNED_ITEM = 300_000;

    @Test
    void attacksOnCrystalsShownForTheClientsOwnPlacementsAreKnownTargets() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 1);
            setup.attack(FIRST);
            setup.attack(FIRST);
            setup.interact(FIRST);
            setup.acknowledge(1);
            for (int i = 0; i < SPAWNS_BETWEEN; i++) setup.spawn(1_676_318 + i);
            setup.place(BASE, 2);
            setup.attack(SECOND);
            verify(setup.check, never()).flag(anyString());
        }
    }

    /** A second 1.21.11 capture: 5866, then 5878 after 11 server spawns the client handled between the placements. */
    @Test
    void aCrystalTwelveIdsOnAfterElevenSpawnsIsKnown() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 56);
            setup.attack(5866);
            setup.attack(5866);
            setup.acknowledge(56);
            for (int i = 0; i < 11; i++) setup.spawn(660_453 + i);
            setup.place(BASE, 76);
            setup.attack(5878);
            verify(setup.check, never()).flag(anyString());
        }
    }

    @Test
    void anUnknownIdWithoutAnEndCrystalPlacementFlags() throws Exception {
        try (var setup = new Setup()) {
            setup.attack(FIRST);
            verify(setup.check).flag("entityId=" + FIRST);
        }
    }

    @Test
    void aPlacementVanillaRefusesShowsNoCrystal() throws Exception {
        try (var setup = new Setup()) {
            setup.place(STONE, 1);
            setup.attack(FIRST);
            verify(setup.check).flag("entityId=" + FIRST);

            setup.hold("minecraft:stone");
            setup.place(BASE, 2);
            setup.attack(FIRST + 1);
            verify(setup.check).flag("entityId=" + (FIRST + 1));
        }
    }

    @Test
    void theServersAnswerToThePlacementEndsItsCrystalAFixedNumberOfClientTicksLater() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 1);
            setup.attack(OWN_CRYSTAL);
            setup.acknowledge(1);
            setup.ticks(ClientSideCrystals.TICKS_AFTER_ANSWER);
            setup.attack(OWN_CRYSTAL);
            verify(setup.check, never()).flag("entityId=" + OWN_CRYSTAL);
            setup.ticks(1);
            setup.attack(OWN_CRYSTAL);
            verify(setup.check).flag("entityId=" + OWN_CRYSTAL);

            setup.place(BASE, 2);
            setup.acknowledge(2);
            setup.ticks(ClientSideCrystals.TICKS_AFTER_ANSWER + 1);
            setup.attack(OWN_CRYSTAL + 1);
            verify(setup.check).flag("entityId=" + (OWN_CRYSTAL + 1));
        }
    }

    @Test
    void theClientsCrystalStaysKnownAfterTheServersAnswer() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 1);
            setup.interact(OWN_CRYSTAL);
            setup.attack(OWN_CRYSTAL);
            setup.acknowledge(2);
            for (int ticks : new int[] {2, 2, 2, 3}) {
                setup.ticks(ticks);
                setup.attack(OWN_CRYSTAL);
            }
            verify(setup.check, never()).flag(anyString());
        }
    }

    /** The server refuses the placement: its acknowledgement comes with no end crystal spawn. */
    @Test
    void aCrystalFirstTargetedAfterTheServersAnswerIsKnown() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 1);
            setup.acknowledge(1);
            setup.attack(OWN_CRYSTAL);
            verify(setup.check, never()).flag(anyString());
        }
    }

    @Test
    void anAnsweredPlacementShowsOneCrystal() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 1);
            setup.acknowledge(1);
            setup.attack(OWN_CRYSTAL);
            setup.attack(OWN_CRYSTAL + 1);
            verify(setup.check, never()).flag("entityId=" + OWN_CRYSTAL);
            verify(setup.check).flag("entityId=" + (OWN_CRYSTAL + 1));
        }
    }

    @Test
    void anIdClaimedAfterTheAnswerLeavesTheCounterBoundOfLaterPlacements() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 1);
            setup.attack(OWN_CRYSTAL);
            setup.acknowledge(1);
            setup.place(BASE, 2);
            setup.acknowledge(2);
            setup.attack(SERVER_ENTITY);
            for (int i = 0; i < SPAWNS_BETWEEN; i++) setup.spawn(SPAWNED_ITEM + i);
            setup.place(BASE, 3);
            setup.attack(OWN_CRYSTAL + SPAWNS_BETWEEN);
            verify(setup.check, never()).flag("entityId=" + SERVER_ENTITY);
            verify(setup.check).flag("entityId=" + (OWN_CRYSTAL + SPAWNS_BETWEEN));
            setup.attack(OWN_CRYSTAL + SPAWNS_BETWEEN + 1);
            verify(setup.check, never()).flag("entityId=" + (OWN_CRYSTAL + SPAWNS_BETWEEN + 1));
        }
    }

    @Test
    void onePlacementShowsOneCrystal() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 1);
            setup.attack(FIRST);
            setup.attack(FIRST + 1);
            verify(setup.check).flag("entityId=" + (FIRST + 1));
        }
    }

    @Test
    void aLaterCrystalsIdPassesEveryEntityConstructedSinceTheEarlierOne() throws Exception {
        try (var setup = new Setup()) {
            setup.place(BASE, 1);
            setup.attack(FIRST);
            setup.acknowledge(1);
            for (int i = 0; i < SPAWNS_BETWEEN; i++) setup.spawn(1_676_318 + i);
            setup.place(BASE, 2);
            setup.attack(FIRST + SPAWNS_BETWEEN);
            verify(setup.check).flag("entityId=" + (FIRST + SPAWNS_BETWEEN));
            setup.attack(FIRST - 1);
            verify(setup.check).flag("entityId=" + (FIRST - 1));
            setup.attack(FIRST + SPAWNS_BETWEEN + 1);
            verify(setup.check, never()).flag("entityId=" + (FIRST + SPAWNS_BETWEEN + 1));
        }
    }

    /** Entity#ENTITY_COUNTER counts up from 0. */
    @Test
    void anIdBelowZeroIsNotOneOfTheCounter() throws Exception {
        try (var setup = new Setup()) {
            setup.attack(-187);
            verify(setup.check).flag("entityId=-187");
            setup.place(BASE, 1);
            setup.attack(0);
            verify(setup.check).flag("entityId=0");
            setup.attack(-188);
            setup.interact(-188);
            verify(setup.check, never()).flag("entityId=-188");
            setup.attack(-189);
            verify(setup.check).flag("entityId=-189");
        }
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture = new RecordReceiveFixture(ProtocolVersion.MODEL, false);
        final CultPlayer player;
        final BadPacketsW check;
        private final long[] nanos = {1L << 40};

        Setup() throws Exception {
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
            world.applyBlockChangeRawDANGER(BASE.x(), BASE.y(), BASE.z(), state("obsidian"));
            world.applyBlockChangeRawDANGER(STONE.x(), STONE.y(), STONE.z(), state("stone"));
            world.applyBlockChangeRawDANGER(FLOOR.x(), FLOOR.y(), FLOOR.z(), state("stone"));
            hold("minecraft:end_crystal");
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
            player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack(item, 64));
        }

        void place(BlockPos base, int sequence) {
            var packet = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, base, Direction.UP, new Vec3d(.5, 1, .5), false, false, sequence);
            var frame = fixture.id(ServerboundPackets.USE_ITEM_ON, "use_item_on");
            Wire.writeVarInt(frame, packet.hand().ordinal());
            Wire.writeBlockPos(frame, packet.blockPosition());
            Wire.writeVarInt(frame, packet.blockFace().ordinal());
            frame.writeFloat((float) packet.cursor().x());
            frame.writeFloat((float) packet.cursor().y());
            frame.writeFloat((float) packet.cursor().z());
            frame.writeBoolean(packet.insideBlock()).writeBoolean(false);
            Wire.writeVarInt(frame, packet.sequence());
            fixture.forward(frame);
            fixture.forward(fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            nanos[0] += 50_000_000L;
            output();
        }

        /** Client ticks that end with nothing else sent. */
        void ticks(int count) {
            for (int i = 0; i < count; i++) {
                fixture.forward(fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
                nanos[0] += 50_000_000L;
                output();
            }
        }

        /** The server's acknowledgement of {@code sequence}, and the client's answer to the ping after it. */
        void acknowledge(int sequence) {
            fixture.user.write(new ClientboundBlockChangedAck(sequence));
            confirm(output());
        }

        /** A server spawn the client handles. */
        void spawn(int id) {
            var packet = new ClientboundAddEntity(
                    id, "minecraft:item", new Vec3d(0.5, 64, 0.5), 0, 0, 0, new UUID(0, id), new Vec3d(0, 0, 0));
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, packet, false);
            player.packetEntityReplication.onAddEntity(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            for (var write : event.writesAfter()) {
                if (write.packet() instanceof ClientboundPing ping)
                    assertTrue(player.addTransactionResponse(ping.id()));
            }
            assertTrue(player.compensatedEntities.serverPositionsMap.containsKey(id));
        }

        void attack(int id) {
            send(new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false));
        }

        void interact(int id) {
            send(new ServerboundInteract(id, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false));
        }

        private void send(ServerboundInteract packet) {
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

    private static final int SEQUENCE = 1;

    private static final int LATE_CRYSTAL = FIRST + 1000;

    private static final int LATER_SPAWNS = FIRST + 5000;
}
