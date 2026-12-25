package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A client at rest above the floor that sent no position for a tick, so its next move may skip that tick's gravity and
 * fall anywhere down to the floor. Entity#move sets onGround only when collision stops a downward move, so a move that
 * ends above the floor claims the ground falsely however far it could have fallen, and the server must not reset its
 * fall distance there.
 */
class JavaGroundClaimAboveFloorTest {
    private static final Vec3 HOVER = new Vec3(0.5, FLOOR_Y + 0.05, 0.5);
    /** Half of LivingEntity#travelInAir's first fall from rest: within the skipped tick's reach, short of the floor. */
    private static final Vec3 SHORT_OF_FLOOR = HOVER.add(0, -0.08 * 0.98F / 2, 0);

    /** The control: the first fall from rest stops on the floor and claims it. */
    @Test
    void aFallThatStopsOnTheFloorClaimsTheGround() throws Exception {
        try (var f = restingAfterAWithheldTick(HOVER)) {
            PredictionResult result = f.tick(new Vec3(HOVER.x, FLOOR_Y, HOVER.z), true);
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void aGroundClaimShortOfTheFloorReachesTheServerOffTheGround() throws Exception {
        try (var f = restingAfterAWithheldTick(HOVER)) {
            PacketReceiveEvent<ServerboundMovePlayer> move = f.move(SHORT_OF_FLOOR, true);
            f.tickEnd();
            PredictionResult result =
                    f.player.checkManager.getSimulationProcessor().getLastPrediction();

            assertRejected(result, "GroundSpoof");
            assertFalse(move.getPacket().onGround(), "the server received the claimed ground");
            assertEquals(
                    DesyncStatus.FALSE,
                    f.player.checkManager.getSimulationProcessor().getLastOnGround());
        }
    }

    /**
     * Entity#move keeps the player where it was when collision leaves a move within sqrt(1.0E-7), yet still sets
     * onGround, so LocalPlayer#sendPosition sends StatusOnly from above the floor.
     */
    @Test
    void aClipTheSetPosGuardDropsStillClaimsTheGround() throws Exception {
        Vec3 justAbove = new Vec3(0.5, FLOOR_Y + 1.0E-4, 0.5);
        try (var f = restingAfterAWithheldTick(justAbove)) {
            var status = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, true, false, false, false);
            PacketReceiveEvent<ServerboundMovePlayer> event = f.event(ServerboundPackets.MOVE_PLAYER, status);
            f.listener.onMovePlayer(event, f.player, status);
            f.tickEnd();

            assertTrue(event.getPacket().onGround(), "the server lost the ground");
            assertEquals(0, f.player.checkManager.getListener(NoFallExecutor.class).violations);
            assertEquals(
                    DesyncStatus.TRUE,
                    f.player.checkManager.getSimulationProcessor().getLastOnGround());
        }
    }

    private static final Vec3 FALL = new Vec3(0, -0.4, 0);

    @Test
    void anAirborneClaimOnTheFloorTheFallHitReachesTheServerOnTheGround() throws Exception {
        try (var f = falling()) {
            PacketReceiveEvent<ServerboundMovePlayer> move = f.move(new Vec3(HOVER.x, FLOOR_Y, HOVER.z), false);
            f.tickEnd();

            assertRejected(f.player.checkManager.getSimulationProcessor().getLastPrediction(), "GroundSpoof");
            assertTrue(move.getPacket().onGround(), "the server received the airborne claim");
        }
    }

    /** The whole fall past the floor: the client holds none, and the server lands the fall it makes there. */
    @Test
    void anAirborneFallPastTheFloorFlagsItsMovementAndReachesTheServerOnTheGround() throws Exception {
        try (var f = falling()) {
            PacketReceiveEvent<ServerboundMovePlayer> move = f.move(HOVER.add(0, FALL.y, 0), false);
            f.tickEnd();
            PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();

            assertRejected(result, "VerticalOffset");
            assertFalse(result.hasFlag(NoFallPseudo.class), describe(result));
            assertTrue(move.getPacket().onGround(), "the server received the airborne claim");
        }
    }

    @Test
    void anAirborneClaimNearTheFloorTheFallHitIsAFalseOne() throws Exception {
        for (double offset : new double[] {0.04, 0.002, -0.002, -0.2}) {
            try (var f = falling()) {
                PacketReceiveEvent<ServerboundMovePlayer> move =
                        f.move(new Vec3(HOVER.x, FLOOR_Y + offset, HOVER.z), false);
                f.tickEnd();
                assertRejected(f.player.checkManager.getSimulationProcessor().getLastPrediction(), "GroundSpoof");
                assertTrue(move.getPacket().onGround(), "the server received the airborne claim at " + offset);
            }
        }
    }

    /** ServerGamePacketListenerImpl#doCheckFallDamage never lands a player that repeats an airborne report. */
    @Test
    void aRepeatedAirborneHoverOverTheFloorStaysOnTheServersGround() throws Exception {
        for (double offset : new double[] {0.0015, 0.002, 0.01}) {
            try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
                f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
                f.place(HOVER, FALL);
                Vec3 above = new Vec3(HOVER.x, FLOOR_Y + offset, HOVER.z);
                for (int tick = 0; tick < 40; tick++) {
                    PacketReceiveEvent<ServerboundMovePlayer> move = f.move(above, false);
                    f.tickEnd();
                    String at = offset + " over the floor, tick " + tick;
                    assertFalse(move.isCancelled(), at);
                    assertRejected(f.player.checkManager.getSimulationProcessor().getLastPrediction(), "GroundSpoof");
                    assertTrue(move.getPacket().onGround(), "the server received the airborne claim " + at);
                }
            }
        }
    }

