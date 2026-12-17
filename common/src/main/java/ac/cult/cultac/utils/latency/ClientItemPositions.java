package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.Box;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * The dropped items the client may hold, by the positions the server sent for them. ItemEntity is never ticked here:
 * its MoveSimulationType is SERVER_AND_CLIENT, so the client moves it between syncs and only the server's
 * ItemEntity#tick pushes it out of blocks (Entity#moveTowardsClosestSpace). An item is known only to lie within
 * {@link #DRIFT} of a position sent for it, which can only leave a query undecided.
 */
public final class ClientItemPositions {
    /**
     * EntityTypes.ITEM's updateInterval is 20 ticks, and ServerEntity#sendChanges sends sooner when ItemEntity#tick sets
     * needsSync on a velocity change above 0.1. A client that keeps an item still while the server's falls, or the
     * reverse, parts from it by the 7.43 blocks an item falls from rest in 20 ticks (gravity 0.04, drag 0.98).
     */
    public static final double DRIFT = 7.5;

    private static final double HALF_WIDTH = 0.125;
    private static final double HEIGHT = 0.25;

    private static final class Item {
        // The span of every position the client may hold the item at, before the drift.
        private double minX, minY, minZ, maxX, maxY, maxZ;
        // The position sent last.
        private double x, y, z;
        private int unhandled;
        private boolean removing;
        // A Bedrock movement has no proof: the span keeps every position sent.
        private boolean keepsSpan;
        private int levelDrop;

        private void spanTo(double x, double y, double z) {
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
            this.x = x;
            this.y = y;
            this.z = z;
        }

        private void settle() {
            minX = maxX = x;
            minY = maxY = y;
            minZ = maxZ = z;
        }
    }

    private final Int2ObjectOpenHashMap<Item> items = new Int2ObjectOpenHashMap<>();
    private int levelDropsSent;
    private int levelDropsHandled;

    /** An add_entity of an item was sent; {@link #handled} follows at its proof. */
    public void addSent(int entityId, double x, double y, double z) {
        Item item = items.get(entityId);
        if (item == null) {
            item = new Item();
            item.x = x;
            item.y = y;
            item.z = z;
            item.settle();
            items.put(entityId, item);
        } else {
            item.spanTo(x, y, z);
        }
        item.removing = false;
        item.levelDrop = levelDropsSent;
        item.unhandled++;
    }

    /**
     * A movement of a held item to an absolute position was sent. With {@code proven}, {@link #handled} follows at its
     * proof.
     */
    public void moveSent(int entityId, double x, double y, double z, boolean proven) {
        Item item = items.get(entityId);
        if (item == null) return;
        item.spanTo(x, y, z);
        if (proven) item.unhandled++;
        else item.keepsSpan = true;
    }

    /** A remove_entities naming the item was sent; {@link #handled} follows at its proof. */
    public void removeSent(int entityId) {
        Item item = items.get(entityId);
        if (item == null) return;
        item.removing = true;
        item.unhandled++;
    }

    /** The client handled an add, movement or removal sent for {@code entityId}. */
    public void handled(int entityId) {
        Item item = items.get(entityId);
        if (item == null || --item.unhandled > 0) return;
        item.unhandled = 0;
        if (item.removing) items.remove(entityId);
        else if (!item.keepsSpan) item.settle();
    }

    /** A login or level change was sent: the client drops every item it holds when it handles it. */
    public void levelDropSent() {
        levelDropsSent++;
    }

    /** The client handled the oldest level drop sent: the items sent before it are gone. */
    public void levelDropHandled() {
        if (levelDropsHandled < levelDropsSent) levelDropsHandled++;
        if (items.isEmpty()) return;
        int handled = levelDropsHandled;
        items.values().removeIf(item -> item.levelDrop < handled);
    }

    /** Whether an item the client may hold can intersect {@code box}. */
    public boolean mayIntersect(Box box) {
        if (items.isEmpty()) return false;
        for (Item item : items.values()) {
            if (item.minX - HALF_WIDTH - DRIFT < box.maxX()
                    && item.maxX + HALF_WIDTH + DRIFT > box.minX()
                    && item.minY - DRIFT < box.maxY()
                    && item.maxY + HEIGHT + DRIFT > box.minY()
                    && item.minZ - HALF_WIDTH - DRIFT < box.maxZ()
                    && item.maxZ + HALF_WIDTH + DRIFT > box.minZ()) return true;
        }
        return false;
    }
}
