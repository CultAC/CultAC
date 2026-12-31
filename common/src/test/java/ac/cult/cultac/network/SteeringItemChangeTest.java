package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsW;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.vehicle.VehicleC;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.PacketCodecUtil;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoundingBoxSize;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

/**
 * Pig and Strider#getControllingPassenger ask Player#isHolding whenever the client asks who moves the mount.
 * MouseHandler#onScroll changes the hand between two client ticks, before or after the packets the client handles there:
 * ClientPacketListener#handleEntityPositionSync sets the path and the onGround of a mount the rider does not steer by
 * then, and leaves one it steers alone. MultiPlayerGameMode#tick reports the slot at the start of the next tick, and only
 * a slot other than the last one it reported.
 */
class SteeringItemChangeTest {
    private static final int MOUNT = 100;
    private static final int SHULKER = 99;
    private static final int SECOND = 98;
    private static final int CART = 97;
    private static final int ITEM = 0;
    private static final int OTHER = 1;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final double HALF_WIDTH = 0.45F;
    private static final double FALL = -0.08 * (double) 0.98F;

    /**
     * Minecraft#handleKeybinds selects the stick on foot after MultiPlayerGameMode#tick. The client controls the pig
     * while it reads the mount and sync. MouseHandler#onScroll can switch back before the next game mode tick, then
     * the key takes the stick again for travel. Neither change has yet sent a carried item.
     */
    @Test
    void aKeyTakenOnFootCanSteerAtTheFirstSyncAfterMounting() throws Exception {
        try (var m = new Mount("pig", ClientVersion.V_1_21_11)) {
            m.ride(9);
            m.select(OTHER);
            m.away();
            m.away();
            m.getOff();
            for (int tick = 0; tick < 3; tick++) m.beside();
            m.getOn(true);
            m.sync(m.at.subtract(0, 0, 0.4), true);
            PredictionResult first = m.step(0);
            assertTrue(exact(first), describe(first));
            m.select(ITEM);
            m.ride(6);
            m.assertClean();
            assertFalse(exact(m.step(0.05)));
        }
    }

    /**
     * The item goes away and comes back with a key, within the ticks. Entity#setOnGround(false) of the sync between them
     * also empties the supporting block, so the first steps, hidden behind the path's target, are airborne ones.
     */
    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void aSyncOffTheGroundTakesTheSupportingBlock(String type, ClientVersion version) throws Exception {
        try (var m = new Mount(type, version)) {
            m.ride(5);
            m.away();
            Vec3 behind = m.at.subtract(0, 0, 0.1);
            m.sync(behind, false);
            m.path(behind);
            m.onGround = false;
            m.select(OTHER);
            m.ride(1);
            m.select(ITEM);
            m.ride(6);
            m.assertClean();
        }
    }

    /**
     * The rider has the item back when it handles the sync, so the mount stays off the ground the server's last one took
     * from it and starts with a tenth of its speed.
     */
    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void aSyncHandledWithTheItemBackLeavesTheMountAlone(String type, ClientVersion version) throws Exception {
        try (var m = new Mount(type, version)) {
            m.ride(5);
            m.select(OTHER);
            m.away();
            m.motion(new Vec3(0, FALL, 0));
            m.sync(m.at, false);
            m.path(m.at);
            m.onGround = false;
            for (int tick = 0; tick < 4; tick++) m.away();

            m.sync(m.at, true);
            m.select(ITEM);
            m.ride(6);
            m.assertClean();
        }
    }

    /** The same packets, but the item comes back after the sync: the mount follows its path and stands on the ground. */
    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void aSyncHandledBeforeTheItemIsBackMovesTheMount(String type, ClientVersion version) throws Exception {
        try (var m = new Mount(type, version)) {
            m.ride(5);
            m.select(OTHER);
            m.away();
            m.sync(m.at.subtract(0, 0, 0.3), true);
            m.path(m.at.subtract(0, 0, 0.3));
            m.select(ITEM);
            m.ride(6);
            m.assertClean();
        }
    }

    /**
     * The client ran the tick whose end the timer rejects: its hand steered the mount in it, and the sync after it meets
     * the item or not.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_4", "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3",
        "strider,V_1_21_4", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aSyncAfterARejectedTickMeetsEitherHand(String type, ClientVersion version) throws Exception {
        for (int rejected = 1; rejected <= 3; rejected++) {
            for (int later = 0; later <= 2; later++) {
                for (boolean followed : new boolean[] {true, false}) {
                    String row = rejected + " rejected, " + later + " later, followed " + followed;
                    try (var m = new Mount(type, version)) {
                        m.ride(8);
                        m.rejects = true;
                        m.ride(rejected);
                        m.rejects = false;
                        m.ride(later);
                        Vec3 near = m.at.subtract(0, 0, 0.1);
                        m.sync(near, true);
                        if (followed) m.path(near);
                        m.ride(8);
                        assertEquals("", m.first, row);
                        m.assertClean();
                    }
                }
            }
        }
    }

    /** Without the item the mount follows the server's path in a tick whose end the timer rejects as in any other. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_4", "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3",
        "strider,V_1_21_4", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aRejectedTickWithoutTheItemMovesTheMountInEveryState(String type, ClientVersion version) throws Exception {
        for (int before = 0; before <= 2; before++) {
            for (int rejected = 1; rejected <= 2; rejected++) {
                for (int later = 0; later <= 1; later++) {
                    for (boolean followed : new boolean[] {true, false}) {
                        String row = before + " before, " + rejected + " rejected, " + later + " later, " + followed;
                        try (var m = new Mount(type, version)) {
                            m.ride(8);
                            Vec3 near = m.at.subtract(0, 0, 0.1);
                            m.sync(near, true);
                            if (followed) m.path(near);
                            m.select(OTHER);
                            for (int tick = 0; tick < before; tick++) m.away();
                            m.rejects = true;
                            for (int tick = 0; tick < rejected; tick++) m.away();
                            m.rejects = false;
                            for (int tick = 0; tick < later; tick++) m.away();
                            m.select(ITEM);
                            m.ride(6);
                            assertEquals("", m.first, row);
                            m.assertClean();
                        }
                    }
                }
            }
        }
    }

    /** The hand that changes in a gap leaves both states over a rejected tick. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_4", "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3",
        "strider,V_1_21_4", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aRejectedTickKeepsBothStates(String type, ClientVersion version) throws Exception {
        for (int before = 0; before <= 3; before++) {
            for (boolean followed : new boolean[] {true, false}) {
                for (double further : new double[] {0, 0.05}) {
                    String row = before + " before, followed " + followed + ", further " + further;
                    try (var m = new Mount(type, version)) {
                        m.ride(8);
                        Vec3 near = m.at.subtract(0, 0, 0.1);
                        m.sync(near, true);
                        if (followed) m.path(near);
                        m.ride(before);
                        m.rejects = true;
                        m.ride(1);
                        m.rejects = false;
                        if (further == 0) {
                            m.ride(8);
                            assertEquals("", m.first, row);
                            m.assertClean();
                        } else {
                            boolean made = exact(m.step(further));
                            m.ride(3);
                            assertTrue(!made || m.flagged, row);
                        }
                    }
                }
            }
        }
    }

    /** The item left the hand before the sync: the mount already follows the path when the slot packet reports it. */
    @ParameterizedTest
    @CsvSource({"pig,1", "pig,2", "pig,4", "strider,1", "strider,2", "strider,4"})
    void aSyncHandledWithTheItemAlreadyAwayMovesTheMount(String type, int ticks) throws Exception {
        try (var m = new Mount(type, ClientVersion.V_1_21_11)) {
            m.ride(8);
            Vec3 behind = m.at.subtract(0, 0, 0.25);
            m.sync(behind, true);
            m.path(behind);
            m.select(OTHER);
            for (int tick = 0; tick < ticks; tick++) m.away();
            m.select(ITEM);
            m.ride(6);
            m.assertClean();
        }
    }

    /** Away and back between two ticks: no slot packet, a move in both ticks, and the sync between them still counted. */
    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void aSyncHandledWhileTheItemWasAwayBetweenTwoTicksMovesTheMount(String type, ClientVersion version)
            throws Exception {
        try (var m = new Mount(type, version)) {
            m.ride(8);
            Vec3 behind = m.at.subtract(0, 0, 0.25);
            m.sync(behind, true);
            m.path(behind);
            m.ride(6);
            m.assertClean();
        }
    }

    /** The hand left the item within the tick and returned before the next one: one tick without a move or slot packet. */
    @ParameterizedTest
    @CsvSource({"pig", "strider"})
    void aSyncHandledAfterAnUnreportedReturnLeavesTheMountAlone(String type) throws Exception {
        try (var m = new Mount(type, ClientVersion.V_1_21_11)) {
            m.ride(8);
            m.away();
            m.sync(m.at.subtract(0, 0, 0.25), true);
            m.ride(6);
            m.assertClean();
        }
    }

