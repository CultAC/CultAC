package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.data.DisplayTracker;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.util.Arrays;
import org.jetbrains.annotations.Nullable;

/**
 * The displays a Java client holds that {@link CompensatedEntities#entityMap} leaves out. A display has no size and
 * nothing collides with, pushes or picks it, so where the client shows one matters only to its riders and vehicle, to a
 * camera on it and to a look at it. Until a packet makes one of those, a {@link DisplayTracker} keeps what was sent; the
 * proof of that packet then puts the display on the map, at its place in the client's tick order, for as long as the
 * client holds it.
 *
 * <p>With {@code track-display-entities} on, that packet is the first set_passengers that names the display. In both
 * modes the first move over a teleport_duration is one too: only stepping the display along places it. With it off,
 * riders that are all displays are left out where their vehicle reads nothing of them, and a player whose ride goes
 * over a display takes no flags of the {@link ac.cult.cultac.checks.ReadsRide} checks. The display under it is still
 * followed: dismounts and setbacks place the player by its seat.
 *
 * <p>Geyser's positions are proven per actor, so a Bedrock client's displays are always on the map.
 */
public class UntrackedDisplays {
    // How long after the server ended a ride the client may keep its flags off by holding back its answers.
    private static final long LATE_DISMOUNT_NANOS = 1_000_000_000L;
    private static final Runnable NOTHING = () -> {};

    private final CultPlayer player;
    private final CompensatedEntities entities;
    // Whether the server has the player ride over a display, and System#nanoTime when it last ended such a ride.
    private boolean sentRide;
    private long rideEndSentAt;

    UntrackedDisplays(CultPlayer player, CompensatedEntities entities) {
        this.player = player;
        this.entities = entities;
    }

    public static boolean isDisplay(int type) {
        return type == EntityTypeIds.BLOCK_DISPLAY
                || type == EntityTypeIds.ITEM_DISPLAY
                || type == EntityTypeIds.TEXT_DISPLAY;
    }

    /** What the server knows of an entity it spawns. */
    public TrackerData spawnSent(Vec3 position, float xRot, float yRot, int type, int transaction) {
        return isDisplay(type) && !player.isBedrockMovement()
                ? new DisplayTracker(position.x, position.y, position.z, xRot, yRot, type, transaction)
                : new TrackerData(position.x, position.y, position.z, xRot, yRot, type, transaction);
    }

    /** The display {@code id} names while nothing follows it, else null. */
    @Nullable
    public DisplayTracker untracked(int id) {
        return entities.getTrackedEntity(id) instanceof DisplayTracker display && !display.isFollowed()
                ? display
                : null;
    }

    /**
     * A set_passengers sent. Returns what to run at its proof before its passengers are applied, or null when no part of
     * the packet matters to the player and it needs no proof.
     */
    @Nullable
    public Runnable passengersSent(int vehicleId, int[] riders) {
        TrackerData vehicle = entities.getTrackedEntity(vehicleId);
        // ClientPacketListener#handleSetEntityPassengersPacket ignores a vehicle the client does not hold.
        if (vehicle == null) return NOTHING;
        boolean ignored = readsNoRiders(vehicle, riders);
        int[] before = vehicle.getSentRiders();
        if (before != null) {
            for (int id : before) {
                TrackerData rider = entities.getTrackedEntity(id);
                if (rider != null && rider.getSentVehicle() == vehicle) rider.setSentVehicle(null, 0);
            }
        }
        vehicle.setSentRiders(riders);
        for (int id : riders) {
            TrackerData rider = entities.getTrackedEntity(id);
            if (rider == null || rider == vehicle) continue;
            rider.setSentVehicle(vehicle, vehicleId);
            if (rider instanceof DisplayTracker display && display.isPlaceKnown()) {
                display.setPlaceKnown(false);
                display.setSeatedAt(player.lastTransactionSent.get() + 1);
            }
        }
        noteSentRide();
        if (ignored) return null;
        if (riders.length == 0 || player.isBedrockMovement()) return NOTHING;
        Runnable first = follow(vehicleId);
        for (int id : riders) {
            DisplayTracker display = untracked(id);
            if (display == null) continue;
            Runnable placed = place(id, display);
            Runnable earlier = first;
            first = earlier == null
                    ? placed
                    : () -> {
                        earlier.run();
                        placed.run();
                    };
        }
        return first == null ? NOTHING : first;
    }

