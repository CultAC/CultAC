package ac.cult.cultac.network;

import static ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap.item;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.InventoryStorage;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.lists.CorrectingPlayerInventoryStorage;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A recorded 26.2 elytra swap: a drop of the whole stack while hotbar slot 5 is selected, the selection of slot 4 first
 * thing in the next tick, then slot 5 again, a use and a glide start. Before 26.3 LocalPlayer#drop sends no slot of its
 * own, so the hotbar key of the drop's tick arrives after the drop.
 */
class UnsentSlotDropTest {
    private static final Vec3 FROM = new Vec3(0.5, FLOOR_Y + 6, 0.5);
    private static final Vec3 CARRIED = new Vec3(0.0, -0.07544406518948656, 0.25);
    private static final int ELYTRA_SLOT = 5;
    private static final int NEXT_SLOT = 4;
    private static final int APPLE_SLOT = 1;
    /** LivingEntity#getFrictionInfluencedSpeed on stone, times KeyboardInput's 0.98 forward impulse. */
    private static final double ACCEL = 0.98F * (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    /** LivingEntity#travelInAir's ground slowdown, 0.6F * 0.91F. */
    private static final double FRICTION = 0.54600006F;
    /** LocalPlayer#modifyInput's multiplier of a use. */
    private static final double USING = 0.2F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double GRAVITY = 0.08;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);

    private Vec3 at = FROM;
    private Vec3 velocity = CARRIED;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void anElytraDroppedInTheTickOfASlotKeyStillEquipsAndGlides(ClientVersion client) throws Exception {
        try (var f = falling(client)) {
            drop(f);
            fall(f);
            f.selectHotbarSlot(NEXT_SLOT);
            fall(f);
            swapFromElytraSlot(f);
            assertEquals(ItemTypes.ELYTRA, chest(f).getItem());
            assertTrue(held(f).is("minecraft:netherite_chestplate"));

            f.command(PlayerCommandAction.START_FLYING_WITH_ELYTRA);
            assertTrue(f.player.isGliding, "the glide start was refused");
            f.input(JUMP);
            glideTick(f);
            glideTick(f);
        }
    }

