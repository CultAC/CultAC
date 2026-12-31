package ac.cult.cultac.cloud;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.cloud.CaptureFixture.FakeUplink;
import ac.cult.cultac.cloud.CaptureFixture.Host;
import ac.cult.cultac.cloud.intake.v3.Frame;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Outcome;
import ac.cult.cultac.cloud.intake.v3.Record;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.PacketRouteBuilder;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundCustomPayload;
import ac.cult.cultac.protocol.value.PlayerAction;
import io.netty.util.ReferenceCountUtil;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CloudCaptureTapTest {
    private static final String BRIDGE = "cultac:bridge";

    /** The platform's own routes: held-slot changes are cancelled, and bridge frames never reach the client. */
    private static final Consumer<PacketRouteBuilder> ROUTES = routes -> {
        routes.receiveConnection(
                ServerboundPackets.SET_CARRIED_ITEM,
                PacketListenerPriority.NORMAL,
                (event, packet) -> event.setCancelled(true));
        routes.sendConnection(ClientboundPackets.CUSTOM_PAYLOAD, PacketListenerPriority.LOWEST, (event, packet) -> {
            if (BRIDGE.equals(packet.channel())) event.setCancelled(true);
        });
    };

    @AfterEach
    void restore() {
        CloudCapture.segmentBinder(SegmentBinder.NONE);
    }

    /** A player already in play when the capture installs, joined on socket {@code a}, every packet wanted. */
    private static CaptureFixture joined(Host host) {
        return joined(host, ROUTES);
    }

    private static CaptureFixture joined(Host host, Consumer<PacketRouteBuilder> routes) {
        return joined(host, routes, (player, bind, playing) -> bind.accept("a"));
    }

    private static CaptureFixture joined(Host host, Consumer<PacketRouteBuilder> routes, SegmentBinder binder) {
        CaptureFixture fixture = new CaptureFixture(host, true, routes);
        CloudCapture.segmentBinder(binder);
        fixture.install();
        FakeUplink a = fixture.uplinks.socket("a");
        assertEquals(List.of(IntakeMessage.KindCase.JOIN), a.kinds());
        a.captureAll(fixture.player.getUniqueId());
        return fixture;
    }

    @ParameterizedTest
    @EnumSource(Host.class)
    void aCancelledServerboundPacketIsStillCaptured(Host host) {
        try (CaptureFixture fixture = joined(host)) {
            fixture.channel.writeInbound(
                    fixture.packet(PacketDirection.SERVERBOUND, "set_carried_item", (byte) 0, (byte) 4));
            assertNull(fixture.channel.readInbound());
            fixture.tickEnd();
            int id = fixture.id(PacketDirection.SERVERBOUND, "set_carried_item");
            assertTrue(serverbound(fixture).stream().anyMatch(record -> record[0] == id && record[2] == 4));
        }
    }

    @ParameterizedTest
    @EnumSource(Host.class)
    void anInjectedPingIsCapturedAsLeading(Host host) {
        try (CaptureFixture fixture = joined(host)) {
            fixture.player.sendTransaction();
            fixture.channel.runPendingTasks();
            drainOutbound(fixture);
            fixture.tickEnd();
            List<Record> pings = new ArrayList<>();
            for (Record record : records(fixture)) {
                if (record.getBodyCase() == Record.BodyCase.PING) pings.add(record);
            }
            assertEquals(1, pings.size());
            assertEquals(CultPlayer.PING_LEADING, pings.get(0).getPingValue());
        }
    }

    @ParameterizedTest
    @EnumSource(Host.class)
    void noPluginMessageIsEverCaptured(Host host) {
        try (CaptureFixture fixture = joined(host)) {
            fixture.user.write(new CultWrite(new ClientboundCustomPayload(BRIDGE, new byte[] {1, 2, 3}), false));
            fixture.user.write(new CultWrite(new ClientboundCustomPayload("minecraft:brand", new byte[] {4}), false));
            fixture.channel.runPendingTasks();
            drainOutbound(fixture);
            fixture.tickEnd();
            int payload = fixture.id(PacketDirection.CLIENTBOUND, "custom_payload");
            List<String> captured = new ArrayList<>();
            for (Record record : records(fixture)) {
                if (record.getBodyCase() != Record.BodyCase.CLIENTBOUND) continue;
                byte[] bytes = record.getClientbound().toByteArray();
                if (bytes[0] == payload) captured.add(new String(bytes, StandardCharsets.ISO_8859_1));
            }
            assertEquals(List.of(), captured);
        }
    }

    @ParameterizedTest
    @EnumSource(Host.class)
    void aSwapCultacDropsIsDroppedAndNamesItsRecord(Host host) {
        Consumer<PacketRouteBuilder> dropSwaps = routes -> routes.receiveConnection(
                ServerboundPackets.PLAYER_ACTION,
                PacketListenerPriority.NORMAL,
                (event, packet) -> event.setCancelled(packet.action() == PlayerAction.SWAP_ITEM_WITH_OFFHAND));
        try (CaptureFixture fixture = joined(host, ROUTES.andThen(dropSwaps))) {
            fixture.serverbound("player_loaded");
            fixture.serverbound(
                    "player_action",
                    // ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, which follows 26.4's
                    // CANCEL_USE_ITEM.
                    (byte) 8,
                    (byte) 0,
                    (byte) 0,
                    (byte) 0,
                    (byte) 0,
                    (byte) 0,
                    (byte) 0,
                    (byte) 0,
                    (byte) 0,
                    (byte) 0,
                    (byte) 0);
            fixture.tickEnd();
            fixture.tickEnd();

            List<Outcome> outcomes = outcomes(fixture);
            assertEquals(1, outcomes.size());
            Outcome swap = outcomes.get(0);
            assertEquals(Outcome.Type.TYPE_SWAP, swap.getType());
            assertEquals(Outcome.Status.STATUS_DROPPED, swap.getStatus());
            assertEquals(Outcome.Join.JOIN_CULTAC, swap.getJoin());
            Frame frame = frames(fixture).stream()
                    .filter(candidate -> candidate.getSeq() == swap.getActionFrame())
                    .findFirst()
                    .orElseThrow();
            List<Record> serverbound = frame.getRecordsList().stream()
                    .filter(record -> record.getBodyCase() == Record.BodyCase.SERVERBOUND)
                    .toList();
            byte[] action =
                    serverbound.get(swap.getActionIndex()).getServerbound().toByteArray();
            assertEquals(fixture.id(PacketDirection.SERVERBOUND, "player_action"), action[0]);
        }
    }

    @ParameterizedTest
    @EnumSource(Host.class)
    void aTotemPopOnTheirOwnEntityGoesOut(Host host) {
        Consumer<PacketRouteBuilder> engine =
                routes -> new CheckManagerListener().registerForwardingSendPackets(routes, PacketListenerPriority.LOW);
        try (CaptureFixture fixture = joined(host, ROUTES.andThen(engine))) {
            int self = fixture.player.entityID;
            fixture.clientbound(
                    "entity_event", (byte) (self >>> 24), (byte) (self >>> 16), (byte) (self >>> 8), (byte) self, (byte)
                            35);
            fixture.tickEnd();
            fixture.tickEnd();

            List<Outcome> outcomes = outcomes(fixture);
            assertEquals(1, outcomes.size());
            assertEquals(Outcome.Type.TYPE_POP, outcomes.get(0).getType());
            assertEquals(Outcome.Status.STATUS_APPLIED, outcomes.get(0).getStatus());
            assertFalse(outcomes.get(0).hasActionFrame());
        }
    }

    /** Binds every segment to {@code a} and records the markers sent; the backend answers them when {@code marks}. */
    private static final class MarkingBinder implements SegmentBinder {
        private final boolean marks;
        private final List<Integer> marked = new ArrayList<>();

        MarkingBinder(boolean marks) {
            this.marks = marks;
        }

        @Override
        public void started(CultPlayer player, Consumer<String> bind, boolean playing) {
            bind.accept("a");
        }

        @Override
        public boolean marks(CultPlayer player) {
            return marks;
        }

        @Override
        public void mark(CultPlayer player, int marker) {
            marked.add(marker);
        }
    }

    /** CultAC reads held-slot changes and the server's held slot, and bridge frames never reach the client. */
    private static final Consumer<PacketRouteBuilder> HELD = routes -> {
        routes.receiveConnection(
                ServerboundPackets.SET_CARRIED_ITEM, PacketListenerPriority.NORMAL, (event, packet) -> {});
        routes.sendConnection(ClientboundPackets.SET_HELD_SLOT, PacketListenerPriority.NORMAL, (event, packet) -> {});
    };

    @ParameterizedTest
    @EnumSource(Host.class)
    void aHeldChangeIsMarkedAtTheTickEndAndAppliedWhenTheMarkerIsAnswered(Host host) {
        MarkingBinder binder = new MarkingBinder(true);
        try (CaptureFixture fixture = joined(host, HELD, binder)) {
            fixture.serverbound("set_carried_item", (byte) 0, (byte) 3);
            assertEquals(List.of(), binder.marked);
            fixture.tickEnd();
            assertEquals(List.of(0), binder.marked);
            fixture.tickEnd();
            assertEquals(List.of(0), binder.marked, "a tick with nothing awaiting sends no marker");

            CloudCapture.markerAnswered(fixture.player, 0);
            fixture.tickEnd();
            fixture.tickEnd();

            List<Outcome> outcomes = outcomes(fixture);
            assertEquals(1, outcomes.size());
            assertEquals(Outcome.Type.TYPE_HELD, outcomes.get(0).getType());
            assertEquals(Outcome.Status.STATUS_APPLIED, outcomes.get(0).getStatus());
            assertTrue(outcomes.get(0).hasActionIndex());
        }
    }

    private static List<Frame> frames(CaptureFixture fixture) {
        return fixture.uplinks.socket("a").of(IntakeMessage.KindCase.FRAME).stream()
                .map(IntakeMessage::getFrame)
                .toList();
    }

    private static List<Outcome> outcomes(CaptureFixture fixture) {
        List<Outcome> outcomes = new ArrayList<>();
        for (Record record : records(fixture)) {
            if (record.getBodyCase() == Record.BodyCase.VERDICT)
                outcomes.addAll(record.getVerdict().getOutcomes().getOutcomesList());
        }
        return outcomes;
    }

    private static void drainOutbound(CaptureFixture fixture) {
        Object written;
        while ((written = fixture.channel.readOutbound()) != null) ReferenceCountUtil.release(written);
    }

    private static List<Record> records(CaptureFixture fixture) {
        List<Record> records = new ArrayList<>();
        for (IntakeMessage message : fixture.uplinks.socket("a").of(IntakeMessage.KindCase.FRAME))
            records.addAll(message.getFrame().getRecordsList());
        return records;
    }

    private static List<byte[]> serverbound(CaptureFixture fixture) {
        List<byte[]> bytes = new ArrayList<>();
        for (Record record : records(fixture)) {
            if (record.getBodyCase() == Record.BodyCase.SERVERBOUND)
                bytes.add(record.getServerbound().toByteArray());
        }
        return bytes;
    }
}
