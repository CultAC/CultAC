package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;

/**
 * A client that stands on terrain at a teleport's destination before the engine's world holds it.
 *
 * <p>After accepting a teleport, a client can stand at the destination on terrain it kept from an earlier visit, or on
 * the columns the server sent with the teleport once it has handled them, while their proof transactions are still on
 * their way. Until a column's proof is answered the engine's world holds air there, where LivingEntity#travel falls.
 *
 * <p>While any column under the player's box has a sent column in flight, the engine also predicts the tick with
 * those columns as the server sent them ({@link #inFlightWorld}) and keeps the better candidate. A ground claim that
 * keeps the player's level and that no world explains, while a column under the box is not in the world, is accepted
 * as standing on terrain the client already has: it raises no ground or vertical flag, and the server still receives
 * onGround=false, as for any ground claim the engine finds no floor for. Horizontal movement is judged as on any other
 * tick.
 *
 * <p>On the first tick after a teleport whose packets leave the client's onGround alone, a client can make the zero
 * move the engine predicts while keeping the onGround it held before the teleport. When that ground claim is the
 * tick's only flag, it is accepted the same way. A correction's bundle sets the client's onGround itself, so the first
 * tick after one is judged as any other.
 *
 * <p>Both open when a teleport is accepted and close after {@link #MAX_TICKS} client ticks. The ground claim closes
 * earlier, at the first move that changes the level or the first move once every column under the box is in the
 * world; the sent columns stop at the first tick once every column under the box is proven.
 */
public final class TeleportGroundHold {
    public static final int MAX_TICKS = 5;
    /** LivingEntity#travel's vertical move for a client standing on a floor: one tick of gravity and drag from rest. */
    private static final double STANDING_FALL = -0.08D * 0.98F;

    private final CultPlayer player;
    private int ticksLeft;
    private int worldTicksLeft;
    private boolean acceptTick;
    private boolean groundFromBefore;
    private boolean heldInFlight;

    TeleportGroundHold(CultPlayer player) {
        this.player = player;
    }

    void teleportAccepted(TeleportData teleport) {
        this.ticksLeft = MAX_TICKS;
        this.worldTicksLeft = MAX_TICKS;
        this.acceptTick = true;
        this.groundFromBefore = teleport.getSentOnGround() == null;
        this.heldInFlight = false;
    }

    void reset() {
        this.endHold();
        this.worldTicksLeft = 0;
    }

    private void endHold() {
        this.ticksLeft = 0;
        this.acceptTick = false;
        this.heldInFlight = false;
    }

    /**
     * The onGround the next tick starts from. After a tick held while a column was in flight, once every column under
     * the box is in the world, it is the vertical collision below the client's box that Entity#move gave the client
     * standing there: true where the arrived columns hold the floor it stood on, {@code lastOnGround} otherwise.
     */
    DesyncStatus startGround(DesyncStatus lastOnGround) {
        if (!this.heldInFlight || !this.columnsUnderBoxProven()) return lastOnGround;
        this.heldInFlight = false;
        Vec3 standing = Collisions.collide(this.player, 0.0D, STANDING_FALL, 0.0D, false);
        return standing.y == 0.0D ? DesyncStatus.TRUE : lastOnGround;
    }

    private boolean columnsUnderBoxProven() {
        CompensatedWorld world = this.player.compensatedWorld;
        SimpleCollisionBox box = this.boxAt(new Vec3(this.player.x, this.player.y, this.player.z));
        for (int chunkX = minChunk(box.minX); chunkX <= maxChunk(box.maxX); chunkX++) {
            for (int chunkZ = minChunk(box.minZ); chunkZ <= maxChunk(box.maxZ); chunkZ++) {
                if (!world.isColumnProven(chunkX, chunkZ)) return false;
            }
        }
        return true;
    }

