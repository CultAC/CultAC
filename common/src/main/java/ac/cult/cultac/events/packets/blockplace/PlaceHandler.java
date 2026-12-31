package ac.cult.cultac.events.packets.blockplace;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.protocol.util.SpigotConversionUtil;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.blockplace.SmoketestPredictionSafety;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.TraverseBlocks;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

public class PlaceHandler {
    /**
     * The prediction applied to the simulation world, or {@code null} when none was made. MultiPlayerGameMode#useItem
     * predicts in the ClientLevel, with the states only the client holds.
     */
    public static @Nullable ClientBlockActions.Prediction handleQueuedUseItem(
            CultPlayer player, ServerboundUseItem place) {
        Supplier<ClientBlockActions.Prediction> use = () -> inClientLevel(player, () -> handleUseItem(player, place));
        return handleQueuedPlace(player, true, place.yaw(), place.pitch(), place.sequence(), use);
    }

    /** {@link #handleQueuedUseItem} within {@link CompensatedWorld#repeatPrediction}, which files its blocks. */
    public static @Nullable ClientBlockActions.Prediction repeatUseItem(CultPlayer player, ServerboundUseItem place) {
        return inClientLevel(
                player,
                () -> atClientPosition(player, true, place.yaw(), place.pitch(), () -> handleUseItem(player, place)));
    }

    /**
     * The prediction of a use the server does not receive, or {@code null} when none was made. The simulation world
     * keeps the server's blocks; the hand holds the stack the use transformed it to until the correction.
     */
    public static @Nullable ClientBlockActions.Prediction handleWithheldUseItem(
            CultPlayer player, ServerboundUseItem place) {
        return inClientLevel(
                player,
                () -> atClientPosition(
                        player,
                        true,
                        place.yaw(),
                        place.pitch(),
                        () -> ClientBlockActions.useWithheld(player, place.hand())));
    }

    /**
     * The prediction applied to the simulation world. MultiPlayerGameMode#useItemOn predicts in the ClientLevel, with
     * the states only the client holds.
     */
    public static ClientBlockActions.Prediction handleQueuedUseItemOn(CultPlayer player, ServerboundUseItemOn place) {
        Supplier<ClientBlockActions.Prediction> use = () -> inClientLevel(player, () -> handleUseItemOn(player, place));
        return handleQueuedPlace(player, false, 0, 0, place.sequence(), use);
    }

    /**
     * The prediction of a use-on the server does not receive, made in the ClientLevel: the simulation world with the
     * states only the client holds. The simulation world keeps the server's blocks.
     */
    public static ClientBlockActions.Prediction predictRejectedUseItemOn(
            CultPlayer player, ServerboundUseItemOn place) {
        return inClientLevel(
                player,
                () -> atClientPosition(
                        player,
                        false,
                        0,
                        0,
                        () -> ClientBlockActions.useOnWithheld(
                                player,
                                createUseItemOnBlockPlace(
                                        player, place, player.getInventory().getHandItem(place.hand())))));
    }

    /** {@link #handleQueuedUseItemOn} within {@link CompensatedWorld#repeatPrediction}, which files its blocks. */
    public static ClientBlockActions.Prediction repeatUseItemOn(CultPlayer player, ServerboundUseItemOn place) {
        return inClientLevel(
                player, () -> atClientPosition(player, false, 0, 0, () -> handleUseItemOn(player, place)));
    }

    /** A use-on whose answer the client has handled: its blocks are the server's again, its hand is not. */
    public static void handleAnsweredUseItemOn(CultPlayer player, ServerboundUseItemOn place) {
        inClientLevel(
                player,
                () -> atClientPosition(
                        player,
                        false,
                        0,
                        0,
                        () -> ClientBlockActions.useOnAnswered(
                                player,
                                createUseItemOnBlockPlace(
                                        player, place, player.getInventory().getHandItem(place.hand())))));
    }

    private static <T> T inClientLevel(CultPlayer player, Supplier<T> action) {
        player.compensatedWorld.setClientOnlyView(true);
        try {
            return action.get();
        } finally {
            player.compensatedWorld.setClientOnlyView(false);
        }
    }

