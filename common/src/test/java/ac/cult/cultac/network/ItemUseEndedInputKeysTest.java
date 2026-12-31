package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Speed;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Strafe;
import ac.cult.cultac.events.packets.listeners.PacketPlayerDigging;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Captured 1.21.11 and 26.3 clients whose main-hand use ends, by the server's completion (entity event 9), the server's
 * living flags or their own release_use_item, and whose reported keys go on moving them at the use's speed: with a
 * shield in the off hand Minecraft#handleKeybinds raises it in the tick the first use ends, and without one the clients
 * keep LocalPlayer#modifyInput's multiplier for a few ticks. Moves that neither speed produces flag.
 */
class ItemUseEndedInputKeysTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);

    private static final ServerboundPlayerInput SPRINT_KEY =
            new ServerboundPlayerInput(false, false, false, false, false, false, true);

    private static final ServerboundPlayerInput SPRINT_KEY_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);

    private static final double FRICTION = 0.6F * 0.91F;

    private static final double WALK = (double) 0.98F * (double) 0.1F;

    private static final double SLOWED = (double) (0.98F * 0.2F) * (double) 0.1F;

    // Recorded moves: x, z and yaw of each move; the floor is y 63.
    private static final double[][] COMPLETED_RUN = {
        {1130.9702381054901, 2090.7433115037966, -842.0566},
        {1130.988252738596, 2090.7355892593796, -833.2066},
        {1131.0164289541053, 2090.724459433495, -830.65656},
        {1131.050171228773, 2090.7115165660834, -830.50653},
        {1131.086952572094, 2090.6975837778823, -830.50653},
        {1131.1253932470927, 2090.683110492868, -830.50653},
        {1131.1647399172923, 2090.6683420965587, -830.50653},
        {1131.2045812609292, 2090.6534125694643, -830.50653},
        {1131.2446926962944, 2090.6383950649506, -830.50653},
        {1131.2849516017602, 2090.6233295247607, -830.50653},
        {1131.3252910259102, 2090.6082377570883, -830.50653},
        {1131.365674413267, 2090.593131669209, -830.50653},
        {1131.4058375325758, 2090.5773970391365, -832.4568},
        {1131.4457402608048, 2090.5609888009303, -833.50696},
    };

    private static final double COMPLETED_SHIFT_X = -1131;

    private static final double COMPLETED_SHIFT_Z = -2090;

    private static final int COMPLETED_EVENT_ROW = 5;

    // Recorded moves: x, z and yaw of each move; the floor is y 62.
    private static final double[][] RELEASED_RUN = {
        {-3125.496073870782, -165.99332023396215, -312.96127},
        {-3125.5356269094877, -166.0436348868236, -313.22754},
        {-3125.55722287113, -166.07110669047688, -313.71558},
        {-3125.5690142675558, -166.08610629701383, -313.84872},
        {-3125.589583967303, -166.08071455061065, -313.86353},
        {-3125.6148983537573, -166.06413907983602, -314.07074},
    };

    private static final double RELEASED_SHIFT_X = 3125.5;

    private static final double RELEASED_SHIFT_Z = 166;

    // Recorded moves: x, z and yaw of each move; the floor is y 65.
    private static final double[][] LAST_STACK_RUN = {
        {692.9987133815978, -725.0336726201457, -648.7849},
        {692.9710650398063, -724.9808836954211, -648.7849},
        {692.9437229335015, -724.927194236997, -648.7849},
        {692.9165480317919, -724.8730130871161, -648.7849},
        {692.8894644238019, -724.8185634736684, -648.7849},
        {692.8624306621886, -724.7639672790963, -648.7849},
        {692.8354241167001, -724.7092910512209, -648.7849},
        {692.8084324312175, -724.6545711251568, -648.7849},
        {692.7814488592991, -724.5998273398791, -648.7849},
        {692.7544697173871, -724.5450705274691, -648.7849},
        {692.727492994259, -724.490306602244, -648.7849},
        {692.7005175917872, -724.4355387934215, -648.7849},
        {692.6735429103936, -724.3807688641546, -648.7849},
        {692.6402583265872, -724.3445541831796, -648.7849},
        {692.6035285356631, -724.318470668949, -648.7849},
    };

    private static final double LAST_STACK_SHIFT_X = -692;

    private static final double LAST_STACK_SHIFT_Z = 724;

    private static final int LAST_STACK_FIRST_SEQ = 8646;

    private static final ServerboundPlayerInput SPRINT_KEY_FORWARD_LEFT =
            new ServerboundPlayerInput(true, false, true, false, false, false, true);

    private int sequence = 200;

    /**
     * The client sends use_item again before it handles entity event 9 for its last stack, raises its shield in the
     * tick it handles the event, and keeps moving its forward keys at a use's speed.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void walkingAtTheUseSpeedAfterTheCompletionIsNotFlagged(boolean raisesShield) throws Exception {
        try (var f = new JavaTickFixture()) {
            startCompletedRun(f);
            for (int row = COMPLETED_EVENT_ROW; row < COMPLETED_RUN.length; row++) {
                if (row == COMPLETED_EVENT_ROW && raisesShield) {
                    holdShield(f);
                    use(f, Hand.OFF_HAND);
                }
                if (row == COMPLETED_EVENT_ROW + 1) usingFlags(f, (byte) (raisesShield ? 3 : 0));
                PredictionResult result = replay(f, COMPLETED_RUN[row], COMPLETED_SHIFT_X, COMPLETED_SHIFT_Z);
                assertTrue(exact(result), "seq " + (12918 + row) + " " + flags(result));
            }
            assertNoFlags(f);
        }
    }

    /**
     * The client restarts the use, releases it in the next tick with its shield raised in its place, and moves its
     * forward keys at a use's speed on that tick and the next, when it handles entity event 9.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void walkingAtTheUseSpeedAfterTheClientsReleaseIsNotFlagged(boolean raisesShield) throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.food = 10;
            f.player.getInventory().inventory.getInventoryStorage()
                    .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:baked_potato", 26));
            if (raisesShield) holdShield(f);
            use(f, Hand.MAIN_HAND);
            usingFlags(f, (byte) 1);
            double[] from = RELEASED_RUN[0];
            double[] to = RELEASED_RUN[1];
            f.player.xRot = (float) to[2];
            f.place(
                    captured(to, RELEASED_SHIFT_X, RELEASED_SHIFT_Z),
                    new Vec3((to[0] - from[0]) * FRICTION, -0.0784000015258789, (to[1] - from[1]) * FRICTION));
            f.input(SPRINT_KEY);
            assertExactRow(f, RELEASED_RUN[2], RELEASED_SHIFT_X, RELEASED_SHIFT_Z, 12824);
            use(f, Hand.MAIN_HAND);
            assertExactRow(f, RELEASED_RUN[3], RELEASED_SHIFT_X, RELEASED_SHIFT_Z, 12825);
            release(f);
            if (raisesShield) use(f, Hand.OFF_HAND);
            f.input(SPRINT_KEY_FORWARD);
            assertExactRow(f, RELEASED_RUN[4], RELEASED_SHIFT_X, RELEASED_SHIFT_Z, 12826);
            complete(f);
            if (raisesShield) use(f, Hand.OFF_HAND);
            usingFlags(f, (byte) (raisesShield ? 3 : 0));
            assertExactRow(f, RELEASED_RUN[5], RELEASED_SHIFT_X, RELEASED_SHIFT_Z, 12827);
            assertNoFlags(f);
        }
    }

    /**
     * A 1.21.11 client eats its last apple, sends no use_item for that hand again, raises its shield in the tick it
     * handles entity event 9, and keeps moving its forward-left keys at a use's speed.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void walkingAtTheUseSpeedAfterTheLastStackIsCompletedIsNotFlagged(boolean raisesShield) throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            f.player.food = 10;
            f.player.getInventory().inventory.getInventoryStorage()
                    .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:apple", 1));
            if (raisesShield) holdShield(f);
            use(f, Hand.MAIN_HAND);
            usingFlags(f, (byte) 1);
            double[] from = LAST_STACK_RUN[0];
            double[] to = LAST_STACK_RUN[1];
            f.player.xRot = (float) to[2];
            f.place(
                    captured(to, LAST_STACK_SHIFT_X, LAST_STACK_SHIFT_Z),
                    new Vec3((to[0] - from[0]) * FRICTION, -0.0784000015258789, (to[1] - from[1]) * FRICTION));
            f.input(SPRINT_KEY_FORWARD_LEFT);
            for (int row = 2; row < LAST_STACK_RUN.length; row++) {
                int seq = LAST_STACK_FIRST_SEQ + row;
                if (seq == 8651) {
                    complete(f);
                    if (raisesShield) use(f, Hand.OFF_HAND);
                }
                if (seq == 8652) usingFlags(f, (byte) (raisesShield ? 3 : 0));
                if (seq == 8659) f.input(SPRINT_KEY_FORWARD);
                assertExactRow(f, LAST_STACK_RUN[row], LAST_STACK_SHIFT_X, LAST_STACK_SHIFT_Z, seq);
            }
            assertNoFlags(f);
        }
    }

    /** The use's speed stays possible for a bounded run of client ticks after the completion, not for good. */
    @Test
    void walkingAtTheUseSpeedLongAfterTheCompletionIsFlagged() throws Exception {
        try (var f = completedStraightWalk()) {
            double velocity = steadySlowedVelocity();
            double z = 0.0;
            PredictionResult result = null;
            for (int tick = 0; tick < 12; tick++) {
                z += velocity + SLOWED;
                velocity = (velocity + SLOWED) * FRICTION;
                result = f.tick(new Vec3(0.5, FLOOR_Y, z - 6.0), true);
                if (tick < 11) assertTrue(exact(result), "tick " + tick + " " + flags(result));
            }
            assertTrue(rejectsKeys(result), flags(result));
        }
    }

    /** The server refuses a use the client goes on with: its flags show none, and the client sends no release. */
    @Test
    void walkingAtTheUseSpeedAfterTheServerRefusesTheUseIsNotFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            var food = ItemUtil.modelItems().stack("minecraft:golden_apple", 2);
            f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET, food);
            f.player.xRot = 0;
            f.place(new Vec3(0.5, FLOOR_Y, -6.0), new Vec3(0, -0.0784000015258789, 0));
            f.input(FORWARD);
            use(f, Hand.MAIN_HAND);
            double z = -6.0;
            double velocity = 0.0;
            for (int tick = 0; tick < 4; tick++) {
                if (tick == 1) usingFlags(f, (byte) 2);
                z += velocity + SLOWED;
                velocity = (velocity + SLOWED) * FRICTION;
                PredictionResult result = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
                assertTrue(exact(result), "tick " + tick + " " + flags(result));
            }
            assertNoFlags(f);
        }
    }

    /** Keys moving the player faster than they can after a refused use. */
    @Test
    void walkingFasterThanTheKeysAfterTheServerRefusesTheUseIsFlagged() throws Exception {
        try (var f = completedStraightWalk()) {
            double velocity = steadySlowedVelocity();
            PredictionResult result = f.tick(new Vec3(0.5, FLOOR_Y, velocity + WALK * 1.2 - 6.0), true);
            assertTrue(rejectsKeys(result), flags(result));
        }
    }

    /**
     * A move the ended use's speed leaves unexplained keeps the offset of the walking input, so
     * the window never ranks a worse candidate above the one the client ran.
     */
    @Test
    void aMoveNeitherSpeedExplainsAfterTheCompletionIsFlagged() throws Exception {
        try (var f = completedStraightWalk()) {
            double velocity = steadySlowedVelocity();
            PredictionResult result = f.tick(new Vec3(0.5, FLOOR_Y, velocity + WALK * 0.5 - 6.0), true);
            PredictionResult.Flag keys = result.getFlag(Speed.class);
            assertTrue(keys != null, flags(result));
            // Speed's severity is what the nearer input leaves of the move, past its 1.0E-5 of rounding.
            assertEquals(WALK * 0.5 - SLOWED - 1.0E-5, keys.getSeverity(), 1.0E-9, flags(result));
        }
    }

    private void startCompletedRun(JavaTickFixture f) {
        f.player.food = 10;
        f.player.getInventory().inventory.getInventoryStorage()
                .setItem(Inventory.HOTBAR_OFFSET, ItemUtil.modelItems().stack("minecraft:baked_potato", 1));
        use(f, Hand.MAIN_HAND);
        usingFlags(f, (byte) 1);
        double[] still = COMPLETED_RUN[0];
        f.player.xRot = (float) still[2];
        f.place(captured(still, COMPLETED_SHIFT_X, COMPLETED_SHIFT_Z), new Vec3(0, -0.0784000015258789, 0));
        f.input(FORWARD);
        for (int row = 1; row < COMPLETED_EVENT_ROW; row++) {
            if (row == COMPLETED_EVENT_ROW - 1) use(f, Hand.MAIN_HAND);
            assertExactRow(f, COMPLETED_RUN[row], COMPLETED_SHIFT_X, COMPLETED_SHIFT_Z, 12918 + row);
        }
        complete(f);
    }

    /** A player walking +z at the use's speed through a completed offhand use, standing at z -6. */
    private JavaTickFixture completedStraightWalk() throws Exception {
        var f = new JavaTickFixture();
        var food = ItemUtil.modelItems().stack("minecraft:golden_apple", 2);
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, food);
        use(f, Hand.OFF_HAND);
        usingFlags(f, (byte) 3);
        f.player.xRot = 0;
        f.place(new Vec3(0.5, FLOOR_Y, -6.0), new Vec3(0, -0.0784000015258789, 0));
        f.input(FORWARD);
        double z = -6.0;
        double velocity = 0.0;
        for (int tick = 0; tick < 6; tick++) {
            z += velocity + SLOWED;
            velocity = (velocity + SLOWED) * FRICTION;
            assertTrue(exact(f.tick(new Vec3(0.5, FLOOR_Y, z), true)));
        }
        complete(f);
        usingFlags(f, (byte) 2);
        f.place(new Vec3(0.5, FLOOR_Y, -6.0), new Vec3(0, -0.0784000015258789, steadySlowedVelocity()));
        return f;
    }

    /** The starting velocity of the seventh tick of the slowed walk from rest. */
    private static double steadySlowedVelocity() {
        double velocity = 0.0;
        for (int tick = 0; tick < 6; tick++) velocity = (velocity + SLOWED) * FRICTION;
        return velocity;
    }

    private static void holdShield(JavaTickFixture f) {
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.SLOT_OFFHAND, ItemUtil.modelItems().stack("minecraft:shield", 1));
    }

    private void use(JavaTickFixture f, Hand hand) {
        ItemUseTestSupport.use(f.player, hand, sequence++);
    }

    private static void usingFlags(JavaTickFixture f, byte flags) {
        InputKeysTest.selfMetadata(f, WatchableIndexUtil.LIVING_ENTITY_FLAGS, flags);
    }

    private static void release(JavaTickFixture f) {
        var release =
                new ServerboundPlayerAction(PlayerAction.RELEASE_USE_ITEM, new BlockPos(0, 0, 0), Direction.DOWN, 0);
        var event = f.event(ServerboundPackets.PLAYER_ACTION, release);
        new PacketPlayerDigging().onPlayerAction(event, f.player, release);
        f.player.actionManager.onPlayerAction(event, f.player, release);
        assertFalse(f.player.isClientUsingItem(), "still using after the release");
    }

    /** Entity event 9, applied by its trailing ping. */
    private static void complete(JavaTickFixture f) {
        var packet = new ClientboundEntityEvent(f.player.entityID, (byte) 9);
        var event = ItemUseTestSupport.sendEvent(f.player, ClientboundPackets.ENTITY_EVENT, packet);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        var ping = (ClientboundPing) event.writesAfter().getLast().packet();
        event.tasksAfter().forEach(Runnable::run);
        assertTrue(f.player.addTransactionResponse(ping.id()));
        assertFalse(f.player.isClientUsingItem(), "still using after the completion");
    }

    private static PredictionResult replay(JavaTickFixture f, double[] row, double shiftX, double shiftZ) {
        f.player.xRot = (float) row[2];
        return f.tick(captured(row, shiftX, shiftZ), true);
    }

    private static void assertExactRow(JavaTickFixture f, double[] row, double shiftX, double shiftZ, int seq) {
        PredictionResult result = replay(f, row, shiftX, shiftZ);
        assertTrue(exact(result), "seq " + seq + " " + flags(result));
    }

    private static Vec3 captured(double[] row, double shiftX, double shiftZ) {
        return new Vec3(row[0] + shiftX, FLOOR_Y, row[1] + shiftZ);
    }

    private static String flags(PredictionResult result) {
        StringBuilder text = new StringBuilder(describe(result));
        for (PredictionResult.Flag flag : result.getFlags()) {
            text.append(' ').append(flag.getCheck().getCheckName()).append('=').append(flag.getSeverity());
        }
        return text.toString();
    }

    /** The travel adds exactly the input of the reported keys; what is left of a move flags Speed or Strafe. */
    private static boolean rejectsKeys(PredictionResult result) {
        return result.hasFlag(Speed.class) || result.hasFlag(Strafe.class);
    }

    private static void assertNoFlags(JavaTickFixture f) {
        assertEquals(0, f.player.checkManager.getCheck(Speed.class).violations);
        assertEquals(0, f.player.checkManager.getCheck(Strafe.class).violations);
        assertEquals(0, f.player.checkManager.getCheck(OffsetHandler.class).violations);
    }

    private static final double SPRINT_FACTOR = 1.0 + (double) 0.3F;

    /** Sprinting at the ended use's multiplier is slower than the sprint; anything between the two is neither. */
    @Disabled("Not ported: bfb8e7f6")
    @Test
    void sprintingAtTheUseSpeedAfterTheCompletionIsNotFlagged() throws Exception {
        double sprint = SPRINT_FACTOR * (double) 0.1F * (double) 0.98F;
        for (double multiplier : new double[] {(double) 0.2F, 0.6}) {
            try (var f = completedStraightWalk()) {
                f.command(PlayerCommandAction.START_SPRINTING);
                double z = steadySlowedVelocity() + sprint * multiplier - 6.0;
                PredictionResult result = f.tick(new Vec3(0.5, FLOOR_Y, z), true);
                assertEquals(multiplier == 0.6, result.hasFlag(InputKeys.class), multiplier + " " + flags(result));
            }
        }
    }
}
