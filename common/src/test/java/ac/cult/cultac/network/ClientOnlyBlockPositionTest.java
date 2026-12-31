package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * MultiPlayerGameMode#useItemOn and #useItem write their prediction to the ClientLevel whether or not the server
 * receives the use, and the client moves in that level until ClientLevel#handleBlockChangedAck. The server holds
 * none of it: a position only such a state supports is not passed on, however late the client answers.
 */
class ClientOnlyBlockPositionTest {
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double HALF_WIDTH = 0.6F / 2.0;
    private static final float WEST = 90F;
    private static final float NORTH = 180F;
    private static final int AIR = state("air");
    private static final int WATER = state("water");
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final BlockPos FEET = new BlockPos(0, FLOOR_Y, 0);
    /** Past the middle of the floor's last block, the feet still on it. */
    private static final Vec3 EDGE = new Vec3(9.2, FLOOR_Y, 0.5);
    /** No box further east rests on the floor. */
    private static final double FLOOR_END = 9.0 + HALF_WIDTH;

    private static final ServerboundPlayerInput NO_KEYS =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);

    /** The correction the client has not applied when its use arrives. */
    enum Withheld {
        /** PacketEntityAction resyncs a glide start the player cannot make. */
        GLIDE_START,
        /** A movement the simulation rejects. */
        REJECTED_MOVE,
        /** A walk through a placement the server has not acknowledged yet. */
        PENDING_PLACEMENT
    }

    static List<Arguments> windows() {
        List<Arguments> windows = new ArrayList<>();
        for (Withheld withheld : Withheld.values()) {
            for (int late : new int[] {0, 6, 20, 200}) {
                // The placement is acknowledged and answered within its tick at 0.
                if (late > 0 || withheld != Withheld.PENDING_PLACEMENT) windows.add(Arguments.of(withheld, late));
            }
        }
        return windows;
    }

    static List<Arguments> airborne() {
        List<Arguments> windows = new ArrayList<>();
        for (Withheld withheld : new Withheld[] {Withheld.GLIDE_START, Withheld.REJECTED_MOVE}) {
            for (int late : new int[] {0, 6, 20, 200}) windows.add(Arguments.of(withheld, late));
        }
        return windows;
    }

    @ParameterizedTest
    @MethodSource("windows")
    void aPathOfBlocksOnlyTheClientHoldsCarriesNoPositionToTheServer(Withheld withheld, int late) throws Exception {
        try (var s = new Session(late, EDGE, WEST, 90F)) {
            var client = new Client(s, EDGE);
            s.settle();
            client.extend(withheld);
            for (int block = 1; block < 10; block++) {
                client.extend(withheld == Withheld.PENDING_PLACEMENT ? Withheld.REJECTED_MOVE : withheld);
            }
            for (int tick = 0; tick < 20; tick++) s.endTick();

            assertEquals(List.of(), s.groundPast(FLOOR_END, EDGE.y), s.flags.toString());
            assertEquals(EDGE.y, s.highest);
            for (int x = 9; x < 20; x++) assertEquals(AIR, s.world(new BlockPos(x, FLOOR_Y - 1, 0)));
        }
    }

    @Test
    void theSameWalkOverBlocksTheServerHasIsCarried() throws Exception {
        try (var s = new Session(6, EDGE, WEST, 90F)) {
            for (int x = 9; x < 20; x++) {
                s.f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, 0), state("stone"));
            }
            for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            var client = new Client(s, EDGE);
            s.settle();
            for (int block = 0; block < 10; block++) client.walkEast(1.0);

            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(0, s.setbacks);
            assertEquals(EDGE.x + 10.0, s.furthestEast, 0.05);
        }
    }

    @ParameterizedTest
    @MethodSource("airborne")
    void aTowerOfBlocksOnlyTheClientHoldsGainsNoHeightOnTheServer(Withheld withheld, int late) throws Exception {
        try (var s = new Session(late)) {
            var client = new Client(s, START);
            s.settle();
            for (int level = 0; level < 6; level++) client.climb(withheld);
            for (int tick = 0; tick < 20; tick++) s.endTick();

            assertEquals(START.y, s.highest, "the server stood the player on a block it does not have");
            assertEquals(0, s.placesHandled);
        }
    }

    @Test
    void aPlayerSetBackWhileBridgingIsReturnedFromTheBlockTheServerDoesNotHaveWithoutAFlag() throws Exception {
        try (var s = new Session(6, EDGE, WEST, 90F)) {
            var client = new Client(s, EDGE);
            s.move(EDGE, true);
            s.endTick();
            s.settle();
            s.f.player.getSetbackTeleportUtil().executeForceResync("probe");
            client.place(new BlockPos(8, FLOOR_Y - 1, 0), Direction.EAST);
            s.endTick();
            client.accept();
            assertEquals(AIR, s.world(new BlockPos(9, FLOOR_Y - 1, 0)));
            assertTrue(s.f.player.compensatedWorld.holdsClientOnly());

            s.f.input(BACK);
            client.step(WEST, true);
            client.step(WEST, true);
            assertFalse(s.f.player.getSetbackTeleportUtil().isPendingSetback(), "the server has the step off the floor");
            client.step(WEST, true);
            assertTrue(s.f.player.getSetbackTeleportUtil().isPendingSetback(), "the client is resynced");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(2, s.setbacks);
            assertEquals(List.of(), s.groundPast(FLOOR_END, EDGE.y));

            for (int tick = 0; tick < 8; tick++) s.endTick();
            assertFalse(s.f.player.compensatedWorld.holdsClientOnly(), "the client applied the correction");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    @Test
    void aPlayerWhoseBucketTheServerDidNotFillIsReturnedToTheWaterItStillHasWithoutAFlag() throws Exception {
        try (var s = new Session(6, START, WEST, 90F)) {
            s.plains();
            s.f.player.compensatedWorld.updateBlock(FEET, WATER);
            for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            var client = new Client(s, START);
            s.settle();
            s.move(START, true);
            s.endTick();
            for (int use = 0; use < 9; use++) s.use();
            s.endTick();
            s.f.player.getInventory().inventory.setHeldItem(ItemUtil.modelItems().stack("minecraft:bucket", 1));
            s.sent();
            s.use();
            assertEquals(9, s.usesHandled, "the server returns from the tenth use of its window");
            assertEquals(WATER, s.world(FEET), "the server has the water");
            assertTrue(s.f.player.compensatedWorld.holdsClientOnly(), "the client filled its bucket: " + s.sent());

            s.f.input(BACK);
            client.step(WEST, true);
            assertTrue(s.f.player.getSetbackTeleportUtil().isPendingSetback(), "the client is resynced");
            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertEquals(START.x, s.furthestEast, "the server does not receive the step");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aJumpUnderAStillPredictedCeilingStopsAtTheCrawlingHeight(boolean sentMove) throws Exception {
        jumpUnderCeiling(0.0, sentMove);
    }

    @Test
    void aJumpPastThePredictedCeilingStillFlags() throws Exception {
        jumpUnderCeiling(0.01, true);
    }

    private void jumpUnderCeiling(double extra, boolean sentMove) throws Exception {
        try (var s = new Session(6)) {
            s.settle();
            if (!sentMove) {
                // A silent grounded tick requires the last reported position to have been grounded.
                s.move(START, true);
                s.endTick();
            }
            // A correction put the player below its own placement before the block acknowledgement.
            BlockPos ceiling = new BlockPos(0, FLOOR_Y + 1, 0);
            var world = s.f.player.compensatedWorld;
            world.holdClientOnly(ceiling, state("stone"), 1);
            world.handlePredictionConfirmation(1);
            int proof = s.f.player.lastTransactionSent.get();
            s.f.pongThrough(proof - 1);
            if (sentMove) s.move(START, true);
            s.endTick();
            assertEquals(Pose.SWIMMING, s.f.player.pose);
            assertEquals(AIR, s.world(ceiling));
            assertEquals(state("stone"), s.clientLevel(ceiling));

            s.f.input(JUMP);
            double rise = Math.min(0.42F, ceiling.getY() - START.y - 0.6F);
            Vec3 top = START.add(0, rise + extra, 0);
            s.move(top, false);
            s.endTick();
            assertEquals(AIR, s.world(ceiling));
            if (extra > 0) {
                assertTrue(s.flags.getOrDefault("Simulation", 0) > 0, s.flags.toString());
                return;
            }
            var simulation = s.f.player.checkManager.getSimulationProcessor();
            var jump = simulation.getLastPrediction();
            assertFalse(jump.isExempt());
            assertEquals(rise, jump.getLegacyLikePredictionVector().y, 1.0E-12);
            if (sentMove) {
                assertTrue(jump.isClientOnlyWorld());
                assertTrue(s.f.player.getSetbackTeleportUtil().isPendingSetback());
            }

            // The acknowledgement removes the ceiling, but the collision already zeroed the jump velocity.
            s.f.pongThrough(proof);
            assertEquals(AIR, s.clientLevel(ceiling));
            s.f.input(NO_KEYS);
            double fall = (0.0 - 0.08) * 0.98F;
            s.move(top.add(0, fall, 0), false);
            s.endTick();
            // The resync can exempt this move, so also check the prediction itself.
            assertEquals(fall, simulation.getLastPrediction().getLegacyLikePredictionVector().y, 1.0E-12);
            assertEquals(0, s.flags.getOrDefault("Simulation", 0), s.flags.toString());
            assertEquals(0, s.flags.getOrDefault("VerticalOffset", 0), s.flags.toString());
        }
    }

    @Test
    void anIdleTickAfterTheAcknowledgementRestoresStanding() throws Exception {
        try (var s = new Session(6)) {
            s.settle();
            BlockPos ceiling = new BlockPos(0, FLOOR_Y + 1, 0);
            var world = s.f.player.compensatedWorld;
            world.holdClientOnly(ceiling, state("stone"), 2);
            world.handlePredictionConfirmation(1);
            s.f.pongThrough(s.f.player.lastTransactionSent.get());
            s.move(START, true);
            s.endTick();
            assertEquals(Pose.SWIMMING, s.f.player.pose);

            world.handlePredictionConfirmation(2);
            s.f.pongThrough(s.f.player.lastTransactionSent.get());
            assertEquals(AIR, s.clientLevel(ceiling));
            assertEquals(Pose.SWIMMING, s.f.player.pose);
            s.endTick();
            assertEquals(Pose.STANDING, s.f.player.pose);
            assertTrue(s.flags.isEmpty(), s.flags.toString());
        }
    }

    /** A client that keeps moving in its own level. */
    static final class Client {
        /** Where each correction the client read put it. */
        final List<Vec3> corrected = new ArrayList<>();

        private final Session s;
        /** The floor the server has under the client. */
        private final double ground;

        Vec3 at;
        private double vx;
        private double vy;
        private double vz;
        private int turn = 1;
        private boolean stopped;

        Client(Session s, Vec3 at) {
            this.s = s;
            this.at = at;
            ground = at.y;
        }

        /**
         * One more block east: the use-on against the east face of the block the client stands on, sent while its
         * movement is withheld, then the walk onto the placed block.
         */
        void extend(Withheld withheld) {
            withhold(withheld);
            place(new BlockPos((int) Math.floor(at.x) - 1, FLOOR_Y - 1, 0), Direction.EAST);
            s.endTick();
            accept();
            walkEast(1.0);
        }

        /**
         * One more level: a jump and, once the feet are above the block over the one the client stands on, the use-on
         * that places it, sent while its movement is withheld; then the landing on the placed block.
         */
        void climb(Withheld withheld) {
            double top = at.y + 1.0;
            BlockPos support = new BlockPos((int) Math.floor(at.x), (int) Math.floor(at.y) - 1, (int) Math.floor(at.z));
            double velocity = 0.42F;
            boolean placed = false;
            s.f.input(JUMP);
            for (int moved = 0; moved < 40; moved++) {
                if (!placed && at.y >= top) {
                    placed = true;
                    withhold(withheld);
                    s.place(support, Direction.UP);
                    s.endTick();
                    SetBackData correction = accept();
                    if (correction != null) velocity = correction.getVelocity().y;
                }
                boolean landed = placed && at.y + velocity <= top;
                at = new Vec3(at.x, landed ? top : at.y + velocity, at.z);
                s.move(at, landed);
                s.endTick();
                if (moved == 0) s.f.input(NO_KEYS);
                velocity = (velocity - 0.08) * (double) 0.98F;
                if (landed) break;
            }
            for (int standing = 0; standing < 3; standing++) s.endTick();
        }

        /** The block under the client's west edge. */
        private BlockPos support() {
            return new BlockPos((int) Math.floor(at.x - HALF_WIDTH), (int) Math.floor(at.y) - 1, 0);
        }

        /** A use-on against the east face of the block the client stands on, then the walk onto the placed block. */
        void bridge() {
            place(support(), Direction.EAST);
            walkEast(1.0);
        }

        /**
         * A jump with a use-on on the top of the block the client stands on once the feet are clear of the block over
         * it, then the landing on the placed block.
         */
        void pillar() {
            pillar(support(), Direction.UP);
        }

        /** {@link #pillar()} with the use-on on {@code face} of {@code support}. */
        void pillar(BlockPos support, Direction face) {
            pillar(support, face, false);
        }

        /** {@link #pillar(BlockPos, Direction)}; {@code landing} sends the use-on in the tick the client lands. */
        void pillar(BlockPos support, Direction face, boolean landing) {
            double top = at.y + 1.0;
            vy = 0.42F;
            boolean placed = false;
            s.f.input(JUMP);
            for (int moved = 0; moved < 40; moved++) {
                if (!placed && (landing ? at.y >= top && at.y + vy <= top : at.y >= top + 0.1)) {
                    placed = true;
                    place(support, face);
                }
                boolean landed = placed && at.y + vy <= top;
                at = new Vec3(at.x, landed ? top : at.y + vy, at.z);
                s.move(at, landed);
                s.endTick();
                if (moved == 0) s.f.input(NO_KEYS);
                vy = (vy - 0.08) * (double) 0.98F;
                if (read()) {
                    fall();
                    return;
                }
                if (landed) break;
            }
            vy = 0;
        }

        /**
         * Stands until ClientLevel#handleBlockChangedAck has left the client no block of its own, then falls to the
         * floor the server has.
         */
        void drop() {
            var world = s.f.player.compensatedWorld;
            for (int tick = 0; (world.holdsClientOnly() || world.hasPendingBlockPredictions()) && tick < 2000; tick++) {
                s.endTick();
            }
            vy = (0 - 0.08) * (double) 0.98F;
            fall();
        }

        /** Stands until the client has read the correction written to it. */
        void await() {
            var teleports = s.f.player.getSetbackTeleportUtil();
            for (int tick = 0; teleports.isPendingSetback() && tick < 2000; tick++) {
                s.endTick();
                if (read()) fall();
            }
        }

        /** The client reads the correction written to it and comes to rest on the floor the server has. */
        void catchUp() {
            if (accept() != null) fall();
        }

        /** The correction the client took at the last tick's end; what it was doing ends there. */
        private boolean read() {
            SetBackData correction = s.taken();
            if (correction == null) return false;
            take(correction);
            s.f.input(NO_KEYS);
            return true;
        }

        /** LivingEntity#travel in the air from where a correction left the client, down to the floor. */
        private void fall() {
            s.f.input(NO_KEYS);
            for (int tick = 0; at.y > ground && tick < 200; tick++) {
                boolean landed = at.y + vy <= ground;
                at = new Vec3(at.x + vx, landed ? ground : at.y + vy, at.z + vz);
                s.move(at, landed);
                s.endTick();
                vx *= (double) 0.91F;
                vz *= (double) 0.91F;
                vy = (vy - 0.08) * (double) 0.98F;
                read();
            }
            vx = 0;
            vy = 0;
            vz = 0;
            // LocalPlayer#sendPosition sends the position a teleport left the client at unless it sent that one last.
            if (!at.equals(s.sentLast())) {
                s.move(at, true);
                s.endTick();
                read();
            }
        }

        private void withhold(Withheld withheld) {
            switch (withheld) {
                case GLIDE_START -> s.f.command(PlayerCommandAction.START_FLYING_WITH_ELYTRA);
                case REJECTED_MOVE -> {
                    s.move(new Vec3(at.x, at.y + 0.6, at.z), false);
                    s.endTick();
                }
                case PENDING_PLACEMENT -> {
                    place(new BlockPos(8, FLOOR_Y - 1, -1), Direction.UP);
                    s.f.input(FORWARD);
                    step(NORTH, FORWARD);
                    step(NORTH, FORWARD);
                    s.f.input(NO_KEYS);
                }
            }
        }

        /** A use-on at the middle of {@code face} of {@code support}, the look on it. */
        void place(BlockPos support, Direction face) {
            double x = support.getX() + 0.5 + 0.5 * face.getStepX() - at.x;
            double y = support.getY() + 0.5 + 0.5 * face.getStepY() - (at.y + 1.62F);
            double z = support.getZ() + 0.5 + 0.5 * face.getStepZ() - at.z;
            s.f.player.xRot = (float) Math.toDegrees(Math.atan2(-x, z));
            s.f.player.yRot = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
            s.place(support, face);
        }

        /** The client takes the position of the correction it reads. */
        SetBackData accept() {
            SetBackData correction = s.accept();
            if (correction != null) take(correction);
            return correction;
        }

        private void take(SetBackData correction) {
            at = correction.getTeleportData().getLocation();
            vx = correction.getVelocity().x;
            vy = correction.getVelocity().y;
            vz = correction.getVelocity().z;
            corrected.add(at);
        }

        /** Backwards from rest until the client rests {@code distance} east, the last two key ticks turned to end there. */
        void walkEast(double distance) {
            double goal = at.x + distance;
            stopped = false;
            s.f.input(BACK);
            for (int tick = 0; tick < 3 && !stopped; tick++) step(WEST, true);
            if (stopped) {
                fall();
                return;
            }
            float low = 0F;
            float high = 80F;
            for (int halving = 0; halving < 40; halving++) {
                float angle = (low + high) / 2F;
                if (restsAt(turn * angle) > goal) low = angle;
                else high = angle;
            }
            step(WEST + turn * low, true);
            if (!stopped) step(WEST - turn * low, true);
            turn = -turn;
            s.f.input(NO_KEYS);
            while (!stopped && vx * vx + vz * vz >= 9.0E-6) step(WEST, false);
            if (stopped) fall();
            vx = 0;
            vz = 0;
        }

        private double restsAt(float angle) {
            double x = at.x;
            double dx = vx;
            double dz = vz;
            for (int tick = 0; tick < 2 || dx * dx + dz * dz >= 9.0E-6; tick++) {
                Vec3 input =
                        tick == 0 ? input(WEST + angle, BACK) : tick == 1 ? input(WEST - angle, BACK) : Vec3.ZERO;
                dx += input.x;
                dz += input.z;
                x += dx;
                dx *= FRICTION;
                dz *= FRICTION;
            }
            return x;
        }

        void step(float yaw, boolean back) {
            step(yaw, back ? BACK : NO_KEYS);
        }

        /** LivingEntity#aiStep on the ground: the keys' input, the move, the block friction. */
        void step(float yaw, ServerboundPlayerInput keys) {
            if (vx * vx + vz * vz < 9.0E-6) {
                vx = 0;
                vz = 0;
            }
            Vec3 input = input(yaw, keys);
            double dx = vx + input.x;
            double dz = vz + input.z;
            at = new Vec3(at.x + dx, at.y, at.z + dz);
            vx = dx * FRICTION;
            vz = dz * FRICTION;
            s.f.player.xRot = yaw;
            s.move(at, true);
            s.endTick();
            stopped |= read();
        }

        private Vec3 input(float yaw, ServerboundPlayerInput keys) {
            return ClientMoveInput.of(s.f, keys, 1.0F, 0.1F, yaw);
        }
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