    /**
     * Whether this client tick is predicted against the sent columns too: a teleport was accepted fewer than
     * {@link #MAX_TICKS} client ticks ago and a column under the player's box is not proven.
     */
    boolean inFlightWorld() {
        if (this.worldTicksLeft <= 0) return false;
        if (this.player.isDisabled()) return false;
        CompensatedWorld world = this.player.compensatedWorld;
        SimpleCollisionBox box = this.boxAt(new Vec3(this.player.x, this.player.y, this.player.z));
        for (int chunkX = minChunk(box.minX); chunkX <= maxChunk(box.maxX); chunkX++) {
            for (int chunkZ = minChunk(box.minZ); chunkZ <= maxChunk(box.maxZ); chunkZ++) {
                if (!world.isColumnProven(chunkX, chunkZ)) return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code result} is the accept tick's zero move keeping the onGround held before the teleport, with that
     * ground claim its only flag. Entity#move gives a zero move onGround=false on any floor, so such a claim shows no
     * column the client holds.
     */
    boolean keepsEarlierGround(PredictionResult result) {
        return this.ticksLeft > 0
                && this.acceptTick
                && this.groundFromBefore
                && keepsLevel(result)
                && claimsGroundOnly(result, false);
    }

    /**
     * Judges one client tick's result. When the tick holds the level on ground, drops the flags of the missing floor,
     * asks for onGround=false to reach the server and marks it held.
     */
    boolean apply(PredictionResult result) {
        this.heldInFlight = false;
        if (this.worldTicksLeft > 0) this.worldTicksLeft--;
        if (this.ticksLeft <= 0) return false;
        boolean earlierGround = this.acceptTick && this.groundFromBefore;
        this.acceptTick = false;
        this.ticksLeft--;
        if (!keepsLevel(result)) {
            this.endHold();
            return false;
        }
        boolean columnInFlight = this.columnUnderBoxInFlight(result);
        if (!columnInFlight && !earlierGround) {
            this.endHold();
            return false;
        }
        if (!claimsGroundOnly(result, columnInFlight)) return false;
        result.removeFlags(NoFallPseudo.class);
        if (columnInFlight) result.removeFlags(VerticalOffset.class);
        result.setDesiredOnGround(false);
        result.setGroundHeld(true);
        this.heldInFlight = columnInFlight;
        return true;
    }

    /**
     * Whether a column under the player's box at the tick's start or end has no answered proof: it is not in the world,
     * or a load of it is in flight.
     */
    private boolean columnUnderBoxInFlight(PredictionResult result) {
        if (this.player.isDisabled()) return false;
        Vec3 start = result.getSimulationContext().getStart();
        Vec3 end = result.getSimulationContext().getEnd();
        if (start == null) start = new Vec3(this.player.x, this.player.y, this.player.z);
        if (end == null) end = start;
        SimpleCollisionBox from = this.boxAt(start);
        SimpleCollisionBox to = this.boxAt(end);
        int received = this.player.lastTransactionReceived.get();
        CompensatedWorld world = this.player.compensatedWorld;
        int minX = minChunk(Math.min(from.minX, to.minX)), maxX = maxChunk(Math.max(from.maxX, to.maxX));
        int minZ = minChunk(Math.min(from.minZ, to.minZ)), maxZ = maxChunk(Math.max(from.maxZ, to.maxZ));
        for (int chunkX = minX; chunkX <= maxX; chunkX++) {
            for (int chunkZ = minZ; chunkZ <= maxZ; chunkZ++) {
                CompensatedWorld.CachedChunk column = world.getChunk(chunkX, chunkZ);
                if (column == null || column.getLoadedTransaction() >= received) return true;
            }
        }
        return false;
    }

    private SimpleCollisionBox boxAt(Vec3 position) {
        return GetBoundingBox.getCollisionBoxForPlayer(this.player, position.x, position.y, position.z);
    }

    private static int minChunk(double min) {
        return CultMath.floor(min - SimpleCollisionBox.COLLISION_EPSILON) >> 4;
    }

    private static int maxChunk(double max) {
        return CultMath.floor(max + SimpleCollisionBox.COLLISION_EPSILON) >> 4;
    }

    /** A move that stays at the level it started from, which a client standing on terrain makes. */
    private static boolean keepsLevel(PredictionResult result) {
        return result != null
                && !result.isExempt()
                && !result.isTeleport()
                && result.getSimulationContext() != null
                && result.getSimulationContext().getVehicle() == null
                && result.getTarget().y == 0.0D;
    }

    /**
     * A ground claim whose only flags are the missing floor's: the ground claim, and while a column is in flight the
     * fall the engine predicts in its place.
     */
    private static boolean claimsGroundOnly(PredictionResult result, boolean columnInFlight) {
        if (!result.getSimulationContext().isOnGround()) return false;
        boolean floorFlag = false;
        for (PredictionResult.Flag flag : result.getFlags()) {
            boolean fall = columnInFlight && flag.getCheck() instanceof VerticalOffset;
            if (!(flag.getCheck() instanceof NoFallPseudo) && !fall) return false;
            floorFlag = true;
        }
        return floorFlag;
    }
}
