package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.interaction.MiningSpeed;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import ac.cult.cultac.utils.nmsutil.ClientBlockProperties;
import ac.cult.cultac.utils.nmsutil.ClientMiningState;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import org.jetbrains.annotations.Nullable;

/**
 * The cells a client filled with an item of {@link ClientPlacedBlock#KEY}, until it applies the acknowledgement of that
 * use. An unmodified client holds the item's own block there and a client with the network's mod the listed one. The
 * world holds the item's own block; an action only the listed block allows puts that one in its place.
 *
 * <p>A START leaves open whether the listed block broke at once. MultiPlayerGameMode#startDestroyBlock and
 * #stopDestroyBlock send ABORT while a block is being destroyed, and Minecraft#startUseItem does nothing then, so a
 * START on another block or a use with no ABORT since proves it did. So does a movement into the cell. An attack proves
 * nothing: Minecraft#startAttack attacks an entity with no ABORT ahead of it. Once the client applies the acknowledgement
 * of the use, a START still open breaks the listed block only where the server's answer put it, never the item's own. A
 * break proved before that is a prediction like any other and lasts until the acknowledgement of its START.
 *
 * <p>The item that dug may follow the START, as {@link UnsentSlotStart} describes: a START the server's slot leaves the
 * listed block standing with waits for the next slot, and proves nothing before it. The movement of its own tick comes
 * ahead of that slot, and shows the break where some hotbar item breaks the listed block.
 *
 * <p>Owner thread only.
 */
public final class DeclaredPlacements {
    private static final int MAX_HELD = 256;
    private static final double SHAPE_EPSILON = 1.0E-7;

    private final CultPlayer player;
    private final Long2ObjectLinkedOpenHashMap<Placed> placed = new Long2ObjectLinkedOpenHashMap<>();
    private @Nullable Start start;

    /** {@code own} is the item's block, {@code sequence} the one the use carried. */
    private record Placed(int own, int listed, int sequence) {}

    /** A START that breaks the listed block of {@code cell} at once, or does with the slot it waits for. */
    private static final class Start {
        final BlockPos position;
        final Placed cell;
        final int localSequence;
        final int wireSequence;
        final MiningSpeed.State mining;
        /** The slot the server holds leaves the listed block standing, and the client may have yet to send another. */
        boolean awaitsSlot;
        /** The client ticks ended since; counted while {@link #awaitsSlot}. */
        int tickEnds;
        int answeredBy = UnsentSlotStart.NOT_ANSWERED;
        boolean tickEnded;
        /** The client applied the acknowledgement of the use that placed the cell. */
        boolean useAnswered;

        Start(
                BlockPos position,
                Placed cell,
                int localSequence,
                int wireSequence,
                MiningSpeed.State mining,
                boolean awaitsSlot) {
            this.position = position;
            this.cell = cell;
            this.localSequence = localSequence;
            this.wireSequence = wireSequence;
            this.mining = mining;
            this.awaitsSlot = awaitsSlot;
        }
    }

    public DeclaredPlacements(CultPlayer player) {
        this.player = player;
    }

    /** A predicted use of {@code item}, as the hand held it before, wrote the item's own block at {@code position}. */
    public void placed(BlockPos position, SimItemStack item) {
        if (player.isBedrockMovement()) return;
        var entries = CultAPI.INSTANCE.getConfigManager().getClientPlacedBlocks();
        if (entries.isEmpty() && placed.isEmpty()) return;
        int listed = ClientPlacedBlock.stateOf(entries, item);
        // Every client holds an unlisted item's own block, also in a cell a listed one filled before.
        if (listed == ClientPlacedBlock.NONE) {
            placed.remove(position.asLong());
            return;
        }
        var world = player.compensatedWorld;
        if (placed.size() >= MAX_HELD) placed.removeFirst();
        placed.putAndMoveToLast(
                position.asLong(), new Placed(world.getBlockStateIdAt(position), listed, world.clientWireSequence()));
    }

    /** The listed block the client may hold at {@code position} in place of the world's, or {@link ClientPlacedBlock#NONE}. */
    public int listedAt(BlockPos position) {
        Placed cell = open(position);
        return cell == null ? ClientPlacedBlock.NONE : cell.listed;
    }

    private @Nullable Placed open(BlockPos position) {
        if (placed.isEmpty()) return null;
        Placed cell = placed.get(position.asLong());
        return cell != null
                        && player.compensatedWorld.hasPendingBlockPrediction(position)
                        && player.compensatedWorld.getBlockStateIdAt(position) == cell.own
                ? cell
                : null;
    }

