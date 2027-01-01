package ac.cult.cultac.checks.impl.prediction.stage;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaBlockPushOut;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFluidInputs;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaRiddenTravel;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaTravelInputs;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaVelocityRange;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Riptide;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import ac.cult.cultac.utils.nmsutil.FluidCurrent;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.AllArgsConstructor;
import lombok.Setter;

@Setter
@AllArgsConstructor
public class VelocityTransformer {
    SimulationContext simulationContext;

    private static final Vec3 attackSlowMultiplier = new Vec3(0.6, 1, 0.6);
    // A velocity outside FluidCurrent#compute's slow square.
    private static final Vec3 FAST = new Vec3(1, 0, 1);
    private static final String FLUID_CURRENT = "fluid current";
    // The lineage step of the ridden input that the travel's LivingEntity#moveRelative adds.
    public static final String RIDDEN_INPUT = "rideable input";

    /** The reason of the step that adds LivingEntity#jumpFromGround's sprint boost to the jump before it. */
    public static final String SPRINT_JUMP_REASON = "Jumping sprinting";

    /** The reason of the step Camel#travel zeroes the horizontal deltaMovement in. */
    public static final String CAMEL_REFUSAL_REASON = "camel refuses to move";

    /** The reason of the step that sets the axis LocalPlayer#moveTowardsClosestSpace pushes along. */
    public static final String PUSH_OUT_REASON = "LocalPlayer#moveTowardsClosestSpace";

    /** The reason of each axis LivingEntity#aiStep's 0.003 cutoff zeroed. */
    public static final String THRESHOLD_REASON = "Inertia threshold";

    public List<PredVector> generateMovementVectors(CultPlayer player, List<PredVector> input) {
        if (JavaRiddenTravel.clearsWithoutTravel(simulationContext)) {
            List<PredVector> stopped = new ArrayList<>(input.size());
            for (PredVector velocity : input)
                stopped.add(velocity.with(Vec3.ZERO, "LivingEntity#travelRidden cannot simulate"));
            return stopped;
        }
        if (simulationContext.getVehicle() != null && EntityTypeUtil.isBoat(simulationContext.getVehicle().type)) {
            return input;
        }

        // The attack damping (applyAttackSlow) already ran, before the pushes of the entities ticking first.
        input = applyBaseTickFluidCurrents(player, input);
        input = applyLegacyLivingVehicleDrag(player, input);
        if (!player.isBedrockMovement() && simulationContext.getVehicle() == null && !input.isEmpty()) {
            // Each moveTowardsClosestSpace call tests blocks around the start, so one set holds for every velocity.
            JavaBlockPushOut.Pushes pushes = JavaBlockPushOut.pushes(player, simulationContext);
            List<PredVector> pushed = new ArrayList<>(input.size());
            for (PredVector velocity : input) {
                Vec3 moved = pushes.apply(velocity);
                pushed.add(
                        moved == velocity
                                ? velocity
                                : JavaVelocityRange.afterAxisWrite(velocity, velocity.with(moved, PUSH_OUT_REASON)));
            }
            input = pushed;
        }
        if (simulationContext.getVehicle() instanceof PacketEntityHappyGhast) {
            input = applyMovementThreshold(input, simulationContext.getVersion(), false);
            return applyRideableInput(player, input);
        }

        if (shouldThresholdBeforeItemControlledRiddenInput(player)) {
            // MCP-Reborn LivingEntity#aiStep applies the 0.003
            // deltaMovement threshold before the later travelRidden path adds
            // pig/strider ridden input.
            input = applyMovementThreshold(input, simulationContext.getVersion(), false);
            input = applyRideableInput(player, input);
            return applyJumps(player, input);
        }

        if (simulationContext.getVehicle() instanceof PacketEntityHorse) {
            // LivingEntity#aiStep thresholds deltaMovement before travelRidden runs
            // AbstractHorse#tickRidden's rider jump and travel adds the ridden input.
            input = applyMovementThreshold(input, simulationContext.getVersion(), false);
            input = applyRideableInput(player, input);
            // Camel#travel clears the refusing camel's motion after tickRidden's dash.
            return applyCamelRefusal(player, applyJumps(player, input));
        }

        if (simulationContext.getVehicle() instanceof PacketEntityNautilus) {
            // LivingEntity#aiStep thresholds deltaMovement before travelRidden runs AbstractNautilus#tickRidden's dash.
            // The travel's moveRelative then adds the ridden input to the dashed deltaMovement.
            input = applyMovementThreshold(input, simulationContext.getVersion(), false);
            return applyRideableInput(player, applyJumps(player, input));
        }

        input = applyRideableInput(player, input);

        // MCP-Reborn LivingEntity#handleRelativeFrictionAndCalculateMovement moves
        // using the current deltaMovement first, and LivingEntity#travelInAir /
        // #travelInWater / #travelInLava only apply friction to the stored
        // next-tick delta after that move. Mounted living-entity control also
        // feeds controller input through LivingEntity#travelRidden into that same
        // path. So the current packet-visible rideable movement must start from
        // the exact carried deltaMovement, not from an extra pre-move 0.98 scale.
        //
        // The corresponding next-tick friction still belongs in
        // utils.nmsutil.NextTickVelocityDeriver.findVelocitiesForNextTick(...), which derives
        // the carried delta from the accepted packet movement after the move.

        boolean abilityFlying = simulationContext.getVehicle() == null && player.isFlying;
        if (abilityFlying) {
            input = applyFlightTakeoff(player, input);
            input = applyFlightInput(player, input);
        }
        if (JavaTravelInputs.usesReportedKeys(player, simulationContext)) {
            List<PredVector> fluidInput = new ArrayList<>(input.size());
            for (PredVector velocity : input)
                fluidInput.add(JavaFluidInputs.beforeMovementThreshold(player, simulationContext, velocity));
            input = fluidInput;
        }
        input = applyMovementThreshold(input, simulationContext.getVersion(), simulationContext.getVehicle() == null);
        // Player#isAffectedByFluids is false in flight, so LivingEntity#aiStep runs neither jump.
        return abilityFlying ? input : applyJumps(player, input);
    }