    /** Entity#move sets onGround from its own collision: a move that ends elsewhere made none, and is one wrong move. */
    @Test
    void anAirborneClaimOfAFlaggedFallRaisesOnlyItsMovementAndReachesTheServerOnTheGround() throws Exception {
        for (double offset : new double[] {0.04, 0.0125, 0.002, -0.002, -0.2}) {
            try (var f = falling()) {
                PacketReceiveEvent<ServerboundMovePlayer> move =
                        f.move(new Vec3(HOVER.x, FLOOR_Y + offset, HOVER.z), false);
                f.tickEnd();
                assertEquals(1, f.player.checkManager.getVerticalOffset().violations, "movement at " + offset);
                assertEquals(1, f.player.checkManager.getOffsetHandler().violations, "offset at " + offset);
                assertEquals(0, f.player.checkManager.getNoFallPseudo().violations, "ground claim at " + offset);
                assertTrue(move.getPacket().onGround(), "the server received the airborne claim at " + offset);
                assertEquals(
                        DesyncStatus.FALSE,
                        f.player.checkManager.getSimulationProcessor().getLastOnGround());
            }
        }
    }

    /**
     * Entity#move left the client in the air, so its next travel takes LivingEntity#getFrictionInfluencedSpeed's air
     * speed and falls on to the floor.
     */
    @Test
    void aClientLeftInTheAirByAFlaggedMoveLandsFromTheAir() throws Exception {
        try (var f = falling()) {
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            f.player.xRot = 0;
            double input = 0.02F * 0.98F;
            Vec3 above = new Vec3(HOVER.x, FLOOR_Y + 0.02, HOVER.z + input);
            PacketReceiveEvent<ServerboundMovePlayer> move = f.move(above, false);
            f.tickEnd();
            assertEquals(1, f.player.checkManager.getVerticalOffset().violations);
            assertTrue(move.getPacket().onGround(), "the server received the airborne claim");

            PredictionResult landing = f.tick(new Vec3(HOVER.x, FLOOR_Y, above.z + input * 0.91F + input), true);
            assertTrue(exact(landing), describe(landing));
            assertEquals(
                    DesyncStatus.TRUE,
                    f.player.checkManager.getSimulationProcessor().getLastOnGround());
        }
    }

