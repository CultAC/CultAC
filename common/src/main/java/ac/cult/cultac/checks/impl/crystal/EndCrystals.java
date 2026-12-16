package ac.cult.cultac.checks.impl.crystal;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.data.ClientCrystalOptimizer;
import ac.cult.cultac.utils.data.ClientCrystalOptimizer.Mode;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.inventory.ItemTypes;
import org.jetbrains.annotations.Nullable;

/**
 * Reads end crystal targets from the player's compensated entities, and which of a tick's end crystal sequences the
 * client's {@link ClientCrystalOptimizer} sends.
 */
public final class EndCrystals {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockDefinition BEDROCK = REGISTRY.block("minecraft:bedrock");

    private EndCrystals() {}

    public static boolean isEndCrystal(CultPlayer player, int entityId) {
        PacketEntity entity = player.compensatedEntities.getEntity(entityId);
        return entity != null && entity.type == EntityTypeIds.END_CRYSTAL;
    }

    /** Whether this client tick holds an attack and every attack of it hit an end crystal. */
    public static boolean attackedThisTick(CultPlayer player) {
        return player.packetOrderProcessor.isAttacking() && player.packetOrderProcessor.isAttackingOnlyEndCrystals();
    }

    /** A block EndCrystalItem#useOn places on: obsidian or bedrock with air above. */
    public static boolean isCrystalBase(CultPlayer player, BlockPos base) {
        int baseState = player.compensatedWorld.getBlockStateIdAt(base);
        return (BlockIds.is(baseState, BlockIds.OBSIDIAN) || BlockIds.is(baseState, BEDROCK))
                && REGISTRY.facts(player.compensatedWorld.getBlockStateIdAt(base.above()))
                        .has(StateFacts.AIR);
    }

    /**
     * Whether the optimizer sends {@code hand}'s use_item_on {@code base}, or its use_item when {@code base} is null,
     * after this tick's attacks without an interaction.
     */
    public static boolean optimizerUsesAfterAttack(CultPlayer player, Hand hand, @Nullable BlockPos base) {
        if (!attackedThisTick(player)) return false;
        return switch (player.crystalOptimizer.mode()) {
            case REPICK -> true;
            case KEPT -> base != null && holdsCrystal(player, hand) && isCrystalBase(player, base);
            case NONE -> false;
        };
    }

    /** Whether the optimizer sends {@code action} on a block after this tick's attacks. */
    public static boolean optimizerDigsAfterAttack(CultPlayer player, PlayerAction action) {
        return action == PlayerAction.START_DESTROY_BLOCK
                && player.crystalOptimizer.mode() == Mode.REPICK
                && attackedThisTick(player);
    }

    /**
     * Whether the optimizer sends an off hand end crystal use_item_on {@code base} after this tick's main hand used
     * only end crystals it hides.
     */
    public static boolean optimizerPlacesBehindUsedCrystal(CultPlayer player, Hand hand, BlockPos base) {
        return player.crystalOptimizer.mode() == Mode.KEPT
                && player.packetOrderProcessor.isInteracting()
                && player.packetOrderProcessor.isInteractingOnlyHiddenEndCrystals()
                && hand == Hand.OFF_HAND
                && !holdsCrystal(player, Hand.MAIN_HAND)
                && holdsCrystal(player, Hand.OFF_HAND)
                && isCrystalBase(player, base);
    }

    /**
     * Whether the optimizer's crosshair moves from end crystal {@code last} to end crystal {@code entity} within a tick:
     * an attack aims past a hidden crystal at the one behind it, before any use of the tick, and a use returns to the
     * hidden crystal.
     */
    public static boolean optimizerRetargets(CultPlayer player, int last, int entity, boolean attack) {
        if (player.crystalOptimizer.mode() != Mode.KEPT || !isEndCrystal(player, last) || !isEndCrystal(player, entity))
            return false;
        long tick = player.compensatedEntities.clientTicks();
        if (!attack) return player.crystalOptimizer.isHidden(entity, tick);
        return !player.packetOrderProcessor.isInteracting() && player.crystalOptimizer.isHidden(last, tick);
    }

    private static boolean holdsCrystal(CultPlayer player, Hand hand) {
        return player.getInventory().getHandItem(hand).getItem() == ItemTypes.END_CRYSTAL;
    }
}