    /**
     * LocalPlayer#aiStep runs jumpFromGround when its double-tap toggle turns flight on while on the ground, ahead of
     * the flight input. The player_abilities of that start precedes this tick's player_input and move. Any other
     * flight start is a player_abilities ServerGamePacketListenerImpl#handlePlayerAbilities accepts without a jump.
     */
    private List<PredVector> applyFlightTakeoff(CultPlayer player, List<PredVector> velocities) {
        if (!player.packetStateData.flyingStartBeforeTravel || !FlightToggle.canToggle(player)) return velocities;
        List<Boolean> onGroundStates = simulationContext.getLastOnGround().getStates();
        if (!onGroundStates.contains(true)) return velocities;
        List<PredVector> outputs = new ArrayList<>();
        for (PredVector velocity : velocities) {
            outputs.addAll(applyPossibleJumpStates(player, velocity));
        }
        // LivingEntity#jumpFromGround leaves the velocity unchanged at or below 1.0E-5F.
        if (onGroundStates.contains(false) || jumpFromGroundCanDoNothing(player)) outputs.addAll(velocities);
        return outputs;
    }

    private boolean jumpFromGroundCanDoNothing(CultPlayer player) {
        for (boolean onHoney :
                simulationContext.getWorldData().getOnHoneyBlock().getStates()) {
            if (jumpPower(player, onHoney) <= 1.0E-5F) return true;
        }
        return false;
    }

    private float jumpPower(CultPlayer player, boolean onHoney) {
        float jumpPower = (float) player.compensatedEntities.getSelf().jumpStrength * (onHoney ? 0.5f : 1.0f);
        if (simulationContext.getJumpAmplifier() != null) {
            jumpPower += 0.1f * (simulationContext.getJumpAmplifier() + 1);
        }
        return jumpPower;
    }

    /**
     * LocalPlayer#aiStep adds three times the abilities' flying speed to the delta movement's Y while jump is held
     * in flight and subtracts it while shift is held, before LivingEntity#aiStep's movement threshold. The keys are
     * the ones LocalPlayer#sendChanges reports in the player_input preceding this tick's move.
     */
    private static List<PredVector> applyFlightInput(CultPlayer player, List<PredVector> velocities) {
        KnownInput keys = player.packetStateData.knownInput;
        int inputYa = (keys.jump() ? 1 : 0) - (keys.shift() ? 1 : 0);
        if (inputYa == 0) return velocities;
        double impulse = (float) inputYa * player.flySpeed * 3.0F;
        List<PredVector> outputs = new ArrayList<>(velocities.size());
        for (PredVector velocity : velocities) {
            outputs.add(velocity.add(0, impulse, 0, "Flight input"));
        }
        return outputs;
    }

    private boolean shouldThresholdBeforeItemControlledRiddenInput(CultPlayer player) {
        PacketEntity vehicle = simulationContext.getVehicle();
        return vehicle != null
                && (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER)
                && player.packetStateData.isVehicleMovementFromClientTick()
                && canUseItemControlledMovement(player, vehicle);
    }

