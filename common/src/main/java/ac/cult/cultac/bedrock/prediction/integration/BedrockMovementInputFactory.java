package ac.cult.cultac.bedrock.prediction.integration;

import ac.cult.cultac.bedrock.player.BedrockClientChunks;
import ac.cult.cultac.bedrock.prediction.geometry.BedrockCollisionOverrideCatalog;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputIntent;
import ac.cult.cultac.bedrock.prediction.input.BedrockTickInput;
import ac.cult.cultac.bedrock.prediction.integration.BedrockWorldSnapshotBuilder.BlockSample;
import ac.cult.cultac.bedrock.prediction.simulation.BedrockSimulation;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockHorseMovement;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockMobJumpComponentState;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockSnapshotResolver;
import ac.cult.cultac.bedrock.prediction.state.BedrockBoatState;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BedrockWorldSnapshot;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.BedrockClientBlockShapeMappings;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import java.util.Objects;
import org.cloudburstmc.protocol.bedrock.data.InputInteractionModel;
import org.cloudburstmc.protocol.bedrock.data.InputMode;

final class BedrockMovementInputFactory {
    private final BedrockTickInputBuilder tickInputs;
    private final BedrockWorldSnapshotBuilder worldSnapshots;

    BedrockMovementInputFactory() {
        this.tickInputs = new BedrockTickInputBuilder();
        this.worldSnapshots = new BedrockWorldSnapshotBuilder();
    }

    Input create(CultPlayer player, SimulationContext context) {
        return create(player, context, null, null);
    }

    Input create(CultPlayer player, SimulationContext context, BedrockCollisionSampleRegion required) {
        return create(player, context, required, null);
    }

    /** @param sampled the block sample of another input of the same tick */
    Input create(CultPlayer player, SimulationContext context, BlockSample sampled) {
        return create(player, context, null, sampled);
    }

    /**
     * @param required the region the block collision sample must cover, or null for the region a move at the
     *     velocity carried into the tick stays in
     * @param sampled the block sample to build on, or null to take one
     */
    private Input create(
            CultPlayer player, SimulationContext context, BedrockCollisionSampleRegion required, BlockSample sampled) {
        BedrockAuthInputFrame frame = trustedFrame(player, context);
        if (frame == null) {
            return null;
        }
        BedrockMovementState profilePreviousState = BedrockProfileState.previousState(context);
        boolean actorGliding = profilePreviousState != null
                ? profilePreviousState.gliding()
                : player.bedrockState.getClientPoseState(frame).gliding();
        BedrockPlayerContext playerContext = BedrockPlayerContext.from(player, context, frame, actorGliding);
        BlockSample blockSample = sampled != null
                ? sampled
                : worldSnapshots.sampleBlocks(
                        player,
                        context,
                        geometryCatalog(),
                        frame,
                        playerContext,
                        required == null ? worldSnapshots.carriedMoveRegion(context, playerContext) : required);
        BedrockWorldSnapshot worldSnapshot = worldSnapshots.create(player, context, frame, playerContext, blockSample);
        BedrockTickInput tickInput = context.getVehicle() instanceof PacketEntityHorse horse
                ? tickInputs.createHorse(player, frame, profilePreviousState, horse)
                : context.getVehicle() != null && context.getVehicle().isBoat()
                        ? tickInputs.createBoat(player, frame, profilePreviousState, context.getVehicle())
                        : tickInputs.create(player, frame, playerContext);
        BedrockMobJumpComponentState mobJumpComponent = BedrockProfileState.mobJumpComponent(context);
        BedrockMovementState previousState = BedrockInitialStateFactory.resolve(
                context, tickInput.inputFrame(), worldSnapshot.movementContext(), frame, profilePreviousState);
        if (profilePreviousState == null) {
            previousState = previousState
                    .withAcknowledgedPose(null, null, playerContext.pose().spinning())
                    .withGliding(playerContext.actorGliding())
                    .withSprinting(!previousState.isVehicle() && player.bedrockState.acknowledgedSprinting);
        }
        if (previousState.isHorse()) {
            var horse = previousState.horse().actor();
            previousState = previousState.withHorse(previousState
                    .horse()
                    .forFrame(horse.horseFlagsRevision, horse.isRearing, player.bedrockState.horseJumpRelease(frame)));
        } else if (previousState.isBoat()) {
            var boat = previousState
                    .boat()
                    .withProperties(previousState.boat().actor().bedrockBoat, paddleInput(player, frame));
            // The link that seats the rider sets the boat's angular velocity before the tick.
            if (player.bedrockState.seatsRider(frame.getClientTick()))
                boat = boat.withAngularVelocity(player.bedrockState.seatedVehicleAngularVelocity());
            previousState = previousState
                    .withBoat(boat)
                    .withPlayerDimensions(
                            previousState.boat().actor().bedrockBoat.dimensions(), true);
        } else if (player.bedrockState != null) {
            previousState = player.bedrockState.applyConfirmedBoundingBoxSize(
                    previousState, tickInput.inputFrame(), context.getScale());
        }
        worldSnapshot = BedrockSnapshotResolver.forState(worldSnapshot, previousState, tickInput.inputFrame());
        // The loading screen holds the player's own actor; a vehicle it controls travels on. The column under the
        // actor's position, when the client's chunk view holds nothing in it, holds it either, except on the tick that
        // handles a teleport, the actor's own or its seated rider's. A tick the chunk view holds still takes a pending
        // teleport: the next tick moves normally. While the client may or may not have committed the column, the tick
        // is the move here and the hold in its held variant.
        boolean loading = player.bedrockState.loadingScreen.active() && !previousState.isVehicle();
        var position = previousState.physicalFeetPosition();
        var chunkHold = loading || context.handlesBedrockTeleport()
                ? BedrockClientChunks.Hold.FREE
                : player.bedrockState.clientChunks.hold(
                        previousState.coordinateFrame(), position.x(), position.z(), frame.getClientTick());
        boolean heldByChunkView = chunkHold == BedrockClientChunks.Hold.HELD;
        boolean actorMovementTick = !loading && !heldByChunkView;
        // The boost the tick samples does not depend on whether it moves; only a move spends a tick of it, which a
        // tick the chunk view may hold spends when its move is the one taken.
        player.bedrockState.movementEffects.glideBoost(
                frame, actorMovementTick && chunkHold != BedrockClientChunks.Hold.EITHER);
        return new Input(
                frame,
                previousState,
                tickInput,
                tickInput.inputFrame().intent(),
                worldSnapshot,
                previousState.isHorse()
                        ? BedrockHorseMovement.maxUpStep(previousState, worldSnapshot.movementContext())
                        : previousState.isBoat() ? boatStep(previousState) : BedrockSimulation.DEFAULT_MAX_AUTO_STEP,
                mobJumpComponent,
                actorMovementTick,
                heldByChunkView,
                chunkHold == BedrockClientChunks.Hold.EITHER,
                blockSample);
    }

