package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaFallDistance;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Riptide;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.PacketStateData;
import ac.cult.cultac.utils.data.StuckSpeedData;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.inventory.ItemTypes;
import java.util.ArrayList;
import java.util.List;

public final class RiptideUtil {
    private static final int MIN_CHARGE_TICKS = 10;

    private RiptideUtil() {}

    public static int getRiptideLevel(SimItemStack item) {
        if (!isTrident(item)) {
            return 0;
        }
        return ac.cult.cultac.utils.inventory.ItemUtil.enchantmentLevel(item, "minecraft:riptide");
    }

    /** The riptide level TridentItem#releaseUsing spins {@code item} at, none when ItemStack#nextDamageWillBreak. */
    public static int releaseLevel(SimItemStack item) {
        return item == null || item.nextDamageWillBreak() ? 0 : getRiptideLevel(item);
    }

    public static boolean isValidRiptideRelease(CultPlayer player, Hand hand) {
        return isFullyCharged(player, hand) && canUseRiptideAtCurrentState(player);
    }

    public static boolean isFullyCharged(CultPlayer player, Hand hand) {
        return hasFullCharge(getTrackedUseTicks(player, hand));
    }

    public static boolean hasFullCharge(int useTicks) {
        return useTicks >= MIN_CHARGE_TICKS;
    }

    public static int getTrackedUseTicks(CultPlayer player, Hand hand) {
        if (hand == null || hand != player.packetStateData.riptideUseHand) {
            return 0;
        }
        return Math.max(
                0, player.packetStateData.acceptedClientTick - player.packetStateData.riptideUseStartClientTick);
    }

    /** Whether the trident is charged even where the hand's last use_item started the use. */
    public static boolean isCertainlyCharged(CultPlayer player) {
        PacketStateData state = player.packetStateData;
        return hasFullCharge(state.acceptedClientTick - state.riptideLastUseClientTick);
    }

    public static boolean canUseRiptideAtCurrentState(CultPlayer player) {
        if (refusesPassenger(player)) {
            return false;
        }
        return inWaterOrRain(player).determineOptimistically();
    }

