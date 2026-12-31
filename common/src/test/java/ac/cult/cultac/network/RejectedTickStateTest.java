package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsE;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsR;
import ac.cult.cultac.checks.impl.combat.EntityHitboxes;
import ac.cult.cultac.checks.impl.combat.EntityReach;
import ac.cult.cultac.checks.impl.combat.MultiInteractB;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.checks.impl.elytra.ElytraB;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsT;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderM;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderO;
import ac.cult.cultac.checks.impl.scaffolding.MultiPlace;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.MenuType;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;

/**
 * After a stall the client's queued ticks arrive together, and the timer rejects the movement of one of them, or the
 * end of one that sent none. The client ran that tick, so what it sent then belongs to it and the next tick is a new
 * one: LocalPlayer#sendPosition has started its position reminder again, and Minecraft#tick handles the keys afresh.
 */
class RejectedTickStateTest {
    private static final int TARGET = 200;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRejectedPositionStartsTheReminderAgain(ClientVersion version) throws Exception {
        try (Client c = new Client(version, BadPacketsE.class)) {
            for (int tick = 0; tick < 14; tick++) c.lookTick();
            c.rejected(() -> c.move(true));
            c.tickEnd();
            for (int tick = 0; tick < 12; tick++) c.lookTick();
            assertEquals(0, c.violations(BadPacketsE.class));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void twentyLooksInARowFlagWithRejectedOnesAmongThem(ClientVersion version) throws Exception {
        for (int rejected = 0; rejected <= 3; rejected++) {
            try (Client c = new Client(version, BadPacketsE.class)) {
                for (int tick = 0; tick < 19; tick++) {
                    if (tick < rejected * 5 && tick % 5 == 0) {
                        c.rejected(() -> c.move(false));
                        c.tickEnd();
                        c.acceptCorrection();
                    }
                    c.lookTick();
                }
                assertEquals(0, c.violations(BadPacketsE.class));
                c.lookTick();
                assertEquals(1, c.violations(BadPacketsE.class), rejected + " rejected");
            }
        }
    }

    /** The client sent its reminder a second ago; a tick lost to a slow frame has the next one arrive after the ping. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRejectedPositionIsNoStarvation(ClientVersion version) throws Exception {
        for (Sent sent : Sent.values()) {
            try (Client c = new Client(version, BadPacketsR.class)) {
                c.window();
                for (int tick = 0; tick < 19; tick++) c.tickEnd();
                switch (sent) {
                    case POSITION -> c.rejected(() -> c.move(true));
                    case LOOK -> c.rejected(() -> c.move(false));
                    case TICK_END -> c.rejected(c::tickEnd);
                    case NOTHING -> {}
                }
                c.tickEnd();
                for (int tick = 0; tick < 19; tick++) c.tickEnd();
                c.window();
                assertEquals(sent == Sent.POSITION ? 0 : 1, c.violations(BadPacketsR.class), "rejected: " + sent);
            }
        }
    }

    private enum Sent {
        POSITION,
        LOOK,
        TICK_END,
        NOTHING
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aClickInAnInventoryOpenedInARejectedTickIsNotInTheCloseTick(ClientVersion version) throws Exception {
        try (Client c = new Client(version, PacketOrderO.class)) {
            c.close(0);
            c.rejected(c::tickEnd);
            c.click();
            assertEquals(0, c.violations(PacketOrderO.class));
        }
        try (Client c = new Client(version, PacketOrderO.class)) {
            c.close(0);
            c.rejected(() -> c.move(true));
            c.click();
            assertEquals(1, c.violations(PacketOrderO.class));
        }
        try (Client c = new Client(version, PacketOrderO.class)) {
            c.close(0);
            c.rejected(c::tickEnd);
            c.close(0);
            c.click();
            assertEquals(1, c.violations(PacketOrderO.class));
        }
    }

    /** LocalPlayer#aiStep starts a glide on a jump press; the next tick may release the key. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aJumpReleasedAfterTheRejectedTickOfAGlideStartWasHeldInIt(ClientVersion version) throws Exception {
        for (boolean held : new boolean[] {true, false}) {
            try (Client c = new Client(version, ElytraB.class)) {
                c.glide();
                if (held) c.f.input(JUMP);
                c.rejectedTick(() -> c.move(true));
                c.f.input(NONE);
                c.move(true);
                assertEquals(held ? 0 : 1, c.violations(ElytraB.class), "jump held: " + held);
            }
        }
    }

    /** LocalPlayer#aiStep starts a glide when jump is pressed and the tick before, rejected or not, had it released. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aJumpReleasedInARejectedTickMayStartAGlideInTheNext(ClientVersion version) throws Exception {
        for (boolean movement : new boolean[] {true, false}) {
            assertEquals(0, glideAfterARejectedTick(version, JUMP, NONE, movement), "movement: " + movement);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aJumpHeldInARejectedTickMayNotStartAGlideInTheNext(ClientVersion version) throws Exception {
        for (boolean movement : new boolean[] {true, false}) {
            assertEquals(1, glideAfterARejectedTick(version, JUMP, JUMP, movement), "movement: " + movement);
            assertEquals(1, glideAfterARejectedTick(version, NONE, JUMP, movement), "movement: " + movement);
        }
    }

    /** ElytraB's violations for a glide started after an accepted tick and a rejected one with the given keys. */
    private static double glideAfterARejectedTick(
            ClientVersion version, ServerboundPlayerInput accepted, ServerboundPlayerInput rejected, boolean movement)
            throws Exception {
        try (Client c = new Client(version, ElytraB.class)) {
            c.f.input(accepted);
            c.move(true);
            c.tickEnd();
            c.f.input(rejected);
            if (movement) c.rejectedTick(() -> c.move(true));
            else c.rejected(c::tickEnd);
            c.glide();
            c.f.input(JUMP);
            c.move(true);
            c.tickEnd();
            return c.violations(ElytraB.class);
        }
    }

    /**
     * The first press of a double-tap arms Player#jumpTriggerTime in the tick the timer rejects, and the second starts
     * flight on the ground with LocalPlayer#jumpFromGround.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aPressInARejectedTickArmsTheFlightToggle(ClientVersion version) throws Exception {
        assertEquals(0, takeoffAfterARejectedTick(version, JUMP, 0));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aTakeoffJumpWithoutAnArmedToggleFlagsAfterRejectedTicks(ClientVersion version) throws Exception {
        assertTrue(takeoffAfterARejectedTick(version, NONE, 0) > 0, "no press");
        assertTrue(takeoffAfterARejectedTick(version, JUMP, 7) > 0, "the press ran out");
    }

    /**
     * AntiKB's violations for a grounded flight start with its jump under a knockback, after a rejected tick with the
     * given keys and {@code more} rejected ticks.
     */
    private static double takeoffAfterARejectedTick(ClientVersion version, ServerboundPlayerInput keys, int more)
            throws Exception {
        try (Client c = new Client(version, BadPacketsE.class)) {
            JavaTickFixture f = c.f;
            var knockback = f.player.checkManager.getKnockbackHandler();
            knockback.setEnabled(true);
            CreativeFlightTest.grantFlight(f, false);
            f.tick(Client.AT, true);
            f.input(keys);
            c.rejectedTick(() -> f.move(Client.AT.add(0, 0.42F, 0), false));
            c.acceptCorrection();
            f.input(NONE);
            for (int tick = 0; tick < more; tick++) {
                c.rejectedTick(() -> {});
                c.acceptCorrection();
            }
            f.tick(Client.AT, true);

            f.pongThrough(f.velocity(new Vec3(0.2, -0.08, -0.35)));
            f.abilities(true);
            f.input(JUMP);
            f.tick(Client.AT.add(0.2, 0.42F + 0.05F * 3.0F, -0.35), false);
            return knockback.violations;
        }
    }

    /** LocalPlayer#aiStep stops flight on landing, so an armed press in the next tick starts it anew with its jump. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLandingInARejectedTickEndsTheFlight(ClientVersion version) throws Exception {
        try (Client c = new Client(version, BadPacketsE.class)) {
            JavaTickFixture f = c.f;
            var knockback = f.player.checkManager.getKnockbackHandler();
            knockback.setEnabled(true);
            flyAndLandInRejectedTicks(c);

            f.pongThrough(f.velocity(new Vec3(0.2, -0.08, -0.35)));
            f.abilities(true);
            f.input(JUMP);
            f.tick(Client.AT.add(0.2, 0.42F + 0.05F * 3.0F, -0.35), false);
            assertEquals(0, knockback.violations);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void flyingOnAfterALandingInARejectedTickFlags(ClientVersion version) throws Exception {
        try (Client c = new Client(version, BadPacketsE.class)) {
            JavaTickFixture f = c.f;
            flyAndLandInRejectedTicks(c);

            f.tick(Client.AT, true);
            f.input(JUMP);
            var rise = f.tick(Client.AT.add(0, 0.05F * 3.0F, 0), false);
            assertFalse(rise.isExempt(), "the rise was not judged");
            assertFalse(rise.getFlags().isEmpty(), "the rise was accepted");
        }
    }

    /** Flight the server grants on the ground ends in the next tick, which sends its stop and no movement. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLandingWithoutAMovementEndsTheFlightAtItsRejectedTickEnd(ClientVersion version) throws Exception {
        try (Client c = new Client(version, BadPacketsE.class)) {
            JavaTickFixture f = c.f;
            var knockback = f.player.checkManager.getKnockbackHandler();
            knockback.setEnabled(true);
            CreativeFlightTest.grantFlight(f, false);
            for (int tick = 0; tick < 3; tick++) f.tick(Client.AT, true);
            f.input(JUMP);
            c.rejectedTick(() -> f.move(Client.AT.add(0, 0.42F, 0), false));
            c.acceptCorrection();
            f.input(NONE);
            CreativeFlightTest.grantFlight(f, true);
            f.abilities(false);
            c.rejectedTick(() -> {});

            f.pongThrough(f.velocity(new Vec3(0.2, -0.08, -0.35)));
            f.abilities(true);
            f.input(JUMP);
            f.tick(Client.AT.add(0.2, 0.42F + 0.05F * 3.0F, -0.35), false);
            assertEquals(0, knockback.violations);
        }
    }

    /** A timer that accepted the tick's movement has counted the tick and accepts its end. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aLandingWhoseMovementWasAcceptedEndsTheFlightInItsTick(ClientVersion version) throws Exception {
        try (Client c = new Client(version, BadPacketsE.class)) {
            JavaTickFixture f = c.f;
            CreativeFlightTest.grantFlight(f, true);
            TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
            DumbTimer dumb = f.player.checkManager.getListener(DumbTimer.class);
            timer.setEnabled(true);
            f.resetTimerBalances();
            f.abilities(false);
            assertFalse(f.move(Client.AT, true).isCancelled(), "the movement was rejected");
            int ticks = f.player.packetStateData.acceptedClientTick;
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
            JavaTickFixture.setField(DumbTimer.class, dumb, "limitAbuseOverPing", 1_000_000_000L);
            JavaTickFixture.setField(DumbTimer.class, dumb, "balance", (double) System.nanoTime());
            c.tickEnd();
            assertEquals(ticks + 1, f.player.packetStateData.acceptedClientTick, "the tick end was rejected");
            assertFalse(f.player.isFlying, "the landing did not end the flight");
        }
    }

    /**
     * A double-tap from the ground, a further press in flight and the landing, all rejected, and the correction back
     * onto the ground.
     */
    private static void flyAndLandInRejectedTicks(Client c) throws Exception {
        JavaTickFixture f = c.f;
        CreativeFlightTest.grantFlight(f, false);
        for (int tick = 0; tick < 3; tick++) f.tick(Client.AT, true);
        f.input(JUMP);
        c.rejectedTick(() -> f.move(Client.AT.add(0, 0.42F, 0), false));
        f.input(NONE);
        c.rejectedTick(() -> f.move(Client.AT.add(0, 0.75, 0), false));
        f.abilities(true);
        f.input(JUMP);
        c.rejectedTick(() -> f.move(Client.AT.add(0, 1.2, 0), false));
        f.input(NONE);
        c.rejectedTick(() -> f.move(Client.AT.add(0, 1.4, 0), false));
        f.input(JUMP);
        c.rejectedTick(() -> f.move(Client.AT.add(0, 0.9, 0), false));
        f.input(NONE);
        c.rejectedTick(() -> f.move(Client.AT.add(0, 0.4, 0), false));
        f.abilities(false);
        c.rejectedTick(() -> f.move(Client.AT, true));
        c.acceptCorrection();
        assertEquals(Client.AT, new Vec3(f.player.x, f.player.y, f.player.z));
    }

    /** A client that stands still sends one action in each of two ticks after a rejected one. */
    @ParameterizedTest
    @MethodSource("pairs")
    void actionsInTheTwoTicksAfterARejectedMovementAreNotInOneTick(Pair pair, ClientVersion version) throws Exception {
        try (Client c = pair.client(version)) {
            c.rejectedTick(() -> c.move(true));
            pair.first.act(c);
            c.tickEnd();
            pair.second.act(c);
            c.tickEnd();
            assertEquals(0, c.violations(pair.check));
        }
    }

    @ParameterizedTest
    @MethodSource("pairs")
    void actionsInOneTickAfterARejectedMovementFlag(Pair pair, ClientVersion version) throws Exception {
        try (Client c = pair.client(version)) {
            c.rejectedTick(() -> c.move(true));
            pair.first.act(c);
            pair.second.act(c);
            c.tickEnd();
            assertEquals(1, c.violations(pair.check));
        }
    }

    /** Timer flags the tick end it rejects, and DumbTimer's correction withholds what follows. */
    @ParameterizedTest
    @MethodSource("pairs")
    void aRejectedTickEndBetweenTwoActionsIsFlaggedItself(Pair pair, ClientVersion version) throws Exception {
        try (Client c = pair.client(version)) {
            pair.first.act(c);
            double before = c.violations(TimerCheck.class);
            c.rejectedTick(() -> {});
            pair.second.act(c);
            assertEquals(before + 1, c.violations(TimerCheck.class));
        }
        try (Client c = pair.client(version)) {
            pair.first.act(c);
            c.rejected(c::tickEnd);
            assertTrue(pair.second.act(c), pair + " was not withheld");
        }
    }

    /** A screen opened after the rejected tick, so the next tick's first slot is one picked before it opened. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void theFirstSlotAfterARejectedTickMayPredateTheScreen(ClientVersion version) throws Exception {
        for (boolean slot : new boolean[] {false, true}) {
            try (Client c = new Client(version, MultiActionsT.class)) {
                if (slot) c.carry(3);
                c.f.input(JUMP);
                c.rejectedTick(() -> c.move(true));
                c.openScreen();
                c.carry(6);
                assertEquals(0, c.violations(MultiActionsT.class), "slot in the rejected tick: " + slot);
                c.carry(7);
                assertEquals(1, c.violations(MultiActionsT.class), "slot in the rejected tick: " + slot);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSlotAfterARejectedTickWithTheScreenOpenFlags(ClientVersion version) throws Exception {
        for (boolean movement : new boolean[] {true, false}) {
            try (Client c = new Client(version, MultiActionsT.class)) {
                c.openScreen();
                c.f.input(JUMP);
                c.rejectedTick(movement ? () -> c.move(true) : () -> {});
                c.carry(6);
                assertEquals(1, c.violations(MultiActionsT.class), "movement: " + movement);
            }
        }
    }

    private static Stream<Arguments> pairs() {
        return Stream.of(Pair.values())
                .flatMap(pair -> Stream.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3)
                        .map(version -> Arguments.of(pair, version)));
    }

    /** Whether the action was dropped. */
    private interface Action {
        boolean act(Client c);
    }

    /** Two actions Minecraft#handleKeybinds sends in no single tick, and the check that says so. */
    private enum Pair {
        INTERACT(MultiInteractB.class, c -> c.interactAt(1.0), c -> c.interactAt(1.1)),
        PLACE(MultiPlace.class, c -> c.place(2), c -> c.place(-2)),
        USE(PacketOrderM.class, Client::use, c -> c.interactAt(1.0));

        final Class<? extends Check> check;
        final Action first;
        final Action second;

        Pair(Class<? extends Check> check, Action first, Action second) {
            this.check = check;
            this.first = first;
            this.second = second;
        }

        Client client(ClientVersion version) throws Exception {
            Client c = new Client(version, check);
            c.f.addRemotePlayer(TARGET, new Vec3(0.5, JavaTickFixture.FLOOR_Y, 2.5), GameMode.SURVIVAL);
            for (int x : new int[] {2, -2})
                c.f.player.compensatedWorld.updateBlock(
                        new BlockPos(x, JavaTickFixture.FLOOR_Y, 0), BlockIds.STONE.defaultState());
            c.f
                    .player
                    .getInventory()
                    .inventory
                    .getInventoryStorage()
                    .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:stone", 16));
            c.f.player.getInventory().selectHotbarSlot(0);
            c.f.pongThrough(c.f.player.lastTransactionSent.get());
            return c;
        }
    }

    /** Minecraft#tick picks once, so an attack is judged by the look its own tick sent and not by later ones. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void anAttackIsJudgedByTheLookOfItsOwnRejectedTick(ClientVersion version) throws Exception {
        for (boolean aimed : new boolean[] {true, false}) {
            try (Client c = new Client(version, PlayerReach.class)) {
                c.f.player.checkManager.getCheck(PlayerHitboxes.class).setEnabled(true);
                c.f.addRemotePlayer(TARGET, new Vec3(0.5, JavaTickFixture.FLOOR_Y, 2.5), GameMode.SURVIVAL);
                c.f.pongThrough(c.f.player.lastTransactionSent.get());
                c.yaw = aimed ? -1 : 89;
                c.lookTick();
                c.attack(TARGET);
                c.rejectedTick(() -> c.move(false));
                c.yaw = 89;
                c.rejectedTick(() -> c.move(false));
                c.lookTick();
                assertEquals(aimed ? 0 : 1, c.violations(PlayerHitboxes.class), "aimed: " + aimed);
            }
        }
    }

    /** A look sent in a later tick is not the one the attack was picked with. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void anAttackLookingAwayFlagsWhenItsTickIsRejected(ClientVersion version) throws Exception {
        for (boolean player : new boolean[] {true, false}) {
            for (boolean movement : new boolean[] {true, false}) {
                try (Client c = target(version, player, 2.5)) {
                    Class<? extends Check> hitboxes = player ? PlayerHitboxes.class : EntityHitboxes.class;
                    c.yaw = 89;
                    c.lookTick();
                    c.lookTick();
                    c.attack(TARGET);
                    if (movement) c.rejectedTick(() -> c.move(false));
                    else c.rejected(c::tickEnd);
                    String when = "player: " + player + ", movement: " + movement;
                    assertEquals(1, c.violations(hitboxes), when);
                    c.acceptCorrection();
                    c.yaw = -1;
                    c.lookTick();
                    c.lookTick();
                    assertEquals(1, c.violations(hitboxes), when);
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void anAttackBeyondReachFlagsWhenItsTickIsRejected(ClientVersion version) throws Exception {
        for (boolean player : new boolean[] {true, false}) {
            try (Client c = target(version, player, 6.5)) {
                Class<? extends Check> reach = player ? PlayerReach.class : EntityReach.class;
                c.yaw = -1;
                c.lookTick();
                for (int attack = 1; attack <= 3; attack++) {
                    c.attack(TARGET);
                    c.rejected(c::tickEnd);
                    assertEquals(attack, c.violations(reach), "player: " + player);
                    c.acceptCorrection();
                }
                c.lookTick();
                assertEquals(3, c.violations(reach), "player: " + player);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void rejectedTickEndsLeaveAttacksInTheirTicksCount(ClientVersion version) throws Exception {
        try (Client c = target(version, true, 2.5)) {
            c.yaw = -1;
            c.lookTick();
            for (int attack = 0; attack <= ReachCheck.ATTACKS_PER_TICK; attack++) {
                assertEquals(attack == ReachCheck.ATTACKS_PER_TICK, c.attack(TARGET), "attack " + attack);
                c.rejected(c::tickEnd);
                c.acceptCorrection();
            }
            c.lookTick();
            assertFalse(c.attack(TARGET));
            assertEquals(0, c.violations(PlayerReach.class));
        }
    }

    /** ClientLevel#tickEntities stepped the target in the rejected tick too: each hit is just inside what it shows. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aHitOnAMovingTargetAfterARejectedTickDoesNotFlag(ClientVersion version) throws Exception {
        for (boolean approaching : new boolean[] {true, false}) {
            for (int later = 0; later < 6; later++) {
                double inside = insideBy(version, approaching, later, 0.01);
                String when = "approaching: " + approaching + ", ticks later: " + later;
                assertEquals(0, hitAfter(version, approaching, 0, later, inside), when + ", accepted");
                assertEquals(0, hitAfter(version, approaching, 1, later, inside), when);
            }
        }
    }

    /** Two rejected ticks, with 19 or 20 accepted ones between them, against as many accepted ones. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSecondRejectedTickStepsATargetTwentyTicksLater(ClientVersion version) throws Exception {
        for (int between : new int[] {19, 20}) {
            Vec3[] at = new Vec3[2];
            for (int run = 0; run < 2; run++) {
                try (Client c = moving(version, false, 0)) {
                    for (int end = 0; end < 2; end++) {
                        if (run == 0) c.tickEnd();
                        else c.rejectedTick(() -> {});
                        if (end == 0) follow(c, false, between);
                        c.sprintTarget(false);
                    }
                    at[run] = c.f.player.compensatedEntities.getEntity(TARGET).clientPhysicalPosition;
                }
            }
            assertEquals(between == 20, at[0].equals(at[1]), between + " between: " + at[0] + " and " + at[1]);
        }
    }

    /** A sync over 64 blocks snaps a vehicle between two ticks, and Entity#rideTick seats its rider in the next one. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiderOfAnotherVehicleTakesItsSeatInARejectedTick(ClientVersion version) throws Exception {
        double[] seat = new double[2];
        for (int run = 0; run < 2; run++) {
            try (Client c = target(version, true, 2.5)) {
                var entities = c.f.player.compensatedEntities;
                c.f.player.compensatedWorld.ensureValidationChunkLoaded(4, 0);
                c.f.addEntity(TARGET + 1, "minecraft:minecart", new Vec3(70.5, JavaTickFixture.FLOOR_Y, 2.5));
                c.f.setPassengers(TARGET + 1, List.of(TARGET));
                c.f.pongThrough(c.f.player.lastTransactionSent.get());
                c.lookTick();
                double before = entities.currentMovementBox(entities.getEntity(TARGET)).minX;

                var sync = new ClientboundEntityPositionSync(
                        TARGET + 1, new PositionPath.Linear(new Vec3d(0.5, JavaTickFixture.FLOOR_Y, 2.5)), 0, 0, false);
                var event = new PacketSendEvent<>(
                        c.f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
                c.f.player.packetEntityReplication.onEntityPositionSync(event, c.f.player, sync);
                event.tasksAfter().forEach(Runnable::run);
                c.f.pongThrough(c.f.player.lastTransactionSent.get());
                assertEquals(before, entities.currentMovementBox(entities.getEntity(TARGET)).minX, 1.0E-9);
                if (run == 0) c.tickEnd();
                else c.rejectedTick(() -> {});
                seat[run] = entities.currentMovementBox(entities.getEntity(TARGET)).minX - before;
            }
        }
        assertEquals(-70, seat[0], 1.0E-6, "accepted");
        assertEquals(-70, seat[1], 1.0E-6, "rejected");
    }

    /** Several tick ends at once, and a hit on a target that approaches from beyond reach. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void rejectedTickEndsSentAtOnceBringATargetNoCloser(ClientVersion version) throws Exception {
        double beyond = insideBy(version, true, 0, -0.1);
        for (int rejected : new int[] {2, 3, 5}) {
            assertEquals(1, hitAfter(version, true, rejected, 0, beyond), rejected + " rejected");
        }
    }

    /** Where a target starts so that a client whose one more tick was accepted hits it {@code by} blocks inside. */
    private static double insideBy(ClientVersion version, boolean approaching, int later, double by) throws Exception {
        try (Client c = moving(version, approaching, 0)) {
            c.tickEnd();
            Vec3 at = follow(c, approaching, later);
            // The near side lies 3 blocks from the eye, or the look along Z at x 0.5 meets the side it leads with.
            return approaching ? 3.8 - by - at.z : 0.2 + by - at.x;
        }
    }

    /** The reach checks' violations for a hit {@code later} ticks after {@code rejected} ticks, or an accepted one. */
    private static double hitAfter(
            ClientVersion version, boolean approaching, int rejected, int later, double shift) throws Exception {
        try (Client c = moving(version, approaching, shift)) {
            if (rejected == 0) c.tickEnd();
            for (int tick = 0; tick < rejected; tick++) c.rejectedTick(() -> {});
            follow(c, approaching, later);
            c.attack(TARGET);
            c.tickEnd();
            return c.violations(PlayerReach.class) + c.violations(PlayerHitboxes.class);
        }
    }

    /** A player sprinting toward the client or past it for eight ticks, and the server's next move of it. */
    private static Client moving(ClientVersion version, boolean approaching, double shift) throws Exception {
        Client c = new Client(version, PlayerReach.class);
        c.f.player.checkManager.getCheck(PlayerHitboxes.class).setEnabled(true);
        c.yaw = -1;
        c.lookTick();
        c.yaw = -1;
        c.lookTick();
        Vec3 spawn = approaching
                ? new Vec3(0.5, JavaTickFixture.FLOOR_Y, 6 + shift)
                : new Vec3(-2.5 + shift, JavaTickFixture.FLOOR_Y, 2.5);
        c.f.player.packetEntityReplication.addEntity(TARGET, EntityTypeIds.PLAYER, spawn, 0, 0, 0, -1);
        c.f.pongThrough(c.f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 8; tick++) {
            c.sprintTarget(approaching);
            c.tickEnd();
        }
        c.sprintTarget(approaching);
        return c;
    }

    /** The target moves on for {@code ticks} ticks; its position in the client when the next one's keys are read. */
    private static Vec3 follow(Client c, boolean approaching, int ticks) throws Exception {
        for (int tick = 0; tick < ticks; tick++) {
            c.sprintTarget(approaching);
            c.tickEnd();
        }
        return c.f.player.compensatedEntities.getEntity(TARGET).clientPhysicalPosition;
    }

    private static Client target(ClientVersion version, boolean player, double z) throws Exception {
        Client c = new Client(version, player ? PlayerReach.class : EntityReach.class);
        Class<? extends Check> hitboxes = player ? PlayerHitboxes.class : EntityHitboxes.class;
        c.f.player.checkManager.getCheck(hitboxes).setEnabled(true);
        Vec3 at = new Vec3(0.5, JavaTickFixture.FLOOR_Y, z);
        if (player) c.f.addRemotePlayer(TARGET, at, GameMode.SURVIVAL);
        else c.f.addEntity(TARGET, "minecraft:zombie", at);
        c.f.pongThrough(c.f.player.lastTransactionSent.get());
        return c;
    }

    private static final class Client implements AutoCloseable {
        private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);

        final JavaTickFixture f;
        private float yaw;
        private int sequence;

        Client(ClientVersion version, Class<? extends Check> type) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            f.player.setExperimentalChecks(true);
            f.player.checkManager.getCheck(type).setEnabled(true);
            f.fixture.registrar.register(routes -> {
                var checks = new CheckManagerListener();
                checks.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
                routes.registerReceiveListener(PacketListenerPriority.LOW, checks);
            });
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(AT, Vec3.ZERO));
            f.place(AT, Vec3.ZERO);
            move(true);
            tickEnd();
            f.pongThrough(Math.max(1, f.player.lastTransactionSent.get()));
        }

