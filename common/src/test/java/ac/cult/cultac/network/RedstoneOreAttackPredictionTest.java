package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * MultiPlayerGameMode#startDestroyBlock runs BlockState#attack inside the START's prediction. RedStoneOreBlock#attack
 * lights an unlit ore, so BlockStatePredictionHandler holds back the server's updates of that block until the START is
 * acknowledged: a client above an ore the server removes meanwhile lands on it.
 */
class RedstoneOreAttackPredictionTest {
    private static final List<ClientVersion> CLIENTS = List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_3);
    private static final BlockPos UNDER = new BlockPos(0, FLOOR_Y - 1, 0);
    private static final BlockPos BESIDE = new BlockPos(3, FLOOR_Y - 1, 0);
    private static final int AIR = state("air");
    private static final Vec3 GROUND = new Vec3(0.5, FLOOR_Y, 0.5);
    /** The y moves of a fall from rest. */
    private static final double FIRST = RESTING_Y;
    private static final double SECOND = (FIRST - 0.08D) * (double) 0.98F;
    private static final Vec3 ABOVE = GROUND.add(0.0, 0.2D, 0.0);

    @Test
    void theClientLandsOnTheOreItStartedToDigUntilTheAcknowledgement() throws Exception {
        for (ClientVersion client : CLIENTS) {
            for (String ore : List.of("redstone_ore", "deepslate_redstone_ore")) {
                try (var f = fallingOnto(client, ore)) {
                    f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
                    f.player.compensatedWorld.updateBlock(UNDER, AIR);
                    PredictionResult landing = f.tick(GROUND, true);
                    assertTrue(exact(landing), client + " " + ore + " landing: " + describe(landing));
                    PredictionResult standing = f.tick(GROUND, true);
                    assertTrue(exact(standing), client + " " + ore + " standing: " + describe(standing));

                    acknowledge(f, 1);
                    assertEquals(AIR, under(f));
                    PredictionResult fall = f.tick(GROUND.add(0.0, RESTING_Y, 0.0), false);
                    assertTrue(exact(fall), client + " " + ore + " fall: " + describe(fall));
                }
            }
        }
    }

    @Test
    void standingOnTheRemovedOreAfterTheAcknowledgementFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fallingOnto(client, "redstone_ore")) {
                f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
                f.player.compensatedWorld.updateBlock(UNDER, AIR);
                acknowledge(f, 1);
                assertRejected(f.tick(GROUND, true), "GroundSpoof");
            }
        }
    }

    /** The attack of a lit ore and of any other block writes nothing, so the server's update applies at once. */
    @Test
    void landingOnARemovedBlockWhoseAttackWritesNothingFlags() throws Exception {
        int lit = DataTables.defaults().registry().with(state("redstone_ore"), "lit", "true");
        for (ClientVersion client : CLIENTS) {
            for (int block : new int[] {lit, state("stone"), state("note_block"), state("dragon_egg")}) {
                try (var f = fallingOnto(client, "stone")) {
                    f.player.compensatedWorld.updateBlock(UNDER, block);
                    f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
                    f.player.compensatedWorld.updateBlock(UNDER, AIR);
                    assertEquals(AIR, under(f));
                    assertRejected(f.tick(GROUND, true), "GroundSpoof");
                }
            }
        }
    }

    /** A START that replaces a running dig keeps that dig's destroyProgress, so it does not attack the ore. */
    @Test
    void aStartThatReplacesARunningDigDoesNotHoldTheOre() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fallingOnto(client, "redstone_ore")) {
                f.dig(PlayerAction.START_DESTROY_BLOCK, BESIDE, Direction.UP);
                f.dig(PlayerAction.ABORT_DESTROY_BLOCK, BESIDE, Direction.UP);
                f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
                assertFalse(f.player.compensatedWorld.hasPendingBlockPrediction(UNDER));
                f.player.compensatedWorld.updateBlock(UNDER, AIR);
                assertRejected(f.tick(GROUND, true), "GroundSpoof");
            }
        }
    }

    /** RedStoneOreBlock#stepOn has already lit the ore under a player who does not hold shift. */
    @Test
    void theOreThePlayerStandsOnIsNotHeld() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fallingOnto(client, "redstone_ore")) {
                PredictionResult landing = f.tick(GROUND, true);
                assertTrue(exact(landing), client + " landing: " + describe(landing));
                f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
                assertFalse(f.player.compensatedWorld.hasPendingBlockPrediction(UNDER));
            }
        }
    }

    /** The box that stands on the ore's edge has lit it too, with the player's center over the block beside it. */
    @Test
    void theOreThePlayerStandsOnTheEdgeOfIsNotHeld() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fallingOnto(client, "redstone_ore")) {
                Vec3 edge = new Vec3(1.2, FLOOR_Y, 0.5);
                f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y - 1, 0), AIR);
                for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
                f.place(edge, new Vec3(0.0, RESTING_Y, 0.0));
                PredictionResult standing = f.tick(edge, true);
                assertTrue(exact(standing), client + " standing: " + describe(standing));
                f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
                assertFalse(f.player.compensatedWorld.hasPendingBlockPrediction(UNDER));
            }
        }
    }

    /** Entity#getOnPos gives the stone under the player's center, so the ore its box also touches is still unlit. */
    @Test
    void theOreBesideTheSupportingBlockIsHeldUntilTheAcknowledgement() throws Exception {
        for (ClientVersion client : CLIENTS) {
            try (var f = fallingOnto(client, "redstone_ore")) {
                Vec3 beside = new Vec3(1.2, FLOOR_Y, 0.5);
                f.place(beside, new Vec3(0.0, RESTING_Y, 0.0));
                PredictionResult standing = f.tick(beside, true);
                assertTrue(exact(standing), client + " standing: " + describe(standing));
                f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER, Direction.UP);
                f.player.compensatedWorld.updateBlock(UNDER, AIR);
                assertTrue(under(f) != AIR, client + " the ore the client keeps");
                acknowledge(f, 1);
                assertEquals(AIR, under(f));
            }
        }
    }

    private static void acknowledge(JavaTickFixture f, int sequence) {
        f.player.compensatedWorld.handlePredictionConfirmation(sequence);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static int under(JavaTickFixture f) {
        return f.player.compensatedWorld.getBlockStateIdAt(UNDER);
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    /** A player whose next tick of falling lands on {@code block}. */
    private static JavaTickFixture fallingOnto(ClientVersion client, String block) throws Exception {
        var f = client == ClientVersion.V_1_21_11
                ? JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, client)
                : new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(UNDER, state(block));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(ABOVE, new Vec3(0.0, FIRST, 0.0));
        PredictionResult fall = f.tick(ABOVE.add(0.0, FIRST, 0.0), false);
        assertTrue(exact(fall), client + " fall: " + describe(fall));
        assertTrue(ABOVE.y + FIRST + SECOND < FLOOR_Y, "the next tick lands");
        return f;
    }
}