    /**
     * Follows the untracked display {@code id}, and the vehicles it rides, from the packet being sent on. Returns what
     * to run at that packet's proof, or null when the display is no untracked one.
     */
    @Nullable
    public Runnable follow(int id) {
        DisplayTracker display = untracked(id);
        if (display == null) return null;
        TrackerData vehicle = sentVehicle(display);
        int vehicleId = display.getSentVehicleId();
        Runnable placed = place(id, display);
        if (vehicle == null) return placed;
        Runnable vehiclePlaced = follow(vehicleId);
        return () -> {
            placed.run();
            if (vehiclePlaced != null) vehiclePlaced.run();
            seat(vehicleId, id);
        };
    }

    private Runnable place(int id, DisplayTracker display) {
        display.setFollowed(true);
        Vec3 position = display.position();
        float xRot = display.getXRot();
        float yRot = display.getYRot();
        int duration = display.getTeleportDuration();
        Vec3 deltaMovement = display.getDeltaMovement();
        boolean inexact = display.isInexact() || !display.isPlaceKnown() && sentVehicle(display) == null;
        int level = player.compensatedWorld.level();
        return () -> {
            // The client dropped the display's level, or never took its spawn into it.
            if (level != player.compensatedWorld.level() || display.getClientTickOrder() == 0L) return;
            PacketEntity entity = entities.addEntity(
                    id, display.getEntityType(), position, xRot, yRot, 0, display.getClientTickOrder());
            entity.onDisplayTeleportDuration(duration);
            entity.deltaMovement = deltaMovement;
            if (inexact) entity.markPositionInexact();
        };
    }

    /** Seats {@code id} behind the riders already on the vehicle the server put it on earlier. */
    private void seat(int vehicleId, int id) {
        PacketEntity vehicle = entities.getEntity(vehicleId);
        PacketEntity rider = entities.getEntity(id);
        if (vehicle == null || rider == null || rider.getRiding() != null) return;
        int[] riders = new int[vehicle.passengers.size() + 1];
        for (int i = 0; i < riders.length - 1; i++)
            riders[i] = vehicle.passengers.get(i).getEntityId();
        riders[riders.length - 1] = id;
        entities.vehicles.applyVehiclePassengers(vehicleId, riders);
    }

    /** Whether nothing reads which {@code riders} {@code vehicle} has, before and after they are set. */
    private boolean readsNoRiders(TrackerData vehicle, int[] riders) {
        if (player.isBedrockMovement() || tracksRides()) return false;
        if (vehicle == entities.selfTrackedEntity) return false;
        if (vehicle instanceof DisplayTracker display
                ? display.isFollowed()
                : !carriesUnread(vehicle.getEntityType())) {
            return false;
        }
        return holdsUntrackedOnly(riders)
                && (vehicle.getSentRiders() == null || holdsUntrackedOnly(vehicle.getSentRiders()));
    }

    /** The vehicles, displays aside, that name tags and models ride and that move and collide alike with riders. */
    private static boolean carriesUnread(int type) {
        return type == EntityTypeIds.PLAYER
                || EntityTypeUtil.isType(type, "area_effect_cloud")
                || type == EntityTypeIds.ARMOR_STAND
                || type == EntityTypeIds.INTERACTION;
    }

    private boolean holdsUntrackedOnly(int[] ids) {
        return Arrays.stream(ids).allMatch(id -> entities.getTrackedEntity(id) == null || untracked(id) != null);
    }

