package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.type.AutoClickCheck;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundLogin;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Both mouse buttons held on a plant the client grows and breaks: Minecraft#startUseItem uses every fourth tick, and
 * Minecraft#continueAttack swings every tick. The plant breaks at once and leaves MultiPlayerGameMode#destroyBlockPos
 * on the block behind it, which MultiPlayerGameMode#continueDestroyBlock digs on without a START: a recorded 26.2
 * client swings five times in four ticks.
 */
class AutoclickerLimitDigWhilePlacingTest {
    private static final ClientVersion[] VERSIONS = {
        ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_2
    };
    private static final int TICKS = 480;
    private static final int GRASS_BLOCK = state("grass_block");
    private static final int SHORT_GRASS = state("short_grass");
    private static final BlockPos CROP = new BlockPos(0, JavaTickFixture.FLOOR_Y, 2);
    private static final BlockPos BEHIND = new BlockPos(1, JavaTickFixture.FLOOR_Y, 1);
    private static final BlockPos UNDERFOOT = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, 0);
    private static final BlockPos PLANT = BEHIND.relative(Direction.UP);
    private static final int TARGET = 77;
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    /** From the eyes over {@link #STANDING} to the middle of {@link #BEHIND}. */
    private static final float YAW = -45F;

    private static final float PITCH = (float) Math.toDegrees(Math.atan2(1.12, Math.sqrt(2)));

    private long lastTickEnd = System.currentTimeMillis();

    @Test
    void heldButtonsThatPlaceAndBreakAPlantAreNotAnAutoclicker() throws Exception {
        for (ClientVersion version : VERSIONS) {
            assertEquals(0, violations(version, PITCH, 1, true, false), version.toString());
        }
    }

    @Test
    void twoSwingsInEachTickOfTheDigStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            assertTrue(violations(version, PITCH, 2, true, false) > 0, version.toString());
        }
    }

    @Test
    void swingsAwayFromTheDugBlockStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            assertTrue(violations(version, -80F, 1, false, false) > 0, version.toString());
        }
    }

    @Test
    void attacksOverTheDugBlockStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            assertTrue(violations(version, PITCH, 1, false, true) > 0, version.toString());
        }
    }

    /** Thirty clicks a second at the dug block, one and two a tick by turns. */
    @Test
    void oneAndTwoSwingsByTurnsAtTheDugBlockStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = afterInstantBreak(version)) {
                for (int tick = 0; tick < TICKS; tick++) {
                    for (int click = 0; click <= tick % 2; click++) AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                    endTick(f);
                }
                assertTrue(violations(f) > 0, version.toString());
            }
        }
    }

    /**
     * Thirty clicks a second at plants, one and two a tick by turns: the second of a tick finds its plant broken and
     * misses, so that tick has one START.
     */
    @Test
    void oneAndTwoInstantBreakClicksByTurnsStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            for (boolean overDugBlock : new boolean[] {false, true}) {
                try (var f = overDugBlock ? afterInstantBreak(version) : fixture(version)) {
                    for (int tick = 0; tick < TICKS; tick++) {
                        f.player.compensatedWorld.updateBlock(PLANT, SHORT_GRASS);
                        f.dig(PlayerAction.START_DESTROY_BLOCK, PLANT, Direction.WEST);
                        for (int click = 0; click <= tick % 2; click++) AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                        endTick(f);
                    }
                    assertTrue(violations(f) > 0, version + " " + overDugBlock);
                }
            }
        }
    }

    /** Three uses in every second tick over the dug block, thirty a second. */
    @Test
    void threeUsesInATickOverTheDugBlockStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = afterInstantBreak(version)) {
                for (int tick = 0; tick < TICKS; tick++) {
                    for (int use = 0; tick % 2 == 0 && use < 3; use++) useAndSwing(f, BEHIND);
                    endTick(f);
                }
                assertTrue(violations(f) > 0, version.toString());
            }
        }
    }

    /** A crosshair on an entity ends the dig: every swing of an INTERACT's tick is a click's. */
    @Test
    void swingsInAnInteractsTickStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = afterInstantBreak(version)) {
                for (int tick = 0; tick < TICKS; tick++) {
                    if (tick % 2 == 0) useAndSwing(f, BEHIND);
                    interact(f);
                    AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                    endTick(f);
                }
                assertTrue(violations(f) > 0, version.toString());
            }
        }
    }

    /** A stab in every second tick and two uses in the others: MultiPlayerGameMode#piercingAttack digs nothing. */
    @Test
    void stabsOverTheDugBlockStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = afterInstantBreak(version)) {
                for (int tick = 0; tick < TICKS; tick++) {
                    if (tick % 2 == 0) {
                        f.dig(PlayerAction.STAB, BlockPos.ZERO, Direction.DOWN);
                        AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                    } else {
                        useAndSwing(f, BEHIND);
                        useAndSwing(f, BEHIND);
                    }
                    endTick(f);
                }
                assertTrue(violations(f) > 0, version.toString());
            }
        }
    }

    /** Minecraft#handleKeybinds attacks, uses and then digs on, so a swing ahead of a use is a click's. */
    @Test
    void swingsAheadOfAUseStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = afterInstantBreak(version)) {
                for (int tick = 0; tick < TICKS; tick++) {
                    if (tick % 2 == 0) useAndSwing(f, BEHIND);
                    AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                    if (tick % 2 == 1) interact(f);
                    endTick(f);
                }
                assertTrue(violations(f) > 0, version.toString());
            }
        }
    }

    /** The use ahead of which a click swings may pass and swing nothing itself. */
    @Test
    void swingsAheadOfAUseThatPassesStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = afterInstantBreak(version)) {
                var storage = f.player.getInventory().inventory.getInventoryStorage();
                for (int tick = 0; tick < TICKS; tick++) {
                    if (tick % 2 == 0) useAndSwing(f, BEHIND);
                    AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                    if (tick % 2 == 1) {
                        storage.setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:stick", 1));
                        f.useItemOn(BEHIND, Direction.UP);
                    }
                    endTick(f);
                }
                assertTrue(violations(f) > 0, version.toString());
            }
        }
    }

    /** Clicks behind a dig's swing are judged without the tick end that would settle it. */
    @Test
    void clicksOfATickThatNeverEndsStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = afterInstantBreak(version)) {
                AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                endTick(f);
                for (int click = 0; click < TICKS; click++) {
                    interact(f);
                    AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                }
                assertTrue(violations(f) > 0, version.toString());
            }
        }
    }

    /** Both buttons held where every tick has a new plant under the crosshair: a START and a swing each. */
    @Test
    void heldButtonsThatBreakAPlantInEveryTickAreNotAnAutoclicker() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = afterInstantBreak(version)) {
                for (int tick = 0; tick < TICKS; tick++) {
                    if (tick % 4 == 0) useAndSwing(f, BEHIND);
                    f.player.compensatedWorld.updateBlock(PLANT, SHORT_GRASS);
                    f.dig(PlayerAction.START_DESTROY_BLOCK, PLANT, Direction.WEST);
                    AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                    endTick(f);
                }
                assertEquals(0, violations(f), version.toString());
            }
        }
    }

    /** The swing of a STOP and those destroyDelay takes after it need no block to dig on; later ones are clicks. */
    @Test
    void onlyTheSwingsOfTheBreakDelayAreTheDigs() throws Exception {
        for (ClientVersion version : VERSIONS) {
            for (int period : new int[] {6, 40}) {
                try (var f = afterInstantBreak(version)) {
                    f.player.yRot = -80F;
                    for (int tick = 0; tick < TICKS; tick++) {
                        if (tick % 2 == 0) useAndSwing(f, CROP);
                        if (tick % period == 0) f.dig(PlayerAction.STOP_DESTROY_BLOCK, BEHIND, Direction.UP);
                        AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                        endTick(f);
                    }
                    assertEquals(period == 40, violations(f) > 0, version + " " + period);
                }
            }
        }
    }

    /** ClientPacketListener#handleLogin makes a new MultiPlayerGameMode, once the client has answered. */
    @Test
    void aLoginForgetsTheDugBlock() throws Exception {
        try (var f = afterInstantBreak(ClientVersion.V_26_2)) {
            var check = f.player.checkManager.getCheck(AutoclickerLimit.class);
            Field target = AutoClickCheck.class.getDeclaredField("destroyTarget");
            target.setAccessible(true);
            assertEquals(BEHIND, target.get(check));
            var login =
                    new ClientboundLogin(7, false, new PlayerSpawnInfo(0, "minecraft:overworld", GameMode.SURVIVAL));
            var event =
                    new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.LOGIN, login, false);
            new PacketPlayerRespawn().onLogin(event, f.player, login);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertNull(target.get(check));
        }
    }

    /** Clicks that break a block each, two in a tick. */
    @Test
    void twoInstantBreaksInATickStillCount() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var f = AutoclickerLimitHeldUseKeyRouteTest.fixture(ProtocolVersion.V1_21_11, version)) {
                for (int tick = 0; tick < TICKS; tick++) {
                    for (int click = 0; click < 2; click++) {
                        f.player.compensatedWorld.updateBlock(PLANT, SHORT_GRASS);
                        f.dig(PlayerAction.START_DESTROY_BLOCK, PLANT, Direction.WEST);
                        AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                    }
                    endTick(f);
                }
                assertTrue(f.player.checkManager.getCheck(AutoclickerLimit.class).violations > 0, version.toString());
            }
        }
    }

    /**
     * {@code swings} in every tick. {@code plants} has the client use every fourth tick and break a plant after each
     * use, where it uses every second tick without; {@code attacks} has it attack ahead of its swings.
     */
    private double violations(ClientVersion version, float pitch, int swings, boolean plants, boolean attacks)
            throws Exception {
        try (var f = AutoclickerLimitHeldUseKeyRouteTest.fixture(ProtocolVersion.V1_21_11, version)) {
            f.player.xRot = YAW;
            f.player.yRot = pitch;
            f.move(STANDING, true);
            f.addRemotePlayer(TARGET, STANDING.add(1.5, 0, 1.5), GameMode.SURVIVAL);
            var world = f.player.compensatedWorld;
            world.updateBlock(BEHIND, GRASS_BLOCK);
            f.dig(PlayerAction.START_DESTROY_BLOCK, BEHIND, Direction.UP);
            AutoclickerLimitHeldUseKeyRouteTest.swing(f);
            endTick(f);
            if (!plants) {
                world.updateBlock(PLANT, SHORT_GRASS);
                f.dig(PlayerAction.ABORT_DESTROY_BLOCK, BEHIND, Direction.WEST);
                f.dig(PlayerAction.START_DESTROY_BLOCK, PLANT, Direction.WEST);
                for (int tick = 0; tick < 5; tick++) endTick(f);
            }
            for (int tick = 0; tick < TICKS; tick++) {
                if (tick % (plants ? 4 : 2) == 0) {
                    useAndSwing(f, plants ? BEHIND : CROP);
                    if (plants) world.updateBlock(PLANT, SHORT_GRASS);
                } else if (plants && tick % 4 == 1) {
                    if (tick == 1) f.dig(PlayerAction.ABORT_DESTROY_BLOCK, BEHIND, Direction.WEST);
                    f.dig(PlayerAction.START_DESTROY_BLOCK, PLANT, Direction.WEST);
                }
                for (int swing = 0; swing < swings; swing++) {
                    if (attacks) attack(f);
                    AutoclickerLimitHeldUseKeyRouteTest.swing(f);
                }
                endTick(f);
            }
            return f.player.checkManager.getCheck(AutoclickerLimit.class).violations;
        }
    }

    private static void attack(JavaTickFixture f) {
        var packet = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = f.event(ServerboundPackets.INTERACT, packet);
        new PacketPlayerAttack().onInteract(event, f.player, packet);
        f.player.checkManager.getCheck(AutoclickerLimit.class).onInteract(event, f.player, packet);
    }

    private static void interact(JavaTickFixture f) {
        var packet = new ServerboundInteract(TARGET, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false);
        f.player
                .checkManager
                .getCheck(AutoclickerLimit.class)
                .onInteract(f.event(ServerboundPackets.INTERACT, packet), f.player, packet);
    }

    private static void useAndSwing(JavaTickFixture f, BlockPos on) throws Exception {
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
        f.useItemOn(on, Direction.UP);
        AutoclickerLimitHeldUseKeyRouteTest.swing(f);
    }

    /** A client that dug at {@link #BEHIND}, broke the plant over it and looks at the dug block. */
    /** The dig of a block that was let go goes on while the look is on it, and no other swing is one of it. */
    @Test
    void swingsAtTheBlockUnderfootAreNoDigOnceThePlayerLooksAway() throws Exception {
        try (var f = fixture(ClientVersion.V_26_2)) {
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDERFOOT, Direction.UP);
            f.dig(PlayerAction.ABORT_DESTROY_BLOCK, UNDERFOOT, Direction.UP);
            f.player.yRot = 90F;
            tenSwingsATick(f);
            assertEquals(0, violations(f), "looks at it");
            f.player.yRot = -90F;
            f.player.isInBed = true;
            tenSwingsATick(f);
            assertEquals(0, violations(f), "its look is not known");
            f.player.isInBed = false;
            tenSwingsATick(f);
            assertTrue(violations(f) > 0, "looks away");
        }
    }

    private void tenSwingsATick(JavaTickFixture f) throws Exception {
        for (int tick = 0; tick < 40; tick++) {
            endTick(f);
            for (int swing = 0; swing < 10; swing++) AutoclickerLimitHeldUseKeyRouteTest.swing(f);
        }
    }

    private JavaTickFixture afterInstantBreak(ClientVersion version) throws Exception {
        var f = fixture(version);
        var world = f.player.compensatedWorld;
        world.updateBlock(BEHIND, GRASS_BLOCK);
        f.dig(PlayerAction.START_DESTROY_BLOCK, BEHIND, Direction.UP);
        AutoclickerLimitHeldUseKeyRouteTest.swing(f);
        endTick(f);
        world.updateBlock(PLANT, SHORT_GRASS);
        f.dig(PlayerAction.ABORT_DESTROY_BLOCK, BEHIND, Direction.WEST);
        f.dig(PlayerAction.START_DESTROY_BLOCK, PLANT, Direction.WEST);
        for (int tick = 0; tick < 5; tick++) endTick(f);
        return f;
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        var f = AutoclickerLimitHeldUseKeyRouteTest.fixture(ProtocolVersion.V1_21_11, version);
        f.player.xRot = YAW;
        f.player.yRot = PITCH;
        f.move(STANDING, true);
        return f;
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(AutoclickerLimit.class).violations;
    }

    /** A client tick of 50 ms, whatever the time since the last one. */
    private void endTick(JavaTickFixture f) throws Exception {
        long now = System.currentTimeMillis();
        AutoclickerLimitStalledConnectionTest.shift(
                f.player, f.player.checkManager.getCheck(AutoclickerLimit.class), 50 - (now - lastTickEnd));
        lastTickEnd = now;
        JavaTickFixture.setField(CultPlayer.class, f.player, "playerClockAtLeast", System.nanoTime());
        f.resetTimerBalances();
        f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
