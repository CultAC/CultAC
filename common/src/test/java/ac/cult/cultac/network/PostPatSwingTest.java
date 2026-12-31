package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.post.PostCheck;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class PostPatSwingTest {
    private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    private static final String PAT = "patpat:pat_entity_c2s_packet";

    @Test
    void theSwingRightAfterAPatMessageIsAllowed() throws Exception {
        for (SwingKind kind : List.of(SwingKind.PUNCH, SwingKind.SWING)) {
            ClientVersion version = kind == SwingKind.PUNCH ? ClientVersion.V_26_3 : ClientVersion.V_1_21_11;
            assertEquals(0, flags(version, f -> {
                payload(f, PAT);
                swing(f, kind);
            }));
            assertEquals(1, flags(version, f -> swing(f, kind)));
            assertEquals(1, flags(version, f -> {
                payload(f, "other:message");
                swing(f, kind);
            }));
        }
    }

    @Test
    void onePatMessageAllowsOneSwingAndNoOtherAction() throws Exception {
        assertEquals(1, flags(ClientVersion.V_26_3, f -> {
            payload(f, PAT);
            swing(f, SwingKind.PUNCH);
            swing(f, SwingKind.PUNCH);
        }));
        assertEquals(1, flags(ClientVersion.V_26_3, f -> {
            payload(f, PAT);
            f.tickEnd();
            f.move(AT, true);
            swing(f, SwingKind.PUNCH);
        }));
        assertEquals(1, flags(ClientVersion.V_26_3, f -> {
            payload(f, PAT);
            swing(f, SwingKind.PUNCH);
            dispatch(f, f.event(ServerboundPackets.USE_ITEM, new ServerboundUseItem(Hand.MAIN_HAND, 1, 0, 0)));
        }));
    }

    private static void payload(JavaTickFixture f, String channel) {
        dispatch(f, f.event(ServerboundPackets.CUSTOM_PAYLOAD, new ServerboundCustomPayload(channel, new byte[16])));
    }

    private static void swing(JavaTickFixture f, SwingKind kind) {
        dispatch(f, f.event(ServerboundPackets.SWING, new ServerboundSwing(Hand.MAIN_HAND, kind)));
    }

    private static void dispatch(JavaTickFixture f, PacketReceiveEvent<?> event) {
        f.player.checkManager.dispatchReceiveHandlers(event);
    }

    /** Post's flags after a tick with {@code late} between its movement and its end. */
    private static double flags(ClientVersion version, Consumer<JavaTickFixture> late) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            PostCheck post = f.player.checkManager.getCheck(PostCheck.class);
            post.setEnabled(true);
            f.place(AT, Vec3.ZERO);
            f.tick(AT, true);
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
            f.move(AT, true);
            late.accept(f);
            f.tickEnd();
            for (int tick = 0; tick < 4; tick++) f.tick(AT, true);
            return post.violations;
        }
    }
}
