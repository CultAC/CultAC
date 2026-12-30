package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.BoatData;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityTrackXRot;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;
import java.util.ArrayList;
import java.util.List;

public class BoatTransform implements UncertaintyHandler {
    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return context.getVehicle() == null || !EntityTypeUtil.isBoat(context.getVehicle().type);
    }

    @Override
    public MovementTrace handleMovementTrace(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            MovementTrace trace,
            Vec3 end) {
        BoatTickResult tick = boatTick(player, context, trace.position(), end);
        if (tick == null) return trace;
        PredVector velocity = trace.position().with(tick.vector(), "boat inputs");
        // AbstractBoat#tick stores the floatBoat and controlBoat result in deltaMovement before Entity#move,
        // so that, not the tick's starting velocity, is what the move carries into the next tick.
        MovementTrace moved = trace.withPosition(velocity);
        if (!tick.landed()) return moved.withPreCollisionVelocity(velocity);
        // AbstractBoat#floatBoat lands the boat with setPos and zeroes deltaMovement.y before Entity#move.
        return moved.withPreCollisionVelocity(new Vec3(velocity.x, 0.0D, velocity.z))
                .addPositionOnlyDelta(new Vec3(0.0D, velocity.y, 0.0D));
    }

    @Override
    public PredVector handleUncertainty(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector start,
            Vec3 end) {
        BoatTickResult tick = boatTick(player, context, start, end);
        return tick == null ? start : start.with(tick.vector(), "boat inputs");
    }

    private static BoatTickResult boatTick(CultPlayer player, SimulationContext context, Vec3 start, Vec3 end) {
        if (context.getVehicle() == null || !EntityTypeUtil.isBoat(context.getVehicle().type)) return null;
        if (!player.packetStateData.isVehicleMovementFromClientTick()) {
            // MCP-Reborn ClientPacketListener#handleMoveVehicle only snaps the
            // local-authoritative root with Entity#absSnapTo and immediately
            // echoes ServerboundMoveVehiclePacket.fromEntity(entity). That
            // packet-handler path never executes AbstractBoat#tick,
            // AbstractBoat#floatBoat, or AbstractBoat#controlBoat, so it cannot
            // create a new controlled-boat movement delta on its own.
            return null;
        }

        return selectBoatTick(player, context, start, BoatTickState.capture(player), end);
    }

    /** Commits the boat tick of {@code result} that turned the boat to {@code yaw}, or the selected one when none did. */
    public static void commitAcceptedBoatTickState(CultPlayer player, PredictionResult result, float yaw) {
        SimulationContext context = result.getSimulationContext();
        if (context.getVehicle() == null || !EntityTypeUtil.isBoat(context.getVehicle().type)) return;

        BoatTickState state = turnedTo(player, result, yaw).state();
        // From 26.4 AbstractBoat#checkFallDamage runs in the block pass after the move, on the deltaMovement the
        // move's collisions and that pass's callbacks left.
        if (JavaFallDistance.fallsInBlockPass(context.getVersion()) && result.getJavaBoatLastYd() != null)
            state = state.withLastYd(result.getJavaBoatLastYd());
        state.apply(player);
    }

    /**
     * The yaw a driven boat leaves this tick with: {@code claimed} when a boat tick the client may have run turns the
     * last tick's yaw to it, the selected tick's turn otherwise. NaN when that last yaw is not known.
     */
    public static float acceptedBoatYaw(CultPlayer player, PredictionResult result, float claimed) {
        if (Float.isNaN(player.boatYawBeforeTurn)) return Float.NaN;
        return player.boatYawBeforeTurn + turnedTo(player, result, claimed).state().deltaRotation();
    }

    /**
     * The tick of {@code result} whose deltaRotation turns the last yaw to {@code yaw}: the selected tick, or the tick
     * AbstractBoat#tick runs with the other oldStatus a snap leaves unknown; the selected tick when neither does.
     */
    private static BoatTickResult turnedTo(CultPlayer player, PredictionResult result, float yaw) {
        SimulationContext context = result.getSimulationContext();
        Vec3 start = result.getInitialStartingVel();
        BoatTickState state = BoatTickState.capture(player);
        BoatTickResult selected = selectBoatTick(player, context, start, state, result.getTarget());
        float before = player.boatYawBeforeTurn;
        if (Float.isNaN(yaw) || Float.isNaN(before) || before + selected.state().deltaRotation() == yaw) {
            return selected;
        }
        BoatTickState other = otherOldStatus(state);
        if (other == null) return selected;
        BoatTickResult normal = computeBoatTick(player, context, start, state);
        BoatTickResult alternative = computeBoatTick(player, context, start, other);
        for (BoatTickResult tick : new BoatTickResult[] {normal, alternative}) {
            if (before + tick.state().deltaRotation() == yaw) return tick;
        }
        return selected;
    }

    /** The state with the oldStatus selectBoatTick also tries, or null when the oldStatus is known. */
    private static BoatTickState otherOldStatus(BoatTickState state) {
        if (!state.oldStatusMayBeInAir()
                || state.status() == BoatEntityStatus.IN_AIR
                || state.status() == BoatEntityStatus.ON_LAND) {
            return null;
        }
        return state.oldStatus() == BoatEntityStatus.IN_AIR
                ? state.withOldStatus(state.status())
                : state.withOldStatus(BoatEntityStatus.IN_AIR);
    }

    /**
     * The yaw AbstractBoat#controlBoat leaves a driven boat with for {@code result}: the yaw it ended the last tick with
     * turned by this tick's deltaRotation. NaN when that last yaw is not known.
     */
    public static float predictedBoatYaw(CultPlayer player, PredictionResult result) {
        if (Float.isNaN(player.boatYawBeforeTurn)) return Float.NaN;
        BoatTickResult tick = selectBoatTick(
                player,
                result.getSimulationContext(),
                result.getInitialStartingVel(),
                BoatTickState.capture(player),
                result.getTarget());
        return player.boatYawBeforeTurn + tick.state().deltaRotation();
    }

    public static String debugBoatTick(CultPlayer player, SimulationContext context, Vec3 vector) {
        if (context.getVehicle() == null || !EntityTypeUtil.isBoat(context.getVehicle().type)) {
            return null;
        }

        BoatTickState state = BoatTickState.capture(player);
        String waterEntryProbe = debugWaterEntryProbe(player, context, state);
        Vec3 withCurrent = applyBoatWaterCurrent(player, context, vector);
        FloatBoatResult floated = floatBoat(player, context, withCurrent, state, false);
        BoatControlResult controlled = controlBoat(player, context, floated.vector(), floated.state());
        return "Boat tick debug: start=" + vector
                + " withCurrent=" + withCurrent
                + " floated=" + floated.vector()
                + " controlled=" + controlled.vector()
                + " yawStart=" + controlled.startYaw()
                + " yawEnd=" + controlled.postControlYaw()
                + " appliedDeltaRotation=" + controlled.deltaRotation()
                + " state[oldStatus=" + state.oldStatus()
                + ", status=" + state.status()
                + ", waterLevel=" + state.waterLevel()
                + ", landFriction=" + state.landFriction()
                + ", deltaRotation=" + state.deltaRotation()
                + ", lastYd=" + state.lastYd()
                + ", oldStatusMayBeInAir=" + state.oldStatusMayBeInAir()
                + ", waterEntryProbe=" + waterEntryProbe
                + "]";
    }

    /** Whether an entity that may be there decides if the boat of {@code context} lands on the water this tick. */
    public static boolean mayMeetEntityEnteringWater(CultPlayer player, SimulationContext context) {
        if (context.getVehicle() == null || !EntityTypeUtil.isBoat(context.getVehicle().type)) return false;
        BoatTickState state = BoatTickState.capture(player);
        return state.oldStatus() == BoatEntityStatus.IN_AIR
                && state.status() != BoatEntityStatus.IN_AIR
                && state.status() != BoatEntityStatus.ON_LAND
                && waterEntrySnapHasNoCollision(player, context, waterEntryBox(player, context, state))
                && waterEntryMeetsEntity(player, context, state) == DesyncStatus.UNKNOWN;
    }

    public static boolean usesProvenWaterEntryPositionSnap(CultPlayer player, SimulationContext context) {
        if (context.getVehicle() == null || !EntityTypeUtil.isBoat(context.getVehicle().type)) {
            return false;
        }

        BoatTickState state = BoatTickState.capture(player);
        if (state.oldStatus() != BoatEntityStatus.IN_AIR
                || state.status() == BoatEntityStatus.IN_AIR
                || state.status() == BoatEntityStatus.ON_LAND) {
            return false;
        }

        SimpleCollisionBox movedBox = waterEntryBox(player, context, state);

        // MCP-Reborn AbstractBoat#floatBoat only zeroes deltaMovement.y when
        // the IN_AIR -> water snap path actually executes the noCollision-
        // guarded setPos/setDeltaMovement block. Without that proven snap, the
        // later Entity#move still consumes the full carried stuck-speed vector.
        return waterEntrySnapHasNoCollision(player, context, movedBox)
                && waterEntryMeetsEntity(player, context, state) == DesyncStatus.FALSE;
    }

    private static Vec3 applyBoatWaterCurrent(CultPlayer player, SimulationContext context, Vec3 vector) {
        // MCP-Reborn AbstractBoat#tick calls super.tick() before floatBoat(); Entity#baseTick
        // applies EntityFluidInteraction water current there. AbstractBoat#getStatus() and
        // Entity#baseTick run before interpolation, so current must sample the same
        // pre-interpolation fluid box captured with the boat status.
        // Boats are Entity, not Player, so EntityFluidInteraction.Tracker#applyCurrentTo
        // normalizes accumulated current instead of averaging it like LocalPlayer movement.
        SimpleCollisionBox fluidBox = player.boatData.fluidInteractionBox == null
                ? context.getFromMaximumExtent()
                : player.boatData.fluidInteractionBox;
        return applyBoatBaseTickWaterCurrent(player, fluidBox, vector);
    }

    private static Vec3 applyBoatBaseTickWaterCurrent(CultPlayer player, SimpleCollisionBox fluidBox, Vec3 vector) {
        // From 26.4 EntityFluidInteraction#applyCurrentsTo sums every touched fluid's impulse under one minimum push.
        if (WaterCurrent.sumsImpulses(player)) {
            return WaterCurrent.withSummedNonPlayerCurrents(player, fluidBox, vector);
        }
        Vec3 current = WaterCurrent.calculateNonPlayerWaterCurrent(player, fluidBox, vector);
        return current == null ? vector : vector.add(current);
    }

    private static FloatBoatResult floatBoat(
            CultPlayer player, SimulationContext context, Vec3 vector, BoatTickState state, boolean entityBlocks) {
        SimpleCollisionBox boatBox = context.getFromMaximumExtent();
        double boatY = context.getStart().y;
        float boatHeight = context.getMaxHeight();
        boolean doubleGravity = context.getVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
        double gravity = doubleGravity ? 0.04D : (double) 0.04F;
        double d1 = player.compensatedEntities.getEntityInControl().hasGravity ? -gravity : 0;
        double d2 = 0.0D;
        float invFriction = invFriction(state.status(), state.landFriction());

        if (state.oldStatus() == BoatEntityStatus.IN_AIR
                && state.status() != BoatEntityStatus.IN_AIR
                && state.status() != BoatEntityStatus.ON_LAND) {
            double waterLevel = boatY + boatHeight;
            SimpleCollisionBox movedBox = waterEntryBox(player, context, state);
            Vec3 snapVector = new Vec3(vector.x, waterEntryY(player, context, state) - boatY, vector.z);

            // MCP-Reborn AbstractBoat#floatBoat only applies the water-entry
            // position snap and Y-velocity nullification when Level#noCollision
            // accepts the boat's moved bounding box. CollisionGetter#noCollision
            // checks block, entity, and border collisions; a boat cannot snap down
            // through a collidable passenger-external entity.
            if (!entityBlocks
                    && waterEntrySnapHasNoCollision(player, context, movedBox)
                    && waterEntryMeetsEntity(player, context, state) != DesyncStatus.TRUE) {
                return new FloatBoatResult(snapVector, state.withWaterEntrySnap(waterLevel), true);
            }

            return new FloatBoatResult(vector, state.withWaterEntryBlocked(waterLevel), false);
        } else {
            if (state.status() == BoatEntityStatus.IN_WATER) {
                d2 = (state.waterLevel() - boatY) / boatHeight;
            } else if (state.status() == BoatEntityStatus.UNDER_FLOWING_WATER) {
                d1 = -7.0E-4D;
            } else if (state.status() == BoatEntityStatus.UNDER_WATER) {
                d2 = 0.01F;
            }

            vector = new Vec3(vector.x * invFriction, vector.y + d1, vector.z * invFriction);

            if (d2 > 0.0D) {
                vector = new Vec3(vector.x, (vector.y + d2 * (gravity / 0.65D)) * 0.75D, vector.z);
            }
        }

        // MCP-Reborn AbstractBoat#floatBoat multiplies deltaRotation by the same
        // status friction applied to horizontal velocity.
        return new FloatBoatResult(
                vector,
                state.withDeltaRotation(state.deltaRotation() * invFriction).withLastYd(vector.y),
                false);
    }

    private static BoatTickResult selectBoatTick(
            CultPlayer player, SimulationContext context, Vec3 vector, BoatTickState state, Vec3 target) {
        BoatTickResult selected = nearestBoatTick(player, context, vector, state, target);
        if (state.oldStatusMayBeInAir()
                && state.oldStatus() != BoatEntityStatus.IN_AIR
                && state.status() != BoatEntityStatus.IN_AIR
                && state.status() != BoatEntityStatus.ON_LAND) {
            // MCP-Reborn ClientPacketListener#setValuesFromPositionPacket snaps
            // a boat without recomputing AbstractBoat.status. If local control
            // begins before the next boat tick, the first tick can still copy
            // a pre-packet IN_AIR status into oldStatus and take the exact
            // AbstractBoat#floatBoat water-entry snap branch.
            BoatTickResult airOldStatus =
                    nearestBoatTick(player, context, vector, state.withOldStatus(BoatEntityStatus.IN_AIR), target);
            if (airOldStatus.vector().distanceToSqr(target) < selected.vector().distanceToSqr(target)) {
                selected = airOldStatus;
            }
        }
        if (state.oldStatusMayBeInAir()
                && state.oldStatus() == BoatEntityStatus.IN_AIR
                && state.status() != BoatEntityStatus.IN_AIR
                && state.status() != BoatEntityStatus.ON_LAND) {
            // MCP-Reborn stores AbstractBoat.oldStatus/status on the client boat
            // entity, while ClientPacketListener#handleMoveVehicle can absSnapTo a
            // local-authoritative boat between ticks without recomputing status. Only
            // that packet-phase snap leaves the previous hidden boat tick ambiguous;
            // otherwise AbstractBoat#tick has already copied the exact prior status
            // into oldStatus before sampling the current box.
            BoatTickResult noSnapOldStatus =
                    computeBoatTick(player, context, vector, state.withOldStatus(state.status()));
            if (noSnapOldStatus.vector().distanceToSqr(target)
                    < selected.vector().distanceToSqr(target)) {
                selected = noSnapOldStatus;
            }
        }
        return selected;
    }

    /** The boat tick from {@code state}; the nearer one to {@code target} where an entity may block its water entry. */
    private static BoatTickResult nearestBoatTick(
            CultPlayer player, SimulationContext context, Vec3 vector, BoatTickState state, Vec3 target) {
        BoatTickResult lands = computeBoatTick(player, context, vector, state);
        if (!lands.landed() || waterEntryMeetsEntity(player, context, state) == DesyncStatus.FALSE) return lands;
        BoatTickResult blocked = computeBoatTick(player, context, vector, state, true);
        return blocked.vector().distanceToSqr(target) < lands.vector().distanceToSqr(target) ? blocked : lands;
    }

    private static BoatTickResult computeBoatTick(
            CultPlayer player, SimulationContext context, Vec3 vector, BoatTickState state) {
        return computeBoatTick(player, context, vector, state, false);
    }

    private static BoatTickResult computeBoatTick(
            CultPlayer player, SimulationContext context, Vec3 vector, BoatTickState state, boolean entityBlocks) {
        vector = applyBoatWaterCurrent(player, context, vector);
        // MCP-Reborn AbstractBoat#getWaterLevelAbove uses AbstractBoat.lastYd.
        // checkFallDamage stores that from getDeltaMovement().y, not from the
        // actual position delta; water-entry snaps can move Y while lastYd is 0.
        FloatBoatResult floated = floatBoat(player, context, vector, state, entityBlocks);
        BoatTickState postFloatState = floated.state();
        BoatControlResult controlled = controlBoat(player, context, floated.vector(), postFloatState);
        return new BoatTickResult(
                controlled.vector(),
                postFloatState.withDeltaRotation(controlled.deltaRotation()),
                controlled.postControlYaw(),
                floated.landed());
    }

    /** The height AbstractBoat#floatBoat puts a boat entering the water at. */
    private static double waterEntryY(CultPlayer player, SimulationContext context, BoatTickState state) {
        return getWaterLevelAbove(player, context.getFromMaximumExtent(), state.lastYd())
                - context.getMaxHeight()
                + 0.101D;
    }

    /** The box Level#noCollision asks for there. */
    private static SimpleCollisionBox waterEntryBox(CultPlayer player, SimulationContext context, BoatTickState state) {
        return context.getFromMaximumExtent()
                .copy()
                .offset(0.0D, waterEntryY(player, context, state) - context.getStart().y, 0.0D);
    }

    /** Whether Level#noCollision finds an entity in {@link #waterEntryBox}; UNKNOWN where its place decides and {@code context} assumes neither. */
    private static DesyncStatus waterEntryMeetsEntity(
            CultPlayer player, SimulationContext context, BoatTickState state) {
        if (context.getBoatEntryBlocked() != DesyncStatus.UNKNOWN) return context.getBoatEntryBlocked();
        return EntityPositionWorlds.boatMeetsEntity(player, waterEntryBox(player, context, state));
    }

    private static boolean waterEntrySnapHasNoCollision(
            CultPlayer player, SimulationContext context, SimpleCollisionBox movedBox) {
        return findFirstWaterEntryIntersection(player, context, movedBox) == null;
    }

    private static String debugWaterEntryProbe(CultPlayer player, SimulationContext context, BoatTickState state) {
        if (state.oldStatus() != BoatEntityStatus.IN_AIR
                || state.status() == BoatEntityStatus.IN_AIR
                || state.status() == BoatEntityStatus.ON_LAND) {
            return "n/a";
        }

        SimpleCollisionBox movedBox = waterEntryBox(player, context, state);
        SimpleCollisionBox blocker = findFirstWaterEntryIntersection(player, context, movedBox);
        return blocker == null ? "clear" : blocker.toString();
    }

    private static SimpleCollisionBox findFirstWaterEntryIntersection(
            CultPlayer player, SimulationContext context, SimpleCollisionBox movedBox) {
        List<SimpleCollisionBox> collisions = new ArrayList<>();
        Collisions.getCollisionBoxes(player, movedBox, collisions, false, movedBox.minY);

        for (SimpleCollisionBox collision : collisions) {
            if (collision.isIntersected(movedBox)) {
                return collision;
            }
        }

        return null;
    }

    public static float getWaterLevelAbove(CultPlayer player, SimpleCollisionBox axisalignedbb, double lastYd) {
        int i = (int) Math.floor(axisalignedbb.minX);
        int j = (int) Math.ceil(axisalignedbb.maxX);
        int k = (int) Math.floor(axisalignedbb.maxY);
        int l = (int) Math.ceil(axisalignedbb.maxY - lastYd);
        int i1 = (int) Math.floor(axisalignedbb.minZ);
        int j1 = (int) Math.ceil(axisalignedbb.maxZ);

        label39:
        for (int k1 = k; k1 < l; ++k1) {
            float f = 0.0F;

            for (int l1 = i; l1 < j; ++l1) {
                for (int i2 = i1; i2 < j1; ++i2) {
                    double level = player.compensatedWorld.getWaterFluidLevelAt(l1, k1, i2);

                    f = (float) Math.max(f, level);

                    if (f >= 1.0F) {
                        continue label39;
                    }
                }
            }

            if (f < 1.0F) {
                return (float) k1 + f;
            }
        }

        return (float) (l + 1);
    }

    private static BoatControlResult controlBoat(
            CultPlayer player, SimulationContext context, Vec3 vector, BoatTickState state) {
        KnownInput inputs = context.getBoatInputs();
        float deltaRotation = applyBoatControlDelta(state.deltaRotation(), inputs);
        float startYaw;
        float postControlYaw;
        if (player.packetStateData.isVehicleMovementFromClientTick()
                && !Float.isNaN(player.boatYawBeforeTurn)
                && context.getVehicle().clientPhysicalYawCurrent) {
            // AbstractBoat#controlBoat turns the yaw the boat has by deltaRotation, whatever yaw the move reports.
            startYaw = player.boatYawBeforeTurn;
            postControlYaw = startYaw + deltaRotation;
        } else if (player.packetStateData.isVehicleMovementFromClientTick()) {
            // ServerboundMoveVehiclePacket#fromEntity serializes the root boat
            // after AbstractBoat#controlBoat has already added deltaRotation.
            postControlYaw = context.getXRot();
            startYaw = postControlYaw - deltaRotation;
        } else {
            startYaw = getControlledBoatYaw(context);
            postControlYaw = startYaw + deltaRotation;
        }
        float f = 0.0F;
        if (inputs.right() != inputs.left() && !inputs.forward() && !inputs.backward()) {
            f += 0.005F;
        }

        if (inputs.forward()) {
            f += 0.04F;
        }

        if (inputs.backward()) {
            f -= 0.005F;
        }

        // MCP-Reborn AbstractBoat#controlBoat applies left/right input to
        // deltaRotation, then updates the boat entity's yRot, and only then adds
        // forward/backward acceleration using the boat entity yaw. LocalPlayer#tick
        // sends player Rot separately from ServerboundMoveVehiclePacket, so boat
        // thrust must follow the controlled boat yaw, not the passenger look yaw.
        Vec3 controlled = vector.add(new Vec3(
                player.trigHandler.clientSin(-postControlYaw * ((float) Math.PI / 180F)) * f,
                0,
                player.trigHandler.clientCos(postControlYaw * ((float) Math.PI / 180F)) * f));
        return new BoatControlResult(controlled, deltaRotation, startYaw, postControlYaw);
    }

    /**
     * The turn AbstractBoat#tick gives the driven boat on a client tick whose move a setback withholds: floatBoat's
     * friction for the status sampled where the boat is held, then controlBoat's keys.
     * ClientPacketListener#handleMoveVehicle's snap sets the yaw and keeps that deltaRotation.
     */
    public static void turnWithheldTick(CultPlayer player) {
        BoatData data = player.boatData;
        data.tick(player);
        float deltaRotation = data.deltaRotation;
        if (data.usesWaterEntryPositionSnap()) {
            data.status = BoatEntityStatus.IN_WATER;
        } else {
            deltaRotation *= invFriction(data.status, data.landFriction);
        }
        data.deltaRotation = applyBoatControlDelta(deltaRotation, data.vehicleKeys);
    }

    /** AbstractBoat#floatBoat's invFriction for {@code status}; it starts at 0.05 before any status sets it. */
    private static float invFriction(BoatEntityStatus status, float landFriction) {
        if (status == null) return 0.05F;
        return switch (status) {
            case IN_WATER, UNDER_FLOWING_WATER, IN_AIR -> 0.9F;
            case UNDER_WATER -> 0.45F;
            case ON_LAND -> landFriction;
        };
    }

    private static float getControlledBoatYaw(SimulationContext context) {
        PacketEntity vehicle = context.getVehicle();
        if (vehicle instanceof PacketEntityTrackXRot xRotVehicle) {
            return xRotVehicle.interpYaw;
        }

        return context.getXRot();
    }

    private static float applyBoatControlDelta(float deltaRotation, KnownInput inputs) {
        // MCP-Reborn AbstractBoat#controlBoat decrements deltaRotation for left
        // input and increments it for right input before applying forward
        // acceleration; holding both applies both.
        if (inputs.left()) {
            --deltaRotation;
        }

        if (inputs.right()) {
            ++deltaRotation;
        }

        return deltaRotation;
    }

    /** {@code landed}: AbstractBoat#floatBoat set the boat on the water's surface this tick. */
    private record BoatTickResult(Vec3 vector, BoatTickState state, float postControlYaw, boolean landed) {}

    private record FloatBoatResult(Vec3 vector, BoatTickState state, boolean landed) {}

    private record BoatControlResult(Vec3 vector, float deltaRotation, float startYaw, float postControlYaw) {}

    private record BoatTickState(
            BoatEntityStatus oldStatus,
            BoatEntityStatus status,
            double waterLevel,
            float landFriction,
            float deltaRotation,
            boolean nullifyNextY,
            double lastYd,
            boolean oldStatusMayBeInAir) {
        private static BoatTickState capture(CultPlayer player) {
            return new BoatTickState(
                    player.boatData.oldStatus,
                    player.boatData.status,
                    player.boatData.waterLevel,
                    player.boatData.landFriction,
                    player.boatData.deltaRotation,
                    player.boatData.nullifyNextY,
                    player.boatData.lastYd,
                    player.boatData.oldStatusMayBeInAir);
        }

        private BoatTickState withOldStatus(BoatEntityStatus oldStatus) {
            return new BoatTickState(
                    oldStatus,
                    status,
                    waterLevel,
                    landFriction,
                    deltaRotation,
                    nullifyNextY,
                    lastYd,
                    oldStatusMayBeInAir);
        }

        private BoatTickState withDeltaRotation(float deltaRotation) {
            return new BoatTickState(
                    oldStatus,
                    status,
                    waterLevel,
                    landFriction,
                    deltaRotation,
                    nullifyNextY,
                    lastYd,
                    oldStatusMayBeInAir);
        }

        private BoatTickState withLastYd(double lastYd) {
            return new BoatTickState(
                    oldStatus,
                    status,
                    waterLevel,
                    landFriction,
                    deltaRotation,
                    nullifyNextY,
                    lastYd,
                    oldStatusMayBeInAir);
        }

        private BoatTickState withWaterEntrySnap(double waterLevel) {
            return new BoatTickState(
                    oldStatus,
                    BoatEntityStatus.IN_WATER,
                    waterLevel,
                    landFriction,
                    deltaRotation,
                    true,
                    0.0D,
                    oldStatusMayBeInAir);
        }

        private BoatTickState withWaterEntryBlocked(double waterLevel) {
            return new BoatTickState(
                    oldStatus,
                    BoatEntityStatus.IN_WATER,
                    waterLevel,
                    landFriction,
                    deltaRotation,
                    false,
                    lastYd,
                    oldStatusMayBeInAir);
        }

        private void apply(CultPlayer player) {
            player.boatData.status = status;
            player.boatData.waterLevel = waterLevel;
            player.boatData.deltaRotation = deltaRotation;
            player.boatData.nullifyNextY = nullifyNextY;
            player.boatData.lastYd = lastYd;
            player.boatData.oldStatusMayBeInAir = false;
        }
    }
}
