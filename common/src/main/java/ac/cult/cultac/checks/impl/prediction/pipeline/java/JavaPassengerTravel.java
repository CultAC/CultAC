package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.ClientBlockEntityPass;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockProperties;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.ClientKeyInput;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import ac.cult.cultac.utils.nmsutil.Friction;
import ac.cult.cultac.utils.nmsutil.JavaPassengerFluids;
import ac.cult.cultac.utils.nmsutil.RootVehicleInterpolationCollision;
import java.util.ArrayList;
import java.util.List;

/** The passenger's ordinary travel between Entity#rideTick's zeroing and Entity#positionRider. */
public final class JavaPassengerTravel {
    private JavaPassengerTravel() {}

    public record Result(JavaPassState state, int jumpDelay) {}

    public static Result tick(
            CultPlayer player, SimulationContext context, JavaPassState prior, int jumpDelay,
            SimpleCollisionBox vehicleBox, Vec3 movementInput, boolean jumping) {
        var self = player.compensatedEntities.getSelf();
        Vec3 start = context.getStart();
        // Entity#baseTick runs before LocalPlayer#aiStep's flight toggle.
        var fluids = JavaPassengerFluids.sample(player, context.getFromActualPose(), start, Vec3.ZERO,
                vehicleBox, start.y + context.getPose().eyeHeight * context.getScale(),
                !FlightToggle.flyingBeforeAiStep(player));
        boolean water = fluids.water(), lava = fluids.lava();
        var keys = player.packetStateData.knownInput;
        // CheckManagerListener already reconciled aiStep's local flag. A passive passenger can stop
        // without sendIsSprintingIfNeeded, so never overwrite the independent sprint announcement here.
        boolean jump = jumping && self.actionAlive && !player.isInBed;
        Vec3 velocity = fluids.velocity();
        // From 26.3 LocalPlayer#aiStep runs moveTowardsClosestSpace only for a player that rides nothing.
        if (context.getVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && context.getVersion().isOlderThan(ClientVersion.V_26_3))
            velocity = JavaBlockPushOut.pushes(player, context).apply(velocity);
        if (water && keys.shift() && !player.isFlying) velocity = velocity.add(0, -0.04F, 0);
        if (player.isFlying && player.cameraEntity.isSelf()) {
            int up = (keys.jump() ? 1 : 0) - (keys.shift() ? 1 : 0);
            if (up != 0) velocity = velocity.add(0, up * player.flySpeed * 3.0F, 0);
        }
        velocity = VelocityTransformer.applyMovementThreshold(new PredVector(velocity), context.getVersion(), true);
        boolean ground = context.getVersion().isOlderThan(ClientVersion.V_1_21_4) && prior.onGround();
        jumpDelay = Math.max(0, jumpDelay - 1);
        if (!jump || player.isFlying) jumpDelay = 0;
        else {
            double height = lava ? fluids.lavaHeight() : fluids.waterHeight();
            double threshold = context.getPose().eyeHeight * context.getScale() < .4D ? 0 : .4D;
            boolean wet = water && height > 0;
            // From 26.4 EntityFluidInteraction#getFluidsToJumpIn: any touched fluid deeper than the threshold, which
            // only an entity on the ground has; LivingEntity#jumpFromGround then needs the ground.
            boolean summed = context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_4);
            double depth = ground ? threshold : 0;
            if (summed
                    ? water && fluids.waterHeight() > depth || lava && fluids.lavaHeight() > depth
                    : wet && !(ground && height <= threshold) || lava && !(ground && height <= threshold)) {
                velocity = velocity.add(0, .04F, 0);
            } else if ((ground || !summed && wet && height <= threshold) && jumpDelay == 0) {
                float power = (float) self.jumpStrength * jumpFactor(player, prior, start)
                        + (effect(self, MovementEffect.JUMP_BOOST) == null
                                ? 0 : .1F * (effect(self, MovementEffect.JUMP_BOOST) + 1));
                if (power > 1.0E-5F) {
                    velocity = new Vec3(velocity.x, Math.max(power, velocity.y), velocity.z);
                    if (player.sprintState.flag()) {
                        float yaw = context.getXRot() * ((float) Math.PI / 180F);
                        velocity = velocity.add(-player.trigHandler.sin(yaw) * .2F, 0, player.trigHandler.cos(yaw) * .2F);
                    }
                }
                jumpDelay = 10;
            }
        }
        boolean fluidTravel = (water || lava) && !player.isFlying;
        float friction = ground ? BlockProperties.getFriction(player, prior.support(), start) : 1.0F;
        if (context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_2) && ground)
            friction = Friction.computeModifiedFriction(friction, (float) self.frictionModifier);
        float speed = inputSpeed(player, self, fluidTravel && water, fluidTravel && !water, ground, friction);
        velocity = velocity.add(ClientKeyInput.inputVector(context, movementInput, speed));
        boolean climbing = !fluidTravel && onClimbable(player, start);
        if (climbing) {
            double y = Math.max(velocity.y, -.15F);
            int block = player.compensatedWorld.getBlockStateIdAt(BlockPos.containing(start.x, start.y, start.z));
            if (y < 0 && keys.shift() && !BlockIds.is(block, BlockIds.SCAFFOLDING)) y = 0;
            velocity = new Vec3(Math.clamp(velocity.x, -.15F, .15F), y, Math.clamp(velocity.z, -.15F, .15F));
        }
        double distance = climbing || effect(self, MovementEffect.SLOW_FALLING) != null
                        || effect(self, MovementEffect.LEVITATION) != null
                ? 0 : prior.fallDistance();
        var before = new JavaPassState(start, velocity, ground, prior.support(), prior.stuckSpeed(), distance,
                prior.pistonDeltas(), false, water, lava, fluids.eye(), false);
        var env = new JavaBlockEntityMove.Environment(player, context, context.getPose(), context.getScale(),
                keys.shift(), start, player.compensatedWorld.clientGameTime(), null, context.getMovementPatch());
        double gravity = gravity(self, velocity.y);
        var moved = JavaBlockEntityMove.move(env, before, JavaBlockEntityMove.Mover.SELF, velocity);
        JavaPassState state = moved.state();
        Vec3 movement = state.velocity();
        boolean horizontal = Math.abs(moved.delta().x - moved.movement().x) >= 1.0E-5F
                || Math.abs(moved.delta().z - moved.movement().z) >= 1.0E-5F;
        boolean endClimbable = onClimbable(player, state.position());
        if ((fluidTravel && water && horizontal && endClimbable)
                || (!fluidTravel && (horizontal || jump)
                        && (endClimbable || JavaInsideBlockEffects.canClimbPowderSnow(player, context, state.position()))))
            movement = new Vec3(movement.x, .2D, movement.z);
        if (fluidTravel) {
            boolean falling = velocity.y <= 0;
            // LivingEntity#checkFallDamage refreshes the heights inside the travel's Entity#move from 26.1 to 26.3.
            boolean shallow = (context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_1)
                            && context.getVersion().isOlderThan(ClientVersion.V_26_4)
                            && !water
                    ? JavaPassengerFluids.sample(player, env.box(state.position()), state.position(),
                            Vec3.ZERO, vehicleBox).lavaHeight()
                    : fluids.lavaHeight())
                    <= (context.getPose().eyeHeight * context.getScale() < .4D ? 0 : .4D);
            if (water) {
                float efficiency = (float) self.waterMovementEfficiency * (ground ? 1 : .5F);
                float drag = player.sprintState.flag() ? .9F : .8F;
                if (efficiency > 0) drag += (.54600006F - drag) * efficiency;
                if (effect(self, MovementEffect.DOLPHINS_GRACE) != null) drag = .96F;
                movement = movement.multiply(drag, .8F, drag);
                if (!player.sprintState.flag() && gravity != 0) movement = Friction.applyFluidGravity(gravity, falling, movement);
            } else {
                movement = shallow ? movement.multiply(.5D, .8F, .5D) : movement.scale(.5D);
                if (shallow && !player.sprintState.flag() && gravity != 0)
                    movement = Friction.applyFluidGravity(gravity, falling, movement);
                if (gravity != 0) movement = movement.add(0, -gravity / 4, 0);
            }
            // From 26.4 LivingEntity#jumpOutOfFluid hops only a jumping, swimming or ridden entity: a passenger jumps.
            if (horizontal
                    && (jump || context.getVersion().isOlderThan(ClientVersion.V_26_4))
                    && free(player, env, state, movement, start.y)) movement = new Vec3(movement.x, .3F, movement.z);
            // A passenger can itself carry a passenger; floatInLiquidWhileRidden reads that entity's own tag/depth.
            if (context.getVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                    && !self.passengers.isEmpty()
                    && (water || context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_3))
                    && ClientFluidQueries.clientTags(player)
                            .entities()
                            .getOrDefault("minecraft:can_float_while_ridden", List.of())
                            .contains("minecraft:player")
                    && (context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                                    ? fluids.floatableHeight()
                                    : fluids.waterHeight())
                            > (context.getPose().eyeHeight * context.getScale() < .4D ? 0 : .4D))
                movement = movement.add(0, .04F, 0);
        } else {
            // travelInAir reads effective gravity from stored deltaMovement, before the climb return's 0.2 boost.
            double y = effect(self, MovementEffect.LEVITATION) != null
                    ? movement.y + (.05D * (effect(self, MovementEffect.LEVITATION) + 1) - movement.y) * .2D
                    : movement.y - gravity(self, state.velocity().y);
            float airDrag = context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_2)
                    ? Friction.computeModifiedFriction(.91F, (float) self.airDragModifier) : .91F;
            float verticalDrag = context.getVersion().isNewerThanOrEquals(ClientVersion.V_26_2)
                    ? Friction.computeModifiedFriction(.98F, (float) self.airDragModifier) : .98F;
            movement = new Vec3(movement.x * (friction * airDrag), y * verticalDrag, movement.z * (friction * airDrag));
        }
        state = JavaBlockEntityMove.applyTravelEffects(env, state.withVelocity(movement), start,
                moved.recordedMovement() ? moved.delta() : null);
        // LivingEntity#rideTick resets fall distance AFTER effects and positionRider.
        return new Result(new JavaPassState(state.position(), state.velocity(), state.onGround(), state.support(),
                state.stuckSpeed(), 0, state.pistonDeltas(), state.powderContact(), state.inWater(), state.inLava(),
                state.playerEyeFluidContact(), state.sweptWater()), jumpDelay);
    }

    /**
     * A passenger state and its Entity#movementThisTick: from 1.21.5 each SHULKER or SHULKER_BOX Entity#move records its
     * movement until the next LivingEntity#aiStep's Entity#applyEffectsFromBlocks replays and clears them.
     */
    public record Pass(JavaPassState state, List<JavaInsideBlockEffects.RecordedMove> recorded) {
        public Pass {
            recorded = List.copyOf(recorded);
        }
    }

    /**
     * Shulker entity moves before this passenger's tick; rideTick subsequently zeroes their velocity. The travel's
     * Entity#applyEffectsFromBlocks replays the movements they record after {@code recorded}.
     */
    public static Pass beforeTick(
            CultPlayer player, SimulationContext context, JavaPassState state,
            List<JavaInsideBlockEffects.RecordedMove> recorded) {
        var moves = player.compensatedEntities.shulkerPeekMoves(true);
        if (moves.isEmpty()) return new Pass(state, recorded(context, recorded));
        var result = JavaBlockEntityPass.run(
                player,
                context,
                new ClientBlockEntityPass(
                        moves.stream().map(m -> (ClientBlockEntityPass.Mover) m).toList(),
                        player.compensatedWorld.endedTickGameTime()),
                state,
                context.getPose(),
                player.packetStateData.knownInput.shift(),
                state.position());
        return new Pass(result.state(), recorded(context, result.recorded().after(recorded)));
    }

    /**
     * positionRider replaces only position; later entity/block-entity moves retain their complete result. The travel
     * consumed every recorded movement, so the moves after it start the next ride tick's.
     */
    public static List<Pass> afterTick(
            CultPlayer player, SimulationContext context, JavaPassState state, Vec3 seat, Pose pose, Vec3 tickStart) {
        state = new JavaPassState(seat, state.velocity(), state.onGround(), state.support(), state.stuckSpeed(),
                0, state.pistonDeltas(), state.powderContact(), state.inWater(), state.inLava(),
                state.playerEyeFluidContact(), state.sweptWater());
        // Remote LivingEntity pushes and Shulker peek moves interleave in ClientLevel's entity-tick order.
        var peeks = player.compensatedEntities.shulkerPeekMoves(false);
        List<Pass> states = List.of(new Pass(state, List.of()));
        long after = player.compensatedEntities.clientTickOrder(player.compensatedEntities.getSelf());
        for (var peek : peeks) {
            states = applyLateVelocities(player, context, states, pose, after, peek.tickOrder());
            states = applyPass(
                    player,
                    context,
                    states,
                    new ClientBlockEntityPass(List.of(peek), player.compensatedWorld.endedTickGameTime()),
                    pose,
                    tickStart);
            after = peek.tickOrder();
        }
        states = applyLateVelocities(player, context, states, pose, after, Long.MAX_VALUE);
        var pass = player.compensatedWorld.lastBlockEntityPass();
        if (pass.isEmpty()) return states;
        return applyPass(player, context, states, pass, pose, tickStart);
    }

    /** Where {@code pass} leaves a passenger that Entity#positionRider put on {@code seat}. */
    public static List<Vec3> afterPass(
            CultPlayer player, SimulationContext context, JavaPassState state, Vec3 seat, Pose pose,
            ClientBlockEntityPass pass) {
        var seated = new Pass(state.withPosition(seat).withVelocity(Vec3.ZERO), List.of());
        var positions = new ArrayList<Vec3>();
        for (var moved : applyPass(player, context, List.of(seated), pass, pose, seat)) {
            Vec3 position = moved.state().position();
            if (!positions.contains(position)) positions.add(position);
        }
        return positions;
    }

    private static List<Pass> applyLateVelocities(
            CultPlayer player, SimulationContext context, List<Pass> states, Pose pose, long after, long through) {
        var result = new ArrayList<Pass>();
        for (var pass : states) {
            var pushed = pass.state();
            for (var tick : JavaEntityVelocityTicks.passengerTicks(player, context, pushed.position(), pose)) {
                if (tick.order() <= after || tick.order() > through) continue;
                pushed = pushed.withVelocity(pushed.velocity().add(tick.impulse()));
            }
            var next = new Pass(pushed, pass.recorded());
            if (!result.contains(next)) result.add(next);
        }
        return result;
    }

    private static List<Pass> applyPass(
            CultPlayer player,
            SimulationContext context,
            List<Pass> states,
            ClientBlockEntityPass pass,
            Pose pose,
            Vec3 tickStart) {
        var next = new ArrayList<Pass>();
        for (var current : states) {
            var result = JavaBlockEntityPass.run(player, context, pass, current.state(), pose,
                    player.packetStateData.knownInput.shift(), tickStart);
            var moved = new Pass(result.state(), recorded(context, result.recorded().after(current.recorded())));
            if (!next.contains(moved)) next.add(moved);
        }
        return next;
    }

    /** Entity#move records movements only from 1.21.5; older applyEffectsFromBlocks sweeps oldPosition -> position. */
    private static List<JavaInsideBlockEffects.RecordedMove> recorded(
            SimulationContext context, List<JavaInsideBlockEffects.RecordedMove> recorded) {
        return context.getVersion().isOlderThan(ClientVersion.V_1_21_5) ? List.of() : recorded;
    }

    private static float inputSpeed(
            CultPlayer player, PacketEntity self, boolean water, boolean lava, boolean ground, float friction) {
        float livingSpeed = (float)
                player.compensatedEntities.getPossiblePlayerMovementSpeeds(false, ClientSprintState.Outcome.PRIOR)[0];
        if (water) {
            float efficiency = (float) self.waterMovementEfficiency * (ground ? 1 : .5F);
            return efficiency > 0 ? .02F + (livingSpeed - .02F) * efficiency : .02F;
        }
        if (lava) return .02F;
        if (ground) return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_2) && friction <= .6F
                ? livingSpeed : livingSpeed * (.21600002F / (friction * friction * friction));
        return player.sprintState.flag() ? .025999999F : .02F;
    }

    private static boolean free(
            CultPlayer player, JavaBlockEntityMove.Environment env, JavaPassState state, Vec3 velocity, double oldY) {
        Vec3 offset = new Vec3(velocity.x, velocity.y + .6F - state.position().y + oldY, velocity.z);
        SimpleCollisionBox box = env.box(state.position()).offset(offset);
        if (!Collisions.isEmpty(player, box, state.position().y)
                || ClientFluidQueries.containsAnyLiquid(player.compensatedWorld, env.context().getVersion(), box))
            return false;
        for (var collider : RootVehicleInterpolationCollision.entityCollisionBoxes(player, env.actor(), state.position(), box))
            if (box.isIntersected(collider)) return false;
        return true;
    }

    /** Player#onClimbable: never while Abilities#flying. */
    private static boolean onClimbable(CultPlayer player, Vec3 position) {
        return !player.isFlying && Collisions.onClimbable(player, position.x, position.y, position.z);
    }

    /** Entity#getBlockJumpFactor: the feet block, then getBlockPosBelowThatAffectsMyMovement 0.500001 below. */
    private static float jumpFactor(CultPlayer player, JavaPassState state, Vec3 start) {
        return BlockProperties.onHoneyBlock(player, state.support(), start) ? .5F : 1;
    }

    private static Integer effect(PacketEntity actor, MovementEffect effect) {
        return actor.potionsMap == null ? null : actor.potionsMap.get(effect);
    }

    private static double gravity(PacketEntity actor, double y) {
        if (!actor.hasGravity) return 0;
        return y <= 0 && effect(actor, MovementEffect.SLOW_FALLING) != null ? Math.min(actor.gravity, .01D) : actor.gravity;
    }
}
