package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A remote player rides a boat that slides over the floor and turns every other tick. Each
 * ClientboundMoveEntityPacket.Rot restarts its InterpolationHandler toward the target it holds, and
 * InterpolationHandler#interpolate shifts that target after the boat only where the rider's box fits, which it does not
 * with the seat below the floor's top. Entity#stopRiding keeps the handler: once the boat is removed, the rider lerps
 * back to the seat it held when the turns began.
 */
class DismountedRiderPathTest {
    private static final int BOAT = 100;
    private static final int TARGET = 102;
    private static final int CART = 103;
    private static final float BOAT_YAW = -121.7833251953125F;
    /** The positions the server syncs the boat to, as {x, z}. */
    private static final double[][] BOAT_AT = {
        {-9.065092434518704, -9.25687382731951},
        {-8.049324303263461, -9.886270523684459},
        {-6.793354819177068, -10.6645023068005},
        {-5.311309691034978, -11.582816515343097}
    };
    private static final double SEAT_Y = 0.1875 - 0.6;
    private static final double EYE = 1.62;
    // The fixture loads the chunks up to here.
    private static final double LOADED_END = 32.0;
    private static final double EAST_Z = 4.5;
    private static final double TURNS_BEGAN = 28.5;
    /** The attacker's move before the attack, and its look in the tick of the attack. */
    private static final Vec3 ATTACKER = new Vec3(-9.195659075606557, FLOOR_Y, -9.066972861165482);

    /** Out of touch of the boat and its rider, which would push the attacker. */
    private static final Vec3 APART = new Vec3(-9.5, FLOOR_Y, -2.5);

