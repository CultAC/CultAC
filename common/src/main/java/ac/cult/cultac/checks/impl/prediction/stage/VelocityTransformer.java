package ac.cult.cultac.checks.impl.prediction.stage;

import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Riptide;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientItemUseState;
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
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import ac.cult.cultac.utils.nmsutil.FluidCurrent;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;
import java.util.ArrayList;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Setter;

@Setter
@AllArgsConstructor
public class VelocityTransformer {
    SimulationContext simulationContext;

    private static final Vec3 attackSlowMultiplier = new Vec3(0.6, 1, 0.6);

    /** The reason of the step that adds LivingEntity#jumpFromGround's sprint boost to the jump before it. */
    public static final String SPRINT_JUMP_REASON = "Jumping sprinting";
    /** A ridden living root's travel input from the keys its rider holds. */
    public static final String RIDEABLE_INPUT_REASON = "rideable input";
    /** The reason of the step that sets Y to LivingEntity#jumpFromGround's. */
    public static final String JUMP_REASON = "Jumping set Y";
    public static final String LIQUID_JUMP_REASON = "LivingEntity#jumpInLiquid";

    public List<PredVector> generateMovementVectors(CultPlayer player, List<PredVector> input) {
        if (simulationContext.getVehicle() != null
                && ac.cult.cultac.utils.nmsutil.EntityTypeUtil.isBoat(simulationContext.getVehicle().type)) {
            return input;
        }

        input = Riptide.release(player, simulationContext, input);
        input = applyBaseTickFluidCurrents(player, input);
        input = applyLegacyLivingVehicleDrag(player, input);
        input = applyAttackSlow(input);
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
            // LivingEntity#aiStep thresholds deltaMovement before travelRidden runs AbstractNautilus#tickRidden's dash
            // and AbstractNautilus#travelInWater adds the ridden input.
            input = applyMovementThreshold(input, simulationContext.getVersion(), false);
            input = applyRideableInput(player, input);
            return applyJumps(player, input);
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
        input = simulationContext.getVehicle() == null
                ? applyPushedMovementThreshold(player, input, abilityFlying)
                : applyMovementThreshold(input, simulationContext.getVersion(), false);
        // Player#isAffectedByFluids is false in flight, so LivingEntity#aiStep runs neither jump.
        return abilityFlying ? input : applyJumps(player, applyLiquidJump(player, input));
    }

    /**
     * LivingEntity#aiStep adds jumpInLiquid's 0.04F to the delta movement while jump is held in water or lava off the
     * ground, after its movement threshold and before travel moves the entity, so the collision sees the jump. Where
     * only a lower pose than the client's leaves the lava, both velocities stay.
     */
    private List<PredVector> applyLiquidJump(CultPlayer player, List<PredVector> velocities) {
        boolean jumps = jumpsInLiquid(player, simulationContext);
        var world = simulationContext.getWorldData();
        // LivingEntity#aiStep still jumps in deep water on the floor. A swimmer carrying a
        // column hop needs the whole impulse before Player#travel pulls toward the look.
        boolean groundedHop = world.isAboveWaterJumpThreshold()
                && world.getLastOnGround() == DesyncStatus.TRUE
                && world.getInLava() == DesyncStatus.FALSE
                && world.isSwimming()
                && !world.isSwimMayHaveEnded()
                && !simulationContext.isSneaking()
                && reportsJumping(player, simulationContext)
                && player.packetStateData.knownInput.jump()
                && hasFluidHop(velocities);
        if (!jumps && !groundedHop && !poseJumpsInLava(player, simulationContext)) return velocities;
        List<PredVector> outputs = new ArrayList<>(jumps || groundedHop ? velocities.size() : 2 * velocities.size());
        if (!jumps && !groundedHop) outputs.addAll(velocities);
        for (int i = 0, size = velocities.size(); i < size; i++) {
            PredVector velocity = velocities.get(i);
            if (groundedHop && !velocity.hasReason(MovementModifiers.FLUID_HOP_REASON)) {
                outputs.add(velocity);
            } else if (!Riptide.pushed(simulationContext, velocity)) {
                outputs.add(velocity.add(0, 0.04F, 0, LIQUID_JUMP_REASON));
            } else if (jumps || groundedHop) {
                outputs.add(velocity);
            }
        }
        return outputs;
    }