    /** A START that leaves the world's block standing; after its prediction counter advanced. */
    public void started(ServerboundPlayerAction packet, int localSequence) {
        start = null;
        Placed cell = open(packet.position());
        if (cell == null) return;
        MiningSpeed.State mining = ClientMiningState.of(player);
        boolean breaks =
                BlockBreakSpeed.getBlockDamage(player, player.getInventory().getHeldItem(), cell.listed, mining) >= 1;
        if (!breaks && !UnsentSlotStart.sendsSlotAfterStart(player.getClientVersion())) return;
        start = new Start(packet.position(), cell, localSequence, packet.sequence(), mining, !breaks);
        player.packetStateData.startDestroyBlockState = cell.listed;
    }

    /** The client's next slot after a START, which {@link UnsentSlotStart} explains. */
    public void carried(SimItemStack item) {
        if (start == null || !start.awaitsSlot) return;
        start.awaitsSlot = false;
        if (BlockBreakSpeed.getBlockDamage(player, item, start.cell.listed, start.mining) < 1) start = null;
    }

    /** Any dig action, ahead of every check of it. */
    public void dug(ServerboundPlayerAction dig) {
        switch (dig.action()) {
            case START_DESTROY_BLOCK -> {
                if (start != null && !dig.position().equals(start.position)) startBroke();
                start = null;
            }
            case STOP_DESTROY_BLOCK -> {
                start = null;
                Placed cell = open(dig.position());
                // MultiPlayerGameMode#continueDestroyBlock never completes an unbreakable block.
                if (cell != null && ClientBlockProperties.defaultDestroyTime(cell.own) == -1.0F)
                    player.compensatedWorld.replacePrediction(dig.position(), cell.listed);
            }
            case ABORT_DESTROY_BLOCK -> start = null;
            default -> {}
        }
    }

    /** A use of an item, a block or an entity other than an attack, ahead of every check of it. */
    public void used() {
        if (start != null) startBroke();
    }

    /** The client moved itself to this position; ahead of the simulation of that movement. */
    public void moved(double x, double y, double z) {
        if (start == null || player.compensatedEntities.getSelf().inVehicle()) return;
        // MultiPlayerGameMode#tick sends the slot ahead of the next tick's movement, not of the START's own.
        if (start.awaitsSlot && (start.tickEnds > 0 || !someSlotBreaks())) return;
        if (!insideStart(x, y, z) || insideStart(player.x, player.y, player.z)) return;
        start.awaitsSlot = false;
        startBroke();
    }

    private boolean someSlotBreaks() {
        var storage = player.getInventory().inventory.getInventoryStorage();
        for (int slot = 0; slot < 9; slot++) {
            SimItemStack item = storage.getItem(Inventory.HOTBAR_OFFSET + slot);
            if (BlockBreakSpeed.getBlockDamage(player, item, start.cell.listed, start.mining) >= 1) return true;
        }
        return false;
    }

    private boolean insideStart(double x, double y, double z) {
        BlockPos cell = start.position;
        int state = player.compensatedWorld.getBlockStateIdAt(cell);
        return ClientBlockShapes.movement(player, state, cell.getX(), cell.getY(), cell.getZ())
                .isIntersected(GetBoundingBox.getPlayerBoundingBox(player, x, y, z)
                        .copy()
                        .expand(-SHAPE_EPSILON));
    }

    private void startBroke() {
        Start broke = start;
        start = null;
        if (broke.awaitsSlot) return;
        var world = player.compensatedWorld;
        int state = world.getBlockStateIdAt(broke.position);
        if (state != broke.cell.listed && (broke.useAnswered || state != broke.cell.own)) return;
        Runnable broken = () -> {
            world.updateBlock(broke.position, broke.cell.listed);
            ClientBlockActions.breakBlock(player, broke.position);
        };
        if (broke.tickEnded)
            world.predictEarlierAction(broke.localSequence, broke.wireSequence, broke.answeredBy, broken);
        else world.predictActionOfThisTick(broke.localSequence, broke.wireSequence, broke.answeredBy, broken);
    }

    public void tickEnded() {
        if (start == null) return;
        start.tickEnded = true;
        // The START's tick and the next one send its slot.
        if (start.awaitsSlot && ++start.tickEnds == 2) start = null;
    }

    /** An acknowledgement of {@code sequence} written ahead of the ping {@code transaction}. */
    void answered(int sequence, int transaction) {
        if (start != null && start.answeredBy == UnsentSlotStart.NOT_ANSWERED && start.wireSequence <= sequence)
            start.answeredBy = transaction;
    }

    /** The client applied the acknowledgement of {@code sequence}: the world holds the server's blocks. */
    void endUpTo(int sequence) {
        placed.values().removeIf(cell -> cell.sequence <= sequence);
        if (start == null) return;
        if (start.wireSequence <= sequence) start = null;
        else if (start.cell.sequence <= sequence) start.useAnswered = true;
    }

    void clear() {
        placed.clear();
        start = null;
    }
}
