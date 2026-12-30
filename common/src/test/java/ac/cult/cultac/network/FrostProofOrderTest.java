package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Speed;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class FrostProofOrderTest {
    private static final int TICKS = 28;
    private static final double FROST = -0.05F * (TICKS / 140F);

    private RecordConsumerServices services;
    private RecordReceiveFixture f;
    private CultPlayer player;
    private int received;

    private void connect(ProtocolVersion wire, ProtocolVersion client) throws Exception {
        Class.forName(VerboseCodecs.class.getName());
        services = new RecordConsumerServices();
        f = wire == ProtocolVersion.MODEL
                ? new RecordReceiveFixture(wire, false)
                : RecordReceiveFixture.olderHost(wire, false);
        // Bind checks to the dispatcher's codec instances before creating the player.
        services.useNetwork(f.manager);
        when(f.connection.platform().getClientProtocol()).thenReturn(client);
        CultAPI.INSTANCE.getPlayerDataManager().addUser(f.user);
        player = f.user.getCultPlayer();
        f.user.bind(mock(PlatformPlayer.class));
        assertEquals(ClientVersion.fromProtocolVersion(client.protocol()), player.getClientVersion());
        player.nettyScheduler.removeScheduler();
        f.channel.runPendingTasks();
        f.registrar.registerOwn(PacketManager::registerListeners);
        received = player.lastTransactionSent.get();
        player.sendTransaction();
        f.channel.flush();
    }

    @AfterEach
    void close() throws Exception {
        try {
            if (f != null) f.close();
        } finally {
            if (services != null) services.close();
        }
    }

    @ParameterizedTest
    @EnumSource(ProtocolVersion.class)
    void onlyTheBundlePongProvesTheNewSpeed(ProtocolVersion client) throws Exception {
        connect(client, client);
        metadata(true, false);
        pong(attributeBundle(false));
        assertEquals(TICKS, player.powderSnowFrozenTicks);
        // Since 1.21.5 LivingEntity#aiStep only replaces frost on the server.
        assertEquals(0.1F + (client.atLeast(ProtocolVersion.V1_21_5) ? FROST : 0), speed());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theOldWalkingSpeedIsLegalOnlyUntilTheBundlePong(boolean keepOldSpeed) throws Exception {
        connect(ProtocolVersion.MODEL, ProtocolVersion.V1_21_11);
        metadata(true, false);
        int proof = attributeBundle(false);
        startWalking();
        double step = (double) 0.98F * 0.1F;
        var before = move(step);
        assertTrue(JavaTickFixture.exact(before), describe(before));

        pong(proof);
        // Ground drag carries the previous move. Only the new input uses the replacement attribute.
        double slowed = (double) 0.98F * (float) (0.1F + FROST);
        var after = move(step * (0.6F * 0.91F) + (keepOldSpeed ? step : slowed));
        if (keepOldSpeed) assertTrue(after.hasFlag(Speed.class), describe(after));
        else assertTrue(JavaTickFixture.exact(after), describe(after));
    }

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "true,true"})
    void ordinaryMetadataOpensOneFlushEvenWhenFrostFollows(boolean frozen, boolean health) throws Exception {
        connect(ProtocolVersion.MODEL, ProtocolVersion.V1_21_11);
        metadata(false, false);
        if (frozen) metadata(true, health);
        pong(attributeBundle(frozen));
        assertEquals(frozen ? TICKS : 0, player.powderSnowFrozenTicks);
        assertEquals(health ? 12 : 20, player.compensatedEntities.getSelf().getHealth());
        assertEquals(0.1F + FROST, speed());
    }

    @Test
    void healthAndFrozenTicksShareTheTrailingProof() throws Exception {
        connect(ProtocolVersion.MODEL, ProtocolVersion.V1_21_11);
        metadata(true, true);
        attributes();
        precedingPong();
        next("bundle_delimiter");
        next("set_entity_data");
        int proof = next("ping");
        next("bundle_delimiter");
        pong(proof);
        assertEquals(TICKS, player.powderSnowFrozenTicks);
        assertEquals(12, player.compensatedEntities.getSelf().getHealth());
        assertEquals((double) 0.1F, speed());
        next("bundle_delimiter");
        next("update_attributes");
        int attributeProof = next("ping");
        next("bundle_delimiter");
        pong(attributeProof);
        assertEquals(0.1F + FROST, speed());
    }

    private int attributeBundle(boolean secondMetadata) {
        attributes();
        precedingPong();
        next("bundle_delimiter");
        int proof = next("ping");
        next("set_entity_data");
        if (secondMetadata) next("set_entity_data");
        next("update_attributes");
        next("bundle_delimiter");
        assertNull(f.channel.readOutbound());
        return proof;
    }

    private void precedingPong() {
        pong(next("ping"));
        assertEquals(0, player.powderSnowFrozenTicks);
        assertEquals(20, player.compensatedEntities.getSelf().getHealth());
        assertEquals((double) 0.1F, speed());
    }

    private void pong(int id) {
        f.channel.writeInbound(f.pong(id));
        assertEquals(++received, player.lastTransactionReceived.get());
    }

    private double speed() {
        return player.compensatedEntities.getSelf().playerSpeed;
    }

    private void metadata(boolean frozen, boolean health) {
        ByteBuf data = Unpooled.buffer();
        Wire.writeVarInt(data, f.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                .id("minecraft:set_entity_data"));
        Wire.writeVarInt(data, player.entityID);
        if (frozen) data.writeByte(7).writeByte(1).writeByte(TICKS);
        else data.writeByte(0).writeByte(0).writeByte(0);
        if (health) data.writeByte(9).writeByte(3).writeFloat(12);
        f.channel.write(data.writeByte(255));
    }

    private void attributes() {
        ByteBuf data = f.id(ClientboundPackets.UPDATE_ATTRIBUTES, "update_attributes");
        Wire.writeVarInt(data, player.entityID);
        data.writeByte(1);
        Wire.writeVarInt(data, f.data.registry("minecraft:attribute").id("minecraft:movement_speed"));
        data.writeDouble(0.1F).writeByte(1);
        Wire.writeString(data, "minecraft:powder_snow", 32767);
        f.channel.writeAndFlush(data.writeDouble(FROST).writeByte(0));
    }

    private int next(String expected) {
        ByteBuf frame = f.channel.readOutbound();
        assertNotNull(frame, expected);
        try {
            var names = f.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND);
            assertEquals("minecraft:" + expected, names.name(Wire.readVarInt(frame)));
            return expected.equals("ping") ? frame.readInt() : 0;
        } finally {
            frame.release();
        }
    }

    private void startWalking() {
        player.gamemode = GameMode.SURVIVAL;
        JavaTickFixture.floor(player);
        SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
        player.x = player.lastX = player.z = player.lastZ = 0.5;
        player.y = player.lastY = FLOOR_Y;
        player.packetStateData.clientSidePosition = new Vec3(0.5, FLOOR_Y, 0.5);
        player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, 0.5, FLOOR_Y, 0.5);
        player.onGround = player.lastOnGround = true;
        var simulation = player.checkManager.getSimulationProcessor();
        simulation.setLastOnGround(DesyncStatus.fromBoolean(true));
        simulation.seedStartingVelocity(new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        f.channel.writeInbound(f.id(ServerboundPackets.PLAYER_INPUT, "player_input").writeByte(2));
    }

    private PredictionResult move(double distance) {
        var simulation = player.checkManager.getSimulationProcessor();
        var previous = simulation.getLastPrediction();
        var move = new ServerboundMovePlayer(0.5, FLOOR_Y, player.z - distance, 0, 0, true, false, true, true);
        f.channel.writeInbound(
                f.encode(ServerboundPackets.MOVE_PLAYER, move),
                f.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
        assertNotSame(previous, simulation.getLastPrediction());
        return simulation.getLastPrediction();
    }
}