    private static boolean hasFluidHop(List<PredVector> velocities) {
        for (int i = 0; i < velocities.size(); i++) {
            if (velocities.get(i).hasReason(MovementModifiers.FLUID_HOP_REASON)) return true;
        }
        return false;
    }

    /**
     * Whether LivingEntity#aiStep runs jumpInLiquid this tick: jump is held in the keys LocalPlayer#sendChanges reports
     * in the player_input preceding this tick's move, the player was off the ground and is in water or lava.
     */
    public static boolean jumpsInLiquid(CultPlayer player, SimulationContext context) {
        return jumpsOffGround(player, context) && context.getWorldData().mustBeInLiquid();
    }

    /** {@link #jumpsInLiquid} for lava that the client's pose box touches and the box of a lower pose does not. */
    private static boolean poseJumpsInLava(CultPlayer player, SimulationContext context) {
        if (context.getWorldData().getInLava() != DesyncStatus.UNKNOWN || !jumpsOffGround(player, context)) {
            return false;
        }
        SimpleCollisionBox box = context.getFromActualPose();
        return !player.compensatedWorld.hasRecentClientLavaChanges(box)
                && ClientFluidQueries.depth(player, box, FluidTags.LAVA) > 0.0D;
    }

    private static boolean jumpsOffGround(CultPlayer player, SimulationContext context) {
        return !player.isBedrockMovement()
                && context.getVehicle() == null
                && !player.isFlying
                && context.getVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && player.packetStateData.knownInput.jump()
                && context.getLastOnGround() == DesyncStatus.FALSE;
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
                || vehicle.newPacketLocation != null && vehicle.newPacketLocation.hasActiveInterpolationTarget()) {
            return input;
        }
        // Before 1.21.5, LivingEntity#aiStep scales deltaMovement before
        // thresholding and travelRidden because Mob#isEffectiveAi is false
        // on the client, including locally controlled living vehicles. The
        // preceding lerpSteps > 0 branch skips this drag, including the final
        // interpolation step; prediction still sees the pre-tick target here.
        // From 1.21.5 the branch tests canSimulateMovement, which keeps the delta.
        List<PredVector> transformed = new ArrayList<>(input.size());
        for (PredVector vector : input) {
            transformed.add(vector.multiply(0.98D, "legacy living vehicle drag"));
        }
        return transformed;
    }

    private List<PredVector> applyBaseTickFluidCurrents(CultPlayer player, List<PredVector> input) {
        PacketEntity vehicle = simulationContext.getVehicle();
        // Preserve CultAC's on-foot fluid contract: FluidPush only projects the
        // packet displacement, and the accepted displacement is carried through
        // the normal end-of-tick velocity derivation. Exact base-tick currents
        // here are solely for client-controlled mounted roots.
        if (input.isEmpty()
                || vehicle == null
                || EntityTypeUtil.isBoat(vehicle.type)
                || vehicle instanceof PacketEntityNautilus
                || !player.packetStateData.isVehicleMovementFromClientTick()) {
            return input;
        }

        if (WaterCurrent.sumsImpulses(player)) return applySummedFluidCurrents(player, input);

        List<PredVector> transformed = new ArrayList<>(input.size());
        for (PredVector vector : input) {
            transformed.add(addFluidCurrents(player, vector));
        }
        return transformed;
    }

    /**
     * EntityFluidInteraction#applyCurrentsTo from 26.4: the impulses of every touched fluid as one sum, which grows to
     * the minimum push only for a velocity it leaves under 0.003.
     */
    private List<PredVector> applySummedFluidCurrents(CultPlayer player, List<PredVector> input) {
        Vec3 impulse = WaterCurrent.calculateImpulse(player, simulationContext, simulationContext.getStart());
        if (impulse == null || !isFinite(impulse)) return input;
        List<PredVector> transformed = new ArrayList<>(input.size());
        for (PredVector vector : input) {
            transformed.add(vector.add(FluidCurrent.pushedImpulse(vector.x, vector.z, impulse), "fluid current"));
        }
        return transformed;
    }

    private PredVector addFluidCurrents(CultPlayer player, PredVector vector) {
        PredVector current = vector;
        Vec3 water =
                WaterCurrent.calculateWaterCurrent(player, simulationContext, simulationContext.getStart(), current);
        if (water != null && isFinite(water)) {
            current = current.add(water, "water current");
        }
        Vec3 lava = WaterCurrent.calculateLavaCurrent(player, simulationContext, simulationContext.getStart(), current);
        if (lava != null && isFinite(lava)) {
            current = current.add(lava, "lava current");
        }
        return current;
    }

    private boolean isFinite(Vec3 vector) {
        return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }

    /** Camel#travel clears the horizontal deltaMovement of a grounded camel that refuses to move. */
    private List<PredVector> applyCamelRefusal(CultPlayer player, List<PredVector> input) {
        if (!(simulationContext.getVehicle() instanceof PacketEntityCamel camel)
                || !player.packetStateData.isVehicleMovementFromClientTick()) {
            return input;
        }
        DesyncStatus refuses = camel.refusesToMove(player.compensatedWorld);
        if (refuses == DesyncStatus.FALSE) return input;

        List<PredVector> refused = new ArrayList<>(input.size() * 2);
        for (PredVector vector : input) {
            if (refuses == DesyncStatus.UNKNOWN) addDistinctPredVector(refused, vector);
            for (boolean onGround : simulationContext.getLastOnGround().getStates()) {
                addDistinctPredVector(
                        refused, onGround ? vector.withXYZ(0.0D, vector.y, 0.0D, "camel refuses to move") : vector);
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
                        && !simulationContext.getWorldData().maybeInLiquid()) {
            return input;
        }

        ClientItemUseState.Snapshot use = simulationContext.getRiderInputItemUse();
        Vec3 riddenInput = getExactControlledRideableInput(player, vehicle, use.legalMultiplier());
        if (riddenInput == null) {
            return input;
        }

        List<Vec3> inputVectors = exactRideableInputVectors(player, riddenInput);
        float slow = simulationContext.getRiderInputSlow();
        for (float itemUse :
                new float[] {use.requiredMultiplier(), use.slowestMultiplier(), use.legalMultiplier() * slow}) {
            if (itemUse == use.legalMultiplier()) continue;
            riddenInput = getExactControlledRideableInput(player, vehicle, itemUse);
            for (Vec3 vector : exactRideableInputVectors(player, riddenInput)) {
                addDistinctInputVector(inputVectors, vector);
            }
        }
        if (inputVectors.isEmpty()) {
            return input;
        }

        // LocalPlayer#sendChanges sends a tick's MoveVehicle only for a root its player controls, so the root travelled
        // on this input whichever slot the client has claimed so far.
        List<PredVector> transformed = new ArrayList<>(input.size() * inputVectors.size());
        for (PredVector vector : input) {
            for (Vec3 inputVector : inputVectors) {
                addDistinctPredVector(transformed, vector.add(inputVector, RIDEABLE_INPUT_REASON));
            }
        }
        return transformed;
    }

    private boolean canUseItemControlledMovement(CultPlayer player, PacketEntity vehicle) {
        return player.compensatedEntities.vehicles.canServerPlayerVehicleBeLocalAuthoritative()
                || player.compensatedEntities.vehicles.stillControls(vehicle)
                || isVehicleControlSwitchTimingUnproven(player, vehicle);
    }

    private boolean isVehicleControlSwitchTimingUnproven(CultPlayer player, PacketEntity vehicle) {
        return (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER)
                && player.packetStateData.isVehicleMovementFromClientTick()
                && (player.compensatedEntities.vehicles.canOpenVehicleSwitchBufferForMovementPacket(vehicle)
                        || player.compensatedEntities.vehicles.isVehicleSwitchBufferActiveFor(vehicle));
    }

    private void addDistinctPredVector(List<PredVector> vectors, PredVector candidate) {
        for (PredVector existing : vectors) {
            if (existing.distanceToSqr(candidate) <= 1.0E-12D) {
                return;
            }
        }
        vectors.add(candidate);
    }

    private Vec3 getExactControlledRideableInput(CultPlayer player, PacketEntity vehicle, float itemUse) {
        if (vehicle.type == EntityTypeIds.PIG || vehicle.type == EntityTypeIds.STRIDER) {
            // Pig#getRiddenInput and Strider#getRiddenInput ignore controller selfInput and return
            // Vec3(0, 0, 1) once the saddled first passenger can control the mount.
            return new Vec3(0.0D, 0.0D, 1.0D);
        }

        if (vehicle instanceof PacketEntityHorse) {
            return getExactHorseFamilyRiddenInput(simulationContext.getHorseInputs(), itemUse);
        }

        if (vehicle instanceof PacketEntityHappyGhast happyGhast) {
            return getExactHappyGhastRiddenInput(
                    player,
                    simulationContext.getHorseInputs(),
                    itemUse,
                    player.boatData.vehicleJump,
                    player.yRot,
                    happyGhast);
        }

        if (vehicle instanceof PacketEntityNautilus) {
            return getExactNautilusRiddenInput(
                    simulationContext.getHorseInputs(), itemUse, player.yRot, player.trigHandler.roundsMth());
        }

        return null;
    }

    private List<Vec3> exactRideableInputVectors(CultPlayer player, Vec3 riddenInput) {
        List<Vec3> vectors = new ArrayList<>(6);
        if (simulationContext.getVehicle() instanceof PacketEntityHappyGhast happyGhast) {
            // HappyGhast#tickRidden turns the root 8% toward the controlling player's yaw before LivingEntity#travel.
            float travelYaw = happyGhast.getRiddenTickYaw(player.xRot);
            addDistinctInputVector(vectors, happyGhast.getTravelInputVector(player, riddenInput, travelYaw));
            return vectors;
        }

        if (simulationContext.getVehicle() instanceof PacketEntityNautilus) {
            for (boolean water : simulationContext.getWorldData().getInWater().getStates()) {
                if (water) {
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(player, false, true, false)));
                }
            }
            for (boolean lava : simulationContext.getWorldData().getInLava().getStates()) {
                if (lava) {
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(player, false, false, true)));
                }
            }
            boolean canBeNonFluid = simulationContext
                            .getWorldData()
                            .getInWater()
                            .getStates()
                            .contains(false)
                    && simulationContext.getWorldData().getInLava().getStates().contains(false);
            if (canBeNonFluid) {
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
        DesyncStatus refuses = horse instanceof PacketEntityCamel camel
                ? camel.refusesToMove(player.compensatedWorld)
                : DesyncStatus.FALSE;
        if (refuses != DesyncStatus.FALSE) addDistinctInputVector(vectors, Vec3.ZERO);
        if (refuses == DesyncStatus.TRUE) return vectors;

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
        WorldData world = simulationContext.getWorldData();
        DesyncStatus waterTravel = world.isStandsOnStartFluid() ? DesyncStatus.FALSE : world.getInWater();
        DesyncStatus lavaTravel = world.isStandsOnStartFluid() ? DesyncStatus.FALSE : world.getInLava();
        for (boolean riderSprinting : riderSprintStates) {
            for (boolean water : waterTravel.getStates()) {
                if (water) {
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(
                                            player, false, true, false, riderSprinting)));
                }
            }

            for (boolean lava : lavaTravel.getStates()) {
                if (lava) {
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(
                                            player, false, false, true, riderSprinting)));
                }
            }

            boolean canBeNonFluid = waterTravel.getStates().contains(false)
                    && lavaTravel.getStates().contains(false);
            if (canBeNonFluid) {
                // LivingEntity#travelInFluid branches on exact isInWater()/isInLava(). When Cult can
                // only narrow the mount to maybe-fluid, preserve the non-fluid travel branch too.
                for (boolean onGround :
                        simulationContext.getWorldData().getLastOnGround().getStates()) {
                    // A grounded camel's dash sets its cooldown in tickRidden before getRiddenSpeed reads it.
                    boolean dashes = onGround && horse instanceof PacketEntityCamel && horse.horseJump > 0.0F;
                    addDistinctInputVector(
                            vectors,
                            inputVectorForSpeed(
                                    player,
                                    riddenInput,
                                    simulationContext.getMoveRelativeSpeed(
                                            player, onGround, false, false, riderSprinting && !dashes)));
                }
            }
        }

        return vectors;
    }

    private Vec3 getExactHappyGhastRiddenInput(
            CultPlayer player,
            Vec3 rawInputState,
            float itemUse,
            boolean jumping,
            float controllerPitch,
            PacketEntityHappyGhast happyGhast) {
        return happyGhast.getRiddenInput(player, rawInputState, itemUse, jumping, controllerPitch);
    }

    /** AbstractNautilus reads Mth directly; a Java client's table rounds its index from 26.4. */
    static Vec3 getExactNautilusRiddenInput(
            Vec3 rawInputState, float itemUse, float controllerPitch, boolean roundedMth) {
        Vec3 modified = getExactControllerModifiedInputStatic(rawInputState, itemUse, 1.0F);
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

    private Vec3 getExactHorseFamilyRiddenInput(Vec3 rawInputState, float itemUse) {
        // KeyboardInput#tick normalizes key impulses, LocalPlayer#applyInput stores modifyInput(...)
        // into xxa/zza, and AbstractHorse#getRiddenInput maps that exact pair to ridden Vec3.
        // Before 1.21.5, LocalPlayer#serverAiStep stores the raw impulses and LivingEntity#aiStep
        // scales them by 0.98.
        Vec3 modifiedInput = simulationContext.getVersion().isOlderThan(ClientVersion.V_1_21_5)
                ? new Vec3(
                        (float) rawInputState.x * itemUse * 0.98F, 0.0D, (float) rawInputState.z * itemUse * 0.98F)
                : getExactControllerModifiedInputStatic(rawInputState, itemUse, 1.0F);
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
        float sin = player.trigHandler.clientSin(yawRadians);
        float cos = player.trigHandler.clientCos(yawRadians);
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

    private List<PredVector> applyAttackSlow(List<PredVector> input) {
        if (simulationContext.getMaxAttackSlow() == 0 && !simulationContext.isUnreportedSprintHit()
                || simulationContext.getVehicle() != null) return input; // Do nothing

        List<PredVector> output = new ArrayList<>();

        for (PredVector vector : input) {
            int most = Math.min(5, simulationContext.getMostAttackSlows(vector));
            for (int i = 0; i <= most; i++) {
                Vec3 multVector = new Vec3(1, 1, 1);
                for (int j = 0; j < i; j++) {
                    multVector = multVector.multiply(attackSlowMultiplier);
                }

                PredVector slowed = new PredVector(vector.multiply(multVector), vector, "Attack slow");
                // KeepSprint compares this with the attacks PacketPlayerAttack proves reached causeExtraKnockback.
                slowed.setAttackSlows(i);
                output.add(slowed);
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
        return applyMovementThreshold(vector, vector, version, playerEntity);
    }

    /** Zeroes the axes of {@code vector} that LivingEntity#aiStep zeroes in the deltaMovement {@code tested}. */
    private static PredVector applyMovementThreshold(
            PredVector vector, Vec3 tested, ClientVersion version, boolean playerEntity) {
        double minimumMovement = 0.003D;

        // LivingEntity#aiStep switched players from per-axis cutoffs to a
        // horizontal-length cutoff in 1.21.5. Ridden entities retain per-axis cutoffs.
        if (playerEntity && version.isNewerThanOrEquals(ClientVersion.V_1_21_5)) {
            if (tested.x * tested.x + tested.z * tested.z < minimumMovement * minimumMovement) {
                vector = vector.withXYZOrSelf(0, vector.y, vector.z, "Inertia threshold")
                        .withXYZOrSelf(0, vector.y, 0, "Inertia threshold");
            }
        } else {
            if (Math.abs(tested.x) < minimumMovement) {
                vector = vector.withXYZOrSelf(0, vector.y, vector.z, "Inertia threshold");
            }

            if (Math.abs(tested.z) < minimumMovement) {
                vector = vector.withXYZOrSelf(vector.x, vector.y, 0, "Inertia threshold");
            }
        }

        if (Math.abs(tested.y) < minimumMovement) {
            vector = vector.withXYZOrSelf(vector.x, 0, vector.z, "Inertia threshold");
        }

        return vector;
    }

    /**
     * LivingEntity#aiStep thresholds the deltaMovement that Entity#baseTick has already pushed by the fluid current.
     * The on-foot current itself stays with FluidPush, so only the threshold reads it here.
     */
    private List<PredVector> applyPushedMovementThreshold(
            CultPlayer player, List<PredVector> input, boolean abilityFlying) {
        ClientVersion version = simulationContext.getVersion();
        boolean closestSpace = glidesFromClosestSpace();
        boolean closestSpaceOnFoot = !closestSpace
                && simulationContext.getVehicle() == null
                && simulationContext.getWorldData().isMightBeInBlock();
        List<PredVector> outputs = new ArrayList<>(closestSpace ? 2 * input.size() : input.size());
        // Player#isPushedByFluid is false in flight.
        if (abilityFlying) {
            for (int i = 0; i < input.size(); i++) {
                PredVector vector = input.get(i);
                outputs.add(applyMovementThreshold(vector, version, true));
                if (closestSpace) outputs.add(applyMovementThreshold(towardsClosestSpace(vector), version, true));
            }
            return outputs;
        }

        boolean entityPushed = mayHoldEntityPush();
        boolean noCurrent = false;
        for (int i = 0; i < input.size(); i++) {
            PredVector vector = input.get(i);
            if (!mayFallUnderMovementThreshold(vector, version)) {
                outputs.add(vector);
                if (closestSpace) outputs.add(towardsClosestSpace(vector));
                continue;
            }

            // Whether any current is added depends on the start box alone, not on the starting velocity.
            PredVector pushed = noCurrent ? vector : addFluidCurrents(player, vector);
            noCurrent = pushed == vector;
            PredVector thresholded = applyMovementThreshold(vector, pushed, version, true);
            outputs.add(thresholded);
            // The push precedes the threshold: the axis it leaves alone keeps a velocity the threshold cuts without it.
            if (closestSpaceOnFoot && (thresholded.x != vector.x || thresholded.z != vector.z)) {
                PredVector escaped = applyMovementThreshold(
                        towardsClosestSpace(vector), towardsClosestSpace(pushed), version, true);
                if (escaped.x != thresholded.x && escaped.x == vector.x
                        || escaped.z != thresholded.z && escaped.z == vector.z) outputs.add(escaped);
            }
            if (entityPushed && !noCurrent) {
                PredVector unraised =
                        applyMovementThreshold(vector, addFluidCurrents(player, pushedByEntity(vector)), version, true);
                if (unraised.y != thresholded.y) outputs.add(unraised);
            }
            if (closestSpace) {
                outputs.add(applyMovementThreshold(
                        towardsClosestSpace(vector), towardsClosestSpace(pushed), version, true));
            }
        }
        return outputs;
    }

    /**
     * Whether an Entity#push may precede this tick's Entity#baseTick: that of an entity ticking before the player, or
     * one after its last travel.
     */
    private boolean mayHoldEntityPush() {
        WorldData world = simulationContext.getWorldData();
        return world.getNumPushing() > 0 || world.getLoadingLevelPushes() != null;
    }

    /**
     * {@code vector} with an Entity#push on x that takes it past the 0.003 under which Entity#baseTick raises a weak
     * current to its minimum push. EntityPush holds the push itself, so only the current reads this.
     */
    private static PredVector pushedByEntity(PredVector vector) {
        return vector.withX(vector.x + Math.copySign(0.05F, vector.x), "entity push");
    }

    /**
     * Whether LocalPlayer#moveTowardsClosestSpace moves a glider. InsideBlock holds the push of any other travel, from
     * a velocity whose unpushed axis the threshold read with the push.
     */
    private boolean glidesFromClosestSpace() {
        return simulationContext.getVehicle() == null
                && simulationContext.usesFallFlyingMovement()
                && simulationContext.getWorldData().isMightBeInBlock()
                && !simulationContext.getWorldData().mustBeInLiquid();
    }

    /**
     * The velocity LocalPlayer#moveTowardsClosestSpace leaves of {@code vector}: 0.1 on each axis it pushes.
     * LocalPlayer#aiStep runs it before LivingEntity#aiStep tests the movement threshold.
     */
    private PredVector towardsClosestSpace(PredVector vector) {
        WorldData world = simulationContext.getWorldData();
        int stepX = world.getClosestSpaceStepX();
        int stepZ = world.getClosestSpaceStepZ();
        return vector.withXYZOrSelf(
                stepX == 0 ? vector.x : 0.1 * stepX, vector.y, stepZ == 0 ? vector.z : 0.1 * stepZ, "closest space");
    }

    /** Whether a water (at most 0.014) and lava (at most 0.007) current can leave an axis under the threshold. */
    private static boolean mayFallUnderMovementThreshold(Vec3 vector, ClientVersion version) {
        double minimumMovement = 0.003D + 0.014D + 0.007D;
        boolean horizontal = version.isNewerThanOrEquals(ClientVersion.V_1_21_5)
                ? vector.x * vector.x + vector.z * vector.z < minimumMovement * minimumMovement
                : Math.abs(vector.x) < minimumMovement || Math.abs(vector.z) < minimumMovement;
        return horizontal || Math.abs(vector.y) < minimumMovement;
    }

    private List<PredVector> applyJumps(CultPlayer player, List<PredVector> velocities) {
        // LocalPlayer#applyInput sets LivingEntity#jumping from the reported keys, which include ClientInput#makeJump's
        // auto-jump; LivingEntity#aiStep's jumpFromGround needs it.
        boolean canPlayerJump = simulationContext.getWorldData().isCanJump()
                && (!reportsJumping(player, simulationContext) || player.packetStateData.knownInput.jump());
        // AbstractHorse#tickRidden and AbstractNautilus#tickRidden run the rider's jump inside travelRidden,
        // which LivingEntity#aiStep gates on isAlive().
        boolean canHorseJump = simulationContext.getVehicle() instanceof PacketEntityHorse horse
                && horse.actionAlive
                && horse.horseJump > 0.0F
                && simulationContext.getLastOnGround().determineOptimistically();
        boolean canNautilusDash = simulationContext.getVehicle() instanceof PacketEntityNautilus nautilus
                && nautilus.actionAlive
                && nautilus.pendingJumpScale > 0.0D;
        if (!canPlayerJump && !canHorseJump && !canNautilusDash) return velocities;

        if (canNautilusDash) {
            PacketEntityNautilus nautilus = (PacketEntityNautilus) simulationContext.getVehicle();
            List<PredVector> dashed = new ArrayList<>(velocities.size() * 2);
            for (PredVector velocity : velocities) {
                for (boolean inWater :
                        simulationContext.getWorldData().getInWater().getStates()) {
                    addDistinctPredVector(dashed, applyNautilusDash(player, velocity, nautilus, inWater));
                }
            }
            return dashed;
        }

        List<PredVector> outputs = new ArrayList<>(velocities);

        for (PredVector vectorData : velocities) {
            // TODO: Restrict this for not being in shallow water (above some level submerged)
            if (Riptide.pushed(simulationContext, vectorData)) continue;
            outputs.addAll(applyPossibleJumpStates(player, vectorData));
        }

        // AbstractHorse#tickRidden takes the jump in every tick it starts on the ground. A move that names the target of
        // the root's path hides the travel, so its report cannot tell whether the root jumped.
        if (canHorseJump
                && outputs.size() > velocities.size()
                && simulationContext.getLastOnGround().determinePessimistically()
                && player.compensatedEntities.vehicles.reportsHandOverTarget(
                        simulationContext.getVehicle(), simulationContext.getEnd())) {
            outputs.subList(0, velocities.size()).clear();
        }

        return outputs;
    }

    /**
     * Whether the last PLAYER_INPUT holds the jump key LivingEntity#jumping follows: LocalPlayer#applyInput copies the
     * keys only while LocalPlayer#isControlledCamera.
     */
    public static boolean reportsJumping(CultPlayer player, SimulationContext context) {
        return !player.isBedrockMovement()
                && player.packetStateData.clientMovementInputKnown
                && context.getVehicle() == null
                && player.cameraEntity.isSelf()
                && context.getVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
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
            final float f2 = simulationContext.getTrig().clientSin(xRotRadians);
            final float f3 = simulationContext.getTrig().clientCos(xRotRadians);

            input = input.withY(d1, "Horse jump");
            if (simulationContext.getHorseInputs().z > 0.0F) {
                input = input.add(
                        new Vec3(-0.4F * f2 * (float) horse.horseJump, 0.0D, 0.4F * f3 * (float) horse.horseJump),
                        "Horse horizontal jump");
            }
        }
        return input;
    }

    // TODO: fix camel dashing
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
                    simulationContext.getTrig().clientCos(simulationContext.getYRot() * ((float) Math.PI / 180F));
            final float f2 = simulationContext.getTrig().clientSin(yawRadians) * pitchCos;
            final float f3 = simulationContext.getTrig().clientCos(yawRadians) * pitchCos;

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
                // To keep shit clean, we'll just do horse jumping separately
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

                modified = vector.withY(groundJumpVelocityY(vector.y, jumpPower), JUMP_REASON);
                modified.setJump();

                if (isSprinting) {
                    for (int shitMath = 0; shitMath < 2; shitMath++) {
                        float f2 = simulationContext.getXRot() * ((float) Math.PI / 180F);
                        Vec3 jumpBonus = new Vec3(
                                -simulationContext.getTrig().clientSin(f2) * 0.2D,
                                0.0,
                                simulationContext.getTrig().clientCos(f2) * 0.2D);
                        // ensure to not change the original vector
                        outputs.add(modified.add(jumpBonus, SPRINT_JUMP_REASON));
                        // By doing this twice, we brute-force FastMath
                        simulationContext.getTrig().toggleShitMath();
                    }
                } else {
                    // no sprinting, fastmath can't fuck this up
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
        Vec3 look = getExactNautilusDashLook(player.xRot, player.yRot, player.trigHandler.roundsMth());
        float blockSpeedFactor = CultMath.lerp(
                (float) nautilus.movementEfficiency,
                BlockProperties.getEntityBlockSpeedFactor(
                        player, simulationContext.getLastTickMainSupportingBlockData(), simulationContext.getStart()),
                1.0F);
        double waterMultiplier = inWater ? 1.2F : 0.5F;
        double magnitude =
                waterMultiplier * nautilus.pendingJumpScale * nautilus.movementSpeedAttribute * blockSpeedFactor;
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
