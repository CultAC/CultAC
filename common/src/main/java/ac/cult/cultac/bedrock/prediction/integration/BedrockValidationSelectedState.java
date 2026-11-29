package ac.cult.cultac.bedrock.prediction.integration;

import ac.cult.cultac.bedrock.prediction.api.BedrockMovementResult;
import ac.cult.cultac.bedrock.prediction.geometry.Vec3d;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;

final class BedrockValidationSelectedState {
    private BedrockValidationSelectedState() {}

    static BedrockMovementState candidateBase(
            BedrockMovementResult movementResult, BedrockValidationSelection selection) {
        Vec3d position = selection.validationSelectedPosition();
        return movementResult
                .predictedState()
                .withExternalDisplacement(selection.externalDisplacement())
                .withObservedPosition(position, displacementSquared(selection, position));
    }

    static double displacementSquared(BedrockValidationSelection selection, Vec3d position) {
        Vec3d previousPosition = selection.previousPosition();
        double dx = position.x() - previousPosition.x();
        double dy = position.y() - previousPosition.y();
        double dz = position.z() - previousPosition.z();
        return dx * dx + dy * dy + dz * dz;
    }
}
