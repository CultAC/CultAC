package ac.cult.cultac.checks.impl.prediction.runner;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionCarry;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaPredictionCarry;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.util.ArrayDeque;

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
 * tick; after such a tick over a column the server has not sent, the next one may start on the ground or off it.
 *
 * <p>A ground claim at a block's top or at the destination's level over a column the server has not sent, level or at
 * the end of a fall, is also predicted on a floor there ({@link #standsOnKeptFloor}). A tick that floor explains is held the same way, and the next
 * one starts on the ground: Entity#onGround stays with the client when the column arrives and through a teleport that
 * leaves it alone.
 *
 * <p>On the first tick after a teleport whose packets leave the client's onGround alone, a client can make the zero
 * move the engine predicts while keeping the onGround it held before the teleport. When that ground claim is the
 * tick's only flag, it is accepted the same way. A correction's bundle sets the client's onGround itself, so the first
 * tick after one is judged as any other.
 *
 * <p>A client can skip the first Entity#move after its bounding box changes when that move is the zero vector. On the
 * first tick after a teleport, skipping a zero move preserves the onGround from before
 * the teleport and the stuck speed multiplier from before it. Such a client, on ground before the teleport and
 * standing still at the destination, starts the next tick from onGround=true: LivingEntity#travel reads it for the
 * block friction and LivingEntity#getFrictionInfluencedSpeed. A further teleport accepted before that tick leaves the
 * onGround alone (ClientPacketListener#setValuesFromPositionPacket). The next tick may also spend the multiplier the
 * skipped move kept: after such a held claim it does, otherwise it is predicted with and without it. This holds for
 * the 1.21.11 to 26.3 clients, and not after a correction.
 *
 * <p>All open when a teleport is accepted; the kept floor and the sent columns close after
 * {@link #MAX_KEPT_FLOOR_TICKS} client ticks and the others after {@link #MAX_TICKS}, as the sent columns do after a
 * correction.
 * The ground claim closes earlier, at the first move that changes the level or the first move once every column under
 * the box is in the world; the sent columns stop at the first tick once every column under the box is proven, the kept
 * floor once every column under it is sent.
 */
public final class TeleportGroundHold {
    public static final int MAX_TICKS = 5;
    /** How long after a teleport a client may stand on terrain it kept while the server has not sent the column. */
    public static final int MAX_KEPT_FLOOR_TICKS = 40;

    /** A teleport sent with float coordinates leaves a box this far from the block its client stood against. */
    private static final double WALL_GAP = 1.0E-5;
    /** LivingEntity#calculateFallDamage does no damage for a fall up to the default safe_fall_distance. */
    private static final double SAFE_FALL = 3.0D;
    /** CultAC pings, one or more a server tick, in which a teleport the server already sent reaches CultAC. */
    private static final int ENDED_FALL_PINGS = 40;
    /** LivingEntity#travel's vertical move for a client standing on a floor: one tick of gravity and drag from rest. */
    private static final double STANDING_FALL = -0.08D * 0.98F;

    private final CultPlayer player;
    private int ticksLeft;
    private int worldTicksLeft;
    private int keptFloorTicksLeft;
    private double destinationY;
    /** Entity#fallDistance of the server's player, or more: fluids and stuck blocks that lessen it are left out. */
    private double serverFall;
    /** The height the server has the player at; NaN while no movement since a ride or a new level told it. */
    private double serverY = Double.NaN;
    /** The falls ended within the last {@link #ENDED_FALL_PINGS}, oldest first, each less than the one before it. */
    private final ArrayDeque<EndedFall> endedFalls = new ArrayDeque<>();
    private boolean acceptTick;
    private boolean groundFromBefore;
    private boolean onGroundBefore;
    private boolean heldInFlight;
    private boolean heldUnsent;
    private boolean keptGround;
    private boolean heldGroundFromBefore;
    private Vec3 lateStuckSpeed;

    TeleportGroundHold(CultPlayer player) {
        this.player = player;
    }

    void teleportAccepted(TeleportData teleport, DesyncStatus onGroundBefore) {
        this.ticksLeft = MAX_TICKS;
        this.worldTicksLeft = MAX_TICKS;
        this.serverY = teleport.getLocation().y;
        this.serverFall = Math.max(this.serverFall, this.endedFallBefore(teleport.getTransaction()));
        if (teleport.getSentOnGround() == null) {
            this.keptFloorTicksLeft = MAX_KEPT_FLOOR_TICKS;
            this.destinationY = teleport.getLocation().y;
        }
        this.acceptTick = true;
        this.groundFromBefore = teleport.getSentOnGround() == null;
        boolean keptGround = this.heldGroundFromBefore && this.groundFromBefore;
        this.keptGround = (this.keptGround || this.heldUnsent) && this.groundFromBefore;
        this.onGroundBefore = (onGroundBefore == DesyncStatus.TRUE || keptGround || this.keptGround)
                && this.keepsGroundThroughTeleport();
        this.heldInFlight = false;
        this.heldUnsent = false;
        this.heldGroundFromBefore = keptGround;
        this.lateStuckSpeed = null;
    }

    void reset() {
        this.endHold();
        this.worldTicksLeft = 0;
        this.keptFloorTicksLeft = 0;
        this.serverY = Double.NaN;
    }

    /**
     * ServerGamePacketListenerImpl#handleMovePlayer: a rise and Entity#checkFallDamage's onGround end the fall the
     * server counts, a move down adds to it. No teleport ends it (Entity#teleportSetPosition). LivingEntity#rideTick
     * does. ServerGamePacketListenerImpl#updateAwaitingTeleport drops every move from the teleport's send to its
     * acceptance, so an end forwarded shortly before the teleport came by may not have happened there
     * ({@link #endedFallBefore}).
     */
    void movementForwarded(ServerboundMovePlayer packet) {
        if (this.player.compensatedEntities.getSelf().inVehicle()) {
            this.serverFall = 0.0D;
            this.serverY = Double.NaN;
            return;
        }
        if (packet.hasPosition()) {
            double moved = Double.isNaN(this.serverY) ? 0.0D : packet.y() - this.serverY;
            if (moved > 0.0D) {
                this.endFall();
            } else {
                this.serverFall -= moved;
            }
            this.serverY = packet.y();
        }
        if (packet.onGround()) this.endFall();
    }

    private void endFall() {
        double fall = this.serverFall;
        this.serverFall = 0.0D;
        if (fall <= 0.0D) return;
        int ping = this.player.lastTransactionSent.get();
        while (!this.endedFalls.isEmpty() && this.endedFalls.peekLast().distance() <= fall) this.endedFalls.pollLast();
        this.dropEndedFallsBefore(ping);
        this.endedFalls.addLast(new EndedFall(fall, ping));
    }

    /** The longest fall that ended in the last {@link #ENDED_FALL_PINGS} before {@code ping}, or 0. */
    private double endedFallBefore(int ping) {
        this.dropEndedFallsBefore(ping);
        return this.endedFalls.isEmpty() ? 0.0D : this.endedFalls.peekFirst().distance();
    }

    private void dropEndedFallsBefore(int ping) {
        while (!this.endedFalls.isEmpty() && ping - this.endedFalls.peekFirst().ping() > ENDED_FALL_PINGS) {
            this.endedFalls.pollFirst();
        }
    }

    private record EndedFall(double distance, int ping) {}

    private void endHold() {
        this.ticksLeft = 0;
        this.acceptTick = false;
        this.heldInFlight = false;
        this.heldUnsent = false;
        this.keptGround = false;
        this.heldGroundFromBefore = false;
        this.lateStuckSpeed = null;
    }

    /**
     * The carry the next tick starts from after the first tick after a teleport applied a stuck speed multiplier to a
     * zero move, which a client skipping that move keeps. After a held claim of the onGround kept through the teleport
     * the move was skipped, so every state keeps the multiplier; otherwise each state has it or not. Read once, by the
     * commit of the tick {@link #apply} judged.
     */
    PredictionCarry carryAfterSkippedMove(PredictionCarry carry) {
        Vec3 stuck = this.lateStuckSpeed;
        this.lateStuckSpeed = null;
        if (stuck == null || !(carry instanceof JavaPredictionCarry java)) return carry;
        return this.heldGroundFromBefore ? java.withKeptStuckSpeed(stuck) : java.withOrWithoutStuckSpeed(stuck);
    }

    /**
     * The onGround the next tick starts from. After a tick held while a column was in flight, once every column under
     * the box is sent, it is the vertical collision below the client's box that Entity#move gave the client
     * standing there: true where the arrived columns hold the floor it stood on, either onGround where only a sent
     * column whose proof is in flight holds it, {@code lastOnGround} otherwise. While the server has sent no column for
     * a part of the box, only the client's kept terrain can hold that floor, so the tick starts from either onGround.
     * After a held claim of the onGround a client kept through the teleport, made standing still, it is that onGround.
     * After a tick on a kept floor it is true while a column under the box is not proven, and on the first tick after a
     * further teleport.
     */
    DesyncStatus startGround(DesyncStatus lastOnGround) {
        if (this.heldGroundFromBefore) {
            this.heldGroundFromBefore = false;
            return DesyncStatus.TRUE;
        }
        if (this.keptGround && (this.acceptTick || !this.columnsUnderBoxProven())) return DesyncStatus.TRUE;
        if (!this.heldInFlight) return lastOnGround;
        if (this.columnsUnderBoxProven()) {
            this.heldInFlight = false;
        } else if (lastOnGround == DesyncStatus.FALSE && this.columnUnderBoxUnsent()) {
            return DesyncStatus.UNKNOWN;
        }
        if (this.standsInWorld()) return DesyncStatus.TRUE;
        return lastOnGround == DesyncStatus.FALSE && this.standsOnSentColumn() ? DesyncStatus.UNKNOWN : lastOnGround;
    }

    private boolean standsInWorld() {
        return Collisions.collide(this.player, 0.0D, STANDING_FALL, 0.0D, false).y == 0.0D;
    }

    private boolean standsOnSentColumn() {
        CompensatedWorld world = this.player.compensatedWorld;
        world.setInFlightView(true);
        try {
            return this.standsInWorld();
        } finally {
            world.setInFlightView(false);
        }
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

    private boolean columnUnderBoxUnsent() {
        return this.columnUnderBoxUnsent(new Vec3(this.player.x, this.player.y, this.player.z));
    }

    private boolean columnUnderBoxUnsent(Vec3 position) {
        SimpleCollisionBox box = this.boxAt(position);
        for (int chunkX = minChunk(box.minX); chunkX <= maxChunk(box.maxX); chunkX++) {
            for (int chunkZ = minChunk(box.minZ); chunkZ <= maxChunk(box.maxZ); chunkZ++) {
                if (this.columnUnsent(chunkX, chunkZ)) return true;
            }
        }
        return false;
    }

    /**
     * Whether this client tick is predicted against the sent columns too: a column under the player's box is not
     * proven, and a teleport was accepted fewer than {@link #MAX_KEPT_FLOOR_TICKS} client ticks ago, or a correction
     * fewer than {@link #MAX_TICKS}. The ping that proves a column follows every column sent in its server tick, and a
     * client ticks on the first of them while the rest still arrive.
     */
    boolean inFlightWorld() {
        if (this.worldTicksLeft <= 0 && this.keptFloorTicksLeft <= 0) return false;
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

    /** Whether {@link #apply} holds {@code result} as it is: its ground claim is all the missing floor leaves open. */
    private boolean holdsClaim(PredictionResult result) {
        return this.keepsEarlierGround(result)
                || this.ticksLeft > 0
                        && keepsLevel(result)
                        && this.columnUnderBoxInFlight(result)
                        && claimsGroundOnly(result, true);
    }

    /**
     * Whether {@code result} is a walk or a fall that claims the ground at a {@link #keptLevel} fewer than
     * {@link #MAX_KEPT_FLOOR_TICKS} client ticks after a teleport, no higher than its destination and over a column the
     * server has not sent. A gliding client is left out. A floor at the end of a fall with damage is left out too,
     * counted from the destination and from where the server's count began: a jump from it would end that count
     * ({@link #movementForwarded}). A correction does not open the window again. A claim {@link #apply} holds without a
     * floor needs none, unless the tick takes a velocity: the floor decides if the client took it.
     */
    boolean standsOnKeptFloor(PredictionResult result) {
        if (this.keptFloorTicksLeft <= 0 || this.player.isDisabled() || this.player.isBedrockMovement()) return false;
        if (result.isExempt() || result.isTeleport() || this.player.isGliding) return false;
        SimulationContext context = result.getSimulationContext();
        if (context == null || context.getVehicle() != null || !context.isOnGround()) return false;
        Vec3 start = context.getStart();
        Vec3 end = context.getEnd();
        if (start == null || end == null || end.y > start.y || end.y > this.destinationY) return false;
        if (end.y < this.destinationY - SAFE_FALL || !this.keptLevel(end.y)) return false;
        if (this.holdsClaim(result)) {
            if (!this.player.checkManager.getKnockbackHandler().hasPacketVelocity()
                    && !this.player.checkManager.getExplosionHandler().hasPacketVelocity()) return false;
        } else {
            double landing = Double.isNaN(this.serverY) ? 0.0D : Math.max(0.0D, this.serverY - end.y);
            if (this.serverFall + landing > SAFE_FALL) return false;
        }
        return this.columnUnderBoxUnsent(start) || this.columnUnderBoxUnsent(end);
    }

    /**
     * The side of {@code axis}, -1 or 1, on which a wall of terrain the client kept may have stopped {@code result}'s
     * own input, or 0: fewer than {@link #MAX_KEPT_FLOOR_TICKS} client ticks after a teleport, in a column the server
     * has not sent, the client reports a horizontal collision and a box that stays against the side of a block. It
     * explains neither a velocity the server sent nor a movement the tick starts with.
     */
    public int keptWall(PredictionResult result, Collisions.Axis axis) {
        if (this.keptFloorTicksLeft <= 0
                || !this.player.packetStateData.packetPlayerHorizontalCollision
                || this.player.isDisabled()
                || this.player.isBedrockMovement()
                || this.player.isGliding
                || this.player.checkManager.getKnockbackHandler().hasPacketVelocity()
                || this.player.checkManager.getExplosionHandler().hasPacketVelocity()) return 0;
        SimulationContext context = result.getSimulationContext();
        Vec3 end = context == null || context.getVehicle() != null ? null : context.getEnd();
        if (end == null || result.getInitialStartingVel() == null) return 0;
        boolean onX = axis == Collisions.Axis.X;
        double carried = onX ? result.getInitialStartingVel().x : result.getInitialStartingVel().z;
        if (carried != 0.0D || Math.abs(onX ? result.getTarget().x : result.getTarget().z) > WALL_GAP) return 0;
        SimpleCollisionBox box = this.boxAt(end);
        double low = onX ? box.minX : box.minZ;
        double high = onX ? box.maxX : box.maxZ;
        int side = Math.abs(low - Math.rint(low)) <= WALL_GAP ? -1 : Math.abs(high - Math.rint(high)) <= WALL_GAP ? 1 : 0;
        if (side == 0) return 0;
        int wall = CultMath.floor((side < 0 ? Math.rint(low) : Math.rint(high)) + 0.5D * side) >> 4;
        for (int chunk = minChunk(onX ? box.minZ : box.minX); chunk <= maxChunk(onX ? box.maxZ : box.maxX); chunk++) {
            if (this.columnUnsent(onX ? wall : chunk, onX ? chunk : wall)) return side;
        }
        return 0;
    }

    private boolean columnUnsent(int chunkX, int chunkZ) {
        CompensatedWorld world = this.player.compensatedWorld;
        return world.getChunk(chunkX, chunkZ) == null && !world.hasInFlightColumn(chunkX, chunkZ);
    }

    /** A level a floor of terrain the client kept can have: a block's top, or the destination's own on a lower block. */
    private boolean keptLevel(double y) {
        return y == Math.rint(y) || y == this.destinationY && CompensatedWorld.floorWithTop(y) != 0;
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
        this.heldUnsent = false;
        this.keptGround = false;
        this.heldGroundFromBefore = false;
        this.lateStuckSpeed = null;
        if (this.worldTicksLeft > 0) this.worldTicksLeft--;
        if (this.keptFloorTicksLeft > 0) this.keptFloorTicksLeft--;
        if (result != null && result.isKeptFloorWorld() && !result.isExempt()) {
            if (this.ticksLeft > 0) this.ticksLeft--;
            this.acceptTick = false;
            result.setDesiredOnGround(false);
            result.setGroundHeld(true);
            this.heldInFlight = true;
            this.keptGround = true;
            return true;
        }
        if (this.ticksLeft <= 0) return false;
        boolean earlierGround = this.acceptTick && this.groundFromBefore;
        if (earlierGround && this.keepsGroundThroughTeleport()) this.lateStuckSpeed = skippedMoveStuckSpeed(result);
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
        Vec3 end = result.getSimulationContext().getEnd();
        this.heldUnsent =
                columnInFlight && (end == null ? this.columnUnderBoxUnsent() : this.columnUnderBoxUnsent(end));
        this.heldGroundFromBefore = !columnInFlight && earlierGround && this.onGroundBefore && standsStill(result);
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

    private boolean keepsGroundThroughTeleport() {
        ClientVersion version = this.player.getClientVersion();
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11) && version.isOlderThanOrEquals(ClientVersion.V_26_3);
    }

    /** The stuck speed multiplier {@code result}'s Entity#move applied to a zero vector, else null. */
    private static Vec3 skippedMoveStuckSpeed(PredictionResult result) {
        if (result == null || result.isExempt() || result.isTeleport()) return null;
        SimulationContext context = result.getSimulationContext();
        if (context == null || context.getVehicle() != null || result.getValidMovements() == null) return null;
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        if (trace == null) return null;
        // moveRelative can add input to a stationary start. Without a separate shove, displacement
        // proves Entity#move ran and spent the multiplier even when the teleport set no velocity.
        if (!standsStill(result) && trace.positionOnlyDelta().lengthSqr() == 0.0D) return null;
        Vec3 move = trace.preCollisionVelocity();
        if (move.x != 0.0D || move.y != 0.0D || move.z != 0.0D) return null;
        return context.getRequiredCurrentMoveStuckSpeed();
    }

    private static boolean standsStill(PredictionResult result) {
        Vec3 target = result.getTarget();
        return target.x == 0.0D && target.y == 0.0D && target.z == 0.0D;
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