    /** From the air over a floor within its reach, the next fall ends on that floor: a client still above it is not. */
    @Test
    void onlyTheFirstTickOffTheFloorStartsTheNextInTheAir() throws Exception {
        for (double step : new double[] {0, 0.001}) {
            try (var f = falling()) {
                for (int tick = 0; tick < 10; tick++) {
                    PacketReceiveEvent<ServerboundMovePlayer> move =
                            f.move(new Vec3(HOVER.x, FLOOR_Y + 0.02 - tick * step, HOVER.z), false);
                    f.tickEnd();
                    assertTrue(move.getPacket().onGround(), "tick " + tick);
                    assertEquals(
                            tick == 0 ? DesyncStatus.FALSE : DesyncStatus.TRUE,
                            f.player.checkManager.getSimulationProcessor().getLastOnGround(),
                            "tick " + tick);
                }
            }
        }
    }

    /** No Entity#move rises where every accepted one falls: that client is set back, not followed into the air. */
    @Test
    void aRiseFromAFallLeavesTheClientOnTheFloorItHit() throws Exception {
        try (var f = falling()) {
            f.place(HOVER.subtract(FALL), FALL);
            assertTrue(exact(f.tick(HOVER, false)));
            f.tick(HOVER.add(0, 0.05, 0), false);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertEquals(
                    DesyncStatus.TRUE,
                    f.player.checkManager.getSimulationProcessor().getLastOnGround());
        }
    }

