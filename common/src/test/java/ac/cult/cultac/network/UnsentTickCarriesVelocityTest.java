package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.setField;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.Components;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateMobEffect;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * From 1.21.2 ServerboundClientTickEndPacket ends every client tick, and LocalPlayer#sendPosition withholds only the
 * position: LivingEntity#travel still ran with the carried velocity, so an unsent tick never restarts from rest.
 */
class UnsentTickCarriesVelocityTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 AIR = new Vec3(0.5, FLOOR_Y + 26, 0.5);
    private static final Vec3 GROUND = new Vec3(0.5, FLOOR_Y, 0.5);
    /**
     * The vertical velocity of a player at rest on the floor under water: Entity#move's collision zeroes it and
     * LivingEntity#getFluidFallingAdjustedMovement takes a sixteenth of gravity from it.
     */
    private static final double WATER_RESTING_Y = -0.08 / 16.0;

    /** From rest the first LivingEntity#travelInAir moves by zero and only then applies gravity. */
    @Test
    void tickEndsAloneInTheAirAreJudgedAsAFall() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(AIR, Vec3.ZERO);
            f.input(NONE);
            f.tickEnd();
            assertClean(last(f));
            assertUnsentTicksFallUntilSetBack(f);
        }
    }

    @Test
    void standingIdleOnStoneStaysClean() throws Exception {
        idleOn(BlockIds.STONE.defaultState(), NONE, GROUND, 200);
    }

    /** ScaffoldingBlock#getCollisionShape gives its stable top to a player above it who is not descending. */
    @Test
    void standingIdleInsideAScaffoldingTowerStaysClean() throws Exception {
        try (var f = new JavaTickFixture()) {
            var registry = DataTables.defaults().registry();
            int scaffolding =
                    registry.with(registry.with(BlockIds.SCAFFOLDING.defaultState(), "distance", "0"), "bottom", "false");
            for (int y = FLOOR_Y; y <= FLOOR_Y + 6; y++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), scaffolding);
            }
            settle(f);
            Vec3 at = new Vec3(0.5, FLOOR_Y + 4, 0.5);
            stand(f, at);
            f.input(NONE);
            idle(f, 100);
            assertEquals(at.y, f.player.y);
        }
    }

    /** PowderSnowBlock#getCollisionShape is solid under leather boots for a player above it who is not descending. */
    @Test
    void standingIdleOnPowderSnowInLeatherBootsStaysClean() throws Exception {
        try (var f = new JavaTickFixture()) {
            leatherBoots(f);
            idleOnBlock(f, BlockIds.POWDER_SNOW.defaultState(), NONE, GROUND, 100);
        }
    }

    /** BubbleColumnBlock#entityInside drags a player standing on the column's floor down every tick. */
    @Test
    void standingIdleOnTheFloorOfADraggingBubbleColumnStaysClean() throws Exception {
        try (var f = new JavaTickFixture()) {
            bubbleColumn(f, true, FLOOR_Y + 6);
            // BubbleColumnBlock#entityInside's drag pulls the velocity the water travel left down by 0.03.
            stand(f, GROUND, WATER_RESTING_Y - 0.03);
            f.input(NONE);
            idle(f, 100);
            assertEquals(GROUND.y, f.player.y);
        }
    }

    /** LivingEntity#travelInAir lifts a levitating player into a ceiling that stops it every tick. */
    @Test
    void levitatingIdleAgainstACeilingStaysClean() throws Exception {
        try (var f = new JavaTickFixture()) {
            int ceiling = FLOOR_Y + 4;
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, ceiling, z), BlockIds.STONE.defaultState());
                }
            }
            settle(f);
            levitation(f);
            pressAgainstTheCeiling(f, ceiling);
        }
    }

    /** Knockback stays possible until its ping returns; the ticks before that carry the velocity the client had. */
    @Test
    void idleTicksWhileAVelocityIsInFlightStayClean() throws Exception {
        try (var f = new JavaTickFixture()) {
            stand(f, GROUND);
            f.input(NONE);
            Vec3 knockback = new Vec3(0.2, 0.36, 0.0);
            int proof = f.velocity(knockback);
            idle(f, 20);
            assertEquals(GROUND, new Vec3(f.player.x, f.player.y, f.player.z));
            f.pongThrough(proof);
            PredictionResult result = f.tick(GROUND.add(knockback), false);
            assertTrue(JavaTickFixture.exact(result), describe(result));
            assertEquals(0.0, f.player.checkManager.getKnockbackHandler().violations);
        }
    }

    /** 1.21.2, the first client with ServerboundClientTickEndPacket, already ends every tick: none starts from rest. */
    @Test
    void theOldestClientWithTickEndsNeverStartsFromRest() throws Exception {
        try (var f = new JavaTickFixture()) {
            setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_1_21_2);
            f.place(AIR, Vec3.ZERO);
            f.input(NONE);
            f.tickEnd();
            assertClean(last(f));
            assertUnsentTicksFallUntilSetBack(f);
        }
    }

    private static void idleOn(int block, ServerboundPlayerInput input, Vec3 at, int ticks) throws Exception {
        try (var f = new JavaTickFixture()) {
            idleOnBlock(f, block, input, at, ticks);
        }
    }

    private static void idleOnBlock(JavaTickFixture f, int block, ServerboundPlayerInput input, Vec3 at, int ticks) {
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), block);
            }
        }
        settle(f);
        stand(f, at);
        f.input(input);
        idle(f, ticks);
        assertEquals(at.y, f.player.y);
    }

    /** A player that has been standing at {@code at} in air, with the velocity LivingEntity#travelInAir leaves it. */
    private static void stand(JavaTickFixture f, Vec3 at) {
        stand(f, at, RESTING_Y);
    }

    /**
     * A player that has been standing at {@code at} with the vertical velocity {@code vy} its last travel left it:
     * Entity#move grounded it, and LocalPlayer#sendPosition's lastOnGround is the ground it last reported, so a tick
     * that stays on the ground sends no StatusOnly.
     */
    private static void stand(JavaTickFixture f, Vec3 at, double vy) {
        f.place(at, new Vec3(0.0, vy, 0.0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.player.packetStateData.packetPlayerOnGround = true;
        f.player.packetStateData.lastSendPositionOnGround = true;
    }

    /** Water from the floor to {@code top} with a dragging or rising bubble column in its middle cell. */
    private static void bubbleColumn(JavaTickFixture f, boolean drag, int top) {
        f.water(new BlockPos(-1, FLOOR_Y, -1), new BlockPos(1, top, 1));
        int column = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), drag);
        for (int y = FLOOR_Y; y <= top; y++) f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), column);
        settle(f);
    }

    /** Places the player with its head on the underside of {@code ceiling} and idles it there. */
    private static void pressAgainstTheCeiling(JavaTickFixture f, int ceiling) {
        Vec3 at = new Vec3(0.5, ceiling - (double) 1.8F, 0.5);
        f.place(at, Vec3.ZERO);
        f.input(NONE);
        idle(f, 100);
        assertEquals(at.y, f.player.y, 1.0E-6);
    }

    private static void levitation(JavaTickFixture f) {
        var packet = new ClientboundUpdateMobEffect(f.player.entityID, "minecraft:levitation", 0);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_MOB_EFFECT, packet, false);
        f.player.packetEntityReplication.onUpdateMobEffect(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().potionsMap.containsKey(MovementEffect.LEVITATION));
    }

    private static void leatherBoots(JavaTickFixture f) {
        f.player
                .getInventory()
                .inventory
                .getInventoryStorage()
                .setItem(Inventory.SLOT_BOOTS, new SimItemStack(ItemTypes.LEATHER_BOOTS, 1, Components.EMPTY));
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }

    private static void idle(JavaTickFixture f, int ticks) {
        for (int tick = 0; tick < ticks; tick++) {
            PredictionResult before = last(f);
            f.tickEnd();
            PredictionResult result = last(f);
            assertTrue(result != before, "tick " + tick + " committed no prediction");
            assertTrue(result.getFlags().isEmpty() && !result.isExempt(), "tick " + tick + ": " + describe(result));
        }
    }

    private static void assertUnsentTicksFallUntilSetBack(JavaTickFixture f) {
        int ticks = 0;
        while (!f.player.getSetbackTeleportUtil().isPendingSetback()) {
            assertTrue(++ticks <= 20, "no setback after " + ticks + " ticks");
            f.tickEnd();
            assertRejected(last(f));
        }
    }

    private static void assertRejected(PredictionResult result) {
        assertFalse(result.getFlags().isEmpty() || result.isExempt(), describe(result));
        assertTrue(result.getOffset() > 0.07, describe(result));
    }

    private static PredictionResult last(JavaTickFixture f) {
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static void assertClean(PredictionResult result) {
        assertTrue(result.getFlags().isEmpty() && !result.isExempt(), describe(result));
    }
}
