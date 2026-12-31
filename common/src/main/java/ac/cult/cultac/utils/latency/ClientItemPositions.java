package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.Box;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * The dropped items the client may hold, by the positions the server sent for them. ItemEntity is never ticked here:
 * its MoveSimulationType is SERVER_AND_CLIENT, so the client moves it between syncs and only the server's
 * ItemEntity#tick pushes it out of blocks (Entity#moveTowardsClosestSpace). An item the server last showed at rest is
 * known only to lie within {@link #DRIFT} of the position sent for it; any other item may be anywhere. Either can only
 * leave a query undecided.
 */
public final class ClientItemPositions {
    /**
     * EntityTypes.ITEM's updateInterval is 20 ticks, and ServerEntity#sendChanges sends sooner when ItemEntity#tick sets
     * needsSync on a velocity change above 0.1. A client that keeps an item still while the server's falls, or the
     * reverse, parts from it by the 7.43 blocks an item falls from rest in 20 ticks (gravity 0.04, drag 0.98).
     */
    public static final double DRIFT = 7.5;

    /**
     * ServerEntity#TOLERANCE_LEVEL_POSITION: a smaller move goes unsent until the forced send every 60 ticks, which
     * repeats the position of an item that has not moved.
     */
    private static final double STILL_SQR = 7.62939453125E-6;

    // The tallest collision shape a block has: a fence or wall, 1.5 high.
    private static final double ON_TOP = 1.5;
    private static final double HALF_WIDTH = 0.125;
    private static final double HEIGHT = 0.25;

    private static final class Item {
        // The span of every position the client may hold the item at, before the drift.
        private double minX, minY, minZ, maxX, maxY, maxZ;
        // The position sent last.
        private double x, y, z;
        private int unhandled;
        private boolean removing;
        // The client last handled the item on the ground, at the position sent before.
        private boolean resting;
        // Everything sent since the item last moved leaves it resting once handled.
        private boolean restSent;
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

        private void moves() {
            resting = false;
            restSent = false;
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
        item.moves();
        item.removing = false;
        item.levelDrop = levelDropsSent;
        item.unhandled++;
    }

    /**
     * A movement of a held item to an absolute position was sent; {@link #handled} follows at its proof. A move on the
     * ground to the position sent before shows the item at rest.
     */
    public void moveSent(int entityId, double x, double y, double z, boolean onGround) {
        Item item = items.get(entityId);
        if (item == null) return;
        double dx = x - item.x, dy = y - item.y, dz = z - item.z;
        if (onGround && dx * dx + dy * dy + dz * dz < STILL_SQR) item.restSent = true;
        else item.moves();
        item.spanTo(x, y, z);
        item.unhandled++;
    }

    /** A velocity or impulse was sent for {@code entityId}: a nonzero one sets a held item moving. */
    public void motionSent(int entityId, double x, double y, double z) {
        if (x == 0 && y == 0 && z == 0) return;
        Item item = items.get(entityId);
        if (item != null) item.moves();
    }

    /**
     * A packet that moves a held item without showing where it rests was sent: a mount, whose vehicle carries it, or a
     * teleport relative to the client's own position.
     */
    public void movingSent(int entityId) {
        Item item = items.get(entityId);
        if (item != null) item.moves();
    }

    /**
     * The client changed the block at {@code x, y, z} itself, before the server knows: an item resting on it or inside
     * it may fall or be pushed where no position was sent, until a rest sent after the change shows it again.
     */
    public void predictedBlockChange(int x, int y, int z) {
        if (items.isEmpty()) return;
        for (Item item : items.values()) {
            if (item.minX - HALF_WIDTH < x + 1
                    && item.maxX + HALF_WIDTH > x
                    && item.minZ - HALF_WIDTH < z + 1
                    && item.maxZ + HALF_WIDTH > z
                    && item.maxY + HEIGHT > y
                    && item.minY < y + ON_TOP) item.moves();
        }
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
        if (item.removing) {
            items.remove(entityId);
            return;
        }
        item.settle();
        if (item.restSent) item.resting = true;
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
            if (!item.resting) return true;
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