    /**
     * The air keeps 0.91 of a player's speed, stone's friction 0.546 of it. A client held over the floor by its reports
     * keeps the ground's friction from its second tick there, and gets no jump.
     */
    @Test
    void anAirborneClientHeldOverTheFloorCoastsNoFurther() throws Exception {
        for (int period : new int[] {1, 2, 3}) {
            try (var f = falling()) {
                f.place(HOVER, new Vec3(0, FALL.y, 0.5));
                Vec3 at = HOVER;
                double speed = 0.5;
                int setback = -1;
                for (int tick = 0; tick < 10 && setback < 0; tick++) {
                    boolean lands = tick % period == period - 1 && period > 1;
                    at = new Vec3(at.x, FLOOR_Y + (lands ? 0 : 0.01), at.z + speed);
                    f.tick(at, lands);
                    if (f.player.getSetbackTeleportUtil().isPendingSetback()) setback = tick;
                    speed *= 0.91F;
                }
                assertEquals(2, setback, "one landing in " + period);
            }
        }
        try (var f = falling()) {
            f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));
            Vec3 above = new Vec3(HOVER.x, FLOOR_Y + 0.01, HOVER.z);
            f.tick(above, false);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            f.tick(above.add(0, 0.42F, 0), false);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** An accepted travel that ends on a floor on its way down is an Entity#move that landed there: the client may jump. */
    @Test
    void aClientThatLandsWithAnAcceptedMoveJumpsFromThatFloor() throws Exception {
        Vec3 high = HOVER.add(0, 1.35, 0);
        Vec3 landed = new Vec3(HOVER.x, FLOOR_Y, HOVER.z);
        try (var f = new JavaTickFixture();
                var ignored = JavaTickFixture.observeOnly()) {
            f.place(high, FALL);
            assertTrue(exact(f.tick(high.add(FALL), false)));
            f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));
            PredictionResult landing = f.tick(landed, true);
            assertRejected(landing, "VerticalOffset");
            assertTrue(landing.isAcceptedInPlaceOfSetback());
            PredictionResult jump = f.tick(landed.add(0, 0.42F, 0), false);
            assertTrue(exact(jump), describe(jump));
        }
        try (var f = new JavaTickFixture();
                var ignored = JavaTickFixture.observeOnly()) {
            f.place(high, FALL);
            assertTrue(exact(f.tick(high.add(FALL), false)));
            f.tick(landed.add(0, 0.01, 0), true);
            assertEquals(
                    DesyncStatus.FALSE,
                    f.player.checkManager.getSimulationProcessor().getLastOnGround());
        }
        try (var f = falling()) {
            f.place(high, FALL);
            assertTrue(exact(f.tick(high.add(FALL), false)));
            f.tick(landed, true);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertEquals(
                    DesyncStatus.FALSE,
                    f.player.checkManager.getSimulationProcessor().getLastOnGround());
        }
    }

    /** The air's 0.91 against stone's 0.546: a client that claims the ground above the floor does not glide on. */
    @Test
    void aClientThatClaimsTheGroundAboveTheFloorCoastsNoFurther() throws Exception {
        for (double offset : new double[] {0.0015, 0.005, 0.01}) {
            for (boolean alternating : new boolean[] {false, true}) {
                try (var f = falling()) {
                    f.place(HOVER, new Vec3(0, FALL.y, 0.5));
                    double z = HOVER.z, speed = 0.5;
                    int setback = -1;
                    for (int tick = 0; tick < 20 && setback < 0; tick++) {
                        z += speed;
                        f.tick(new Vec3(HOVER.x, FLOOR_Y + offset, z), !alternating || tick % 2 == 0);
                        if (f.player.getSetbackTeleportUtil().isPendingSetback()) setback = tick;
                        speed *= 0.91F;
                    }
                    assertEquals(2, setback, offset + " over the floor, alternating " + alternating);
                }
            }
        }
    }

    /** A key across or against the glide pushes the client there, not along: the ground's friction still slows it. */
    @Test
    void aKeyHeldBesideTheGlideCoastsNoFurther() throws Exception {
        for (boolean back : new boolean[] {false, true}) {
            try (var f = falling()) {
                f.input(new ServerboundPlayerInput(false, back, false, !back, false, false, false));
                f.player.xRot = 0;
                f.place(HOVER, new Vec3(0, FALL.y, 0.5));
                double x = HOVER.x, z = HOVER.z, across = 0, along = 0.5;
                int setback = -1;
                for (int tick = 0; tick < 20 && setback < 0; tick++) {
                    if (back) along -= 0.02F * 0.98F;
                    else across -= 0.02F * 0.98F;
                    x += across;
                    z += along;
                    f.tick(new Vec3(x, FLOOR_Y + 0.01, z), true);
                    if (f.player.getSetbackTeleportUtil().isPendingSetback()) setback = tick;
                    across *= 0.91F;
                    along *= 0.91F;
                }
                assertEquals(2, setback, "against " + back);
            }
        }
    }

    /**
     * A client on a floor the engine holds a little lower. LivingEntity#travelInAir reads the friction and the ground
     * before its move: the landing keeps the air's, and the first step onto stone keeps the ice's.
     */
    @Test
    void aFloorTheEngineHoldsLowerKeepsTheFrictionEachMoveStartedOn() throws Exception {
        for (boolean ice : new boolean[] {false, true}) {
            for (double height : new double[] {0.0015, 0.01}) {
                try (var f = falling()) {
                    if (ice) {
                        for (int x = -2; x <= 2; x++)
                            for (int z = -10; z < 0; z++)
                                f.player.compensatedWorld.updateBlock(
                                        new BlockPos(x, FLOOR_Y - 1, z), block("ice"));
                        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
                    }
                    f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
                    f.player.xRot = 0;
                    double y = 0.3, z = -2.3, fall = -0.25, speed = ice ? 0.4 : 0.28;
                    f.place(new Vec3(HOVER.x, FLOOR_Y + y, z), new Vec3(0, fall, speed));
                    boolean ground = false;
                    for (int tick = 0; tick < 14; tick++) {
                        float slip = ice && z < 0 ? 0.98F : 0.6F;
                        speed += (ground ? 0.1F * (0.21600002F / (slip * slip * slip)) : 0.02F) * 0.98F;
                        boolean lands = y + fall <= height;
                        y = lands ? height : y + fall;
                        z += speed;
                        f.tick(new Vec3(HOVER.x, FLOOR_Y + y, z), lands);
                        assertFalse(
                                f.player.getSetbackTeleportUtil().isPendingSetback(),
                                "ice " + ice + " height " + height + " tick " + tick);
                        speed *= ground ? slip * 0.91F : 0.91F;
                        fall = ((lands ? 0 : fall) - 0.08) * 0.98F;
                        ground = lands;
                    }
                }
            }
        }
    }

    /**
     * On a floor the engine holds a little lower a wall, a corner or the edge a sneaking client holds back from
     * (Player#maybeBackOffFromEdge) ends the walk: it goes less far and glides nowhere.
     */
    @Test
    void aWalkThatIsStoppedOnAFloorTheEngineHoldsLowerIsNoGlide() throws Exception {
        for (String stop : new String[] {"wall", "corner", "edge"})
            for (boolean ice : new boolean[] {false, true})
                for (double height : new double[] {0.0015, 0.01}) aStoppedWalk(stop, ice, height);
    }

    private static void aStoppedWalk(String stop, boolean ice, double height) throws Exception {
        boolean corner = stop.equals("corner"), edge = stop.equals("edge");
        try (var f = falling()) {
            for (int x = -3; x <= 6; x++) {
                for (int z = -4; z < 8; z++) {
                    String floor = edge && z >= 2 ? "air" : ice ? "ice" : "stone";
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), block(floor));
                    for (int y = 0; y < 3; y++)
                        if (z == 2 && !edge || corner && x == 1)
                            f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + y, z), block("stone"));
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            // LocalPlayer#modifyInput slows a sneaking client's keys to 0.3 and leaves two held keys their length.
            f.input(new ServerboundPlayerInput(true, false, corner, false, false, edge, false));
            f.player.xRot = 0;
            float slip = ice ? 0.98F : 0.6F;
            double input = 0.1F * (0.21600002F / (slip * slip * slip)) * 0.98F * (edge ? 0.3 : 1);
            double side = corner ? 0.1F * (0.21600002F / (slip * slip * slip)) / Math.sqrt(2) : 0;
            double x = 0.5, z = 0.5, vx = 0, vz = 0.12;
            f.place(new Vec3(x, FLOOR_Y, z), new Vec3(0, -0.0784, vz));
            for (int tick = 0; tick < 40; tick++) {
                vx += side;
                vz += corner ? side : input;
                double dx = Math.min(vx, 1 - 0.3F - x), dz = vz;
                if (edge) while (dz != 0 && z + dz - 0.3F >= 2) dz = Math.abs(dz) < 0.05 ? 0 : dz - 0.05;
                else dz = Math.min(vz, 2 - 0.3F - z);
                x += dx;
                z += dz;
                f.tick(new Vec3(x, FLOOR_Y + height, z), ice || tick % 2 == 0);
                assertFalse(
                        f.player.getSetbackTeleportUtil().isPendingSetback(),
                        stop + " ice " + ice + " height " + height + " tick " + tick);
                vx = dx == vx ? vx * slip * 0.91F : 0;
                vz = dz == vz ? vz * slip * 0.91F : 0;
            }
        }
    }

    private static int block(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }

    /** At the ground's own friction and input the claim gains no distance: only its height is counted. */
    @Test
    void aWalkClaimedAboveTheFloorIsNoGlide() throws Exception {
        try (var f = falling()) {
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            f.player.xRot = 0;
            f.place(HOVER, new Vec3(0, FALL.y, 0.1));
            double z = HOVER.z, speed = 0.1 + 0.02F * 0.98F;
            for (int tick = 0; tick < 40; tick++) {
                z += speed;
                f.tick(new Vec3(HOVER.x, FLOOR_Y + 0.0015, z), true);
                assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "tick " + tick);
                speed = speed * (0.6F * 0.91F) + 0.1F * 0.98F;
            }
        }
    }

    /** The honest landing one tick after a claim above the floor still falls through the air. */
    @Test
    void aLandingAfterAClaimAboveTheFloorKeepsTheAirsSpeed() throws Exception {
        try (var f = falling()) {
            f.place(HOVER, new Vec3(0, FALL.y, 0.1));
            f.tick(new Vec3(HOVER.x, FLOOR_Y + 0.01, HOVER.z + 0.1), true);
            double landed = HOVER.z + 0.1 + 0.1 * 0.91F;
            PredictionResult landing = f.tick(new Vec3(HOVER.x, FLOOR_Y, landed), true);
            assertTrue(exact(landing), describe(landing));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** The travel's own checks and the offset check: while one of them counts the move, its report is no second one. */
    @Test
    void anAirborneClaimIsRaisedWhereNoCheckCountsItsTravel() throws Exception {
        for (boolean travel : new boolean[] {false, true}) {
            for (boolean offset : new boolean[] {false, true}) {
                try (var f = falling()) {
                    f.player.checkManager.getVerticalOffset().setSwitchedOff(!travel);
                    f.player.checkManager.getOffsetHandler().setSwitchedOff(!offset);
                    PacketReceiveEvent<ServerboundMovePlayer> move =
                            f.move(new Vec3(HOVER.x, FLOOR_Y + 0.0125, HOVER.z), false);
                    f.tickEnd();
                    String counted = "travel " + travel + ", offset " + offset;
                    assertEquals(travel ? 1 : 0, f.player.checkManager.getVerticalOffset().violations, counted);
                    assertEquals(offset ? 1 : 0, f.player.checkManager.getOffsetHandler().violations, counted);
                    assertEquals(
                            travel || offset ? 0 : 1, f.player.checkManager.getNoFallPseudo().violations, counted);
                    assertTrue(move.getPacket().onGround(), counted);
                }
            }
        }
    }

    @Test
    void aRepeatedAirborneHoverOverTheFloorIsRaisedEveryTick() throws Exception {
        for (double offset : new double[] {0.0005, 0.0015, 0.01}) {
            try (var f = falling()) {
                for (int tick = 1; tick <= 40; tick++) {
                    PacketReceiveEvent<ServerboundMovePlayer> move =
                            f.move(new Vec3(HOVER.x, FLOOR_Y + offset, HOVER.z), false);
                    f.tickEnd();
                    double raised = f.player.checkManager.getOffsetHandler().violations
                            + f.player.checkManager.getNoFallPseudo().violations;
                    assertEquals(tick, raised, 1, offset + " over the floor");
                    assertTrue(move.getPacket().onGround(), offset + " over the floor, tick " + tick);
                }
            }
        }
    }

    /** A status-only packet reports the ground of a tick whose fall the client left out. */
    @Test
    void anAirborneStatusOverTheFloorRaisesOnlyItsMissingFall() throws Exception {
        try (var f = falling()) {
            var status = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, false, false, false, false);
            PacketReceiveEvent<ServerboundMovePlayer> event = f.event(ServerboundPackets.MOVE_PLAYER, status);
            f.listener.onMovePlayer(event, f.player, status);
            f.tickEnd();

            assertEquals(1, f.player.checkManager.getVerticalOffset().violations);
            assertEquals(0, f.player.checkManager.getNoFallPseudo().violations);
            assertEquals(0, f.player.checkManager.getListener(NoFallExecutor.class).violations);
            assertTrue(event.getPacket().onGround(), "the server received the airborne claim");
        }
    }

    /** Where no movement check flags the travel, the claim itself is raised. */
    @Test
    void anAirborneClaimOfAnUnflaggedFallIsRaised() throws Exception {
        for (double offset : new double[] {0, 0.0005, 0.0009}) {
            try (var f = falling()) {
                PacketReceiveEvent<ServerboundMovePlayer> move =
                        f.move(new Vec3(HOVER.x, FLOOR_Y + offset, HOVER.z), false);
                f.tickEnd();
                assertEquals(0, f.player.checkManager.getVerticalOffset().violations, "movement at " + offset);
                assertEquals(1, f.player.checkManager.getNoFallPseudo().violations, "ground claim at " + offset);
                assertTrue(move.getPacket().onGround(), "the server received the airborne claim at " + offset);
            }
        }
    }

    /** A sideways offset says nothing about a fall that ends on the floor it hit. */
    @Test
    void anAirborneClaimOnTheFloorIsRaisedBesideASidewaysOffset() throws Exception {
        try (var f = falling()) {
            PacketReceiveEvent<ServerboundMovePlayer> move = f.move(new Vec3(HOVER.x + 0.3, FLOOR_Y, HOVER.z), false);
            f.tickEnd();
            assertEquals(1, f.player.checkManager.getOffsetHandler().violations);
            assertEquals(1, f.player.checkManager.getNoFallPseudo().violations);
            assertTrue(move.getPacket().onGround(), "the server received the airborne claim");
        }
    }

    private static JavaTickFixture falling() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.place(HOVER, FALL);
        return f;
    }

    private static JavaTickFixture restingAfterAWithheldTick(Vec3 at) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.player.checkManager.getListener(NoFallExecutor.class).setEnabled(true);
        f.place(at, Vec3.ZERO);
        // LocalPlayer#sendPosition sends nothing for a tick that neither moves nor changes onGround.
        f.tickEnd();
        return f;
    }
}