        void glide() {
            var packet =
                    new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_FLYING_WITH_ELYTRA, 0);
            CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.PLAYER_COMMAND, packet), f.player);
        }

        void sprintTarget(boolean approaching) {
            short step = (short) (0.28 * 4096);
            var delta = approaching
                    ? new EntityDelta.Linear((short) 0, (short) 0, (short) -step)
                    : new EntityDelta.Linear(step, (short) 0, (short) 0);
            var packet = new ClientboundMoveEntity(TARGET, delta, 0, 0, true, true, false);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
            f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        /** Whether the attack was dropped. */
        boolean attack(int target) {
            var packet =
                    new ServerboundInteract(target, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            var event = f.event(ServerboundPackets.INTERACT, packet);
            CheckManagerListener.receiveGeneric(event, f.player);
            return event.isCancelled();
        }

        boolean interactAt(double y) {
            var packet = new ServerboundInteract(
                    TARGET, InteractAction.INTERACT_AT, Hand.MAIN_HAND, Optional.of(new Vec3d(0, y, 0)), false);
            var event = f.event(ServerboundPackets.INTERACT, packet);
            CheckManagerListener.receiveGeneric(event, f.player);
            return event.isCancelled();
        }

        boolean place(int x) {
            var packet = new ServerboundUseItemOn(
                    Hand.MAIN_HAND,
                    new BlockPos(x, JavaTickFixture.FLOOR_Y, 0),
                    x > 0 ? Direction.WEST : Direction.EAST,
                    new Vec3d(x > 0 ? 0 : 1, 0.5, 0.5),
                    false,
                    false,
                    ++sequence);
            var event = f.event(ServerboundPackets.USE_ITEM_ON, packet);
            f.listener.onUseItemOn(event, f.player, packet);
            return event.isCancelled();
        }

        boolean use() {
            var packet = new ServerboundUseItem(Hand.MAIN_HAND, ++sequence, yaw, 0);
            var event = f.event(ServerboundPackets.USE_ITEM, packet);
            f.listener.onUseItem(event, f.player, packet);
            return event.isCancelled();
        }

        void carry(int slot) {
            var packet = new ServerboundSetCarriedItem(slot);
            var event = f.event(ServerboundPackets.SET_CARRIED_ITEM, packet);
            f.player.checkManager.dispatchEarlyReceive(event);
            CheckManagerListener.receiveGeneric(event, f.player);
        }

        /** open_screen, answered before the client's next tick. */
        void openScreen() {
            var screen = new ClientboundMountScreenOpen(26, 0, TARGET);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOUNT_SCREEN_OPEN, screen, false);
            f.player.openWindow.onServerWindow(event, 26, MenuType.UNKNOWN);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        void lookTick() {
            move(false);
            tickEnd();
        }

        /** LocalPlayer#sendPosition's reminder position, or a look. */
        void move(boolean position) {
            send(new ServerboundMovePlayer(AT.x, AT.y, AT.z, ++yaw, 0, true, false, position, true));
        }

        private void send(ServerboundMovePlayer packet) {
            receive(f.fixture.encode(ServerboundPackets.MOVE_PLAYER, packet));
        }

        void tickEnd() {
            receive(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
        }

        private void receive(ByteBuf frame) {
            f.fixture.channel.writeInbound(frame);
        }

        void close(int window) {
            var packet = new ServerboundContainerClose(window);
            CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.CONTAINER_CLOSE, packet), f.player);
        }

        @SuppressWarnings("unchecked")
        void click() {
            var packet = new InventoryClick(0, 0, 36, 0, WindowClickType.PICKUP, Map.of(), SimItemStack.EMPTY);
            var type = (PacketType<InventoryClick>) CultAPI.INSTANCE
                    .getNetworkManager()
                    .dispatcher()
                    .scanner()
                    .runtime()
                    .typeForRecord(InventoryClick.class);
            CheckManagerListener.receiveGeneric(f.event(type, packet), f.player);
        }

        /** The pong that closes a window of BadPacketsR and starts the next one, more than two seconds after the last. */
        void window() throws Exception {
            BadPacketsR check = f.player.checkManager.getCheck(BadPacketsR.class);
            JavaTickFixture.setField(BadPacketsR.class, check, "clock", System.nanoTime() - 5_000_000_000L);
            JavaTickFixture.setField(BadPacketsR.class, check, "lastTransTime", 0L);
            var packet = new ServerboundPong(0);
            var event = f.event(ServerboundPackets.PONG, packet);
            event.setAcceptedTransactionResponse(true);
            check.onPong(event, f.player, packet);
        }

        /** {@code packet} is over DumbTimer's backlog limit. */
        void rejected(Runnable packet) throws Exception {
            DumbTimer timer = f.player.checkManager.getListener(DumbTimer.class);
            int ticks = f.player.packetStateData.acceptedClientTick;
            JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", 1_000_000_000L);
            JavaTickFixture.setField(DumbTimer.class, timer, "balance", (double) System.nanoTime());
            packet.run();
            JavaTickFixture.setField(DumbTimer.class, timer, "limitAbuseOverPing", -1L);
            JavaTickFixture.setField(DumbTimer.class, timer, "balance", Double.NEGATIVE_INFINITY);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), "nothing was rejected");
            assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the packet ended a tick");
        }

        /** A client tick TimerCheck rejects: {@code movement}, which charges it, and with it the tick end. */
        void rejectedTick(Runnable movement) throws Exception {
            TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
            int ticks = f.player.packetStateData.acceptedClientTick;
            timer.setEnabled(true);
            JavaTickFixture.setField(
                    AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
            movement.run();
            tickEnd();
            timer.setEnabled(false);
            f.resetTimerBalances();
            assertEquals(ticks, f.player.packetStateData.acceptedClientTick, "the tick was accepted");
        }

        /** ClientPacketListener#handleMovePlayer for the correction in flight, which starts no position reminder. */
        void acceptCorrection() {
            for (TeleportData teleport : List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports)) {
                f.pongThrough(teleport.getTransaction());
                Vec3 at = teleport.getLocation();
                var packet = new ServerboundAcceptTeleportation(
                        teleport.getTeleportId(),
                        new Vec3d(at.x, at.y, at.z),
                        teleport.getFinalYaw(),
                        teleport.getFinalPitch());
                var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
                new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
                f.listener.onAcceptTeleportation(event, f.player, packet);
            }
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "the correction was not accepted");
        }

        double violations(Class<? extends Check> type) {
            return f.player.checkManager.getCheck(type).getViolations();
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
