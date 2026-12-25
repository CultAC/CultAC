package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;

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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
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

        /** An entity_position_sync the client handles before its next tick; {@link #path} for a client that follows it. */
        private void sync(Vec3 to, boolean ground) {
            send(
                    ClientboundPackets.ENTITY_POSITION_SYNC,
                    new ClientboundEntityPositionSync(
                            MOUNT, new PositionPath.Linear(new Vec3d(to.x, to.y, to.z)), 0, 0, ground));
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

        private void send(PacketType<ClientboundEntityPositionSync> type, ClientboundEntityPositionSync packet) {
            f.player.sendTransaction();
            var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
