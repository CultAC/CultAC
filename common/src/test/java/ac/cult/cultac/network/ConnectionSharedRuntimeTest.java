package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ConnectionSharedRuntimeTest {
    @ParameterizedTest
    @EnumSource(ProtocolVersion.class)
    void connectionsOfOneVersionShareTablesAndKeepTheirOwnState(ProtocolVersion version) {
        var channel = new EmbeddedChannel();
        try (var fixture = RecordReceiveFixture.olderHost(version, false)) {
            var first = fixture.connection;
            var second = new CultConnection(first.platform(), channel, first.dispatcher(), ignored -> null);
            var runtime = first.runtime();
            assertSame(runtime, second.runtime());
            // A version with the model's tables is read as the model.
            assertEquals(
                    version.isModel() ? ProtocolVersion.MODEL : version,
                    runtime.data().version());

            int ping = runtime.data()
                    .packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND)
                    .id("minecraft:ping");
            var base = runtime.binding(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND, ping)
                    .context();
            assertSame(first, first.bind(base).state());
            assertSame(second, second.bind(base).state());
            assertSame(first.bind(base), first.bind(base));
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
