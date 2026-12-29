package ac.cult.cultac.utils.blockplace;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.engine.SimFluidState;
import ac.cult.blocksim.interaction.SimInteraction;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.Hand;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Which fluid states the client's raycasts hit as whole blocks. FlowingFluid#getShape keeps the height each fluid state
 * had at its first lookup until the client closes: a whole block when that lookup was below the same fluid, else the
 * state's own height. That lookup may precede the connection, so the shape is the own height until a use shows the
 * other one. Minecraft#startUseItem shows it where a use succeeds with only one of the two: it goes on with the off hand
 * after a main-hand use that fails, with a use_item_on where a block is clicked, and before 26.3 it sends a swing right
 * after a use that succeeds ({@link UseSwing}). Owner-thread only.
 */
public final class ClientFluidShapes {
    private final CultPlayer player;
    private final Set<SimFluidState> wholeBlocks = new HashSet<>();
    private final Set<SimFluidState> lookedUp = new LinkedHashSet<>();
    private boolean waterShapeKnown;
    private boolean looking;
    private SimFluidState assumed;
    private Pending pending;
    private boolean clickedBlock;
    private boolean awaitingBucket;
    private Runnable bucketPlacement;
    private boolean confirmingBucket;

    /** A use whose outcome shows whether {@code fluid} has the shape held for it: it failed with that shape or succeeded. */
    private record Pending(Hand hand, SimFluidState fluid, boolean failed, Runnable again) {}

    public ClientFluidShapes(CultPlayer player) {
        this.player = player;
    }

    public boolean wholeBlock(SimFluidState fluid) {
        return wholeBlocks.contains(fluid);
    }

    /** {@link #wholeBlock(SimFluidState)} for a lookup of the client's own use. */
    boolean lookUp(SimFluidState fluid) {
        if (looking) lookedUp.add(fluid);
        return wholeBlock(fluid) != fluid.equals(assumed);
    }

    /** Predicts a use, and waits for its outcome when a fluid state's other shape gives another one. */
    ClientBlockActions.Prediction predict(Hand hand, Supplier<ClientBlockActions.Prediction> use) {
        pending = null;
        awaitingBucket = false;
        lookedUp.clear();
        ClientBlockActions.Prediction prediction;
        looking = true;
        try {
            prediction = use.get();
        } finally {
            looking = false;
        }
        // Item#getPlayerPOVHitResult starts at the pose last tick left. A receding surface can leave
        // two eyes. Before 26.3 a successful BucketItem#use swings immediately, whereas a miss can
        // continue with the off hand. Only defer a placement if the other eye actually misses.
        var otherPose = player.swimState.poseOutOfSwim();
        if (otherPose != null && otherPose != player.pose && !confirmingBucket && !clickedBlock
                && hand == Hand.MAIN_HAND && !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && sendsUseSwings() && swings(prediction) && prediction.writes().size() == 1
                && player.getInventory().getHandItem(hand).is("minecraft:water_bucket")) {
            var miss = ClientBlockActions.useFromEye(player, hand, otherPose.eyeHeight * player.dimensionScale);
            if (doesNothing(miss)) {
                awaitingBucket = true;
                return miss;
            }
        }
        boolean failed = doesNothing(prediction);
        if (player.isBedrockMovement() || !failed && !swings(prediction)) return prediction;
        for (SimFluidState fluid : lookedUp) {
            assumed = fluid;
            try {
                var other = use.get();
                if (!waterShapeKnown && !failed && fluid.isSourceOfType("minecraft:water")
                        && swings(other) && prediction.writes().size() == 1 && other.writes().size() == 1
                        && player.getInventory().getHandItem(hand).is("minecraft:bucket")
                        && prediction.inventory().keySet().equals(other.inventory().keySet())
                        && prediction.inventory().entrySet().stream()
                                .allMatch(e -> e.getValue().matches(other.inventory().get(e.getKey())))) {
                    var upper = prediction.writes().get(0);
                    var lower = other.writes().get(0);
                    if (upper.getValue() == BlockIds.AIR.defaultState()
                            && lower.getValue() == BlockIds.AIR.defaultState()
                            && lower.getKey().offset(0, 1, 0).equals(upper.getKey())) {
                        player.compensatedWorld.expectStackedPickup(upper.getKey(), lower.getKey(), fluid);
                    }
                }
                if (failed ? swings(other) : doesNothing(other)) {
                    pending = new Pending(hand, fluid, failed, null);
                    break;
                }
            } finally {
                assumed = null;
            }
        }
        return prediction;
    }

