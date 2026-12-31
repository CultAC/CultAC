package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.cultac.checks.impl.prediction.PredictionCarry;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.data.ClientPistonDeltas;
import ac.cult.cultac.utils.data.MainSupportingBlockData;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.VectorUtils;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.ClientFluidTagOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Complete states attached to the runner's existing next-tick velocity candidates. */
public record JavaPredictionCarry(PacketEntity actor, double fallDistance, List<State> states, boolean powderContact)
        implements PredictionCarry {
    public JavaPredictionCarry(PacketEntity actor, double fallDistance, List<State> states) {
        this(actor, fallDistance, states, !states.isEmpty() && states.getFirst().powderContact());
    }

    public JavaPredictionCarry(PacketEntity actor, double fallDistance) {
        this(actor, fallDistance, List.of());
    }

    public JavaPredictionCarry {
        requireDistance(fallDistance);
        states = List.copyOf(states);
    }

    /** LocalPlayer#onGameModeChanged changes only deltaMovement.Y of every carried state. */
    public JavaPredictionCarry withVelocityY(double y) {
        var next = new ArrayList<State>(states.size());
        for (var state : states)
            next.add(new State(
                    state.velocity().with(Direction.Axis.Y, y),
                    state.fallDistance(),
                    state.stuckSpeed(),
                    state.movementPatch(),
                    state.pistonStart(),
                    state.powderContact(),
                    state.playerEyeFluidContact(),
                    state.fluidTagOrder(),
                    state.spinRebound(),
                    state.fallDistanceMax(),
                    state.vanillaMath(),
                    state.sweptWater()));
        return withStates(next);
    }

    /**
     * Entity#move applied and cleared every state's stuckSpeedMultiplier, and Player#makeStuckInBlock set none again: the
     * tick flew.
     */
    public JavaPredictionCarry withoutStuckSpeed() {
        boolean stuck = false;
        for (var state : states) stuck |= state.stuckSpeed() != null;
        return stuck ? afterUnseenMove(false, null) : this;
    }

    /**
     * Entity#move applied and cleared every state's stuckSpeedMultiplier, and the tick's inside-block pass either set
     * none again or the one the state carried, {@code last} where it carried none.
     */
    public JavaPredictionCarry withOrWithoutStuckSpeed(Vec3 last) {
        for (var state : states) {
            Vec3 again = state.stuckSpeed() != null ? state.stuckSpeed() : last;
            if (!holdsStuckSpeed(state, null) || again != null && !holdsStuckSpeed(state, again))
                return afterUnseenMove(true, last);
        }
        return this;
    }

    /**
     * Entity#move did not run, so every state keeps {@code kept} as its stuckSpeedMultiplier, unless the tick's
     * inside-block pass set the state its own.
     */
    public JavaPredictionCarry withKeptStuckSpeed(Vec3 kept) {
        var next = new ArrayList<State>(states.size());
        for (var state : states)
            addOnce(next, state.withStuckSpeed(state.stuckSpeed() != null ? state.stuckSpeed() : kept));
        return withStates(next);
    }

    /**
     * Entity#move returned at noPhysics before it read stuckSpeedMultiplier, and Entity#isAffectedByBlocks is false, so
     * the move was the same for each one {@code before} holds and every state can keep any of them.
     */
    public JavaPredictionCarry withEveryStuckSpeed(JavaPredictionCarry before) {
        var next = new ArrayList<State>(states.size());
        for (var state : states)
            for (var held : before.states()) addOnce(next, state.withStuckSpeed(held.stuckSpeed()));
        return withStates(next);
    }

    private boolean holdsStuckSpeed(State like, Vec3 stuckSpeed) {
        for (var state : states)
            if (Objects.equals(state.stuckSpeed(), stuckSpeed) && state.equalsApartFromStuckSpeed(like)) return true;
        return false;
    }

    private JavaPredictionCarry afterUnseenMove(boolean setAgain, Vec3 last) {
        var next = new ArrayList<State>(setAgain ? states.size() * 2 : states.size());
        for (var state : states) {
            Vec3 again = setAgain ? state.stuckSpeed() != null ? state.stuckSpeed() : last : null;
            if (again != null) addOnce(next, state.withStuckSpeed(again));
            addOnce(next, state.withStuckSpeed(null));
        }
        return withStates(next);
    }

    private static void addOnce(List<State> states, State state) {
        if (!states.contains(state)) states.add(state);
    }

    public JavaPredictionCarry withStates(List<State> states) {
        return new JavaPredictionCarry(actor, fallDistance, states, powderContact);
    }

    /** A received packet replaces ground; Entity#checkSupportingBlock(false, null) also clears support. */
    public JavaPredictionCarry withPacketGround(boolean ground) {
        List<State> next = null;
        for (int i = 0; i < states.size(); i++) {
            State state = states.get(i);
            PistonStart start = state.pistonStart();
            if (start == null) continue;
            boolean supportCleared = start.support() != null
                    && start.support().getBlockPos() == null && !start.support().isOnGround();
            if (start.onGround() == ground && (ground || supportCleared)) continue;
            if (next == null) next = new ArrayList<>(states);
            next.set(
                    i,
                    new State(
                            state.velocity(),
                            state.fallDistance(),
                            state.stuckSpeed(),
                            state.movementPatch(),
                            new PistonStart(
                                    start.position(),
                                    ground,
                                    ground ? start.support() : new MainSupportingBlockData(null, false),
                                    start.pistonDeltas()),
                            state.powderContact(),
                            state.playerEyeFluidContact(),
                            state.fluidTagOrder(),
                            state.spinRebound(),
                            state.fallDistanceMax(),
                            state.vanillaMath(),
                            state.sweptWater()));
        }
        return next == null ? this : withStates(next);
    }

    /** PositionMoveRotation#calculateAbsolute starts relative coordinates at the position each piston state holds. */
    public TeleportMatch matchRelativeTeleport(TeleportData teleport, Vec3 reported, double threshold) {
        if (!(teleport.isRelativeX() || teleport.isRelativeY() || teleport.isRelativeZ())
                || states.isEmpty()
                || states.stream().anyMatch(state -> state.pistonStart() == null)) return null;
        var matching = new ArrayList<State>();
        Vec3 endpoint = null;
        Vec3 change = teleport.getLocation();
        for (var state : states) {
            Vec3 from = state.pistonStart().position();
            Vec3 to = VectorUtils.clampVector(new Vec3(
                    change.x + (teleport.isRelativeX() ? from.x : 0),
                    change.y + (teleport.isRelativeY() ? from.y : 0),
                    change.z + (teleport.isRelativeZ() ? from.z : 0)));
            if (Math.abs(to.x - reported.x) > (teleport.isRelativeX() ? threshold : 0)
                    || Math.abs(to.y - reported.y) > (teleport.isRelativeY() ? threshold : 0)
                    || Math.abs(to.z - reported.z) > (teleport.isRelativeZ() ? threshold : 0)) continue;
            matching.add(state);
            if (endpoint == null) endpoint = to;
        }
        return new TeleportMatch(
                endpoint,
                new JavaPredictionCarry(
                        actor,
                        matching.isEmpty() ? fallDistance : matching.getFirst().fallDistance(),
                        matching));
    }

    public record TeleportMatch(Vec3 position, JavaPredictionCarry carry) {
        public boolean matched() {
            return !carry.states().isEmpty();
        }
    }

    /** ClientPacketListener#setValuesFromPositionPacket replaces or rotates the whole stored delta movement. */
    public JavaPredictionCarry afterTeleport(TeleportData teleport) {
        var transformed = new ArrayList<State>(states.size());
        for (State state : states) {
            PistonStart anchored = state.pistonStart();
            var next = new State(
                    teleport.applyToVelocity(state.velocity()),
                    state.fallDistance(),
                    state.stuckSpeed(),
                    state.movementPatch(),
                    anchored == null
                            ? null
                            : new PistonStart(
                                    teleport.getLocation(),
                                    anchored.onGround(),
                                    anchored.support(),
                                    anchored.pistonDeltas()),
                    state.powderContact(),
                    state.playerEyeFluidContact(),
                    state.fluidTagOrder(),
                    state.spinRebound(),
                    state.fallDistanceMax(),
                    state.vanillaMath(),
                    state.sweptWater());
            if (!transformed.contains(next)) transformed.add(next);
        }
        return new JavaPredictionCarry(actor, fallDistance, transformed, powderContact);
    }

    /**
     * A protocol-773 pass, or a withheld travel whose end depends on the trig table, can leave two exact starting
     * positions before the following report distinguishes them.
     */
    public record PistonStart(
            Vec3 position, boolean onGround, MainSupportingBlockData support, ClientPistonDeltas pistonDeltas) {}

    /**
     * spinRebound records a completed hit; velocity already includes its rebound and every subsequent write. The fall
     * distance is any value from fallDistance to fallDistanceMax: the debug allowance's readings can leave a range. The
     * tick runs on fallDistance, and splits into both ends only where the value changes movement (powder snow, see
     * {@link #fallRangeMovesDifferently}, and a sneaking player's edge backoff). sweptWater is
     * EntityFluidInteraction's touchedWhileMoving for a water: a block pass of this tick met one, which holds the fall
     * distance at zero in every later pass until the next tick's Entity#baseTick clears it.
     */
    public record State(
            Vec3 velocity,
            double fallDistance,
            Vec3 stuckSpeed,
            JavaMovementPatch movementPatch,
            PistonStart pistonStart,
            boolean powderContact,
            int playerEyeFluidContact,
            ClientFluidTagOrder fluidTagOrder,
            boolean spinRebound,
            double fallDistanceMax,
            Boolean vanillaMath,
            boolean sweptWater) {
        /** A state either trig table may travel from. */
        public State(
                Vec3 velocity,
                double fallDistance,
                Vec3 stuckSpeed,
                JavaMovementPatch movementPatch,
                PistonStart pistonStart,
                boolean powderContact,
                int playerEyeFluidContact,
                ClientFluidTagOrder fluidTagOrder,
                boolean spinRebound,
                double fallDistanceMax) {
            this(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    fluidTagOrder,
                    spinRebound,
                    fallDistanceMax,
                    null,
                    false);
        }

        public State(
                Vec3 velocity,
                double fallDistance,
                Vec3 stuckSpeed,
                JavaMovementPatch movementPatch,
                PistonStart pistonStart,
                boolean powderContact,
                int playerEyeFluidContact,
                ClientFluidTagOrder fluidTagOrder,
                boolean spinRebound) {
            this(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    fluidTagOrder,
                    spinRebound,
                    fallDistance);
        }

        /** This state with fall distance {@code low} to {@code high}. */
        public State withFallDistance(double low, double high) {
            return new State(
                    velocity,
                    low,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    fluidTagOrder,
                    spinRebound,
                    high,
                    vanillaMath,
                    sweptWater);
        }

        /**
         * This state as only {@code vanilla}'s trig table left it, or as either table may when null: committed beside
         * the other table's state, a candidate keeps the table it travelled with until a report tells them apart.
         */
        public State withVanillaMath(Boolean vanilla) {
            return new State(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    fluidTagOrder,
                    spinRebound,
                    fallDistanceMax,
                    vanilla,
                    sweptWater);
        }

        /** This state with Entity#stuckSpeedMultiplier {@code stuckSpeed}, null when zero. */
        public State withStuckSpeed(Vec3 stuckSpeed) {
            if (Objects.equals(stuckSpeed, this.stuckSpeed)) return this;
            return new State(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    fluidTagOrder,
                    spinRebound,
                    fallDistanceMax,
                    vanillaMath,
                    sweptWater);
        }

        /** Whether {@code other} equals this state in every component but stuckSpeed. */
        public boolean equalsApartFromStuckSpeed(State other) {
            return Objects.equals(velocity, other.velocity)
                    && Double.compare(fallDistance, other.fallDistance) == 0
                    && movementPatch == other.movementPatch
                    && Objects.equals(pistonStart, other.pistonStart)
                    && powderContact == other.powderContact
                    && playerEyeFluidContact == other.playerEyeFluidContact
                    && Objects.equals(fluidTagOrder, other.fluidTagOrder)
                    && spinRebound == other.spinRebound
                    && Double.compare(fallDistanceMax, other.fallDistanceMax) == 0
                    && Objects.equals(vanillaMath, other.vanillaMath)
                    && sweptWater == other.sweptWater;
        }

        /** This state starting its next travel at {@code start} instead. */
        public State withPistonStart(PistonStart start) {
            return new State(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    start,
                    powderContact,
                    playerEyeFluidContact,
                    fluidTagOrder,
                    spinRebound,
                    fallDistanceMax,
                    vanillaMath,
                    sweptWater);
        }

        /** This state with {@code swept} for whether the actor's block passes met a water this tick. */
        public State withSweptWater(boolean swept) {
            return swept == sweptWater
                    ? this
                    : new State(
                            velocity,
                            fallDistance,
                            stuckSpeed,
                            movementPatch,
                            pistonStart,
                            powderContact,
                            playerEyeFluidContact,
                            fluidTagOrder,
                            spinRebound,
                            fallDistanceMax,
                            vanillaMath,
                            swept);
        }

        /** Whether the fall distance is a range rather than one value. */
        public boolean hasFallDistanceRange() {
            return fallDistanceMax > fallDistance;
        }

        /**
         * Whether moving with either end of the fall distance range can differ: PowderSnowBlock#getCollisionShape is the
         * only collision that reads it, past 2.5. LivingEntity#travelInLava halves it first, and the glide cap only
         * lowers it, so the ends differ only when the high end is past 2.5 and the low end at most twice that.
         */
        public boolean fallRangeMovesDifferently() {
            return hasFallDistanceRange() && fallDistanceMax > 2.5 && fallDistance <= 5.0;
        }

        public State(
                Vec3 velocity,
                double fallDistance,
                Vec3 stuckSpeed,
                JavaMovementPatch movementPatch,
                PistonStart pistonStart,
                boolean powderContact,
                int playerEyeFluidContact,
                ClientFluidTagOrder fluidTagOrder) {
            this(velocity, fallDistance, stuckSpeed, movementPatch, pistonStart, powderContact,
                    playerEyeFluidContact, fluidTagOrder, false);
        }
        public State(
                Vec3 velocity,
                double fallDistance,
                Vec3 stuckSpeed,
                JavaMovementPatch movementPatch,
                PistonStart pistonStart,
                boolean powderContact,
                int playerEyeFluidContact) {
            this(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    null);
        }
        /** This state carrying {@code velocity} instead. */
        public State withVelocity(Vec3 velocity) {
            return new State(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    fluidTagOrder,
                    spinRebound,
                    fallDistanceMax,
                    vanillaMath,
                    sweptWater);
        }

        /** WATER membership at refresh; the raw cache is the state carried into later queries. */
        public boolean playerEyeInWater() {
            return (playerEyeFluidContact & 1) != 0;
        }

        public State(
                Vec3 velocity,
                double fallDistance,
                Vec3 stuckSpeed,
                JavaMovementPatch movementPatch,
                PistonStart pistonStart,
                boolean powderContact,
                boolean playerEyeInWater) {
            this(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    ClientFluidQueries.eyeContactFromWater(playerEyeInWater));
        }

        public State(
                Vec3 velocity,
                double fallDistance,
                Vec3 stuckSpeed,
                JavaMovementPatch movementPatch,
                PistonStart pistonStart,
                boolean powderContact) {
            this(velocity, fallDistance, stuckSpeed, movementPatch, pistonStart, powderContact, 0);
        }

        public State(
                Vec3 velocity,
                double fallDistance,
                Vec3 stuckSpeed,
                JavaMovementPatch movementPatch,
                PistonStart pistonStart) {
            this(velocity, fallDistance, stuckSpeed, movementPatch, pistonStart, false);
        }

        public State(Vec3 velocity, double fallDistance, Vec3 stuckSpeed) {
            this(velocity, fallDistance, stuckSpeed, null, null);
        }

        public State withPatch(JavaMovementPatch patch) {
            return new State(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    patch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    fluidTagOrder,
                    spinRebound,
                    fallDistanceMax,
                    vanillaMath,
                    sweptWater);
        }

        public State withFluidTagOrder(ClientFluidTagOrder order) {
            return new State(
                    velocity,
                    fallDistance,
                    stuckSpeed,
                    movementPatch,
                    pistonStart,
                    powderContact,
                    playerEyeFluidContact,
                    order,
                    spinRebound,
                    fallDistanceMax,
                    vanillaMath,
                    sweptWater);
        }

        public State {
            requireDistance(fallDistance);
            if (!(fallDistanceMax >= fallDistance)) fallDistanceMax = fallDistance;
        }
    }

    private static void requireDistance(double distance) {
        if (!Double.isFinite(distance) || distance < 0)
            throw new IllegalArgumentException("Invalid client fall distance");
    }
}
