package ac.cult.cultac.utils.latency;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import java.util.Arrays;

/**
 * The riding links as the server has sent them, ahead of the passenger graph the client holds once it answers them.
 * Each set_passengers is applied the way ClientPacketListener#handleSetEntityPassengersPacket applies it: the vehicle
 * ejects its passengers, and each listed passenger leaves any other vehicle to ride it (Entity#startRiding).
 */
public final class SentRidingGraph {
    private final Int2IntOpenHashMap vehicleOf = new Int2IntOpenHashMap();
    private final Int2ObjectOpenHashMap<int[]> passengersOf = new Int2ObjectOpenHashMap<>();
    // The transaction whose answer proves the client holds the last change sent to what each entity rides;
    // Integer.MAX_VALUE until provenAt names it.
    private final Int2IntOpenHashMap changeProvenAt = new Int2IntOpenHashMap();
    private final IntArrayList unproven = new IntArrayList();
    // Each proof provenAt named, as its transaction in the high half and the entity in the low half, in the order
    // named.
    private final LongArrayFIFOQueue proofs = new LongArrayFIFOQueue();
    // As changeProvenAt, for every entity: the last clear.
    private int clearProvenAt = Integer.MIN_VALUE;
    // Whether changes are kept for provenAt; a graph whose owner names no proofs keeps none.
    private final boolean proves;

    /** The links alone: {@link #provenAt} is never called on this graph. */
    public SentRidingGraph() {
        this(false);
    }

    /** With {@code proves}, each change waits for the proof the next {@link #provenAt} names. */
    SentRidingGraph(boolean proves) {
        this.proves = proves;
        changeProvenAt.defaultReturnValue(Integer.MIN_VALUE);
    }

    public void setPassengers(int vehicle, int[] passengers) {
        eject(vehicle);
        int[] kept = new int[passengers.length];
        int count = 0;
        for (int passenger : passengers) {
            // Entity#startRiding refuses the vehicle itself and a vehicle that rides the passenger.
            if (passenger == vehicle || ridesIndirectly(vehicle, passenger)) continue;
            if (vehicleOf.containsKey(passenger)) leave(passenger, vehicleOf.get(passenger));
            vehicleOf.put(passenger, vehicle);
            changed(passenger);
            kept[count++] = passenger;
        }
        if (count > 0) passengersOf.put(vehicle, count == kept.length ? kept : Arrays.copyOf(kept, count));
    }

    /** ClientLevel#removeEntity: Entity#setRemoved stops the entity riding and ejects its passengers. */
    public void remove(int entity) {
        if (vehicleOf.containsKey(entity)) leave(entity, vehicleOf.get(entity));
        eject(entity);
        changed(entity);
    }

    public void clear() {
        vehicleOf.clear();
        passengersOf.clear();
        changeProvenAt.clear();
        unproven.clear();
        proofs.clear();
        if (proves) clearProvenAt = Integer.MAX_VALUE;
    }

    /**
     * The client holds every change recorded since the last call once it answers {@code transaction}. Changes the
     * client already held when it answered {@code answered} are forgotten.
     */
    void provenAt(int transaction, int answered) {
        for (int i = 0; i < unproven.size(); i++) {
            int entity = unproven.getInt(i);
            changeProvenAt.put(entity, transaction);
            proofs.enqueue(((long) transaction << 32) | (entity & 0xFFFFFFFFL));
        }
        unproven.clear();
        if (clearProvenAt == Integer.MAX_VALUE) clearProvenAt = transaction;
        // Proofs are named in transaction order, so the answered ones are at the front; each is dropped once.
        while (!proofs.isEmpty() && (int) (proofs.firstLong() >> 32) <= answered) {
            long proof = proofs.dequeueLong();
            int entity = (int) proof;
            // A later change to the entity holds its own proof.
            if (changeProvenAt.get(entity) == (int) (proof >> 32)) changeProvenAt.remove(entity);
        }
    }

    /**
     * Whether the client, having answered {@code answered}, may not yet hold the last change sent to what
     * {@code entity} rides: between that change's packet and its proof it rides either what it rode or what it rides.
     */
    boolean changeUnanswered(int entity, int answered) {
        return clearProvenAt > answered || changeProvenAt.get(entity) > answered;
    }

    private void changed(int entity) {
        if (proves && changeProvenAt.put(entity, Integer.MAX_VALUE) != Integer.MAX_VALUE) unproven.add(entity);
    }

    /** Whether {@code passenger} rides {@code vehicle} directly. */
    boolean ridesDirectly(int passenger, int vehicle) {
        return vehicleOf.containsKey(passenger) && vehicleOf.get(passenger) == vehicle;
    }

    /** Whether {@code entity} rides another entity. */
    public boolean rides(int entity) {
        return vehicleOf.containsKey(entity);
    }

    /** The vehicle {@code entity} rides; only meaningful while {@link #rides} holds. */
    public int vehicleOf(int entity) {
        return vehicleOf.get(entity);
    }

    /** The passengers {@code vehicle} carries in seat order, or null when it carries none. */
    public int[] passengersOf(int vehicle) {
        return passengersOf.get(vehicle);
    }

    /** Entity#getRootVehicle: the bottom of {@code entity}'s riding chain, {@code entity} itself when it rides nothing. */
    public int rootOf(int entity) {
        int current = entity;
        // A cycle cannot form, as every link is added through ridesIndirectly; the bound only guards corrupt input.
        for (int hops = 0; vehicleOf.containsKey(current) && hops <= vehicleOf.size(); hops++) {
            current = vehicleOf.get(current);
        }
        return current;
    }

    private boolean ridesIndirectly(int entity, int vehicle) {
        int current = entity;
        // A cycle cannot form, as every link is added through this check; the bound only guards corrupt input.
        for (int hops = 0; vehicleOf.containsKey(current) && hops <= vehicleOf.size(); hops++) {
            current = vehicleOf.get(current);
            if (current == vehicle) return true;
        }
        return false;
    }

    private void eject(int vehicle) {
        int[] old = passengersOf.remove(vehicle);
        if (old == null) return;
        for (int passenger : old) {
            if (vehicleOf.containsKey(passenger) && vehicleOf.get(passenger) == vehicle) vehicleOf.remove(passenger);
            changed(passenger);
        }
    }

    private void leave(int passenger, int vehicle) {
        vehicleOf.remove(passenger);
        int[] old = passengersOf.get(vehicle);
        if (old == null) return;
        int[] next = new int[old.length];
        int count = 0;
        for (int id : old) if (id != passenger) next[count++] = id;
        if (count == 0) passengersOf.remove(vehicle);
        else passengersOf.put(vehicle, Arrays.copyOf(next, count));
    }
}
