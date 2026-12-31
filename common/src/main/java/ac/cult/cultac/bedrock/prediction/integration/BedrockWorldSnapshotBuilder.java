package ac.cult.cultac.bedrock.prediction.integration;

import ac.cult.cultac.bedrock.prediction.geometry.BedrockCollisionOverrideCatalog;
import ac.cult.cultac.bedrock.prediction.geometry.WorldCollisionBox;
import ac.cult.cultac.bedrock.prediction.model.AttributeState;
import ac.cult.cultac.bedrock.prediction.model.BedrockEffectState;
import ac.cult.cultac.bedrock.prediction.model.BlockMovementSlowdownState;
import ac.cult.cultac.bedrock.prediction.model.EquipmentState;
import ac.cult.cultac.bedrock.prediction.model.Medium;
import ac.cult.cultac.bedrock.prediction.model.MovementModifierState;
import ac.cult.cultac.bedrock.prediction.model.PlayerDimensionsState;
import ac.cult.cultac.bedrock.prediction.world.BedrockClimbableContact;
import ac.cult.cultac.bedrock.prediction.world.BedrockMovementContext;
import ac.cult.cultac.bedrock.prediction.world.BedrockWorldSnapshot;
import ac.cult.cultac.bedrock.prediction.world.BlockCollisionWorld;
import ac.cult.cultac.bedrock.prediction.world.FluidState;
import ac.cult.cultac.bedrock.prediction.world.HoneySlideState;
import ac.cult.cultac.bedrock.prediction.world.PlacedBlockCollision;
import ac.cult.cultac.bedrock.prediction.world.PowderSnowContactState;
import ac.cult.cultac.bedrock.prediction.world.StandingSurfaceState;
import ac.cult.cultac.bedrock.prediction.world.WorldContactState;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class BedrockWorldSnapshotBuilder {
    private final BedrockBlockCollisionWorldSampler blockWorld = new BedrockBlockCollisionWorldSampler();
    private final BedrockEntityContactFactory entityContacts = new BedrockEntityContactFactory();

    BlockSample sampleBlocks(
            CultPlayer player,
            SimulationContext context,
            BedrockCollisionOverrideCatalog geometry,
            BedrockAuthInputFrame frame,
            BedrockPlayerContext playerContext,
            BedrockCollisionSampleRegion region) {
        return new BlockSample(
                region,
                blockWorld
                        .sample(player, context, geometry, frame, playerContext, region)
                        .world());
    }

    BedrockWorldSnapshot create(
            CultPlayer player,
            SimulationContext context,
            BedrockAuthInputFrame frame,
            BedrockPlayerContext playerContext,
            BlockSample blocks) {
        BlockCollisionWorld collisionWorld = withHardCollidingEntities(
                        blocks.world(), context.getHardCollidingEntityCollisionsForMovementTick())
                .withCoordinateFrame(frame.getCoordinateFrame());
        BedrockMovementContext movementContext = movementContext(collisionWorld, playerContext, player, context);
        return new BedrockWorldSnapshot(
                movementContext,
                collisionWorld,
                movementContext.playerDimensionsState(),
                BedrockClimbableContact.NONE,
                PowderSnowContactState.NONE,
                new StandingSurfaceState(Set.of()),
                BlockMovementSlowdownState.NONE,
                HoneySlideState.NONE);
    }

    BedrockCollisionSampleRegion carriedMoveRegion(SimulationContext context, BedrockPlayerContext playerContext) {
        return blockWorld.carriedMoveRegion(context, playerContext);
    }

    private BedrockMovementContext movementContext(
            BlockCollisionWorld blockWorld,
            BedrockPlayerContext playerContext,
            CultPlayer player,
            SimulationContext context) {
        return playerContext.applyTo(
                new BedrockMovementContext(
                        BedrockEffectState.NONE,
                        AttributeState.DEFAULT,
                        new WorldContactState(
                                sourceLiquidMedium(context),
                                FluidState.NONE,
                                sourceWaterContact(context),
                                sourceLavaContact(context),
                                blockWorld),
                        EquipmentState.NONE,
                        entityContacts.create(player, context, playerContext.pose().spinning()),
                        MovementModifierState.NONE,
                        PlayerDimensionsState.DEFAULT),
                player,
                context);
    }

    private static Medium sourceLiquidMedium(SimulationContext context) {
        if (context == null || context.getWorldData() == null) {
            return Medium.AIR;
        }
        if (context.getWorldData().isInWater()) {
            return Medium.WATER;
        }
        if (context.getWorldData().isInLava()) {
            return Medium.LAVA;
        }
        return Medium.AIR;
    }

    private static boolean sourceWaterContact(SimulationContext context) {
        return context != null
                && context.getWorldData() != null
                && context.getWorldData().isInWater();
    }

    private static boolean sourceLavaContact(SimulationContext context) {
        return context != null
                && context.getWorldData() != null
                && context.getWorldData().isInLava();
    }

    static BlockCollisionWorld withHardCollidingEntities(
            BlockCollisionWorld world, List<SimulationContext.HardCollidingEntityCollision> hardCollisions) {
        if (hardCollisions == null || hardCollisions.isEmpty()) {
            return world;
        }
        ArrayList<PlacedBlockCollision> blocks = new ArrayList<>(world.blocks());
        for (SimulationContext.HardCollidingEntityCollision collision : hardCollisions) {
            PlacedBlockCollision block = hardCollidingEntityBlock(collision);
            if (block != null) {
                blocks.add(block);
            }
        }
        return new BlockCollisionWorld(blocks, world.coordinateFrame());
    }

    private static PlacedBlockCollision hardCollidingEntityBlock(
            SimulationContext.HardCollidingEntityCollision collision) {
        if (collision == null || collision.box() == null) {
            return null;
        }
        SimpleCollisionBox sourceBox = collision.box();
        if (!Double.isFinite(sourceBox.minX)
                || !Double.isFinite(sourceBox.minY)
                || !Double.isFinite(sourceBox.minZ)
                || !Double.isFinite(sourceBox.maxX)
                || !Double.isFinite(sourceBox.maxY)
                || !Double.isFinite(sourceBox.maxZ)
                || sourceBox.minX >= sourceBox.maxX
                || sourceBox.minY >= sourceBox.maxY
                || sourceBox.minZ >= sourceBox.maxZ) {
            return null;
        }
        return collision
                .depenetrationLimit()
                .solidActor(
                        new WorldCollisionBox(
                                sourceBox.minX,
                                sourceBox.minY,
                                sourceBox.minZ,
                                sourceBox.maxX,
                                sourceBox.maxY,
                                sourceBox.maxZ),
                        collision.buffer());
    }

    /** The blocks of a region of the player's world, without the entities the actor collides with. */
    record BlockSample(BedrockCollisionSampleRegion region, BlockCollisionWorld world) {}
}
