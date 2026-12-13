package ac.cult.cultac.checks.impl.multiactions;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.Feeds;
import ac.cult.cultac.checks.FormerName;
import ac.cult.cultac.checks.impl.crystal.CrystalA;
import ac.cult.cultac.checks.impl.crystal.EndCrystals;
import ac.cult.cultac.checks.type.BlockBreakListener;
import ac.cult.cultac.checks.type.BlockPlaceCheck;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSpectatorAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.grim.grimac.api.storage.verbose.Verbose;

@Feeds(CrystalA.class)
@CheckData(
        name = "MultiActionsD",
        formerNames = @FormerName(name = "MultiActionsF", until = 2),
        stableKey = "cult.multiactions.block_and_entity_interact",
        description = "Interacting with a block and an entity in the same tick",
        experimental = true)
public class MultiActionsF extends BlockPlaceCheck implements BlockBreakListener {
    // Shape index == ACTION_* constant value.
    private static final Verbose V =
            Verbose.of("action=place").or("action=entity").or("action=dig");

    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockDefinition BEDROCK = REGISTRY.block("minecraft:bedrock");

    private static final int ACTION_PLACE = 0;
    private static final int ACTION_ENTITY = 1;
    private static final int ACTION_DIG = 2;

    private boolean entity, block, crystal, crystalUse;
    private int crystalUseTarget;

    public MultiActionsF(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        block = entity = crystal = crystalUse = false;
    }

    private Verbose.Writer writeAction(int action) {
        return V.write(verbose(), action);
    }

    @Override
    public void onBlockPlace(BlockPlace place) {
        block = true;
        boolean offHandCrystalPlace = crystalUse && isOffHandCrystalPlace(place);
        if (entity || crystalUse && !offHandCrystalPlace) {
            if (flag(writeAction(ACTION_PLACE)) && shouldModifyPackets() && shouldCancel()) {
                place.resync();
            }
        } else if (offHandCrystalPlace) {
            player.checkManager.getCheck(CrystalA.class).onOffHandPlaceAfterUse(place);
        } else if (crystal) {
            player.checkManager.getCheck(CrystalA.class).onPlaceAfterAttack(place);
        }
    }

    @CultPacketHandler
    public void onInteractEntity(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        if (!block
                && packet.action() == InteractAction.ATTACK
                && EndCrystals.isEndCrystal(player, packet.entityId())) {
            crystal = true;
        } else if (!block && isMainHandUseWithOffHandCrystals(player, packet)) {
            crystalUse = true;
            crystalUseTarget = packet.entityId();
        } else {
            onEntityAction(event);
        }
    }

    /**
     * Minecraft#startUseItem's main hand turn on an end crystal while only the off hand holds end crystals: an interact
     * (1.21.x: interact_at, then interact) on one crystal.
     */
    private boolean isMainHandUseWithOffHandCrystals(CultPlayer player, ServerboundInteract packet) {
        return packet.action() != InteractAction.ATTACK
                && packet.hand() == Hand.MAIN_HAND
                && (!crystalUse || crystalUseTarget == packet.entityId())
                && EndCrystals.isEndCrystal(player, packet.entityId())
                && player.getInventory().getHandItem(Hand.MAIN_HAND).getItem() != ItemTypes.END_CRYSTAL
                && player.getInventory().getHandItem(Hand.OFF_HAND).getItem() == ItemTypes.END_CRYSTAL;
    }

    /** The off hand's turn: an end crystal used on a block EndCrystalItem#useOn accepts. */
    private boolean isOffHandCrystalPlace(BlockPlace place) {
        if (place.getHand() != Hand.OFF_HAND || place.getItemStack().getItem() != ItemTypes.END_CRYSTAL) return false;
        BlockPos base = place.getPlacedAgainstBlockLocation();
        int baseState = player.compensatedWorld.getBlockStateIdAt(base);
        return (BlockIds.is(baseState, BlockIds.OBSIDIAN) || BlockIds.is(baseState, BEDROCK))
                && REGISTRY.facts(player.compensatedWorld.getBlockStateIdAt(base.above()))
                        .has(StateFacts.AIR);
    }

    @CultPacketHandler
    public void onSpectatorAction(
            PacketReceiveEvent<ServerboundSpectatorAction> event,
            CultPlayer player,
            ServerboundSpectatorAction packet) {
        // Minecraft#startAttack sends an empty target when the spectator's hit result is a block or a miss
        if (packet.target().isPresent()) onEntityAction(event);
    }

    private void onEntityAction(PacketReceiveEvent event) {
        entity = true;
        if (block) {
            if (flag(writeAction(ACTION_ENTITY)) && shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
        }
    }

    // isTickPacket: movement packets reset unless they answered a teleport
    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        if (!event.answersTeleport()) {
            block = entity = crystal = crystalUse = false;
        }
    }

    // isTickPacket: tick end resets when no movement arrived this client tick
    @CultPacketHandler("serverbound.client_tick_end")
    public void onClientTickEnd(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        if (!player.packetStateData.receivedMovementThisClientTick) {
            block = entity = crystal = crystalUse = false;
        }
    }

    public void onBlockBreak(BlockBreak blockBreak) {
        if (blockBreak.action == PlayerAction.START_DESTROY_BLOCK
                || blockBreak.action == PlayerAction.STOP_DESTROY_BLOCK) {
            block = true;
            if (entity || crystalUse) {
                if (flag(writeAction(ACTION_DIG)) && shouldModifyPackets()) {
                    blockBreak.cancel();
                }
            } else if (crystal) {
                player.checkManager.getCheck(CrystalA.class).onDigAfterAttack(blockBreak);
            }
        }
    }
}
