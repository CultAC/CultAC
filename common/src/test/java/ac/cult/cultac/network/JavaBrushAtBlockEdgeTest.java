package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.SwingKind;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * BrushItem#useOn casts its own ray along the look of the last client tick, so at the edge of a lone block it can meet
 * the block where the click's own ray, rebuilt from the hit, passes it by. The client then brushes and is slowed.
 */
class JavaBrushAtBlockEdgeTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos LONE_BLOCK = new BlockPos(0, FLOOR_Y + 3, 1);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final double FRICTION = 0.6F * 0.91F;

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, MAIN_HAND, 0.2",
        "V_1_21_11, MAIN_HAND, 1.0",
        "V_26_2, OFF_HAND, 0.2",
        "V_26_3, MAIN_HAND, 0.2",
        "V_26_3, MAIN_HAND, 1.0"
    })
    void aBrushClickAtTheEdgeMaySlowTheWalk(ClientVersion version, Hand hand, float multiplier) throws Exception {
        try (var f = click(version, hand, "minecraft:brush")) {
            walk(f, multiplier);
        }
    }

    /** The client brushes on a click the server never receives, as during a setback. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, DOWN, 0.2",
        "V_1_21_11, NORTH, 0.2",
        "V_1_21_11, NORTH, 1.0",
        "V_26_3, NORTH, 0.2",
        "V_26_3, NORTH, 1.0"
    })
    void aWithheldBrushClickMaySlowTheWalk(ClientVersion version, Direction face, float multiplier) throws Exception {
        try (var f = fixture(version, Hand.MAIN_HAND, "minecraft:brush", BlockIds.STONE.defaultState())) {
            Vec3d cursor = face == Direction.DOWN ? new Vec3d(0.5, 0.0, 1.0) : new Vec3d(0.5, 0.5, 0.0);
            f.player.blockActionReconciler.rejectPlace(
                    new ServerboundUseItemOn(Hand.MAIN_HAND, LONE_BLOCK, face, cursor, false, false, 1));
            walk(f, multiplier);
        }
    }

    @ParameterizedTest
    @CsvSource({"V_1_21_11, minecraft:stick, 0.2", "V_26_3, minecraft:stick, 0.2", "V_26_3, minecraft:brush, 0.5"})
    void aSlowdownNoBrushGivesFlags(ClientVersion version, String item, float multiplier) throws Exception {
        try (var f = click(version, Hand.MAIN_HAND, item)) {
            assertRejected(f.tick(START.add(0, 0, input(f, multiplier)), true), "InputKeys");
        }
    }

    /** A block that takes the click never passes it to the brush. */
    @Test
    void aClickTheBlockTakesStartsNoBrush() throws Exception {
        int table = DataTables.defaults()
                .registry()
                .block("minecraft:crafting_table")
                .defaultState();
        try (var f = click(ClientVersion.V_26_3, Hand.MAIN_HAND, "minecraft:brush", table)) {
            assertFalse(f.player.clientItemUse.possiblyUsing());
        }
    }

    /** The attack key swings only while the client uses no item. */
    @Test
    void aSwingEndsThePossibleUse() throws Exception {
        try (var f = click(ClientVersion.V_26_3, Hand.MAIN_HAND, "minecraft:brush")) {
            assertTrue(f.player.clientItemUse.possiblyUsing());
            var packet = new ServerboundSwing(Hand.MAIN_HAND, SwingKind.SWING);
            new PacketPlayerAttack().onSwing(f.event(ServerboundPackets.SWING, packet), f.player, packet);
            assertFalse(f.player.clientItemUse.possiblyUsing());
        }
    }

    /** BrushItem#onUseTick releases a use that ran its 200 ticks. */
    @Test
    void thePossibleUseEndsWithItsDuration() throws Exception {
        try (var f = click(ClientVersion.V_26_3, Hand.MAIN_HAND, "minecraft:brush")) {
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            for (int tick = 0; tick < 199; tick++) f.tick(START, true);
            assertTrue(f.player.clientItemUse.possiblyUsing());
            for (int tick = 0; tick < 5; tick++) f.tick(START, true);
            assertFalse(f.player.clientItemUse.possiblyUsing());
        }
    }

    private static JavaTickFixture click(ClientVersion version, Hand hand, String item) throws Exception {
        return click(version, hand, item, BlockIds.STONE.defaultState());
    }

    private static JavaTickFixture click(ClientVersion version, Hand hand, String item, int block) throws Exception {
        var f = fixture(version, hand, item, block);
        var click = new ServerboundUseItemOn(
                hand, LONE_BLOCK, Direction.DOWN, new Vec3d(0.5, 0.0, 1.0), false, false, 1);
        PlaceHandler.handleQueuedUseItemOn(f.player, click);
        return f;
    }

    private static JavaTickFixture fixture(ClientVersion version, Hand hand, String item, int block) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.compensatedWorld.updateBlock(LONE_BLOCK, block);
        f.place(START, Vec3.ZERO);
        var stack = ItemUtil.modelItems().stack(item, 1);
        if (hand == Hand.MAIN_HAND) f.player.getInventory().inventory.setHeldItem(stack);
        else ItemUseTestSupport.setOffhand(f.player, stack);
        f.player.compensatedWorld.advanceClientPredictionSequence(1);
        f.input(FORWARD);
        return f;
    }

    private static void walk(JavaTickFixture f, float multiplier) {
        double velocity = 0;
        Vec3 position = START;
        for (int tick = 0; tick < 5; tick++) {
            velocity += input(f, multiplier);
            position = position.add(0, 0, velocity);
            velocity *= FRICTION;
            PredictionResult result = f.tick(position, true);
            assertTrue(exact(result), "tick " + tick + " " + describe(result));
        }
    }

    private static double input(JavaTickFixture f, float multiplier) {
        return ClientMoveInput.of(f, FORWARD, multiplier, 0.1F, 0.0F).z;
    }
}
