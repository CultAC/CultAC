package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflinePlayers;
import ac.cult.cultac.checks.impl.ping.TransactionOrder;
import ac.cult.cultac.manager.init.start.PacketManager;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.math.Vec3;
import ac.grim.grimac.api.event.events.FlagEvent;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class ReconfigurationPingOrderTest {
    private static final Vec3 SAFE = new Vec3(4, 64, 2);

    /** A vanilla client: reads clientbound frames in its inbound phase, answers each ping in its outbound phase. */
    private static final class Client {
        final CultPlayer player;
        final EmbeddedChannel channel;
        ConnectionPhase in = ConnectionPhase.PLAY;
        ConnectionPhase out = ConnectionPhase.PLAY;
        final List<String> log = new ArrayList<>();
        /** Pings read in configuration the client leaves unanswered, from the first. */
        int dropConfigurationPings;

        Client(CultPlayer player) {
            this.player = player;
            this.channel = (EmbeddedChannel) player.user.getChannel();
        }

        int id(ConnectionPhase phase, PacketDirection direction, String name) {
            return CultAPI.INSTANCE
                    .getNetworkManager()
                    .dispatcher()
                    .runtime()
                    .data()
                    .packets(phase, direction)
                    .id(name);
        }

        void server(ConnectionPhase phase, String name) {
            server(phase, name, null);
        }

        void server(ConnectionPhase phase, String name, Long payload) {
            ByteBuf frame = Unpooled.buffer();
            Wire.writeVarInt(frame, id(phase, PacketDirection.CLIENTBOUND, name));
            if (payload != null) frame.writeLong(payload);
            channel.writeAndFlush(frame);
            channel.runPendingTasks();
        }

        void poll() {
            player.lastTransSent = 1;
            player.pollData();
            channel.runPendingTasks();
        }

        /** Reads every frame written so far and answers each ping in turn, as the vanilla client does. */
        void read() {
            Object written;
            while ((written = channel.readOutbound()) != null) {
                ByteBuf frame = (ByteBuf) written;
                int packet = Wire.readVarInt(frame);
                if (packet == id(in, PacketDirection.CLIENTBOUND, "minecraft:ping")) {
                    int ping = frame.readInt();
                    log.add(in + " ping " + ping + " awaits=" + player.awaitsTransactionResponse(ping));
                    if (in == ConnectionPhase.CONFIGURATION && dropConfigurationPings > 0) {
                        dropConfigurationPings--;
                        log.add("dropped " + ping);
                    } else send(out, "minecraft:pong", ping);
                } else if (in == ConnectionPhase.PLAY
                        && packet == id(in, PacketDirection.CLIENTBOUND, "minecraft:start_configuration")) {
                    log.add("start_configuration");
                    in = ConnectionPhase.CONFIGURATION;
                    send(out, "minecraft:configuration_acknowledged", null);
                    out = ConnectionPhase.CONFIGURATION;
                } else if (in == ConnectionPhase.CONFIGURATION
                        && packet == id(in, PacketDirection.CLIENTBOUND, "minecraft:finish_configuration")) {
                    log.add("finish_configuration");
                    in = ConnectionPhase.PLAY;
                    send(out, "minecraft:finish_configuration", null);
                    out = ConnectionPhase.PLAY;
                } else log.add(in + " packet " + packet);
                ReferenceCountUtil.release(frame);
            }
        }

        void send(ConnectionPhase phase, String name, Integer payload) {
            ByteBuf frame = Unpooled.buffer();
            Wire.writeVarInt(frame, id(phase, PacketDirection.SERVERBOUND, name));
            if (payload != null) frame.writeInt(payload);
            channel.writeInbound(frame);
            channel.runPendingTasks();
            Object forwarded;
            while ((forwarded = channel.readInbound()) != null) ReferenceCountUtil.release(forwarded);
        }
    }

    @Test
    void aVanillaReconfigurationSkipsNoPing() throws Exception {
        withPlayer(player -> {
            Client client = reconfigure(player, 0);
            assertEquals(0, player.checkManager.getCheck(TransactionOrder.class).violations, client.log.toString());
        });
    }

    @Test
    void aPingSkippedAcrossReconfigurationIsNamedInTheVerbose() throws Exception {
        List<String> verboses = new ArrayList<>();
        FlagEvent.Channel flags = CultAPI.INSTANCE.getEventBus().get(FlagEvent.class);
        FlagEvent.SupplierHandler record = (user, check, verbose, cancelled) -> {
            if (check instanceof TransactionOrder) verboses.add(verbose.get());
            return cancelled;
        };
        flags.onFlagSupplier(CultAPI.INSTANCE.getGrimPlugin(), record, 0, false);
        try {
            withPlayer(player -> {
                Client client = reconfigure(player, 1);
                assertEquals(1, player.checkManager.getCheck(TransactionOrder.class).violations, client.log.toString());
                assertEquals(1, verboses.size(), verboses.toString());
                String verbose = verboses.get(0);
                System.out.println("verbose " + verbose);
                assertTrue(
                        verbose.matches("skipped=1 in=\\w+ out=\\w+ start_sent_ms=\\d+ start_ack_ms=\\d+"
                                + " finish_sent_ms=[-\\d]+ finish_ack_ms=[-\\d]+"
                                + " pong=\\w+,\\w+,\\d+,[SsAaFfKk-]{4} s0=\\w+,CONFIGURATION,\\d+,SA[f-][k-]"),
                        verbose);
            });
        } finally {
            flags.unsubscribe(record);
        }
    }

    /** Runs a play, configuration, play switch; the client leaves the first {@code dropped} configuration pings unanswered. */
    private static Client reconfigure(CultPlayer player, int dropped) {
        player.keepAliveProcessor.lastKeepAlivePing = 50;
        CultConnection connection = player.user.getCultConnection();
        connection.dispatcher().registerOwn(PacketManager::registerListeners);
        synchronized (connection) {
            connection.player(player);
        }
        Client client = new Client(player);
        client.dropConfigurationPings = dropped;
        client.read();
        client.poll();
        client.read();
        client.poll();
        client.server(ConnectionPhase.PLAY, "minecraft:keep_alive", 77L);
        client.server(ConnectionPhase.PLAY, "minecraft:start_configuration");
        client.poll();
        client.read();
        client.poll();
        client.read();
        client.poll();
        client.server(ConnectionPhase.CONFIGURATION, "minecraft:keep_alive", 78L);
        client.read();
        client.server(ConnectionPhase.CONFIGURATION, "minecraft:finish_configuration");
        client.poll();
        client.read();
        client.poll();
        client.read();
        System.out.println("probe " + client.log + " received=" + player.lastTransactionReceived.get() + " sent="
                + player.lastTransactionSent.get());
        return client;
    }

    private static void withPlayer(Consumer<CultPlayer> body) throws Exception {
        try (var services = new RecordConsumerServices()) {
            OfflinePlayers.withSafePlayer(SAFE, player -> {
                PlatformPlayer platform = mock(PlatformPlayer.class);
                player.user.bind(platform);
                player.platformPlayer = platform;
                body.accept(player);
            });
        }
    }
}
