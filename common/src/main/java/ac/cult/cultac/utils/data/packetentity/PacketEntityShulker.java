package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.VanillaMath;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PacketEntityShulker extends PacketEntity {
    public Direction facing = Direction.DOWN;

    private final CultPlayer player;
    // Each DATA_PEEK_ID * 0.01F the client may still handle, oldest first; the first is the one it has handled.
    private final List<Float> targets = new ArrayList<>(List.of(0.0F));
    // The sequence number of targets' first entry.
    private int firstTarget;
    /**
     * Each currentPeekAmount the client may hold, with the earliest sequence number of a target it may move toward:
     * a later one with the same amount reaches nothing the earliest cannot, as each step may branch to any later
     * target.
     */
    private Map<Float, Integer> peeks = new HashMap<>(Map.of(0.0F, 0));
    // Whether the last client tick's Shulker#updatePeekAmount step may have grown Shulker#getPhysicalPeek.
    private boolean lastStepGrew;
    // The largest Shulker#getPhysicalPeek of peeks, of their next step, and whether that step may grow one.
    private float physicalPeek;
    // The smallest Shulker#getPhysicalPeek of peeks.
    private float smallestPhysicalPeek;
    private float nextPhysicalPeek;
    private boolean nextStepGrows;
    // Shulker#onPeekAmountChange of the step before the last client tick's, of the last client tick's and of the next one.
    private PeekGrowth endedGrowth = PeekGrowth.NONE;
    private PeekGrowth lastGrowth = PeekGrowth.NONE;
    private PeekGrowth nextGrowth = PeekGrowth.NONE;
    private boolean atRest = true;

    public PacketEntityShulker(CultPlayer player, int entityId, int type, double x, double y, double z) {
        super(player, entityId, type, x, y, z);
        this.player = player;
    }

    // Shulker#sanitizeScale.
    @Override
    protected float sanitizeScale(float scale) {
        return Math.min(scale, 3.0F);
    }

    /** DATA_PEEK_ID, which the client has handled once it answers provenAt. */
    public void onPeek(int peek, int provenAt) {
        int target = firstTarget + targets.size();
        targets.add(peek * 0.01F);
        update();
        player.latencyUtils.addRealTimeTask(provenAt, () -> handled(target));
    }

    private void handled(int target) {
        if (target <= firstTarget) return;
        // A peek still moving toward an earlier target has not stepped since the client handled this one.
        Map<Float, Integer> handled = new HashMap<>();
        peeks.forEach((amount, from) -> handled.merge(amount, Math.max(from, target), Math::min));
        peeks = handled;
        targets.subList(0, target - firstTarget).clear();
        firstTarget = target;
        update();
    }

    /**
     * One client tick of Shulker#updatePeekAmount, which ClientLevel#tickEntities skips while
     * TickRateManager#isEntityFrozen.
     */
    public void tickPeek() {
        endedGrowth = lastGrowth;
        if (!ticksOnClient(player)) {
            lastStepGrew = false;
            lastGrowth = PeekGrowth.NONE;
            return;
        }
        lastStepGrew = nextStepGrows;
        lastGrowth = nextGrowth;
        peeks = next();
        update();
    }

    /** Whether the bounding box may change, or a step that pushes may show in the next move. */
    public boolean isAnimating() {
        return !atRest || lastStepGrew;
    }

    /**
     * Whether Shulker#onPeekAmountChange may push entities in the next move: a step grows Shulker#getPhysicalPeek
     * at the client tick before it or the one it is part of, as ClientLevel#tickEntities ticks the shulker before or
     * after the player.
     */
    public boolean mayPush() {
        return player.compensatedWorld.pistons.judgesEndedTravel() && mayHavePushedEndedTravel()
                || lastStepGrew
                || nextStepGrows && ticksOnClient(player);
    }

    /** Whether the step before the last client tick's may have pushed: the travel of that last tick starts from it. */
    public boolean mayHavePushedEndedTravel() {
        return endedGrowth != PeekGrowth.NONE;
    }

    /** Whether every client tick ends in a packet, so a move holds the pushes of the tick before it or its own. */
    public static boolean reportsEachStep(CultPlayer player) {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
    }

    /**
     * How far Shulker#onPeekAmountChange may push {@code entity} in the next move, at most: the growth of one step for
     * a box that strictly intersects Shulker#getProgressDeltaAabb, the space {@code box}, the closed box, grows into,
     * as Level#getEntities finds it. Zero for any other.
     */
    public double push(SimpleCollisionBox box, SimpleCollisionBox entity) {
        boolean ended = player.compensatedWorld.pistons.judgesEndedTravel();
        PeekGrowth before = ended ? endedGrowth : lastGrowth;
        PeekGrowth during = ended ? lastGrowth : nextGrowth;
        double push = before.reaches(this, box, entity) ? before.step : 0.0D;
        if (ticksOnClient(player) && during.reaches(this, box, entity)) push = Math.max(push, during.step);
        return push * scale;
    }

    /**
     * Whether Shulker#onPeekAmountChange of the client tick in progress may leave {@code entity} where it is, without a
     * downward move: the push goes away from the attach face, and {@code box} is the closed box.
     */
    public boolean mayPushTo(SimpleCollisionBox box, SimpleCollisionBox entity) {
        if (!ticksOnClient(player) || nextGrowth.from >= nextGrowth.to || facing == Direction.UP) return false;
        Direction direction = facing.getOppositeFace();
        double push = -nextGrowth.step * scale;
        return nextGrowth.reaches(
                this,
                box,
                entity.copy()
                        .expandToCoordinate(
                                push * direction.getModX(), push * direction.getModY(), push * direction.getModZ()));
    }

    /**
     * Whether Shulker#onPeekAmountChange of the last client tick may have moved an entity at {@code entity};
     * {@code box} is the closed box.
     */
    public boolean pushedLastTick(SimpleCollisionBox box, SimpleCollisionBox entity) {
        return lastGrowth.reaches(this, box, entity);
    }

    /**
     * The smallest physical peek a growing step of one client tick may start from, the largest it may reach, and the
     * largest growth of one step.
     */
    private record PeekGrowth(float from, float to, float step) {
        private static final PeekGrowth NONE = new PeekGrowth(Float.MAX_VALUE, -Float.MAX_VALUE, 0.0F);

        PeekGrowth with(float from, float to) {
            return new PeekGrowth(Math.min(this.from, from), Math.max(this.to, to), Math.max(step, to - from));
        }

        boolean reaches(PacketEntityShulker shulker, SimpleCollisionBox box, SimpleCollisionBox entity) {
            if (from >= to) return false;
            Direction direction = shulker.facing.getOppositeFace();
            float scale = shulker.scale;
            SimpleCollisionBox space = shulker.grow(shulker.atScale(shulker.player, box.copy(), scale), to, scale);
            double closed = (1.0D + from) * scale;
            if (direction.getModX() > 0) space.minX += closed;
            else if (direction.getModX() < 0) space.maxX -= closed;
            else if (direction.getModY() > 0) space.minY += closed;
            else if (direction.getModY() < 0) space.maxY -= closed;
            else if (direction.getModZ() > 0) space.minZ += closed;
            else space.maxZ -= closed;
            return entity.minX < space.maxX
                    && entity.maxX > space.minX
                    && entity.minY < space.maxY
                    && entity.maxY > space.minY
                    && entity.minZ < space.maxZ
                    && entity.maxZ > space.minZ;
        }
    }

    /**
     * Shulker#makeBoundingBox in the next move: {@code box}, the closed box, grown away from the attach face by
     * Shulker#getPhysicalPeek times the scale (Shulker#getProgressAabb), up to the largest physical peek the shulker
     * may hold before or after its step in that client tick.
     */
    public SimpleCollisionBox boundingBox(SimpleCollisionBox box) {
        float scale = player.compensatedEntities.scaleInSelfTick(this);
        float peek = ticksOnClient(player) ? Math.max(physicalPeek, nextPhysicalPeek) : physicalPeek;
        return grow(atScale(player, box, scale), peek, scale);
    }

    /** Shulker#makeBoundingBox after the client tick that ended last: {@code box}, the closed box, grown by it. */
    public SimpleCollisionBox tickedBoundingBox(SimpleCollisionBox box) {
        return grow(box, physicalPeek, dimensionScale);
    }

    /**
     * The smallest Shulker#makeBoundingBox the shulker may have after the client tick that ended last: {@code box}, the
     * closed box, grown by the smallest physical peek it may hold.
     */
    public SimpleCollisionBox tickedSmallestBoundingBox(SimpleCollisionBox box) {
        return grow(box, smallestPhysicalPeek, dimensionScale);
    }

    private SimpleCollisionBox grow(SimpleCollisionBox box, float physicalPeek, float scale) {
        double grow = (double) physicalPeek * scale;
        Direction direction = facing.getOppositeFace();
        return box.expandToCoordinate(
                direction.getModX() * grow, direction.getModY() * grow, direction.getModZ() * grow);
    }

    // Each peek steps toward its target, or toward any later one the client handles before the step.
    private Map<Float, Integer> next() {
        Map<Float, Integer> next = new HashMap<>();
        forEachTarget((amount, target, sequence) -> next.merge(step(amount, target), sequence, Math::min));
        return next;
    }

    private void update() {
        physicalPeek = 0.0F;
        smallestPhysicalPeek = Float.MAX_VALUE;
        nextPhysicalPeek = 0.0F;
        nextStepGrows = false;
        nextGrowth = PeekGrowth.NONE;
        atRest = peeks.size() == 1;
        for (float amount : peeks.keySet()) {
            physicalPeek = Math.max(physicalPeek, physicalPeek(amount));
            smallestPhysicalPeek = Math.min(smallestPhysicalPeek, physicalPeek(amount));
        }
        forEachTarget((amount, target, sequence) -> {
            float next = physicalPeek(step(amount, target));
            nextPhysicalPeek = Math.max(nextPhysicalPeek, next);
            float current = physicalPeek(amount);
            if (next > current) {
                nextStepGrows = true;
                nextGrowth = nextGrowth.with(current, next);
            }
            atRest &= target == amount;
        });
    }

    /** Each peek with each distinct target it may move toward, at the earliest sequence number it holds from it. */
    private void forEachTarget(TargetAction action) {
        List<Map.Entry<Float, Integer>> latestFirst = new ArrayList<>(peeks.entrySet());
        latestFirst.sort(Map.Entry.comparingByValue(Comparator.reverseOrder()));
        Map<Float, Integer> earliest = new HashMap<>();
        int sequence = firstTarget + targets.size();
        for (Map.Entry<Float, Integer> peek : latestFirst) {
            while (sequence > peek.getValue()) {
                sequence--;
                earliest.put(target(sequence), sequence);
            }
            float amount = peek.getKey();
            earliest.forEach((target, from) -> action.accept(amount, target, from));
        }
    }

    private interface TargetAction {
        void accept(float amount, float target, int sequence);
    }

    private float target(int target) {
        return targets.get(target - firstTarget);
    }

    // Shulker#updatePeekAmount. Through 26.3 a closing peek stays at or under 1 and an opening one at or over 0; from
    // 26.4 Mth#approach steps a peek outside that range by 0.05 like any other.
    private float step(float current, float target) {
        if (current == target) return current;
        if (!player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4)) {
            return current < target
                    ? Math.clamp(current + 0.05F, current, target)
                    : Math.clamp(current - 0.05F, target, current);
        }
        return current > target
                ? CultMath.clamp(current - 0.05F, target, 1.0F)
                : CultMath.clamp(current + 0.05F, 0.0F, target);
    }

    // Shulker#getPhysicalPeek.
    private float physicalPeek(float peekAmount) {
        return 0.5F - VanillaMath.sin(player.getClientVersion(), (0.5F + peekAmount) * (float) Math.PI) * 0.5F;
    }
}