    private static final float ATTACK_YAW = 594.55517578125F;
    private static final float ATTACK_PITCH = 13.516036033630371F;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRiderWhoseBoatIsRemovedLerpsBackToTheSeatItsTurnsBeganAt(ClientVersion version) throws Exception {
        try (var f = boatRemoved(version, FLOOR_Y)) {
            assertAt(BOAT_AT[2], FLOOR_Y, box(f));
            assertEquals(0, attack(f, ATTACKER, ATTACK_YAW, ATTACK_PITCH));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aLookAtTheBoatsLastSeatMisses(ClientVersion version) throws Exception {
        try (var f = boatRemoved(version, FLOOR_Y)) {
            Vec3 beyond = new Vec3(BOAT_AT[3][0] + 1.5, FLOOR_Y, BOAT_AT[3][1] - 1.5);
            double dx = BOAT_AT[3][0] - beyond.x;
            double dz = BOAT_AT[3][1] - beyond.z;
            // Over the box of the rider behind the last seat.
            float pitch = (float) Math.toDegrees(Math.atan2(EYE - SEAT_Y - 1.7, Math.hypot(dx, dz) - 0.3));
            assertTrue(attack(f, beyond, (float) Math.toDegrees(Math.atan2(-dx, dz)), pitch) > 0);
        }
    }

    /**
     * Over open air the rider's box fits at every shifted target, which follows the boat. A turn while the boat moves
     * restarts the measure at the seat and leaves the target one of the boat's three steps behind it; the next
     * interpolate, a third of the way back, takes a third of that off.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRiderWhoseShiftedTargetIsFreeFollowsTheBoat(ClientVersion version) throws Exception {
        try (var f = boatRemoved(version, FLOOR_Y + 3)) {
            double behind = 2.0 / 3.0 / 3.0;
            double[] left = {
                BOAT_AT[3][0] - behind * (BOAT_AT[3][0] - BOAT_AT[2][0]),
                BOAT_AT[3][1] - behind * (BOAT_AT[3][1] - BOAT_AT[2][1])
            };
            assertAt(left, FLOOR_Y + 3, box(f));
        }
    }

    /** The pick of the tick that handles the removal comes before the rider's own tick. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void theRiderIsOnItsSeatUntilItsNextTickAndThenAStepOnItsWayBack(ClientVersion version) throws Exception {
        try (var f = riding(version, FLOOR_Y)) {
            removeBoat(f);
            assertAt(BOAT_AT[3], FLOOR_Y, box(f));
            f.tickEnd();
            // The turn two ticks ago left one more step, the last of three, which lands on the target.
            assertAt(BOAT_AT[2], FLOOR_Y, box(f));
        }
    }

    /**
     * The boat goes on out of the loaded chunks, where ClientLevel#tickEntities ticks neither it nor its rider. The
     * rider holds its last seat there and its handler stands still, but every turn restarts it toward the target it
     * holds: once the boat is removed, the rider leaves the held seat for the seat its turns began at.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRiderOnAHeldSeatLerpsBackToTheSeatItsTurnsBeganAt(ClientVersion version) throws Exception {
        try (var f = eastbound(version)) {
            leaveLoadedChunks(f);
            SimpleCollisionBox held = box(f);
            double x = LOADED_END + 1;
            for (int i = 0; i < 5; i++) {
                turn(f, 40 + i);
                sync(f, new double[] {x += 1.5, EAST_Z}, FLOOR_Y);
                f.tickEnd();
                f.tickEnd();
                assertAt(new double[] {centerX(held), EAST_Z}, FLOOR_Y, box(f));
            }
            turn(f, 50);
            removeBoat(f);
            for (int left = 3; left > 0; left--) {
                double toGo = left / 3.0;
                assertAt(new double[] {TURNS_BEGAN + toGo * (centerX(held) - TURNS_BEGAN), EAST_Z}, FLOOR_Y, box(f));
                f.tickEnd();
            }
            assertAt(new double[] {TURNS_BEGAN, EAST_Z}, FLOOR_Y, box(f));

            Vec3 attacker = new Vec3(TURNS_BEGAN, FLOOR_Y, EAST_Z + 2);
            assertEquals(0, attack(f, attacker, 180, 35));
            // The held seat is in reach, and nobody sits on it.
            Vec3 atSeat = new Vec3(centerX(held), FLOOR_Y, EAST_Z + 2);
            assertTrue(centerX(held) - TURNS_BEGAN > 2);
            assertTrue(attack(f, atSeat, 180, 35) > 0);
        }
    }

    /** The tick that takes the boat out of the loaded chunks still ran the rider's Entity#rideTick. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void theHandlerStepsInTheTickThatTakesItsBoatOutOfTheLoadedChunks(ClientVersion version) throws Exception {
        try (var f = eastbound(version)) {
            int stepsLeft = 3 - leaveLoadedChunks(f);
            double seat = centerX(box(f));
            removeBoat(f);
            f.tickEnd();
            assertAt(new double[] {seat + (TURNS_BEGAN - seat) / stepsLeft, EAST_Z}, FLOOR_Y, box(f));
        }
    }

    /** Entity#stopRiding and Entity#startRiding in one tick leave the handler and its previous position alone. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRiderThatLeavesAndMountsInOneTickKeepsItsHandler(ClientVersion version) throws Exception {
        try (var seated = riding(version, FLOOR_Y + 3);
                var remounted = riding(version, FLOOR_Y + 3)) {
            remounted.setPassengers(BOAT, List.of());
            remounted.pongThrough(remounted.player.lastTransactionSent.get());
            remounted.setPassengers(BOAT, List.of(TARGET));
            remounted.pongThrough(remounted.player.lastTransactionSent.get());
            for (JavaTickFixture f : List.of(seated, remounted)) {
                turn(f, -110);
                f.tickEnd();
                removeBoat(f);
                for (int tick = 0; tick < 3; tick++) f.tickEnd();
            }
            assertEquals(centerX(box(seated)), centerX(box(remounted)), 1.0E-6);
            assertEquals(box(seated).minZ, box(remounted).minZ, 1.0E-6);
        }
    }

    /** A rider of the local player's own boat leaves it with its handler too. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRiderThatLeavesTheLocalPlayersBoatLerpsBackToTheSeatItsTurnsBeganAt(ClientVersion version)
            throws Exception {
        try (var f = eastbound(version)) {
            f.setPassengers(BOAT, List.of(TARGET, f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            SimpleCollisionBox turnsBegan = box(f).copy();
            double x = TURNS_BEGAN;
            for (int i = 0; i < 3; i++) {
                turn(f, 10 + i);
                sync(f, new double[] {x += 0.75, EAST_Z}, FLOOR_Y);
                f.rideTick();
                f.rideTick();
            }
            assertTrue(centerX(box(f)) - centerX(turnsBegan) > 1.5);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            assertEquals(centerX(turnsBegan), centerX(box(f)), 1.0E-6);
            assertEquals(turnsBegan.minY, box(f).minY, 1.0E-6);
            assertEquals(turnsBegan.minZ, box(f).minZ, 1.0E-6);
        }
    }

    /** The passenger packets that take the local player and the rider behind it off one boat within a client tick. */
    private enum Leaving {
        PLAYER_THEN_RIDER,
        RIDER_THEN_PLAYER,
        TOGETHER,
        PLAYER_THEN_BOAT_REMOVED
    }

    /**
     * Entity#stopRiding moves nothing and keeps the handler, so the order in which the local player and the rider leave
     * the boat within one tick does not matter: the rider's next tick lerps back to the seat its turns began at.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRiderThatLeavesInTheTickTheLocalPlayerDoesLerpsBackToTheSeatItsTurnsBeganAt(ClientVersion version)
            throws Exception {
        for (Leaving leaving : Leaving.values()) {
            try (var f = eastbound(version)) {
                f.setPassengers(BOAT, List.of(TARGET, f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                f.rideTick();
                SimpleCollisionBox turnsBegan = box(f).copy();
                double x = TURNS_BEGAN;
                for (int i = 0; i < 5; i++) {
                    turn(f, 10 + i);
                    sync(f, new double[] {x += 0.75, EAST_Z}, FLOOR_Y);
                    f.rideTick();
                    f.rideTick();
                }
                SimpleCollisionBox held = box(f).copy();
                if (leaving == Leaving.RIDER_THEN_PLAYER) f.setPassengers(BOAT, List.of(f.player.entityID));
                else if (leaving != Leaving.TOGETHER) f.setPassengers(BOAT, List.of(TARGET));
                f.pongThrough(f.player.lastTransactionSent.get());
                if (leaving == Leaving.PLAYER_THEN_BOAT_REMOVED) removeBoat(f);
                else f.setPassengers(BOAT, List.of());
                f.pongThrough(f.player.lastTransactionSent.get());
                assertEquals(held.toString(), box(f).toString(), leaving + " moves nothing");
                f.tickEnd();
                assertEquals(centerX(turnsBegan), centerX(box(f)), 1.0E-6, leaving.toString());
                assertEquals(turnsBegan.minY, box(f).minY, 1.0E-6, leaving.toString());
                assertEquals(turnsBegan.minZ, box(f).minZ, 1.0E-6, leaving.toString());

                double z = (turnsBegan.minZ + turnsBegan.maxZ) / 2.0 + 2;
                assertEquals(0, attack(f, new Vec3(centerX(turnsBegan), FLOOR_Y, z), 180, 35), leaving.toString());
                // The seat it left is in reach, and nobody sits on it.
                assertTrue(centerX(held) - centerX(turnsBegan) > 2);
                assertTrue(attack(f, new Vec3(centerX(held), FLOOR_Y, z), 180, 35) > 0, leaving.toString());
            }
        }
    }

    /**
     * From 26.3 the server syncs a rider's own position before the passenger list without it. The rider's
     * SteppedInterpolationHandler takes that step in the tick after Entity#stopRiding, and from 26.4 a third of it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aRiderSyncedBeforeItLeavesStepsThereInItsNextTick(ClientVersion version) throws Exception {
        try (var f = eastbound(version)) {
            double seat = centerX(box(f));
            Vec3d beside = new Vec3d(TURNS_BEGAN - 1.5, FLOOR_Y, EAST_Z);
            var packet = new ClientboundEntityPositionSync(
                    TARGET,
                    new PositionPath.Stepped(List.of(new PositionPath.Step(beside, 1))),
                    20.0F,
                    0.0F,
                    true);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            f.setPassengers(BOAT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(seat, centerX(box(f)), 1.0E-6);
            f.tickEnd();
            double step = version == ClientVersion.V_26_3 ? 1.0 : 1.0 / 3.0;
            assertEquals(seat + step * (beside.x() - seat), centerX(box(f)), 1.0E-6);
        }
    }

    /**
     * A rider that spawned three blocks from its boat turns while it rides, after it left, or both. The codec base stays
     * where it spawned, and a turn's target is the rider's own position or the running target, so it stays on its seat.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {
                "V_1_21", "V_1_21_2", "V_1_21_4", "V_1_21_5", "V_1_21_6", "V_1_21_9", "V_1_21_11", "V_26_1", "V_26_2",
                "V_26_3", "V_26_4"
            })
    void aTurnLeavesARiderOnItsSeatWhereverItSpawned(ClientVersion version) throws Exception {
        for (boolean own : new boolean[] {true, false}) {
            // The ticks from the last turn to the dismount and from there to the next turn; -1 for no such turn.
            for (int before = -1; before <= 3; before++) {
                for (int after = -1; after <= 3; after++) aTurnedRiderStays(version, own, before, after);
            }
        }
    }

    private static void aTurnedRiderStays(ClientVersion version, boolean own, int before, int after) throws Exception {
        String name = (own ? "the local player's boat" : "another boat") + ", " + before + " before, " + after + " after";
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.observer = new PlayerObserver() {};
            f.input(NONE);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            Vec3 boat = new Vec3(4.5, FLOOR_Y, 0.5);
            f.player.packetEntityReplication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, boat, 0, 0, 0, -1);
            addRemotePlayer(f, TARGET, boat.add(0, 0, 3), GameMode.SURVIVAL);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.setPassengers(BOAT, own ? List.of(TARGET, f.player.entityID) : List.of(TARGET));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 4; tick++) ownTick(f, own);
            SimpleCollisionBox seat = box(f).copy();
            if (before >= 0) turn(f, 20);
            for (int tick = 0; tick < before; tick++) ownTick(f, own);
            f.setPassengers(BOAT, own ? List.of(f.player.entityID) : List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < after; tick++) ownTick(f, own);
            if (after >= 0) turn(f, 25);
            for (int tick = 0; tick < 4; tick++) {
                ownTick(f, own);
                assertEquals(centerX(seat), centerX(box(f)), 1.0E-6, name);
                assertEquals(seat.minY, box(f).minY, 1.0E-6, name);
                assertEquals(seat.minZ, box(f).minZ, 1.0E-6, name);
            }
        }
    }

    /**
     * The local player leaves its boat and a rider stays on it. The rider's next turn starts at the seat, so it pushes
     * from there.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_5", "V_1_21_9", "V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void aRiderTheLocalPlayerLeavesTurnsOnItsSeat(ClientVersion version) throws Exception {
        for (boolean turnsOn : new boolean[] {false, true}) {
            for (int idle = 4; idle < 8; idle++) {
                for (boolean switches : new boolean[] {false, true}) {
                    aStayingRiderTurns(version, turnsOn, idle, switches, false);
                    aStayingRiderTurns(version, turnsOn, idle, switches, true);
                }
            }
        }
    }

    /** The local player leaves the seat in front or behind for the floor, or straight for a minecart. */
    private static void aStayingRiderTurns(
            ClientVersion version, boolean turnsOn, int idle, boolean switches, boolean inFront) throws Exception {
        for (Vec3 spawned : List.of(new Vec3(0, 0, 3), new Vec3(0, 0, 60))) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                f.player.observer = new PlayerObserver() {};
                f.input(NONE);
                f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
                Vec3 boat = new Vec3(4.5, FLOOR_Y, 0.5);
                f.player.packetEntityReplication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, boat, 0, 0, 0, -1);
                addRemotePlayer(f, TARGET, boat.add(spawned), GameMode.SURVIVAL);
                f.player.packetEntityReplication.addEntity(
                        CART, EntityTypeIds.MINECART, boat.add(0, 0, -4), 0, 0, 0, -1);
                f.pongThrough(f.player.lastTransactionSent.get());
                f.setPassengers(
                        BOAT, inFront ? List.of(f.player.entityID, TARGET) : List.of(TARGET, f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int tick = 0; tick < 4; tick++) f.rideTick();
                if (turnsOn) turn(f, 10);
                f.setPassengers(switches ? CART : BOAT, List.of(switches ? f.player.entityID : TARGET));
                f.pongThrough(f.player.lastTransactionSent.get());
                // Alone in the boat the rider sits in its middle, and a turn before that aims at its seat before.
                for (int tick = 0; tick < idle; tick++) ownTick(f, switches);
                var rider = f.player.compensatedEntities.getEntity(TARGET);
                SimpleCollisionBox seat = f.player.compensatedEntities.currentMovementBox(rider).copy();
                for (int turn = 0; turn < 3; turn++) {
                    // The client can answer the ping ahead of the turn's bundle before the one behind it.
                    int sent = sendTurn(f, 20 + turn);
                    for (int answered = sent - 2; answered <= sent; answered++) {
                        f.pongThrough(answered);
                        assertEquals(
                                seat.toString(),
                                f.player.compensatedEntities.untrackedRiderPushBox(rider).toString(),
                                "turn " + turn + " after " + idle + " ticks, answered " + (answered - sent)
                                        + ", turns on the ride " + turnsOn + ", switches " + switches
                                        + ", in front " + inFront
                                        + ", spawned " + spawned);
                    }
                    ownTick(f, switches);
                }
            }
        }
    }