    @ParameterizedTest
    @CsvSource({"pig,0.0125", "pig,0.4", "strider,0.0125", "strider,0.4"})
    void aWrongFirstStepWithTheItemBackFlags(String type, double further) throws Exception {
        try (var m = new Mount(type, ClientVersion.V_1_21_11)) {
            m.ride(5);
            m.select(OTHER);
            m.away();
            m.sync(m.at, true);
            m.select(ITEM);
            PredictionResult result = m.step(further);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
            if (further > 0.1) assertTrue(m.f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** A sync the client handled in an earlier gap than the one its item returned in did move the mount. */
    @ParameterizedTest
    @CsvSource({"pig", "strider"})
    void aClientThatIgnoresTheServersMovementIsSetBack(String type) throws Exception {
        try (var m = new Mount(type, ClientVersion.V_1_21_11)) {
            m.ride(8);
            m.select(OTHER);
            m.away();
            m.sync(m.at.subtract(0, 0, 2), true);
            m.awayWithoutPath();
            m.awayWithoutPath();
            m.select(ITEM);
            PredictionResult result = m.step(0);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
            assertTrue(m.f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * The travel hidden behind the path's target moves the mount all the same, so the velocity only a flagged step
     * explains is charged for it as on a mount without a path.
     */
    @ParameterizedTest
    @CsvSource({"pig", "strider"})
    void aPathDoesNotHideWhatAWrongStepCarries(String type) throws Exception {
        assertEquals(chargedAfterAWrongStep(type, false), chargedAfterAWrongStep(type, true), 1.0E-4);
    }

    private static double chargedAfterAWrongStep(String type, boolean path) throws Exception {
        try (var m = new Mount(type, ClientVersion.V_1_21_11)) {
            m.ride(8);
            m.step(0.03);
            if (path) {
                Vec3 behind = m.at.subtract(0, 0, 0.25);
                m.sync(behind, true);
                m.path(behind);
            }
            m.ride(4);
            m.assertClean();
            Field charged = OffsetHandler.class.getDeclaredField("advantageGained");
            charged.setAccessible(true);
            return charged.getDouble(m.f.player.checkManager.getOffsetHandler());
        }
    }

    @Test
    void theItemAwayAllTheTimeLeavesNoChoice() throws Exception {
        try (var m = new Mount("pig", ClientVersion.V_1_21_11)) {
            m.ride(8);
            m.select(OTHER);
            for (int cycle = 0; cycle < 6; cycle++) {
                m.sync(m.at.subtract(0, 0, 0.5), true);
                m.awayWithoutPath();
            }
            m.select(ITEM);
            PredictionResult result = m.step(0);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** An impulse the client handled in either state adds to the velocity that state has. */
    @ParameterizedTest
    @CsvSource({"pig", "strider"})
    void anImpulseAddsToTheVelocityOfTheStateTheMountIsIn(String type) throws Exception {
        try (var m = new Mount(type, ClientVersion.V_26_2)) {
            m.ride(8);
            Vec3 behind = m.at.subtract(0, 0, 0.25);
            m.sync(behind, true);
            m.path(behind);
            m.select(OTHER);
            m.away();
            m.impulse(0.1);
            m.select(ITEM);
            m.ride(6);
            m.assertClean();
        }
    }

    /** The packet is only tried on the state the mount may be in; the client's rider moves with the mount it is on. */
    @ParameterizedTest
    @CsvSource({"V_1_21_9,0.25", "V_1_21_9,70", "V_1_21_11,0.25", "V_1_21_11,70", "V_26_2,70"})
    void aSyncOfAMountTheRiderSteersLeavesTheRiderSeated(ClientVersion version, double away) throws Exception {
        try (var m = new Mount("pig", version)) {
            m.ride(8);
            Vec3 rider = m.rider();
            Vec3 seat = m.f.player.compensatedEntities.lastRideTickSeat();
            m.sync(m.at.subtract(0, 0, away), true);
            assertEquals(rider, m.rider());
            assertEquals(seat, m.f.player.compensatedEntities.lastRideTickSeat());
            m.ride(2);
            m.assertClean();
        }
    }

    /** One state is kept from the first gap on; the later packets are tried on it as well. */
    @Test
    void aSyncTriedOnAKeptStateLeavesTheRiderOnItsMount() throws Exception {
        try (var kept = new Mount("pig", ClientVersion.V_1_21_9);
                var none = new Mount("pig", ClientVersion.V_1_21_9)) {
            for (Mount m : List.of(kept, none)) {
                m.ride(8);
                if (m == kept) m.sync(m.at.subtract(0, 0, 0.25), true);
                m.select(OTHER);
                m.away();
                m.sync(m.at.subtract(0, 0, 0.5), true);
            }
            assertEquals(none.rider(), kept.rider());
        }
    }

    /**
     * ClientPacketListener#handleTeleportEntity places the mount whoever steers it, whichever state an earlier sync left
     * it in. A relative one starts from the position or path target of that state.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_9,false", "V_1_21_9,true", "V_1_21_11,false", "V_1_21_11,true",
        "V_26_2,false", "V_26_2,true", "V_26_3,false", "V_26_3,true"
    })
    void aTeleportMovesTheMountInEveryState(ClientVersion version, boolean relative) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (boolean followed : new boolean[] {false, true})
                for (int awayBefore = 0; awayBefore < 2; awayBefore++) {
                    try (var m = teleported(type, version, relative, followed, awayBefore, true)) {
                        m.ride(6);
                        m.assertClean();
                    }
                }
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_9,false", "V_1_21_9,true", "V_1_21_11,false", "V_1_21_11,true",
        "V_26_2,false", "V_26_2,true", "V_26_3,false", "V_26_3,true"
    })
    void aClientThatIgnoresATeleportIsSetBack(ClientVersion version, boolean relative) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (boolean followed : new boolean[] {false, true})
                for (int awayBefore = 0; awayBefore < 2; awayBefore++) {
                    try (var m = teleported(type, version, relative, followed, awayBefore, false)) {
                        PredictionResult result = m.step(0);
                        assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
                        assertTrue(m.f.player.getSetbackTeleportUtil().isPendingSetback());
                    }
                }
    }

    /** A sync the client {@code followed} or not, a teleport 2 blocks back it obeys or not, and the item back 5 ticks on. */
    private static Mount teleported(
            String type, ClientVersion version, boolean relative, boolean followed, int awayBefore, boolean obeys)
            throws Exception {
        var m = new Mount(type, version);
        m.ride(8);
        Vec3 near = m.at.subtract(0, 0, 0.05);
        m.sync(near, true);
        if (followed) m.path(near);
        m.select(OTHER);
        for (int tick = 0; tick < awayBefore; tick++) m.away();
        m.teleport(relative ? new Vec3(0, 0, -2) : m.at.subtract(0, 0, 2), relative, obeys);
        for (int tick = 0; tick < 5; tick++) m.away();
        m.select(ITEM);
        return m;
    }

    /**
     * PistonMovingBlockEntity and ShulkerBoxBlockEntity#moveCollidedEntities move every entity of the client's level.
     * Through 26.2 a slime block also sets the motion of one the client does not move.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,stone", "V_1_21_11,slime_block", "V_1_21_11,honey_block", "V_1_21_11,shulker_box",
        "V_26_2,stone", "V_26_2,slime_block", "V_26_2,honey_block", "V_26_2,shulker_box",
        "V_26_3,stone", "V_26_3,slime_block", "V_26_3,honey_block", "V_26_3,shulker_box"
    })
    void aBlockEntityMovesTheMountInEveryState(ClientVersion version, String block) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (boolean followed : new boolean[] {false, true})
                for (int awayBefore = 0; awayBefore < 2; awayBefore++) {
                    try (var m = pushed(type, version, block, followed, awayBefore, true)) {
                        m.ride(6);
                        m.assertClean();
                    }
                }
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,stone", "V_1_21_11,honey_block", "V_1_21_11,shulker_box",
        "V_26_2,stone", "V_26_2,honey_block", "V_26_2,shulker_box",
        "V_26_3,stone", "V_26_3,honey_block", "V_26_3,shulker_box"
    })
    void aClientThatIgnoresABlockEntityIsSetBack(ClientVersion version, String block) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (boolean followed : new boolean[] {false, true})
                for (int awayBefore = 0; awayBefore < 2; awayBefore++) {
                    try (var m = pushed(type, version, block, followed, awayBefore, false)) {
                        PredictionResult result = m.step(0);
                        assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
                        assertTrue(m.f.player.getSetbackTeleportUtil().isPendingSetback());
                    }
                }
    }

    /** Two states report one path target while the rider steers; each is pushed where it stands. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,stone", "V_1_21_11,slime_block", "V_26_2,stone", "V_26_2,slime_block", "V_26_3,stone",
        "V_26_3,slime_block"
    })
    void aBlockEntityMovesASteeredMountInEveryState(ClientVersion version, String block) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (boolean followed : new boolean[] {false, true}) {
                try (var m = new Mount(type, version)) {
                    twoStatesOneTarget(m, followed);
                    m.block(block, true);
                    m.ride(6);
                    m.assertClean();
                }
            }
    }

    /** Shulker#onPeekAmountChange moves the mount before the mount's own tick when the shulker ticks first. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11", "V_26_2", "V_26_3"})
    void anOpeningShulkerMovesASteeredMountInEveryState(ClientVersion version) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (boolean followed : new boolean[] {false, true}) {
                try (var m = new Mount(type, version, true)) {
                    twoStatesOneTarget(m, followed);
                    m.peek();
                    m.ride(12);
                    m.assertClean();
                }
            }
    }

    /** Pig and Strider#getControllingPassenger return nobody without the saddle, so each packet moves the mount. */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_9,true", "V_1_21_11,true", "V_26_2,true", "V_26_3,true",
        "V_1_21_9,false", "V_1_21_11,false", "V_26_2,false", "V_26_3,false"
    })
    void aSyncWithoutTheSaddleMovesTheMountInEveryState(ClientVersion version, boolean obeys) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (boolean followed : new boolean[] {false, true}) {
                try (var m = new Mount(type, version)) {
                    m.ride(8);
                    Vec3 near = m.at.subtract(0, 0, 0.05);
                    m.sync(near, true);
                    if (followed) m.path(near);
                    m.select(OTHER);
                    for (int tick = 0; tick < 4; tick++) m.away();
                    m.saddle(false);
                    Vec3 back = m.at.subtract(0, 0, 2);
                    m.sync(back, true);
                    if (obeys) m.path(back);
                    for (int tick = 0; tick < 5; tick++) m.away();
                    m.saddle(true);
                    m.select(ITEM);
                    if (obeys) {
                        m.ride(6);
                        m.assertClean();
                    } else {
                        PredictionResult result = m.step(0);
                        assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
                        assertTrue(m.f.player.getSetbackTeleportUtil().isPendingSetback());
                    }
                }
            }
    }

    /**
     * Entity#baseTick pushes the mount with the currents where it stands, and Strider#floatStrider lifts it in lava,
     * whoever steers it. Only the mount that followed the sync reaches the liquid.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_11,pig,water", "V_26_2,pig,water", "V_26_3,pig,water",
        "V_1_21_11,strider,water", "V_26_2,strider,water", "V_26_3,strider,water",
        "V_1_21_11,strider,lava", "V_26_2,strider,lava", "V_26_3,strider,lava"
    })
    void aLiquidMovesTheMountWhereItsStateIs(ClientVersion version, String type, String liquid) throws Exception {
        for (boolean followed : new boolean[] {false, true}) {
            try (var m = new Mount(type, version)) {
                while (m.at.z < 1.48) m.ride(1);
                m.liquid(liquid);
                Vec3 near = m.at.subtract(0, 0, 0.25);
                m.sync(near, true);
                if (followed) m.path(near);
                m.select(OTHER);
                for (int tick = 0; tick < 5; tick++) m.away();
                Vec3 ahead = new Vec3(0.5, FLOOR_Y, 2.5);
                m.sync(ahead, true);
                m.path(ahead);
                for (int tick = 0; tick < 6; tick++) m.away();
                m.select(ITEM);
                m.ride(6);
                m.assertClean();
            }
        }
    }

    /**
     * Entity#positionRider seats a second rider on the mount the client has, whichever state the engine takes it to be
     * in: over a sync, a teleport, the item's return in the same gap and the local player leaving.
     */
    @ParameterizedTest
    @CsvSource({"V_1_21_9", "V_1_21_11", "V_26_2", "V_26_3"})
    void aSecondRiderSitsOnTheMountInEveryState(ClientVersion version) throws Exception {
        for (boolean followed : new boolean[] {false, true})
            for (boolean dismounts : new boolean[] {false, true}) {
                try (var m = new Mount("pig", version)) {
                    m.secondRider();
                    m.ride(8);
                    m.assertSeated();
                    Vec3 near = m.at.subtract(0.05, 0, 0.25);
                    m.sync(near, true);
                    if (followed) m.path(near);
                    m.turn(SECOND, 30);
                    m.assertSeated();
                    m.select(OTHER);
                    m.away();
                    m.assertSeated();
                    m.turn(SECOND, 60);
                    m.teleport(m.at.subtract(0, 0, 0.5), false, true);
                    if (dismounts) {
                        m.f.setPassengers(MOUNT, List.of(SECOND));
                        m.f.pongThrough(m.f.player.lastTransactionSent.get());
                        for (int tick = 0; tick < 5; tick++) {
                            m.f.tick(new Vec3(m.f.player.x, m.f.player.y, m.f.player.z), false);
                            m.assertSeated();
                        }
                        continue;
                    }
                    m.select(ITEM);
                    for (int tick = 0; tick < 6; tick++) {
                        m.ride(1);
                        m.assertSeated();
                    }
                    m.assertClean();
                }
            }
    }

    /**
     * ClientboundMoveEntityPacket.Rot turns the mount where it stands, which its rider or a cart took off the position
     * the last packet gave it. A sync the client left out while the rider steered changes nothing about that.
     */
    @ParameterizedTest
    @CsvSource({
        "V_1_21_2,true", "V_1_21_4,true", "V_1_21_9,true", "V_1_21_11,true", "V_26_2,true", "V_26_3,true",
        "V_1_21_2,false", "V_1_21_4,false", "V_1_21_9,false", "V_1_21_11,false", "V_26_2,false", "V_26_3,false"
    })
    void aTurnLeavesTheMountWhereTheRiderSteeredIt(ClientVersion version, boolean rodeBefore) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (int since = 0; since < 2; since++) {
                try (var m = turned(type, version, rodeBefore, since)) {
                    Vec3 stands = m.f.player.compensatedEntities.getEntity(MOUNT).clientPhysicalPosition;
                    assertTrue(stands.distanceTo(m.at) < 1.0E-6, stands + " " + m.at);
                    m.select(ITEM);
                    m.ride(6);
                    m.assertClean();
                }
            }
    }

    @ParameterizedTest
    @CsvSource({"V_1_21_2", "V_1_21_4", "V_1_21_9", "V_1_21_11", "V_26_2", "V_26_3"})
    void aClientThatMovesTheMountWhileItIsOnlyTurnedIsSetBack(ClientVersion version) throws Exception {
        for (String type : List.of("pig", "strider"))
            for (double further : new double[] {0.3, -0.5, 2}) {
                try (var m = turned(type, version, false, 1)) {
                    m.at = m.at.add(0, 0, further);
                    m.select(ITEM);
                    PredictionResult result = m.step(0);
                    assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
                    assertTrue(m.f.player.getSetbackTeleportUtil().isPendingSetback());
                }
            }
    }

    /** A steered mount whose rider puts the item away {@code since} ticks after a sync, turned by the server then. */
    private static Mount turned(String type, ClientVersion version, boolean rodeBefore, int since) throws Exception {
        var m = new Mount(type, version);
        if (rodeBefore) m.leaveCart();
        m.ride(8);
        m.sync(m.at.subtract(0, 0, 0.25), true);
        m.ride(since);
        m.select(OTHER);
        m.away();
        m.turn(MOUNT, 0);
        // InterpolationHandler#interpolateTo starts its steps although the position stays.
        m.path(m.at);
        for (int tick = 0; tick < 4; tick++) m.away();
        return m;
    }

    /**
     * Minecraft#handleKeybinds selects a slot after MultiPlayerGameMode#tick claimed one, and the wheel can turn before
     * the next claim: a rider can steer any number of ticks without a claimed item. The server's movement meets either
     * hand between them.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aRiderWhoNeverClaimsTheItemGoesOn(String type, ClientVersion version) throws Exception {
        for (int followed = 0; followed < 8; followed++) {
            for (int away = 0; away < 3; away++) {
                try (var m = new Mount(type, version)) {
                    m.ride(5);
                    for (int run = 0; run < 9; run++) {
                        for (int tick = 0; tick < away; tick++) m.away();
                        Vec3 near = m.at.subtract(0, 0, 0.1);
                        m.sync(near, true);
                        // A hand that steered at neither end of the gap followed.
                        if (away > 0 || (followed >> run % 3 & 1) == 0) m.path(near);
                        if (run == 0) m.select(OTHER);
                        for (int tick = 0; tick < 5; tick++) {
                            m.ride(1);
                            assertEquals("", m.first, "followed " + followed + " away " + away + " run " + run);
                            m.assertClean();
                        }
                    }
                }
            }
        }
    }

    /** A key selects the item for one tick, and the wheel leaves it before MultiPlayerGameMode#tick claims it. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void shortSwapsWithoutAClaimLetTheMountGoOn(String type, ClientVersion version) throws Exception {
        for (int away = 1; away <= 5; away++) {
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                for (int swap = 1; swap <= 8; swap++) {
                    for (int tick = 0; tick < away; tick++) m.away();
                    assertFalse(m.withheld(0), away + " ticks away, swap " + swap);
                    assertTrue(exact(m.f.player.checkManager.getSimulationProcessor().getLastPrediction()));
                }
                m.assertClean();
                assertTrue(m.corrections.isEmpty());
            }
        }
    }

    /** The server's hand steers nothing meanwhile: it says nothing or repeats where it has the mount. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aLongRideWithoutAClaimGoesOn(String type, ClientVersion version) throws Exception {
        for (int every : new int[] {0, 3, 20}) {
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                Vec3 there = m.at;
                for (int tick = 1; tick <= 600; tick++) {
                    // The test runs faster than 20 ticks a second.
                    for (Check check : m.f.player.checkManager.getAllChecks())
                        if (check instanceof AbstractTimerCheck timer) timer.resetTimerWindow();
                    if (tick % 40 == 0) m.teleport(there, false, true);
                    else if (every > 0 && tick % 40 > 3 && tick % 40 < 37 && tick % every == 0) {
                        m.sync(there, true);
                        if (tick % 2 == 0) m.path(there);
                    }
                    if (tick == 300) {
                        there = m.offAndOnAgain();
                    }
                    m.ride(1);
                    assertEquals("", m.first, "sync every " + every + ", tick " + tick);
                    assertFalse(m.f.player.getSetbackTeleportUtil().isPendingSetback(), every + ", tick " + tick);
                }
                assertTrue(m.corrections.isEmpty());
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void aRideWithoutAClaimKeepsItsLimits(String type, ClientVersion version) throws Exception {
        for (Wrong wrong : Wrong.values()) {
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                m.ride(30);
                m.assertClean();
                switch (wrong) {
                    case ITEM_LEFT_THE_HOTBAR ->
                        m.f.player.getInventory().inventory.getInventoryStorage()
                                .setItem(Inventory.HOTBAR_OFFSET + ITEM, SimItemStack.EMPTY);
                    case BOOST_NEVER_STARTED -> m.boostTotal = 140;
                    case TELEPORT_IGNORED -> m.teleport(m.at.subtract(0, 0, 2), false, false);
                    case VELOCITY_IGNORED -> {
                        double z = m.z;
                        m.motion(new Vec3(0, 0, -0.4));
                        m.z = z;
                    }
                }
                VehicleOffset check = m.f.player.checkManager.getCheck(VehicleOffset.class);
                double before = check.violations;
                boolean held = false;
                for (int tick = 0; tick < 20; tick++) held |= m.withheld(0);
                if (wrong == Wrong.ITEM_LEFT_THE_HOTBAR) assertTrue(held);
                else assertTrue(check.violations > before, wrong.name());
            }
        }
    }

    /** MultiPlayerGameMode#startDestroyBlock and #stopDestroyBlock claim no slot: a tap, or a block that breaks at once. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void digsWithoutAClaimLetTheMountGoOn(String type, ClientVersion version) throws Exception {
        for (String block : List.of("stone", "short_grass")) {
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                for (int tick = 0; tick < 40; tick++) {
                    BlockPos beside = new BlockPos(3, FLOOR_Y, (int) Math.floor(m.at.z));
                    if (tick % 4 == 0) {
                        m.f.player.compensatedWorld.updateBlock(
                                beside, DataTables.defaults().registry().block("minecraft:" + block).defaultState());
                        m.dig(PlayerAction.START_DESTROY_BLOCK, beside);
                    }
                    if (tick % 4 == 1 && block.equals("stone")) m.dig(PlayerAction.ABORT_DESTROY_BLOCK, beside);
                    m.ride(1);
                    assertEquals("", m.first, block + ", tick " + tick);
                    m.assertClean();
                }
                assertTrue(m.corrections.isEmpty());
            }
        }
    }

    /** A piston moves the mount whatever its rider holds. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aPistonMovesTheMountOfARideWithoutAClaim(String type, ClientVersion version) throws Exception {
        for (boolean obeys : new boolean[] {true, false}) {
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                m.ride(30);
                m.block("stone", obeys);
                VehicleOffset check = m.f.player.checkManager.getCheck(VehicleOffset.class);
                double before = check.violations;
                if (obeys) {
                    m.ride(20);
                    assertEquals("", m.first);
                    m.assertClean();
                } else {
                    for (int tick = 0; tick < 4; tick++) m.withheld(0);
                    assertTrue(check.violations > before);
                }
            }
        }
    }

    private enum Wrong {
        ITEM_LEFT_THE_HOTBAR,
        BOOST_NEVER_STARTED,
        TELEPORT_IGNORED,
        VELOCITY_IGNORED
    }

    /**
     * The server's mount stays behind a rider who claims no item. Off and on again the client's mount stands where the
     * rider left it: ClientPacketListener#handleMoveVehicle moves it to the server's only with the item in hand.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aMountLeftAheadOfTheServersGoesOnFromThere(String type, ClientVersion version) throws Exception {
        for (int apart = 0; apart < 6; apart++) {
            for (boolean reads : new boolean[] {false, true}) {
                try (var m = new Mount(type, version)) {
                    Mockito.when(m.f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
                    m.ride(5);
                    Vec3 server = m.at;
                    m.sync(server, true);
                    m.select(OTHER);
                    m.ride(8);
                    m.remount(apart, reads);
                    for (int tick = 0; tick < 12; tick++) {
                        String row = apart + " ticks apart" + (reads ? ", read" : "") + ", tick " + tick;
                        assertFalse(m.withheld(0), row);
                        PredictionResult result = m.f.player.checkManager.getSimulationProcessor().getLastPrediction();
                        assertTrue(exact(result), row + ": " + describe(result));
                    }
                    m.assertClean();
                    assertTrue(m.corrections.isEmpty());
                }
            }
        }
    }

    /**
     * The server sends the mount back and then to where the rider had left it, one gap each. Steered again on the path to
     * the second place the mount ends its tick beside it, and ServerboundMoveVehiclePacket#fromEntity reports the place.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aReportedPlaceIsNotWhereTheTravelEnded(String type, ClientVersion version) throws Exception {
        for (double beside : new double[] {0, 2.0E-5, 5.0E-5, 1.0E-4, -5.0E-5}) {
            for (double further : new double[] {0, 0.001}) {
                try (var m = new Mount(type, version)) {
                    m.ride(20);
                    Vec3 before = m.at;
                    m.ride(3);
                    Vec3 left = m.at;
                    m.sync(before, true);
                    m.select(OTHER);
                    m.path(before);
                    for (int tick = 0; tick < 3; tick++) m.away();
                    Vec3 beyond = left.add(0, 0, beside);
                    m.sync(beyond, true);
                    m.path(beyond);
                    m.away();
                    m.select(ITEM);
                    m.ride(1);
                    if (further != 0) {
                        assertFalse(exact(m.step(further)));
                        continue;
                    }
                    m.ride(6);
                    assertEquals("", m.first, beside + " beside");
                    m.assertClean();
                }
            }
        }
    }

    /** Of two syncs between two ticks each can meet either hand. */
    @ParameterizedTest
    @CsvSource({"V_1_21_11,true", "V_26_2,true", "V_26_3,true", "V_1_21_11,false", "V_26_2,false", "V_26_3,false"})
    void eachSyncOfOneGapMeetsEitherHand(ClientVersion version, boolean steered) throws Exception {
        // SteppedInterpolationHandler queues the second of two syncs; this client keeps one.
        int ways = version.isNewerThanOrEquals(ClientVersion.V_26_3) ? 3 : 4;
        for (int followed = 0; followed < ways; followed++) {
            try (var m = new Mount("pig", version)) {
                m.ride(8);
                m.select(OTHER);
                if (steered) m.ride(1);
                else m.away();
                for (int sync = 0; sync < 2; sync++) {
                    Vec3 near = m.at.subtract(0.05 * sync, 0, 0.1);
                    m.sync(near, true);
                    if ((followed >> sync & 1) == 1) m.path(near);
                }
                if (!steered) m.select(ITEM);
                for (int tick = 0; tick < 6; tick++) {
                    m.ride(1);
                    assertEquals("", m.first, "followed " + followed);
                    m.assertClean();
                }
            }
        }
    }

    /**
     * The rider gets off a mount that did or didn't follow the last sync, and on again without the item in hand: no
     * move_vehicle places the mount, and the client's stands where that sync left it.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aMountRiddenAgainIsStillInEitherState(String type, ClientVersion version) throws Exception {
        for (int apart = 1; apart <= 5; apart++) {
            for (int steered = 0; steered <= 2; steered++) {
                for (boolean followed : new boolean[] {true, false}) {
                    String row = apart + " ticks apart, " + steered + " steered, followed " + followed;
                    try (var m = new Mount(type, version)) {
                        m.ride(8);
                        Vec3 near = m.at.subtract(0, 0, 0.1);
                        m.sync(near, true);
                        if (followed) m.path(near);
                        m.ride(steered);
                        m.getOff();
                        m.select(OTHER);
                        for (int tick = 0; tick < apart; tick++) m.beside();
                        m.getOn(false);
                        m.select(ITEM);
                        m.ride(6);
                        assertEquals("", m.first, row);
                        m.assertClean();
                        assertFalse(exact(m.step(0.05)), row);
                    }
                }
            }
        }
    }

    /**
     * The server moves the mount while the rider is off, and the rider steers it before that path has ended. The mount
     * did or didn't follow a sync right before the rider got off.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aMountRiddenAgainIsStillOnItsPath(String type, ClientVersion version) throws Exception {
        // SteppedInterpolationHandler queues the second of two syncs; this client keeps one.
        boolean queues = version.isNewerThanOrEquals(ClientVersion.V_26_3);
        for (int before = 1; before <= 3; before++) {
            for (int since = 0; since <= 3; since++) {
                for (int seated = 0; seated <= 2; seated++) {
                    for (Boolean followed : new Boolean[] {null, true, false}) {
                        if (queues && Boolean.TRUE.equals(followed) && before < 3) continue;
                        for (boolean claims : new boolean[] {false, true}) {
                            String row = before + " before the sync, " + since + " since, " + seated + " seated, followed "
                                    + followed + ", claims " + claims;
                            try (var m = new Mount(type, version)) {
                                m.ride(8);
                                if (followed != null) {
                                    Vec3 near = m.at.subtract(0, 0, 0.1);
                                    m.sync(near, true);
                                    if (followed) m.path(near);
                                }
                                m.getOff();
                                if (!claims) m.select(OTHER);
                                for (int tick = 0; tick < before; tick++) m.beside();
                                Vec3 to = m.at.subtract(0, 0, 0.1);
                                m.sync(to, true);
                                m.path(to);
                                for (int tick = 0; tick < since; tick++) m.beside();
                                m.getOn(claims);
                                if (!claims) {
                                    for (int tick = 0; tick < seated; tick++) m.away();
                                    m.select(ITEM);
                                }
                                m.ride(6);
                                assertEquals("", m.first, row);
                                m.assertClean();
                            }
                        }
                    }
                }
            }
        }
    }

    /** The server's movement waits for a client that stalls and then comes in one gap, in which the hand changes. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void manySyncsOfOneGapMeetEitherHand(String type, ClientVersion version) throws Exception {
        // SteppedInterpolationHandler queues the second of two syncs; this client keeps one.
        boolean queues = version.isNewerThanOrEquals(ClientVersion.V_26_3);
        for (int syncs = 3; syncs <= 7; syncs++) {
            for (int from = 0; from < syncs; from++) {
                for (int to = from; to <= (queues ? Math.min(from + 1, syncs) : syncs); to++) {
                    if (queues && syncs > 5 && from > 0 && to < syncs) continue;
                    for (boolean steered : new boolean[] {true, false}) {
                        try (var m = new Mount(type, version)) {
                            m.ride(8);
                            m.select(OTHER);
                            if (steered) m.ride(1);
                            else m.away();
                            for (int sync = 0; sync < syncs; sync++) {
                                Vec3 near = m.at.subtract(0, 0, 0.04 * (sync + 1));
                                m.sync(near, true);
                                if (sync >= from && sync < to) m.path(near);
                            }
                            m.select(ITEM);
                            for (int tick = 0; tick < 6; tick++) {
                                m.ride(1);
                                assertEquals("", m.first, syncs + " syncs, followed " + from + " to " + to);
                                m.assertClean();
                            }
                        }
                    }
                }
            }
        }
    }

    /** A steered tick from rest ends where the server's path goes: the same report on the path and off it. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aStepOntoThePathsTargetLeavesEitherState(String type, ClientVersion version) throws Exception {
        for (boolean followed : new boolean[] {true, false}) {
            for (boolean away : new boolean[] {true, false}) {
                try (var m = new Mount(type, version)) {
                    m.ride(8);
                    m.motion(Vec3.ZERO);
                    m.select(OTHER);
                    for (int tick = 0; tick < 2; tick++) m.away();
                    Vec3 next = m.at.add(0, 0, m.speedOf(1));
                    m.sync(next, true);
                    if (followed) m.path(next);
                    m.select(ITEM);
                    m.ride(1);
                    if (away) {
                        m.select(OTHER);
                        m.away();
                        m.select(ITEM);
                    }
                    m.ride(6);
                    assertEquals("", m.first, "followed " + followed + " away " + away);
                    m.assertClean();
                }
            }
        }
    }

    /** MultiPlayerGameMode#tick claims the item, a hotbar key leaves it and an attack claims the slot of that key. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aTickThatBeganWithTheItemLeavesEitherState(String type, ClientVersion version) throws Exception {
        for (boolean followed : new boolean[] {true, false}) {
            try (var m = new Mount(type, version)) {
                m.ride(8);
                m.select(OTHER);
                for (int tick = 0; tick < 2; tick++) m.away();
                Vec3 near = m.at.subtract(0, 0, 0.4);
                m.sync(near, true);
                if (followed) m.path(near);
                m.select(ITEM);
                m.select(OTHER);
                for (int tick = 0; tick < 2; tick++) m.away();
                m.select(ITEM);
                m.ride(6);
                assertEquals("", m.first, "followed " + followed);
                m.assertClean();
            }
        }
    }

    /** The wheel leaves the item and comes back between the mount and the next tick, with a sync in between. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aSyncRightAfterTheMountMeetsEitherHand(String type, ClientVersion version) throws Exception {
        for (boolean followed : new boolean[] {true, false}) {
            try (var m = new Mount(type, version)) {
                Mockito.when(m.f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
                m.ride(5);
                m.remount(2, true);
                Vec3 near = m.at.subtract(0, 0, 0.1);
                m.sync(near, true);
                if (followed) m.path(near);
                for (int tick = 0; tick < 6; tick++) {
                    assertFalse(m.withheld(0), "followed " + followed + ", tick " + tick);
                    PredictionResult result = m.f.player.checkManager.getSimulationProcessor().getLastPrediction();
                    assertTrue(exact(result), "followed " + followed + ", tick " + tick + ": " + describe(result));
                }
                m.assertClean();
            }
        }
    }

    /** A rider who steers by key, but neither did before the gap nor claimed the item, followed its movement. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aRiderWhoDidNotSteerFollowsTheLastSync(String type, ClientVersion version) throws Exception {
        for (boolean follows : new boolean[] {true, false}) {
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                for (int tick = 0; tick < 3; tick++) m.away();
                Vec3 near = m.at.subtract(0, 0, 0.3);
                m.sync(near, true);
                if (follows) m.path(near);
                VehicleOffset check = m.f.player.checkManager.getCheck(VehicleOffset.class);
                double before = check.violations;
                m.withheld(0);
                assertEquals(!follows, check.violations > before);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void aFasterMountWithoutAClaimedItemIsSetBack(String type, ClientVersion version) throws Exception {
        try (var m = new Mount(type, version)) {
            m.ride(5);
            m.select(OTHER);
            m.ride(20);
            m.assertClean();
            assertFalse(exact(m.step(0.2)));
            assertTrue(m.f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** The item is claimed at the start of a tick, or with a use after the key that selected it. */
    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void aClaimedItemLetsTheMountGoOn(String type, ClientVersion version) throws Exception {
        try (var m = new Mount(type, version)) {
            m.ride(5);
            for (int swap = 0; swap < 4; swap++) {
                m.select(OTHER);
                m.ride(2);
                if (swap % 2 == 0) m.select(OTHER);
                m.select(ITEM);
                m.ride(1);
            }
            m.assertClean();
        }
    }

    /**
     * Minecraft#handleKeybinds takes the hotbar keys before an attack or a use claims a slot, and nothing claims one after
     * the mount moved: an item claimed and left before the move, or claimed after it, did not steer the mount.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void anItemClaimedAroundTheMoveDoesNotSteer(String type, ClientVersion version) throws Exception {
        try (var m = new Mount(type, version)) {
            m.ride(5);
            m.select(ITEM);
            m.select(OTHER);
            assertTrue(m.withheld(0));
            assertTrue(m.isCorrected());
        }
        try (var m = new Mount(type, version)) {
            m.ride(5);
            m.select(OTHER);
            m.claimsAfterMove = true;
            m.ride(1);
            assertTrue(m.isCorrected());
        }
    }

    /**
     * MultiPlayerGameMode claims the slot before an attack or a use, which no hotbar key follows: the hand that acts
     * steers in the same tick. A dig's start and its abort claim none.
     */
    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void theHandThatActsSteersTheMount(String type, ClientVersion version) throws Exception {
        for (Act act : Act.values()) {
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                m.ride(3);
                m.act(act);
                if (act.claims) {
                    assertTrue(m.withheld(0), act.name());
                    assertTrue(m.isCorrected(), act.name());
                } else {
                    m.ride(1);
                    m.assertClean();
                }
            }
            if (!act.claims) continue;
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                m.act(act);
                m.select(ITEM);
                assertTrue(m.withheld(0), act + " before the claim");
            }
            try (var m = new Mount(type, version)) {
                m.ride(5);
                m.select(OTHER);
                m.select(ITEM);
                m.act(act);
                m.ride(1);
                m.assertClean();
            }
        }
    }

    /** Every action comes from Minecraft#handleKeybinds, before the entities' tick that moves the mount. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void anActionAfterTheMoveIsCorrected(String type, ClientVersion version) throws Exception {
        for (Act act : Act.values()) {
            for (int slot : new int[] {OTHER, ITEM}) {
                try (var m = new Mount(type, version)) {
                    m.ride(5);
                    if (slot == OTHER) m.select(OTHER);
                    m.ride(3);
                    m.assertClean();
                    m.actsAfterMove = act;
                    assertFalse(m.withheld(0), act.name());
                    assertEquals(act.claims, m.isCorrected(), act + " with slot " + slot);
                }
            }
        }
    }

    /** MultiPlayerGameMode claims the slot with every action it sends, also one a check cancels. */
    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void anActionACheckCancelledCountsAllTheSame(String type, ClientVersion version) throws Exception {
        for (Act act : List.of(Act.ATTACK, Act.INTERACT)) {
            for (boolean after : new boolean[] {false, true}) {
                try (var m = new Mount(type, version)) {
                    BadPacketsW check = m.f.player.checkManager.getCheck(BadPacketsW.class);
                    check.setEnabled(true);
                    check.reload();
                    m.ride(5);
                    m.select(OTHER);
                    m.ride(3);
                    m.assertClean();
                    if (after) m.actsAfterMove = act;
                    else {
                        m.act(act);
                        m.select(ITEM);
                    }
                    assertEquals(!after, m.withheld(0), act.name());
                    assertTrue(check.violations > 0);
                    assertTrue(m.isCorrected(), act + (after ? " after the move" : " before the move"));
                }
            }
        }
    }

    /**
     * The server's own move_vehicle, handled with another item in hand, with a correction right behind it that the client
     * answers.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aServerMoveBeforeTheCorrectionLeavesItsAnswer(String type, ClientVersion version) throws Exception {
        for (boolean right : new boolean[] {true, false}) {
            for (int ticks = 0; ticks < 3; ticks++) {
                try (var m = new Mount(type, version)) {
                    BadPacketsVehicle check = m.f.player.checkManager.getCheck(BadPacketsVehicle.class);
                    check.setEnabled(true);
                    m.ride(12);
                    m.select(OTHER);
                    m.ride(3);
                    m.serverSends(m.at.subtract(0, 0, 0.6));
                    m.sent.clear();
                    m.f.player.getSetbackTeleportUtil().executeForceResync("test");
                    for (int tick = 0; tick < ticks; tick++) assertTrue(m.withheld(0));
                    m.f.pongThrough(m.serverMoves.poll().before());
                    if (right) {
                        m.readCorrections(true);
                        assertFalse(m.isCorrected(), ticks + " ticks before the answer");
                        assertEquals(0, check.violations);
                        for (int tick = 0; tick < 6; tick++) m.ride(1);
                        assertEquals("", m.first, ticks + " ticks before the answer");
                        m.assertClean();
                    } else {
                        m.f.pongThrough(m.f.player.getSetbackTeleportUtil()
                                .getRequiredSetBack()
                                .getTeleportData()
                                .getTransaction());
                        m.f.moveVehicle(m.at.add(0, 0, 0.4), 0, 0, m.onGround);
                        assertTrue(check.violations > 0);
                        assertTrue(m.isCorrected());
                    }
                }
            }
        }
    }

    private enum Act {
        ATTACK(true),
        INTERACT(true),
        USE(true),
        USE_ON(true),
        RELEASE_USE_ITEM(true),
        STAB(true),
        STOP_DESTROY_BLOCK(true),
        START_DESTROY_BLOCK(false),
        ABORT_DESTROY_BLOCK(false);

        private final boolean claims;

        Act(boolean claims) {
            this.claims = claims;
        }
    }

    /**
     * The client ticks a steered mount until ClientPacketListener#handleMoveVehicle reads a correction, along the path
     * the server set and with its boost. A correction that names the path's target leaves the mount on it.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_2,false", "pig,V_1_21_4,false", "strider,V_1_21_2,false", "strider,V_1_21_4,false",
        "pig,V_1_21_2,true", "pig,V_1_21_4,true", "strider,V_1_21_2,true", "strider,V_1_21_4,true",
        "pig,V_1_21_11,false", "pig,V_26_2,false", "pig,V_26_3,false",
        "strider,V_1_21_11,false", "strider,V_26_2,false", "strider,V_26_3,false",
        "pig,V_1_21_11,true", "pig,V_26_2,true", "pig,V_26_3,true",
        "strider,V_1_21_11,true", "strider,V_26_2,true", "strider,V_26_3,true"
    })
    void aCorrectedMountGoesOnFromTheTicksBeforeTheAnswer(String type, ClientVersion version, boolean boosted)
            throws Exception {
        for (int withheld = 0; withheld < 5; withheld++) {
            for (boolean obeys : new boolean[] {true, false}) {
                try (var m = new Mount(type, version)) {
                    String row = withheld + " ticks" + (obeys ? "" : " unread");
                    m.ride(8);
                    if (boosted) m.boost(140);
                    m.correctedOnItsPath();
                    for (int tick = 0; tick < withheld; tick++) assertTrue(m.withheld(0), row);
                    if (!obeys) {
                        m.select(OTHER);
                        m.readCorrections(false);
                        for (int tick = 0; tick < 4; tick++) m.away();
                        m.select(ITEM);
                        assertTrue(m.withheld(0), row);
                    }
                    m.readCorrections(true);
                    assertFalse(m.isCorrected(), row);
                    for (int tick = 0; tick < 6; tick++) {
                        m.ride(1);
                        assertEquals("", m.first, row);
                    }
                    m.assertClean();
                }
            }
        }
    }

    /**
     * From 26.3 ServerGamePacketListenerImpl#handleMoveVehicle sends a mount back where the server has it when the slot
     * the client claimed doesn't steer it. ClientPacketListener#handleMoveVehicle reads the hand of that moment.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void theServersOwnMoveMeetsEitherHand(String type, ClientVersion version) throws Exception {
        for (double back : new double[] {0, 0.15, 1.2}) {
            for (int steersAt = 0; steersAt < 8; steersAt++) {
                try (var m = new Mount(type, version)) {
                    m.ride(12);
                    m.select(OTHER);
                    for (int move = 0; move < 3; move++) {
                        m.ride(4);
                        m.serverMoves(m.at.subtract(0, 0, back), (steersAt >> move & 1) == 1);
                    }
                    m.ride(6);
                    assertEquals("", m.first, back + " back, " + steersAt);
                    m.assertClean();
                    assertTrue(m.corrections.isEmpty());
                }
            }
        }
    }

    /**
     * ServerGamePacketListenerImpl#handleMoveVehicle leaves its mount behind while the claimed slot doesn't steer it. It
     * takes moves again a tick after the claim, and answers each one more than 10 blocks off with its own place, also
     * those sent before the client read the first answer.
     */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aLateClaimMeetsTheServersMount(String type, ClientVersion version) throws Exception {
        for (int silent : new int[] {20, 100, 140}) {
            for (int lag = 0; lag <= 4; lag++) {
                try (var m = new Mount(type, version)) {
                    for (int x = -1; x <= 1; x++)
                        for (int z = 0; z <= 31; z++)
                            m.f.player.compensatedWorld.updateBlock(
                                    new BlockPos(x, FLOOR_Y - 1, z),
                                    DataTables.defaults().registry().block("minecraft:stone").defaultState());
                    for (int tick = 0; tick < 3; tick++) m.f.player.compensatedWorld.removeInvalidPistonLikeStuff();
                    m.ride(5);
                    Vec3 server = m.at;
                    m.select(OTHER);
                    m.ride(silent);
                    boolean tooFar = m.at.distanceTo(server) > 10;
                    m.select(ITEM);
                    var answers = new ArrayDeque<Integer>();
                    int back = 0;
                    for (int tick = 0; tick < 24; tick++) {
                        while (!answers.isEmpty() && answers.peek() <= tick) {
                            answers.poll();
                            m.reads(m.serverMoves.poll(), true);
                            back++;
                        }
                        m.ride(1);
                        String row = silent + " silent, lag " + lag + ", tick " + tick;
                        assertEquals("", m.first, row);
                        m.assertClean();
                        if (tick == 0) continue;
                        if (m.at.distanceTo(server) > 10) {
                            m.serverSends(server);
                            answers.add(tick + 1 + lag);
                        } else server = m.at;
                    }
                    assertEquals(tooFar, back > 0);
                    assertTrue(m.at.distanceTo(server) < 1.0E-9);
                    assertTrue(m.corrections.isEmpty());
                }
            }
        }
    }

    /** Over x = 0 and z = 0 a box rounds to another middle than the place its mount was moved to. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_11", "pig,V_26_2", "pig,V_26_3", "strider,V_1_21_11", "strider,V_26_2", "strider,V_26_3"
    })
    void aMountOverTheOriginFollowsTheServer(String type, ClientVersion version) throws Exception {
        for (int place = 0; place < 20; place++) {
            for (int away = 0; away <= 7; away++) {
                try (var m = new Mount(type, version)) {
                    for (int x = -2; x <= 1; x++)
                        for (int z = -3; z <= 4; z++)
                            m.f.player.compensatedWorld.updateBlock(
                                    new BlockPos(x, FLOOR_Y - 1, z),
                                    DataTables.defaults().registry().block("minecraft:stone").defaultState());
                    for (int tick = 0; tick < 3; tick++) m.f.player.compensatedWorld.removeInvalidPistonLikeStuff();
                    m.select(OTHER);
                    m.teleport(new Vec3(-0.4 + place * 0.041, FLOOR_Y, -0.4 + place * 7 % 20 * 0.033), false, true);
                    for (int tick = 0; tick < 5; tick++) m.away();
                    m.select(ITEM);
                    m.ride(1 + place % 3);
                    m.select(OTHER);
                    m.away();
                    Vec3 near = m.at.add(0.12, 0, 0.17);
                    m.sync(near, true);
                    m.path(near);
                    for (int tick = 0; tick < away; tick++) m.away();
                    m.select(ITEM);
                    m.ride(6);
                    assertEquals("", m.first, "place " + place + ", " + away + " ticks away");
                    m.assertClean();
                }
            }
        }
    }

    /** A move the mount can't make doesn't place it, also while a correction is on its way. */
    @ParameterizedTest
    @CsvSource({
        "pig,V_1_21_2", "pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_2", "strider,V_1_21_11", "strider,V_26_2"
    })
    void aWrongMoveBeforeTheAnswerDoesNotCount(String type, ClientVersion version) throws Exception {
        for (double further : new double[] {0.03, 0.2}) {
            try (var m = new Mount(type, version)) {
                m.ride(8);
                m.correctedOnItsPath();
                for (int tick = 0; tick < 4; tick++) assertTrue(m.withheld(0));
                Vec3 before = m.f.player.compensatedEntities.getEntity(MOUNT).clientPhysicalPosition;
                assertTrue(m.withheld(further));
                assertEquals(before, m.f.player.compensatedEntities.getEntity(MOUNT).clientPhysicalPosition);
                for (int tick = 0; tick < 40; tick++) assertTrue(m.withheld(0));
                assertTrue(m.isCorrected());
            }
        }
    }

    /** A client that rides on without an answer stays where the server has it. */
    @ParameterizedTest
    @CsvSource({"pig,V_1_21_11", "pig,V_26_2", "strider,V_1_21_11", "strider,V_26_2"})
    void aClientThatIgnoresACorrectionIsHeld(String type, ClientVersion version) throws Exception {
        try (var m = new Mount(type, version)) {
            m.ride(8);
            Vec3 stands = m.correctedOnItsPath();
            for (int tick = 0; tick < 60; tick++) {
                m.f.pongThrough(m.f.player.lastTransactionSent.get());
                assertTrue(m.withheld(0));
            }
            assertTrue(m.isCorrected());
            Vec3d to = m.corrections.getLast().position();
            assertTrue(new Vec3(to.x(), to.y(), to.z()).distanceTo(stands) < 0.2);
        }
    }

    /** A rider without the item in the hotbar is refused at once and still flagged for it. */
    @ParameterizedTest
    @CsvSource({"pig", "strider"})
    void steeringWithoutTheItemStaysFlagged(String type) throws Exception {
        try (var m = new Mount(type, ClientVersion.V_26_2)) {
            m.ride(5);
            m.select(OTHER);
            m.f.player.getInventory().inventory.getInventoryStorage()
                    .setItem(Inventory.HOTBAR_OFFSET + ITEM, SimItemStack.EMPTY);
            VehicleC check = m.f.player.checkManager.getCheck(VehicleC.class);
            check.setEnabled(true);
            for (int tick = 1; tick <= 4; tick++) {
                assertTrue(m.withheld(0));
                assertEquals(tick, check.violations);
            }
        }
    }

    /** The distance the mount fell is its own state's, also after another state was put in its place. */
    @Test
    void anotherStateLeavesTheMountItsFallDistance() throws Exception {
        try (var m = new Mount("pig", ClientVersion.V_1_21_11)) {
            twoStatesOneTarget(m, false);
            var entities = m.f.player.compensatedEntities;
            var mount = entities.getEntity(MOUNT);
            mount.keptFallDistance = 1.5;
            int[] states = new int[1];
            entities.vehicles.replayOnOtherRootStates(mount, () -> {
                states[0]++;
                mount.keptFallDistance = 4;
            });
            assertTrue(states[0] > 0);
            assertEquals(1.5, mount.keptFallDistance);
        }
    }

    /** A sync the client {@code followed} or not, then a teleport, whose path hides where each state is. */
    private static void twoStatesOneTarget(Mount m, boolean followed) throws Exception {
        m.ride(8);
        Vec3 near = m.at.subtract(0.05, 0, 0.05);
        m.sync(near, true);
        if (followed) m.path(near);
        m.select(OTHER);
        for (int tick = 0; tick < 3; tick++) m.away();
        m.teleport(m.at.subtract(0, 0, 0.3), false, true);
        m.select(ITEM);
    }

    /** A sync the client {@code followed} or not, a block that moves the mount across its way, and the item back later. */
    private static Mount pushed(
            String type, ClientVersion version, String block, boolean followed, int awayBefore, boolean obeys)
            throws Exception {
        var m = new Mount(type, version);
        m.ride(8);
        Vec3 near = m.at.subtract(0, 0, 0.05);
        m.sync(near, true);
        if (followed) m.path(near);
        m.select(OTHER);
        for (int tick = 0; tick < awayBefore; tick++) m.away();
        m.block(block, obeys);
        for (int tick = 0; tick < 12; tick++) m.away();
        m.select(ITEM);
        return m;
    }

    /** A move_vehicle of the server between its two pings. */
    private record ServerMove(Vec3 to, int before, int after) {}

    /** A saddled mount on a flat floor, moved as LivingEntity#aiStep and InterpolationHandler#interpolate move it. */
    private static final class Mount implements AutoCloseable {
        private final JavaTickFixture f;
        private final boolean pig;
        private Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
        private double z;
        private double y;
        private boolean onGround;
        private Vec3 target;
        private double steppedX;
        private double steppedZ;
        private double x;
        private String block;
        private int moves;
        private float progress;
        private boolean claimsAfterMove;
        private Act actsAfterMove;
        private final ArrayDeque<ServerMove> serverMoves = new ArrayDeque<>();
        private boolean withholds;
        private Vec3 left;
        /** The timer rejects the ends of the client's ticks. */
        private boolean rejects;
        private boolean withheld;
        private final ArrayDeque<Object> sent = new ArrayDeque<>();
        private int boostTotal;
        private int boostTime;
        private final List<ClientboundMoveVehicle> corrections = new ArrayList<>();
        private boolean peeking;
        private float peek;
        private String liquid;
        private boolean inLava;
        private final double height;
        private int steps;
        private boolean flagged;
        private String first = "";

        private Mount(String type, ClientVersion version) throws Exception {
            this(type, version, false);
        }

        private Mount(String type, ClientVersion version, boolean besideShulker) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.fixture.registrar.register(routes -> routes.send(
                    ClientboundPackets.MOVE_VEHICLE, PacketListenerPriority.LOW, (event, player, packet) -> {
                        corrections.add(packet);
                        sent.add(packet);
                        new PacketServerTeleport().onMoveVehicle(event, player, packet);
                    }));
            f.fixture.registrar.register(routes -> routes.send(
                    ClientboundPackets.ENTITY_MOTION, PacketListenerPriority.LOW, (event, player, packet) -> {
                        if (packet.entityId() == MOUNT) sent.add(packet);
                        player.packetEntityReplication.onSetEntityMotion(event, player, packet);
                    }));
            if (besideShulker) {
                // ClientLevel#tickEntities runs the entities in the order they were added.
                f.addEntity(SHULKER, "minecraft:shulker", new Vec3(-0.5, FLOOR_Y, 1.5));
                metadata(new EntityMetadata.Entry(
                        WatchableIndexUtil.SHULKER_ATTACH_FACE,
                        Direction.WEST,
                        ByteBuffer.wrap(new byte[] {
                            (byte) WatchableIndexUtil.SHULKER_ATTACH_FACE, 11, (byte) Direction.WEST.ordinal()
                        })));
            }
            pig = type.equals("pig");
            height = pig ? 0.9F : 1.7F;
            f.player.xRot = 0;
            f.player.yRot = 0;
            f.player.setExperimentalChecks(true);
            for (Class<? extends Check> check : List.of(VehicleOffset.class, OffsetHandler.class)) {
                Check enabled = f.player.checkManager.getCheck(check);
                enabled.setEnabled(true);
                enabled.reload();
            }
            f.place(at.add(0, 1, 0), Vec3.ZERO);
            f.addEntity(MOUNT, "minecraft:" + type, at);
            f.pongThrough(f.player.lastTransactionSent.get());
            var hotbar = f.player.getInventory().inventory.getInventoryStorage();
            hotbar.setItem(
                    Inventory.HOTBAR_OFFSET + ITEM,
                    ItemUtil.modelItems()
                            .stack(pig ? "minecraft:carrot_on_a_stick" : "minecraft:warped_fungus_on_a_stick", 1));
            hotbar.setItem(Inventory.HOTBAR_OFFSET + OTHER, ItemUtil.modelItems().stack("minecraft:iron_sword", 1));
            select(OTHER);
            f.setPassengers(MOUNT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 20; tick++) f.rideTick();
            saddle(true);
            select(ITEM);
        }

        private void saddle(boolean on) {
            f.equip(
                    MOUNT,
                    EquipmentSlot.SADDLE,
                    on ? ItemUtil.modelItems().stack("minecraft:saddle", 1) : SimItemStack.EMPTY);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        private void act(Act act) {
            BlockPos floor = new BlockPos((int) Math.floor(at.x), FLOOR_Y - 1, (int) Math.floor(at.z) + 1);
            switch (act) {
                case ATTACK, INTERACT ->
                    receive(
                            ServerboundPackets.INTERACT,
                            new ServerboundInteract(
                                    SECOND,
                                    act == Act.ATTACK ? InteractAction.ATTACK : InteractAction.INTERACT,
                                    Hand.MAIN_HAND,
                                    Optional.empty(),
                                    false));
                case USE -> receive(ServerboundPackets.USE_ITEM, new ServerboundUseItem(Hand.MAIN_HAND, 1, 0, 0));
                case USE_ON ->
                    receive(
                            ServerboundPackets.USE_ITEM_ON,
                            new ServerboundUseItemOn(Hand.MAIN_HAND, floor, Direction.UP, new Vec3d(0.5, 1, 0.5), false, false, 1));
                default ->
                    receive(
                            ServerboundPackets.PLAYER_ACTION,
                            new ServerboundPlayerAction(PlayerAction.valueOf(act.name()), floor, Direction.UP, 1));
            }
        }

        private void dig(PlayerAction action, BlockPos at) {
            receive(ServerboundPackets.PLAYER_ACTION, new ServerboundPlayerAction(action, at, Direction.UP, 1));
        }

        private <T extends ServerboundPacket> void receive(PacketType<T> type, T packet) {
            var event = f.event(type, packet);
            f.player.checkManager.dispatchEarlyReceive(event);
            if (event.isCancelled()) f.player.checkManager.onEarlyCancel(packet);
            else CheckManagerListener.receiveGeneric(event, f.player);
        }

        /**
         * Off the mount, {@code apart} ticks beside it and on again with the item claimed; {@code reads}: the hand still
         * holds it when the client handles the move_vehicle packets behind the mount.
         */
        private void remount(int apart, boolean reads) {
            f.setPassengers(MOUNT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            Vec3 beside = new Vec3(at.x + 1.5, FLOOR_Y, at.z);
            f.playerPosition(beside, Vec3.ZERO, Set.of());
            for (int tick = 0; tick < apart; tick++) {
                aiStep(false);
                f.tick(beside, true);
            }
            select(ITEM);
            aiStep(false);
            f.tick(beside, true);
            var packet = new ClientboundSetPassengers(MOUNT, List.of(f.player.entityID));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
            int moves = 0;
            for (CultWrite write : event.getWritesAfterSend()) {
                if (write.packet() instanceof ClientboundEntityMotion) x = y = z = 0;
                if (!(write.packet() instanceof ClientboundMoveVehicle move)) continue;
                moves++;
                if (!reads) continue;
                Vec3 to = new Vec3(move.position().x(), move.position().y(), move.position().z());
                if (to.distanceTo(steps > 0 ? target : at) > 1.0E-5F) {
                    steps = 0;
                    at = to;
                }
                f.moveVehicle(steps > 0 ? target : at, 0, 0, onGround);
            }
            assertTrue(moves > 0, "the mount was not placed");
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        private void getOff() {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.setPassengers(MOUNT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            left = new Vec3(at.x + 1.5, FLOOR_Y, at.z);
            f.playerPosition(left, Vec3.ZERO, Set.of());
        }

        /** A client tick on foot, beside the mount. */
        private void beside() {
            aiStep(false);
            f.tick(left, true);
        }

        /** {@code reads}: the hand holds the item when the client handles the move_vehicle packets behind the mount. */
        private void getOn(boolean reads) {
            var packet = new ClientboundSetPassengers(MOUNT, List.of(f.player.entityID));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
            for (CultWrite write : event.getWritesAfterSend()) {
                if (write.packet() instanceof ClientboundEntityMotion) x = y = z = 0;
                if (!reads || !(write.packet() instanceof ClientboundMoveVehicle move)) continue;
                Vec3 to = new Vec3(move.position().x(), move.position().y(), move.position().z());
                if (to.distanceTo(steps > 0 ? target : at) > 1.0E-5F) {
                    steps = 0;
                    at = to;
                }
                f.moveVehicle(steps > 0 ? target : at, 0, 0, onGround);
            }
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        /** The rider leaves the mount and is back before the next tick; where the mount then comes to rest. */
        private Vec3 offAndOnAgain() {
            for (int riders = 0; riders < 2; riders++) {
                f.setPassengers(MOUNT, riders == 0 ? List.of() : List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
            }
            path(at);
            sync(at, true);
            for (int tick = 0; tick < 4; tick++) away();
            motion(Vec3.ZERO);
            return at;
        }

        /** The server syncs the mount where the engine then corrects it to, and the client follows that path. */
        private Vec3 correctedOnItsPath() {
            Vec3 near = at.subtract(0, 0, 0.1);
            sync(near, true);
            path(near);
            ride(1);
            assertClean();
            sent.clear();
            f.player.getSetbackTeleportUtil().executeForceResync("test");
            return near;
        }

        /** A steered client tick, {@code further} than the mount travels; whether its move stays from the server. */
        private boolean withheld(double further) {
            withholds = true;
            step(further);
            withholds = false;
            return withheld;
        }

        /** A move_vehicle the server sends on its own; {@code steers}: the client holds the item when it reads it. */
        private void serverMoves(Vec3 to, boolean steers) {
            serverSends(to);
            reads(serverMoves.poll(), steers);
        }

        private void serverSends(Vec3 to) {
            f.player.sendTransaction();
            int before = f.player.lastTransactionSent.get();
            f.serverMoveVehicle(to, 0, 0);
            serverMoves.add(new ServerMove(to, before, f.player.lastTransactionSent.get()));
        }

        private void reads(ServerMove move, boolean steers) {
            f.pongThrough(move.before());
            if (steers) {
                if (move.to().distanceTo(steps > 0 ? target : at) > 1.0E-5F) {
                    steps = 0;
                    at = move.to();
                }
                f.moveVehicle(steps > 0 ? target : at, 0, 0, onGround);
            }
            f.pongThrough(move.after());
        }

        /** The client reads the corrections and velocities it was sent; {@code steers}: it holds the item meanwhile. */
        private void readCorrections(boolean steers) {
            for (Object packet; (packet = sent.poll()) != null; ) {
                if (packet instanceof ClientboundEntityMotion motion) {
                    Vec3 v = PacketCodecUtil.clientVelocityFromObserved(
                            ProtocolVersion.MODEL,
                            f.player.getClientVersion(),
                            new Vec3(motion.velocity().x(), motion.velocity().y(), motion.velocity().z()));
                    x = v.x;
                    y = v.y;
                    z = v.z;
                } else if (packet instanceof ClientboundMoveVehicle move && steers) {
                    f.pongThrough(f.player.getSetbackTeleportUtil()
                            .getRequiredSetBack()
                            .getTeleportData()
                            .getTransaction());
                    Vec3 to = new Vec3(move.position().x(), move.position().y(), move.position().z());
                    if (to.distanceTo(steps > 0 ? target : at) > 1.0E-5F) {
                        steps = 0;
                        at = to;
                    }
                    f.moveVehicle(steps > 0 ? target : at, 0, 0, onGround);
                }
            }
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        /** Pig#getRiddenSpeed and Strider#getRiddenSpeed. */
        private float speedOf(float boost) {
            return pig
                    ? (float) (0.25 * 0.225 * boost)
                    : (float) ((0.175F + 0.175F * (double) -0.34F) * 0.35F * boost);
        }

        private void boost(int total) {
            boostTotal = total;
            boostTime = 0;
            ((PacketEntityRideable) f.player.compensatedEntities.getEntity(MOUNT)).boost.onSynced(total, false);
        }

        /** ItemBasedSteering#tickBoost, then #boostFactor. */
        private float boostFactor() {
            if (boostTotal > 0 && boostTime++ > boostTotal) boostTotal = 0;
            return boostTotal == 0
                    ? 1
                    : 1.0F
                            + 1.15F
                                    * VanillaMath.sin(
                                            f.player.getClientVersion(),
                                            (float) boostTime / boostTotal * (float) Math.PI);
        }

        private boolean isCorrected() {
            var setback = f.player.getSetbackTeleportUtil().getRequiredSetBack();
            return setback != null && !setback.isComplete();
        }

        private void mountAgain(int mount) {
            f.setPassengers(MOUNT, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 2; tick++) f.tick(new Vec3(f.player.x, f.player.y, f.player.z), false);
            f.setPassengers(mount, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 4; tick++) f.rideTick();
        }

        private void secondRider() {
            f.player.compensatedEntities.addEntity(SECOND, EntityTypeIds.PLAYER, at.add(0, 1, 0), 0, 0, 0);
            f.setPassengers(MOUNT, List.of(f.player.entityID, SECOND));
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        private void assertSeated() {
            var entities = f.player.compensatedEntities;
            var mount = entities.getEntity(MOUNT);
            var second = entities.getEntity(SECOND);
            Vec3 seat = BoundingBoxSize.getRidingOffsetFromVehicle(
                    mount,
                    second,
                    f.player,
                    GetBoundingBox.getPacketEntityBoundingBox(
                            f.player,
                            mount.clientPhysicalPosition.x,
                            mount.clientPhysicalPosition.y,
                            mount.clientPhysicalPosition.z,
                            mount));
            var box = second.getPossibleMovementCollisionBoxes();
            Vec3 at = new Vec3((box.minX + box.maxX) / 2, box.minY, (box.minZ + box.maxZ) / 2);
            assertTrue(seat.distanceTo(at) < 1.0E-6, seat + " " + at);
        }

        /** The mount sits in a cart, with its rider, until the cart lets it go; Entity#positionRider keeps its codec base. */
        private void leaveCart() {
            select(OTHER);
            f.addEntity(CART, "minecraft:minecart", at.add(0.2, 0, 0));
            f.setPassengers(CART, List.of(MOUNT));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 3; tick++) f.rideTick();
            f.setPassengers(CART, List.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            motion(Vec3.ZERO);
            f.rideTick();
            at = f.player.compensatedEntities.getEntity(MOUNT).clientPhysicalPosition;
            select(ITEM);
        }

        private void turn(int entity, float yaw) {
            send(
                    ClientboundPackets.MOVE_ENTITY,
                    new ClientboundMoveEntity(entity, new EntityDelta.Linear((short) 0, (short) 0, (short) 0), yaw, 0, true, false, true));
        }

        private void peek() {
            metadata(EntityMetadata.Entry.byteValue(WatchableIndexUtil.SHULKER_PEEK, (byte) 40));
            peeking = true;
        }

        private void metadata(EntityMetadata.Entry entry) {
            var packet = new EntityMetadata(SHULKER, List.of(entry));
            var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
            f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        @SuppressWarnings("unchecked")
        private static PacketType<EntityMetadata> metadataType() {
            return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                    .filter(type -> type.recordClass() == EntityMetadata.class)
                    .findFirst()
                    .orElseThrow();
        }

        private void openShulker() {
            if (!peeking || peek == 0.4F) return;
            double before = physical();
            peek = Math.min(peek + 0.05F, 0.4F);
            if (at.x - HALF_WIDTH >= physical()) return;
            at = at.add(physical() - before, 0, 0);
            onGround = false;
        }

        /** Shulker#getPhysicalPeek. */
        private float physical() {
            return 0.5F
                    - VanillaMath.sin(f.player.getClientVersion(), (0.5F + peek) * (float) Math.PI) * 0.5F;
        }

        private void select(int slot) {
            f.selectHotbarSlot(slot);
        }

        private void motion(Vec3 motion) {
            z = motion.z;
            y = motion.y;
            send(
                    ClientboundPackets.ENTITY_MOTION,
                    new ClientboundEntityMotion(MOUNT, new Vec3d(motion.x, motion.y, motion.z)));
        }

        /** ClientPacketListener#handleAddEntityMotion. */
        private void impulse(double along) {
            z += along;
            var entities = f.player.compensatedEntities;
            assertTrue(entities.vehicles.addClientboundVehicleVelocity(entities.getEntity(MOUNT), new Vec3(0, 0, along)));
        }

        private Vec3 rider() {
            return f.player.compensatedEntities.playerEntity.clientPhysicalPosition;
        }

        /** An entity_position_sync the client handles before its next tick; {@link #path} for a client that follows it. */
        private void sync(Vec3 to, boolean ground) {
            send(
                    ClientboundPackets.ENTITY_POSITION_SYNC,
                    new ClientboundEntityPositionSync(
                            MOUNT, new PositionPath.Linear(new Vec3d(to.x, to.y, to.z)), 0, 0, ground));
        }

        /** A teleport_entity to {@code to}, or by it, without motion; only a client that {@code obeys} also moves the mount. */
        private void teleport(Vec3 to, boolean relative, boolean obeys) {
            if (obeys) path(relative ? (steps > 0 ? target : at).add(to) : to);
            z = 0;
            y = 0;
            onGround = true;
            send(
                    ClientboundPackets.TELEPORT_ENTITY,
                    new ClientboundTeleportEntity(
                            MOUNT,
                            new Vec3d(to.x, to.y, to.z),
                            Vec3d.ZERO,
                            0,
                            0,
                            relative ? Set.of(Relative.X, Relative.Y, Relative.Z) : Set.of(),
                            true));
        }

        private void path(Vec3 to) {
            target = to;
            steppedX = at.x;
            steppedZ = at.z;
            steps = 3;
            onGround = true;
        }

        /** A piston or shulker box west of the mount, or a piston that slides honey under it, opens with the next tick. */
        private void block(String name, boolean obeys) {
            BlockRegistry blocks = DataTables.defaults().registry();
            var world = f.player.compensatedWorld;
            int blockZ = (int) Math.floor(at.z);
            boolean lid = name.equals("shulker_box");
            boolean under = name.equals("honey_block");
            BlockPos moved = under ? new BlockPos(0, FLOOR_Y - 1, blockZ) : new BlockPos(-1, FLOOR_Y, blockZ);
            BlockPos base = lid ? moved : moved.west();
            int state = blocks.with(blocks.block(lid ? "minecraft:shulker_box" : "minecraft:piston").defaultState(), "facing", "east");
            // Honey takes the movable blocks it touches along.
            if (under) {
                int obsidian = blocks.block("minecraft:obsidian").defaultState();
                for (int x = 0; x < 2; x++)
                    for (BlockPos beside : List.of(
                            moved.offset(x, 0, -1), moved.offset(x, 0, 1), moved.offset(x, -1, 0)))
                        world.updateBlock(beside, obsidian);
                world.updateBlock(moved.offset(2, 0, 0), obsidian);
                world.updateBlock(moved.east(), blocks.block("minecraft:air").defaultState());
            }
            world.updateBlock(moved, blocks.block("minecraft:" + name).defaultState());
            world.updateBlock(base, state);
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff();
            var packet = new ClientboundBlockEvent(base, lid ? 1 : 0, lid ? 1 : 5, blocks.blockIndex(state));
            var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_EVENT, packet, false);
            new PacketWorldReaderTwentySix().handleBlockEvent(f.player, event, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
            if (!obeys) return;
            block = name;
            moves = lid ? 10 : 2;
            progress = 0;
        }

        private boolean reportsLast() {
            return f.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
        }

        private double face() {
            if (peeking) return physical();
            if (block == null || block.equals("honey_block")) return Double.NEGATIVE_INFINITY;
            return block.equals("shulker_box") ? 0.5F * progress : progress;
        }

        private void blockEntities(boolean steered) {
            if (moves == 0) return;
            moves--;
            double before = progress;
            progress = Math.min(1, progress + (block.equals("shulker_box") ? 0.1F : 0.5F));
            double shove = progress - before;
            if (block.equals("honey_block") && (!onGround || at.x < before)) return;
            if (!block.equals("honey_block")) {
                double inside = progress - (at.x - HALF_WIDTH);
                if (inside <= 0) return;
                if (block.equals("slime_block") && (steered || !reportsLast()))
                    x = 1;
                shove = (block.equals("shulker_box") ? shove : Math.min(inside, shove)) + 0.01;
            }
            at = at.add(shove, 0, 0);
            if (steered) onGround = false;
        }

        /** Flowing from the block behind into the one the mount left last. */
        private void liquid(String name) {
            BlockRegistry blocks = DataTables.defaults().registry();
            int still = blocks.block("minecraft:" + name).defaultState();
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, -1), still);
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), blocks.with(still, "level", "2"));
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
            this.liquid = name;
        }

        private void currents() {
            if (liquid == null) return;
            var box = new SimpleCollisionBox(
                    at.x - HALF_WIDTH, at.y, at.z - HALF_WIDTH, at.x + HALF_WIDTH, at.y + height, at.z + HALF_WIDTH, false);
            Vec3 pushed = WaterCurrent.withNonPlayerCurrents(f.player, box, new Vec3(x, y, z));
            x = pushed.x;
            y = pushed.y;
            z = pushed.z;
            inLava = liquid.equals("lava") && at.z - HALF_WIDTH < 1;
        }

        private void away() {
            aiStep(false);
            blockEntities(false);
            if (!rejects) {
                f.rideTick();
                return;
            }
            RejectedRideTickTest.rot(f);
            endTick();
        }

        private void awayWithoutPath() {
            z *= 0.98;
            f.rideTick();
        }

        private void ride(int ticks) {
            for (int tick = 0; tick < ticks; tick++) {
                PredictionResult result = step(0);
                if (!exact(result) && !flagged) first = "tick " + tick + ": " + describe(result);
                flagged |= !exact(result);
            }
        }

        private void endTick() {
            if (!rejects) {
                f.tickEnd();
                return;
            }
            try {
                RejectedRideTickTest.rejectedTickEnd(f);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }

        private PredictionResult step(double further) {
            openShulker();
            aiStep(true);
            boolean ground = onGround;
            // LivingEntity#travelInAir: a controlled mount in the air moves with a tenth of its ridden speed.
            float ridden = speedOf(boostFactor());
            z += (ground ? ridden * (0.21600002F / (0.6F * 0.6F * 0.6F)) : ridden * 0.1F) + further;
            double landed = Math.max(at.y + y, FLOOR_Y);
            onGround = landed != at.y + y;
            at = new Vec3(at.x + x, landed, at.z + z);
            y = ((onGround ? 0 : y) - 0.08) * (double) 0.98F;
            z *= ground ? GROUND_FRICTION : 0.91F;
            x *= ground ? GROUND_FRICTION : 0.91F;
            Vec3 travelled = at;
            if (reportsLast()) blockEntities(true);
            Vec3 reported = steps > 0 ? target.add(at.x - travelled.x, 0, 0) : at;
            if (claimsAfterMove || withholds || rejects) {
                var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, onGround, false, false, true);
                f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
                withheld = f.moveVehicle(reported, 0, 0, onGround).isCancelled();
                if (claimsAfterMove) select(ITEM);
                if (actsAfterMove != null) act(actsAfterMove);
                actsAfterMove = null;
                claimsAfterMove = false;
                endTick();
                if (!reportsLast()) blockEntities(true);
                return f.player.checkManager.getSimulationProcessor().getLastPrediction();
            }
            PredictionResult result = f.rideTick(reported, onGround);
            if (!reportsLast()) blockEntities(true);
            return result;
        }

        private void aiStep(boolean steered) {
            if (!reportsLast()) currents();
            boolean interpolates = steps > 0;
            if (interpolates) {
                Vec3 shifted = target.add(at.x - steppedX, 0, at.z - steppedZ);
                // InterpolationHandler#interpolate follows what moved the entity only to a place without a collision.
                // Through 1.21.4 the lerp target is a fixed place.
                if (!legacy() && shifted.x - HALF_WIDTH > face()) target = shifted;
                at = new Vec3(at.x + (target.x - at.x) / steps, at.y, at.z + (target.z - at.z) / steps--);
                steppedX = at.x;
                steppedZ = at.z;
            }
            // From 26.3 Entity#commonTick steps the path before LivingEntity#aiStep asks whether one is left.
            if (reportsLast()) {
                interpolates = steps > 0;
                currents();
            }
            // LivingEntity#isEffectiveAi is false for a mob on a client through 1.21.4, whoever steers it.
            if (!interpolates && (!steered || legacy())) {
                x *= 0.98;
                z *= 0.98;
                y *= 0.98;
            }
            if (Math.abs(x) < 0.003) x = 0;
            if (Math.abs(z) < 0.003) z = 0;
            if (Math.abs(y) < 0.003) y = 0;
            if (inLava && !steered) {
                x *= 0.5;
                y = y * 0.5 + 0.05;
                z *= 0.5;
            }
        }

        private boolean legacy() {
            return f.player.getClientVersion().isOlderThan(ClientVersion.V_1_21_5);
        }

        private void assertClean() {
            assertFalse(flagged, first);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }

        private <T> void send(PacketType<T> type, T packet) {
            f.player.sendTransaction();
            var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
            Object raw = packet;
            if (raw instanceof ClientboundEntityMotion motion)
                f.player.packetEntityReplication.onSetEntityMotion(cast(event), f.player, motion);
            else if (raw instanceof ClientboundEntityPositionSync sync)
                f.player.packetEntityReplication.onEntityPositionSync(cast(event), f.player, sync);
            else if (raw instanceof ClientboundMoveEntity move)
                f.player.packetEntityReplication.onMoveEntity(cast(event), f.player, move);
            else if (raw instanceof ClientboundTeleportEntity teleport)
                f.player.packetEntityReplication.onTeleportEntity(cast(event), f.player, teleport);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        @SuppressWarnings("unchecked")
        private static <T> PacketSendEvent<T> cast(PacketSendEvent<?> event) {
            return (PacketSendEvent<T>) event;
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
