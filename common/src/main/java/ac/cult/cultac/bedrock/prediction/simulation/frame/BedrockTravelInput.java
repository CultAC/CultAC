package ac.cult.cultac.bedrock.prediction.simulation.frame;

import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputIntent;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.prediction.world.BedrockWorldSnapshot;
import java.util.Objects;

public record BedrockTravelInput(
        BedrockMovementState previousState,
        BedrockInputFrame inputFrame,
        BedrockInputIntent inputIntent,
        BedrockWorldSnapshot worldSnapshot,
        ScaffoldingVerticalBranch scaffoldingVerticalBranch,
        Vec3d startingVelocity,
        BedrockTravelOptions options,
        Vec3d control,
        boolean glideBoost) {
    public BedrockTravelInput(
            BedrockMovementState previousState,
            BedrockInputFrame inputFrame,
            BedrockInputIntent inputIntent,
            BedrockWorldSnapshot worldSnapshot,
            ScaffoldingVerticalBranch scaffoldingVerticalBranch,
            Vec3d startingVelocity,
            BedrockTravelOptions options,
            Vec3d control) {
        this(
                previousState,
                inputFrame,
                inputIntent,
                worldSnapshot,
                scaffoldingVerticalBranch,
                startingVelocity,
                options,
                control,
                false);
    }

    public BedrockTravelInput(
            BedrockMovementState previousState,
            BedrockInputFrame inputFrame,
            BedrockInputIntent inputIntent,
            BedrockWorldSnapshot worldSnapshot,
            ScaffoldingVerticalBranch scaffoldingVerticalBranch,
            Vec3d startingVelocity,
            BedrockTravelOptions options) {
        this(
                previousState,
                inputFrame,
                inputIntent,
                worldSnapshot,
                scaffoldingVerticalBranch,
                startingVelocity,
                options,
                null);
    }

    public BedrockTravelInput {
        previousState = Objects.requireNonNull(previousState, "previousState");
        inputFrame = Objects.requireNonNull(inputFrame, "inputFrame");
        inputIntent = Objects.requireNonNull(inputIntent, "inputIntent");
        worldSnapshot = Objects.requireNonNull(worldSnapshot, "worldSnapshot");
        scaffoldingVerticalBranch = Objects.requireNonNull(scaffoldingVerticalBranch, "scaffoldingVerticalBranch");
        startingVelocity = Objects.requireNonNull(startingVelocity, "startingVelocity");
        options = Objects.requireNonNull(options, "options");
    }

    public enum ScaffoldingVerticalBranch {
        SOURCE,
        DESCEND,
        /** The descent of a held jump that launches from another block the box stands on. */
        DESCEND_JUMPING
    }
}
