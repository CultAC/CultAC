package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.events.packets.listeners.ModProbeListener;
import ac.cult.cultac.manager.config.BaseConfigManager;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.modprobe.ModProbeCatalog;
import ac.cult.cultac.player.modprobe.ModProbeResult;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundContainerClose;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundRenameItem;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * The probe's bundle as a vanilla client answers it: AnvilScreen#slotChanged sets the name box, which keeps 50
 * characters, to the slot item's resolved name and its responder sends a rename_item.
 */
class ModProbeTest {
    private static final int SETTLE_TICKS = 45;
    private static final String FREECAM = "key.freecam.toggle";
    private static final String LITEMATICA = "litematica.hotkeys.category.generic";
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 TARGET = new Vec3(0.5, FLOOR_Y, 8.5);

    private final ModProbeListener listener = new ModProbeListener();
    private final ArrayDeque<List<CultWrite>> groups = new ArrayDeque<>();

    @Test
    void offByDefault() throws Exception {
        try (var f = new JavaTickFixture()) {
            assertNull(probe(f));
            assertEquals(ModProbeResult.UNKNOWN, f.player.modProbe.result());
        }
    }

    @Test
    void anObserveOnlyPlayerIsNotProbed() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "observeOnlySet", true);
            assertNull(probe(f));
            assertEquals(ModProbeResult.UNKNOWN, f.player.modProbe.result());
        }
    }

    @Test
    void aPlayerWhoNeverTurnsIsNotProbed() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            for (int tick = 0; tick < SETTLE_TICKS; tick++) {
                f.player.modProbe.looked(0, 0, false);
                f.tickEnd();
            }
            assertNull(sent(f));
        }
    }

    @Test
    void aRiderTurnedOnlyByItsVehicleIsNotProbed() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            for (int tick = 0; tick < SETTLE_TICKS; tick++) {
                f.player.modProbe.looked(tick, 0, true);
                f.tickEnd();
            }
            assertNull(sent(f));
        }
    }

    @Test
    void aLookTheServerSetIsNotATurn() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            for (int tick = 0; tick < SETTLE_TICKS; tick++) {
                f.player.modProbe.looked(0, 0, false);
                if (tick % 2 == 0) f.player.modProbe.lookSet(tick, 0);
                else f.player.modProbe.lookUnknown();
                f.player.modProbe.looked(tick, 0, false);
                f.tickEnd();
            }
            assertNull(sent(f));
        }
    }

    /** From 26.3 ServerboundAcceptTeleportationPacket carries the look the teleport gave, and no PosRot follows. */
    @Test
    void theLookA26_3TeleportGivesIsNoTurn() throws Exception {
        try (var f = new JavaTickFixture()) {
            teleportedTo(f, 90.0f, 30.0f);
            look(f, 90.0f, 30.0f);
            assertFalse(f.player.modProbe.turned());
        }
    }

    @Test
    void aTurnAfterA26_3TeleportIsATurn() throws Exception {
        try (var f = new JavaTickFixture()) {
            teleportedTo(f, 90.0f, 30.0f);
            look(f, 95.0f, 30.0f);
            assertTrue(f.player.modProbe.turned());
        }
    }

    /** A teleport answered without a rotation leaves the look the client then reports unknown. */
    @Test
    void theLookAfterATeleportAnsweredWithoutARotationIsNoTurn() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(START, Vec3.ZERO);
            look(f, 0.0f, 0.0f);
            f.tickEnd();
            f.player.getSetbackTeleportUtil()
                    .javaTeleports()
                    .addImmediatePlayerTeleport(TARGET, Vec3.ZERO, new RelativeFlag(0), -1, 0, 0, 0, 0);
            var pos = new ServerboundMovePlayer(TARGET.x, TARGET.y, TARGET.z, 0, 0, true, false, true, false);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, pos), f.player, pos);
            look(f, 90.0f, 30.0f);
            assertFalse(f.player.modProbe.turned());
        }
    }

    private static void teleportedTo(JavaTickFixture f, float yaw, float pitch) {
        f.place(START, Vec3.ZERO);
        look(f, 0.0f, 0.0f);
        f.tickEnd();
        f.teleport(f.player.sendTrailingTransaction(), TARGET, new RelativeFlag(0), 0.0f, 0.0f, yaw, pitch);
    }

    private static void look(JavaTickFixture f, float yaw, float pitch) {
        var rot = new ServerboundMovePlayer(0, 0, 0, yaw, pitch, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
    }

    @Test
    void aClientWithTwoCatalogModsReportsThem() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            answer(f, probe(f), client(Map.of(FREECAM, "Toggle Freecam", LITEMATICA, "Generic")));
            assertEquals(
                    new ModProbeResult(
                            ModProbeResult.State.ANSWERED, List.of("freecam Freecam", "litematica Litematica")),
                    f.player.modProbe.result());
        }
    }

    @Test
    void aVanillaClientAnswersWithNoMods() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            answer(f, probe(f), client(Map.of()));
            assertEquals(new ModProbeResult(ModProbeResult.State.ANSWERED, List.of()), f.player.modProbe.result());
        }
    }

    @Test
    void aLongTranslationIsAskedAgainOnItsOwn() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            String filling = "A translation long enough to fill the anvil's name box";
            var client = client(Map.of("key.meteor-client.open-gui", filling, FREECAM, "Toggle Freecam"));
            answer(f, probe(f), client);
            assertEquals(ModProbeResult.UNKNOWN, f.player.modProbe.result());
            answer(f, settled(f), client);
            assertEquals(
                    new ModProbeResult(
                            ModProbeResult.State.ANSWERED, List.of("freecam Freecam", "meteor-client Meteor Client")),
                    f.player.modProbe.result());
        }
    }

    @Test
    void aClientThatNeverAnswersStaysUnknown() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            assertTrue(probe(f) != null);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(ModProbeResult.UNKNOWN, f.player.modProbe.result());
            for (int tick = 0; tick < SETTLE_TICKS; tick++) f.tickEnd();
            assertNull(sent(f));
        }
    }

    @Test
    void aClientThatResolvesEveryKeyOrNoKeyIsUnreliable() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            answer(f, probe(f), key -> "x");
            assertEquals(ModProbeResult.UNRELIABLE, f.player.modProbe.result());
        }
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            answer(f, probe(f), key -> "");
            assertEquals(ModProbeResult.UNRELIABLE, f.player.modProbe.result());
        }
    }

    @Test
    void aRenameThatIsNoAnswerReachesTheServer() throws Exception {
        try (var f = new JavaTickFixture();
                var on = enabled()) {
            assertFalse(rename(f, "Excalibur"));
            assertTrue(probe(f) != null);
            assertFalse(rename(f, "Excalibur"));
        }
    }

    /** The probe's writes once the connection has settled, or null when none went out. */
    private List<CultWrite> probe(JavaTickFixture f) {
        f.fixture.channel.pipeline().addLast(new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) throws Exception {
                if (message instanceof CultConnection.WriteGroup group
                        && group.writes().get(0).packet() instanceof ClientboundOpenScreen) {
                    assertTrue(group.bundle());
                    groups.add(group.writes());
                    promise.addListener(done -> assertTrue(done.isSuccess(), String.valueOf(done.cause())));
                }
                super.write(context, message, promise);
            }
        });
        return settled(f);
    }

    /** The probe's writes after the client turns through enough ticks, or null when none went out. */
    private List<CultWrite> settled(JavaTickFixture f) {
        for (int tick = 0; tick < SETTLE_TICKS; tick++) {
            f.player.modProbe.looked(tick, 0, false);
            f.tickEnd();
        }
        return sent(f);
    }

    private List<CultWrite> sent(JavaTickFixture f) {
        f.fixture.channel.checkException();
        return groups.poll();
    }

    private void answer(JavaTickFixture f, List<CultWrite> writes, Function<String, String> translations) {
        var open = (ClientboundOpenScreen) writes.get(0).packet();
        assertEquals("minecraft:anvil", open.menuType());
        int last = writes.size() - 1;
        assertInstanceOf(ClientboundPing.class, writes.get(last).packet());
        // A send handler answering a write with its own transaction gets a pong ahead of this round's proof.
        for (CultWrite write : writes.subList(0, last)) assertTrue(write.silent());
        assertEquals(
                new ClientboundContainerClose(open.containerId()),
                writes.get(last - 1).packet());
        for (CultWrite write : writes.subList(1, last - 1)) {
            var slot = (InventoryPackets.Slot) write.packet();
            assertEquals(open.containerId(), slot.windowId());
            assertEquals(0, slot.slot());
            assertTrue(rename(f, shown(slot, translations)));
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private boolean rename(JavaTickFixture f, String name) {
        var packet = new ServerboundRenameItem(name);
        var event = f.event(ServerboundPackets.RENAME_ITEM, packet);
        listener.onRenameItem(event, f.player, packet);
        return event.isCancelled();
    }

    /** Component#getString of the slot item's custom name, as the name box keeps it. */
    private static String shown(InventoryPackets.Slot slot, Function<String, String> translations) {
        var name = (NbtValue.Compound) slot.item().components().encodedNbt("minecraft:custom_name");
        var text = new StringBuilder(((NbtValue.Text) name.values().get("text")).value());
        for (NbtValue part : ((NbtValue.Sequence) name.values().get("extra")).values()) {
            var fields = ((NbtValue.Compound) part).values();
            if (fields.containsKey("text")) text.append(((NbtValue.Text) fields.get("text")).value());
            else {
                assertEquals("", ((NbtValue.Text) fields.get("fallback")).value());
                text.append(translations.apply(((NbtValue.Text) fields.get("translate")).value()));
            }
        }
        return text.length() > 50 ? text.substring(0, 50) : text.toString();
    }

    private static Function<String, String> client(Map<String, String> mods) {
        return key -> key.equals(ModProbeCatalog.VANILLA_KEY) ? "Done" : mods.getOrDefault(key, "");
    }

    private static AutoCloseable enabled() throws ReflectiveOperationException {
        BaseConfigManager manager = CultAPI.INSTANCE.getConfigManager();
        Field field = BaseConfigManager.class.getDeclaredField("clientModProbe");
        field.setAccessible(true);
        field.setBoolean(manager, true);
        return () -> field.setBoolean(manager, false);
    }
}