    private static ClientBlockActions.Prediction handleQueuedPlace(
            CultPlayer player,
            boolean updateRotation,
            float yaw,
            float pitch,
            int sequence,
            Supplier<ClientBlockActions.Prediction> action) {
        return atClientPosition(player, updateRotation, yaw, pitch, () -> {
            player.compensatedWorld.startPredicting();
            try (SmoketestPredictionSafety.Scope ignored =
                    SmoketestPredictionSafety.enter(player, updateRotation ? "use-item" : "use-item-on")) {
                return action.get();
            } finally {
                player.compensatedWorld.stopPredicting(sequence);
            }
        });
    }

    /** Predicts a use-on again inside its own prediction batch, at the position its client clicked from. */
    public static ClientBlockActions.Prediction redoQueuedUseItemOn(
            CultPlayer player, int sequence, Supplier<ClientBlockActions.Prediction> action) {
        return atClientPosition(player, false, 0, 0, () -> {
            player.compensatedWorld.resumePredicting();
            try (SmoketestPredictionSafety.Scope ignored = SmoketestPredictionSafety.enter(player, "use-item-on")) {
                return inClientLevel(player, action);
            } finally {
                player.compensatedWorld.stopPredicting(sequence);
            }
        });
    }

    private static <T> T atClientPosition(
            CultPlayer player, boolean updateRotation, float yaw, float pitch, Supplier<T> action) {
        double lastX = player.x;
        double lastY = player.y;
        double lastZ = player.z;
        float lastXRot = player.xRot;
        float lastYRot = player.yRot;
        var lastBoundingBox = player.boundingBox;

        Vec3 reported = player.packetStateData.clientSidePosition;
        Vec3 pick = player.compensatedWorld.pistons.pickPosition(reported);
        player.x = pick.x;
        player.y = pick.y;
        player.z = pick.z;

        boolean riding = player.compensatedEntities.getSelf().getRiding() != null;
        if (riding) {
            Vec3 rider = player.compensatedEntities.riderActionPosition();
            player.x = rider.x;
            player.y = rider.y;
            player.z = rider.z;
        }

        if (updateRotation) {
            player.xRot = yaw;
            player.yRot = pitch;
        }

        // A Java rider's boundingBox is its vehicle's, which the movement engine moves. Entity#positionRider gave the
        // rider its own box at the seat: EntityGetter#isUnobstructed and the placement CollisionContext read that one.
        // A piston shove Entity#move made after the last movement packet moved the box as well.
        boolean ownBox = player.isBedrockMovement() || riding || !pick.equals(reported);
        if (ownBox) {
            player.boundingBox = GetBoundingBox.getPlayerBoundingBox(player, player.x, player.y, player.z);
        }

        try {
            return action.get();
        } finally {
            player.x = lastX;
            player.y = lastY;
            player.z = lastZ;
            player.xRot = lastXRot;
            player.yRot = lastYRot;
            if (ownBox) player.boundingBox = lastBoundingBox;
        }
    }

    private static ClientBlockActions.Prediction handleUseItem(CultPlayer player, ServerboundUseItem place) {
        return ClientBlockActions.use(player, place.hand());
    }

    private static ClientBlockActions.Prediction handleUseItemOn(CultPlayer player, ServerboundUseItemOn place) {
        Hand hand = place.hand();
        return ClientBlockActions.useOn(
                player,
                createUseItemOnBlockPlace(player, place, player.getInventory().getHandItem(hand)));
    }

    private static BlockPlace createUseItemOnBlockPlace(
            CultPlayer player, ServerboundUseItemOn place, SimItemStack placedWith) {
        BlockPlace blockPlace = new BlockPlace(
                player,
                place.hand(),
                place.blockPosition(),
                place.blockFace(),
                placedWith,
                player.compensatedWorld.withSelectionSnapshot(() -> TraverseBlocks.getNearestHitResult(player, true)),
                place.sequence());
        blockPlace.setCursor(SpigotConversionUtil.fromProtocolVec(place.cursor()));
        blockPlace.setInside(place.insideBlock());
        return blockPlace;
    }
}