    /** TridentItem#releaseUsing refuses a passenger from 26.1. */
    private static boolean refusesPassenger(CultPlayer player) {
        return player.compensatedEntities.getSelf().inVehicle()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_1);
    }

    /** Player#isInWaterOrRain as TridentItem#use and TridentItem#releaseUsing read it from Minecraft#handleKeybinds. */
    public static DesyncStatus inWaterOrRain(CultPlayer player) {
        return isInRain(player) ? DesyncStatus.TRUE : wasTouchingWater(player);
    }

    /** Entity#isInRain: Level#isRainingAt at Entity#blockPosition or at its column's bounding-box top. */
    private static boolean isInRain(CultPlayer player) {
        BlockPos pos = new BlockPos(
                (int) Math.floor(player.x), (int) Math.floor(player.y), (int) Math.floor(player.z));
        return player.compensatedWorld.clientIsRainingAt(pos)
                || player.compensatedWorld.clientIsRainingAt(
                        new BlockPos(pos.getX(), (int) Math.floor(player.boundingBox.maxY), pos.getZ()));
    }

    /**
     * Whether the last move left Entity#wasTouchingWater set, so TridentItem#releaseUsing spins this valid release.
     */
    public static boolean isCertainRiptideRelease(CultPlayer player) {
        if (player.compensatedEntities.getSelf().inVehicle()) {
            return false;
        }
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        JavaFallDistance.Moved moved = last == null ? null : last.getJavaCommittedMove();
        return moved != null && moved.touchingWater() == DesyncStatus.TRUE;
    }

    /**
     * Entity#wasTouchingWater as TridentItem#releaseUsing reads it: Minecraft#handleKeybinds runs before the tick's
     * baseTick, so the flag is the one the last move left after LivingEntity#checkFallDamage refreshed fluids.
     */
    private static DesyncStatus wasTouchingWater(CultPlayer player) {
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        JavaFallDistance.Moved moved = last == null ? null : last.getJavaCommittedMove();
        return moved != null ? moved.touchingWater() : DesyncStatus.fromBoolean(isTouchingWater(player));
    }

    public static boolean isTouchingWater(CultPlayer player) {
        SimpleCollisionBox box = GetBoundingBox.getPlayerBoundingBox(player, player.x, player.y, player.z)
                .copy();
        box.expand(-1.0E-7D);
        return Collisions.hasState(player, box, (state, pos) -> isWater(state));
    }

    private static boolean isWater(int state) {
        var fluid = ClientFluidQueries.modelFluid(state);
        return fluid.is("minecraft:water") || fluid.is("minecraft:flowing_water");
    }

    public static boolean isTrident(SimItemStack item) {
        return item != null && item.getItem() == ItemTypes.TRIDENT;
    }

    public static SimItemStack hotbarItem(CultPlayer player, int slot) {
        return player.getInventory().inventory.getInventoryStorage().getItem(Inventory.HOTBAR_OFFSET + slot);
    }

    /**
     * A use_item of a trident. LivingEntity#startUsingItem does nothing while the client uses an item, so where it may
     * still hold a use of this hand's trident, that use keeps its start.
     */
    public static void useTrident(CultPlayer player, Hand hand, SimItemStack trident) {
        PacketStateData state = player.packetStateData;
        if (hand == state.riptideUseHand && player.clientItemUse.everyCandidateUses(hand, trident.itemKey())) {
            state.riptideLastUseClientTick = state.acceptedClientTick;
        } else {
            startTrackedUse(player, hand);
        }
    }

    public static void startTrackedUse(CultPlayer player, Hand hand) {
        PacketStateData state = player.packetStateData;
        int slot = player.getInventory().inventory.selected;
        state.riptideUseHand = hand;
        state.riptideUseStartClientTick = state.acceptedClientTick;
        state.riptideLastUseClientTick = state.acceptedClientTick;
        state.riptideUseSlot = slot;
        state.riptideSlotBeforeSelect = slot;
        state.riptideFirstSelectSlot = slot;
        state.riptideSelectClientTick = state.acceptedClientTick;
    }

    /**
     * LocalPlayer#onSyncedDataUpdated stops the use on a cleared using bit, and starts one on the flagged hand when
     * {@code clientUsing} is false.
     */
    public static void serverUseFlags(CultPlayer player, byte flags, boolean clientUsing) {
        if ((flags & 0x01) == 0) {
            clearTrackedUse(player);
            return;
        }
        Hand hand = (flags & 0x02) != 0 ? Hand.OFF_HAND : Hand.MAIN_HAND;
        if (!clientUsing
                && player.packetStateData.riptideUseHand == null
                && isTrident(player.getInventory().getHandItem(hand))) {
            startTrackedUse(player, hand);
        }
    }

    public static void clearTrackedUse(CultPlayer player) {
        player.packetStateData.riptideUseHand = null;
        player.packetStateData.riptideUseStartClientTick = Integer.MIN_VALUE;
        player.packetStateData.riptideSelectClientTick = Integer.MIN_VALUE;
    }

    /** Whether TridentItem#releaseUsing runs this tick for a player on ground that is not a passenger. */
    public static boolean releasedOnTheGround(CultPlayer player) {
        return player.packetStateData.riptideLevel > 0
                && player.packetStateData.packetPlayerOnGround
                && !player.compensatedEntities.getSelf().inVehicle();
    }

    /**
     * The boxes LivingEntity#baseTick refreshes fluids at before this tick's LocalPlayer#aiStep, for a client that
     * starts gliding: after a release on the ground that is the box TridentItem#releaseUsing's spin lifted, by a lift
     * that consumes a carried Entity#stuckSpeedMultiplier.
     */
    public static List<SimpleCollisionBox> glideStartBoxes(CultPlayer player) {
        SimpleCollisionBox box = GetBoundingBox.getPlayerBoundingBox(player, player.x, player.y, player.z);
        if (!releasedOnTheGround(player)) return List.of(box);
        return liftedBoxes(player, box);
    }

    /**
     * Whether Entity#wasTouchingWater holds when this tick's LocalPlayer#aiStep calls Player#tryToStartFallFlying:
     * the last move ended in water and every {@link #glideStartBoxes} box touches it. LivingEntity#baseTick refreshes
     * it at the end of the last move, and after TridentItem#releaseUsing's lift.
     */
    public static boolean glideStartsInWater(CultPlayer player) {
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        if (last == null
                || !last.getSimulationContext().getWorldData().getInWater().determinePessimistically()) return false;
        for (SimpleCollisionBox box : glideStartBoxes(player)) {
            if (!JavaFallDistance.touchesWater(player, box)) return false;
        }
        return true;
    }

    /**
     * The boxes TridentItem#releaseUsing's lift on the ground may move {@code box} to, by a lift that consumes a
     * carried Entity#stuckSpeedMultiplier.
     */
    public static List<SimpleCollisionBox> liftedBoxes(CultPlayer player, SimpleCollisionBox box) {
        PredictionResult last = player.checkManager.getSimulationProcessor().getLastPrediction();
        StuckSpeedData stuck =
                last == null ? null : last.getSimulationContext().getWorldData().getStuckSpeed();
        List<Double> stuckY = new ArrayList<>(2);
        if (stuck != null && stuck.getStuckSpeedMultiplier() != null) {
            stuckY.add(stuck.getStuckSpeedMultiplier().y);
        } else {
            stuckY.add(1.0);
            if (stuck != null && stuck.getUnknownStuckSpeedMultiplier() != null) {
                stuckY.add(stuck.getUnknownStuckSpeedMultiplier().y);
            }
        }
        List<SimpleCollisionBox> lifted = new ArrayList<>(stuckY.size());
        for (double y : stuckY) {
            lifted.add(box.copy().offset(0, Riptide.groundLift(player, box.copy(), y), 0));
        }
        return lifted;
    }
}
