package ac.cult.blocksim.behavior;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.*;
import ac.cult.blocksim.interaction.*;
import java.util.HashSet;
import java.util.Set;

public final class JukeboxBehavior extends BlockBehavior {
    private final Set<String> containers, containerEntities;

    public JukeboxBehavior(DataTables data) {
        containers = data.tags().getOrDefault("block:minecraft:jukebox_containers", Set.of());
        var entities = new HashSet<String>();
        for (var block : data.registry().blocks()) {
            if ("true".equals(block.bindings().get("blockEntity.container"))) entities.add(block.bindings().get("blockEntity.type"));
        }
        containerEntities = Set.copyOf(entities);
    }

    /** JukeboxBlockEntity#isInPlaylistMode: a jukebox_containers block above whose block entity is a Container; chests only when single. */
    private boolean inPlaylistMode(SimLevel level, BlockPos pos) {
        var above = pos.relative(Direction.UP);
        int state = level.stateAt(above);
        if (!containers.contains(level.registry().block(state).key())) return false;
        var entity = level.blockEntityAt(above);
        if (entity == null || !containerEntities.contains(entity.type())) return false;
        return !isFamily(level, state, "ChestBlock") || level.registry().value(state, "type").equals("single");
    }

    /** The playlist_mode property is the model's; a client before 26.4 has no such state and keeps the value it was sent. */
    private int withPlaylistMode(SimLevel level, int state, BlockPos pos) {
        if (level.clientVersion().before(BlockSimClientVersion.V26_4)) return state;
        return level.registry().with(state, "playlist_mode", Boolean.toString(inPlaylistMode(level, pos)));
    }

    @Override public int placementState(BlockDefinition block, PlacementContext context) {
        return withPlaylistMode(context.level(), block.defaultState(), context.clickedPos());
    }
    @Override public int updateShape(SimLevel level, int state, BlockPos pos, Direction direction, BlockPos neighborPos, int neighborState) {
        return withPlaylistMode(level, state, pos);
    }
    @Override public void setPlacedBy(SimLevel level, int state, BlockPos pos, SimPlayer player, SimItemStack stack) {
        var tag = stack.components().get("minecraft:block_entity_data");
        if (tag != null && tag.getAsJsonObject().has("RecordItem")) level.setBlock(pos, level.registry().with(state, "has_record", "true"), 2);
    }
    @Override public SimInteraction useWithoutItem(int state, UseContext context) {
        var entity = context.level().blockEntityAt(context.clickedPos());
        // JukeboxBlockEntity.popOutTheItem has a server-side guard.
        return bool(context.level(), state, "has_record") && entity != null && entity.type().equals("minecraft:jukebox")
            ? SimInteraction.SUCCESS : SimInteraction.PASS;
    }
    @Override public SimInteraction useItemOn(int state, UseContext context) {
        return !bool(context.level(), state, "has_record") && context.player().hand(context.hand()).components().has("minecraft:jukebox_playable")
            ? SimInteraction.SUCCESS : SimInteraction.TRY_WITH_EMPTY_HAND;
    }
    @Override public int ownSignal(SimLevel level, int state, BlockPos pos) {
        var entity = level.blockEntityAt(pos);
        var playing = entity == null ? null : entity.data().get("song_playing");
        return entity != null && entity.type().equals("minecraft:jukebox") && playing != null && playing.getAsBoolean() ? 15 : 0;
    }
}