    private static BedrockBoatState.PaddleInput paddleInput(CultPlayer player, BedrockAuthInputFrame frame) {
        // The rider's input reaches the boat from the tick after the one that seats it.
        if (player.bedrockState.seatsRider(frame.getClientTick())) return BedrockBoatState.PaddleInput.NONE;
        return frame.getInputMode() != InputMode.TOUCH.ordinal()
                        || frame.getInteractionModel() != InputInteractionModel.CLASSIC.ordinal()
                ? BedrockBoatState.PaddleInput.ANALOG
                : BedrockBoatState.PaddleInput.DIGITAL;
    }

    private static double boatStep(BedrockMovementState state) {
        Double step = state.boat().actor().stepHeightAttribute;
        return step == null ? 0 : Math.max(0, step);
    }

    private static BedrockAuthInputFrame trustedFrame(CultPlayer player, SimulationContext context) {
        if (player.bedrockState == null) {
            return null;
        }
        if (context == null) {
            return null;
        }
        BedrockAuthInputFrame frame = context.getBedrockInput();
        if (frame == null || !frame.hasMinimumStrictData()) {
            return null;
        }
        return frame;
    }

    public record Input(
            BedrockAuthInputFrame authFrame,
            BedrockMovementState previousState,
            BedrockTickInput tickInput,
            BedrockInputIntent inputIntent,
            BedrockWorldSnapshot worldSnapshot,
            double maxUpStep,
            BedrockMobJumpComponentState mobJumpComponent,
            boolean actorMovementTick,
            // The chunk view holds the actor: the tick still takes a pending teleport.
            boolean heldByChunkView,
            // The client may or may not have committed the column under the actor: the tick is the move or the hold.
            boolean chunkHoldUnproven,
            // Null when the world snapshot was not sampled from a region of the player's world.
            BlockSample blockSample) {
        public Input(
                BedrockAuthInputFrame authFrame,
                BedrockMovementState previousState,
                BedrockTickInput tickInput,
                BedrockInputIntent inputIntent,
                BedrockWorldSnapshot worldSnapshot,
                double maxUpStep,
                BedrockMobJumpComponentState mobJumpComponent) {
            this(
                    authFrame,
                    previousState,
                    tickInput,
                    inputIntent,
                    worldSnapshot,
                    maxUpStep,
                    mobJumpComponent,
                    true,
                    false,
                    false,
                    null);
        }

        public Input(
                BedrockAuthInputFrame authFrame,
                BedrockMovementState previousState,
                BedrockTickInput tickInput,
                BedrockWorldSnapshot worldSnapshot) {
            this(
                    authFrame,
                    previousState,
                    tickInput,
                    tickInput.inputFrame().intent(),
                    worldSnapshot,
                    BedrockSimulation.DEFAULT_MAX_AUTO_STEP,
                    BedrockMobJumpComponentState.DEFAULT,
                    true,
                    false,
                    false,
                    null);
        }

        public Input {
            Objects.requireNonNull(authFrame, "authFrame");
            Objects.requireNonNull(previousState, "previousState");
            Objects.requireNonNull(tickInput, "tickInput");
            inputIntent = inputIntent == null ? tickInput.inputFrame().intent() : inputIntent;
            Objects.requireNonNull(worldSnapshot, "worldSnapshot");
            Objects.requireNonNull(mobJumpComponent, "mobJumpComponent");
            if (!Double.isFinite(maxUpStep) || maxUpStep < 0.0D) {
                maxUpStep = 0.0D;
            }
        }

        public BedrockInputFrame inputFrame() {
            return tickInput.inputFrame();
        }

        public BedrockMovementContext movementContext() {
            return worldSnapshot.movementContext();
        }

        public Input withPreviousState(
                BedrockMovementState previousState, BedrockMobJumpComponentState mobJumpComponent) {
            if (previousState.isHorse()) {
                var snapshot = this.previousState.horse();
                previousState = previousState.withHorse(previousState
                        .horse()
                        .forFrame(snapshot.metadataRevision(), snapshot.standing(), snapshot.release()));
            }
            if (previousState.isBoat()) {
                var frameBoat = this.previousState.boat();
                var boat = previousState.boat().withProperties(frameBoat.properties(), frameBoat.paddleInput());
                // A tick whose rider's input does not reach the boat is the one a link seats it on, and every
                // candidate starts it with the angular velocity of that link.
                if (frameBoat.paddleInput() == BedrockBoatState.PaddleInput.NONE)
                    boat = boat.withAngularVelocity(frameBoat.angularVelocity());
                previousState = previousState
                        .withBoat(boat)
                        .withPlayerDimensions(frameBoat.properties().dimensions(), true);
            }
            if (Objects.equals(this.previousState, previousState)) {
                if (Objects.equals(this.mobJumpComponent, mobJumpComponent)) {
                    return this;
                }
            }
            return new Input(
                    authFrame,
                    previousState,
                    tickInput,
                    inputIntent,
                    BedrockSnapshotResolver.forState(worldSnapshot, previousState, tickInput.inputFrame()),
                    previousState.isHorse()
                            ? BedrockHorseMovement.maxUpStep(previousState, movementContext())
                            : maxUpStep,
                    mobJumpComponent,
                    actorMovementTick,
                    heldByChunkView,
                    chunkHoldUnproven,
                    blockSample);
        }

        /** The tick with its riptide spin rebounding off {@code hits} mobs. */
        public Input withSpinHits(int hits) {
            if (movementContext().spinHits() == hits) return this;
            return new Input(
                    authFrame,
                    previousState,
                    tickInput,
                    inputIntent,
                    worldSnapshot.withMovementContext(movementContext().withSpinHits(hits)),
                    maxUpStep,
                    mobJumpComponent,
                    actorMovementTick,
                    heldByChunkView,
                    chunkHoldUnproven,
                    blockSample);
        }

        /** The tick as the hold of a chunk view that may not have committed the column under the actor yet. */
        public Input heldByUncommittedChunk() {
            return new Input(
                    authFrame,
                    previousState,
                    tickInput,
                    inputIntent,
                    worldSnapshot,
                    maxUpStep,
                    mobJumpComponent,
                    false,
                    true,
                    true,
                    blockSample);
        }
    }

    private BedrockCollisionOverrideCatalog geometryCatalog() {
        return BedrockClientBlockShapeMappings.catalog();
    }
}