    /** The server sent a login or respawn, whose new LocalPlayer rides nothing. */
    public void selfReplacementSent() {
        entities.selfTrackedEntity.setSentVehicle(null, 0);
        entities.selfTrackedEntity.setSentRiders(null);
        noteSentRide();
    }

    /** The server sent the removal of entities. */
    public void removalSent() {
        noteSentRide();
    }

    /** The client replaced its LocalPlayer: mounts sent after that replacement hold for {@code fresh}. */
    public void replaceSelf(TrackerData fresh) {
        TrackerData old = entities.selfTrackedEntity;
        fresh.setSentVehicle(old.getSentVehicle(), old.getSentVehicleId());
        fresh.setSentRiders(old.getSentRiders());
        entities.selfTrackedEntity = fresh;
        if (old.getSentRiders() == null) return;
        for (int id : old.getSentRiders()) {
            TrackerData rider = entities.getTrackedEntity(id);
            if (rider != null && rider.getSentVehicle() == old) rider.setSentVehicle(fresh, player.entityID);
        }
    }

    private void noteSentRide() {
        boolean rides = sentRideHoldsDisplay();
        if (sentRide && !rides) rideEndSentAt = System.nanoTime();
        sentRide = rides;
    }

    private boolean sentRideHoldsDisplay() {
        TrackerData rider = entities.selfTrackedEntity;
        for (int hops = 0; hops <= entities.serverPositionsMap.size(); hops++) {
            rider = sentVehicle(rider);
            if (rider == null) return false;
            if (isDisplay(rider.getEntityType())) return true;
        }
        return false;
    }

    @Nullable
    private TrackerData sentVehicle(TrackerData rider) {
        TrackerData vehicle = rider.getSentVehicle();
        return vehicle != null && entities.getTrackedEntity(rider.getSentVehicleId()) == vehicle ? vehicle : null;
    }

    /**
     * Whether {@code track-display-entities} is off and the client's own ride goes over a display. The server's packets
     * alone begin it; it ends when the client answers the packet that ends the ride, or soon after that was sent.
     */
    public boolean carrySelfUntracked() {
        PacketEntity vehicle = entities.playerEntity.getRiding();
        if (vehicle == null || tracksRides()) return false;
        if (!sentRide && System.nanoTime() - rideEndSentAt >= LATE_DISMOUNT_NANOS) return false;
        for (int hops = 0; vehicle != null && hops <= entities.entityMap.size(); hops++) {
            if (vehicle.isDisplay()) return true;
            vehicle = vehicle.getRiding();
        }
        return false;
    }

    /**
     * Whether {@code box} holds a display that the client shows on no vehicle and the map lacks; null while the client
     * may show one in and out of it.
     */
    @Nullable
    public Boolean anyIn(Box box) {
        boolean unresolved = false;
        for (Int2ObjectMap.Entry<TrackerData> entry : entities.serverPositionsMap.int2ObjectEntrySet()) {
            if (!(entry.getValue() instanceof DisplayTracker display)) continue;
            if (display.isFollowed() && entities.getEntity(entry.getIntKey()) != null) continue;
            Boolean in = isIn(display, box);
            if (Boolean.TRUE.equals(in)) return true;
            unresolved |= in == null;
        }
        for (TrackerData sent : entities.unprovenRemovals()) {
            if (!(sent instanceof DisplayTracker display)) continue;
            Boolean in = isIn(display, box);
            if (Boolean.TRUE.equals(in)) return true;
            unresolved |= in == null;
        }
        return unresolved ? null : Boolean.FALSE;
    }

    @Nullable
    private Boolean isIn(DisplayTracker display, Box box) {
        if (display.getClientTickOrder() == 0L) return false;
        int received = player.lastTransactionReceived.get();
        if (display.isPlaceKnown()) return display.isIn(box, received);
        return received >= display.getSeatedAt() || Boolean.FALSE.equals(display.isIn(box, received)) ? false : null;
    }

    private static boolean tracksRides() {
        return CultAPI.INSTANCE.getConfigManager().isTrackDisplayEntities();
    }
}