    /** From 26.3 MultiPlayerGameMode#dropItem sends the selected slot before the drop, so slot 5 was dropped. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aLaterClientDropsTheSlotTheServerKnows(ClientVersion client) throws Exception {
        try (var f = falling(client)) {
            drop(f);
            fall(f);
            f.selectHotbarSlot(NEXT_SLOT);
            fall(f);
            assertSwapRefused(f);
            f.input(JUMP);
            velocity = glide(velocity);
            f.move(at.add(velocity), false);
            f.tickEnd();
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "the glide start was not set back");
        }
    }

    /**
     * CorrectingPlayerInventoryStorage resends the server's slots some server ticks after the use. The client then holds
     * its chestplate again and nothing in slot 5, and glides on until the server's flags end it.
     */
    @Test
    void theServersSlotsReturnDuringTheGlide() throws Exception {
        try (var f = falling()) {
            var inventory = f.player.getInventory();
            var chestplate = item("minecraft:netherite_chestplate");
            var content = new ArrayList<SimItemStack>();
            for (int i = 0; i < inventory.inventory.getSlots().size(); i++) content.add(SimItemStack.EMPTY);
            content.set(inventory.inventory.menuSlotForStorage(Inventory.SLOT_CHESTPLATE), chestplate);
            content.set(
                    inventory.inventory.menuSlotForStorage(Inventory.HOTBAR_OFFSET + ELYTRA_SLOT),
                    item("minecraft:elytra"));
            var packet = new InventoryPackets.Content(0, 7, content, SimItemStack.EMPTY);
            @SuppressWarnings("unchecked")
            var type = (PacketType<InventoryPackets.Content>)
                    f.fixture.registrar.scanner().runtime().typeForRecord(InventoryPackets.Content.class);
            var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
            inventory.onContainerSetContent(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());

            drop(f);
            fall(f);
            f.selectHotbarSlot(NEXT_SLOT);
            fall(f);
            swapFromElytraSlot(f);
            f.command(PlayerCommandAction.START_FLYING_WITH_ELYTRA);
            f.input(JUMP);
            glideTick(f);

            var ticks = CultAPI.INSTANCE.getTickManager();
            int start = ticks.currentTick;
            int sent = f.player.lastTransactionSent.get();
            try {
                ticks.currentTick = start + 5;
                ((CorrectingPlayerInventoryStorage) storage(f)).tickServerView();
            } finally {
                ticks.currentTick = start;
            }
            assertTrue(f.player.lastTransactionSent.get() > sent, "nothing was resent");
            glideTick(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(chest(f).is("minecraft:netherite_chestplate"));
            assertTrue(held(f).isEmpty());
            glideTick(f);
            glideTick(f);
        }
    }

    /** MultiPlayerGameMode#tick sends a changed slot in the next tick, so without that packet slot 5 was dropped. */
    @Test
    void anElytraDroppedWithoutASlotChangeIsGone() throws Exception {
        try (var f = falling()) {
            drop(f);
            fall(f);
            fall(f);
            f.selectHotbarSlot(NEXT_SLOT);
            fall(f);
            assertSwapRefused(f);
        }
    }

    /** A slot the server writes after the drop holds what it wrote. */
    @Test
    void aSlotWrittenAfterTheDropHoldsWhatWasWritten() throws Exception {
        try (var f = falling()) {
            drop(f);
            fall(f);
            f.selectHotbarSlot(NEXT_SLOT);
            fall(f);
            storage(f).setItem(Inventory.HOTBAR_OFFSET + ELYTRA_SLOT, SimItemStack.EMPTY);
            assertSwapRefused(f);
        }
    }

    /** A second drop from the same slot empties it. */
    @Test
    void aSecondDropEmptiesTheSlot() throws Exception {
        try (var f = falling()) {
            drop(f);
            fall(f);
            f.selectHotbarSlot(NEXT_SLOT);
            fall(f);
            swapFromElytraSlot(f);
            drop(f);
            fall(f);
            fall(f);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            assertTrue(held(f).isEmpty());
            assertEquals(ItemTypes.ELYTRA, chest(f).getItem());
        }
    }

    /** The client still holds the stack of the slot it left, and LocalPlayer#modifyInput slows the walk of its use. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aUseOfTheKeptStackSlowsTheWalk(ClientVersion client) throws Exception {
        for (double input : new double[] {USING, 1.0, 0.6, 1.3}) {
            try (JavaTickFixture f = walkingWithAnApple(client)) {
                drop(f);
                walk(f, 1.0);
                f.selectHotbarSlot(NEXT_SLOT);
                walk(f, 1.0);
                f.selectHotbarSlot(APPLE_SLOT);
                f.useItem(Hand.MAIN_HAND, 0, 0);
                walk(f, USING);
                walk(f, USING);
                PredictionResult next = f.tick(step(input), true);
                String told = "input " + input + ": " + describe(next);
                if (input == USING) assertTrue(exact(next), told);
                else if (input == 1.0) {
                    double threshold = f.player.checkManager.getNoSlow().threshold();
                    assertTrue(next.getItemUseResult().desynced(threshold), told);
                } else assertFalse(next.getFlags().isEmpty(), told);
            }
        }
    }

    private JavaTickFixture walkingWithAnApple(ClientVersion client) throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.MODEL, client);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        storage(f).setItem(Inventory.HOTBAR_OFFSET + APPLE_SLOT, item("minecraft:golden_apple"));
        f.selectHotbarSlot(APPLE_SLOT);
        at = new Vec3(0.5, FLOOR_Y, 0.5);
        velocity = Vec3.ZERO;
        f.place(at, velocity);
        f.input(FORWARD);
        walk(f, 1.0);
        return f;
    }

    private void walk(JavaTickFixture f, double input) {
        PredictionResult walking = f.tick(step(input), true);
        assertTrue(exact(walking), "a walking tick: " + describe(walking));
    }

    private Vec3 step(double input) {
        Vec3 move = new Vec3(0, 0, velocity.z + ACCEL * input);
        velocity = new Vec3(0, 0, move.z * FRICTION);
        at = at.add(move);
        return at;
    }

    private void assertSwapRefused(JavaTickFixture f) {
        swapFromElytraSlot(f);
        assertTrue(chest(f).is("minecraft:netherite_chestplate"));
        assertTrue(held(f).isEmpty());
        f.command(PlayerCommandAction.START_FLYING_WITH_ELYTRA);
        assertFalse(f.player.isGliding);
    }

    private void glideTick(JavaTickFixture f) {
        velocity = glide(velocity);
        at = at.add(velocity);
        PredictionResult gliding = f.tick(at, false);
        assertTrue(exact(gliding), "a glide tick: " + describe(gliding));
    }

    private JavaTickFixture falling() throws Exception {
        return falling(ClientVersion.V_26_2);
    }

    private JavaTickFixture falling(ClientVersion client) throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.MODEL, client);
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.fixture.registrar.register(
                routes -> routes.registerSendListener(PacketListenerPriority.HIGH, new PacketSelfMetadataListener()));
        storage(f).setItem(Inventory.HOTBAR_OFFSET + ELYTRA_SLOT, item("minecraft:elytra"));
        storage(f).setItem(Inventory.SLOT_CHESTPLATE, item("minecraft:netherite_chestplate"));
        f.selectHotbarSlot(ELYTRA_SLOT);
        f.place(FROM, CARRIED);
        f.playerPosition(FROM, CARRIED, Set.of());
        f.pongThrough(f.player.sendTrailingTransaction());
        f.input(NONE);
        fall(f);
        return f;
    }

    private void fall(JavaTickFixture f) {
        at = at.add(velocity);
        PredictionResult falling = f.tick(at, false);
        assertTrue(exact(falling), "a falling tick: " + describe(falling));
        velocity = new Vec3(velocity.x * 0.91F, (velocity.y - GRAVITY) * 0.98F, velocity.z * 0.91F);
    }

    private void swapFromElytraSlot(JavaTickFixture f) {
        f.selectHotbarSlot(ELYTRA_SLOT);
        f.useItem(Hand.MAIN_HAND, 0, 0);
        fall(f);
    }

    private static void drop(JavaTickFixture f) {
        f.dig(PlayerAction.DROP_ALL_ITEMS, new BlockPos(0, 0, 0), Direction.DOWN);
        assertTrue(held(f).isEmpty());
    }

    private static InventoryStorage storage(JavaTickFixture f) {
        return f.player.getInventory().inventory.getInventoryStorage();
    }

    private static SimItemStack held(JavaTickFixture f) {
        return f.player.getInventory().getHeldItem();
    }

    private static SimItemStack chest(JavaTickFixture f) {
        return f.player.getInventory().getChestplate();
    }

    /** LivingEntity#updateFallFlyingMovement with yaw 0 and pitch 0: look (0, 0, 1), lift force 1. */
    private static Vec3 glide(Vec3 movement) {
        double moveHorLength = Math.sqrt(movement.x * movement.x + movement.z * movement.z);
        movement = movement.add(new Vec3(0, GRAVITY * (-1.0 + 0.75), 0));
        if (movement.y < 0.0) {
            double convert = movement.y * -0.1;
            movement = movement.add(new Vec3(0, convert, convert));
        }
        movement = movement.add(new Vec3(-movement.x * 0.1, 0, (moveHorLength - movement.z) * 0.1));
        return movement.multiply(0.99F, 0.98F, 0.99F);
    }
}
