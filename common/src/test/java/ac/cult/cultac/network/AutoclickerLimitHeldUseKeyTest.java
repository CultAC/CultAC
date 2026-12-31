package ac.cult.cultac.network;

import static ac.cult.cultac.network.ItemUseTestSupport.fixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.Vec3d;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * KeyboardHandler#keyPress clicks the use mapping on every key-repeat event of a held keyboard key, and
 * Minecraft#handleKeybinds runs startUseItem once per click: a held key's repeat sends one or two
 * use_item_on and swing pairs in each client tick. Packets arrive with no wall time between them, so every
 * counted click run reads as far above the click limit.
 */
class AutoclickerLimitHeldUseKeyTest {
    // Uses per client tick of a held use key repeating on a bone meal farm block.
    private static final String REPEAT_USES_PER_TICK =
            "2121212121211221212112121212121212121212121212121212121212121212121212121121212121212121212121212121"
                    + "2121212121211212121212121212121212121212121212112122121121212121212121212121212121212121211212122";
    private static final BlockPos FARM_BLOCK = new BlockPos(-1079, 40, -1951);
    private static final Vec3d CURSOR = new Vec3d(0.9046291708946228, 0.49368923902511597, 0.9375);
    private static final int TARGET = 1050500;

    @Test
    void aHeldUseKeyRepeatingIsNotAnAutoclicker() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (char uses : REPEAT_USES_PER_TICK.toCharArray()) {
                for (int i = 0; i < uses - '0'; i++) clicks.use();
                clicks.tickEnd();
            }
            assertEquals(0, clicks.check.violations);
        }
    }

    @Test
    void twoUsesEveryTickAreFasterThanAKeyRepeats() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (int tick = 0; tick < 100; tick++) {
                clicks.use();
                clicks.use();
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void anIrregularMixOfOneAndTwoUsesStillCounts() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            var random = new Random(7);
            for (int tick = 0; tick < 200; tick++) {
                int uses = 1 + random.nextInt(2);
                for (int i = 0; i < uses; i++) clicks.use();
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void anAttackBeforeEachUseSwingStillCounts() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (char uses : REPEAT_USES_PER_TICK.toCharArray()) {
                for (int i = 0; i < uses - '0'; i++) {
                    clicks.interact(InteractAction.ATTACK);
                    clicks.use();
                }
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void aSwingAfterAUseThatDoesNotSwingStillCounts() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (char uses : REPEAT_USES_PER_TICK.toCharArray()) {
                for (int i = 0; i < uses - '0'; i++) {
                    clicks.useWithoutSwing();
                    clicks.swing();
                }
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void anAttackThenAUseWithoutASwingThenASwingStillCounts() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (char uses : REPEAT_USES_PER_TICK.toCharArray()) {
                for (int i = 0; i < uses - '0'; i++) {
                    clicks.interact(InteractAction.ATTACK);
                    clicks.useWithoutSwing();
                    clicks.swing();
                }
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void usesOutsideATickedRepeatStillCount() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (int tick = 0; tick < 200; tick++) clicks.use();
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void threeUsesATickAreFasterThanAKeyRepeats() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (int tick = 0; tick < 100; tick++) {
                for (int i = 0; i < 3; i++) clicks.use();
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void attacksAmongRepeatingUsesStillCount() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (char uses : REPEAT_USES_PER_TICK.toCharArray()) {
                for (int i = 0; i < uses - '0'; i++) clicks.use();
                clicks.attack();
                clicks.attack();
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void attackSpamStillCounts() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (int tick = 0; tick < 100; tick++) {
                clicks.attack();
                clicks.attack();
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void bareSwingsBetweenUsesStillCount() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (int tick = 0; tick < 100; tick++) {
                clicks.use();
                clicks.swing();
                clicks.swing();
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    @Test
    void anAttackUseSwingStillCounts() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = fixture()) {
            var clicks = new Clicks(f.player);
            for (int tick = 0; tick < 100; tick++) {
                clicks.use();
                clicks.interact(InteractAction.ATTACK);
                clicks.swing();
                clicks.use();
                clicks.interact(InteractAction.ATTACK);
                clicks.swing();
                clicks.tickEnd();
            }
            assertTrue(clicks.check.violations > 0);
        }
    }

    private static final class Clicks {
        final CultPlayer player;
        final AutoclickerLimit check;
        int sequence = 48729;

        Clicks(CultPlayer player) {
            this.player = player;
            player.gamemode = GameMode.SURVIVAL;
            check = player.checkManager.getCheck(AutoclickerLimit.class);
        }

        /** A use_item_on the engine predicts to swing, and its swing. */
        void use() {
            check.onPredictedUseSwing(Hand.MAIN_HAND);
            useItemOn();
            swing();
        }

        /** A use_item the engine predicts to pass without a swing. */
        void useWithoutSwing() {
            var packet = new ServerboundUseItem(Hand.OFF_HAND, sequence++, 0, 0);
            check.onUseItem(
                    new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.USE_ITEM, packet),
                    player,
                    packet);
        }

        private void useItemOn() {
            var packet = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, FARM_BLOCK, Direction.SOUTH, CURSOR, false, false, sequence++);
            check.onUseItemOn(
                    new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.USE_ITEM_ON, packet),
                    player,
                    packet);
        }

        void attack() {
            interact(InteractAction.ATTACK);
            swing();
        }

        void interact(InteractAction action) {
            var packet = new ServerboundInteract(TARGET, action, Hand.MAIN_HAND, Optional.empty(), false);
            check.onInteract(
                    new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet),
                    player,
                    packet);
        }

        void swing() {
            var packet = new ServerboundSwing(Hand.MAIN_HAND, SwingKind.SWING);
            check.onSwing(
                    new PacketReceiveEvent<>(player.user, ConnectionPhase.PLAY, ServerboundPackets.SWING, packet),
                    player,
                    packet);
        }

        void tickEnd() {
            check.onPlayerTickEnd(new PacketReceiveEvent<>(
                    player.user,
                    ConnectionPhase.PLAY,
                    ServerboundPackets.CLIENT_TICK_END,
                    ServerboundPackets.CLIENT_TICK_END.opaqueValue()));
        }
    }
}
