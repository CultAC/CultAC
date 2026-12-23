package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.collisions.ClientBlockShapes;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import ac.cult.cultac.utils.nmsutil.ClientBlockProperties;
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

    /** A START that breaks the listed block of {@code cell} at once. */
    private static final class Start {
        final BlockPos position;
        final Placed cell;
        final int localSequence;
        final int wireSequence;
        int answeredBy = UnsentSlotStart.NOT_ANSWERED;
        boolean tickEnded;
        /** The client applied the acknowledgement of the use that placed the cell. */
        boolean useAnswered;

        Start(BlockPos position, Placed cell, int localSequence, int wireSequence) {
            this.position = position;
            this.cell = cell;
            this.localSequence = localSequence;
            this.wireSequence = wireSequence;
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
        if (cell == null || BlockBreakSpeed.getBlockDamage(player, cell.listed) < 1) return;
        start = new Start(packet.position(), cell, localSequence, packet.sequence());
        player.packetStateData.startDestroyBlockState = cell.listed;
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
        if (insideStart(x, y, z) && !insideStart(player.x, player.y, player.z)) startBroke();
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
        if (start != null) start.tickEnded = true;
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
