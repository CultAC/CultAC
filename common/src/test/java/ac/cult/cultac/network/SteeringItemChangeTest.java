package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Pig and Strider#getControllingPassenger ask Player#isHolding whenever the client asks who moves the mount.
 * MouseHandler#onScroll changes the hand between two client ticks, before or after the packets the client handles there:
 * ClientPacketListener#handleEntityPositionSync sets the path and the onGround of a mount the rider does not steer by
 * then, and leaves one it steers alone. MultiPlayerGameMode#tick reports the slot at the start of the next tick, and only
 * a slot other than the last one it reported.
 */
class SteeringItemChangeTest {
    private static final int MOUNT = 100;
    private static final int ITEM = 0;
    private static final int OTHER = 1;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final double FALL = -0.08 * (double) 0.98F;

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

    /** A saddled mount on a flat floor, moved as LivingEntity#aiStep and InterpolationHandler#interpolate move it. */
    private static final class Mount implements AutoCloseable {
        private final JavaTickFixture f;
        private final float speed;
        private Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
        private double z;
        private double y;
        private boolean onGround;
        private Vec3 target;
        private double steppedZ;
        private int steps;
        private boolean flagged;
        private String first = "";

        private Mount(String type, ClientVersion version) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            boolean pig = type.equals("pig");
            speed = pig ? (float) (0.25 * 0.225) : (float) ((0.175F + 0.175F * (double) -0.34F) * 0.35F);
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
            f.equip(MOUNT, EquipmentSlot.SADDLE, ItemUtil.modelItems().stack("minecraft:saddle", 1));
            f.pongThrough(f.player.lastTransactionSent.get());
            select(ITEM);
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
            steppedZ = at.z;
            steps = 3;
            onGround = true;
        }

        private void away() {
            aiStep(false);
            f.rideTick();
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

        private PredictionResult step(double further) {
            aiStep(true);
            boolean ground = onGround;
            // LivingEntity#travelInAir: a controlled mount in the air moves with a tenth of its ridden speed.
            z += (ground ? speed * (0.21600002F / (0.6F * 0.6F * 0.6F)) : speed * 0.1F) + further;
            at = at.add(0, 0, z);
            onGround = y < 0;
            y = ((onGround ? 0 : y) - 0.08) * (double) 0.98F;
            z *= ground ? GROUND_FRICTION : 0.91F;
            Vec3 reported = steps > 0 ? target : at;
            return f.rideTick(reported, onGround);
        }

        private void aiStep(boolean steered) {
            if (steps > 0) {
                target = target.add(0, 0, at.z - steppedZ);
                at = new Vec3(at.x, at.y, at.z + (target.z - at.z) / steps--);
                steppedZ = at.z;
            } else if (!steered) {
                z *= 0.98;
                y *= 0.98;
            }
            if (Math.abs(z) < 0.003) z = 0;
            if (Math.abs(y) < 0.003) y = 0;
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