    private List<PredVector> applyLegacyLivingVehicleDrag(CultPlayer player, List<PredVector> input) {
        PacketEntity vehicle = simulationContext.getVehicle();
        if (simulationContext.getVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5)
                || vehicle == null
                || !vehicle.isLivingEntity()
                || !player.packetStateData.isVehicleMovementFromClientTick()
                || vehicle.interpolatedBeforeLocalTravel(player)) {
            return input;
        }
        // Before 1.21.5, LivingEntity#aiStep scales deltaMovement before
        // thresholding and travelRidden because Mob#isEffectiveAi is false
        // on the client, including locally controlled living vehicles. The
        // preceding lerpSteps > 0 branch skips this drag, including the final
        // interpolation step, whose lerpSteps has already reached zero when prediction begins.
        // From 1.21.5 the branch tests canSimulateMovement, which keeps the delta.
        List<PredVector> transformed = new ArrayList<>(input.size());
        for (PredVector vector : input) {
            transformed.add(vector.multiply(0.98D, "legacy living vehicle drag"));
        }
        return transformed;
    }

    /** Entity#updateFluidInteraction's current, added to the deltaMovement of the player or its controlled root. */
    private List<PredVector> applyBaseTickFluidCurrents(CultPlayer player, List<PredVector> input) {
        PacketEntity vehicle = simulationContext.getVehicle();
        // Entity#baseTick applies the current before LivingEntity#aiStep thresholds velocity and adds input.
        // Projecting a current towards the report can erase input into a wall, losing horizontalCollision
        // and the subsequent travelInFluid hop. Players use the same exact fluid query as controlled roots.
        if (input.isEmpty()
                || vehicle == null && player.isBedrockMovement()
                // Player#isPushedByFluid reads abilities before LocalPlayer#aiStep toggles flight.
                || vehicle == null && FlightToggle.flyingBeforeAiStep(player)
                || vehicle != null
                        && (EntityTypeUtil.isBoat(vehicle.type)
                                || vehicle instanceof PacketEntityNautilus
                                || !player.packetStateData.isVehicleMovementFromClientTick())) {
            return input;
        }

        if (!player.isBedrockMovement() && simulationContext.getVersion().isNewerThanOrEquals(ClientVersion.V_26_4))
            return applySummedFluidCurrents(player, input);

        var currents = new BaseTickCurrents(player);
        List<PredVector> transformed = new ArrayList<>(input.size());
        for (PredVector vector : input) {
            for (PredVector wet : withCurrent(currents, vector, false))
                transformed.addAll(withCurrent(currents, wet, true));
        }
        return transformed;
    }

    /**
     * EntityFluidInteraction#applyCurrentsTo from 26.4: the impulses of every touched fluid as one sum, which grows to
     * the minimum push only for a velocity it leaves under 0.003. A range reaching across that disc carries both.
     */
    private List<PredVector> applySummedFluidCurrents(CultPlayer player, List<PredVector> input) {
        Vec3 impulse =
                WaterCurrent.calculateImpulse(player, simulationContext, simulationContext.getBaseTickStart(player));
        if (impulse == null || !isFinite(impulse)) return input;
        Vec3 raised = FluidCurrent.raisedImpulse(impulse);
        List<PredVector> transformed = new ArrayList<>(input.size());
        for (PredVector vector : input) {
            if (raised == impulse) {
                transformed.add(vector.add(impulse, FLUID_CURRENT));
                continue;
            }
            for (PredVector part : JavaVelocityRange.splitAtSlowSquare(vector, impulse.x, impulse.z)) {
                SimpleCollisionBox range = part.getVelocityRange();
                double x0 = part.x + impulse.x, x1 = x0, z0 = part.z + impulse.z, z1 = z0;
                if (range != null) {
                    x0 += range.minX;
                    x1 += range.maxX;
                    z0 += range.minZ;
                    z1 += range.maxZ;
                }
                double nearX = Math.max(x0, Math.min(x1, 0.0D)), nearZ = Math.max(z0, Math.min(z1, 0.0D));
                double farX = Math.max(Math.abs(x0), Math.abs(x1)), farZ = Math.max(Math.abs(z0), Math.abs(z1));
                boolean someSlow = nearX * nearX + nearZ * nearZ < 9.0E-6;
                boolean allSlow = farX * farX + farZ * farZ < 9.0E-6;
                if (!allSlow) transformed.add(part.add(impulse, FLUID_CURRENT));
                if (someSlow) transformed.add(part.add(raised, FLUID_CURRENT));
            }
        }
        return transformed;
    }

    /**
     * {@code vector} after one fluid's current. A weak current grows to its minimum push only for velocities whose X
     * and Z are both under 0.003, so a range that straddles that square splits, each part with its own current.
     */
    private List<PredVector> withCurrent(BaseTickCurrents currents, PredVector vector, boolean lava) {
        Vec3 current = currents.of(vector, lava);
        if (current == null || !isFinite(current)) return List.of(vector);
        String reason = lava ? "lava current" : "water current";
        List<PredVector> parts = JavaVelocityRange.splitAtSlowSquare(vector);
        // A current at or above the minimum push is the same on both sides: no split.
        if (parts.size() == 1 || Objects.equals(currents.of(Vec3.ZERO, lava), currents.of(FAST, lava)))
            return List.of(vector.add(current, reason));
        var split = new ArrayList<PredVector>(parts.size());
        for (PredVector part : parts) {
            Vec3 own = currents.of(part, lava);
            split.add(own == null || !isFinite(own) ? part : part.add(own, reason));
        }
        return split;
    }

    /** Entity#baseTick's water or lava current where baseTick ran, for a velocity before it. */
    private Vec3 current(CultPlayer player, Vec3 velocity, boolean lava) {
        Vec3 start = simulationContext.getBaseTickStart(player);
        return lava
                ? WaterCurrent.calculateLavaCurrent(player, simulationContext, start, velocity)
                : WaterCurrent.calculateWaterCurrent(player, simulationContext, start, velocity);
    }

    /**
     * The currents of one {@link #applyBaseTickFluidCurrents}, each computed at most once. A fluid's scan reads only
     * the blocks where baseTick ran; the velocity enters FluidCurrent#compute only through its slow-square test, so
     * each fluid has one current for slow velocities and one for the rest.
     */
    private final class BaseTickCurrents {
        private final CultPlayer player;
        private final Vec3[] currents = new Vec3[4];
        private final boolean[] computed = new boolean[4];

        private BaseTickCurrents(CultPlayer player) {
            this.player = player;
        }

        private Vec3 of(Vec3 velocity, boolean lava) {
            boolean slow = Math.abs(velocity.x) < 0.003 && Math.abs(velocity.z) < 0.003;
            int index = (lava ? 2 : 0) + (slow ? 1 : 0);
            if (!computed[index]) {
                currents[index] = current(player, slow ? Vec3.ZERO : FAST, lava);
                computed[index] = true;
            }
            return currents[index];
        }
    }

    private boolean isFinite(Vec3 vector) {
        return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }

    /** Camel#travel clears the horizontal deltaMovement of a grounded camel that refuses to move. */
    private List<PredVector> applyCamelRefusal(CultPlayer player, List<PredVector> input) {
        if (!(simulationContext.getVehicle() instanceof PacketEntityCamel camel)
                || !player.packetStateData.isVehicleMovementFromClientTick()
                || !camel.refuseToMove(player.compensatedWorld.clientGameTime())) {
            return input;
        }

        List<PredVector> refused = new ArrayList<>(input.size() * 2);
        for (PredVector vector : input) {
            for (boolean onGround : simulationContext.getLastOnGround().getStates()) {
                addDistinctPredVector(
                        refused, onGround ? vector.withXYZ(0.0D, vector.y, 0.0D, CAMEL_REFUSAL_REASON) : vector);
            }
        }
        return refused;
    }

    private List<PredVector> applyRideableInput(CultPlayer player, List<PredVector> input) {
        PacketEntity vehicle = simulationContext.getVehicle();
        // LivingEntity#aiStep runs travelRidden only while the root isAlive() (health > 0, not the dead
        // flag); otherwise it travels on its immobile self input (LivingEntity#isImmobile), which is zero.
        if (vehicle == null
                || input.isEmpty()
                || !vehicle.actionAlive
                || !player.packetStateData.isVehicleMovementFromClientTick()
                || !canUseItemControlledMovement(player, vehicle)
                || EntityTypeUtil.isBoat(vehicle.type)
                // LivingEntity#travelFallFlying never calls moveRelative.
                || simulationContext.usesFallFlyingMovement()
                        && !simulationContext.getWorldData().isInLiquid()) {
            return input;
        }

        Vec3 riddenInput = getExactControlledRideableInput(player, vehicle, simulationContext.getHorseInputs());
        if (riddenInput == null) {
            return input;
        }

        List<Vec3> inputVectors = exactRideableInputVectors(player, riddenInput);
        if (!player.isBedrockMovement()) {
            List<Vec3> riderInputs =
                    player.checkManager.getSimulationProcessor().riderMovementInputs();
            for (int i = 1; i < riderInputs.size(); i++) {
                Vec3 other = getExactControlledRideableInput(player, vehicle, riderInputs.get(i));
                for (Vec3 vector : exactRideableInputVectors(player, other))
                    addDistinctInputVector(inputVectors, vector);
            }
        }
        if (inputVectors.isEmpty()) {
            return input;
        }

        // A client-tick MoveVehicle claims local authority. Pig/Strider#getRiddenInput then always
        // supplies forward input; a passive root would not send this packet at all.
        List<PredVector> transformed = new ArrayList<>(input.size() * inputVectors.size());
        for (PredVector vector : input) {
            for (Vec3 inputVector : inputVectors) {
                addDistinctPredVector(transformed, vector.add(inputVector, RIDDEN_INPUT));
            }
        }
        return transformed;
    }

    private boolean canUseItemControlledMovement(CultPlayer player, PacketEntity vehicle) {
        // Rot -> MoveVehicle proves Pig/Strider#getControllingPassenger for this travel, before the slot claim.
        if (!player.isBedrockMovement() && (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER))
            return player.packetStateData.isVehicleMovementFromClientTick();
        return player.compensatedEntities.vehicles.canClientAuthoritativelyMoveVisibleRoot(vehicle);
    }

    private void addDistinctPredVector(List<PredVector> vectors, PredVector candidate) {
        for (PredVector existing : vectors) {
            if (existing.distanceToSqr(candidate) <= 1.0E-12D) {
                return;
            }
        }
        vectors.add(candidate);
    }

    /** The travel input {@code vehicle} makes of its rider's {@code inputs}. */
    private Vec3 getExactControlledRideableInput(CultPlayer player, PacketEntity vehicle, Vec3 inputs) {
        if (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER) {
            // Pig#getRiddenInput and Strider#getRiddenInput ignore controller selfInput and return
            // Vec3(0, 0, 1) once the saddled first passenger can control the mount.
            return new Vec3(0.0D, 0.0D, 1.0D);
        }

        // A Java context carries the rider's xxa/zza themselves; a Bedrock one the raw keys.
        boolean rawKeys = player.isBedrockMovement();
        if (vehicle instanceof PacketEntityHorse) {
            return getExactHorseFamilyRiddenInput(inputs, rawKeys);
        }

        if (vehicle instanceof PacketEntityHappyGhast happyGhast) {
            boolean jumping = rawKeys
                    ? player.boatData.vehicleJump
                    : player.checkManager.getSimulationProcessor().riderJumping();
            return getExactHappyGhastRiddenInput(inputs, jumping, player.yRot, happyGhast);
        }

        if (vehicle instanceof PacketEntityNautilus) {
            return getExactNautilusRiddenInput(
                    rawKeys ? getExactControllerModifiedInputStatic(inputs) : inputs, player.yRot, roundsMth(player));
        }

        return null;
    }

    private List<Vec3> exactRideableInputVectors(CultPlayer player, Vec3 riddenInput) {
        List<Vec3> vectors = new ArrayList<>(6);
        if (simulationContext.getVehicle() instanceof PacketEntityHappyGhast happyGhast) {
            // HappyGhast#tickRidden turns the root 8% toward the controller before LivingEntity#travel. The
            // controller is the rider's Rot, which LocalPlayer#sendChanges sends before MoveVehicle; the context
            // rotation is the root's reported yaw, already past that turn.
            float travelYaw = happyGhast.getRiddenTickYaw(player.xRot);
            addDistinctInputVector(vectors, happyGhast.getTravelInputVector(player, riddenInput, travelYaw));
            return vectors;
        }

        boolean fluidTravel = !simulationContext.getWorldData().isCanStandOnStartFluid();
        boolean water = fluidTravel && simulationContext.getWorldData().isInWater();
        boolean lava = fluidTravel && simulationContext.getWorldData().isInLava();
        if (simulationContext.getVehicle() instanceof PacketEntityNautilus) {
            if (water) {
                addDistinctInputVector(
                        vectors,
                        inputVectorForSpeed(
                                player,
                                riddenInput,
                                simulationContext.getMoveRelativeSpeed(player, false, true, false)));
            }
            if (lava) {
                addDistinctInputVector(
                        vectors,
                        inputVectorForSpeed(
                                player,
                                riddenInput,
                                simulationContext.getMoveRelativeSpeed(player, false, false, true)));
            }
            if (!water && !lava) {
                for (boolean onGround :
                        simulationContext.getWorldData().getLastOnGround().getStates()) {
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(player, onGround, false, false)));
                }
            }
            return vectors;
        }

        PacketEntityHorse horse = simulationContext.getVehicle() instanceof PacketEntityHorse packetEntityHorse
                ? packetEntityHorse
                : null;
        // Camel#getRiddenInput runs before Camel#tickRidden can stand the camel up.
        if (horse instanceof PacketEntityCamel camel && camel.refuseToMove(player.compensatedWorld.clientGameTime())) {
            addDistinctInputVector(vectors, Vec3.ZERO);
            return vectors;
        }

        boolean standingHorseCanZeroInput = standingHorseCanZeroInput(horse);
        boolean standingHorseCanUseNormalInput = standingHorseCanUseNormalInput(horse);

        if (standingHorseCanZeroInput) {
            addDistinctInputVector(vectors, Vec3.ZERO);
        }

        if (horse != null && !standingHorseCanUseNormalInput) {
            return vectors;
        }

        // Camel#getRiddenSpeed reads the controller's sprint flag, which an attack this tick may have reset.
        List<Boolean> riderSprintStates = horse instanceof PacketEntityCamel
                ? simulationContext.getCamelRiderSprinting(player).getStates()
                : List.of(true);
        for (boolean riderSprinting : riderSprintStates) {
            for (boolean onGround : simulationContext.getWorldData().getLastOnGround().getStates()) {
                // AbstractHorse#tickRidden runs a grounded camel's dash in every travel medium, setting the dash
                // cooldown before LivingEntity#travelRidden's Camel#getRiddenSpeed reads it for the sprint bonus.
                boolean dashes = onGround && horse instanceof PacketEntityCamel && horse.horseJump > 0.0F;
                boolean sprintBonus = riderSprinting && !dashes;
                if (water) {
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(player, false, true, false, sprintBonus)));
                }

                if (lava) {
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(player, false, false, true, sprintBonus)));
                }

                if (!water && !lava) {
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(
                                            player, onGround, false, false, sprintBonus)));
                }
            }
        }

        return vectors;
    }

    private Vec3 getExactHappyGhastRiddenInput(
            Vec3 rawInputState, boolean jumping, float controllerPitch, PacketEntityHappyGhast happyGhast) {
        return happyGhast.getRiddenInput(rawInputState, jumping, controllerPitch);
    }

    /** AbstractNautilus reads Mth directly; a Java client's table rounds its index from 26.4. */
    private static boolean roundsMth(CultPlayer player) {
        return !player.isBedrockMovement() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_4);
    }

    /** {@code modified} is the rider's xxa/zza. */
    static Vec3 getExactNautilusRiddenInput(Vec3 modified, float controllerPitch, boolean roundedMth) {
        float sideways = (float) modified.x;
        float forwardKey = (float) modified.z;
        float forward = 0.0F;
        float vertical = 0.0F;
        if (forwardKey != 0.0F) {
            float pitchRadians = controllerPitch * ((float) Math.PI / 180.0F);
            forward = roundedMth ? VanillaMath.roundedCos(pitchRadians) : CultMath.cos(pitchRadians);
            vertical = -(roundedMth ? VanillaMath.roundedSin(pitchRadians) : CultMath.sin(pitchRadians));
            if (forwardKey < 0.0F) {
                forward *= -0.5F;
                vertical *= -0.5F;
            }
        }
        return new Vec3(sideways, vertical, forward);
    }

    private boolean standingHorseCanZeroInput(PacketEntityHorse horse) {
        if (!standingHorseSuppressesGroundedInput(horse)) {
            return false;
        }
        return simulationContext.getLastOnGround().getStates().contains(true);
    }

    private boolean standingHorseCanUseNormalInput(PacketEntityHorse horse) {
        if (!standingHorseSuppressesGroundedInput(horse) || horse.mayHaveClearedStanding) {
            return true;
        }
        return simulationContext.getLastOnGround().getStates().contains(false);
    }

    private boolean standingHorseSuppressesGroundedInput(PacketEntityHorse horse) {
        if (horse == null) {
            return false;
        }

        // AbstractHorse#getRiddenInput zeroes controller input while a standing horse is grounded,
        // has no pending jump charge, and allowStandSliding is false.
        return horse.isRearing && horse.horseJump <= 0.0D && !horse.allowStandSliding;
    }

    private Vec3 getExactHorseFamilyRiddenInput(Vec3 rawInputState, boolean rawKeys) {
        // KeyboardInput#tick normalizes key impulses, LocalPlayer#applyInput stores modifyInput(...)
        // into xxa/zza, and AbstractHorse#getRiddenInput maps that exact pair to ridden Vec3.
        // Before 1.21.5, LocalPlayer#serverAiStep stores the raw impulses and LivingEntity#aiStep
        // scales them by 0.98. Without raw keys the input is that stored pair already.
        Vec3 modifiedInput = !rawKeys
                ? rawInputState
                : simulationContext.getVersion().isOlderThan(ClientVersion.V_1_21_5)
                        ? new Vec3((float) rawInputState.x * 0.98F, 0.0D, (float) rawInputState.z * 0.98F)
                        : getExactControllerModifiedInput(rawInputState);
        float modifiedX = (float) modifiedInput.x;
        float modifiedZ = (float) modifiedInput.z;
        if (modifiedInput.lengthSqr() < 1.0E-7D) {
            return Vec3.ZERO;
        }

        float riddenX = modifiedX * 0.5F;
        float riddenZ = modifiedZ;
        if (riddenZ <= 0.0F) {
            riddenZ *= 0.25F;
        }

        return new Vec3(riddenX, 0.0D, riddenZ);
    }

    private Vec3 getExactControllerModifiedInput(Vec3 rawInputState) {
        return getExactControllerModifiedInputStatic(rawInputState);
    }

    private static Vec3 getExactControllerModifiedInputStatic(Vec3 rawInputState) {
        return getExactControllerModifiedInputStatic(rawInputState, 1.0F);
    }

    /** LocalPlayer#modifyInput with no item in use; {@code movingSlowlyFactor} is LocalPlayer#isMovingSlowly's scale. */
    public static Vec3 getExactControllerModifiedInputStatic(Vec3 rawInputState, float movingSlowlyFactor) {
        return getExactControllerModifiedInputStatic(rawInputState, 1.0F, movingSlowlyFactor);
    }

    /** LocalPlayer#modifyInput, scaling by {@code itemUseMultiplier} for an item in use before the slow factor. */
    public static Vec3 getExactControllerModifiedInputStatic(
            Vec3 rawInputState, float itemUseMultiplier, float movingSlowlyFactor) {
        float xxa = (float) rawInputState.x;
        float zza = (float) rawInputState.z;
        float rawLengthSqr = xxa * xxa + zza * zza;
        if (rawLengthSqr < 1.0E-7F) {
            return Vec3.ZERO;
        }

        float rawLength = CultMath.sqrt(rawLengthSqr);
        float normalizedX = xxa / rawLength;
        float normalizedZ = zza / rawLength;

        float modifiedX = normalizedX * 0.98F * itemUseMultiplier * movingSlowlyFactor;
        float modifiedZ = normalizedZ * 0.98F * itemUseMultiplier * movingSlowlyFactor;
        float modifiedLength = CultMath.sqrt(modifiedX * modifiedX + modifiedZ * modifiedZ);
        if (modifiedLength > 0.0F) {
            float inverseLength = 1.0F / modifiedLength;
            float unitX = modifiedX * inverseLength;
            float unitZ = modifiedZ * inverseLength;
            float absX = Math.abs(unitX);
            float absZ = Math.abs(unitZ);
            float ratio = absZ > absX ? absX / absZ : absZ / absX;
            float distanceToUnitSquare = CultMath.sqrt(1.0F + CultMath.square(ratio));
            float scale = Math.min(modifiedLength * distanceToUnitSquare, 1.0F);
            modifiedX = unitX * scale;
            modifiedZ = unitZ * scale;
        }

        return new Vec3(modifiedX, 0.0D, modifiedZ);
    }

    private Vec3 inputVectorForSpeed(CultPlayer player, Vec3 riddenInput, float speed) {
        double lengthSqr = riddenInput.lengthSqr();
        if (lengthSqr < 1.0E-7D) {
            return Vec3.ZERO;
        }

        Vec3 scaled = (lengthSqr > 1.0D ? riddenInput.normalize() : riddenInput).scale(speed);
        float yawRadians = simulationContext.getXRot() * ((float) Math.PI / 180F);
        float sin = player.trigHandler.sin(yawRadians);
        float cos = player.trigHandler.cos(yawRadians);
        return new Vec3(scaled.x * cos - scaled.z * sin, scaled.y, scaled.z * cos + scaled.x * sin);
    }

    private void addDistinctInputVector(List<Vec3> vectors, Vec3 candidate) {
        for (Vec3 existing : vectors) {
            if (existing.distanceToSqr(candidate) <= 1.0E-12D) {
                return;
            }
        }
        vectors.add(candidate);
    }

    /**
     * Minecraft#tick runs handleKeybinds, whose MultiPlayerGameMode#attack reaches Player#attack's X/Z damping, before
     * ClientLevel#tickEntities: the entities ticking before the player push the damped velocity, and the player's own
     * Entity#baseTick current follows. {@code reset}: only with the damping of a possible attack.
     */
    public List<PredVector> applyAttackSlow(List<PredVector> input, boolean reset) {
        if (simulationContext.getMaxAttackSlow() == 0 && !simulationContext.isUnreportedSprintHit()
                || simulationContext.getVehicle() != null) return input; // Do nothing

        List<PredVector> output = new ArrayList<>();

        int first = reset ? simulationContext.getMinAttackSlow() + 1 : 0;
        for (PredVector vector : input) {
            int most = simulationContext.getMostAttackSlows(vector);
            for (int i = first; i <= Math.min(5, most); i++) {
                Vec3 multVector = new Vec3(1, 1, 1);
                for (int j = 0; j < i; j++) {
                    multVector = multVector.multiply(attackSlowMultiplier);
                }

                PredVector slowed = JavaVelocityRange.scaled(
                        new PredVector(vector.multiply(multVector), vector, "Attack slow"), multVector);
                // KeepSprint compares this with the attacks PacketPlayerAttack proves reached causeExtraKnockback.
                slowed.setAttackSlows(i);
                output.add(slowed);
            }
            int certain = simulationContext.getMinAttackSlow();
            int last = Math.max(certain, Math.min(simulationContext.getMaxAttackSlow(), 64));
            if (last > 5) {
                // Each Player#causeExtraKnockback damps in turn; 0.6^64 is below any reported movement.
                for (int count = Math.max(6, certain); count <= last; count++) {
                    Vec3 multVector = new Vec3(1, 1, 1);
                    for (int j = 0; j < Math.min(count, 64); j++) {
                        multVector = multVector.multiply(attackSlowMultiplier);
                    }
                    PredVector slowed = JavaVelocityRange.scaled(
                            new PredVector(vector.multiply(multVector), vector, "Attack slow"), multVector);
                    slowed.setAttackSlows(count);
                    output.add(slowed);
                }
            }
        }

        return output;
    }

    public static List<PredVector> applyMovementThreshold(List<PredVector> velocities, ClientVersion version) {
        return applyMovementThreshold(velocities, version, true);
    }

    public static List<PredVector> applyMovementThreshold(
            List<PredVector> velocities, ClientVersion version, boolean playerEntity) {
        List<PredVector> outputs = new ArrayList<>(velocities.size());

        for (PredVector vector : velocities) {
            outputs.add(applyMovementThreshold(vector, version, playerEntity));
        }

        return outputs;
    }

    public static PredVector applyMovementThreshold(PredVector vector, ClientVersion version, boolean playerEntity) {
        PredVector before = vector;
        double minimumMovement = 0.003D;

        // LivingEntity#aiStep switched players from per-axis cutoffs to a
        // horizontal-length cutoff in 1.21.5. Ridden entities retain per-axis cutoffs.
        if (playerEntity && version.isNewerThanOrEquals(ClientVersion.V_1_21_5)) {
            if (vector.x * vector.x + vector.z * vector.z < minimumMovement * minimumMovement) {
                vector = vector.withXYZOrSelf(0, vector.y, vector.z, THRESHOLD_REASON)
                        .withXYZOrSelf(0, vector.y, 0, THRESHOLD_REASON);
            }
        } else {
            if (Math.abs(vector.x) < minimumMovement) {
                vector = vector.withXYZOrSelf(0, vector.y, vector.z, THRESHOLD_REASON);
            }

            if (Math.abs(vector.z) < minimumMovement) {
                vector = vector.withXYZOrSelf(vector.x, vector.y, 0, THRESHOLD_REASON);
            }
        }

        if (Math.abs(vector.y) < minimumMovement) {
            vector = vector.withXYZOrSelf(vector.x, 0, vector.z, THRESHOLD_REASON);
        }

        return JavaVelocityRange.afterThreshold(
                before, vector, playerEntity && version.isNewerThanOrEquals(ClientVersion.V_1_21_5));
    }

    private List<PredVector> applyJumps(CultPlayer player, List<PredVector> velocities) {
        // LivingEntity#aiStep clears jumping while isImmobile: health at most 0, or Player#isImmobile's sleeping.
        if (!player.isBedrockMovement()
                && simulationContext.getVehicle() == null
                && (player.isInBed || !player.compensatedEntities.getSelf().actionAlive)) return velocities;
        // LocalPlayer#applyInput sets LivingEntity#jumping from the reported keys, which include ClientInput#makeJump's
        // auto-jump; LivingEntity#aiStep's jumpFromGround needs it.
        boolean canPlayerJump = simulationContext.getWorldData().isCanJump()
                && (!JavaTravelInputs.usesReportedKeys(player, simulationContext)
                        || player.packetStateData.knownInput.jump());
        // AbstractHorse#tickRidden and AbstractNautilus#tickRidden run the rider's jump inside travelRidden,
        // which LivingEntity#aiStep gates on isAlive().
        boolean canHorseJump = simulationContext.getVehicle() instanceof PacketEntityHorse horse
                && horse.actionAlive
                && horse.horseJump > 0.0F
                && simulationContext.getLastOnGround().determineOptimistically();
        boolean canNautilusDash = simulationContext.getVehicle() instanceof PacketEntityNautilus nautilus
                && nautilus.actionAlive
                && nautilus.pendingJumpScale > 0.0F;
        if (!canPlayerJump && !canHorseJump && !canNautilusDash) return velocities;

        if (canNautilusDash) {
            PacketEntityNautilus nautilus = (PacketEntityNautilus) simulationContext.getVehicle();
            List<PredVector> dashed = new ArrayList<>(velocities.size() * 2);
            boolean inWater = simulationContext.getWorldData().isInWater();
            for (PredVector velocity : velocities)
                addDistinctPredVector(dashed, applyNautilusDash(player, velocity, nautilus, inWater));
            return dashed;
        }

        List<PredVector> outputs = new ArrayList<>(velocities);

        for (PredVector vectorData : velocities) {
            if (Riptide.pushed(simulationContext, vectorData)) continue;
            outputs.addAll(applyPossibleJumpStates(player, vectorData));
        }

        return outputs;
    }

    private PredVector applyHorseJump(PredVector input, double jumpFactor) {
        final PacketEntityHorse horse = (PacketEntityHorse) simulationContext.getVehicle();
        if (simulationContext.getLastOnGround().determineOptimistically() && horse.horseJump > 0.0F) {
            double d0 = horse.jumpStrength * horse.horseJump * jumpFactor;
            double d1;

            // This doesn't even work because vehicle jump boost has (likely) been
            // broken ever since vehicle control became client sided
            //
            // But plugins can still send this, so support it anyways
            if (simulationContext.getJumpAmplifier() != null) {
                d1 = d0 + ((simulationContext.getJumpAmplifier() + 1) * 0.1F);
            } else {
                d1 = d0;
            }

            final float xRotRadians = simulationContext.getXRot() * ((float) Math.PI / 180F);
            final float f2 = simulationContext.getTrig().sin(xRotRadians);
            final float f3 = simulationContext.getTrig().cos(xRotRadians);

            input = input.withY(d1, "Horse jump");
            if (simulationContext.getHorseInputs().z > 0.0F) {
                input = input.add(
                        new Vec3(-0.4F * f2 * (float) horse.horseJump, 0.0D, 0.4F * f3 * (float) horse.horseJump),
                        "Horse horizontal jump");
            }
        }
        return input;
    }

    private PredVector applyCamelDash(CultPlayer player, PredVector baseVel, double dashFactor) {
        final PacketEntityHorse horse = (PacketEntityHorse) simulationContext.getVehicle();
        if (simulationContext.getLastOnGround().determineOptimistically() && horse.horseJump > 0.0F) {
            double d = horse.jumpStrength * dashFactor;

            if (simulationContext.getJumpAmplifier() != null) {
                d = d + ((simulationContext.getJumpAmplifier() + 1) * 0.1F);
            }

            final double f = horse.horseJump;

            // Entity#calculateViewVector of the camel's own rotation.
            final float yawRadians = -simulationContext.getXRot() * ((float) Math.PI / 180F);
            final float pitchCos =
                    simulationContext.getTrig().cos(simulationContext.getYRot() * ((float) Math.PI / 180F));
            final float f2 = simulationContext.getTrig().sin(yawRadians) * pitchCos;
            final float f3 = simulationContext.getTrig().cos(yawRadians) * pitchCos;

            final double blockSpeedFactor = CultMath.lerp(
                    (float) horse.movementEfficiency,
                    BlockProperties.getEntityBlockSpeedFactor(
                            player,
                            simulationContext.getLastTickMainSupportingBlockData(),
                            simulationContext.getStart()),
                    1.0F);

            final double scale = 22.2222F * f * horse.movementSpeedAttribute * blockSpeedFactor;
            Vec3 dashVec = new Vec3(f2, 0.0, f3)
                    .multiply(1.0, 0.0, 1.0)
                    .normalize()
                    .multiply(scale, scale, scale)
                    .add(0, 1.4285F * f * d, 0.0);

            /*
                 this.addDeltaMovement(this.getLookAngle().multiply(1.0, 0.0, 1.0)
                 .normalize()
                 .scale((double)(22.2222F * f) * this.getAttributeValue(Attributes.MOVEMENT_SPEED) * (double)this.getBlockSpeedFactor())
                 .add(0.0, (double)(1.4285F * f) * d, 0.0));

            */
            baseVel = baseVel.add(dashVec, "Camel horizontal jump");
        }
        return baseVel;
    }

    private List<PredVector> applyPossibleJumpStates(CultPlayer player, PredVector vector) {
        List<PredVector> outputs = new ArrayList<>();

        for (boolean onHoney :
                simulationContext.getWorldData().getOnHoneyBlock().getStates()) {
            for (boolean isSprinting : simulationContext.getIsSprinting().getStates()) {
                final PacketEntity vehicle = simulationContext.getVehicle();
                if (vehicle instanceof PacketEntityHorse && !vehicle.actionAlive) continue;
                if (vehicle instanceof PacketEntityCamel) {
                    final PredVector dashed = applyCamelDash(player, vector, onHoney ? 0.5 : 1);
                    if (dashed != vector) outputs.add(dashed);
                    continue;
                } else if (vehicle instanceof PacketEntityHorse) {
                    final PredVector jumped = applyHorseJump(vector, onHoney ? 0.5 : 1);
                    if (jumped != vector) outputs.add(jumped);
                    continue;
                }
                PredVector modified;

                float jumpPower = jumpPower(player, onHoney);

                // LivingEntity#jumpFromGround does nothing at or below 1.0E-5F.
                if (jumpPower <= 1.0E-5F) continue;

                modified = JavaVelocityRange.afterJump(
                        vector, vector.withY(groundJumpVelocityY(vector.y, jumpPower), "Jumping set Y"), jumpPower);
                modified.setJump();

                if (isSprinting) {
                    for (int trigProfile = 0; trigProfile < (player.isBedrockMovement() ? 2 : 1); trigProfile++) {
                        float f2 = simulationContext.getXRot() * ((float) Math.PI / 180F);
                        float sin = simulationContext.getTrig().sin(f2);
                        float cos = simulationContext.getTrig().cos(f2);
                        Vec3 jumpBonus = !player.isBedrockMovement()
                                        && simulationContext.getVersion().isNewerThanOrEquals(ClientVersion.V_1_20_5)
                                ? new Vec3(-sin * 0.2D, 0.0, cos * 0.2D)
                                : new Vec3(-sin * 0.2F, 0.0, cos * 0.2F);
                        // ensure to not change the original vector
                        outputs.add(modified.add(jumpBonus, SPRINT_JUMP_REASON));
                        // Java's whole candidate already selected one table before jumpFromGround and moveRelative.
                        if (player.isBedrockMovement())
                            simulationContext.getTrig().toggleFastMath();
                    }
                } else {
                    outputs.add(modified);
                }
            }
        }

        return outputs;
    }

    private PredVector applyNautilusDash(
            CultPlayer player, PredVector input, PacketEntityNautilus nautilus, boolean inWater) {
        // The passenger Rot packet immediately preceding MoveVehicle retains the
        // controller look in CultPlayer; the vehicle packet carries the root's
        // separately smoothed rotation in SimulationContext.
        Vec3 look = getExactNautilusDashLook(player.xRot, player.yRot, roundsMth(player));
        float blockSpeedFactor = CultMath.lerp(
                (float) nautilus.movementEfficiency,
                BlockProperties.getEntityBlockSpeedFactor(
                        player, simulationContext.getLastTickMainSupportingBlockData(), simulationContext.getStart()),
                1.0F);
        // AbstractNautilus#executeRidersJump rounds the multiplier times the charge to a float, then reads the
        // unrounded getAttributeValue(MOVEMENT_SPEED); only getRiddenSpeed narrows that to a float.
        float charge = (inWater ? 1.2F : 0.5F) * nautilus.pendingJumpScale;
        double magnitude = charge * nautilus.movementSpeed.value() * blockSpeedFactor;
        return input.add(look.scale(magnitude), "Nautilus dash");
    }

    static Vec3 getExactNautilusDashLook(float controllerYaw, float controllerPitch, boolean roundedMth) {
        // MCP-Reborn 26.1/26.2 Entity#calculateViewVector(xRot, yRot).
        float pitchRadians = controllerPitch * ((float) Math.PI / 180.0F);
        float yawRadians = -controllerYaw * ((float) Math.PI / 180.0F);
        if (roundedMth) {
            float cosPitch = VanillaMath.roundedCos(pitchRadians);
            return new Vec3(
                    VanillaMath.roundedSin(yawRadians) * cosPitch,
                    -VanillaMath.roundedSin(pitchRadians),
                    VanillaMath.roundedCos(yawRadians) * cosPitch);
        }
        float cosPitch = CultMath.cos(pitchRadians);
        return new Vec3(
                CultMath.sin(yawRadians) * cosPitch, -CultMath.sin(pitchRadians), CultMath.cos(yawRadians) * cosPitch);
    }

    static double groundJumpVelocityY(double currentVelocityY, double jumpPower) {
        // jumpFromGround preserves a larger existing Y velocity (MCP-Reborn LivingEntity.java:2332-2339).
        return Math.max(currentVelocityY, jumpPower);
    }
}