    /** {@code again} predicts and applies the use {@link #predict} last saw, once its client shows it succeeded. */
    public void onSuccess(Runnable again) {
        if (awaitingBucket) {
            awaitingBucket = false;
            bucketPlacement = again;
        }
        if (pending != null) pending = new Pending(pending.hand, pending.fluid, pending.failed, again);
    }

    /** The client swung, for its last use or for a held dig: a use that did nothing here may have done nothing there. */
    public void maySwing() {
        if (sendsUseSwings() && pending != null && !pending.failed) pending = null;
    }

    /** The client swung for its last use: before 26.3 that use succeeded. */
    public void swung(Hand hand) {
        if (bucketPlacement != null) {
            Runnable place = bucketPlacement;
            bucketPlacement = null;
            if (hand == Hand.MAIN_HAND) {
                confirmingBucket = true;
                try {
                    place.run();
                } finally {
                    confirmingBucket = false;
                }
            }
            return;
        }
        if (!sendsUseSwings() || pending == null) return;
        if (pending.hand == hand) succeeded();
        else pending = null;
    }

    /** The client sends a use_item_on, or a use_item where {@code onBlock} is false, of {@code hand}. */
    public void using(Hand hand, boolean onBlock) {
        bucketPlacement = null;
        if (hand == Hand.MAIN_HAND) ended();
        // The blocks a use that failed was predicted to change end at its acknowledgement.
        else if (pending != null && pending.hand == Hand.MAIN_HAND) {
            if (!pending.failed) otherShape();
            else if (pending.fluid.isSourceOfType("minecraft:water")) waterShapeKnown = true;
        }
        pending = null;
        clickedBlock = hand == Hand.MAIN_HAND && (onBlock || clickedBlock);
    }

    /** What the client sends next does not show how its last use ended. */
    public void interrupted() {
        bucketPlacement = null;
        pending = null;
        clickedBlock = false;
    }

    /** The client sends a dig or a movement, or ends its tick: its clicks are over. */
    public void clicksEnded() {
        bucketPlacement = null;
        ended();
        clickedBlock = false;
    }

    /** Neither a swing nor an off-hand use followed the last use of its click. */
    private void ended() {
        if (pending == null) return;
        if (sendsUseSwings()) {
            if (!pending.failed) otherShape();
            else if (pending.fluid.isSourceOfType("minecraft:water")) waterShapeKnown = true;
        } else if (clickedBlock && pending.hand == Hand.MAIN_HAND) {
            succeeded();
        }
        pending = null;
    }

    private void succeeded() {
        Pending use = pending;
        if (!use.failed && use.fluid.isSourceOfType("minecraft:water")) waterShapeKnown = true;
        if (use.failed && use.again != null) {
            otherShape();
            use.again.run();
        }
        pending = null;
    }

    private void otherShape() {
        if (pending.fluid.isSourceOfType("minecraft:water")) waterShapeKnown = true;
        if (!wholeBlocks.remove(pending.fluid)) wholeBlocks.add(pending.fluid);
    }

    public boolean waterShapeKnown() {
        return waterShapeKnown;
    }

    public void observedWaterShape(SimFluidState water, boolean whole) {
        waterShapeKnown = true;
        if (whole) wholeBlocks.add(water);
    }

    /** From 26.3 ServerboundPunchPacket reports attacks only, and a use's predicted swing stays on the client. */
    private boolean sendsUseSwings() {
        return player.getClientVersion().isOlderThan(ClientVersion.V_26_3);
    }

    private static boolean doesNothing(ClientBlockActions.Prediction prediction) {
        return prediction.result().decline() == null
                && prediction.result().interaction().swing() == SimInteraction.Swing.NONE
                && prediction.writes().isEmpty()
                && prediction.inventory().isEmpty();
    }

    private static boolean swings(ClientBlockActions.Prediction prediction) {
        return prediction.result().decline() == null
                && prediction.result().interaction().swing() == SimInteraction.Swing.PREDICTED;
    }
}