    /**
     * Before 26.3 the Rot of a passenger comes from its Entity#rideTick, so the boat below it ticked, whether the engine
     * holds the chunk under the boat or not. The ride ticks end the other rider's path, and it pushes from its seat once
     * the local player left. From 26.3 LocalPlayer#sendChanges sends the Rot of a boat that did not tick too, and the
     * path ends only where the chunk ticks.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_2", "V_1_21_5", "V_1_21_9", "V_1_21_11", "V_26_2", "V_26_3"})
    void aRotShowsTheTickOfABoatInAnUnknownChunk(ClientVersion version) throws Exception {
        for (int known = 0; known < 3; known++) {
            boolean held = known == 0;
            boolean rot = known < 2;
            boolean ends = held || rot && version != ClientVersion.V_26_3;
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                f.player.observer = new PlayerObserver() {};
                f.input(NONE);
                f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
                Vec3 boat = new Vec3(4.5, FLOOR_Y, 0.5);
                f.player.packetEntityReplication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, boat, 0, 0, 0, -1);
                addRemotePlayer(f, TARGET, boat.add(0, 0, 60), GameMode.SURVIVAL);
                f.setPassengers(BOAT, List.of(f.player.entityID, TARGET));
                f.pongThrough(f.player.lastTransactionSent.get());
                var world = f.player.compensatedWorld;
                var chunk = world.getChunk(0, 0);
                turn(f, 10);
                assertTrue(
                        f.player.compensatedEntities.getEntity(TARGET).newPacketLocation.hasActiveInterpolationTarget(),
                        "the turn began no path");
                if (!held) world.removeChunkLater(0, 0, f.player.lastTransactionSent.get());
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int tick = 0; tick < 4; tick++) {
                    if (rot) f.rideTick();
                    else f.tickEnd();
                }
                var rider = f.player.compensatedEntities.getEntity(TARGET);
                assertEquals(
                        !ends,
                        rider.newPacketLocation.hasActiveInterpolationTarget(),
                        "chunk held " + held + ", Rot " + rot);
                if (!held) world.putChunk(0, 0, chunk);
                f.setPassengers(BOAT, List.of(TARGET));
                f.pongThrough(f.player.lastTransactionSent.get());
                f.tickEnd();
                if (ends) {
                    assertEquals(
                            f.player.compensatedEntities.currentMovementBox(rider).toString(),
                            f.player.compensatedEntities.untrackedRiderPushBox(rider).toString());
                }
            }
        }
    }

    /** A rider that is no player ticks with a boat in a ticking chunk: ClientLevel#tickPassenger. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRotShowsTheTickOfAMobInTheSameBoat(ClientVersion version) throws Exception {
        assertFalse(pathLeft(version, false, true, false), "chunk known");
        assertFalse(pathLeft(version, true, true, false), "chunk unknown");
    }

    /** ClientLevel#tickPassenger reaches the local player only through every vehicle below it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRotShowsTheTickOfEachVehicleBelowThePlayer(ClientVersion version) throws Exception {
        assertFalse(pathLeft(version, false, false, true), "chunk known");
        assertFalse(pathLeft(version, true, false, true), "chunk unknown");
    }

    /** A Rot shows nothing of a mob whose own column is another one than those of the vehicles below the player. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRotDoesNotShowTheTickOfAMobInAnotherUnknownColumn(ClientVersion version) throws Exception {
        for (boolean unknown : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                f.player.observer = new PlayerObserver() {};
                f.input(NONE);
                f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
                Vec3 at = new Vec3(4.5, FLOOR_Y, 0.2);
                f.player.packetEntityReplication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at, 0, 0, 0, -1);
                f.player.packetEntityReplication.addEntity(TARGET, EntityTypeIds.COW, at, 0, 0, 0, -1);
                f.setPassengers(BOAT, List.of(f.player.entityID, TARGET));
                f.pongThrough(f.player.lastTransactionSent.get());
                f.rideTick();
                turn(f, 10);
                var cow = f.player.compensatedEntities.getEntity(TARGET);
                assertTrue(cow.clientPhysicalPosition.z < 0, "the cow sits in the boat's column");
                if (unknown) {
                    f.player.compensatedWorld.removeChunkLater(0, 0, f.player.lastTransactionSent.get());
                    f.player.compensatedWorld.removeChunkLater(0, -1, f.player.lastTransactionSent.get());
                }
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int tick = 0; tick < 4; tick++) f.rideTick();
                assertEquals(unknown, cow.newPacketLocation.hasActiveInterpolationTarget());
            }
        }
    }

    /** The Rot shows the tick of the vehicle in the second seat, and with it that of the chunk that seat is in. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRotShowsTheTickOfAMobInTheChunkOfAVehicleAboveTheRoot(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.observer = new PlayerObserver() {};
            f.input(NONE);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            Vec3 at = new Vec3(4.5, FLOOR_Y, 0.2);
            var replication = f.player.packetEntityReplication;
            replication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at, 0, 0, 0, -1);
            replication.addEntity(BOAT + 50, EntityTypeIds.PIG, at, 0, 0, 0, -1);
            replication.addEntity(BOAT + 51, EntityTypeIds.ARMOR_STAND, at, 0, 0, 0, -1);
            replication.addEntity(TARGET, EntityTypeIds.COW, at, 0, 0, 0, -1);
            f.setPassengers(BOAT, List.of(BOAT + 50, BOAT + 51));
            f.setPassengers(BOAT + 51, List.of(f.player.entityID, TARGET));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.rideTick();
            var entities = f.player.compensatedEntities;
            assertTrue(entities.getEntity(BOAT + 51).clientPhysicalPosition.z < 0, "the stand is in the boat's chunk");
            assertTrue(entities.getEntity(TARGET).clientPhysicalPosition.z < 0, "the cow is in the boat's chunk");
            turn(f, 10);
            f.player.compensatedWorld.removeChunkLater(0, 0, f.player.lastTransactionSent.get());
            f.player.compensatedWorld.removeChunkLater(0, -1, f.player.lastTransactionSent.get());
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 4; tick++) f.rideTick();
            assertFalse(entities.getEntity(TARGET).newPacketLocation.hasActiveInterpolationTarget());
        }
    }

    /** A player ticks in any chunk (Player#isAlwaysTicking), so a Rot from its back shows nothing of a mob beside. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRotShowsNoTickOfAMobOnAPlayer(ClientVersion version) throws Exception {
        for (boolean unknown : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                f.player.observer = new PlayerObserver() {};
                f.input(NONE);
                f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
                Vec3 at = new Vec3(4.5, FLOOR_Y, 4.5);
                addRemotePlayer(f, BOAT, at, GameMode.SURVIVAL);
                f.player.packetEntityReplication.addEntity(TARGET, EntityTypeIds.COW, at, 0, 0, 0, -1);
                f.setPassengers(BOAT, List.of(f.player.entityID, TARGET));
                f.pongThrough(f.player.lastTransactionSent.get());
                turn(f, 10);
                if (unknown) f.player.compensatedWorld.removeChunkLater(0, 0, f.player.lastTransactionSent.get());
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int tick = 0; tick < 4; tick++) f.rideTick();
                var cow = f.player.compensatedEntities.getEntity(TARGET);
                assertEquals(unknown, cow.newPacketLocation.hasActiveInterpolationTarget());
            }
        }
    }

    /** An entity beside the boat ticks by its own chunk: ClientLevel#tickEntities. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aRotShowsNoTickOfAnEntityBesideTheBoat(ClientVersion version) throws Exception {
        for (boolean unknown : new boolean[] {false, true}) {
            try (var f = new JavaTickFixture()) {
                JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
                f.player.observer = new PlayerObserver() {};
                f.input(NONE);
                f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
                var replication = f.player.packetEntityReplication;
                replication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, new Vec3(4.5, FLOOR_Y, 0.5), 0, 0, 0, -1);
                replication.addEntity(TARGET, EntityTypeIds.COW, new Vec3(4.5, FLOOR_Y, 4.5), 0, 0, 0, -1);
                f.setPassengers(BOAT, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                turn(f, 10);
                if (unknown) f.player.compensatedWorld.removeChunkLater(0, 0, f.player.lastTransactionSent.get());
                f.pongThrough(f.player.lastTransactionSent.get());
                for (int tick = 0; tick < 4; tick++) f.rideTick();
                assertEquals(
                        unknown,
                        f.player
                                .compensatedEntities
                                .getEntity(TARGET)
                                .newPacketLocation
                                .hasActiveInterpolationTarget());
            }
        }
    }

    /** Whether the other rider's path still runs after four ride ticks with their Rots. */
    private static boolean pathLeft(ClientVersion version, boolean unknown, boolean mob, boolean stacked) throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.player.observer = new PlayerObserver() {};
            f.input(NONE);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            Vec3 at = new Vec3(4.5, FLOOR_Y, 0.5);
            var replication = f.player.packetEntityReplication;
            int seat = stacked ? BOAT + 50 : BOAT;
            replication.addEntity(BOAT, stacked ? EntityTypeIds.ITEM_DISPLAY : EntityTypeIds.OAK_BOAT, at, 0, 0, 0, -1);
            if (stacked) replication.addEntity(seat, EntityTypeIds.ARMOR_STAND, at, 0, 0, 0, -1);
            if (mob) replication.addEntity(TARGET, EntityTypeIds.COW, at, 0, 0, 0, -1);
            else addRemotePlayer(f, TARGET, at.add(0, 0, 60), GameMode.SURVIVAL);
            if (stacked) f.setPassengers(BOAT, List.of(seat));
            f.setPassengers(seat, List.of(f.player.entityID, TARGET));
            f.pongThrough(f.player.lastTransactionSent.get());
            var world = f.player.compensatedWorld;
            turn(f, 10);
            assertTrue(
                    f.player.compensatedEntities.getEntity(TARGET).newPacketLocation.hasActiveInterpolationTarget(),
                    "the turn began no path");
            if (unknown) world.removeChunkLater(0, 0, f.player.lastTransactionSent.get());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getEntity(TARGET).getRiding() != null);
            for (int tick = 0; tick < 4; tick++) f.rideTick();
            return f.player
                    .compensatedEntities
                    .getEntity(TARGET)
                    .newPacketLocation
                    .hasActiveInterpolationTarget();
        }
    }

    private static void ownTick(JavaTickFixture f, boolean rides) {
        if (rides) f.rideTick();
        else f.tickEnd();
    }

    /**
     * ClientPacketListener#handleEntityPositionSync snaps an entity over 64 blocks from its Entity#position, which for a
     * rider is its seat. A rider carried further than that from where it mounted still interpolates to a sync beside its
     * vehicle, and stands on its seat until the tick after it leaves.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aRiderCarriedFarFromWhereItMountedInterpolatesToASyncBesideIt(ClientVersion version) throws Exception {
        try (var f = eastbound(version, new Vec3(TURNS_BEGAN - 100, FLOOR_Y, EAST_Z))) {
            double seat = centerX(box(f));
            assertEquals(TURNS_BEGAN, seat, 2.0);
            Vec3d beside = new Vec3d(TURNS_BEGAN - 1.5, FLOOR_Y, EAST_Z);
            sync(f, TARGET, beside);
            f.setPassengers(BOAT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(seat, centerX(box(f)), 1.0E-6);
            f.tickEnd();
            double step = version == ClientVersion.V_26_3 ? 1.0 : 1.0 / 3.0;
            assertEquals(seat + step * (beside.x() - seat), centerX(box(f)), 1.0E-6);
        }
    }

    /**
     * The 64 blocks of ClientPacketListener#handleEntityPositionSync count from the seat, wherever the rider mounted
     * from: just inside them the rider is still on its seat when it leaves, just outside it stands on the synced place.
     * A hit where the client does not show it flags.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,63.9", "V_26_2,63.9", "V_26_3,63.9", "V_26_4,63.9",
        "V_1_21_11,64.1", "V_26_2,64.1", "V_26_3,64.1", "V_26_4,64.1"
    })
    void aSyncSnapsARiderOnlyPast64BlocksFromItsSeat(ClientVersion version, double distance) throws Exception {
        boolean snaps = distance > 64;
        // The place it mounted from is on the other side of the limit.
        Vec3 mountedFrom = new Vec3(TURNS_BEGAN, FLOOR_Y + (snaps ? 64 : -64), EAST_Z);
        for (boolean atSeat : new boolean[] {true, false}) {
            try (var f = eastbound(version, mountedFrom)) {
                double seat = box(f).minY;
                double x = centerX(box(f));
                double synced = seat + distance;
                sync(f, TARGET, new Vec3d(x, synced, EAST_Z));
                f.setPassengers(BOAT, List.of());
                f.pongThrough(f.player.lastTransactionSent.get());
                assertEquals(snaps ? synced : seat, box(f).minY, 1.0E-6);
                Vec3 attacker = new Vec3(x, atSeat ? seat : synced, EAST_Z + 2);
                double flags = attack(f, attacker, 180, 35);
                if (atSeat == snaps) assertTrue(flags > 0, "a hit where the client does not show it");
                else assertEquals(0, flags);
            }
        }
    }

    private static void sync(JavaTickFixture f, int entity, Vec3d position) {
        var path = new PositionPath.Stepped(List.of(new PositionPath.Step(position, 1)));
        var packet = new ClientboundEntityPositionSync(entity, path, 20.0F, 0.0F, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** The target on a boat that rests in the last loaded chunk. */
    private static JavaTickFixture eastbound(ClientVersion version) throws Exception {
        return eastbound(version, new Vec3(TURNS_BEGAN, FLOOR_Y, EAST_Z));
    }

    /** {@link #eastbound(ClientVersion)} with the target mounting from {@code mountedFrom}. */
    private static JavaTickFixture eastbound(ClientVersion version, Vec3 mountedFrom) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.observer = new PlayerObserver() {};
        for (int x = 24; x < LOADED_END; x++) {
            for (int z = 0; z < 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.input(NONE);
        f.place(new Vec3(TURNS_BEGAN, FLOOR_Y, EAST_Z + 2), new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        Vec3 start = new Vec3(TURNS_BEGAN, FLOOR_Y, EAST_Z);
        f.player.packetEntityReplication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, start, 0, 0, 0, -1);
        f.player.packetEntityReplication.addEntity(TARGET, EntityTypeIds.PLAYER, mountedFrom, 0, 0, 0, -1);
        f.setPassengers(BOAT, List.of(TARGET));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tickEnd();
        return f;
    }

    /** Slides the boat east with a turn every other tick; the ride ticks the client ran since the last turn. */
    private static int leaveLoadedChunks(JavaTickFixture f) {
        double x = TURNS_BEGAN;
        int packedYaw = 10;
        while (true) {
            turn(f, packedYaw++);
            sync(f, new double[] {x += 0.75, EAST_Z}, FLOOR_Y);
            for (int rideTicks = 1; rideTicks <= 2; rideTicks++) {
                f.tickEnd();
                if (!f.player.compensatedEntities.isTicking(
                        f.player.compensatedEntities.getEntity(BOAT))) return rideTicks;
            }
            assertTrue(x < LOADED_END + 4, "the boat never left the loaded chunks");
        }
    }

    private static double centerX(SimpleCollisionBox box) {
        return (box.minX + box.maxX) / 2.0;
    }

    /** The ride, the removal of its boat, and six ticks more. */
    private static JavaTickFixture boatRemoved(ClientVersion version, double boatY) throws Exception {
        JavaTickFixture f = riding(version, boatY);
        removeBoat(f);
        turn(f, -102);
        for (int tick = 0; tick < 6; tick++) f.tickEnd();
        return f;
    }

    /** The target on the boat, up to the tick before its removal. */
    private static JavaTickFixture riding(ClientVersion version, double boatY) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.observer = new PlayerObserver() {};
        for (int x = -16; x < 8; x++) {
            for (int z = -16; z < 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.input(NONE);
        f.place(APART, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        f.player.packetEntityReplication.addEntity(
                BOAT, EntityTypeIds.OAK_BOAT, at(BOAT_AT[0], boatY), BOAT_YAW, 0, 0, -1);
        f.player.packetEntityReplication.addEntity(
                TARGET, EntityTypeIds.PLAYER, at(BOAT_AT[0], boatY), 0, 0, 0, -1);
        f.setPassengers(BOAT, List.of(TARGET));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tickEnd();
        turn(f, -95);
        sync(f, BOAT_AT[1], boatY);
        f.tickEnd();
        f.tickEnd();
        turn(f, -97);
        sync(f, BOAT_AT[2], boatY);
        for (int tick = 0; tick < 4; tick++) f.tickEnd();
        turn(f, -98);
        sync(f, BOAT_AT[3], boatY);
        f.tickEnd();
        f.tickEnd();
        turn(f, -101);
        f.tickEnd();
        f.tickEnd();
        return f;
    }

    private static void removeBoat(JavaTickFixture f) {
        f.player.compensatedEntities.removeEntity(BOAT);
        assertNull(f.player.compensatedEntities.getEntity(TARGET).getRiding());
    }

    /** A remote player whose codec base is known, without which its moves are dropped. */
    private static void addRemotePlayer(JavaTickFixture f, int id, Vec3 at, GameMode mode) {
        f.addRemotePlayer(id, at, mode);
        f.player.compensatedEntities.serverPositionsMap.put(
                id, new TrackerData(at.x, at.y, at.z, 0, 0, EntityTypeIds.PLAYER, 0));
    }

    /** ClientPacketListener#handleMoveEntity of a rotation by packed angles, all the server sends for a passenger. */
    private static void turn(JavaTickFixture f, int packedYaw) {
        f.pongThrough(sendTurn(f, packedYaw));
    }

    private static int sendTurn(JavaTickFixture f, int packedYaw) {
        var packet = new ClientboundMoveEntity(
                TARGET, EntityDelta.ZERO, packedYaw * 360.0F / 256.0F, 0.0F, false, false, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static void sync(JavaTickFixture f, double[] at, double y) {
        var packet = new ClientboundEntityPositionSync(
                BOAT, new PositionPath.Linear(new Vec3d(at[0], y, at[1])), BOAT_YAW, 0.0F, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** Attacks the target from {@code from}; the violations of both reach checks. */
    private static double attack(JavaTickFixture f, Vec3 from, float yaw, float pitch) {
        PlayerReach reach = f.player.checkManager.getCheck(PlayerReach.class);
        PlayerHitboxes hitboxes = f.player.checkManager.getCheck(PlayerHitboxes.class);
        reach.setEnabled(true);
        hitboxes.setEnabled(true);
        f.place(from, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        assertFalse(f.player.getSetbackTeleportUtil().shouldBlockMovement(), "the attack is judged");
        var packet = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        var event = new PacketReceiveEvent<>(f.player.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
        reach.onInteract(event, f.player, packet);
        f.tick(from, true);
        return reach.violations + hitboxes.violations;
    }

    private static SimpleCollisionBox box(JavaTickFixture f) {
        return f.player.compensatedEntities.currentMovementBox(f.player.compensatedEntities.getEntity(TARGET));
    }

    private static Vec3 at(double[] xz, double y) {
        return new Vec3(xz[0], y, xz[1]);
    }

    private static void assertAt(double[] boat, double boatY, SimpleCollisionBox box) {
        assertEquals(boat[0], (box.minX + box.maxX) / 2.0, 1.0E-6, box.toString());
        assertEquals(boatY + SEAT_Y, box.minY, 1.0E-6, box.toString());
        assertEquals(boat[1], (box.minZ + box.maxZ) / 2.0, 1.0E-6, box.toString());
        assertEquals(0.6, box.maxX - box.minX, 1.0E-6, "one position");
    }
}
