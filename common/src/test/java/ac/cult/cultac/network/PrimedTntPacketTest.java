package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.visibility.InteractEntityVisibility;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class PrimedTntPacketTest {
    private static final int ID = 42;
    private RecordConsumerServices services;
    private RecordReceiveFixture f;
    private CultPlayer player;
    private ProtocolVersion wire;

    @ParameterizedTest
    @EnumSource(
            value = ProtocolVersion.class,
            names = {"V1_21_3", "V1_21_4", "V1_21_11", "V26_1", "V26_2", "V26_3", "V26_4_1"})
    void onlyClientsThatReadSpawnVelocityReachTheFirstPick(ProtocolVersion client) throws Exception {
        connect(client, client);
        spawn(4.09, -1600);
        var entities = player.compensatedEntities;
        assertNull(entities.getEntity(ID));
        var pending = entities.getTrackedEntity(ID).getHandlerDeltaMovement();
        answerPings();
        var tnt = entities.getEntity(ID);
        var initial = tnt.deltaMovement;
        tick();
        // The near face starts 3.10 away. A client applying the LP vector moves it 0.20 closer.
        boolean readsSpawn = client.atLeast(ProtocolVersion.V1_21_11);
        double speed = readsSpawn ? 3277.0 / 16383 : 0;
        assertEquals(readsSpawn, interact());
        assertEquals(-speed, pending.z, 1e-12);
        assertEquals(-speed, initial.z, 1e-12);
        assertEquals(65 + speed - .04, tnt.clientPhysicalPosition.y, 1e-12);
        assertEquals(4.09 - speed, tnt.clientPhysicalPosition.z, 1e-12);

        motion(-1600, 0);
        answerPings();
        tick();
        assertEquals(4.09 - speed - (readsSpawn ? speed : .2), tnt.clientPhysicalPosition.z, 1e-12);
        assertTrue(interact());
    }

    @ParameterizedTest
    @EnumSource(value = ProtocolVersion.class, names = {"V1_21_3", "V1_21_4"})
    void pairingMotionReplacesTheSpawnBeforeItsFirstTick(ProtocolVersion client) throws Exception {
        connect(client, client);
        spawn(4.09, -1600);
        motion(-2000, 800);
        assertNull(player.compensatedEntities.getEntity(ID));
        answerPings();
        tick();
        var tnt = player.compensatedEntities.getEntity(ID);
        assertEquals(65 + .1 - .04, tnt.clientPhysicalPosition.y, 1e-12);
        assertEquals(4.09 - .25, tnt.clientPhysicalPosition.z, 1e-12);
        assertTrue(interact());
    }

    @ParameterizedTest
    @EnumSource(value = ProtocolVersion.class, names = {"V1_21_3", "V1_21_4"})
    void anOlderClientOnANewerHostStillReachesTheStationaryTarget(ProtocolVersion client) throws Exception {
        connect(ProtocolVersion.V1_21_11, client);
        spawn(3.9, 1600);
        answerPings();
        tick();
        // Using the host's packet velocity would put the near face at 3.11 instead of 2.91.
        assertTrue(interact());
        assertEquals(3.9, player.compensatedEntities.getEntity(ID).clientPhysicalPosition.z, 1e-12);
    }

    @ParameterizedTest
    @CsvSource({"V1_21_3,4.22,true", "V1_21_3,4.24,false", "V1_21_4,4.22,false", "V1_21_4,4.19,true"})
    void horizontalMoveAfterLandingRefreshesGroundOnlyOnProtocol768(
            ProtocolVersion client, double z, boolean reachable) throws Exception {
        connect(client, client);
        int stone = DataTables.defaults().registry().block("minecraft:stone").defaultState();
        player.compensatedWorld.applyBlockChangeRawDANGER(0, 64, 4, stone);
        spawn(z, 0);
        answerPings();
        tick();
        var tnt = player.compensatedEntities.getEntity(ID);
        assertEquals(65, tnt.clientPhysicalPosition.y);
        assertEquals(-.04 * .98 * -.5, tnt.deltaMovement.y, 1e-12);

        // 320 / 8000 exactly cancels gravity. Only 1.21.4 keeps the previous landing's factor here.
        motion(-1000, 320);
        answerPings();
        tick();
        assertEquals(z - .125, tnt.clientPhysicalPosition.z, 1e-12);
        double carry = tnt.deltaMovement.z;
        tick();
        // From z=4.22 the near face is 2.9825 away on 1.21.3 and 3.01925 away on 1.21.4.
        assertEquals(reachable, interact());
        double expected = -.125 * .98 * (client == ProtocolVersion.V1_21_3 ? 1 : .7);
        assertEquals(expected, carry, 1e-12);
        assertEquals(z - .125 + expected, tnt.clientPhysicalPosition.z, 1e-12);
    }

    private void connect(ProtocolVersion wire, ProtocolVersion client) throws Exception {
        this.wire = wire;
        services = new RecordConsumerServices();
        f = RecordReceiveFixture.olderHost(wire, false);
        services.useNetwork(f.manager);
        when(f.connection.platform().getClientProtocol()).thenReturn(client);
        CultAPI.INSTANCE.getPlayerDataManager().addUser(f.user);
        player = f.user.getCultPlayer();
        f.user.bind(mock(PlatformPlayer.class));
        player.nettyScheduler.removeScheduler();
        f.channel.runPendingTasks();
        f.registrar.registerOwn(PacketManager::registerListeners);
        player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
        player.checkManager.getCheck(InteractEntityVisibility.class).setEnabled(true);
        player.gamemode = GameMode.SURVIVAL;
        SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
        player.packetStateData.localPlayerTickedSinceSpawn = true;
        player.x = player.lastX = player.z = player.lastZ = .5;
        player.y = player.lastY = 64;
        player.packetStateData.clientSidePosition = new Vec3(.5, 64, .5);
        player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, .5, 64, .5);
        player.registryState = new ClientComponentRegistries();
        var world = player.compensatedWorld;
        var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
        world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
        world.setDimension("minecraft:overworld", dimension);
        world.ensureValidationChunkLoaded(0, 0);
    }

    private void spawn(double z, int velocityZ) {
        var frame = f.id(ClientboundPackets.ADD_ENTITY, "add_entity");
        Wire.writeVarInt(frame, ID);
        Wire.writeUuid(frame, new UUID(0, ID));
        Wire.writeVarInt(frame, f.data.registry("minecraft:entity_type").id("minecraft:tnt"));
        frame.writeDouble(.5).writeDouble(65).writeDouble(z);
        boolean lp = wire.atLeast(ProtocolVersion.V1_21_9);
        if (lp) Wire.writeLpVec3(frame, new Vec3d(0, .2, velocityZ / 8000.0));
        frame.writeZero(4); // pitch, yaw, head yaw, data
        if (!lp) frame.writeShort(0).writeShort(1600).writeShort(velocityZ);
        assertTrue(f.channel.writeOutbound(frame));
    }

    private void motion(int z, int y) {
        var frame = f.id(ClientboundPackets.ENTITY_MOTION, "set_entity_motion");
        Wire.writeVarInt(frame, ID);
        if (wire.atLeast(ProtocolVersion.V1_21_9))
            Wire.writeLpVec3(frame, new Vec3d(0, y / 8000.0, z / 8000.0));
        else frame.writeShort(0).writeShort(y).writeShort(z);
        assertTrue(f.channel.writeOutbound(frame));
    }

    private void answerPings() {
        int ping = f.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND).id("minecraft:ping");
        ByteBuf frame;
        while ((frame = f.channel.readOutbound()) != null) {
            try {
                if (Wire.readVarInt(frame) == ping) f.channel.writeInbound(f.pong(frame.readInt()));
            } finally {
                frame.release();
            }
        }
        f.channel.runPendingTasks();
    }

    private void tick() {
        f.forward(f.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
    }

    private boolean interact() {
        var frame = f.id(ServerboundPackets.INTERACT, "interact");
        Wire.writeVarInt(frame, ID);
        if (wire.atLeast(ProtocolVersion.V26_1)) {
            frame.writeByte(0);
            Wire.writeLpVec3(frame, new Vec3d(0, .5, -.49));
        } else {
            frame.writeByte(2).writeFloat(0).writeFloat(.5F).writeFloat(-.49F).writeByte(0);
        }
        boolean passed = sendInteraction(frame);
        // Before 26.1, TNT's PASS from interactAt is followed by interact with the same hand.
        if (!wire.atLeast(ProtocolVersion.V26_1)) {
            var followUp = f.id(ServerboundPackets.INTERACT, "interact");
            Wire.writeVarInt(followUp, ID);
            assertEquals(passed, sendInteraction(followUp.writeByte(0).writeByte(0)));
        }
        return passed;
    }

    private boolean sendInteraction(ByteBuf frame) {
        var check = player.checkManager.getCheck(InteractEntityVisibility.class);
        double previous = check.violations;
        boolean passed = f.channel.writeInbound(frame.writeBoolean(false));
        if (passed) ((ByteBuf) f.channel.readInbound()).release();
        assertEquals(passed ? previous : previous + 1, check.violations);
        return passed;
    }

    @AfterEach
    void close() throws Exception {
        try {
            if (f != null) f.close();
        } finally {
            if (services != null) services.close();
        }
    }
}
